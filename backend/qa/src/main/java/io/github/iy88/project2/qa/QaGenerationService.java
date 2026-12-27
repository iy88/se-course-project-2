package io.github.iy88.project2.qa;

import io.github.iy88.project2.core.security.access.AccessLevel;
import io.github.iy88.project2.qa.QaGenerationPlanner.AskPlan;
import io.github.iy88.project2.qa.QaGenerationPlanner.EditPlan;
import io.github.iy88.project2.qa.QaGenerationPlanner.RegeneratePlan;
import io.github.iy88.project2.qa.QaSessionService.GenerationBase;
import io.github.iy88.project2.qa.QaSessionService.GenerationCommand;
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Service;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.support.TransactionTemplate;

import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.time.Instant;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.HexFormat;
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
    private final QaGenerationPlanner planner;
    private final QaPorts.Attachments attachments;
    private final QaPorts.DependencyAccess dependencies;
    private final QaPorts.GenerationIntake generationIntake;
    private final QaPorts.BudgetPrecheck budgetPrecheck;
    private final QaPorts.ContextMeter contextMeter;
    private final QaPorts.QaEventPort eventPort;
    private final QaPorts.ActivityPublisher activityPublisher;
    private final TransactionTemplate writeTx;
    private final TransactionTemplate readTx;
    private final long generationDeadlineMs;
    private final QaGenerationOptions.Policy optionsPolicy;

    @Autowired
    QaGenerationService(QaRepository repo, QaSnapshotAssembler snapshots,
            ObjectProvider<QaPorts.Attachments> attachments,
            ObjectProvider<QaPorts.DependencyAccess> dependencies,
            ObjectProvider<QaPorts.GenerationIntake> generationIntake,
            ObjectProvider<QaPorts.BudgetPrecheck> budgetPrecheck,
            ObjectProvider<QaPorts.ContextMeter> contextMeter,
            ObjectProvider<QaPorts.QaEventPort> eventPort,
            ObjectProvider<QaPorts.ActivityPublisher> activityPublisher,
            ObjectProvider<QaGenerationOptions.Policy> optionsPolicies,
            PlatformTransactionManager transactionManager,
            @Value("${QA_GENERATION_DEADLINE_MS:180000}") long generationDeadlineMs) {
        if (generationDeadlineMs <= 0) {
            throw new IllegalArgumentException("QA_GENERATION_DEADLINE_MS must be positive");
        }
        this.repo = repo;
        this.snapshots = snapshots;
        this.planner = new QaGenerationPlanner(repo, snapshots);
        this.attachments = attachments.getIfAvailable();
        this.dependencies = dependencies.getIfAvailable();
        this.generationIntake = generationIntake.getIfAvailable();
        this.budgetPrecheck = budgetPrecheck.getIfAvailable();
        this.contextMeter = contextMeter.getIfAvailable();
        this.eventPort = eventPort.getIfAvailable();
        this.activityPublisher = activityPublisher.getIfAvailable();
        this.writeTx = new TransactionTemplate(transactionManager);
        this.readTx = new TransactionTemplate(transactionManager);
        this.readTx.setReadOnly(true);
        this.generationDeadlineMs = generationDeadlineMs;
        this.optionsPolicy = optionsPolicies.getIfAvailable(QaGenerationOptions.Policy::unverifiedModel);
    }

    QaViews.GenerationAccepted acceptGeneration(UUID actorId, AccessLevel accessLevel,
            UUID sessionId, GenerationCommand command) {
        if (command == null || command.requestId() == null) {
            throw QaFailure.input("requestId");
        }
        Operation operation = parseOperation(command.operation());
        validateVariant(command, operation);
        QaGenerationOptions.Request requestedOptions = command.options() == null
                ? QaGenerationOptions.Request.defaults() : command.options();
        for (int attempt = 0; attempt < 2; attempt++) {
            Preflight preflight = preparePreflight(actorId, sessionId, command, operation);
            QaPorts.ProbeStamp stamp = probe(preflight);
            try {
                Outcome outcome = AcceptanceTransaction.execute(writeTx, () -> acceptInTx(actorId, accessLevel,
                        sessionId, command, operation, requestedOptions, preflight, stamp));
                if (outcome == null) {
                    throw QaFailure.unavailable();
                }
                if (outcome.archived() != null) {
                    throw new QaArchivedFailure(outcome.archived());
                }
                return outcome.accepted();
            } catch (AcceptanceTransaction.RolledBackConflict conflict) {
                conflict.awaitRetry(attempt);
            } catch (RetryPreflight retry) {
                if (attempt == 1) {
                    throw retry.failure();
                }
            }
        }
        throw new IllegalStateException("QA acceptance retry loop exhausted");
    }

    private Preflight preparePreflight(UUID actorId, UUID sessionId, GenerationCommand command,
            Operation operation) {
        try {
            Preflight prepared = readTx.execute(
                    status -> planPreflight(actorId, sessionId, command, operation));
            return prepared == null ? Preflight.NONE : prepared;
        } catch (QaFailure invalid) {
            return Preflight.NONE;
        }
    }

    private Preflight planPreflight(UUID actorId, UUID sessionId, GenerationCommand command,
            Operation operation) {
        QaSessionEntity session = repo.preflightSession(sessionId, actorId).orElse(null);
        if (session == null || generationIntake == null) {
            return Preflight.NONE;
        }
        var admission = generationIntake.admissionInTx(sessionId, command.requestId());
        if (admission.receipt().isPresent() || admission.active() || processingAnswerId(session) != null) {
            return Preflight.NONE;
        }
        return switch (operation) {
            case ASK -> {
                AskPlan plan = planner.planAsk(session, actorId, command);
                yield new Preflight(plan.dependencySet(), plan.lockedAttachmentIds());
            }
            case EDIT -> {
                EditPlan plan = planner.planEdit(session, actorId, command);
                yield new Preflight(plan.dependencySet(), plan.lockedAttachmentIds());
            }
            case REGENERATE -> {
                RegeneratePlan plan = planner.planRegenerate(session, actorId, command);
                yield new Preflight(plan.dependencySet(), List.of());
            }
        };
    }

    private QaPorts.ProbeStamp probe(Preflight preflight) {
        if (preflight.dependencySet() == null) {
            return null;
        }
        if (dependencies == null) {
            throw QaFailure.unavailable();
        }
        QaPorts.ProbeStamp stamp = dependencies.probe(preflight.dependencySet());
        if (stamp == null) {
            throw QaFailure.unavailable();
        }
        return stamp;
    }

    private Outcome acceptInTx(UUID actorId, AccessLevel accessLevel, UUID sessionId,
            GenerationCommand command, Operation operation,
            QaGenerationOptions.Request requestedOptions,
            Preflight preflight, QaPorts.ProbeStamp stamp) {
        QaPorts.GenerationIntake intake = requireIntake();
        // Replay reads the receipt before touching attachment/source locks or busy state.
        repo.findSession(sessionId)
                .filter(item -> item.ownedBy(actorId) && item.deletedAt == null)
                .orElseThrow(QaFailure::notFound);
        Optional<QaPorts.GenerationHandle> early = intake.findByRequest(sessionId,
                command.requestId());
        if (early.isPresent()) {
            QaSessionEntity session = lockOwned(actorId, sessionId);
            return Outcome.accepted(verifyAndReplay(session, early.get(), command, operation,
                    requestedOptions, actorId));
        }
        if (preflight.dependencySet() != null) {
            dependencies.lockSourcesInTx(stamp, List.of());
        }
        QaSessionEntity session = lockOwned(actorId, sessionId);
        var admission = intake.admissionInTx(sessionId, command.requestId());
        Optional<QaPorts.GenerationHandle> existing = admission.receipt();
        if (existing.isPresent()) {
            return Outcome.accepted(verifyAndReplay(session, existing.get(), command, operation,
                    requestedOptions, actorId));
        }
        if (session.archivedAt != null) {
            throw QaFailure.sessionArchived(snapshots.snapshot(session, null, actorId));
        }
        UUID processing = processingAnswerId(session);
        if (admission.active() || processing != null) {
            throw QaFailure.generationInProgress(processing);
        }
        PlannedOperation planned = currentPlan(actorId, session, command, operation, preflight,
                stamp);
        List<QaPorts.AttachmentRef> confirmed = lockRequestedAttachments(actorId, sessionId,
                planned.lockedAttachmentIds(), planned.dependencySet().newAttachmentIds());
        QaGenerationOptions.Resolved resolvedOptions = QaGenerationOptions.resolve(requestedOptions,
                optionsPolicy);
        String payloadHash = QaGenerationOptions.semanticPayloadHash(
                payloadHash(command, operation), resolvedOptions);
        QaPorts.DependencyResult dependency = validateLockedDependencies(
                planned.dependencySet(), stamp);
        if (dependency.state() == QaPorts.DependencyState.INVALID) {
            return Outcome.archived(archive(session, dependency.reason(), actorId));
        }
        Instant now = Instant.now();
        return switch (operation) {
            case ASK -> Outcome.accepted(acceptAsk(actorId, accessLevel, session, command,
                    payloadHash, resolvedOptions, planned.ask(), confirmed, intake, now));
            case EDIT -> Outcome.accepted(acceptEdit(actorId, accessLevel, session, command,
                    payloadHash, resolvedOptions, planned.edit(), confirmed, intake, now));
            case REGENERATE -> Outcome.accepted(acceptRegenerate(actorId, accessLevel, session,
                    command, payloadHash, resolvedOptions, planned.regenerate(), intake, now));
        };
    }

    private QaViews.GenerationAccepted verifyAndReplay(QaSessionEntity session,
            QaPorts.GenerationHandle handle, GenerationCommand command, Operation operation,
            QaGenerationOptions.Request requestedOptions, UUID actorId) {
        QaGenerationOptions.Resolved stored = handle.options();
        if (!requestedOptions.equals(stored.requested())) {
            throw QaFailure.requestIdReused();
        }
        String expectedHash = QaGenerationOptions.semanticPayloadHash(
                payloadHash(command, operation), stored);
        if (!Objects.equals(handle.payloadHash(), expectedHash)) {
            throw QaFailure.requestIdReused();
        }
        return replay(session, handle, expectedHash, command.requestId(), actorId);
    }

    private PlannedOperation currentPlan(UUID actorId, QaSessionEntity session,
            GenerationCommand command, Operation operation, Preflight preflight,
            QaPorts.ProbeStamp stamp) {
        PlannedOperation plan = switch (operation) {
            case ASK -> {
                AskPlan ask = planner.planAsk(session, actorId, command);
                yield new PlannedOperation(ask, null, null, ask.dependencySet(),
                        ask.lockedAttachmentIds());
            }
            case EDIT -> {
                EditPlan edit = planner.planEdit(session, actorId, command);
                yield new PlannedOperation(null, edit, null, edit.dependencySet(),
                        edit.lockedAttachmentIds());
            }
            case REGENERATE -> {
                RegeneratePlan regenerate = planner.planRegenerate(session, actorId, command);
                yield new PlannedOperation(null, null, regenerate, regenerate.dependencySet(),
                        List.of());
            }
        };
        if (preflight.dependencySet() == null || stamp == null
                || !preflight.dependencySet().equals(plan.dependencySet())
                || !preflight.lockedAttachmentIds().equals(plan.lockedAttachmentIds())) {
            throw new RetryPreflight(
                    QaFailure.historyChanged(snapshots.snapshot(session, null, actorId)));
        }
        return plan;
    }

    private QaPorts.DependencyResult validateLockedDependencies(QaPorts.DependencySet set,
            QaPorts.ProbeStamp stamp) {
        if (dependencies == null) {
            throw QaFailure.unavailable();
        }
        if (stamp.newAttachmentStorageMissing()) {
            throw new QaFailure(410, "ATTACHMENT_MISSING", "附件原件缺失，请重新上传。");
        }
        QaPorts.DependencyResult result = dependencies.validateLockedDependenciesInTx(set, stamp);
        if (result == null || result.state() == null
                || result.state() == QaPorts.DependencyState.UNAVAILABLE) {
            throw QaFailure.unavailable();
        }
        if (result.state() == QaPorts.DependencyState.INVALID
                && QaPorts.DependencyResult.NEW_ATTACHMENT_UNAVAILABLE.equals(result.reason())) {
            throw new QaFailure(410, "ATTACHMENT_EXPIRED", "文件已过期。");
        }
        return result;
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
                currentPath ? null : current, QaGenerationOptions.view(handle.options()));
    }

    private QaViews.GenerationAccepted acceptAsk(UUID actorId, AccessLevel accessLevel,
            QaSessionEntity session, GenerationCommand command, String payloadHash,
            QaGenerationOptions.Resolved resolvedOptions, AskPlan plan,
            List<QaPorts.AttachmentRef> confirmed,
            QaPorts.GenerationIntake intake, Instant now) {
        validateBudget(actorId, accessLevel);
        validateContext(session.id, plan.historyRefs(), plan.prompt(), plan.attachmentIds(),
                resolvedOptions.effective());
        UUID questionId = UUID.randomUUID();
        UUID questionVersionId = UUID.randomUUID();
        UUID answerVersionId = UUID.randomUUID();
        QaQuestionVersionEntity question = QaQuestionVersionEntity.create(questionVersionId,
                session.id, questionId, 1, session.activeAnswerId, plan.prompt(), now);
        repo.addQuestion(question);
        var newBindings = bindAttachments(session.id, questionVersionId, confirmed);
        QaAnswerVersionEntity answer = QaAnswerVersionEntity.create(answerVersionId, session.id,
                questionVersionId, 1, now);
        repo.addAnswer(answer);
        session.activeAnswerId = answerVersionId;
        long revision = session.advanceHistory(now);
        List<QaPorts.MessageRef> orderedContext = new ArrayList<>(plan.historyRefs());
        orderedContext.add(QaPorts.MessageRef.user(questionVersionId));
        repo.flush();
        QaPorts.GenerationHandle handle = callIntake(intake, new QaPorts.NewGeneration(UUID.randomUUID(),
                session.id, actorId, accessLevel, questionVersionId, answerVersionId, command.requestId(),
                payloadHash, List.copyOf(orderedContext), snapshots.origin(session),
                now.plusMillis(generationDeadlineMs), resolvedOptions.requested()));
        QaQuestionActivityEntity activity = QaQuestionActivityEntity.create(UUID.randomUUID(),
                actorId, accessLevel.name(), accessLevel == AccessLevel.STUDENT, session.id,
                questionId, questionVersionId, session.courseId, session.sectionId,
                session.materialVersionId, now);
        repo.addActivity(activity);
        publishActivity(activity);
        QaViews.SessionSnapshot snapshot = snapshots.afterAsk(session, actorId, plan.activePath(),
                plan.historyBindings(), new QaSnapshotAssembler.QaPathEntry(question, answer), newBindings);
        appendEvent(session, answerVersionId, "path_changed", snapshot);
        return new QaViews.GenerationAccepted(questionVersionId, answerVersionId,
                Long.toString(revision), command.requestId(), plan.sync(), streamUrl(session.id),
                "REFRESH_REQUIRED".equals(plan.sync()) ? snapshot : null,
                QaGenerationOptions.view(handle.options()));
    }

    private QaViews.GenerationAccepted acceptEdit(UUID actorId, AccessLevel accessLevel,
            QaSessionEntity session, GenerationCommand command, String payloadHash,
            QaGenerationOptions.Resolved resolvedOptions, EditPlan plan,
            List<QaPorts.AttachmentRef> confirmed,
            QaPorts.GenerationIntake intake, Instant now) {
        validateBudget(actorId, accessLevel);
        validateContext(session.id, plan.historyRefs(), plan.prompt(),
                plan.pendingAttachmentIds(), resolvedOptions.effective());
        UUID newQuestionVersionId = UUID.randomUUID();
        UUID newAnswerVersionId = UUID.randomUUID();
        QaQuestionVersionEntity question = QaQuestionVersionEntity.create(newQuestionVersionId,
                session.id, plan.questionId(), plan.versionNo(), plan.parentAnswerId(),
                plan.prompt(), now);
        repo.addQuestion(question);
        if (plan.inheritAttachments()) {
            bindAttachmentIds(session.id, newQuestionVersionId, plan.inheritedIds());
        } else {
            bindAttachments(session.id, newQuestionVersionId, confirmed);
        }
        QaAnswerVersionEntity answer = QaAnswerVersionEntity.create(newAnswerVersionId, session.id,
                newQuestionVersionId, 1, now);
        repo.addAnswer(answer);
        session.activeAnswerId = newAnswerVersionId;
        long revision = session.advanceHistory(now);
        List<QaPorts.MessageRef> orderedContext = new ArrayList<>(plan.historyRefs());
        orderedContext.add(QaPorts.MessageRef.user(newQuestionVersionId));
        repo.flush();
        QaPorts.GenerationHandle handle = callIntake(intake, new QaPorts.NewGeneration(UUID.randomUUID(),
                session.id, actorId, accessLevel, newQuestionVersionId, newAnswerVersionId,
                command.requestId(), payloadHash, List.copyOf(orderedContext), snapshots.origin(session),
                now.plusMillis(generationDeadlineMs), resolvedOptions.requested()));
        QaViews.SessionSnapshot snapshot = snapshots.snapshot(session, null, actorId);
        appendEvent(session, newAnswerVersionId, "path_changed", snapshot);
        return new QaViews.GenerationAccepted(newQuestionVersionId, newAnswerVersionId,
                Long.toString(revision), command.requestId(), "CURRENT", streamUrl(session.id),
                snapshot, QaGenerationOptions.view(handle.options()));
    }

    private QaViews.GenerationAccepted acceptRegenerate(UUID actorId, AccessLevel accessLevel,
            QaSessionEntity session, GenerationCommand command, String payloadHash,
            QaGenerationOptions.Resolved resolvedOptions, RegeneratePlan plan,
            QaPorts.GenerationIntake intake, Instant now) {
        validateBudget(actorId, accessLevel);
        validateContext(session.id, plan.historyRefs(), plan.prompt(),
                plan.targetAttachmentIds(), resolvedOptions.effective());
        UUID newAnswerVersionId = UUID.randomUUID();
        QaAnswerVersionEntity answer = QaAnswerVersionEntity.create(newAnswerVersionId, session.id,
                plan.questionId(), plan.answerVersionNo(), now);
        repo.addAnswer(answer);
        session.activeAnswerId = newAnswerVersionId;
        long revision = session.advanceHistory(now);
        List<QaPorts.MessageRef> orderedContext = new ArrayList<>(plan.historyRefs());
        orderedContext.add(QaPorts.MessageRef.user(plan.questionId()));
        repo.flush();
        QaPorts.GenerationHandle handle = callIntake(intake, new QaPorts.NewGeneration(UUID.randomUUID(),
                session.id, actorId, accessLevel, plan.questionId(), newAnswerVersionId, command.requestId(),
                payloadHash, List.copyOf(orderedContext), snapshots.origin(session),
                now.plusMillis(generationDeadlineMs), resolvedOptions.requested()));
        QaViews.SessionSnapshot snapshot = snapshots.snapshot(session, null, actorId);
        appendEvent(session, newAnswerVersionId, "path_changed", snapshot);
        return new QaViews.GenerationAccepted(plan.questionId(), newAnswerVersionId,
                Long.toString(revision), command.requestId(), "CURRENT", streamUrl(session.id),
                snapshot, QaGenerationOptions.view(handle.options()));
    }

    private List<QaPorts.AttachmentRef> lockRequestedAttachments(UUID actorId, UUID sessionId,
            List<UUID> attachmentIds, Set<UUID> newAttachmentIds) {
        if (attachmentIds == null || attachmentIds.isEmpty()) {
            return List.of();
        }
        if (attachments == null) {
            throw QaFailure.unavailable();
        }
        List<QaPorts.AttachmentRef> refs = attachments.lockConfirmedInTx(actorId, sessionId,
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
            if (ref == null) {
                throw QaFailure.unavailable();
            }
            if (newAttachmentIds.contains(id) && ref.missing()) {
                throw new QaFailure(410, "ATTACHMENT_MISSING", "附件原件缺失，请重新上传。");
            }
            if (newAttachmentIds.contains(id) && (!ref.available()
                    || (ref.expiresAt() != null && !ref.expiresAt().isAfter(now)))) {
                throw new QaFailure(410, "ATTACHMENT_EXPIRED", "文件已过期。");
            }
            ordered.add(ref);
        }
        return ordered;
    }

    private List<QaQuestionAttachmentEntity> bindAttachments(UUID sessionId, UUID questionVersionId,
            List<QaPorts.AttachmentRef> refs) {
        List<QaQuestionAttachmentEntity> bindings = new ArrayList<>(refs.size());
        for (int index = 0; index < refs.size(); index++) {
            var binding = QaQuestionAttachmentEntity.create(sessionId, questionVersionId,
                    refs.get(index).attachmentId(), index);
            repo.addAttachment(binding);
            bindings.add(binding);
        }
        return bindings;
    }

    private void bindAttachmentIds(UUID sessionId, UUID questionVersionId, List<UUID> ids) {
        for (int index = 0; index < ids.size(); index++) {
            repo.addAttachment(QaQuestionAttachmentEntity.create(sessionId, questionVersionId,
                    ids.get(index), index));
        }
    }

    private QaViews.SessionSnapshot archive(QaSessionEntity session, String reason, UUID actorId) {
        Instant now = Instant.now();
        session.archive(now, reason == null || reason.isBlank() ? "DEPENDENCY_INVALID" : reason);
        session.advanceHistory(now);
        repo.flush();
        QaViews.SessionSnapshot snapshot = snapshots.snapshot(session, null, actorId);
        appendEvent(session, null, "path_changed", snapshot);
        return snapshot;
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
            String pendingText, List<UUID> pendingAttachmentIds, QaGenerationOptions.Effective options) {
        if (contextMeter == null) {
            throw QaFailure.contextCountUnavailable();
        }
        QaPorts.ContextPreflight preflight = contextMeter.preflight(sessionId, historyRefs, pendingText,
                pendingAttachmentIds);
        if (preflight == null
                || preflight.disposition() == QaPorts.ContextPreflightDisposition.UNAVAILABLE) {
            throw QaFailure.contextCountUnavailable();
        }
        QaViews.ContextUsage usage = preflight.usage();
        if (usage == null || usage.usedInputTokens() == null
                || usage.effectiveInputLimitTokens() == null) {
            throw QaFailure.contextCountUnavailable();
        }
        Long limit = !options.providerEnableThinking()
                && usage.nonThinkingInputLimitTokens() != null
                ? usage.nonThinkingInputLimitTokens() : usage.effectiveInputLimitTokens();
        if (usage.usedInputTokens() > limit) {
            throw QaFailure.contextLimitExceeded();
        }
    }

    private QaPorts.GenerationHandle callIntake(QaPorts.GenerationIntake intake,
            QaPorts.NewGeneration generation) {
        QaPorts.GenerationHandle handle = intake.createInTx(generation);
        if (handle == null) {
            throw QaFailure.unavailable();
        }
        return handle;
    }

    private void publishActivity(QaQuestionActivityEntity activity) {
        if (activityPublisher == null) {
            throw QaFailure.unavailable();
        }
        activityPublisher.publish(activity.view());
    }

    private void appendEvent(QaSessionEntity session, UUID answerVersionId, String eventType,
            Object payload) {
        if (eventPort == null) {
            throw QaFailure.unavailable();
        }
        eventPort.appendInTx(session.id, answerVersionId, eventType, payload);
    }

    private String streamUrl(UUID sessionId) {
        return "/api/v1/qa/sessions/" + sessionId + "/events";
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

    private static void validateVariant(GenerationCommand command, Operation operation) {
        switch (operation) {
            case ASK -> {
                if (command.targetMessageId() != null) {
                    throw QaFailure.input("targetMessageId");
                }
                if (command.base() == null) {
                    throw QaFailure.input("base");
                }
            }
            case EDIT -> {
                if (command.base() != null) {
                    throw QaFailure.input("base");
                }
                if (command.targetMessageId() == null) {
                    throw QaFailure.input("targetMessageId");
                }
            }
            case REGENERATE -> {
                if (command.base() != null) {
                    throw QaFailure.input("base");
                }
                if (command.targetMessageId() == null) {
                    throw QaFailure.input("targetMessageId");
                }
                if (command.text() != null || command.attachmentIds() != null) {
                    throw QaFailure.input("targetMessageId");
                }
            }
        }
    }

    private static String payloadHash(GenerationCommand command, Operation operation) {
        StringBuilder canonical = new StringBuilder();
        appendField(canonical, operation.name());
        switch (operation) {
            case ASK -> {
                appendField(canonical, command.text() == null ? "" : command.text());
                appendAttachments(canonical,
                        command.attachmentIds() == null ? List.of() : command.attachmentIds());
                appendBase(canonical, command.base());
            }
            case EDIT -> {
                appendField(canonical, command.targetMessageId().toString());
                appendField(canonical, command.text() == null ? "" : command.text());
                if (command.attachmentIds() == null) {
                    appendField(canonical, "\u0000");
                } else {
                    appendAttachments(canonical, command.attachmentIds());
                }
            }
            case REGENERATE -> appendField(canonical, command.targetMessageId().toString());
        }
        try {
            MessageDigest digest = MessageDigest.getInstance("SHA-256");
            return HexFormat.of().formatHex(digest.digest(
                    canonical.toString().getBytes(StandardCharsets.UTF_8)));
        } catch (NoSuchAlgorithmException failure) {
            throw new IllegalStateException("SHA-256 is unavailable", failure);
        }
    }

    private static void appendAttachments(StringBuilder canonical, List<UUID> attachmentIds) {
        appendField(canonical, "LIST");
        for (UUID id : attachmentIds) {
            appendField(canonical, id == null ? "\u0000" : id.toString());
        }
    }

    private static void appendBase(StringBuilder canonical, GenerationBase base) {
        if (base == null) {
            appendField(canonical, "\u0000");
            return;
        }
        appendField(canonical, "BASE");
        appendField(canonical, base.tailAnswerVersionId() == null ? "\u0000"
                : base.tailAnswerVersionId().toString());
        appendField(canonical, canonicalRevision(base.historyRevision()));
    }

    private static String canonicalRevision(String raw) {
        if (raw == null) {
            return "\u0000";
        }
        if (raw.matches("[0-9]{1,18}")) {
            return Long.toString(Long.parseLong(raw));
        }
        return raw;
    }

    private static void appendField(StringBuilder target, String value) {
        target.append(value.length()).append(':').append(value).append(';');
    }

    private record Preflight(QaPorts.DependencySet dependencySet,
            List<UUID> lockedAttachmentIds) {
        static final Preflight NONE = new Preflight(null, List.of());
    }

    private record PlannedOperation(AskPlan ask, EditPlan edit, RegeneratePlan regenerate,
            QaPorts.DependencySet dependencySet, List<UUID> lockedAttachmentIds) {
    }

    private record Outcome(QaViews.GenerationAccepted accepted,
            QaViews.SessionSnapshot archived) {
        static Outcome accepted(QaViews.GenerationAccepted accepted) {
            return new Outcome(accepted, null);
        }

        static Outcome archived(QaViews.SessionSnapshot archived) {
            return new Outcome(null, archived);
        }
    }

    private static final class RetryPreflight extends RuntimeException {
        private final QaFailure failure;

        RetryPreflight(QaFailure failure) {
            super(null, null, false, false);
            this.failure = failure;
        }

        QaFailure failure() {
            return failure;
        }
    }

    private enum Operation { ASK, EDIT, REGENERATE }
}
