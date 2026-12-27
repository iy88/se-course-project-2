package io.github.iy88.project2.qa.async;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyInt;
import static org.mockito.ArgumentMatchers.anyLong;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.doReturn;
import static org.mockito.Mockito.doThrow;
import static org.mockito.Mockito.times;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

import io.github.iy88.project2.contracts.course.EvidenceSearchPort;
import io.github.iy88.project2.contracts.course.EvidenceSearchPort.CandidateRef;
import io.github.iy88.project2.contracts.course.EvidenceSearchPort.Channel;
import io.github.iy88.project2.contracts.course.EvidenceSearchPort.ChannelHit;
import io.github.iy88.project2.contracts.course.EvidenceSearchPort.ChannelResults;
import io.github.iy88.project2.contracts.course.EvidenceSearchPort.Evidence;
import io.github.iy88.project2.contracts.course.EvidenceSearchPort.RankedChannel;
import io.github.iy88.project2.contracts.course.MaterialSourcePorts;
import io.github.iy88.project2.contracts.course.MaterialSourcePorts.CitationSource;
import io.github.iy88.project2.core.async.transaction.TransactionRunner;
import io.github.iy88.project2.core.security.access.AccessLevel;
import io.github.iy88.project2.course.contracts.model.GenerationProvider;
import io.github.iy88.project2.qa.QaGenerationOptions;
import io.github.iy88.project2.qa.QaPorts;
import io.github.iy88.project2.qa.bridge.QaGenerationBridgeSettings;
import io.github.iy88.project2.qa.bridge.QaModelCallGateway;
import io.github.iy88.project2.qa.bridge.QaQueryEmbedding;
import io.github.iy88.project2.qa.generation.GenerationOutbox;
import io.github.iy88.project2.qa.generation.GenerationPayloads;
import io.github.iy88.project2.qa.generation.GenerationStage;
import io.github.iy88.project2.qa.generation.GenerationStageResultCodec;
import io.github.iy88.project2.qa.generation.GenerationStreamPort;
import io.github.iy88.project2.qa.generation.GenerationWorkFailure;
import io.github.iy88.project2.qa.generation.QaGenerationContextRepository;
import io.github.iy88.project2.qa.generation.QaGenerationEntity;
import io.github.iy88.project2.qa.generation.QaGenerationModelStageEntity;
import io.github.iy88.project2.qa.generation.QaGenerationModelStageEntity.TaskState;
import io.github.iy88.project2.qa.generation.QaGenerationModelStageRepository;
import io.github.iy88.project2.qa.generation.QaGenerationRepository;
import io.github.iy88.project2.qa.generation.QaGenerationTopology;
import io.github.iy88.project2.qa.rag.PlanSettings;
import io.github.iy88.project2.qa.rag.QaMediaPort;
import io.github.iy88.project2.qa.rag.RagMessage;
import io.github.iy88.project2.qa.rag.RagPipeline;
import io.github.iy88.project2.qa.rag.RetrievalOptions;
import io.github.iy88.project2.qa.rag.RetrievalPlan;
import io.github.iy88.project2.qa.rag.RetrievalTarget;
import io.github.iy88.project2.qa.rag.Utf8UpperBoundTokenCounter;
import io.github.iy88.project2.qa.stream.QaAnswerBasisReader;
import io.github.iy88.project2.qa.stream.QaBasisEntry;
import io.github.iy88.project2.qa.stream.StreamBatchPolicy;
import io.github.iy88.project2.qa.stream.StreamWriter;
import java.time.Clock;
import java.time.Instant;
import java.time.ZoneOffset;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.ConcurrentHashMap;
import java.util.function.Consumer;
import java.util.function.ToLongFunction;
import java.util.stream.Collectors;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.mockito.ArgumentCaptor;

class QaPlanStageWorkerTest {
    private static final Instant NOW = Instant.parse("2026-12-08T00:00:00Z");
    private static final Clock CLOCK = Clock.fixed(NOW, ZoneOffset.UTC);
    private static final RetrievalTarget TARGET = new RetrievalTarget("embed-model", 3, "gen-1");
    private static final EvidenceSearchPort.EmbeddingTarget ACTIVE =
            new EvidenceSearchPort.EmbeddingTarget("embed-model", 3, "gen-1");

    private final QaGenerationRepository generations = mock(QaGenerationRepository.class);
    private final QaGenerationContextRepository contexts = mock(QaGenerationContextRepository.class);
    private final QaGenerationModelStageRepository stageStore =
            mock(QaGenerationModelStageRepository.class);
    private final QaPorts.QaMutationPort mutations = mock(QaPorts.QaMutationPort.class);
    private final QaPorts.QaReadPort reads = mock(QaPorts.QaReadPort.class);
    private final QaPorts.DependencyAccess dependencies = mock(QaPorts.DependencyAccess.class);
    private final QaModelCallGateway gateway = mock(QaModelCallGateway.class);
    private final MaterialSourcePorts materials = mock(MaterialSourcePorts.class);
    private final StreamWriter streams = mock(StreamWriter.class);
    private final StreamBatchPolicy batchPolicy = new StreamBatchPolicy(1000, 10_000, 10);
    private final GenerationStreamPort stream = mock(GenerationStreamPort.class);
    private final GenerationOutbox outbox = mock(GenerationOutbox.class);
    private final TransactionRunner transactions = java.util.function.Supplier::get;
    private final Map<UUID, QaGenerationModelStageEntity> stageRows = new ConcurrentHashMap<>();
    private final Map<String, Evidence> evidenceById = new ConcurrentHashMap<>();
    private final List<String> searchedQueries = new ArrayList<>();
    private final List<String> embeddedQueries = new ArrayList<>();
    private final GenerationStageResultCodec codec = new GenerationStageResultCodec();
    private UUID sessionId;
    private UUID actorId;
    private UUID questionId;
    private UUID answerId;
    private QaGenerationEntity generation;
    private QaGenerationModelStageEntity currentStage;
    private FakeSearch search;
    private QaGenerationBridgeSettings settings;
    private RagPipeline pipeline;
    private QaModelStageWorker worker;
    private QaPorts.FrozenPath path;
    private final QaAnswerBasisReader basisReader =
            mock(QaAnswerBasisReader.class);

    @BeforeEach
    void setUp() {
        sessionId = UUID.randomUUID();
        actorId = UUID.randomUUID();
        questionId = UUID.randomUUID();
        answerId = UUID.randomUUID();
        when(contexts.findByIdGenerationIdOrderByIdOrdinalAsc(any())).thenReturn(List.of());
        when(stageStore.findStagePath(any())).thenAnswer(invocation ->
                Optional.ofNullable(stageRows.get(invocation.getArgument(0)))
                        .map(row -> new QaGenerationModelStageRepository.StagePath(
                                row.generationId(), sessionId, actorId, questionId, answerId)));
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
                    GenerationStage stage = invocation.getArgument(1);
                    TaskState state = invocation.getArgument(2);
                    return stageRows.values().stream()
                            .filter(row -> row.generationId().equals(generationId)
                                    && row.stage() == stage && row.taskState() == state)
                            .max(Comparator.comparingLong(QaGenerationModelStageEntity::stageRevision));
                });
        when(dependencies.probe(any())).thenReturn(new QaPorts.ProbeStamp("stamp"));
        when(dependencies.validateLockedDependenciesInTx(any(), any()))
                .thenReturn(QaPorts.DependencyResult.valid());
        when(streams.sources(any(), any()))
                .thenReturn(new StreamWriter.WriteResult(1L, 1L, 1L, false));
        when(streams.delta(any(), any()))
                .thenReturn(new StreamWriter.WriteResult(2L, 2L, 2L, false));
        RagPipeline.ModelLimits limits = new RagPipeline.ModelLimits(10_000, 8_000, 200);
        settings = new QaGenerationBridgeSettings("general-model", "rerank-model",
                limits, RagPipeline.Budget.defaults(), "price", 100L,
                new RetrievalOptions(null, false, 0.0), PlanSettings.defaultsFor(limits), limits.inputLimitTokens());
        search = new FakeSearch();
        pipeline = new RagPipeline(search, new EmptyMedia(), new Utf8UpperBoundTokenCounter(100L));
        QaQueryEmbedding embedding = new QaQueryEmbedding() {
            @Override
            public float[] embed(String text, UUID ignoredActor, UUID ignoredAnswer) {
                embeddedQueries.add(text);
                return new float[] {1f, 0f, 0f};
            }

            @Override
            public RetrievalTarget target() {
                return TARGET;
            }
        };
        worker = new QaModelStageWorker(transactions, generations, contexts, stageStore, mutations, reads,
                dependencies, search, pipeline, embedding, gateway, streams, batchPolicy, stream, outbox,
                settings, CLOCK, 3, java.time.Duration.ofSeconds(1), basisReader, materials);
        configureGateway();
    }

    private void wireGeneration() {
        when(generations.findLocked(generation.id(), sessionId)).thenReturn(Optional.of(generation));
        when(mutations.lockStagePath(sessionId, actorId, questionId, answerId)).thenReturn(true);
    }

    private QaGenerationModelStageEntity planStageRow() {
        UUID taskUuid = UUID.randomUUID();
        UUID itemUuid = UUID.randomUUID();
        assertThat(generation.advanceStage(GenerationStage.PLAN, taskUuid,
                generation.stageRevision(), generation.activeModelTaskId())).isTrue();
        return QaGenerationModelStageEntity.queued(taskUuid, itemUuid, generation.id(),
                generation.stageRevision(), GenerationStage.PLAN, QaGenerationTopology.MODEL_GENERATE,
                generation.executionEpoch(), NOW);
    }

    private void configureGateway() {
        when(gateway.plan(any(), any(), anyLong(), anyInt(), any(), any())).thenAnswer(invocation -> {
            invocation.getArgument(5, Runnable.class).run();
            return "{\"subqueries\":[{\"query\":\"复合问题\",\"facts\":[\"总评\"]},"
                    + "{\"query\":\"时长要求\",\"facts\":[\"时长\"]}]}";
        });
        when(gateway.rerank(any(), any(), any(), any(), any())).thenAnswer(invocation -> {
            invocation.getArgument(4, Runnable.class).run();
            List<RagPipeline.RerankCandidate> candidates = invocation.getArgument(2);
            List<RagPipeline.RerankScore> scores = new ArrayList<>();
            double score = 0.9;
            for (RagPipeline.RerankCandidate candidate : candidates) {
                scores.add(new RagPipeline.RerankScore(candidate.evidenceId(), score));
                score -= 0.1;
            }
            return scores;
        });
        when(gateway.generate(any(), any(), anyLong(), any(), any(), any(), any(), any(), any()))
                .thenAnswer(invocation -> {
                    invocation.getArgument(4, Runnable.class).run();
                    @SuppressWarnings("unchecked")
                    Consumer<GenerationProvider.GenerationDelta> onDelta = invocation.getArgument(5);
                    @SuppressWarnings("unchecked")
                    ToLongFunction<GenerationProvider.GenerationResult> seal =
                            invocation.getArgument(6);
                    GenerationProvider.GenerationResult result =
                            new GenerationProvider.GenerationResult("provider-request", "stop",
                                    new GenerationProvider.Usage(10L, 5L, 15L, 0L), "", "");
                    onDelta.accept(new GenerationProvider.GenerationDelta(
                            GenerationProvider.DeltaKind.CONTENT, "Generated answer"));
                    seal.applyAsLong(result);
                    return result;
                });
    }

    @Test
    void offPathPlanStageNeverInvokesPlanningModel() {
        usePath(false, false, List.of(userMessage("问题")));

        worker.processModel(QaGenerationTopology.MODEL_GENERATE, modelTask(currentStage));

        assertThat(currentStage.taskState()).isEqualTo(TaskState.SUCCEEDED);
        verify(gateway, never()).plan(any(), any(), anyLong(), anyInt(), any(), any());
        assertThat(currentStage.resultPayload()).contains("QUERY_REWRITE_DISABLED", "\"fallback\":true");
        verify(outbox).completeModelInTx(any(), eq(NOW));
    }

    @Test
    void onPlanPersistsValidatedPlanAndCompletesThroughExistingOutbox() {
        usePath(true, true, List.of(userMessage("复合问题")));

        worker.processModel(QaGenerationTopology.MODEL_GENERATE, modelTask(currentStage));

        assertThat(currentStage.taskState()).isEqualTo(TaskState.SUCCEEDED);
        ArgumentCaptor<List<RagMessage>> messages = ArgumentCaptor.forClass(List.class);
        ArgumentCaptor<Long> inputTokens = ArgumentCaptor.forClass(Long.class);
        ArgumentCaptor<Integer> maxOutput = ArgumentCaptor.forClass(Integer.class);
        ArgumentCaptor<Instant> deadline = ArgumentCaptor.forClass(Instant.class);
        verify(gateway).plan(any(), messages.capture(), inputTokens.capture(), maxOutput.capture(),
                deadline.capture(), any());
        assertThat(messages.getValue()).isNotEmpty();
        assertThat(inputTokens.getValue()).isPositive();
        assertThat(maxOutput.getValue()).isEqualTo(settings.planSettings().maxOutputTokens());
        assertThat(deadline.getValue()).isAfter(NOW);
        assertThat(deadline.getValue()).isBeforeOrEqualTo(NOW.plusSeconds(60));
        assertThat(currentStage.resultPayload()).contains("复合问题", "时长要求", "总评", "时长",
                "\"fallback\":false");
        GenerationPayloads.ModelCompleted completed = new GenerationPayloads.ModelCompleted(
                currentStage.taskId(), generation.id(), "SUCCEEDED", currentStage.resultRef());
        worker.processCompleted(completed);
        assertThat(generation.stage()).isEqualTo(GenerationStage.QUERY_EMBEDDING);
        verify(outbox).dispatchModelInTx(eq(QaGenerationTopology.MODEL_QUERY_EMBEDDING), any(), eq(NOW));
    }

    @Test
    void planReprobesAttachmentDependenciesInProviderCallback() {
        usePath(true, true, List.of(userMessage("复合问题")));
        var expired = new QaPorts.ProbeStamp("oss-cutoff-crossed");
        when(dependencies.probe(any())).thenReturn(new QaPorts.ProbeStamp("current"), expired);
        when(dependencies.validateLockedDependenciesInTx(any(), eq(expired)))
                .thenReturn(new QaPorts.DependencyResult(QaPorts.DependencyState.INVALID,
                        "ATTACHMENT_UNAVAILABLE"));

        worker.processModel(QaGenerationTopology.MODEL_GENERATE, modelTask(currentStage));

        assertThat(currentStage.taskState()).isEqualTo(TaskState.FAILED);
        assertThat(currentStage.failureCode()).isEqualTo("QA_DEPENDENCY_INVALID");
        verify(dependencies, times(2)).probe(any());
    }

    @Test
    void budgetDenialNeverFallsBackToSimpleQuestion() {
        usePath(true, true, List.of(userMessage("问题")));
        doThrow(new GenerationWorkFailure("MODEL_BUDGET_BUDGET_EXCEEDED", false)).when(gateway)
                .plan(any(), any(), anyLong(), anyInt(), any(), any());

        worker.processModel(QaGenerationTopology.MODEL_GENERATE, modelTask(currentStage));

        assertThat(currentStage.taskState()).isEqualTo(TaskState.FAILED);
        assertThat(currentStage.failureCode()).isEqualTo("MODEL_BUDGET_BUDGET_EXCEEDED");
    }

    @Test
    void unknownPlanOutcomeNeverFallsBackToSimpleQuestion() {
        usePath(true, true, List.of(userMessage("问题")));
        doThrow(new GenerationWorkFailure("GENERATION_RESULT_UNKNOWN", false)).when(gateway)
                .plan(any(), any(), anyLong(), anyInt(), any(), any());

        worker.processModel(QaGenerationTopology.MODEL_GENERATE, modelTask(currentStage));

        assertThat(currentStage.taskState()).isEqualTo(TaskState.FAILED);
        assertThat(currentStage.failureCode()).isEqualTo("GENERATION_RESULT_UNKNOWN");
    }

    @Test
    void knownPlanFailureFallsBackToOriginalQuestion() {
        usePath(true, true, List.of(userMessage("原问题")));
        doThrow(new GenerationWorkFailure("GENERATION_RATE_LIMITED", true)).when(gateway)
                .plan(any(), any(), anyLong(), anyInt(), any(), any());

        worker.processModel(QaGenerationTopology.MODEL_GENERATE, modelTask(currentStage));

        assertThat(currentStage.taskState()).isEqualTo(TaskState.SUCCEEDED);
        assertThat(currentStage.resultPayload()).contains("GENERATION_RATE_LIMITED", "原问题",
                "\"fallback\":true");
    }

    @Test
    void malformedPlanFallsBackToOriginalQuestion() {
        usePath(true, true, List.of(userMessage("原问题")));
        doReturn("not-json").when(gateway).plan(any(), any(), anyLong(), anyInt(), any(), any());

        worker.processModel(QaGenerationTopology.MODEL_GENERATE, modelTask(currentStage));

        assertThat(currentStage.taskState()).isEqualTo(TaskState.SUCCEEDED);
        assertThat(currentStage.resultPayload()).contains("PLAN_INVALID_STRUCTURE", "原问题",
                "\"fallback\":true");
    }

    @Test
    void reusesPersistedPlanWithSameGenerationFingerprint() {
        usePath(true, true, List.of(userMessage("问题")));
        String fingerprint = QaStageSupport.planFingerprint(claimFor(currentStage), path, settings);
        RetrievalPlan plan = new RetrievalPlan(fingerprint, List.of(
                new RetrievalPlan.QueryPlan("问题", List.of("事实"))), false, null);
        QaGenerationModelStageEntity previous = QaGenerationModelStageEntity.queued(UUID.randomUUID(),
                UUID.randomUUID(), generation.id(), 0, GenerationStage.PLAN,
                QaGenerationTopology.MODEL_GENERATE, 1, NOW.minusSeconds(5));
        assertThat(previous.beginRun(1, NOW.minusSeconds(4))).isTrue();
        assertThat(previous.succeed(fingerprint, fingerprint, codec.encodePlan(plan),
                NOW.minusSeconds(3))).isTrue();
        stageRows.put(previous.taskId(), previous);

        worker.processModel(QaGenerationTopology.MODEL_GENERATE, modelTask(currentStage));

        assertThat(currentStage.taskState()).isEqualTo(TaskState.SUCCEEDED);
        assertThat(currentStage.fingerprint()).isEqualTo(fingerprint);
        verify(gateway, never()).plan(any(), any(), anyLong(), anyInt(), any(), any());
    }

    @org.junit.jupiter.params.ParameterizedTest
    @org.junit.jupiter.params.provider.ValueSource(strings = {"same", "replaced", "first"})
    void onFlowEmbedsPlannedQueriesRetrievesChannelsReranksAndRestoresV84Candidates(String previous) {
        UUID prior = UUID.randomUUID();
        UUID removedVersion = UUID.randomUUID();
        if (!"first".equals(previous)) {
            when(basisReader.readAnswerBasis(prior)).thenAnswer(invocation -> {
                var current = evidenceById.values().stream().map(evidence ->
                        new QaBasisEntry(
                                evidence.materialId(), evidence.materialVersionId())).toList();
                if ("same".equals(previous)) {
                    return current;
                }
                return List.of(new QaBasisEntry(
                        current.getFirst().materialId(), removedVersion));
            });
        }
        List<QaPorts.FrozenMessage> messages = "first".equals(previous)
                ? List.of(userMessage("复合问题"))
                : List.of(userMessage("历史问题"),
                        new QaPorts.FrozenMessage("ASSISTANT", prior, "历史回答", List.of()),
                        userMessage("复合问题"));
        usePath(true, true, messages);
        worker.processModel(QaGenerationTopology.MODEL_GENERATE, modelTask(currentStage));
        assertThat(currentStage.taskState()).isEqualTo(TaskState.SUCCEEDED);
        worker.processCompleted(receipt(currentStage));

        QaGenerationModelStageEntity embeddingStage = activeStage();
        assertThat(embeddingStage.stage()).isEqualTo(GenerationStage.QUERY_EMBEDDING);
        worker.processModel(embeddingStage.route(), modelTask(embeddingStage));
        assertThat(embeddingStage.taskState()).isEqualTo(TaskState.SUCCEEDED);
        assertThat(embeddedQueries).containsExactly("复合问题", "时长要求");
        assertThat(embeddingStage.resultPayload()).contains("planFingerprint", "时长要求", "gen-1",
                "embed-model");
        worker.processCompleted(receipt(embeddingStage));

        QaGenerationModelStageEntity rerankStage = activeStage();
        assertThat(rerankStage.stage()).isEqualTo(GenerationStage.RERANK);
        worker.processModel(rerankStage.route(), modelTask(rerankStage));
        assertThat(rerankStage.taskState()).isEqualTo(TaskState.SUCCEEDED);
        assertThat(searchedQueries).containsExactly("复合问题", "时长要求");
        verify(gateway).rerank(any(), eq("时长要求"), any(), any(), any());
        assertThat(rerankStage.resultPayload()).contains("candidates", "sources", "planFingerprint",
                "ev-current-bm25", "ev-time-knn").doesNotContain("复合问题正文", "时长正文");
        worker.processCompleted(receipt(rerankStage));

        QaGenerationModelStageEntity generateStage = activeStage();
        assertThat(generateStage.stage()).isEqualTo(GenerationStage.GENERATE);
        when(materials.citationFileNames(any())).thenReturn(evidenceById.values().stream()
                .collect(Collectors.toMap(evidence -> new CitationSource(evidence.materialId(),
                        evidence.materialVersionId(), evidence.materialFileId()),
                        evidence -> evidence.evidenceId() + ".pdf")));
        worker.processModel(generateStage.route(), modelTask(generateStage));
        assertThat(generateStage.taskState()).isEqualTo(TaskState.SUCCEEDED);
        verify(streams).sources(any(), org.mockito.ArgumentMatchers.argThat(event ->
                event.basisChanged() == !"same".equals(previous)
                        && event.removedVersionIds().equals("replaced".equals(previous)
                                ? List.of(removedVersion) : List.of())));
        verify(basisReader, times("first".equals(previous) ? 0 : 1)).readAnswerBasis(prior);
        assertThat(search.restoreCalls).isEqualTo(1);
        assertThat(search.searchCalls).isEqualTo(2);
        // Rerank admits documents at send. Generation also protects the recorded prompt.
        assertThat(search.lockCalls).isEqualTo(3);
        assertThat(search.validateCalls).isEqualTo(3);
        verify(outbox, times(4)).completeModelInTx(any(), eq(NOW));
        verify(outbox, times(3)).dispatchModelInTx(any(), any(), eq(NOW));
    }

    private QaGenerationModelStageEntity activeStage() {
        return stageRows.get(generation.activeModelTaskId());
    }

    private QaStageClaim claimFor(QaGenerationModelStageEntity row) {
        return new QaStageClaim(row.taskId(), row.itemId(), generation.id(), sessionId, actorId,
                AccessLevel.STUDENT, questionId, answerId, generation.requestId(), List.of(),
                row.stage(), row.stageRevision(), generation.dispatchNo(), row.executionEpoch(),
                generation.streamAttemptId(), 1L, 0L, generation.acceptedAt(),
                generation.generationDeadline(), generation.executionDeadline(),
                generation.generationOptions());
    }

    private void usePath(boolean requested, boolean effective, List<QaPorts.FrozenMessage> messages) {
        var options = QaGenerationOptions.resolve(new QaGenerationOptions.Request(requested, null),
                new QaGenerationOptions.Policy(settings.optionsVersion(), true,
                        QaGenerationOptions.Policy.dashScopeVerified().supportedThinkingLevels()));
        generation = QaGenerationEntity.queued(UUID.randomUUID(), sessionId, questionId, answerId, actorId,
                AccessLevel.STUDENT, UUID.randomUUID(), "hash", NOW.plusSeconds(120), NOW, options);
        generation.startExecution(0, 1, NOW, NOW.plusSeconds(60));
        currentStage = planStageRow();
        stageRows.put(currentStage.taskId(), currentStage);
        wireGeneration();
        path = new QaPorts.FrozenPath(actorId,
                new QaPorts.OriginSnapshot(QaPorts.OriginType.DIRECT, null, null, null, null), 2L,
                messages, Set.of(), List.of(), requested, effective);
        when(reads.readFrozenPath(any(), any(), any())).thenReturn(path);
    }

    private static QaPorts.FrozenMessage userMessage(String text) {
        return new QaPorts.FrozenMessage("USER", UUID.randomUUID(), text, List.of());
    }

    private GenerationPayloads.ModelTask modelTask(QaGenerationModelStageEntity row) {
        return new GenerationPayloads.ModelTask(row.taskId(), row.itemId(), row.dispatchNo(),
                generation.generationOptions().frozen());
    }

    private GenerationPayloads.ModelCompleted receipt(QaGenerationModelStageEntity row) {
        return new GenerationPayloads.ModelCompleted(row.taskId(), generation.id(),
                row.taskState().name(), row.resultRef());
    }

    private final class FakeSearch implements EvidenceSearchPort {
        private int searchCalls;
        private int restoreCalls;
        private int lockCalls;
        private int validateCalls;

        @Override
        public ChannelResults searchByChannel(Query query) {
            searchCalls++;
            searchedQueries.add(query.text());
            if ("复合问题".equals(query.text())) {
                return new ChannelResults(List.of(
                        new RankedChannel(Channel.BM25, List.of(hit(evidence("ev-current-bm25", "复合问题正文"), 1))),
                        new RankedChannel(Channel.KNN, List.of(hit(evidence("ev-current-knn", "复合问题向量"), 1)))));
            }
            return new ChannelResults(List.of(
                    new RankedChannel(Channel.BM25, List.of(hit(evidence("ev-time-bm25", "时长正文"), 1))),
                    new RankedChannel(Channel.KNN, List.of(hit(evidence("ev-time-knn", "时长向量"), 1)))));
        }

        @Override
        public List<Evidence> restore(List<CandidateRef> refs) {
            restoreCalls++;
            return refs.stream().map(ref -> evidenceById.get(ref.evidenceId())).toList();
        }

        @Override
        public EvidenceSearchPort.ValidationResult lockEvidenceInTx(Revalidation request) {
            lockCalls++;
            return ValidationResult.valid();
        }

        @Override
        public EvidenceSearchPort.ValidationResult validateLockedEvidenceInTx(Revalidation request) {
            validateCalls++;
            return ValidationResult.valid();
        }

        @Override
        public EmbeddingTarget activeEmbeddingTarget() {
            return ACTIVE;
        }

        private ChannelHit hit(Evidence evidence, int rank) {
            evidenceById.putIfAbsent(evidence.evidenceId(), evidence);
            return new ChannelHit(evidence, rank);
        }

        private Evidence evidence(String id, String text) {
            return new Evidence(id, UUID.randomUUID(), UUID.randomUUID(), UUID.randomUUID(),
                    "chunk-" + id, "scope-1", "gen-1", 2L, 3L,
                    new EvidenceSearchPort.Locator("section-" + id, 0, text.length()), text,
                    List.of(), 1, "标题-" + id);
        }
    }

    private static final class EmptyMedia implements QaMediaPort {
        @Override
        public PreparedMedia readForEvidence(UUID actorId, List<EvidenceLocator> locators,
                MediaBudget budget) {
            return PreparedMedia.empty();
        }

        @Override
        public PreparedMedia readForGeneration(UUID actorId, UUID sessionId,
                List<QaPorts.AttachmentRef> attachments, MediaBudget budget) {
            return PreparedMedia.empty();
        }
    }
}
