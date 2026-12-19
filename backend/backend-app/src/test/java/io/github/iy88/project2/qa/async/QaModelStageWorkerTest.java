package io.github.iy88.project2.qa.async;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyLong;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.ArgumentMatchers.isNull;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.times;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

import io.github.iy88.project2.contracts.course.EvidenceSearchPort;
import io.github.iy88.project2.core.async.transaction.TransactionRunner;
import io.github.iy88.project2.core.security.access.AccessLevel;
import io.github.iy88.project2.course.contracts.model.GenerationProvider;
import io.github.iy88.project2.qa.QaPorts;
import io.github.iy88.project2.qa.bridge.QaGenerationBridgeSettings;
import io.github.iy88.project2.qa.bridge.QaModelCallGateway;
import io.github.iy88.project2.qa.bridge.QaQueryEmbedding;
import io.github.iy88.project2.qa.generation.GenerationOutbox;
import io.github.iy88.project2.qa.generation.GenerationPayloads;
import io.github.iy88.project2.qa.generation.GenerationStage;
import io.github.iy88.project2.qa.generation.GenerationStageFingerprints;
import io.github.iy88.project2.qa.generation.GenerationState;
import io.github.iy88.project2.qa.generation.GenerationStreamPort;
import io.github.iy88.project2.qa.generation.QaGenerationContextRepository;
import io.github.iy88.project2.qa.generation.QaGenerationEntity;
import io.github.iy88.project2.qa.generation.QaGenerationModelStageEntity;
import io.github.iy88.project2.qa.generation.QaGenerationModelStageEntity.TaskState;
import io.github.iy88.project2.qa.generation.QaGenerationModelStageRepository;
import io.github.iy88.project2.qa.generation.QaGenerationRepository;
import io.github.iy88.project2.qa.generation.QaGenerationTopology;
import io.github.iy88.project2.qa.rag.QaMediaPort;
import io.github.iy88.project2.qa.rag.RagPipeline;
import io.github.iy88.project2.qa.rag.Utf8UpperBoundTokenCounter;
import io.github.iy88.project2.qa.stream.StreamBatchPolicy;
import io.github.iy88.project2.qa.stream.StreamWriter;
import java.time.Clock;
import java.time.Instant;
import java.time.ZoneOffset;
import java.util.Comparator;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.ConcurrentHashMap;
import java.util.function.Consumer;
import java.util.function.ToLongFunction;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.mockito.ArgumentCaptor;

public class QaModelStageWorkerTest {
    private static final Instant NOW = Instant.parse("2026-12-08T00:00:00Z");
    private static final Clock CLOCK = Clock.fixed(NOW, ZoneOffset.UTC);
    private final QaGenerationRepository generations = mock(QaGenerationRepository.class);
    private final QaGenerationContextRepository contexts = mock(QaGenerationContextRepository.class);
    private final QaGenerationModelStageRepository stageStore =
            mock(QaGenerationModelStageRepository.class);
    private final QaPorts.QaMutationPort mutations = mock(QaPorts.QaMutationPort.class);
    private final QaPorts.QaReadPort reads = mock(QaPorts.QaReadPort.class);
    private final QaPorts.DependencyAccess dependencies = mock(QaPorts.DependencyAccess.class);
    private final EvidenceSearchPort search = mock(EvidenceSearchPort.class);
    private final QaMediaPort media = mock(QaMediaPort.class);
    private final QaModelCallGateway gateway = mock(QaModelCallGateway.class);
    private final StreamWriter streams = mock(StreamWriter.class);
    private final StreamBatchPolicy batchPolicy = mock(StreamBatchPolicy.class);
    private final GenerationStreamPort stream = mock(GenerationStreamPort.class);
    private final GenerationOutbox outbox = mock(GenerationOutbox.class);
    private final TransactionRunner transactions = java.util.function.Supplier::get;
    private final Map<UUID, QaGenerationModelStageEntity> stageRows = new ConcurrentHashMap<>();
    private UUID sessionId;
    private UUID actorId;
    private UUID questionId;
    private UUID answerId;
    private UUID taskId;
    private UUID itemId;
    private QaGenerationEntity generation;
    private QaGenerationModelStageEntity stage;
    private QaModelStageWorker worker;
    private QaQueryEmbedding embedding;
    private QaGenerationBridgeSettings settings;
    private RagPipeline ragPipeline;

    @BeforeEach
    public void setUp() {
        sessionId = UUID.randomUUID();
        actorId = UUID.randomUUID();
        questionId = UUID.randomUUID();
        answerId = UUID.randomUUID();
        taskId = UUID.randomUUID();
        itemId = UUID.randomUUID();
        generation = QaGenerationEntity.queued(UUID.randomUUID(), sessionId, questionId, answerId, actorId,
                AccessLevel.STUDENT, UUID.randomUUID(), "hash", NOW.plusSeconds(120), NOW);
        generation.startExecution(0, 1, NOW, NOW.plusSeconds(60));
        assertThat(generation.advanceStage(GenerationStage.QUERY_EMBEDDING, taskId, 0, null)).isTrue();
        stage = QaGenerationModelStageEntity.queued(taskId, itemId, generation.id(), 1,
                GenerationStage.QUERY_EMBEDDING, QaGenerationTopology.MODEL_QUERY_EMBEDDING, 1, NOW);
        stageRows.put(taskId, stage);
        when(generations.findById(generation.id())).thenReturn(Optional.of(generation));
        when(generations.findLocked(generation.id(), sessionId)).thenReturn(Optional.of(generation));
        when(stageStore.findById(any())).thenAnswer(invocation ->
                Optional.ofNullable(stageRows.get(invocation.getArgument(0))));
        when(stageStore.findLockedByTaskId(any())).thenAnswer(invocation ->
                Optional.ofNullable(stageRows.get(invocation.getArgument(0))));
        when(stageStore.saveAndFlush(any())).thenAnswer(invocation -> {
            QaGenerationModelStageEntity saved = invocation.getArgument(0);
            stageRows.put(saved.taskId(), saved);
            return saved;
        });
        when(stageStore.findFirstByGenerationIdAndStageAndTaskStateOrderByStageRevisionDesc(
                any(), any(), any())).thenAnswer(invocation -> {
                    UUID generationId = invocation.getArgument(0);
                    GenerationStage requestedStage = invocation.getArgument(1);
                    TaskState requestedState = invocation.getArgument(2);
                    return stageRows.values().stream()
                            .filter(row -> row.generationId().equals(generationId)
                                    && row.stage() == requestedStage
                                    && row.taskState() == requestedState)
                            .max(Comparator.comparingLong(
                                    QaGenerationModelStageEntity::stageRevision));
                });
        when(contexts.findByIdGenerationIdOrderByIdOrdinalAsc(generation.id())).thenReturn(List.of());
        when(mutations.lockForGeneration(sessionId, generation.id(), answerId))
                .thenReturn(new QaPorts.LockedQa(1, 0, null));
        QaPorts.FrozenPath path = new QaPorts.FrozenPath(actorId,
                new QaPorts.OriginSnapshot(QaPorts.OriginType.DIRECT, null, null, null, null), 1L,
                List.of(new QaPorts.FrozenMessage("USER", questionId, "Explain X", List.of())),
                Set.of(), List.of(QaPorts.MessageRef.user(questionId)));
        when(reads.readFrozenPath(eq(generation.id()), eq(sessionId), any())).thenReturn(path);
        when(dependencies.probe(any())).thenReturn(new QaPorts.ProbeStamp("stamp"));
        when(dependencies.validateLockedDependenciesInTx(any(), any()))
                .thenReturn(QaPorts.DependencyResult.valid());
        EvidenceSearchPort.Evidence evidenceOne = new EvidenceSearchPort.Evidence("ev-1",
                UUID.randomUUID(), UUID.randomUUID(), UUID.randomUUID(), "chunk-1", "scope-1",
                "gen-1", 3L, 7L, new EvidenceSearchPort.Locator("section-1", 0, 10),
                "X is defined in the course material.", List.of(), 1, "Course material title");
        EvidenceSearchPort.Evidence evidenceTwo = new EvidenceSearchPort.Evidence("ev-2",
                UUID.randomUUID(), UUID.randomUUID(), UUID.randomUUID(), "chunk-2", "scope-1",
                "gen-1", 3L, 8L, new EvidenceSearchPort.Locator("section-2", 0, 12),
                "Y is defined in another course material.", List.of(), 2, "Second material title");
        when(search.search(any())).thenReturn(List.of(evidenceOne, evidenceTwo));
        when(search.lockEvidenceInTx(any())).thenReturn(EvidenceSearchPort.ValidationResult.valid());
        when(search.validateLockedEvidenceInTx(any()))
                .thenReturn(EvidenceSearchPort.ValidationResult.valid());
        when(media.readForEvidence(any(), any(), any()))
                .thenReturn(QaMediaPort.PreparedMedia.empty());
        when(media.readForGeneration(any(), any(), any(), any()))
                .thenReturn(QaMediaPort.PreparedMedia.empty());
        configureProvider();
    }

    private void configureProvider() {
        when(gateway.rerank(any(), any(), any(), any(), any())).thenAnswer(invocation -> {
            invocation.getArgument(4, Runnable.class).run();
            List<RagPipeline.RerankCandidate> candidates = invocation.getArgument(2);
            return candidates.stream()
                    .map(candidate -> new RagPipeline.RerankScore(candidate.evidenceId(), 0.9))
                    .toList();
        });
        when(gateway.generate(any(), any(), anyLong(), any(), any(), any(), any(), any()))
                .thenAnswer(invocation -> {
                    Runnable beforeProvider = invocation.getArgument(4);
                    @SuppressWarnings("unchecked")
                    Consumer<GenerationProvider.GenerationDelta> onDelta = invocation.getArgument(5);
                    @SuppressWarnings("unchecked")
                    ToLongFunction<GenerationProvider.GenerationResult> seal =
                            invocation.getArgument(6);
                    GenerationProvider.GenerationResult result =
                            new GenerationProvider.GenerationResult("provider-request", "stop",
                                    new GenerationProvider.Usage(10L, 5L, 15L, 0L), "", "");
                    beforeProvider.run();
                    onDelta.accept(new GenerationProvider.GenerationDelta(
                            GenerationProvider.DeltaKind.TEXT, "Generated answer"));
                    seal.applyAsLong(result);
                    return result;
                });
        when(streams.sources(any(), any()))
                .thenReturn(new StreamWriter.WriteResult(1L, 1L, 1L, false));
        when(streams.delta(any(), any()))
                .thenReturn(new StreamWriter.WriteResult(2L, 2L, 2L, false));
        embedding = (text, actor, answer) -> new float[] {0.5f, 0.25f};
        settings = new QaGenerationBridgeSettings("general-model", "rerank-model",
                new RagPipeline.ModelLimits(10_000, 8_000, 200), RagPipeline.Budget.defaults(), "price", 100L);
        ragPipeline = new RagPipeline(search, media, new Utf8UpperBoundTokenCounter(100L));
        worker = new QaModelStageWorker(transactions, generations, contexts, stageStore, mutations, reads,
                dependencies, search, ragPipeline, embedding, gateway, streams, batchPolicy, stream, outbox,
                settings, CLOCK);
    }

    @Test
    void embeddingStagePersistsVectorAndDuplicateDeliveryNeverOutboundsTwice() {
        GenerationPayloads.ModelTask task = modelTask(stage);

        worker.processModel(QaGenerationTopology.MODEL_QUERY_EMBEDDING, task);
        worker.processModel(QaGenerationTopology.MODEL_QUERY_EMBEDDING, task);

        assertThat(stage.taskState()).isEqualTo(TaskState.SUCCEEDED);
        assertThat(stage.resultRef()).isEqualTo(stage.fingerprint());
        assertThat(stage.resultPayload()).contains("vector").doesNotContain("Explain X");
        verify(outbox, times(1)).completeModelInTx(any(), eq(NOW));
        ArgumentCaptor<GenerationPayloads.ModelCompleted> completed =
                ArgumentCaptor.forClass(GenerationPayloads.ModelCompleted.class);
        verify(outbox).completeModelInTx(completed.capture(), eq(NOW));
        assertThat(completed.getValue().taskId()).isEqualTo(taskId);
        assertThat(completed.getValue().businessRef()).isEqualTo(generation.id());
        assertThat(completed.getValue().state()).isEqualTo("SUCCEEDED");
    }

    @Test
    void completionReceiptDrivesNextStageOnceAndDuplicateReceiptIsNoOp() {
        GenerationPayloads.ModelTask task = modelTask(stage);
        worker.processModel(QaGenerationTopology.MODEL_QUERY_EMBEDDING, task);
        GenerationPayloads.ModelCompleted completed = completedReceipt(stage);

        worker.processCompleted(completed);
        worker.processCompleted(completed);
        worker.processCompleted(new GenerationPayloads.ModelCompleted(taskId, generation.id(),
                "SUCCEEDED", "stale-result-ref"));

        assertThat(generation.stage()).isEqualTo(GenerationStage.RERANK);
        assertThat(generation.stageRevision()).isEqualTo(2);
        verify(outbox, times(1)).dispatchModelInTx(eq(QaGenerationTopology.MODEL_RERANK), any(), eq(NOW));
        ArgumentCaptor<GenerationPayloads.ModelTask> next =
                ArgumentCaptor.forClass(GenerationPayloads.ModelTask.class);
        verify(outbox).dispatchModelInTx(eq(QaGenerationTopology.MODEL_RERANK), next.capture(), eq(NOW));
        assertThat(next.getValue().taskId()).isEqualTo(generation.activeModelTaskId());
    }

    @Test
    void fullStageProgressionPersistsEveryStageAndCompletesGenerationOnce() {
        worker.processModel(stage.route(), modelTask(stage));
        assertThat(stage.taskState()).isEqualTo(TaskState.SUCCEEDED);
        String embeddingFingerprint = stage.fingerprint();
        assertThat(embeddingFingerprint).isNotBlank();
        assertThat(stage.resultRef()).isEqualTo(embeddingFingerprint);
        assertThat(stage.resultPayload()).contains("vector");

        worker.processCompleted(completedReceipt(stage));
        QaGenerationModelStageEntity rerankStage = activeStage();
        assertThat(generation.stage()).isEqualTo(GenerationStage.RERANK);
        assertThat(generation.stageRevision()).isEqualTo(2);
        assertThat(rerankStage.stage()).isEqualTo(GenerationStage.RERANK);
        assertThat(rerankStage.route()).isEqualTo(QaGenerationTopology.MODEL_RERANK);

        worker.processModel(rerankStage.route(), modelTask(rerankStage));
        assertThat(rerankStage.taskState()).isEqualTo(TaskState.SUCCEEDED);
        assertThat(rerankStage.resultRef()).isEqualTo(rerankStage.fingerprint());
        assertThat(rerankStage.resultPayload()).contains("ev-1").contains(embeddingFingerprint);

        worker.processCompleted(completedReceipt(rerankStage));
        QaGenerationModelStageEntity generateStage = activeStage();
        assertThat(generation.stage()).isEqualTo(GenerationStage.GENERATE);
        assertThat(generation.stageRevision()).isEqualTo(3);
        assertThat(generateStage.stage()).isEqualTo(GenerationStage.GENERATE);
        assertThat(generateStage.route()).isEqualTo(QaGenerationTopology.MODEL_GENERATE);

        worker.processModel(generateStage.route(), modelTask(generateStage));
        assertThat(generateStage.taskState()).isEqualTo(TaskState.SUCCEEDED);
        String expectedFingerprint = GenerationStageFingerprints.generate(generation.id(),
                generateStage.stageRevision(), generation.executionEpoch(), 2L);
        assertThat(generateStage.fingerprint()).isEqualTo(expectedFingerprint);
        assertThat(generateStage.resultRef()).isEqualTo(expectedFingerprint);
        assertThat(generateStage.resultPayload()).isNull();
        verify(streams).sources(any(), any());
        verify(streams).delta(any(), any());
        verify(gateway).generate(any(), any(), anyLong(), any(), any(), any(), any(), any());

        worker.processCompleted(completedReceipt(generateStage));
        worker.processCompleted(completedReceipt(generateStage));
        assertThat(generation.state()).isEqualTo(GenerationState.COMPLETED);
        assertThat(generation.stage()).isEqualTo(GenerationStage.TERMINAL);
        verify(stream).appendTerminalInTx(eq(sessionId), eq(answerId), eq("COMPLETED"), isNull(), eq(NOW));
        verify(mutations).completeInTx(generation.id(), answerId, "COMPLETED", null, NOW);
        verify(outbox, times(3)).completeModelInTx(any(), eq(NOW));
        verify(outbox, times(2)).dispatchModelInTx(any(), any(), eq(NOW));
    }

    @Test
    void invalidEvidenceStopsBeforeGenerationProviderOrStreamWrites() {
        when(search.lockEvidenceInTx(any())).thenReturn(EvidenceSearchPort.ValidationResult.valid(),
                EvidenceSearchPort.ValidationResult.valid(),
                EvidenceSearchPort.ValidationResult.invalid("material version replaced"));

        worker.processModel(stage.route(), modelTask(stage));
        assertThat(stage.taskState()).isEqualTo(TaskState.SUCCEEDED);
        worker.processCompleted(completedReceipt(stage));
        QaGenerationModelStageEntity rerankStage = activeStage();
        worker.processModel(rerankStage.route(), modelTask(rerankStage));
        assertThat(rerankStage.taskState()).isEqualTo(TaskState.SUCCEEDED);
        worker.processCompleted(completedReceipt(rerankStage));
        QaGenerationModelStageEntity generateStage = activeStage();
        assertThat(generateStage.stage()).isEqualTo(GenerationStage.GENERATE);
        worker.processModel(generateStage.route(), modelTask(generateStage));
        assertThat(generateStage.taskState()).isEqualTo(TaskState.FAILED);
        assertThat(generateStage.failureCode()).isEqualTo("QA_DEPENDENCY_INVALID");
        verify(gateway, never()).generate(any(), any(), anyLong(), any(), any(), any(), any(), any());
        verify(streams, never()).sources(any(), any());
        verify(streams, never()).delta(any(), any());
        verify(stream, never()).appendTerminalInTx(any(), any(), any(), any(), any());
    }

    private QaGenerationModelStageEntity activeStage() {
        return stageRows.get(generation.activeModelTaskId());
    }

    private GenerationPayloads.ModelTask modelTask(QaGenerationModelStageEntity row) {
        return new GenerationPayloads.ModelTask(row.taskId(), row.itemId(), row.dispatchNo());
    }

    private GenerationPayloads.ModelCompleted completedReceipt(QaGenerationModelStageEntity row) {
        return new GenerationPayloads.ModelCompleted(row.taskId(), generation.id(),
                row.taskState().name(), row.resultRef());
    }

    public QaModelStageWorker workerFor(GenerationOutbox actualOutbox, TransactionRunner actualTransactions) {
        return new QaModelStageWorker(actualTransactions, generations, contexts, stageStore, mutations, reads,
                dependencies, search, ragPipeline, embedding, gateway, streams, batchPolicy, stream,
                actualOutbox, settings, CLOCK);
    }

    public QaGenerationEntity generation() {
        return generation;
    }

    public QaGenerationModelStageEntity initialStage() {
        return stage;
    }

    public List<QaGenerationModelStageEntity> stages() {
        return List.copyOf(stageRows.values());
    }

    public UUID sessionId() {
        return sessionId;
    }

    public UUID answerId() {
        return answerId;
    }

    public QaPorts.QaMutationPort mutations() {
        return mutations;
    }

    public StreamWriter streams() {
        return streams;
    }

    public GenerationStreamPort stream() {
        return stream;
    }

    public static Instant fixtureNow() {
        return NOW;
    }
}
