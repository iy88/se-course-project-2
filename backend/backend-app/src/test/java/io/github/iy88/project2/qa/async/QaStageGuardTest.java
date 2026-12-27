package io.github.iy88.project2.qa.async;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.catchThrowable;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.doThrow;
import static org.mockito.Mockito.inOrder;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

import io.github.iy88.project2.contracts.course.EvidenceSearchPort;
import io.github.iy88.project2.core.async.transaction.TransactionRunner;
import io.github.iy88.project2.core.security.access.AccessLevel;
import io.github.iy88.project2.qa.QaGenerationOptions;
import io.github.iy88.project2.qa.QaPorts;
import io.github.iy88.project2.qa.generation.GenerationStage;
import io.github.iy88.project2.qa.generation.GenerationState;
import io.github.iy88.project2.qa.generation.GenerationWorkFailure;
import io.github.iy88.project2.qa.generation.QaGenerationEntity;
import io.github.iy88.project2.qa.generation.QaGenerationModelStageEntity;
import io.github.iy88.project2.qa.generation.QaGenerationModelStageRepository;
import io.github.iy88.project2.qa.generation.QaGenerationRepository;
import io.github.iy88.project2.qa.generation.QaGenerationTopology;
import io.github.iy88.project2.qa.rag.RagPipeline;
import java.time.Clock;
import java.time.Instant;
import java.time.ZoneOffset;
import java.util.List;
import java.util.Optional;
import java.util.Set;
import java.util.UUID;
import java.util.function.Supplier;
import org.assertj.core.api.ThrowableAssert.ThrowingCallable;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.mockito.InOrder;

class QaStageGuardTest {
    private static final Instant NOW = Instant.parse("2026-12-08T00:00:00Z");
    private static final Clock CLOCK = Clock.fixed(NOW, ZoneOffset.UTC);
    private static final QaGenerationOptions.Resolved DEFAULT_OPTIONS = QaGenerationOptions.resolve(
            QaGenerationOptions.Request.defaults(), QaGenerationOptions.Policy.dashScopeVerified());

    private final TransactionRunner transactions = Supplier::get;
    private final QaGenerationRepository generations = mock(QaGenerationRepository.class);
    private final QaGenerationModelStageRepository stageStore =
            mock(QaGenerationModelStageRepository.class);
    private final QaPorts.QaMutationPort mutations = mock(QaPorts.QaMutationPort.class);
    private final QaPorts.QaReadPort reads = mock(QaPorts.QaReadPort.class);
    private final QaPorts.DependencyAccess dependencies = mock(QaPorts.DependencyAccess.class);
    private final RagPipeline ragPipeline = mock(RagPipeline.class);
    private final QaStageGuard guard = new QaStageGuard(transactions, generations, stageStore,
            mutations, reads, dependencies, ragPipeline, CLOCK);

    private UUID sessionId;
    private UUID actorId;
    private UUID questionId;
    private UUID answerId;
    private UUID taskId;
    private UUID itemId;
    private QaGenerationEntity generation;
    private QaGenerationModelStageEntity stage;
    private QaStageClaim claim;
    private QaPorts.DependencySet dependencySet;
    private QaPorts.ProbeStamp stamp;
    private QaPorts.FrozenPath path;
    private EvidenceSearchPort.Revalidation evidenceRevalidation;

    @BeforeEach
    void setUp() {
        sessionId = UUID.randomUUID();
        actorId = UUID.randomUUID();
        questionId = UUID.randomUUID();
        answerId = UUID.randomUUID();
        taskId = UUID.randomUUID();
        itemId = UUID.randomUUID();
        UUID requestId = UUID.randomUUID();
        generation = QaGenerationEntity.queued(UUID.randomUUID(), sessionId, questionId, answerId,
                actorId, AccessLevel.STUDENT, requestId, "hash", NOW.plusSeconds(120), NOW, DEFAULT_OPTIONS);
        assertThat(generation.startExecution(0, 1, NOW, NOW.plusSeconds(60))).isTrue();
        assertThat(generation.advanceStage(GenerationStage.QUERY_EMBEDDING, taskId, 0, null))
                .isTrue();
        stage = QaGenerationModelStageEntity.queued(taskId, itemId, generation.id(), 1,
                GenerationStage.QUERY_EMBEDDING,
                QaGenerationTopology.MODEL_QUERY_EMBEDDING, 1, NOW);
        assertThat(stage.beginRun(1, NOW)).isTrue();
        claim = new QaStageClaim(taskId, itemId, generation.id(), sessionId, actorId,
                AccessLevel.STUDENT, questionId, answerId, requestId,
                List.of(QaPorts.MessageRef.user(questionId)), GenerationStage.QUERY_EMBEDDING, 1L,
                1, 1, generation.streamAttemptId(), 1L, 0L, NOW, NOW.plusSeconds(120),
                NOW.plusSeconds(60), generation.generationOptions());
        UUID attachmentId = UUID.randomUUID();
        dependencySet = new QaPorts.DependencySet(actorId, sessionId, claim.orderedContext(),
                Set.of(attachmentId));
        stamp = new QaPorts.ProbeStamp("stamp-1");
        path = new QaPorts.FrozenPath(actorId,
                new QaPorts.OriginSnapshot(QaPorts.OriginType.DIRECT, null, null, null, null), 1L,
                List.of(new QaPorts.FrozenMessage("USER", questionId, "Explain X", List.of())),
                Set.of(attachmentId), List.of(QaPorts.MessageRef.user(questionId)), false, false);
        EvidenceSearchPort.Evidence evidence = new EvidenceSearchPort.Evidence("ev-1",
                UUID.randomUUID(), UUID.randomUUID(), UUID.randomUUID(), "chunk-1", "scope-1",
                "gen-1", 1L, 1L, new EvidenceSearchPort.Locator("unit-1", 0, 10),
                "Material text", List.of(), 1, "Material title");
        evidenceRevalidation = new EvidenceSearchPort.Revalidation(
                EvidenceSearchPort.Scope.all(), List.of(evidence));
        when(mutations.lockForGeneration(sessionId, generation.id(), answerId))
                .thenReturn(new QaPorts.LockedQa(1L, 0L, null));
        when(generations.findLocked(generation.id(), sessionId))
                .thenReturn(Optional.of(generation));
        when(stageStore.findLockedByTaskId(taskId)).thenReturn(Optional.of(stage));
        when(dependencies.validateLockedDependenciesInTx(dependencySet, stamp))
                .thenReturn(QaPorts.DependencyResult.valid());
    }

    @Test
    void readPathReturnsFrozenPathAndMapsPathFailures() {
        when(reads.readFrozenPath(generation.id(), sessionId, claim.orderedContext()))
                .thenReturn(path);
        assertThat(guard.readPath(claim)).isEqualTo(path);

        GenerationWorkFailure typed = new GenerationWorkFailure("QA_PATH_REJECTED", true);
        when(reads.readFrozenPath(generation.id(), sessionId, claim.orderedContext()))
                .thenThrow(typed);
        assertThat(catchThrowable(() -> guard.readPath(claim))).isSameAs(typed);

        org.mockito.Mockito.doReturn(null).when(reads)
                .readFrozenPath(generation.id(), sessionId, claim.orderedContext());
        assertFailure(() -> guard.readPath(claim), "QA_PATH_INVALID", false);

        IllegalStateException unavailable = new IllegalStateException("path store down");
        when(reads.readFrozenPath(generation.id(), sessionId, claim.orderedContext()))
                .thenThrow(unavailable);
        GenerationWorkFailure failure = assertFailure(() -> guard.readPath(claim),
                "QA_PATH_UNAVAILABLE", true);
        assertThat(failure.getCause()).isSameAs(unavailable);
    }

    @Test
    void probeReturnsStampAndMapsAnyFailureToRetryableUnavailable() {
        when(dependencies.probe(dependencySet)).thenReturn(stamp);
        assertThat(guard.probe(dependencySet)).isSameAs(stamp);

        IllegalStateException unavailable = new IllegalStateException("dependency down");
        when(dependencies.probe(dependencySet)).thenThrow(unavailable);
        GenerationWorkFailure failure = assertFailure(() -> guard.probe(dependencySet),
                "QA_DEPENDENCY_UNAVAILABLE", true);
        assertThat(failure.getCause()).isSameAs(unavailable);

        GenerationWorkFailure typed = new GenerationWorkFailure("QA_DEPENDENCY_INVALID", false);
        org.mockito.Mockito.doThrow(typed).when(dependencies).probe(dependencySet);
        failure = assertFailure(() -> guard.probe(dependencySet),
                "QA_DEPENDENCY_UNAVAILABLE", true);
        assertThat(failure.getCause()).isSameAs(typed);
    }

    @Test
    void lockAndValidateLocksSourcesThenGenerationThenDependencies() {
        guard.lockAndValidate(claim, dependencySet, stamp);

        InOrder order = inOrder(dependencies, mutations, generations, stageStore);
        order.verify(dependencies).lockSourcesInTx(dependencySet, List.of());
        order.verify(mutations).lockForGeneration(sessionId, generation.id(), answerId);
        order.verify(generations).findLocked(generation.id(), sessionId);
        order.verify(stageStore).findLockedByTaskId(taskId);
        order.verify(mutations).validateOwnerAndPath(sessionId, generation.id(), answerId);
        order.verify(dependencies).validateLockedDependenciesInTx(dependencySet, stamp);
        verify(ragPipeline, never()).lockEvidenceInTx(any());
        verify(ragPipeline, never()).validateLockedEvidenceInTx(any());
    }

    @Test
    void revalidatesMaterialEvidenceAroundGenerationLock() {
        when(ragPipeline.lockEvidenceInTx(evidenceRevalidation))
                .thenReturn(EvidenceSearchPort.ValidationResult.valid());
        when(ragPipeline.validateLockedEvidenceInTx(evidenceRevalidation))
                .thenReturn(EvidenceSearchPort.ValidationResult.valid());

        guard.lockAndValidate(claim, dependencySet, stamp, evidenceRevalidation);

        InOrder order = inOrder(dependencies, mutations, ragPipeline);
        order.verify(dependencies).lockSourcesInTx(dependencySet,
                List.of(evidenceRevalidation.evidence().getFirst().materialId()));
        order.verify(ragPipeline).lockEvidenceInTx(evidenceRevalidation);
        order.verify(mutations).lockForGeneration(sessionId, generation.id(), answerId);
        order.verify(dependencies).validateLockedDependenciesInTx(dependencySet, stamp);
        order.verify(ragPipeline).validateLockedEvidenceInTx(evidenceRevalidation);
    }

    @Test
    void skipsMaterialRevalidationWhenEvidenceIsAbsentOrEmpty() {
        guard.lockAndValidate(claim, dependencySet, stamp, null);
        guard.lockAndValidate(claim, dependencySet, stamp,
                EvidenceSearchPort.Revalidation.empty(EvidenceSearchPort.Scope.all()));

        verify(ragPipeline, never()).lockEvidenceInTx(any());
        verify(ragPipeline, never()).validateLockedEvidenceInTx(any());
    }

    @Test
    void rejectsInvalidUnknownOrUnavailableDependencies() {
        when(dependencies.validateLockedDependenciesInTx(dependencySet, stamp))
                .thenReturn(new QaPorts.DependencyResult(QaPorts.DependencyState.INVALID,
                        "forged attachment"));
        assertFailure(() -> guard.lockAndValidate(claim, dependencySet, stamp),
                "QA_DEPENDENCY_INVALID", false);
        verify(dependencies).lockSourcesInTx(dependencySet, List.of());

        when(dependencies.validateLockedDependenciesInTx(dependencySet, stamp))
                .thenReturn(new QaPorts.DependencyResult(null, "unknown dependency state"));
        assertFailure(() -> guard.lockAndValidate(claim, dependencySet, stamp),
                "QA_DEPENDENCY_UNAVAILABLE", true);

        when(dependencies.validateLockedDependenciesInTx(dependencySet, stamp)).thenReturn(null);
        assertFailure(() -> guard.lockAndValidate(claim, dependencySet, stamp),
                "QA_DEPENDENCY_UNAVAILABLE", true);

        when(dependencies.validateLockedDependenciesInTx(dependencySet, stamp))
                .thenReturn(new QaPorts.DependencyResult(QaPorts.DependencyState.UNAVAILABLE,
                        "probe expired"));
        assertFailure(() -> guard.lockAndValidate(claim, dependencySet, stamp),
                "QA_DEPENDENCY_UNAVAILABLE", true);
    }

    @Test
    void mapsDependencySourceLockFailureToRetryableUnavailable() {
        IllegalStateException lockFailure = new IllegalStateException("lock failed");
        doThrow(lockFailure).when(dependencies).lockSourcesInTx(dependencySet, List.of());

        GenerationWorkFailure failure = assertFailure(
                () -> guard.lockAndValidate(claim, dependencySet, stamp),
                "QA_DEPENDENCY_UNAVAILABLE", true);

        assertThat(failure.getCause()).isSameAs(lockFailure);
        verify(mutations, never()).lockForGeneration(any(), any(), any());
    }

    @Test
    void mapsDependencyValidationFailureAndPropagatesTypedFailure() {
        IllegalStateException validationFailure = new IllegalStateException("validate failed");
        when(dependencies.validateLockedDependenciesInTx(dependencySet, stamp))
                .thenThrow(validationFailure);
        GenerationWorkFailure failure = assertFailure(
                () -> guard.lockAndValidate(claim, dependencySet, stamp),
                "QA_DEPENDENCY_UNAVAILABLE", true);
        assertThat(failure.getCause()).isSameAs(validationFailure);

        GenerationWorkFailure typed = new GenerationWorkFailure("QA_DEPENDENCY_INVALID", false);
        org.mockito.Mockito.doThrow(typed).when(dependencies)
                .validateLockedDependenciesInTx(dependencySet, stamp);
        assertThat(catchThrowable(() -> guard.lockAndValidate(claim, dependencySet, stamp)))
                .isSameAs(typed);
    }

    @Test
    void rejectsInvalidMaterialEvidenceBeforeLockingGeneration() {
        when(ragPipeline.lockEvidenceInTx(evidenceRevalidation))
                .thenReturn(EvidenceSearchPort.ValidationResult.invalid("material replaced"));

        assertFailure(() -> guard.lockAndValidate(claim, dependencySet, stamp,
                evidenceRevalidation), "QA_DEPENDENCY_INVALID", false);

        verify(mutations, never()).lockForGeneration(sessionId, generation.id(), answerId);
        verify(ragPipeline, never()).validateLockedEvidenceInTx(any());
    }

    @Test
    void mapsMissingUnavailableAndFailedEvidenceLockingToRetryableUnavailable() {
        when(ragPipeline.lockEvidenceInTx(evidenceRevalidation)).thenReturn(null);
        assertFailure(() -> guard.lockAndValidate(claim, dependencySet, stamp,
                evidenceRevalidation), "QA_DEPENDENCY_UNAVAILABLE", true);

        when(ragPipeline.lockEvidenceInTx(evidenceRevalidation))
                .thenReturn(EvidenceSearchPort.ValidationResult.unavailable("snapshot missing"));
        assertFailure(() -> guard.lockAndValidate(claim, dependencySet, stamp,
                evidenceRevalidation), "QA_DEPENDENCY_UNAVAILABLE", true);

        IllegalStateException lockFailure = new IllegalStateException("evidence lock down");
        when(ragPipeline.lockEvidenceInTx(evidenceRevalidation)).thenThrow(lockFailure);
        GenerationWorkFailure failure = assertFailure(() -> guard.lockAndValidate(claim,
                dependencySet, stamp, evidenceRevalidation), "QA_DEPENDENCY_UNAVAILABLE", true);
        assertThat(failure.getCause()).isSameAs(lockFailure);

        GenerationWorkFailure typed = new GenerationWorkFailure("QA_MATERIAL_REJECTED", false);
        org.mockito.Mockito.doThrow(typed).when(ragPipeline).lockEvidenceInTx(evidenceRevalidation);
        assertThat(catchThrowable(() -> guard.lockAndValidate(claim, dependencySet, stamp,
                evidenceRevalidation))).isSameAs(typed);
    }

    @Test
    void rejectsInvalidMaterialEvidenceAfterDependencyValidation() {
        when(ragPipeline.lockEvidenceInTx(evidenceRevalidation))
                .thenReturn(EvidenceSearchPort.ValidationResult.valid());
        when(ragPipeline.validateLockedEvidenceInTx(evidenceRevalidation))
                .thenReturn(EvidenceSearchPort.ValidationResult.invalid("scope changed"));

        assertFailure(() -> guard.lockAndValidate(claim, dependencySet, stamp,
                evidenceRevalidation), "QA_DEPENDENCY_INVALID", false);

        verify(dependencies).validateLockedDependenciesInTx(dependencySet, stamp);
        verify(ragPipeline).validateLockedEvidenceInTx(evidenceRevalidation);
    }

    @Test
    void mapsMissingUnavailableAndFailedLockedEvidenceValidationToRetryableUnavailable() {
        when(ragPipeline.lockEvidenceInTx(evidenceRevalidation))
                .thenReturn(EvidenceSearchPort.ValidationResult.valid());
        when(ragPipeline.validateLockedEvidenceInTx(evidenceRevalidation)).thenReturn(null);
        assertFailure(() -> guard.lockAndValidate(claim, dependencySet, stamp,
                evidenceRevalidation), "QA_DEPENDENCY_UNAVAILABLE", true);

        when(ragPipeline.validateLockedEvidenceInTx(evidenceRevalidation))
                .thenReturn(EvidenceSearchPort.ValidationResult.unavailable("read down"));
        assertFailure(() -> guard.lockAndValidate(claim, dependencySet, stamp,
                evidenceRevalidation), "QA_DEPENDENCY_UNAVAILABLE", true);

        IllegalStateException validationFailure = new IllegalStateException("validate down");
        when(ragPipeline.validateLockedEvidenceInTx(evidenceRevalidation))
                .thenThrow(validationFailure);
        GenerationWorkFailure failure = assertFailure(() -> guard.lockAndValidate(claim,
                dependencySet, stamp, evidenceRevalidation), "QA_DEPENDENCY_UNAVAILABLE", true);
        assertThat(failure.getCause()).isSameAs(validationFailure);
    }

    @Test
    void rejectsMissingLockGenerationOrStageAsStaleGeneration() {
        when(mutations.lockForGeneration(sessionId, generation.id(), answerId)).thenReturn(null);
        assertFailure(() -> guard.lockAndValidate(claim, dependencySet, stamp),
                QaModelStageWorker.STALE_GENERATION, false);

        when(mutations.lockForGeneration(sessionId, generation.id(), answerId))
                .thenReturn(new QaPorts.LockedQa(1L, 0L, null));
        when(generations.findLocked(generation.id(), sessionId)).thenReturn(Optional.empty());
        assertFailure(() -> guard.lockAndValidate(claim, dependencySet, stamp),
                QaModelStageWorker.STALE_GENERATION, false);

        when(generations.findLocked(generation.id(), sessionId))
                .thenReturn(Optional.of(generation));
        when(stageStore.findLockedByTaskId(taskId)).thenReturn(Optional.empty());
        assertFailure(() -> guard.lockAndValidate(claim, dependencySet, stamp),
                QaModelStageWorker.STALE_GENERATION, false);
    }

    @Test
    void rejectsStaleExecutionEpochAndStageRevision() {
        QaGenerationModelStageEntity staleEpoch = QaGenerationModelStageEntity.queued(taskId,
                itemId, generation.id(), 1, GenerationStage.QUERY_EMBEDDING,
                QaGenerationTopology.MODEL_QUERY_EMBEDDING, 0, NOW);
        assertThat(staleEpoch.beginRun(1, NOW)).isTrue();
        when(stageStore.findLockedByTaskId(taskId)).thenReturn(Optional.of(staleEpoch));
        assertFailure(() -> guard.lockAndValidate(claim, dependencySet, stamp),
                QaModelStageWorker.STALE_GENERATION, false);

        QaGenerationModelStageEntity staleRevision = QaGenerationModelStageEntity.queued(taskId,
                itemId, generation.id(), 2, GenerationStage.QUERY_EMBEDDING,
                QaGenerationTopology.MODEL_QUERY_EMBEDDING, 1, NOW);
        assertThat(staleRevision.beginRun(1, NOW)).isTrue();
        when(stageStore.findLockedByTaskId(taskId)).thenReturn(Optional.of(staleRevision));
        assertFailure(() -> guard.lockAndValidate(claim, dependencySet, stamp),
                QaModelStageWorker.STALE_GENERATION, false);
    }

    @Test
    void rejectsTerminalGenerationAndNonRunningStage() {
        assertThat(generation.complete(GenerationState.COMPLETED, NOW, 1L, 1)).isTrue();
        assertFailure(() -> guard.lockAndValidate(claim, dependencySet, stamp),
                QaModelStageWorker.STALE_GENERATION, false);
    }

    @Test
    void rejectsQueuedStageAndMapsGenerationRuntimeFailuresToStale() {
        QaGenerationModelStageEntity queued = QaGenerationModelStageEntity.queued(taskId, itemId,
                generation.id(), 1, GenerationStage.QUERY_EMBEDDING,
                QaGenerationTopology.MODEL_QUERY_EMBEDDING, 1, NOW);
        when(stageStore.findLockedByTaskId(taskId)).thenReturn(Optional.of(queued));
        assertFailure(() -> guard.lockAndValidate(claim, dependencySet, stamp),
                QaModelStageWorker.STALE_GENERATION, false);

        when(stageStore.findLockedByTaskId(taskId)).thenReturn(Optional.of(stage));
        IllegalStateException ownerFailure = new IllegalStateException("owner changed");
        doThrow(ownerFailure).when(mutations)
                .validateOwnerAndPath(sessionId, generation.id(), answerId);
        GenerationWorkFailure failure = assertFailure(
                () -> guard.lockAndValidate(claim, dependencySet, stamp),
                QaModelStageWorker.STALE_GENERATION, false);
        assertThat(failure.getCause()).isSameAs(ownerFailure);

        IllegalStateException lockFailure = new IllegalStateException("lock failed");
        when(mutations.lockForGeneration(sessionId, generation.id(), answerId))
                .thenThrow(lockFailure);
        failure = assertFailure(() -> guard.lockAndValidate(claim, dependencySet, stamp),
                QaModelStageWorker.STALE_GENERATION, false);
        assertThat(failure.getCause()).isSameAs(lockFailure);
    }

    @Test
    void mapsTransactionFailureToRetryableDependencyUnavailable() {
        IllegalStateException transactionFailure = new IllegalStateException("transaction failed");
        TransactionRunner failing = new TransactionRunner() {
            @Override
            public <T> T inTransaction(Supplier<T> work) {
                throw transactionFailure;
            }
        };
        QaStageGuard failingGuard = new QaStageGuard(failing, generations, stageStore, mutations,
                reads, dependencies, ragPipeline, CLOCK);

        GenerationWorkFailure failure = assertFailure(
                () -> failingGuard.lockAndValidate(claim, dependencySet, stamp),
                "QA_DEPENDENCY_UNAVAILABLE", true);

        assertThat(failure.getCause()).isSameAs(transactionFailure);
    }

    @Test
    void rejectsExpiredOrExactDeadlineWithTimeoutFailure() {
        guard.checkDeadline(NOW.plusMillis(1));
        assertFailure(() -> guard.checkDeadline(NOW), QaModelStageWorker.GENERATION_TIMEOUT,
                false);
        assertFailure(() -> guard.checkDeadline(NOW.minusMillis(1)),
                QaModelStageWorker.GENERATION_TIMEOUT, false);
    }

    private static GenerationWorkFailure assertFailure(ThrowingCallable action, String code,
            boolean retryable) {
        Throwable thrown = catchThrowable(action);
        assertThat(thrown).isInstanceOf(GenerationWorkFailure.class);
        GenerationWorkFailure failure = (GenerationWorkFailure) thrown;
        assertThat(failure.failureCode()).isEqualTo(code);
        assertThat(failure.retryable()).isEqualTo(retryable);
        return failure;
    }
}
