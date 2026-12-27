package io.github.iy88.project2.qa.messaging;

import static org.mockito.AdditionalAnswers.delegatesTo;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyBoolean;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

import io.github.iy88.project2.contracts.course.EvidenceSearchPort;
import io.github.iy88.project2.contracts.course.EvidenceSearchPort.CandidateRef;
import io.github.iy88.project2.contracts.course.EvidenceSearchPort.Channel;
import io.github.iy88.project2.contracts.course.EvidenceSearchPort.ChannelHit;
import io.github.iy88.project2.contracts.course.EvidenceSearchPort.ChannelResults;
import io.github.iy88.project2.contracts.course.EvidenceSearchPort.RankedChannel;
import io.github.iy88.project2.contracts.course.ModelDispatchTiming;
import io.github.iy88.project2.contracts.course.ModelUsagePort;
import io.github.iy88.project2.contracts.course.MaterialSourcePorts;
import io.github.iy88.project2.contracts.course.MaterialSourcePorts.CitationSource;
import io.github.iy88.project2.core.security.access.AccessLevel;
import io.github.iy88.project2.course.contracts.model.GenerationProvider;
import io.github.iy88.project2.model.QaModelCalls;
import io.github.iy88.project2.qa.QaGenerationOptions;
import io.github.iy88.project2.qa.bridge.QaGenerationBridgeSettings;
import io.github.iy88.project2.qa.QaPorts;
import io.github.iy88.project2.qa.generation.GenerationCompletionReceipt;
import io.github.iy88.project2.qa.generation.GenerationStage;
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
import io.github.iy88.project2.search.embedding.EmbeddingService;
import io.github.iy88.project2.search.embedding.EmbeddingSettings;
import jakarta.persistence.EntityManager;
import java.math.BigDecimal;
import java.time.Instant;
import java.util.ArrayList;
import java.util.Collection;
import java.util.Comparator;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.AtomicLong;
import java.util.function.Consumer;
import java.util.stream.Collectors;

import org.springframework.data.jpa.repository.support.JpaRepositoryFactory;
import org.springframework.jdbc.core.JdbcTemplate;

/** Business-port fixture for the real QA stage worker role-chain regression. */
final class GenerationWorkerChainFixture {
    static final String PREFIX = "Prefix before failover.";
    private static final String SUFFIX_START = "The next paragraph starts here.";
    private static final String SUFFIX_END = "This line is generated after reconnect.";
    static final String SUFFIX = SUFFIX_START + "\n" + SUFFIX_END;
    static final Map<String, String> MODEL_SETTINGS = Map.ofEntries(
            Map.entry("DASHSCOPE_GENERAL_MODEL", "general-model"),
            Map.entry("DASHSCOPE_RERANKER_MODEL", "rerank-model"),
            Map.entry("LLM_CONTEXT_LIMIT_TOKENS", "10000"),
            Map.entry("LLM_INPUT_LIMIT_TOKENS", "8000"),
            Map.entry("LLM_MAX_OUTPUT_TOKENS", "200"),
            Map.entry("LLM_THINKING_INPUT_LIMIT_TOKENS", "8000"),
            Map.entry("QA_PLAN_MAX_SUBQUERIES", "4"),
            Map.entry("QA_PLAN_MAX_INPUT_TOKENS", "2048"),
            Map.entry("QA_PLAN_MAX_OUTPUT_TOKENS", "200"),
            Map.entry("QA_PLAN_TIMEOUT_MS", "15000"),
            Map.entry("QA_RERANK_MIN_SCORE", "0.60"),
            Map.entry("QA_HISTORY_VECTOR_ENHANCEMENT_ENABLED", "false"),
            Map.entry("QA_HISTORY_VECTOR_WEIGHT", "0.0"),
            Map.entry("APP_LLM_QUOTA_PRICING_VERSION", "price-test"));
    static final QaGenerationOptions.Resolved DEFAULT_OPTIONS = configuredOptions();

    private static QaGenerationOptions.Resolved configuredOptions() {
        var environment = new org.springframework.mock.env.MockEnvironment();
        MODEL_SETTINGS.forEach(environment::setProperty);
        var settings = QaGenerationBridgeSettings.fromEnvironment(environment);
        var options = new QaGenerationOptions.Policy(settings.optionsVersion(), true,
                QaGenerationOptions.Policy.dashScopeVerified().supportedThinkingLevels());
        return QaGenerationOptions.resolve(QaGenerationOptions.Request.defaults(), options);
    }

    private final Instant now = Instant.now();
    private final QaGenerationRepository generations = mock(QaGenerationRepository.class);
    private final QaGenerationContextRepository contexts = mock(QaGenerationContextRepository.class);
    private final QaGenerationModelStageRepository stageStore =
            mock(QaGenerationModelStageRepository.class);
    private final QaPorts.QaMutationPort mutations = mock(QaPorts.QaMutationPort.class);
    private final QaPorts.QaReadPort reads = mock(QaPorts.QaReadPort.class);
    private final QaPorts.DependencyAccess dependencies = mock(QaPorts.DependencyAccess.class);
    private final EvidenceSearchPort search = mock(EvidenceSearchPort.class);
    private final QaMediaPort media = mock(QaMediaPort.class);
    private final EmbeddingService embedding = mock(EmbeddingService.class);
    private final Map<UUID, QaGenerationModelStageEntity> stageRows = new ConcurrentHashMap<>();
    private final Map<String, EvidenceSearchPort.Evidence> evidenceById = new ConcurrentHashMap<>();
    private final AtomicInteger embeddingCalls = new AtomicInteger();
    private final AtomicLong streamSequence = new AtomicLong();
    private final AtomicInteger lockCalls = new AtomicInteger();
    private final CountDownLatch prefixEmitted = new CountDownLatch(1);
    private final CountDownLatch releaseGeneration = new CountDownLatch(1);
    private final ReceiptPort receipts = new ReceiptPort();
    private final RecordingCalls calls = new RecordingCalls(receipts);
    private final StubProvider provider = new StubProvider(prefixEmitted, releaseGeneration);

    private final JdbcTemplate database;
    private final UUID sessionId;
    private final UUID actorId;
    private final UUID questionId;
    private final UUID answerId;
    private final QaGenerationEntity generation;
    private final QaGenerationModelStageEntity initialStage;
    private final RagPipeline ragPipeline;

    GenerationWorkerChainFixture(JdbcTemplate database) {
        this.database = database;
        sessionId = UUID.randomUUID();
        actorId = UUID.randomUUID();
        questionId = UUID.randomUUID();
        answerId = UUID.randomUUID();
        UUID taskId = UUID.randomUUID();
        UUID itemId = UUID.randomUUID();
        generation = QaGenerationEntity.queued(UUID.randomUUID(), sessionId, questionId, answerId,
                actorId, AccessLevel.STUDENT, UUID.randomUUID(), "qa-worker-chain",
                now.plusSeconds(120), now, DEFAULT_OPTIONS);
        if (!generation.startExecution(0, 1, now, now.plusSeconds(60))) {
            throw new IllegalStateException("failed to start fixture generation");
        }
        if (!generation.advanceStage(GenerationStage.QUERY_EMBEDDING, taskId, 0, null)) {
            throw new IllegalStateException("failed to advance fixture generation");
        }
        initialStage = QaGenerationModelStageEntity.queued(taskId, itemId, generation.id(), 1,
                GenerationStage.QUERY_EMBEDDING, QaGenerationTopology.MODEL_QUERY_EMBEDDING,
                generation.executionEpoch(), now);
        stageRows.put(taskId, initialStage);
        configureRepositories();
        configurePorts();
        ragPipeline = new RagPipeline(search, media, new Utf8UpperBoundTokenCounter(100L));
    }

    private void configureRepositories() {
        when(generations.findById(generation.id())).thenReturn(Optional.of(generation));
        when(generations.findLocked(generation.id(), sessionId)).thenReturn(Optional.of(generation));
        when(generations.findLockedById(generation.id())).thenReturn(Optional.of(generation));
        when(generations.findByAnswerVersionId(answerId)).thenReturn(Optional.of(generation));
        when(contexts.findByIdGenerationIdOrderByIdOrdinalAsc(generation.id())).thenReturn(List.of());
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
                    GenerationStage requestedStage = invocation.getArgument(1);
                    TaskState requestedState = invocation.getArgument(2);
                    return stageRows.values().stream()
                            .filter(row -> row.generationId().equals(generationId)
                                    && row.stage() == requestedStage
                                    && row.taskState() == requestedState)
                            .max(Comparator.comparingLong(
                                    QaGenerationModelStageEntity::stageRevision));
                });
    }

    private void configurePorts() {
        when(mutations.nextStreamSeqInTx(any(UUID.class)))
                .thenAnswer(ignored -> streamSequence.incrementAndGet());
        when(mutations.lockStagePath(sessionId, actorId, questionId, answerId))
                .thenAnswer(ignored -> mutations.lockForGeneration(sessionId, generation.id(), answerId) != null);
        when(mutations.lockForGeneration(any(), any(), any())).thenAnswer(ignored -> {
            if (database != null) {
                database.queryForObject("SELECT id FROM public.qa_session WHERE id = ? FOR UPDATE",
                        UUID.class, sessionId);
            }
            lockCalls.incrementAndGet();
            return new QaPorts.LockedQa(1, 0, null);
        });
        QaPorts.FrozenPath path = new QaPorts.FrozenPath(actorId,
                new QaPorts.OriginSnapshot(QaPorts.OriginType.DIRECT, null, null, null, null), 1L,
                List.of(new QaPorts.FrozenMessage("USER", questionId, "Explain X", List.of())),
                Set.of(), List.of(QaPorts.MessageRef.user(questionId)), false, false);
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
                "Y is defined in another course material.", List.of(), 2,
                "Second material title");
        evidenceById.put(evidenceOne.evidenceId(), evidenceOne);
        evidenceById.put(evidenceTwo.evidenceId(), evidenceTwo);
        when(search.searchByChannel(any())).thenReturn(new ChannelResults(List.of(new RankedChannel(
                Channel.BM25, List.of(new ChannelHit(evidenceOne, 1), new ChannelHit(evidenceTwo, 2))))));
        when(search.restore(any())).thenAnswer(invocation -> {
            List<CandidateRef> refs = invocation.getArgument(0);
            return refs.stream().map(ref -> evidenceById.get(ref.evidenceId())).toList();
        });
        when(search.lockEvidenceInTx(any())).thenReturn(EvidenceSearchPort.ValidationResult.valid());
        when(search.validateLockedEvidenceInTx(any()))
                .thenReturn(EvidenceSearchPort.ValidationResult.valid());
        when(media.readForEvidence(any(), any(), any()))
                .thenReturn(QaMediaPort.PreparedMedia.empty());
        when(media.readForGeneration(any(), any(), any(), any()))
                .thenReturn(QaMediaPort.PreparedMedia.empty());
        when(embedding.queryForQa(any(), any(), any())).thenAnswer(ignored -> {
            embeddingCalls.incrementAndGet();
            return new float[] {0.5f, 0.25f};
        });
        when(embedding.settings()).thenReturn(
                EmbeddingSettings.derive("qa-worker-chain-embedding", 2, 1000, "rag-chunks-gworker-chain-"));
    }

    QaGenerationRepository generations(EntityManager entities) {
        if (database == null) {
            // Generation transitions are in memory, but output acceptance uses the production SQL
            // inside the terminal transaction, including uncommitted seals.
            when(generations.hasRecordedOutput(any(), any(), any(), anyBoolean())).thenAnswer(invocation ->
                    entities.createNativeQuery(QaGenerationRepository.RECORDED_OUTPUT)
                            .setParameter("generationId", invocation.getArgument(0, UUID.class))
                            .setParameter("taskId", invocation.getArgument(1, UUID.class))
                            .setParameter("answerId", invocation.getArgument(2, UUID.class))
                            .setParameter("sealed", invocation.getArgument(3, Boolean.class))
                            .getSingleResult());
            return generations;
        }
        var durable = new JpaRepositoryFactory(entities).getRepository(QaGenerationRepository.class);
        return mock(QaGenerationRepository.class, delegatesTo(durable));
    }

    QaGenerationContextRepository contexts() {
        return contexts;
    }

    QaGenerationModelStageRepository stageStore() {
        return stageStore;
    }

    GenerationCompletionReceipt.Reader receipts() {
        return receipts;
    }

    QaPorts.QaMutationPort mutations() {
        return mutations;
    }

    QaPorts.QaReadPort reads() {
        return reads;
    }

    QaPorts.DependencyAccess dependencies() {
        return dependencies;
    }

    EvidenceSearchPort search() {
        return search;
    }

    MaterialSourcePorts materialSources() {
        MaterialSourcePorts materials = mock(MaterialSourcePorts.class);
        when(materials.citationFileNames(any())).thenAnswer(invocation -> {
            Collection<CitationSource> sources = invocation.getArgument(0);
            return sources.stream().collect(Collectors.toMap(source -> source, source -> source.fileId() + ".pdf"));
        });
        return materials;
    }

    RagPipeline ragPipeline() {
        return ragPipeline;
    }

    QaModelCalls modelCalls() {
        return calls;
    }

    GenerationProvider provider() {
        return provider;
    }

    EmbeddingService embedding() {
        return embedding;
    }

    QaGenerationEntity generation() {
        return generation;
    }

    QaGenerationModelStageEntity initialStage() {
        return initialStage;
    }

    List<QaGenerationModelStageEntity> stages() {
        return List.copyOf(stageRows.values());
    }

    QaGenerationModelStageEntity activeStage() {
        return stageRows.get(generation.activeModelTaskId());
    }

    QaGenerationModelStageEntity stageFor(GenerationStage stage) {
        return stageRows.values().stream()
                .filter(row -> row.stage() == stage)
                .findFirst()
                .orElseThrow();
    }

    UUID sessionId() {
        return sessionId;
    }

    UUID actorId() {
        return actorId;
    }

    UUID answerId() {
        return answerId;
    }

    CountDownLatch prefixEmitted() {
        return prefixEmitted;
    }

    CountDownLatch releaseGeneration() {
        return releaseGeneration;
    }

    int embeddingCalls() {
        return embeddingCalls.get();
    }

    long lockCalls() {
        return lockCalls.get();
    }

    int streamCalls() {
        return provider.streamCalls();
    }

    int rerankCalls() {
        return provider.rerankCalls();
    }

    int modelCallCount() {
        return calls.callCount();
    }

    GenerationCompletionReceipt latestReceipt() {
        return receipts.latest(generation.id());
    }

    private static final class ReceiptPort implements GenerationCompletionReceipt.Reader {
        private final Map<UUID, GenerationCompletionReceipt> byTask = new ConcurrentHashMap<>();
        private final Map<UUID, GenerationCompletionReceipt> latestByGeneration =
                new ConcurrentHashMap<>();

        void record(GenerationCompletionReceipt receipt) {
            byTask.put(receipt.taskId(), receipt);
            latestByGeneration.put(receipt.generationId(), receipt);
        }

        GenerationCompletionReceipt latest(UUID generationId) {
            return latestByGeneration.get(generationId);
        }

        @Override
        public Optional<GenerationCompletionReceipt> findCompletionReceiptByTaskId(UUID id) {
            return Optional.ofNullable(byTask.get(id));
        }

        @Override
        public Optional<GenerationCompletionReceipt> findLatestCompletionReceipt(UUID id) {
            return Optional.ofNullable(latestByGeneration.get(id));
        }
    }

    private static final class RecordingCalls implements QaModelCalls {
        private final ReceiptPort receipts;
        private final AtomicInteger callCount = new AtomicInteger();

        private RecordingCalls(ReceiptPort receipts) {
            this.receipts = receipts;
        }

        @Override
        public CallResult call(QaCall call, ProviderCallback callback) {
            callCount.incrementAndGet();
            ProviderReply reply;
            try {
                Instant sentAt = Instant.now();
                ProviderInvocation invocation = new ProviderInvocation(call.callId(), call.taskId(),
                        call.itemId(), call.answerVersionId(), call.provider(), call.model(),
                        call.operation(), call.purpose(), sentAt, call.deadline(), () -> { }, () -> { },
                        new ModelDispatchTiming(call.purpose(), sentAt, sentAt));
                reply = callback.invoke(invocation);
            } catch (Exception failure) {
                reply = ProviderReply.unknown("MODEL_PROVIDER_RESULT_UNKNOWN");
            }
            if (reply.success()) {
                var receipt = reply.receipt();
                if (receipt != null) {
                    receipts.record(new GenerationCompletionReceipt(receipt.generationId(),
                            receipt.taskId(), receipt.attemptId(), receipt.producerExecutionEpoch(),
                            receipt.finalBatchNo()));
                }
                return new CallResult(call.callId(), CallState.SUCCEEDED,
                        ModelUsagePort.Outcome.SUCCEEDED, true, true, BigDecimal.ZERO,
                        reply.usage(), reply.providerRequestId(), null, false, null, null);
            }
            CallState state = reply.unknownOutcome() ? CallState.UNKNOWN : CallState.FAILED;
            ModelUsagePort.Outcome outcome = reply.unknownOutcome()
                    ? ModelUsagePort.Outcome.UNKNOWN : ModelUsagePort.Outcome.FAILED;
            return new CallResult(call.callId(), state, outcome, true, true, null, reply.usage(),
                    reply.providerRequestId(), reply.errorCode(), reply.retryable(), null, null);
        }

        @Override
        public CallResult callStreamingTask(QaCall call, ProviderCallback callback) {
            return call(call, callback);
        }

        @Override
        public int recoverExpired() {
            return 0;
        }

        int callCount() {
            return callCount.get();
        }
    }

    private static final class StubProvider implements GenerationProvider {
        private final CountDownLatch prefixEmitted;
        private final CountDownLatch releaseGeneration;
        private final AtomicInteger streamCalls = new AtomicInteger();
        private final AtomicInteger rerankCalls = new AtomicInteger();

        private StubProvider(CountDownLatch prefixEmitted, CountDownLatch releaseGeneration) {
            this.prefixEmitted = prefixEmitted;
            this.releaseGeneration = releaseGeneration;
        }

        @Override
        public String provider() {
            return "qa-worker-chain-stub";
        }

        @Override
        public ProviderCapabilities capabilities() {
            return new ProviderCapabilities(Set.of("general-model"), Set.of("general-model"));
        }

        @Override
        public GenerationResult stream(GenerationRequest request, Consumer<GenerationDelta> onDelta) {
            streamCalls.incrementAndGet();
            // The parser emits the first paragraph once it sees the next paragraph start.
            onDelta.accept(new GenerationDelta(DeltaKind.CONTENT,
                    PREFIX + "\n\n" + SUFFIX_START + "\n"));
            prefixEmitted.countDown();
            try {
                if (!releaseGeneration.await(20, TimeUnit.SECONDS)) {
                    throw new IllegalStateException("timed out waiting for generation release gate");
                }
            } catch (InterruptedException interrupted) {
                Thread.currentThread().interrupt();
                throw new IllegalStateException("interrupted waiting for generation release gate",
                        interrupted);
            }
            onDelta.accept(new GenerationDelta(DeltaKind.CONTENT, SUFFIX_END + "\n"));
            return new GenerationResult("provider-request", "stop",
                    new Usage(10L, 5L, 15L, 0L), "", "");
        }

        @Override
        public RerankResult rerank(RerankRequest request) {
            rerankCalls.incrementAndGet();
            List<RerankItem> items = new ArrayList<>(request.documents().size());
            for (int index = 0; index < request.documents().size(); index++) {
                items.add(new RerankItem(index, 0.9));
            }
            return new RerankResult("rerank-request", items, new Usage(10L, 5L, 15L, 0L));
        }

        int streamCalls() {
            return streamCalls.get();
        }

        int rerankCalls() {
            return rerankCalls.get();
        }
    }
}
