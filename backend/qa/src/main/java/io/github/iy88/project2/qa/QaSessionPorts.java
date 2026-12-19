package io.github.iy88.project2.qa;

import org.springframework.beans.factory.ObjectProvider;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Propagation;
import org.springframework.transaction.annotation.Transactional;

import java.time.Instant;
import java.util.ArrayList;
import java.util.Collection;
import java.util.HashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.UUID;

/**
 * Exposes QA session state mutations and reads to the model generation slice. The mutation
 * methods require the caller's transaction so generation state, answer state and stream events
 * commit atomically.
 */
@Service
public class QaSessionPorts implements QaPorts.QaMutationPort, QaPorts.QaReadPort {
    private final QaRepository repo;
    private final QaSnapshotAssembler snapshots;
    private final QaPorts.ContentReader contentReader;
    private final QaPorts.Attachments attachments;

    @Autowired
    public QaSessionPorts(QaRepository repo, QaSnapshotAssembler snapshots,
            ObjectProvider<QaPorts.ContentReader> contentReader,
            ObjectProvider<QaPorts.Attachments> attachments) {
        this(repo, snapshots, contentReader.getIfAvailable(), attachments.getIfAvailable());
    }

    QaSessionPorts(QaRepository repo, QaSnapshotAssembler snapshots,
            QaPorts.ContentReader contentReader, QaPorts.Attachments attachments) {
        this.repo = repo;
        this.snapshots = snapshots;
        this.contentReader = contentReader;
        this.attachments = attachments;
    }

    @Override
    @Transactional(propagation = Propagation.MANDATORY)
    public long nextStreamSeqInTx(UUID sessionId) {
        QaSessionEntity session = repo.findSessionForUpdate(sessionId)
                .orElseThrow(QaSessionPorts::stale);
        return session.nextStreamSeq();
    }

    @Override
    @Transactional(propagation = Propagation.MANDATORY)
    public QaPorts.LockedQa lockForGeneration(UUID sessionId, UUID generationId,
            UUID answerVersionId) {
        if (generationId == null) {
            throw QaSessionPorts.stale();
        }
        QaSessionEntity session = repo.findSessionForUpdate(sessionId)
                .filter(item -> item.deletedAt == null && item.archivedAt == null)
                .orElseThrow(QaSessionPorts::stale);
        requireActiveAnswer(session, answerVersionId);
        return new QaPorts.LockedQa(session.historyRevision, session.lastMessageDeleteRevision,
                session.activeAnswerId);
    }

    @Override
    @Transactional(propagation = Propagation.MANDATORY)
    public void validateOwnerAndPath(UUID sessionId, UUID generationId, UUID answerVersionId) {
        if (generationId == null) {
            throw QaSessionPorts.stale();
        }
        QaSessionEntity session = repo.findSessionForUpdate(sessionId)
                .filter(item -> item.deletedAt == null && item.archivedAt == null)
                .orElseThrow(QaSessionPorts::stale);
        requireActiveAnswer(session, answerVersionId);
    }

    @Override
    @Transactional(propagation = Propagation.MANDATORY)
    public void completeInTx(UUID generationId, UUID answerVersionId, String terminalState,
            String failureCode, Instant endedAt) {
        if (generationId == null) {
            throw QaSessionPorts.stale();
        }
        if (!"COMPLETED".equals(terminalState) && !"FAILED".equals(terminalState)) {
            throw new IllegalArgumentException("QA terminal state must be COMPLETED or FAILED");
        }
        UUID sessionId = repo.findAnswerSessionId(answerVersionId)
                .orElseThrow(QaSessionPorts::stale);
        QaSessionEntity session = repo.findSessionForUpdate(sessionId)
                .filter(item -> item.deletedAt == null)
                .orElseThrow(QaSessionPorts::stale);
        QaAnswerVersionEntity answer = repo.findAnswerIncludingDeleted(session.id, answerVersionId)
                .filter(item -> !item.deleted()).orElseThrow(QaSessionPorts::stale);
        if (answer.terminal()) {
            return;
        }
        if (!java.util.Objects.equals(session.activeAnswerId, answerVersionId)) {
            throw QaSessionPorts.stale();
        }
        if ("FAILED".equals(terminalState) && (failureCode == null || failureCode.isBlank())) {
            throw new IllegalArgumentException("Failed QA answers require a failure code");
        }
        Instant now = endedAt == null ? Instant.now() : endedAt;
        answer.state = terminalState;
        answer.failureCode = "FAILED".equals(terminalState) ? failureCode : null;
        answer.endedAt = now;
        session.advanceHistory(now);
    }

    @Override
    @Transactional(readOnly = true)
    public QaViews.SessionSnapshot readOwnedSnapshot(UUID actorId, UUID sessionId,
            UUID answerVersionId) {
        QaSessionEntity session = repo.findSession(sessionId)
                .filter(item -> item.ownedBy(actorId) && item.deletedAt == null)
                .orElseThrow(QaFailure::notFound);
        return snapshots.snapshot(session, answerVersionId, actorId);
    }

    @Override
    @Transactional(readOnly = true)
    public QaPorts.AccessStamp authorizeSubscription(UUID actorId, UUID sessionId, UUID guardRef) {
        QaSessionEntity session = repo.findSession(sessionId)
                .filter(item -> item.ownedBy(actorId) && item.deletedAt == null)
                .orElseThrow(QaFailure::notFound);
        return new QaPorts.AccessStamp(session.ownerId, session.lastMessageDeleteRevision,
                session.historyRevision);
    }

    @Override
    @Transactional(readOnly = true)
    public QaPorts.FrozenPath readFrozenPath(UUID generationId, UUID sessionId,
            List<QaPorts.MessageRef> orderedRefs) {
        if (generationId == null) {
            throw QaSessionPorts.stale();
        }
        QaSessionEntity session = repo.findSession(sessionId)
                .filter(item -> item.deletedAt == null && item.archivedAt == null)
                .orElseThrow(QaSessionPorts::stale);
        List<QaPorts.MessageRef> refs = orderedRefs == null ? List.of() : List.copyOf(orderedRefs);
        List<QaPorts.FrozenMessage> messages = new ArrayList<>();
        Set<UUID> attachmentIds = new LinkedHashSet<>();
        for (QaPorts.MessageRef ref : refs) {
            if (ref == null || ref.versionId() == null || ref.role() == null) {
                throw QaSessionPorts.stale();
            }
            if ("USER".equals(ref.role())) {
                QaQuestionVersionEntity question = repo.findQuestionIncludingDeleted(sessionId,
                        ref.versionId()).filter(item -> !item.deleted())
                        .orElseThrow(QaSessionPorts::stale);
                List<UUID> questionAttachments = repo.attachments(List.of(question.id)).stream()
                        .map(binding -> binding.attachmentId).toList();
                attachmentIds.addAll(questionAttachments);
                messages.add(new QaPorts.FrozenMessage("USER", question.id, question.promptMarkdown,
                        attachmentViews(session, questionAttachments)));
            } else if ("ASSISTANT".equals(ref.role())) {
                QaAnswerVersionEntity answer = repo.findAnswerIncludingDeleted(sessionId,
                        ref.versionId()).filter(item -> !item.deleted())
                        .orElseThrow(QaSessionPorts::stale);
                if ("FAILED".equals(answer.state)) {
                    continue;
                }
                messages.add(new QaPorts.FrozenMessage("ASSISTANT", answer.id,
                        answerText(answer.id), List.of()));
            } else {
                throw QaSessionPorts.stale();
            }
        }
        return new QaPorts.FrozenPath(session.ownerId, snapshots.origin(session),
                session.historyRevision, messages, attachmentIds, refs);
    }

    private void requireActiveAnswer(QaSessionEntity session, UUID answerVersionId) {
        if (answerVersionId == null
                || !java.util.Objects.equals(session.activeAnswerId, answerVersionId)) {
            throw QaSessionPorts.stale();
        }
        QaAnswerVersionEntity answer = repo.findAnswerIncludingDeleted(session.id, answerVersionId)
                .filter(item -> !item.deleted()).orElseThrow(QaSessionPorts::stale);
        QaQuestionVersionEntity question = repo.findQuestionIncludingDeleted(session.id,
                answer.questionVersionId).filter(item -> !item.deleted())
                .orElseThrow(QaSessionPorts::stale);
        if (!question.sessionId.equals(session.id)) {
            throw QaSessionPorts.stale();
        }
    }

    private List<QaPorts.AttachmentRef> attachmentViews(QaSessionEntity session,
            List<UUID> attachmentIds) {
        if (attachmentIds.isEmpty()) {
            return List.of();
        }
        if (attachments == null) {
            throw QaFailure.unavailable();
        }
        List<QaPorts.AttachmentRef> refs = attachments.readForSnapshot(session.ownerId,
                session.id, attachmentIds);
        Map<UUID, QaPorts.AttachmentRef> byId = new HashMap<>();
        if (refs != null) {
            for (QaPorts.AttachmentRef ref : refs) {
                byId.put(ref.attachmentId(), ref);
            }
        }
        List<QaPorts.AttachmentRef> ordered = new ArrayList<>();
        for (UUID id : attachmentIds) {
            if (byId.containsKey(id)) {
                ordered.add(byId.get(id));
            }
        }
        return ordered;
    }

    private String answerText(UUID answerVersionId) {
        if (contentReader == null) {
            return "";
        }
        List<QaPorts.AnswerPart> parts = contentReader.parts(answerVersionId);
        if (parts == null) {
            return "";
        }
        StringBuilder text = new StringBuilder();
        for (QaPorts.AnswerPart part : parts) {
            if (part.kind() == QaPorts.PartKind.REASONING_SUMMARY) {
                continue;
            }
            if (part.markdown() != null && !part.markdown().isBlank()) {
                if (!text.isEmpty()) {
                    text.append("\n\n");
                }
                text.append(part.markdown());
            }
        }
        return text.toString();
    }

    private static QaFailure stale() {
        return new QaFailure(409, "STALE", "问答生成上下文已失效。");
    }
}
