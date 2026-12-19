package io.github.iy88.project2.qa;

import io.github.iy88.project2.core.security.access.AccessLevel;
import io.github.iy88.project2.qa.QaSessionService.GenerationBase;
import io.github.iy88.project2.qa.QaSessionService.GenerationCommand;
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.time.Instant;
import java.util.ArrayList;
import java.util.Collections;
import java.util.HashMap;
import java.util.HashSet;
import java.util.HexFormat;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Optional;
import java.util.Set;
import java.util.UUID;

/** QA-02 acceptance: ASK/EDIT/REGENERATE validation, replay, single slot and archive decisions. */
@Service
class QaGenerationService {
    private final QaRepository repo;
    private final QaSnapshotAssembler snapshots;
    private final QaPorts.Attachments attachments;
    private final QaPorts.DependencyAccess dependencies;
    private final QaPorts.GenerationIntake generationIntake;
    private final QaPorts.BudgetPrecheck budgetPrecheck;
    private final QaPorts.ContextMeter contextMeter;
    private final QaPorts.QaEventPort eventPort;
    private final QaPorts.ActivityPublisher activityPublisher;
    private final long generationDeadlineMs;

    @Autowired
    QaGenerationService(QaRepository repo, QaSnapshotAssembler snapshots,
            ObjectProvider<QaPorts.Attachments> attachments,
            ObjectProvider<QaPorts.DependencyAccess> dependencies,
            ObjectProvider<QaPorts.GenerationIntake> generationIntake,
            ObjectProvider<QaPorts.BudgetPrecheck> budgetPrecheck,
            ObjectProvider<QaPorts.ContextMeter> contextMeter,
            ObjectProvider<QaPorts.QaEventPort> eventPort,
            ObjectProvider<QaPorts.ActivityPublisher> activityPublisher,
            @Value("${QA_GENERATION_DEADLINE_MS:300000}") long generationDeadlineMs) {
        if (generationDeadlineMs <= 0) {
            throw new IllegalArgumentException("QA_GENERATION_DEADLINE_MS must be positive");
        }
        this.repo = repo;
        this.snapshots = snapshots;
        this.attachments = attachments.getIfAvailable();
        this.dependencies = dependencies.getIfAvailable();
        this.generationIntake = generationIntake.getIfAvailable();
        this.budgetPrecheck = budgetPrecheck.getIfAvailable();
        this.contextMeter = contextMeter.getIfAvailable();
        this.eventPort = eventPort.getIfAvailable();
        this.activityPublisher = activityPublisher.getIfAvailable();
        this.generationDeadlineMs = generationDeadlineMs;
    }

    @Transactional(noRollbackFor = QaArchivedFailure.class)
    QaViews.GenerationAccepted acceptGeneration(UUID actorId, AccessLevel accessLevel,
            UUID sessionId, GenerationCommand command) {
        QaSessionEntity session = lockOwned(actorId, sessionId);
        if (command == null || command.requestId() == null) {
            throw QaFailure.input("requestId");
        }
        Operation operation = parseOperation(command.operation());
        String payloadHash = payloadHash(command, operation);
        QaPorts.GenerationIntake intake = requireIntake();
        Optional<QaPorts.GenerationHandle> existing = intake.findByRequest(sessionId,
                command.requestId());
        if (existing.isPresent()) {
            return replay(session, existing.get(), payloadHash, command.requestId(), actorId);
        }
        if (session.archivedAt != null) {
            throw QaFailure.sessionArchived(snapshots.snapshot(session, null, actorId));
        }
        if (busy(session)) {
            throw QaFailure.generationInProgress(processingAnswerId(session));
        }
        Instant now = Instant.now();
        return switch (operation) {
            case ASK -> acceptAsk(actorId, accessLevel, session, command, payloadHash, intake, now);
            case EDIT -> acceptEdit(actorId, accessLevel, session, command, payloadHash, intake, now);
            case REGENERATE -> acceptRegenerate(actorId, accessLevel, session, command, payloadHash,
                    intake, now);
        };
    }

    private QaViews.GenerationAccepted replay(QaSessionEntity session,
            QaPorts.GenerationHandle handle, String payloadHash, UUID requestId, UUID actorId) {
        if (!Objects.equals(handle.payloadHash(), payloadHash)) {
            throw QaFailure.requestIdReused();
        }
        QaQuestionVersionEntity question = repo.findQuestionIncludingDeleted(session.id,
                handle.questionVersionId()).orElse(null);
        QaAnswerVersionEntity answer = repo.findAnswerIncludingDeleted(session.id,
                handle.answerVersionId()).orElse(null);
        if (question == null || question.deleted() || answer == null || answer.deleted()) {
            throw QaFailure.notFound();
        }
        QaViews.SessionSnapshot current = snapshots.snapshot(session, null, actorId);
        boolean currentPath = Objects.equals(session.activeAnswerId, answer.id);
        return new QaViews.GenerationAccepted(handle.questionVersionId(), handle.answerVersionId(),
                Long.toString(session.historyRevision), requestId,
                currentPath ? "CURRENT" : "REFRESH_REQUIRED", streamUrl(session.id),
                currentPath ? null : current);
    }

    private QaViews.GenerationAccepted acceptAsk(UUID actorId, AccessLevel accessLevel,
            QaSessionEntity session, GenerationCommand command, String payloadHash,
            QaPorts.GenerationIntake intake, Instant now) {
        if (command.base() == null) {
            throw QaFailure.input("base");
        }
        long baseRevision = parseRevision(command.base().historyRevision(), "base.historyRevision");
        UUID tail = command.base().tailAnswerVersionId();
        if (tail != null) {
            QaAnswerVersionEntity tailAnswer = repo.findAnswerIncludingDeleted(session.id, tail)
                    .orElseThrow(QaFailure::notFound);
            if (tailAnswer.deleted()) {
                throw QaFailure.historyChanged(snapshots.snapshot(session, null, actorId));
            }
        }
        String sync = baseRevision == session.historyRevision
                && Objects.equals(tail, session.activeAnswerId) ? "CURRENT" : "REFRESH_REQUIRED";
        List<QaSnapshotAssembler.QaPathEntry> activePath = snapshots.pathEntries(session,
                session.activeAnswerId, false);
        String prompt = command.text() == null ? "" : command.text();
        List<UUID> attachmentIds = normalizeAttachmentIds(command.attachmentIds());
        if (prompt.isBlank() && attachmentIds.isEmpty()) {
            throw QaFailure.input("text");
        }
        List<QaPorts.AttachmentRef> confirmed = requestAttachments(actorId, session, attachmentIds);
        List<QaPorts.MessageRef> historyRefs = contextRefs(activePath);
        List<QaPorts.MessageRef> dependencyRefs = allRefs(activePath);
        Set<UUID> dependencyAttachments = boundAttachmentIds(session, activePath);
        validateDependencies(actorId, session, dependencyRefs, dependencyAttachments);
        validateBudget(actorId, accessLevel);
        validateContext(session.id, historyRefs, prompt, attachmentIds);
        UUID questionId = UUID.randomUUID();
        UUID questionVersionId = UUID.randomUUID();
        UUID answerVersionId = UUID.randomUUID();
        QaQuestionVersionEntity question = QaQuestionVersionEntity.create(questionVersionId,
                session.id, questionId, 1, session.activeAnswerId, prompt, now);
        repo.addQuestion(question);
        bindAttachments(session.id, questionVersionId, confirmed);
        QaAnswerVersionEntity answer = QaAnswerVersionEntity.create(answerVersionId, session.id,
                questionVersionId, 1, now);
        repo.addAnswer(answer);
        session.activeAnswerId = answerVersionId;
        long revision = session.advanceHistory(now);
        List<QaPorts.MessageRef> orderedContext = new ArrayList<>(historyRefs);
        orderedContext.add(QaPorts.MessageRef.user(questionVersionId));
        repo.flush();
        callIntake(intake, new QaPorts.NewGeneration(UUID.randomUUID(), session.id, actorId,
                accessLevel, questionVersionId, answerVersionId, command.requestId(), payloadHash,
                List.copyOf(orderedContext), snapshots.origin(session),
                now.plusMillis(generationDeadlineMs)));
        QaQuestionActivityEntity activity = QaQuestionActivityEntity.create(UUID.randomUUID(),
                actorId, accessLevel.name(), accessLevel == AccessLevel.STUDENT, session.id,
                questionId, questionVersionId, session.courseId, session.sectionId,
                session.materialVersionId, now);
        repo.addActivity(activity);
        publishActivity(activity);
        QaViews.SessionSnapshot snapshot = snapshots.snapshot(session, null, actorId);
        appendEvent(session, answerVersionId, "path_changed", snapshot);
        return new QaViews.GenerationAccepted(questionVersionId, answerVersionId,
                Long.toString(revision), command.requestId(), sync, streamUrl(session.id),
                "REFRESH_REQUIRED".equals(sync) ? snapshot : null);
    }

    private QaViews.GenerationAccepted acceptEdit(UUID actorId, AccessLevel accessLevel,
            QaSessionEntity session, GenerationCommand command, String payloadHash,
            QaPorts.GenerationIntake intake, Instant now) {
        if (command.targetMessageId() == null) {
            throw QaFailure.input("targetMessageId");
        }
        String prompt = command.text() == null ? "" : command.text();
        if (prompt.isBlank()) {
            throw QaFailure.input("text");
        }
        QaQuestionVersionEntity target = repo.findQuestionIncludingDeleted(session.id,
                command.targetMessageId()).orElse(null);
        if (target == null) {
            if (repo.findAnswerIncludingDeleted(session.id, command.targetMessageId()).isPresent()) {
                throw new QaFailure(422, "INVALID_REQUEST", "目标消息不可编辑。",
                        Map.of("fields", List.of("targetMessageId")));
            }
            throw QaFailure.notFound();
        }
        if (target.deleted()) {
            throw QaFailure.notFound();
        }
        List<QaSnapshotAssembler.QaPathEntry> ancestors = ancestorsBefore(session, target);
        List<QaQuestionAttachmentEntity> targetBindings = repo.attachments(List.of(target.id));
        List<UUID> inheritedIds = targetBindings.stream()
                .map(binding -> binding.attachmentId).toList();
        List<UUID> requestedIds = command.attachmentIds();
        List<UUID> newAttachmentIds;
        List<QaPorts.AttachmentRef> confirmed;
        if (requestedIds == null) {
            newAttachmentIds = inheritedIds;
            confirmed = null;
        } else {
            newAttachmentIds = normalizeAttachmentIds(requestedIds);
            confirmed = requestAttachments(actorId, session, newAttachmentIds);
        }
        List<QaPorts.MessageRef> historyRefs = contextRefs(ancestors);
        List<QaPorts.MessageRef> dependencyRefs = new ArrayList<>(allRefs(ancestors));
        dependencyRefs.add(QaPorts.MessageRef.user(target.id));
        for (QaAnswerVersionEntity answer : repo.answersByQuestion(target.id)) {
            dependencyRefs.add(QaPorts.MessageRef.assistant(answer.id));
        }
        Set<UUID> dependencyAttachments = new LinkedHashSet<>(boundAttachmentIds(session, ancestors));
        dependencyAttachments.addAll(inheritedIds);
        validateDependencies(actorId, session, dependencyRefs, dependencyAttachments);
        validateBudget(actorId, accessLevel);
        validateContext(session.id, historyRefs, prompt, newAttachmentIds);
        UUID newQuestionVersionId = UUID.randomUUID();
        UUID newAnswerVersionId = UUID.randomUUID();
        int versionNo = repo.maxQuestionVersionNo(session.id, target.questionId) + 1;
        QaQuestionVersionEntity question = QaQuestionVersionEntity.create(newQuestionVersionId,
                session.id, target.questionId, versionNo, target.parentAnswerId, prompt, now);
        repo.addQuestion(question);
        if (confirmed == null) {
            bindAttachmentIds(session.id, newQuestionVersionId, inheritedIds);
        } else {
            bindAttachments(session.id, newQuestionVersionId, confirmed);
        }
        QaAnswerVersionEntity answer = QaAnswerVersionEntity.create(newAnswerVersionId, session.id,
                newQuestionVersionId, 1, now);
        repo.addAnswer(answer);
        session.activeAnswerId = newAnswerVersionId;
        long revision = session.advanceHistory(now);
        List<QaPorts.MessageRef> orderedContext = new ArrayList<>(historyRefs);
        orderedContext.add(QaPorts.MessageRef.user(newQuestionVersionId));
        repo.flush();
        callIntake(intake, new QaPorts.NewGeneration(UUID.randomUUID(), session.id, actorId,
                accessLevel, newQuestionVersionId, newAnswerVersionId, command.requestId(),
                payloadHash, List.copyOf(orderedContext), snapshots.origin(session),
                now.plusMillis(generationDeadlineMs)));
        QaViews.SessionSnapshot snapshot = snapshots.snapshot(session, null, actorId);
        appendEvent(session, newAnswerVersionId, "path_changed", snapshot);
        return new QaViews.GenerationAccepted(newQuestionVersionId, newAnswerVersionId,
                Long.toString(revision), command.requestId(), "CURRENT", streamUrl(session.id),
                snapshot);
    }

    private QaViews.GenerationAccepted acceptRegenerate(UUID actorId, AccessLevel accessLevel,
            QaSessionEntity session, GenerationCommand command, String payloadHash,
            QaPorts.GenerationIntake intake, Instant now) {
        if (command.targetMessageId() == null) {
            throw QaFailure.input("targetMessageId");
        }
        if (command.text() != null || command.attachmentIds() != null) {
            throw QaFailure.input("targetMessageId");
        }
        QaAnswerVersionEntity targetAnswer = repo.findAnswerIncludingDeleted(session.id,
                command.targetMessageId()).orElse(null);
        if (targetAnswer == null) {
            if (repo.findQuestionIncludingDeleted(session.id, command.targetMessageId()).isPresent()) {
                throw new QaFailure(422, "INVALID_REQUEST", "目标消息不可重新生成。",
                        Map.of("fields", List.of("targetMessageId")));
            }
            throw QaFailure.notFound();
        }
        if (targetAnswer.deleted()) {
            throw QaFailure.notFound();
        }
        if (!targetAnswer.terminal()) {
            throw new QaFailure(422, "INVALID_REQUEST", "目标回答尚未结束。",
                    Map.of("fields", List.of("targetMessageId")));
        }
        QaQuestionVersionEntity targetQuestion = repo.findQuestionIncludingDeleted(session.id,
                targetAnswer.questionVersionId).filter(item -> !item.deleted())
                .orElseThrow(QaFailure::notFound);
        List<QaSnapshotAssembler.QaPathEntry> ancestors = ancestorsBefore(session, targetQuestion);
        List<UUID> targetAttachmentIds = repo.attachments(List.of(targetQuestion.id)).stream()
                .map(binding -> binding.attachmentId).toList();
        List<QaPorts.MessageRef> historyRefs = contextRefs(ancestors);
        List<QaPorts.MessageRef> dependencyRefs = new ArrayList<>(allRefs(ancestors));
        dependencyRefs.add(QaPorts.MessageRef.user(targetQuestion.id));
        dependencyRefs.add(QaPorts.MessageRef.assistant(targetAnswer.id));
        Set<UUID> dependencyAttachments = new LinkedHashSet<>(boundAttachmentIds(session, ancestors));
        dependencyAttachments.addAll(targetAttachmentIds);
        validateDependencies(actorId, session, dependencyRefs, dependencyAttachments);
        validateBudget(actorId, accessLevel);
        validateContext(session.id, historyRefs, targetQuestion.promptMarkdown,
                targetAttachmentIds);
        UUID newAnswerVersionId = UUID.randomUUID();
        int answerVersionNo = repo.maxAnswerVersionNo(targetQuestion.id) + 1;
        QaAnswerVersionEntity answer = QaAnswerVersionEntity.create(newAnswerVersionId, session.id,
                targetQuestion.id, answerVersionNo, now);
        repo.addAnswer(answer);
        session.activeAnswerId = newAnswerVersionId;
        long revision = session.advanceHistory(now);
        List<QaPorts.MessageRef> orderedContext = new ArrayList<>(historyRefs);
        orderedContext.add(QaPorts.MessageRef.user(targetQuestion.id));
        repo.flush();
        callIntake(intake, new QaPorts.NewGeneration(UUID.randomUUID(), session.id, actorId,
                accessLevel, targetQuestion.id, newAnswerVersionId, command.requestId(), payloadHash,
                List.copyOf(orderedContext), snapshots.origin(session),
                now.plusMillis(generationDeadlineMs)));
        QaViews.SessionSnapshot snapshot = snapshots.snapshot(session, null, actorId);
        appendEvent(session, newAnswerVersionId, "path_changed", snapshot);
        return new QaViews.GenerationAccepted(targetQuestion.id, newAnswerVersionId,
                Long.toString(revision), command.requestId(), "CURRENT", streamUrl(session.id),
                snapshot);
    }

    private List<QaSnapshotAssembler.QaPathEntry> ancestorsBefore(QaSessionEntity session,
            QaQuestionVersionEntity question) {
        List<QaSnapshotAssembler.QaPathEntry> reversed = new ArrayList<>();
        Set<UUID> seen = new HashSet<>();
        UUID cursor = question.parentAnswerId;
        while (cursor != null) {
            if (!seen.add(cursor)) {
                throw new IllegalStateException("QA question parent cycle detected");
            }
            QaAnswerVersionEntity answer = repo.findAnswerIncludingDeleted(session.id, cursor)
                    .filter(item -> !item.deleted()).orElseThrow(QaFailure::notFound);
            QaQuestionVersionEntity parent = repo.findQuestionIncludingDeleted(session.id,
                    answer.questionVersionId).filter(item -> !item.deleted())
                    .orElseThrow(QaFailure::notFound);
            reversed.add(new QaSnapshotAssembler.QaPathEntry(parent, answer));
            cursor = parent.parentAnswerId;
        }
        List<QaSnapshotAssembler.QaPathEntry> result = new ArrayList<>(reversed);
        Collections.reverse(result);
        return result;
    }

    private List<QaPorts.MessageRef> contextRefs(List<QaSnapshotAssembler.QaPathEntry> path) {
        List<QaPorts.MessageRef> refs = new ArrayList<>();
        for (QaSnapshotAssembler.QaPathEntry entry : path) {
            refs.add(QaPorts.MessageRef.user(entry.question().id));
            if ("COMPLETED".equals(entry.answer().state)) {
                refs.add(QaPorts.MessageRef.assistant(entry.answer().id));
            }
        }
        return refs;
    }

    private List<QaPorts.MessageRef> allRefs(List<QaSnapshotAssembler.QaPathEntry> path) {
        List<QaPorts.MessageRef> refs = new ArrayList<>();
        for (QaSnapshotAssembler.QaPathEntry entry : path) {
            refs.add(QaPorts.MessageRef.user(entry.question().id));
            refs.add(QaPorts.MessageRef.assistant(entry.answer().id));
        }
        return refs;
    }

    private Set<UUID> boundAttachmentIds(QaSessionEntity session,
            List<QaSnapshotAssembler.QaPathEntry> path) {
        Set<UUID> ids = new LinkedHashSet<>();
        List<UUID> questionIds = path.stream().map(entry -> entry.question().id).toList();
        for (QaQuestionAttachmentEntity binding : repo.attachments(questionIds)) {
            ids.add(binding.attachmentId);
        }
        return ids;
    }

    private List<UUID> normalizeAttachmentIds(List<UUID> raw) {
        if (raw == null) {
            return List.of();
        }
        List<UUID> result = new ArrayList<>();
        Set<UUID> seen = new HashSet<>();
        for (UUID id : raw) {
            if (id == null || !seen.add(id)) {
                throw QaFailure.input("attachmentIds");
            }
            result.add(id);
        }
        return result;
    }

    private List<QaPorts.AttachmentRef> requestAttachments(UUID actorId, QaSessionEntity session,
            List<UUID> attachmentIds) {
        if (attachmentIds.isEmpty()) {
            return List.of();
        }
        if (attachments == null) {
            throw QaFailure.unavailable();
        }
        List<QaPorts.AttachmentRef> refs = attachments.lockConfirmedInTx(actorId, session.id,
                attachmentIds);
        if (refs == null || refs.size() != attachmentIds.size()) {
            throw QaFailure.unavailable();
        }
        Map<UUID, QaPorts.AttachmentRef> byId = new HashMap<>();
        for (QaPorts.AttachmentRef ref : refs) {
            byId.put(ref.attachmentId(), ref);
        }
        List<QaPorts.AttachmentRef> ordered = new ArrayList<>();
        Instant now = Instant.now();
        for (UUID id : attachmentIds) {
            QaPorts.AttachmentRef ref = byId.get(id);
            if (ref == null || !ref.available()
                    || (ref.expiresAt() != null && !ref.expiresAt().isAfter(now))) {
                throw QaFailure.input("attachmentIds");
            }
            ordered.add(ref);
        }
        return ordered;
    }

    private void bindAttachments(UUID sessionId, UUID questionVersionId,
            List<QaPorts.AttachmentRef> refs) {
        for (int index = 0; index < refs.size(); index++) {
            repo.addAttachment(QaQuestionAttachmentEntity.create(sessionId, questionVersionId,
                    refs.get(index).attachmentId(), index));
        }
    }

    private void bindAttachmentIds(UUID sessionId, UUID questionVersionId, List<UUID> ids) {
        for (int index = 0; index < ids.size(); index++) {
            repo.addAttachment(QaQuestionAttachmentEntity.create(sessionId, questionVersionId,
                    ids.get(index), index));
        }
    }

    private void validateDependencies(UUID actorId, QaSessionEntity session,
            List<QaPorts.MessageRef> refs, Set<UUID> attachmentIds) {
        if (dependencies == null) {
            throw QaFailure.unavailable();
        }
        QaPorts.DependencyResult result = dependencies.validate(actorId, session.id, refs,
                attachmentIds);
        if (result == null || result.state() == QaPorts.DependencyState.UNAVAILABLE) {
            throw QaFailure.unavailable();
        }
        if (result.state() == QaPorts.DependencyState.INVALID) {
            archive(session, result.reason(), actorId);
        }
    }

    private void archive(QaSessionEntity session, String reason, UUID actorId) {
        Instant now = Instant.now();
        session.archive(now, reason == null || reason.isBlank() ? "DEPENDENCY_INVALID" : reason);
        session.advanceHistory(now);
        repo.flush();
        QaViews.SessionSnapshot snapshot = snapshots.snapshot(session, null, actorId);
        appendEvent(session, null, "path_changed", snapshot);
        throw new QaArchivedFailure(snapshot);
    }

    private void validateBudget(UUID actorId, AccessLevel accessLevel) {
        if (budgetPrecheck == null) {
            throw QaFailure.unavailable();
        }
        QaPorts.BudgetResult result = budgetPrecheck.precheck(actorId, accessLevel);
        if (result == null || result.state() == QaPorts.BudgetState.UNAVAILABLE) {
            throw QaFailure.unavailable();
        }
        if (result.state() == QaPorts.BudgetState.EXHAUSTED) {
            throw QaFailure.budgetExhausted(result.retryAfterSeconds());
        }
        if (result.state() == QaPorts.BudgetState.CONCURRENCY_LIMITED) {
            throw QaFailure.budgetConcurrencyLimited();
        }
    }

    private void validateContext(UUID sessionId, List<QaPorts.MessageRef> historyRefs,
            String pendingText, List<UUID> pendingAttachmentIds) {
        if (contextMeter == null) {
            throw QaFailure.contextCountUnavailable();
        }
        QaViews.ContextUsage usage = contextMeter.measure(sessionId, historyRefs, pendingText,
                pendingAttachmentIds);
        if (usage == null || "UNAVAILABLE".equals(usage.countKind())
                || usage.usedInputTokens() == null || usage.effectiveInputLimitTokens() == null) {
            throw QaFailure.contextCountUnavailable();
        }
        if (usage.usedInputTokens() > usage.effectiveInputLimitTokens()) {
            throw QaFailure.contextLimitExceeded();
        }
    }

    private void callIntake(QaPorts.GenerationIntake intake, QaPorts.NewGeneration generation) {
        QaPorts.GenerationHandle handle = intake.createInTx(generation);
        if (handle == null) {
            throw QaFailure.unavailable();
        }
    }

    private void publishActivity(QaQuestionActivityEntity activity) {
        if (activityPublisher != null) {
            activityPublisher.publish(activity.view());
        }
    }

    private void appendEvent(QaSessionEntity session, UUID answerVersionId, String eventType,
            Object payload) {
        if (eventPort != null) {
            eventPort.appendInTx(session.id, answerVersionId, eventType, payload);
        }
    }

    private String streamUrl(UUID sessionId) {
        return "/api/v1/qa/sessions/" + sessionId + "/events";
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

    private QaPorts.GenerationIntake requireIntake() {
        if (generationIntake == null) {
            throw QaFailure.unavailable();
        }
        return generationIntake;
    }

    private QaSessionEntity lockOwned(UUID actorId, UUID sessionId) {
        QaSessionEntity session = repo.findSessionForUpdate(sessionId)
                .orElseThrow(QaFailure::notFound);
        if (!session.ownedBy(actorId) || session.deletedAt != null) {
            throw QaFailure.notFound();
        }
        return session;
    }

    private static long parseRevision(String raw, String field) {
        if (raw == null || !raw.matches("[0-9]{1,18}")) {
            throw QaFailure.input(field);
        }
        return Long.parseLong(raw);
    }

    private static Operation parseOperation(String raw) {
        if (raw == null || raw.isBlank()) {
            throw QaFailure.input("operation");
        }
        try {
            return Operation.valueOf(raw);
        } catch (IllegalArgumentException invalid) {
            throw QaFailure.input("operation");
        }
    }

    private static String payloadHash(GenerationCommand command, Operation operation) {
        StringBuilder canonical = new StringBuilder();
        appendField(canonical, operation.name());
        appendField(canonical, command.targetMessageId() == null
                ? "" : command.targetMessageId().toString());
        appendField(canonical, command.text() == null ? "\u0000" : command.text());
        if (command.attachmentIds() == null) {
            appendField(canonical, "\u0000");
        } else {
            appendField(canonical, "LIST");
            for (UUID id : command.attachmentIds()) {
                appendField(canonical, id == null ? "\u0000" : id.toString());
            }
        }
        if (command.base() == null) {
            appendField(canonical, "\u0000");
        } else {
            appendField(canonical, "BASE");
            appendField(canonical, command.base().tailAnswerVersionId() == null ? "\u0000"
                    : command.base().tailAnswerVersionId().toString());
            appendField(canonical, command.base().historyRevision() == null ? "\u0000"
                    : command.base().historyRevision());
        }
        try {
            MessageDigest digest = MessageDigest.getInstance("SHA-256");
            return HexFormat.of().formatHex(digest.digest(
                    canonical.toString().getBytes(StandardCharsets.UTF_8)));
        } catch (NoSuchAlgorithmException failure) {
            throw new IllegalStateException("SHA-256 is unavailable", failure);
        }
    }

    private static void appendField(StringBuilder target, String value) {
        target.append(value.length()).append(':').append(value).append(';');
    }

    private enum Operation { ASK, EDIT, REGENERATE }
}
