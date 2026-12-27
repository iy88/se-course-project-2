package io.github.iy88.project2.qa;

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
    private final QaTitleTasks titleTasks;
    private final QaRepository repo;
    private final QaSnapshotAssembler snapshots;
    private final QaPorts.ContentReader contentReader;
    private final QaPorts.Attachments attachments;
    private final QaPorts.FrozenGenerationReader frozenGenerationReader;

    public QaSessionPorts(QaRepository repo, QaSnapshotAssembler snapshots,
            QaPorts.ContentReader contentReader, QaPorts.Attachments attachments,
            QaPorts.FrozenGenerationReader frozenGenerationReader, QaTitleTasks titleTasks) {
        this.titleTasks = titleTasks;
        this.repo = repo;
        this.snapshots = snapshots;
        this.contentReader = contentReader;
        this.attachments = attachments;
        this.frozenGenerationReader = frozenGenerationReader;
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
    public boolean lockStagePath(UUID sessionId, UUID ownerId, UUID questionId, UUID answerId) {
        return repo.lockStagePath(sessionId, ownerId, questionId, answerId);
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
    public long completeInTx(UUID generationId, UUID answerVersionId, String terminalState,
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
            return session.historyRevision;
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
        long revision = session.advanceHistory(now);
        if (needsTitle(session, answer)) {
            titleTasks.enqueue(generationId, now);
        }
        return revision;
    }

    private boolean needsTitle(QaSessionEntity session, QaAnswerVersionEntity answer) {
        return "COMPLETED".equals(answer.state) && session.generatedTitle == null
                && session.archivedAt == null && answer.versionNo == 1 && repo.firstQuestion(session.id)
                        .filter(q -> q.parentAnswerId == null && q.id.equals(answer.questionVersionId)).isPresent();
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
    @Transactional
    public QaPorts.ConsistentSnapshot readConsistentSnapshot(UUID actorId, UUID sessionId,
            UUID answerVersionId) {
        QaSessionEntity session = ownedSharedSession(actorId, sessionId);
        QaViews.SessionSnapshot snapshot = snapshots.snapshot(session, answerVersionId, actorId);
        return new QaPorts.ConsistentSnapshot(snapshot, stamp(session), session.streamSeq);
    }

    @Override
    @Transactional
    public QaPorts.StreamCursor readStreamCursor(UUID actorId, UUID sessionId) {
        QaSessionEntity session = ownedSharedSession(actorId, sessionId);
        return new QaPorts.StreamCursor(stamp(session), session.streamSeq);
    }

    private QaSessionEntity ownedSharedSession(UUID actorId, UUID sessionId) {
        if (sessionId == null) {
            throw QaFailure.notFound();
        }
        // Serialize against writers through the session row so snapshot, watermark and delete
        // revision all belong to one consistent view.
        return repo.findSessionShared(sessionId)
                .filter(item -> item.ownedBy(actorId) && item.deletedAt == null)
                .orElseThrow(QaFailure::notFound);
    }

    private static QaPorts.AccessStamp stamp(QaSessionEntity session) {
        return new QaPorts.AccessStamp(session.ownerId, session.lastMessageDeleteRevision,
                session.historyRevision);
    }

    @Override
    @Transactional(readOnly = true)
    public QaPorts.AccessStamp authorizeSubscription(UUID actorId, UUID sessionId, UUID guardRef) {
        QaSessionEntity session = repo.findSession(sessionId)
                .filter(item -> item.ownedBy(actorId) && item.deletedAt == null)
                .orElseThrow(QaFailure::notFound);
        return stamp(session);
    }

    @Override
    @Transactional(readOnly = true)
    public QaPorts.FrozenPath readFrozenPath(UUID generationId, UUID sessionId,
            List<QaPorts.MessageRef> orderedRefs) {
        QaPorts.GenerationSnapshot generation = requireFrozenGeneration(generationId, sessionId,
                orderedRefs);
        QaSessionEntity session = repo.findSession(sessionId)
                .filter(item -> item.deletedAt == null && item.archivedAt == null
                        && item.ownedBy(generation.actorId()))
                .orElseThrow(QaSessionPorts::stale);
        List<QaPorts.MessageRef> refs = List.copyOf(orderedRefs);
        if (!generation.orderedRefs().equals(refs)) {
            throw QaSessionPorts.stale();
        }
        // A worker starts with a fresh persistence context. Load all referenced rows, including
        // failed parents omitted from the prompt, before validating the chain with managed entities.
        prefetchFrozenRefs(generation, refs);
        requireLinkedQuestionAnswer(sessionId, generation, refs);
        validateCurrentBranch(sessionId, refs);
        return buildPath(session, refs, generation.requestedQueryRewriteEnabled(),
                generation.effectiveQueryRewriteEnabled());
    }

    private void prefetchFrozenRefs(QaPorts.GenerationSnapshot generation, List<QaPorts.MessageRef> refs) {
        Set<UUID> answers = new LinkedHashSet<>();
        answers.add(generation.answerVersionId());
        answers.addAll(idsFor(refs, "ASSISTANT"));
        for (var question : repo.questionsByIds(idsFor(refs, "USER"))) {
            if (question.parentAnswerId != null) {
                answers.add(question.parentAnswerId);
            }
        }
        repo.answersByIds(answers);
    }

    private static List<UUID> idsFor(List<QaPorts.MessageRef> refs, String role) {
        return refs.stream().filter(ref -> role.equals(ref.role())).map(QaPorts.MessageRef::versionId).toList();
    }

    private QaPorts.GenerationSnapshot requireFrozenGeneration(UUID generationId, UUID sessionId,
            List<QaPorts.MessageRef> orderedRefs) {
        if (generationId == null || sessionId == null || orderedRefs == null) {
            throw QaSessionPorts.stale();
        }
        QaPorts.GenerationSnapshot generation = frozenGenerationReader
                .findFrozenGeneration(generationId)
                .orElseThrow(QaSessionPorts::stale);
        if (!generationId.equals(generation.generationId())
                || !sessionId.equals(generation.sessionId())
                || generation.actorId() == null || generation.questionVersionId() == null
                || generation.answerVersionId() == null
                || generation.orderedRefs() == null) {
            throw QaSessionPorts.stale();
        }
        return generation;
    }

    private void requireLinkedQuestionAnswer(UUID sessionId, QaPorts.GenerationSnapshot generation,
            List<QaPorts.MessageRef> refs) {
        QaQuestionVersionEntity question = repo.findQuestionIncludingDeleted(sessionId,
                        generation.questionVersionId())
                .filter(item -> !item.deleted()).orElseThrow(QaSessionPorts::stale);
        QaAnswerVersionEntity answer = repo.findAnswerIncludingDeleted(sessionId,
                        generation.answerVersionId())
                .filter(item -> !item.deleted()).orElseThrow(QaSessionPorts::stale);
        if (!question.id.equals(answer.questionVersionId) || refs.isEmpty()
                || !"USER".equals(refs.getLast().role())
                || !question.id.equals(refs.getLast().versionId())) {
            throw QaSessionPorts.stale();
        }
    }

    @Override
    @Transactional(readOnly = true)
    public QaPorts.FrozenPath readCurrentPath(UUID sessionId, List<QaPorts.MessageRef> orderedRefs) {
        if (sessionId == null || orderedRefs == null) {
            throw QaSessionPorts.stale();
        }
        QaSessionEntity session = repo.findSession(sessionId)
                .filter(item -> item.deletedAt == null)
                .orElseThrow(QaSessionPorts::stale);
        List<QaPorts.MessageRef> refs = List.copyOf(orderedRefs);
        validateCurrentBranch(sessionId, refs);
        return buildPath(session, refs);
    }

    private void validateCurrentBranch(UUID sessionId, List<QaPorts.MessageRef> refs) {
        Set<UUID> seen = new LinkedHashSet<>();
        UUID previousQuestionId = null;
        UUID previousAssistantId = null;
        boolean afterAssistant = false;
        for (QaPorts.MessageRef ref : refs) {
            if (ref == null || ref.versionId() == null || ref.role() == null
                    || !seen.add(ref.versionId())) {
                throw QaSessionPorts.stale();
            }
            if ("USER".equals(ref.role())) {
                previousQuestionId = requireNextUserOnBranch(sessionId, ref.versionId(),
                        previousQuestionId, previousAssistantId);
                previousAssistantId = null;
                afterAssistant = false;
            } else if ("ASSISTANT".equals(ref.role())) {
                validateAssistantOnBranch(sessionId, ref.versionId(), previousQuestionId, afterAssistant);
                previousAssistantId = ref.versionId();
                afterAssistant = true;
            } else {
                throw QaSessionPorts.stale();
            }
        }
    }

    private UUID requireNextUserOnBranch(UUID sessionId, UUID versionId, UUID previousQuestionId,
            UUID previousAssistantId) {
        QaQuestionVersionEntity question = repo.findQuestionIncludingDeleted(sessionId, versionId)
                .filter(item -> !item.deleted()).orElseThrow(QaSessionPorts::stale);
        if (previousQuestionId == null) {
            if (question.parentAnswerId != null) {
                throw QaSessionPorts.stale();
            }
            return question.id;
        }
        if (question.parentAnswerId == null) {
            throw QaSessionPorts.stale();
        }
        QaAnswerVersionEntity parentAnswer = repo.findAnswerIncludingDeleted(sessionId,
                        question.parentAnswerId)
                .filter(item -> !item.deleted()).orElseThrow(QaSessionPorts::stale);
        if (!previousQuestionId.equals(parentAnswer.questionVersionId)) {
            throw QaSessionPorts.stale();
        }
        if (previousAssistantId != null) {
            if (!previousAssistantId.equals(parentAnswer.id)) {
                throw QaSessionPorts.stale();
            }
        } else if (!"FAILED".equals(parentAnswer.state)) {
            throw QaSessionPorts.stale();
        }
        return question.id;
    }

    private void validateAssistantOnBranch(UUID sessionId, UUID versionId, UUID previousQuestionId,
            boolean afterAssistant) {
        if (previousQuestionId == null || afterAssistant) {
            throw QaSessionPorts.stale();
        }
        QaAnswerVersionEntity answer = repo.findAnswerIncludingDeleted(sessionId, versionId)
                .filter(item -> !item.deleted()).orElseThrow(QaSessionPorts::stale);
        if (!previousQuestionId.equals(answer.questionVersionId)) {
            throw QaSessionPorts.stale();
        }
    }

    private QaPorts.FrozenPath buildPath(QaSessionEntity session, List<QaPorts.MessageRef> refs) {
        return buildPath(session, refs, false, false);
    }

    private QaPorts.FrozenPath buildPath(QaSessionEntity session, List<QaPorts.MessageRef> refs,
            boolean requestedQueryRewriteEnabled, boolean effectiveQueryRewriteEnabled) {
        UUID sessionId = session.id;
        List<QaPorts.FrozenMessage> messages = new ArrayList<>();
        Map<UUID, List<UUID>> bindings = new HashMap<>();
        Set<UUID> attachmentIds = new LinkedHashSet<>();
        for (var binding : repo.attachments(idsFor(refs, "USER"))) {
            bindings.computeIfAbsent(binding.questionVersionId, ignored -> new ArrayList<>()).add(binding.attachmentId);
            attachmentIds.add(binding.attachmentId);
        }
        var views = attachmentViews(session, List.copyOf(attachmentIds));
        var contents = contentReader.contentByAnswer(idsFor(refs, "ASSISTANT").stream()
                .filter(id -> !failed(sessionId, id)).toList());
        for (QaPorts.MessageRef ref : refs) {
            if ("USER".equals(ref.role())) {
                QaQuestionVersionEntity question = repo.findQuestionIncludingDeleted(sessionId,
                        ref.versionId()).filter(item -> !item.deleted()).orElseThrow(QaSessionPorts::stale);
                var ordered = bindings.getOrDefault(question.id, List.of()).stream()
                        .filter(views::containsKey).map(views::get).toList();
                messages.add(new QaPorts.FrozenMessage("USER", question.id, question.promptMarkdown, ordered));
            } else if (!failed(sessionId, ref.versionId())) {
                QaPorts.AnswerContent content = contents == null ? null : contents.get(ref.versionId());
                if (content == null) {
                    throw QaFailure.unavailable();
                }
                messages.add(new QaPorts.FrozenMessage("ASSISTANT", ref.versionId(), content.content(), List.of()));
            }
        }
        return new QaPorts.FrozenPath(session.ownerId, snapshots.origin(session),
                session.historyRevision, messages, attachmentIds, refs,
                requestedQueryRewriteEnabled, effectiveQueryRewriteEnabled);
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

    private Map<UUID, QaPorts.AttachmentRef> attachmentViews(QaSessionEntity session,
            List<UUID> attachmentIds) {
        if (attachmentIds.isEmpty()) {
            return Map.of();
        }
        List<QaPorts.AttachmentRef> refs = attachments.readForSnapshot(session.ownerId,
                session.id, attachmentIds);
        Map<UUID, QaPorts.AttachmentRef> byId = new HashMap<>();
        if (refs == null) {
            throw QaFailure.unavailable();
        }
        for (QaPorts.AttachmentRef ref : refs) {
            byId.put(ref.attachmentId(), ref);
        }
        return byId;
    }

    private boolean failed(UUID sessionId, UUID id) {
        return "FAILED".equals(repo.findAnswerIncludingDeleted(sessionId, id)
                .filter(item -> !item.deleted()).orElseThrow(QaSessionPorts::stale).state);
    }

    private static QaFailure stale() {
        return new QaFailure(409, "STALE", "问答生成上下文已失效。");
    }
}
