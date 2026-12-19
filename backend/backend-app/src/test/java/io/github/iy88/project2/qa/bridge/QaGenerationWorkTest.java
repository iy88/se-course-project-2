package io.github.iy88.project2.qa.bridge;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import io.github.iy88.project2.contracts.course.EvidenceSearchPort;
import io.github.iy88.project2.contracts.course.ModelBudgetPort;
import io.github.iy88.project2.contracts.course.ModelCosting;
import io.github.iy88.project2.contracts.course.ModelUsagePort;
import io.github.iy88.project2.core.security.access.AccessLevel;
import io.github.iy88.project2.course.contracts.model.GenerationProvider;
import io.github.iy88.project2.model.ModelCompletionReceipt;
import io.github.iy88.project2.model.QaModelCalls;
import io.github.iy88.project2.qa.QaPorts;
import io.github.iy88.project2.qa.generation.GenerationStage;
import io.github.iy88.project2.qa.generation.GenerationWorkContext;
import io.github.iy88.project2.qa.generation.GenerationWorkFailure;
import io.github.iy88.project2.qa.generation.GenerationWorkResult;
import io.github.iy88.project2.qa.generation.QaGenerationEntity;
import io.github.iy88.project2.qa.rag.QaMediaPort;
import io.github.iy88.project2.qa.rag.RagPipeline;
import io.github.iy88.project2.qa.rag.Utf8UpperBoundTokenCounter;
import io.github.iy88.project2.qa.stream.StreamBatchCredentials;
import io.github.iy88.project2.qa.stream.StreamBatchPolicy;
import io.github.iy88.project2.qa.stream.StreamEvents;
import io.github.iy88.project2.qa.stream.StreamException;
import io.github.iy88.project2.qa.stream.StreamTerminalCredential;
import io.github.iy88.project2.qa.stream.StreamWriter;
import java.math.BigDecimal;
import java.time.Clock;
import java.time.Instant;
import java.time.ZoneOffset;
import java.util.ArrayList;
import java.util.List;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.function.Consumer;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

class QaGenerationWorkTest {
    private static final Instant NOW = Instant.parse("2026-12-08T00:00:00Z");
    private static final Clock CLOCK = Clock.fixed(NOW, ZoneOffset.UTC);

    private final List<String> trace = new ArrayList<>();
    private final List<QaModelCalls.QaCall> calls = new ArrayList<>();
    private final List<StreamCredentialsAndEvent> streamed = new ArrayList<>();
    private final List<ModelCompletionReceipt> receipts = new ArrayList<>();
    private final FakeDependencies dependencies = new FakeDependencies(trace);
    private final FakeMutations mutations = new FakeMutations(trace);
    private final FakeSearch search = new FakeSearch(trace);
    private final FakeMedia media = new FakeMedia();
    private final FakeProvider provider = new FakeProvider(trace);
    private final FakeEmbedding embedding = new FakeEmbedding(trace);
    private final FakeStreamWriter streamWriter = new FakeStreamWriter(streamed, trace);
    private final FakeCalls modelCalls = new FakeCalls(calls, trace, receipts);

    private UUID sessionId;
    private UUID actorId;
    private UUID questionId;
    private UUID answerId;
    private UUID requestId;
    private QaPorts.FrozenPath path;
    private QaGenerationEntity generation;
    private GenerationWorkContext context;
    private QaGenerationBridgeSettings settings;

    @BeforeEach
    void setUp() {
        sessionId = UUID.randomUUID();
        actorId = UUID.randomUUID();
        questionId = UUID.randomUUID();
        answerId = UUID.randomUUID();
        requestId = UUID.randomUUID();
        List<QaPorts.MessageRef> orderedContext = List.of(QaPorts.MessageRef.user(questionId));
        path = new QaPorts.FrozenPath(actorId,
                new QaPorts.OriginSnapshot(QaPorts.OriginType.DIRECT, null, null, null, null),
                1L,
                List.of(new QaPorts.FrozenMessage("USER", questionId, "Explain X", List.of())),
                Set.of(), orderedContext);
        generation = QaGenerationEntity.queued(UUID.randomUUID(), sessionId, questionId, answerId,
                actorId, AccessLevel.STUDENT, requestId, "hash", NOW.plusSeconds(120), NOW);
        assertThat(generation.startExecution(0, 1, NOW, NOW.plusSeconds(60))).isTrue();
        context = new GenerationWorkContext(generation.id(), sessionId, actorId, AccessLevel.STUDENT,
                questionId, answerId, requestId, orderedContext, GenerationStage.ACCEPTED, 0, 1, 1,
                generation.streamAttemptId(), 1L, 0L, NOW, NOW.plusSeconds(120), NOW.plusSeconds(60));
        settings = new QaGenerationBridgeSettings("general-model", "rerank-model",
                new RagPipeline.ModelLimits(100_000, 90_000, 200), RagPipeline.Budget.defaults(),
                "price-v1", 100L);
        search.evidence = List.of(evidence());
        provider.rerankReply = new GenerationProvider.RerankResult("rr-1",
                List.of(new GenerationProvider.RerankItem(0, 0.95)),
                new GenerationProvider.Usage(30L, null, 30L, null));
        provider.deltas = List.of(
                new GenerationProvider.GenerationDelta(GenerationProvider.DeltaKind.TEXT, "Hel"),
                new GenerationProvider.GenerationDelta(GenerationProvider.DeltaKind.TEXT, "lo"));
        provider.generationReply = new GenerationProvider.GenerationResult("gen-1", "stop",
                new GenerationProvider.Usage(120L, 20L, 140L, 5L), "Hello", "");
    }

    @Test
    void chainsStagesWithDependencyLockOrderSourcesBeforeDeltasAndModelCallbacks() {
        GenerationWorkResult result = work().execute(context);

        assertThat(result).isEqualTo(GenerationWorkResult.completed());
        assertThat(trace).containsSubsequence(
                "stage:PLAN", "probe", "stage:QUERY_EMBEDDING", "lockSources", "lockSession",
                "validateOwnerPath", "validateDeps", "embed", "stage:RETRIEVAL", "search",
                "stage:RERANK", "lockSources", "lockSession", "validateDeps", "provider:rerank",
                "stage:PREPARE", "stage:GENERATE", "lockSources", "lockSession", "validateDeps",
                "stream:sources", "provider:stream", "stream:delta:Hel", "stream:delta:lo");
        assertThat(search.revalidations).hasSize(2);
        assertThat(search.revalidations.getLast().scope()).isEqualTo(EvidenceSearchPort.Scope.all());
        assertThat(search.revalidations.getLast().evidence()).hasSize(1);
        assertThat(search.revalidations.getLast().evidence().getFirst().materialVersionId())
                .isEqualTo(evidence().materialVersionId());
        assertThat(search.revalidations.getLast().evidence().getFirst().materialFileId())
                .isEqualTo(evidence().materialFileId());
        assertThat(embedding.invocations).containsExactly("embed:Explain X:" + actorId + ":" + answerId);
        assertThat(search.queries).hasSize(1);
        assertThat(search.queries.getFirst().text()).isEqualTo("Explain X");
        assertThat(search.queries.getFirst().queryVector()).containsExactly(0.5f, 0.25f);
        assertThat(search.queries.getFirst().scope()).isEqualTo(EvidenceSearchPort.Scope.all());

        assertThat(calls).hasSize(2);
        assertThat(calls.get(0).operation()).isEqualTo(ModelUsagePort.Operation.RERANK);
        assertThat(calls.get(0).model()).isEqualTo("rerank-model");
        assertThat(calls.get(0).purpose()).isEqualTo(ModelUsagePort.Purpose.QA_RERANK);
        assertThat(calls.get(0).actor()).isEqualTo(ModelBudgetPort.Actor.account(actorId));
        assertThat(calls.get(0).deadline()).isEqualTo(NOW.plusSeconds(60));
        assertThat(calls.get(1).operation()).isEqualTo(ModelUsagePort.Operation.GENERATION);
        assertThat(calls.get(1).model()).isEqualTo("general-model");
        assertThat(calls.get(1).purpose()).isEqualTo(ModelUsagePort.Purpose.QA_GENERATION);
        assertThat(calls.get(1).rates()).isEqualTo(ModelCosting.GENERATION);
        assertThat(calls.get(1).estimatedTokens()).isGreaterThan(200L);
        assertThat(calls.get(1).deadline()).isEqualTo(NOW.plusSeconds(60));
        assertThat(calls.get(1).answerVersionId()).isEqualTo(answerId);

        assertThat(streamed).hasSize(3);
        StreamCredentialsAndEvent sources = streamed.get(0);
        assertThat(sources.eventType()).isEqualTo(StreamEvents.SOURCES);
        assertThat(sources.credentials().batchNo()).isEqualTo(1);
        assertThat(sources.credentials().attemptId()).isEqualTo(generation.streamAttemptId());
        assertThat(sources.credentials().producerExecutionEpoch()).isEqualTo(1L);
        assertThat(sources.credentials().payloadHash()).isNotBlank();
        StreamEvents.Sources sourcesPayload = (StreamEvents.Sources) sources.payload();
        assertThat(sourcesPayload.answerVersionId()).isEqualTo(answerId);
        assertThat(sourcesPayload.addedVersionIds()).containsExactly(evidence().materialVersionId());
        assertThat(sourcesPayload.sourceSummaries()).hasSize(1);
        assertThat(sourcesPayload.sourceSummaries().getFirst().materialId())
                .isEqualTo(evidence().materialId());
        assertThat(sourcesPayload.sourceSummaries().getFirst().locators()).hasSize(1);

        StreamCredentialsAndEvent firstDelta = streamed.get(1);
        StreamCredentialsAndEvent secondDelta = streamed.get(2);
        assertThat(firstDelta.eventType()).isEqualTo(StreamEvents.DELTA);
        assertThat(firstDelta.credentials().batchNo()).isEqualTo(2);
        assertThat(firstDelta.credentials().payloadHash())
                .isNotEqualTo(secondDelta.credentials().payloadHash());
        StreamEvents.Delta delta1 = (StreamEvents.Delta) firstDelta.payload();
        StreamEvents.Delta delta2 = (StreamEvents.Delta) secondDelta.payload();
        assertThat(delta1.markdownAppend()).isEqualTo("Hel");
        assertThat(delta2.markdownAppend()).isEqualTo("lo");
        assertThat(delta1.kind()).isEqualTo(QaPorts.PartKind.MATERIAL.name());
        assertThat(delta1.partId()).isEqualTo(delta2.partId());
        assertThat(delta1.partId()).isNotNull();
        assertThat(receipts).hasSize(1);
        ModelCompletionReceipt receipt = receipts.getFirst();
        assertThat(receipt.generationId()).isEqualTo(generation.id());
        assertThat(receipt.attemptId()).isEqualTo(generation.streamAttemptId());
        assertThat(receipt.producerExecutionEpoch()).isEqualTo(1L);
        assertThat(receipt.finalBatchNo()).isEqualTo(3L);
        assertThat(receipt.taskId()).isNotNull();
    }

    @Test
    void invalidDependencyStopsBeforeEmbeddingRerankOrStreaming() {
        dependencies.validation = new QaPorts.DependencyResult(QaPorts.DependencyState.INVALID,
                "material replaced");

        assertThatThrownBy(() -> work().execute(context))
                .isInstanceOf(GenerationWorkFailure.class)
                .satisfies(failure -> {
                    GenerationWorkFailure workFailure = (GenerationWorkFailure) failure;
                    assertThat(workFailure.failureCode()).isEqualTo(QaGenerationWork.DEPENDENCY_INVALID);
                    assertThat(workFailure.retryable()).isFalse();
                });
        assertThat(trace).doesNotContain("embed", "search", "provider:rerank", "provider:stream",
                "stream:sources");
        assertThat(trace.indexOf("lockSources")).isLessThan(trace.indexOf("lockSession"));
    }

    @Test
    void dependencyProbeFailureIsRetryableAndTouchesNoModelOrStream() {
        dependencies.probeFailure = new IllegalStateException("OSS unavailable");

        assertThatThrownBy(() -> work().execute(context))
                .isInstanceOf(GenerationWorkFailure.class)
                .satisfies(failure -> {
                    GenerationWorkFailure workFailure = (GenerationWorkFailure) failure;
                    assertThat(workFailure.failureCode()).isEqualTo(QaGenerationWork.DEPENDENCY_UNAVAILABLE);
                    assertThat(workFailure.retryable()).isTrue();
                });
        assertThat(calls).isEmpty();
        assertThat(streamed).isEmpty();
    }

    @Test
    void rerankBudgetDenialCodeSurvivesRagPipelineWrapping() {
        modelCalls.forced = new QaModelCalls.CallResult(UUID.randomUUID(), QaModelCalls.CallState.BUDGET_DENIED,
                ModelUsagePort.Outcome.PREPARED, false, false, null, ModelBudgetPort.Usage.EMPTY, null,
                "MODEL_BUDGET_BUDGET_EXCEEDED", false, null, ModelBudgetPort.DenialReason.BUDGET_EXCEEDED);
        modelCalls.forcedOperation = ModelUsagePort.Operation.RERANK;

        assertThatThrownBy(() -> work().execute(context))
                .isInstanceOf(GenerationWorkFailure.class)
                .satisfies(failure -> {
                    GenerationWorkFailure workFailure = (GenerationWorkFailure) failure;
                    assertThat(workFailure.failureCode()).isEqualTo("MODEL_BUDGET_BUDGET_EXCEEDED");
                    assertThat(workFailure.retryable()).isFalse();
                });
        assertThat(trace).doesNotContain("provider:rerank", "provider:stream", "stream:sources");
        assertThat(streamed).isEmpty();
        assertThat(receipts).isEmpty();
    }

    @Test
    void replacedEvidenceStopsRerankBeforeProviderOrSources() {
        search.lockResults.add(new EvidenceSearchPort.ValidationResult(
                EvidenceSearchPort.ValidationState.INVALID, "material version replaced"));

        assertThatThrownBy(() -> work().execute(context))
                .isInstanceOf(GenerationWorkFailure.class)
                .satisfies(failure -> {
                    GenerationWorkFailure workFailure = (GenerationWorkFailure) failure;
                    assertThat(workFailure.failureCode()).isEqualTo(QaGenerationWork.DEPENDENCY_INVALID);
                    assertThat(workFailure.retryable()).isFalse();
                });
        assertThat(trace.subList(trace.indexOf("stage:RERANK"), trace.size()))
                .doesNotContain("lockSession", "provider:rerank", "provider:stream",
                "stream:sources");
        assertThat(trace.lastIndexOf("lockSources")).isLessThan(trace.indexOf("lockEvidence"));
        assertThat(streamed).isEmpty();
        assertThat(receipts).isEmpty();
    }

    @Test
    void unknownEvidenceLockStopsRerankAsRetryableDependencyFailure() {
        search.lockResults.add(new EvidenceSearchPort.ValidationResult(
                EvidenceSearchPort.ValidationState.UNAVAILABLE, "material lock unavailable"));

        assertThatThrownBy(() -> work().execute(context))
                .isInstanceOf(GenerationWorkFailure.class)
                .satisfies(failure -> {
                    GenerationWorkFailure workFailure = (GenerationWorkFailure) failure;
                    assertThat(workFailure.failureCode()).isEqualTo(QaGenerationWork.DEPENDENCY_UNAVAILABLE);
                    assertThat(workFailure.retryable()).isTrue();
                });
        assertThat(trace).doesNotContain("provider:rerank", "provider:stream", "stream:sources");
        assertThat(streamed).isEmpty();
    }

    @Test
    void replacedEvidenceAfterRerankStopsGenerationBeforeProviderOrSources() {
        search.lockResults.addAll(List.of(validEvidence(),
                new EvidenceSearchPort.ValidationResult(
                        EvidenceSearchPort.ValidationState.INVALID, "scope replaced")));

        assertThatThrownBy(() -> work().execute(context))
                .isInstanceOf(GenerationWorkFailure.class)
                .satisfies(failure -> {
                    GenerationWorkFailure workFailure = (GenerationWorkFailure) failure;
                    assertThat(workFailure.failureCode()).isEqualTo(QaGenerationWork.DEPENDENCY_INVALID);
                    assertThat(workFailure.retryable()).isFalse();
                });
        assertThat(trace).contains("provider:rerank")
                .doesNotContain("provider:stream", "stream:sources");
        assertThat(streamed).isEmpty();
        assertThat(receipts).isEmpty();
    }

    @Test
    void unknownEvidenceValidationAfterRerankStopsGenerationAsRetryable() {
        search.validateResults.addAll(List.of(validEvidence(), new EvidenceSearchPort.ValidationResult(
                EvidenceSearchPort.ValidationState.UNAVAILABLE, "snapshot unavailable")));

        assertThatThrownBy(() -> work().execute(context))
                .isInstanceOf(GenerationWorkFailure.class)
                .satisfies(failure -> {
                    GenerationWorkFailure workFailure = (GenerationWorkFailure) failure;
                    assertThat(workFailure.failureCode()).isEqualTo(QaGenerationWork.DEPENDENCY_UNAVAILABLE);
                    assertThat(workFailure.retryable()).isTrue();
                });
        assertThat(trace).contains("provider:rerank")
                .doesNotContain("provider:stream", "stream:sources");
        assertThat(streamed).isEmpty();
    }

    @Test
    void streamWriteFailureAbortsGenerationAndReportsStreamFailure() {
        streamWriter.failOnDelta = true;

        assertThatThrownBy(() -> work().execute(context))
                .isInstanceOf(GenerationWorkFailure.class)
                .satisfies(failure -> {
                    GenerationWorkFailure workFailure = (GenerationWorkFailure) failure;
                    assertThat(workFailure.failureCode()).isEqualTo(QaGenerationWork.STREAM_WRITE_FAILED);
                    assertThat(workFailure.retryable()).isFalse();
                });
        assertThat(streamed).hasSize(1);
        assertThat(streamed.getFirst().eventType()).isEqualTo(StreamEvents.SOURCES);
        assertThat(receipts).isEmpty();
    }

    @Test
    void expiredExecutionDeadlineFailsBeforeExternalCalls() {
        GenerationWorkContext expired = new GenerationWorkContext(generation.id(), sessionId, actorId,
                AccessLevel.STUDENT, questionId, answerId, requestId, context.orderedContext(),
                GenerationStage.ACCEPTED, 0, 1, 1, generation.streamAttemptId(), 1L, 0L,
                NOW, NOW.plusSeconds(120), NOW);

        assertThatThrownBy(() -> work().execute(expired))
                .isInstanceOf(GenerationWorkFailure.class)
                .satisfies(failure -> {
                    GenerationWorkFailure workFailure = (GenerationWorkFailure) failure;
                    assertThat(workFailure.failureCode()).isEqualTo(QaGenerationWork.GENERATION_TIMEOUT);
                    assertThat(workFailure.retryable()).isFalse();
                });
        assertThat(trace).isEmpty();
        assertThat(streamed).isEmpty();
    }

    private QaGenerationWork work() {
        RagPipeline pipeline = new RagPipeline(search, media, new Utf8UpperBoundTokenCounter(100L));
        QaModelCallGateway gateway = new QaModelCallGateway(provider, modelCalls, settings);
        QaStageProgression stages = (ignored, stage) -> trace.add("stage:" + stage.name());
        var reads = org.mockito.Mockito.mock(QaPorts.QaReadPort.class);
        org.mockito.Mockito.when(reads.readFrozenPath(org.mockito.ArgumentMatchers.any(),
                org.mockito.ArgumentMatchers.any(), org.mockito.ArgumentMatchers.any())).thenAnswer(invocation -> path);
        return new QaGenerationWork(pipeline, reads, dependencies, mutations, gateway,
                embedding, streamWriter, new StreamBatchPolicy(1000, 10_000, 10), stages,
                java.util.function.Supplier::get, settings, CLOCK);
    }

    private static EvidenceSearchPort.ValidationResult validEvidence() {
        return EvidenceSearchPort.ValidationResult.valid();
    }

    private static EvidenceSearchPort.Evidence evidence() {
        return new EvidenceSearchPort.Evidence("ev-1", UUID.fromString("00000000-0000-0000-0000-000000000011"),
                UUID.fromString("00000000-0000-0000-0000-000000000012"),
                UUID.fromString("00000000-0000-0000-0000-000000000013"), "chunk-1", "scope-1",
                "gen-1", 3L, 7L, new EvidenceSearchPort.Locator("section-1", 0, 10),
                "X is defined in the course material.", List.of(), 1, "Course material title");
    }

    private record StreamCredentialsAndEvent(StreamBatchCredentials credentials, String eventType,
            Object payload) { }

    private static final class FakeDependencies implements QaPorts.DependencyAccess {
        private final List<String> trace;
        private QaPorts.DependencyResult validation = QaPorts.DependencyResult.valid();
        private RuntimeException probeFailure;

        private FakeDependencies(List<String> trace) {
            this.trace = trace;
        }

        @Override
        public QaPorts.ProbeStamp probe(QaPorts.DependencySet dependencies) {
            trace.add("probe");
            if (probeFailure != null) {
                throw probeFailure;
            }
            return new QaPorts.ProbeStamp("stamp");
        }

        @Override
        public void lockSourcesInTx(QaPorts.DependencySet dependencies) {
            trace.add("lockSources");
        }

        @Override
        public QaPorts.DependencyResult validateLockedDependenciesInTx(QaPorts.DependencySet dependencies,
                QaPorts.ProbeStamp stamp) {
            trace.add("validateDeps");
            return validation;
        }
    }

    private static final class FakeMutations implements QaPorts.QaMutationPort {
        private final List<String> trace;
        private final AtomicInteger seq = new AtomicInteger();

        private FakeMutations(List<String> trace) {
            this.trace = trace;
        }

        @Override
        public long nextStreamSeqInTx(UUID sessionId) {
            return seq.incrementAndGet();
        }

        @Override
        public QaPorts.LockedQa lockForGeneration(UUID sessionId, UUID generationId, UUID answerVersionId) {
            trace.add("lockSession");
            return new QaPorts.LockedQa(1L, 0L, null);
        }

        @Override
        public void validateOwnerAndPath(UUID sessionId, UUID generationId, UUID answerVersionId) {
            trace.add("validateOwnerPath");
        }

        @Override
        public void completeInTx(UUID generationId, UUID answerVersionId, String terminalState,
                String failureCode, Instant endedAt) {
        }
    }

    private static final class FakeSearch implements EvidenceSearchPort {
        private final List<String> trace;
        private final List<Query> queries = new ArrayList<>();
        private final List<Revalidation> revalidations = new ArrayList<>();
        private final List<ValidationResult> lockResults = new ArrayList<>();
        private final List<ValidationResult> validateResults = new ArrayList<>();
        private List<Evidence> evidence = List.of();

        private FakeSearch(List<String> trace) {
            this.trace = trace;
        }

        @Override
        public List<Evidence> search(Query query) {
            trace.add("search");
            queries.add(query);
            return evidence;
        }

        @Override
        public ValidationResult lockEvidenceInTx(Revalidation request) {
            trace.add("lockEvidence");
            revalidations.add(request);
            return lockResults.isEmpty() ? ValidationResult.valid() : lockResults.removeFirst();
        }

        @Override
        public ValidationResult validateLockedEvidenceInTx(Revalidation request) {
            trace.add("validateEvidence");
            return validateResults.isEmpty() ? ValidationResult.valid() : validateResults.removeFirst();
        }
    }

    private static final class FakeMedia implements QaMediaPort {
        @Override
        public PreparedMedia readForEvidence(UUID actorId, List<EvidenceLocator> locators, MediaBudget budget) {
            return PreparedMedia.empty();
        }

        @Override
        public PreparedMedia readForGeneration(UUID actorId, UUID sessionId,
                List<QaPorts.AttachmentRef> attachments, MediaBudget budget) {
            return PreparedMedia.empty();
        }
    }

    private static final class FakeEmbedding implements QaQueryEmbedding {
        private final List<String> trace;
        private final List<String> invocations = new ArrayList<>();

        private FakeEmbedding(List<String> trace) {
            this.trace = trace;
        }

        @Override
        public float[] embed(String text, UUID actorId, UUID answerVersionId) {
            trace.add("embed");
            invocations.add("embed:" + text + ":" + actorId + ":" + answerVersionId);
            return new float[] {0.5f, 0.25f};
        }
    }

    private static final class FakeProvider implements GenerationProvider {
        private final List<String> trace;
        private RerankResult rerankReply;
        private GenerationResult generationReply;
        private List<GenerationDelta> deltas = List.of();

        private FakeProvider(List<String> trace) {
            this.trace = trace;
        }

        @Override
        public String provider() {
            return "dashscope";
        }

        @Override
        public GenerationResult stream(GenerationRequest request, Consumer<GenerationDelta> onDelta) {
            trace.add("provider:stream");
            for (GenerationDelta delta : deltas) {
                onDelta.accept(delta);
            }
            return generationReply;
        }

        @Override
        public RerankResult rerank(RerankRequest request) {
            trace.add("provider:rerank");
            return rerankReply;
        }
    }

    private static final class FakeCalls implements QaModelCalls {
        private final List<QaCall> calls;
        private final List<String> trace;
        private final List<ModelCompletionReceipt> receipts;
        private CallResult forced;
        private ModelUsagePort.Operation forcedOperation;

        private FakeCalls(List<QaCall> calls, List<String> trace, List<ModelCompletionReceipt> receipts) {
            this.calls = calls;
            this.trace = trace;
            this.receipts = receipts;
        }

        @Override
        public CallResult call(QaCall call, ProviderCallback callback) {
            calls.add(call);
            if (forced != null && call.operation() == forcedOperation) {
                return forced;
            }
            ProviderReply reply;
            try {
                reply = callback.invoke(new ProviderInvocation(call.callId(), call.taskId(), call.itemId(),
                        call.answerVersionId(), call.provider(), call.model(), call.operation(), call.purpose(),
                        NOW, call.deadline(), () -> { }));
            } catch (Exception failure) {
                reply = ProviderReply.unknown("MODEL_PROVIDER_RESULT_UNKNOWN");
            }
            if (reply.success()) {
                if (reply.receipt() != null) {
                    receipts.add(reply.receipt());
                }
                return new CallResult(call.callId(), CallState.SUCCEEDED, ModelUsagePort.Outcome.SUCCEEDED,
                        true, true, BigDecimal.ZERO, reply.usage(), reply.providerRequestId(), null, false,
                        null, null);
            }
            CallState state = reply.unknownOutcome() ? CallState.UNKNOWN : CallState.FAILED;
            ModelUsagePort.Outcome outcome = reply.unknownOutcome() ? ModelUsagePort.Outcome.UNKNOWN
                    : ModelUsagePort.Outcome.FAILED;
            return new CallResult(call.callId(), state, outcome, true, true, null, reply.usage(),
                    reply.providerRequestId(), reply.errorCode(), reply.retryable(), null, null);
        }

        @Override
        public int recoverExpired() {
            return 0;
        }
    }

    private static final class FakeStreamWriter implements StreamWriter {
        private final List<StreamCredentialsAndEvent> streamed;
        private final List<String> trace;
        private final AtomicInteger seq = new AtomicInteger();
        private boolean failOnDelta;

        private FakeStreamWriter(List<StreamCredentialsAndEvent> streamed, List<String> trace) {
            this.streamed = streamed;
            this.trace = trace;
        }

        @Override
        public WriteResult sources(StreamBatchCredentials credentials, StreamEvents.Sources sources) {
            trace.add("stream:sources");
            streamed.add(new StreamCredentialsAndEvent(credentials, StreamEvents.SOURCES, sources));
            return result(credentials);
        }

        @Override
        public WriteResult delta(StreamBatchCredentials credentials, StreamEvents.Delta delta) {
            if (failOnDelta) {
                throw new StreamException(StreamException.Code.INVALID_REQUEST, "delta failed");
            }
            trace.add("stream:delta:" + delta.markdownAppend());
            streamed.add(new StreamCredentialsAndEvent(credentials, StreamEvents.DELTA, delta));
            return result(credentials);
        }

        @Override
        public WriteResult terminal(StreamBatchCredentials credentials, StreamEvents.Terminal terminal,
                StreamTerminalCredential finalCredential) {
            throw new UnsupportedOperationException("terminal is owned by the generation worker");
        }

        private WriteResult result(StreamBatchCredentials credentials) {
            long value = seq.incrementAndGet();
            return new WriteResult(value, value, credentials.batchNo(), false);
        }
    }
}
