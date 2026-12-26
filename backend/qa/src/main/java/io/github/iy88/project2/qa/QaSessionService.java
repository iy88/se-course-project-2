package io.github.iy88.project2.qa;

import io.github.iy88.project2.core.recovery.RecoveryChange;
import io.github.iy88.project2.core.recovery.RecoveryChange.Action;
import org.springframework.context.ApplicationEventPublisher;
import org.springframework.context.ApplicationEventPublisherAware;
import io.github.iy88.project2.core.security.access.AccessLevel;
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Isolation;
import org.springframework.transaction.annotation.Transactional;

import java.nio.charset.StandardCharsets;
import java.time.Instant;
import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.Deque;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Optional;
import java.util.Set;
import java.util.UUID;

/** QA-01/04/05/06/07/13 session, history, activation, deletion and archive lifecycle. */
@Service
public class QaSessionService implements ApplicationEventPublisherAware {
    private ApplicationEventPublisher changesPublisher;

    @Override
    public void setApplicationEventPublisher(ApplicationEventPublisher publisher) {
        changesPublisher = publisher;
    }

    private void registerChange(RecoveryChange change) {
        if (changesPublisher != null) {
            changesPublisher.publishEvent(change);
        }
    }

    private final QaRepository repo;
    private final QaSnapshotAssembler snapshots;
    private final QaPorts.SourceAccess sourceAccess;
    private final QaPorts.GenerationIntake generationIntake;
    private final QaPorts.QaEventPort eventPort;
    private final QaPorts.Attachments attachments;
    private final QaGenerationService generationService;

    @Autowired
    public QaSessionService(QaRepository repo, QaSnapshotAssembler snapshots,
            ObjectProvider<QaPorts.SourceAccess> sourceAccess,
            ObjectProvider<QaPorts.GenerationIntake> generationIntake,
            ObjectProvider<QaPorts.QaEventPort> eventPort,
            ObjectProvider<QaPorts.Attachments> attachments,
            QaGenerationService generationService) {
        this.repo = repo;
        this.snapshots = snapshots;
        this.sourceAccess = sourceAccess.getIfAvailable();
        this.generationIntake = generationIntake.getIfAvailable();
        this.eventPort = eventPort.getIfAvailable();
        this.attachments = attachments.getIfAvailable();
        this.generationService = generationService;
    }

    @Transactional
    public QaViews.SessionSnapshot createSession(UUID actorId, CreateSessionCommand command) {
        if (command == null) {
            throw QaFailure.input("origin");
        }
        QaPorts.OriginType type = parseOrigin(command.origin());
        validateOriginFields(type, command.courseId(), command.sectionId(),
                command.materialVersionId());
        if (type == QaPorts.OriginType.PRACTICE ? command.practiceVersionId() == null
                : command.practiceVersionId() != null || command.questionIndex() != null) {
            throw QaFailure.input("practiceVersionId");
        }
        QaPorts.OriginSnapshot origin = resolveOrigin(actorId, type, command);
        Instant now = Instant.now();
        QaSessionEntity session = QaSessionEntity.create(UUID.randomUUID(), actorId, type.name(),
                QaOriginCodec.encode(origin), origin.courseId(),
                type != QaPorts.OriginType.MATERIAL ? origin.sectionId() : null,
                origin.materialVersionId(), now);
        repo.addSession(session);
        return snapshots.snapshot(session, null, actorId);
    }

    private QaPorts.OriginSnapshot resolveOrigin(UUID actorId, QaPorts.OriginType type,
            CreateSessionCommand command) {
        if (type == QaPorts.OriginType.DIRECT) {
            return new QaPorts.OriginSnapshot(type, null, null, null,
                    new QaViews.TitleSnapshots(null, null, null));
        }
        if (sourceAccess == null) {
            throw QaFailure.unavailable();
        }
        QaPorts.OriginSnapshot verified = type == QaPorts.OriginType.PRACTICE
                ? sourceAccess.verifyPractice(command.courseId(), command.sectionId(),
                        command.practiceVersionId(), command.questionIndex())
                : sourceAccess.verifyOrigin(actorId, type, command.courseId(),
                        command.sectionId(), command.materialVersionId());
        if (verified == null || verified.type() != type || verified.titleSnapshots() == null) {
            throw QaFailure.unavailable();
        }
        requireOriginShape(type, verified);
        requireRequestedOrigin(command, verified);
        return verified;
    }

    private static void requireOriginShape(QaPorts.OriginType type,
            QaPorts.OriginSnapshot verified) {
        UUID courseId = verified.courseId();
        UUID sectionId = verified.sectionId();
        UUID materialVersionId = verified.materialVersionId();
        boolean shaped = switch (type) {
            case DIRECT -> courseId == null && sectionId == null && materialVersionId == null;
            case COURSE -> courseId != null && sectionId == null && materialVersionId == null;
            case SECTION -> courseId != null && sectionId != null && materialVersionId == null;
            case PRACTICE -> courseId != null && materialVersionId == null;
            case MATERIAL -> courseId != null && materialVersionId != null;
        };
        if (!shaped) {
            throw QaFailure.unavailable();
        }
    }

    private static void requireRequestedOrigin(CreateSessionCommand command,
            QaPorts.OriginSnapshot verified) {
        if (verified.type() == QaPorts.OriginType.PRACTICE && (verified.practice() == null
                || !Objects.equals(command.practiceVersionId(), verified.practice().versionId())
                || !Objects.equals(command.questionIndex(), verified.practice().questionIndex()))) {
            throw QaFailure.unavailable();
        }
        if (command.courseId() != null && !command.courseId().equals(verified.courseId())
                || !Objects.equals(command.sectionId(), verified.sectionId())
                || command.materialVersionId() != null
                        && !command.materialVersionId().equals(verified.materialVersionId())) {
            throw QaFailure.unavailable();
        }
    }

    @Transactional(readOnly = true)
    public QaViews.SessionPage listSessions(UUID actorId, int page, int size) {
        if (page < 1 || size < 1) {
            throw QaFailure.badRequest("无效的分页参数。");
        }
        long offset = (long) (page - 1) * size;
        if (offset > Integer.MAX_VALUE) {
            throw QaFailure.badRequest("无效的分页参数。");
        }
        List<QaViews.SessionListItem> items = repo.ownedSessions(actorId, offset, size).stream()
                .map(snapshots::listItem).toList();
        return new QaViews.SessionPage(items, page, size, repo.ownedSessionCount(actorId));
    }

    // Keep the page and its stream position consistent while a worker is appending deltas.
    @Transactional(readOnly = true, isolation = Isolation.REPEATABLE_READ)
    public QaViews.SessionSnapshot getSession(UUID actorId, UUID sessionId, UUID answerVersionId) {
        QaSessionEntity session = requireOwned(actorId, sessionId);
        return snapshots.snapshot(session, answerVersionId, actorId);
    }

    public QaViews.GenerationAccepted acceptGeneration(UUID actorId, AccessLevel accessLevel,
            UUID sessionId, GenerationCommand command) {
        return generationService.acceptGeneration(actorId, accessLevel, sessionId, command);
    }

    @Transactional
    public QaViews.SessionSnapshot activateAnswer(UUID actorId, UUID sessionId, UUID answerVersionId,
            String expectedHistoryRevision) {
        if (answerVersionId == null) {
            throw QaFailure.input("answerVersionId");
        }
        long expected = parseRevision(expectedHistoryRevision, "expectedHistoryRevision");
        QaSessionEntity session = lockOwned(actorId, sessionId);
        if (session.archivedAt != null) {
            throw QaFailure.sessionArchived(snapshots.snapshot(session, null, actorId));
        }
        QaAnswerVersionEntity target = repo.findAnswerIncludingDeleted(sessionId, answerVersionId)
                .orElseThrow(QaFailure::notFound);
        if (target.deleted()) {
            throw QaFailure.notFound();
        }
        repo.findQuestionIncludingDeleted(sessionId, target.questionVersionId)
                .filter(item -> !item.deleted()).orElseThrow(QaFailure::notFound);
        if (Objects.equals(session.activeAnswerId, answerVersionId)) {
            return snapshots.snapshot(session, null, actorId);
        }
        if (busy(session)) {
            throw QaFailure.generationInProgress(processingAnswerId(session));
        }
        if (expected != session.historyRevision) {
            throw QaFailure.historyChanged(snapshots.snapshot(session, null, actorId));
        }
        session.activeAnswerId = answerVersionId;
        session.advanceHistory(Instant.now());
        repo.flush();
        QaViews.SessionSnapshot snapshot = snapshots.snapshot(session, null, actorId);
        appendEvent(session, answerVersionId, "path_changed", snapshot);
        return snapshot;
    }

    @Transactional
    public SessionDeletion deleteSession(UUID actorId, UUID sessionId) {
        QaSessionEntity session = repo.findSessionForUpdate(sessionId)
                .orElseThrow(QaFailure::notFound);
        if (!session.ownedBy(actorId)) {
            throw QaFailure.notFound();
        }
        UUID operationId = deletionOperationId(session.id);
        if (session.deletedAt != null) {
            return new SessionDeletion(operationId, "CONFIRMED");
        }
        if (busy(session)) {
            throw QaFailure.generationInProgress(processingAnswerId(session));
        }
        if (attachments == null) {
            throw QaFailure.unavailable();
        }
        Instant now = Instant.now();
        // The session lock prevents new tickets and confirmations during revocation.
        registerChange(new RecoveryChange(operationId, Action.DELETE_SESSION, actorId, sessionId, null, session.historyRevision, now));
        attachments.revokeForSessionInTx(sessionId, now);
        session.markDeleted(now);
        session.advanceHistory(now);
        repo.flush();
        appendEvent(session, null, "session_deleted",
                Map.<String, Object>of("sessionId", session.id,
                        "historyRevision", session.historyRevision));
        return new SessionDeletion(operationId, "CONFIRMED");
    }

    @Transactional
    public QaViews.SessionSnapshot deleteMessage(UUID actorId, UUID sessionId, UUID messageId,
            String expectedHistoryRevision) {
        if (messageId == null) {
            throw QaFailure.input("messageId");
        }
        long expected = parseRevision(expectedHistoryRevision, "expectedHistoryRevision");
        QaSessionEntity session = lockOwned(actorId, sessionId);
        if (session.archivedAt != null) {
            throw QaFailure.sessionArchived(snapshots.snapshot(session, null, actorId));
        }
        Optional<QaQuestionVersionEntity> question = repo.findQuestionIncludingDeleted(sessionId,
                messageId);
        if (question.isPresent()) {
            return deleteUserMessage(session, question.get(), expected, actorId);
        }
        Optional<QaAnswerVersionEntity> answer = repo.findAnswerIncludingDeleted(sessionId, messageId);
        if (answer.isPresent()) {
            if (answer.get().deleted()) {
                throw QaFailure.notFound();
            }
            throw new QaFailure(422, "INVALID_REQUEST", "助手消息不能删除。",
                    Map.of("fields", List.of("messageId")));
        }
        throw QaFailure.notFound();
    }

    private QaViews.SessionSnapshot deleteUserMessage(QaSessionEntity session,
            QaQuestionVersionEntity target, long expected, UUID actorId) {
        UUID operationId = messageDeletionOperationId(session.id, target.id);
        if (target.deleted()) {
            return snapshots.snapshot(session, null, actorId, operationId, "CONFIRMED");
        }
        Set<UUID> questionIds = new LinkedHashSet<>();
        Set<UUID> answerIds = new LinkedHashSet<>();
        collectDescendants(session.id, target.id, questionIds, answerIds);
        Set<UUID> allVersions = new LinkedHashSet<>();
        allVersions.addAll(questionIds);
        allVersions.addAll(answerIds);
        if (intersectsActive(session, allVersions)) {
            throw QaFailure.generationInProgress(processingAnswerId(session));
        }
        if (expected != session.historyRevision) {
            throw QaFailure.historyChanged(snapshots.snapshot(session, null, actorId));
        }
        Instant now = Instant.now();
        registerChange(new RecoveryChange(operationId, Action.DELETE_MESSAGE, actorId, session.id,
                target.id, expected, now));
        markDeleted(session, questionIds, answerIds, now);
        if (session.activeAnswerId != null && answerIds.contains(session.activeAnswerId)) {
            session.activeAnswerId = nearestLiveAncestor(session.id, target.parentAnswerId);
        }
        long revision = session.advanceHistory(now);
        session.advanceMessageDelete(revision, now);
        repo.flush();
        return snapshots.snapshot(session, null, actorId, operationId, "CONFIRMED");
    }

    private void collectDescendants(UUID sessionId, UUID targetQuestionId, Set<UUID> questionIds,
            Set<UUID> answerIds) {
        Deque<UUID> queue = new ArrayDeque<>();
        queue.add(targetQuestionId);
        while (!queue.isEmpty()) {
            UUID questionId = queue.removeFirst();
            if (!questionIds.add(questionId)) {
                continue;
            }
            List<UUID> childAnswerIds = new ArrayList<>();
            for (QaAnswerVersionEntity answer : repo.answersByQuestionIncludingDeleted(questionId)) {
                if (answerIds.add(answer.id)) {
                    childAnswerIds.add(answer.id);
                }
            }
            if (!childAnswerIds.isEmpty()) {
                for (QaQuestionVersionEntity child : repo.childQuestions(sessionId, childAnswerIds)) {
                    queue.addLast(child.id);
                }
            }
        }
    }

    private void markDeleted(QaSessionEntity session, Set<UUID> questionIds, Set<UUID> answerIds,
            Instant now) {
        for (UUID questionId : questionIds) {
            repo.findQuestionIncludingDeleted(session.id, questionId).ifPresent(item -> {
                if (!item.deleted()) {
                    item.deletedAt = now;
                }
            });
        }
        for (UUID answerId : answerIds) {
            repo.findAnswerIncludingDeleted(session.id, answerId).ifPresent(item -> {
                if (!item.deleted()) {
                    item.deletedAt = now;
                }
            });
        }
    }

    private UUID nearestLiveAncestor(UUID sessionId, UUID candidate) {
        UUID cursor = candidate;
        while (cursor != null) {
            QaAnswerVersionEntity answer = repo.findAnswerIncludingDeleted(sessionId, cursor)
                    .orElse(null);
            if (answer != null && !answer.deleted()) {
                QaQuestionVersionEntity question = repo.findQuestionIncludingDeleted(sessionId,
                        answer.questionVersionId).orElse(null);
                if (question != null && !question.deleted()) {
                    return answer.id;
                }
                cursor = question == null ? null : question.parentAnswerId;
                continue;
            }
            cursor = null;
        }
        return null;
    }

    private void appendEvent(QaSessionEntity session, UUID answerVersionId, String eventType,
            Object payload) {
        if (eventPort == null) {
            throw QaFailure.unavailable();
        }
        eventPort.appendInTx(session.id, answerVersionId, eventType, payload);
    }

    private static UUID deletionOperationId(UUID sessionId) {
        return UUID.nameUUIDFromBytes(("qa.session.delete:" + sessionId)
                .getBytes(StandardCharsets.UTF_8));
    }

    private static UUID messageDeletionOperationId(UUID sessionId, UUID messageId) {
        return UUID.nameUUIDFromBytes(("qa.message.delete:" + sessionId + ":" + messageId)
                .getBytes(StandardCharsets.UTF_8));
    }

    private boolean busy(QaSessionEntity session) {
        if (generationIntake != null && generationIntake.hasActiveInTx(session.id)) {
            return true;
        }
        return processingAnswerId(session) != null;
    }

    private UUID processingAnswerId(QaSessionEntity session) {
        if (session.activeAnswerId == null) {
            return null;
        }
        return repo.findAnswer(session.id, session.activeAnswerId)
                .filter(QaAnswerVersionEntity::processing)
                .map(answer -> answer.id)
                .orElse(null);
    }

    private boolean intersectsActive(QaSessionEntity session, Set<UUID> versionIds) {
        if (generationIntake != null && generationIntake.intersectsActiveInTx(session.id, versionIds)) {
            return true;
        }
        return processingAnswerId(session) != null && versionIds.contains(session.activeAnswerId);
    }

    private QaSessionEntity requireOwned(UUID actorId, UUID sessionId) {
        QaSessionEntity session = repo.findSession(sessionId).orElseThrow(QaFailure::notFound);
        if (!session.ownedBy(actorId) || session.deletedAt != null) {
            throw QaFailure.notFound();
        }
        return session;
    }

    private QaSessionEntity lockOwned(UUID actorId, UUID sessionId) {
        QaSessionEntity session = repo.findSessionForUpdate(sessionId)
                .orElseThrow(QaFailure::notFound);
        if (!session.ownedBy(actorId) || session.deletedAt != null) {
            throw QaFailure.notFound();
        }
        return session;
    }

    private static QaPorts.OriginType parseOrigin(String raw) {
        if (raw == null || raw.isBlank()) {
            throw QaFailure.input("origin");
        }
        try {
            return QaPorts.OriginType.valueOf(raw);
        } catch (IllegalArgumentException invalid) {
            throw QaFailure.input("origin");
        }
    }

    private static void validateOriginFields(QaPorts.OriginType type, UUID courseId, UUID sectionId,
            UUID materialVersionId) {
        boolean valid = switch (type) {
            case DIRECT -> courseId == null && sectionId == null && materialVersionId == null;
            case COURSE -> courseId != null && sectionId == null && materialVersionId == null;
            case SECTION -> courseId != null && sectionId != null && materialVersionId == null;
            case PRACTICE -> courseId != null && materialVersionId == null;
            case MATERIAL -> courseId != null && materialVersionId != null;
        };
        if (!valid) {
            throw QaFailure.input("origin");
        }
    }

    private static long parseRevision(String raw, String field) {
        if (raw == null || !raw.matches("[0-9]{1,18}")) {
            throw QaFailure.input(field);
        }
        return Long.parseLong(raw);
    }

    public record CreateSessionCommand(String origin, UUID courseId, UUID sectionId,
            UUID materialVersionId, UUID practiceVersionId, Integer questionIndex) {
        public CreateSessionCommand(String origin, UUID courseId, UUID sectionId, UUID materialVersionId) {
            this(origin, courseId, sectionId, materialVersionId, null, null);
        }
    }

    public record GenerationBase(UUID tailAnswerVersionId, String historyRevision) { }

    public record GenerationCommand(UUID requestId, String operation, String text,
            List<UUID> attachmentIds, GenerationBase base, UUID targetMessageId,
            QaGenerationOptions.Request options) {
        public GenerationCommand(UUID requestId, String operation, String text,
                List<UUID> attachmentIds, GenerationBase base, UUID targetMessageId) {
            this(requestId, operation, text, attachmentIds, base, targetMessageId, null);
        }
    }

    public record SessionDeletion(UUID recoveryOperationId, String confirmation) { }
}
