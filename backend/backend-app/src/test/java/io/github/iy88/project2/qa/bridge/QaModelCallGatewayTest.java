package io.github.iy88.project2.qa.bridge;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import io.github.iy88.project2.contracts.course.ModelBudgetPort;
import io.github.iy88.project2.contracts.course.ModelCosting;
import io.github.iy88.project2.contracts.course.ModelUsagePort;
import io.github.iy88.project2.core.security.access.AccessLevel;
import io.github.iy88.project2.course.contracts.model.GenerationProvider;
import io.github.iy88.project2.course.contracts.model.GenerationProvider.ReasoningEffort;
import io.github.iy88.project2.model.QaModelCalls;
import io.github.iy88.project2.qa.QaGenerationOptions;
import io.github.iy88.project2.qa.QaGenerationOptions.ThinkingLevel;
import io.github.iy88.project2.qa.QaPorts;
import io.github.iy88.project2.qa.async.QaModelStageWorker;
import io.github.iy88.project2.qa.generation.GenerationStage;
import io.github.iy88.project2.qa.generation.GenerationWorkContext;
import io.github.iy88.project2.qa.generation.GenerationWorkFailure;
import io.github.iy88.project2.qa.rag.PlanSettings;
import io.github.iy88.project2.qa.rag.RagException;
import io.github.iy88.project2.qa.rag.RagMessage;
import io.github.iy88.project2.qa.rag.RagPipeline;
import io.github.iy88.project2.qa.rag.RetrievalOptions;
import java.math.BigDecimal;
import java.time.Clock;
import java.time.Instant;
import java.util.ArrayList;
import java.util.List;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.function.Consumer;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;

class QaModelCallGatewayTest {
    private static final Instant NOW = Instant.parse("2026-12-08T00:00:00Z");
    private static final Instant DEADLINE = NOW.plusSeconds(30);
    private static final QaGenerationOptions.Resolved DEFAULT_OPTIONS = QaGenerationOptions.resolve(
            QaGenerationOptions.Request.defaults(), QaGenerationOptions.Policy.providerDefaultOnly());

    @Test
    void rerankUsesRerankPurposeAndMapsProviderScoresToEvidenceIds() {
        RecordingCalls calls = new RecordingCalls();
        FakeProvider provider = new FakeProvider();
        provider.rerankReply = new GenerationProvider.RerankResult("rr-1",
                List.of(new GenerationProvider.RerankItem(1, 0.9),
                        new GenerationProvider.RerankItem(0, 0.4)),
                new GenerationProvider.Usage(120L, null, 120L, null));
        QaGenerationBridgeSettings settings = settings();
        QaModelCallGateway gateway = newGateway(provider, calls, settings);
        GenerationWorkContext context = context();
        List<RagPipeline.RerankCandidate> candidates = List.of(
                new RagPipeline.RerankCandidate("e1", "Title 1", "First text"),
                new RagPipeline.RerankCandidate("e2", "Title 2", "Second text"));

        List<RagPipeline.RerankScore> scores = gateway.rerank(context, "query", candidates, DEADLINE,
                () -> { });

        assertThat(scores).containsExactly(new RagPipeline.RerankScore("e2", 0.9),
                new RagPipeline.RerankScore("e1", 0.4));
        assertThat(provider.rerankRequest.model()).isEqualTo("rerank-model");
        assertThat(provider.rerankRequest.query()).isEqualTo("query");
        assertThat(provider.rerankRequest.documents()).containsExactly("Title 1\nFirst text", "Title 2\nSecond text");
        QaModelCalls.QaCall call = calls.calls.getFirst();
        assertThat(call.provider()).isEqualTo("dashscope");
        assertThat(call.model()).isEqualTo("rerank-model");
        assertThat(call.operation()).isEqualTo(ModelUsagePort.Operation.RERANK);
        assertThat(call.purpose()).isEqualTo(ModelUsagePort.Purpose.QA_RERANK);
        assertThat(call.actor()).isEqualTo(ModelBudgetPort.Actor.account(context.actorId()));
        assertThat(call.rates()).isEqualTo(ModelCosting.INPUT_ONLY);
        assertThat(call.taskId()).isNull();
        assertThat(call.answerVersionId()).isEqualTo(context.answerVersionId());
        assertThat(call.executionEpoch()).isEqualTo(context.executionEpoch());
        assertThat(call.deadline()).isEqualTo(DEADLINE);
        assertThat(call.inputCount()).isEqualTo(2);
        assertThat(call.estimatedTokens()).isPositive();
    }

    @Test
    void generationConvertsMessagesToProviderAndStreamsDeltasInOrder() {
        RecordingCalls calls = new RecordingCalls();
        FakeProvider provider = new FakeProvider();
        provider.deltas = List.of(
                new GenerationProvider.GenerationDelta(GenerationProvider.DeltaKind.CONTENT, "Hel"),
                new GenerationProvider.GenerationDelta(GenerationProvider.DeltaKind.THINKING, "think"),
                new GenerationProvider.GenerationDelta(GenerationProvider.DeltaKind.CONTENT, "lo"));
        provider.generationReply = new GenerationProvider.GenerationResult("gen-1", "stop",
                new GenerationProvider.Usage(100L, 50L, 150L, 10L), "Hello", "think");
        QaModelCallGateway gateway = newGateway(provider, calls, settings());
        GenerationWorkContext context = context();
        UUID imageId = UUID.randomUUID();
        List<RagMessage> messages = List.of(RagMessage.system("system"),
                RagMessage.user("question", List.of(new RagMessage.ImagePart(imageId, null, null, null, null,
                        null, "image/png", "p1", new byte[] {1, 2}))));
        AtomicBoolean beforeCalled = new AtomicBoolean();
        AtomicBoolean beforeObservedBeforeStream = new AtomicBoolean();
        provider.beforeStreamCheck = () -> beforeObservedBeforeStream.set(beforeCalled.get());
        List<GenerationProvider.GenerationDelta> deltas = new ArrayList<>();
        long[] sealedBatch = new long[1];

        GenerationProvider.GenerationResult result = gateway.generate(context, messages, 60L, DEADLINE,
                () -> beforeCalled.set(true), deltas::add, reply -> {
                    sealedBatch[0] = 4L;
                    return 4L;
                }, UUID.randomUUID(), UUID.randomUUID());

        assertThat(result.text()).isEqualTo("Hello");
        assertThat(beforeObservedBeforeStream).isTrue();
        assertThat(deltas).hasSize(3);
        assertThat(deltas.getFirst().text()).isEqualTo("Hel");
        assertThat(deltas.getLast().text()).isEqualTo("lo");
        assertThat(provider.generationRequest.model()).isEqualTo("general-model");
        assertThat(provider.generationRequest.maxOutputTokens()).isEqualTo(200);
        assertThat(provider.generationRequest.messages()).hasSize(2);
        assertThat(provider.generationRequest.messages().getFirst().role())
                .isEqualTo(GenerationProvider.Role.SYSTEM);
        GenerationProvider.Message user = provider.generationRequest.messages().get(1);
        assertThat(user.role()).isEqualTo(GenerationProvider.Role.USER);
        assertThat(user.text()).isEqualTo("question");
        assertThat(user.images()).hasSize(1);
        assertThat(user.images().getFirst().mediaType()).isEqualTo("image/png");
        assertThat(user.images().getFirst().data()).containsExactly(1, 2);
        QaModelCalls.QaCall call = calls.calls.getFirst();
        assertThat(call.operation()).isEqualTo(ModelUsagePort.Operation.GENERATION);
        assertThat(call.purpose()).isEqualTo(ModelUsagePort.Purpose.QA_GENERATION);
        assertThat(call.model()).isEqualTo("general-model");
        assertThat(call.rates()).isEqualTo(ModelCosting.GENERATION);
        assertThat(call.estimatedTokens()).isEqualTo(350L);
        assertThat(calls.invocations.getFirst().callId()).isEqualTo(call.callId());
        assertThat(sealedBatch[0]).isEqualTo(4L);
        assertThat(calls.lastReply).isNotNull();
        assertThat(calls.lastReply.receipt()).isNotNull();
        assertThat(calls.lastReply.receipt().generationId()).isEqualTo(context.generationId());
        assertThat(calls.lastReply.receipt().taskId()).isEqualTo(call.taskId());
        assertThat(calls.invocations.getFirst().itemId()).isEqualTo(call.itemId()).isNotNull();
        assertThat(calls.lastReply.receipt().attemptId()).isEqualTo(context.streamAttemptId());
        assertThat(calls.lastReply.receipt().producerExecutionEpoch()).isEqualTo(1L);
        assertThat(calls.lastReply.receipt().finalBatchNo()).isEqualTo(4L);
    }

    @Test
    void providerLimiterDenialPreservesTheRequestedRetryTime() {
        Instant retryAt = NOW.plusSeconds(60);
        var limited = new QaModelCalls.CallResult(UUID.randomUUID(), QaModelCalls.CallState.PROVIDER_LIMITED,
                ModelUsagePort.Outcome.PREPARED, false, false, null, ModelBudgetPort.Usage.EMPTY, null,
                "MODEL_PROVIDER_LIMITER_UNAVAILABLE", true, retryAt, null);

        assertThatThrownBy(() -> QaModelCallGateway.requireSuccess(limited, "GENERATION_FAILED", null))
                .isInstanceOfSatisfying(GenerationWorkFailure.class, failure -> {
                    assertThat(failure.failureCode()).isEqualTo("MODEL_PROVIDER_LIMITER_UNAVAILABLE");
                    assertThat(failure.retryable()).isTrue();
                    assertThat(failure.retryAfter()).isEqualTo(retryAt);
                });
    }

    @Test
    void providerFailurePreservesRetryClassificationAndUnknownIsNotRetryable() {
        RecordingCalls calls = new RecordingCalls();
        FakeProvider provider = new FakeProvider();
        provider.rerankFailure = new GenerationProvider.CallFailure(false, false, true,
                "RERANK_RATE_LIMITED", null, null, GenerationProvider.Usage.EMPTY, null);
        QaModelCallGateway gateway = newGateway(provider, calls, settings());
        List<RagPipeline.RerankCandidate> candidates = List.of(
                new RagPipeline.RerankCandidate("e1", "Title", "Text"));

        assertThatThrownBy(() -> gateway.rerank(context(), "query", candidates, DEADLINE, () -> { }))
                .isInstanceOf(GenerationWorkFailure.class)
                .satisfies(failure -> {
                    GenerationWorkFailure workFailure = (GenerationWorkFailure) failure;
                    assertThat(workFailure.failureCode()).isEqualTo("RERANK_RATE_LIMITED");
                    assertThat(workFailure.retryable()).isTrue();
                });

        provider.rerankFailure = new GenerationProvider.CallFailure(true, true, true,
                "RERANK_RESULT_UNKNOWN", null, null, GenerationProvider.Usage.EMPTY, null);
        assertThatThrownBy(() -> gateway.rerank(context(), "query", candidates, DEADLINE, () -> { }))
                .isInstanceOf(GenerationWorkFailure.class)
                .satisfies(failure -> {
                    GenerationWorkFailure workFailure = (GenerationWorkFailure) failure;
                    assertThat(workFailure.failureCode()).isEqualTo("RERANK_RESULT_UNKNOWN");
                    assertThat(workFailure.retryable()).isFalse();
                });
    }

    @Test
    void planUsesQaPlanPurposeGenerationRatesAndBoundedOutputWithoutReceipt() {
        RecordingCalls calls = new RecordingCalls();
        FakeProvider provider = new FakeProvider();
        provider.deltas = List.of(
                new GenerationProvider.GenerationDelta(GenerationProvider.DeltaKind.CONTENT, "{\"subqueries\":"),
                new GenerationProvider.GenerationDelta(GenerationProvider.DeltaKind.CONTENT, "[]}"));
        provider.generationReply = new GenerationProvider.GenerationResult("plan-req", "stop",
                new GenerationProvider.Usage(20L, 10L, 30L, 0L), "", "");
        provider.capabilities = new GenerationProvider.ProviderCapabilities(
                Set.of("general-model"), Set.of("general-model"));
        QaModelCallGateway gateway = newGateway(provider, calls, settings());
        AtomicBoolean beforeCalled = new AtomicBoolean();
        AtomicBoolean beforeObserved = new AtomicBoolean();
        provider.beforeStreamCheck = () -> beforeObserved.set(beforeCalled.get());

        String output = gateway.plan(context(ThinkingLevel.HIGH), List.of(RagMessage.system("plan"),
                RagMessage.user("question", List.of())), 60L, 40, DEADLINE,
                () -> beforeCalled.set(true));

        assertThat(output).isEqualTo("{\"subqueries\":[]}");
        assertThat(beforeObserved).isTrue();
        assertThat(provider.generationRequest.maxOutputTokens()).isEqualTo(40);
        assertThat(provider.generationRequest.enableThinking()).isFalse();
        assertThat(provider.generationRequest.reasoningEffort()).isNull();
        QaModelCalls.QaCall call = calls.calls.getFirst();
        assertThat(call.operation()).isEqualTo(ModelUsagePort.Operation.GENERATION);
        assertThat(call.purpose()).isEqualTo(ModelUsagePort.Purpose.QA_PLAN);
        assertThat(call.rates()).isEqualTo(ModelCosting.GENERATION);
        assertThat(call.estimatedTokens()).isEqualTo(100L);
        assertThat(call.deadline()).isEqualTo(DEADLINE);
        assertThat(call.requestKey()).contains(":plan:");
        assertThat(calls.lastReply.receipt()).isNull();
    }

    @Test
    void deltaCallbackFailureAbortsStreamAsWriteFailure() {
        RecordingCalls calls = new RecordingCalls();
        FakeProvider provider = new FakeProvider();
        provider.deltas = List.of(new GenerationProvider.GenerationDelta(
                GenerationProvider.DeltaKind.CONTENT, "part"));
        provider.generationReply = new GenerationProvider.GenerationResult("gen-1", "stop",
                GenerationProvider.Usage.EMPTY, "part", "");
        QaModelCallGateway gateway = newGateway(provider, calls, settings());

        assertThatThrownBy(() -> gateway.generate(context(), List.of(RagMessage.user("q", List.of())), 10L,
                DEADLINE, () -> { }, delta -> {
                    throw new IllegalStateException("stream write failed");
                }, reply -> 1L, UUID.randomUUID(), UUID.randomUUID()))
                .isInstanceOf(GenerationWorkFailure.class)
                .satisfies(failure -> {
                    GenerationWorkFailure workFailure = (GenerationWorkFailure) failure;
                    assertThat(workFailure.failureCode()).isEqualTo(QaModelStageWorker.STREAM_WRITE_FAILED);
                    assertThat(workFailure.retryable()).isFalse();
                });
    }

    @Test
    void budgetDenialCodeIsPreservedAndCallbackIsNeverInvoked() {
        RecordingCalls calls = new RecordingCalls();
        calls.forced = new QaModelCalls.CallResult(UUID.randomUUID(), QaModelCalls.CallState.BUDGET_DENIED,
                ModelUsagePort.Outcome.PREPARED, false, false, null, ModelBudgetPort.Usage.EMPTY, null,
                "MODEL_BUDGET_BUDGET_EXCEEDED", false, null, ModelBudgetPort.DenialReason.BUDGET_EXCEEDED);
        calls.forcedOperation = ModelUsagePort.Operation.RERANK;
        FakeProvider provider = new FakeProvider();
        QaModelCallGateway gateway = newGateway(provider, calls, settings());
        List<RagPipeline.RerankCandidate> candidates = List.of(
                new RagPipeline.RerankCandidate("e1", "Title", "Text"));

        assertThatThrownBy(() -> gateway.rerank(context(), "query", candidates, DEADLINE, () -> { }))
                .isInstanceOf(GenerationWorkFailure.class)
                .satisfies(failure -> {
                    GenerationWorkFailure workFailure = (GenerationWorkFailure) failure;
                    assertThat(workFailure.failureCode()).isEqualTo("MODEL_BUDGET_BUDGET_EXCEEDED");
                    assertThat(workFailure.retryable()).isFalse();
                });
        assertThat(provider.rerankRequest).isNull();
    }

    @Test
    void refusesImageOverInputLimitBeforeBudgetOrProviderEvenIfCallerUnderestimates() {
        var limits = new RagPipeline.ModelLimits(32768, 28672, 4096);
        var settings = new QaGenerationBridgeSettings("qwen3.8-flash", "rerank-model",
                limits, RagPipeline.Budget.defaults(), "price-v1", 2562L,
                new RetrievalOptions(null, false, 0.0), PlanSettings.defaultsFor(limits));
        var calls = new RecordingCalls();
        var provider = new FakeProvider();
        var gateway = newGateway(provider, calls, settings);
        var image = new RagMessage.ImagePart(UUID.randomUUID(), null, null, null, null,
                null, "image/png", "fixture", new byte[] {1, 2});
        // 24 protocol tokens plus the image and text exceed the configured input limit by one.
        var messages = List.of(RagMessage.user("x".repeat(28672 - 2562 - 24 + 1), List.of(image)));
        assertThatThrownBy(() -> gateway.generate(context(), messages, 1, DEADLINE,
                () -> { }, ignored -> { }, ignored -> 1L, UUID.randomUUID(), UUID.randomUUID()))
                .isInstanceOfSatisfying(RagException.class, ex ->
                        assertThat(ex.code()).isEqualTo(RagException.CONTEXT_LIMIT_EXCEEDED));
        assertThat(calls.calls).isEmpty();
        assertThat(provider.generationRequest).isNull();
    }

    @Test
    void preservesSeparateConsecutiveUserMessagesAndFreezesExplicitOptions() {
        RecordingCalls calls = new RecordingCalls();
        FakeProvider provider = new FakeProvider();
        provider.generationReply = new GenerationProvider.GenerationResult("gen-1", "stop",
                new GenerationProvider.Usage(10L, 5L, 15L, null), "ok", "");
        QaModelCallGateway gateway = newGateway(provider, calls, settings());
        List<RagMessage> messages = List.of(RagMessage.system("system"),
                RagMessage.user("context", List.of()), RagMessage.user("question", List.of()));

        gateway.generate(context(), messages, 20L, DEADLINE, () -> { }, ignored -> { },
                ignored -> 1L, UUID.randomUUID(), UUID.randomUUID());

        assertThat(provider.generationRequest.messages()).hasSize(3);
        assertThat(provider.generationRequest.messages()).extracting(GenerationProvider.Message::role)
                .containsExactly(GenerationProvider.Role.SYSTEM, GenerationProvider.Role.USER,
                        GenerationProvider.Role.USER);
        assertThat(provider.generationRequest.messages().get(1).text()).isEqualTo("context");
        assertThat(provider.generationRequest.messages().get(2).text()).isEqualTo("question");
        assertThat(provider.generationRequest.options()).isNotNull();
        assertThat(provider.generationRequest.options().maxOutputTokens()).isEqualTo(200);
        assertThat(provider.generationRequest.options().enableThinking()).isNull();
        assertThat(provider.generationRequest.options().reasoningEffort()).isNull();
    }

    @Test
    void thinkingOptionsRequireVerifiedCapabilitiesBeforeProviderCall() {
        RecordingCalls calls = new RecordingCalls();
        FakeProvider provider = new FakeProvider();
        provider.generationReply = new GenerationProvider.GenerationResult("gen-1", "stop",
                GenerationProvider.Usage.EMPTY, "ok", "");
        List<RagMessage> messages = List.of(RagMessage.user("question", List.of()));

        QaModelCallGateway unsupported = newGateway(provider, calls, settings(),
                new GenerationProvider.ThinkingOptions(true, null));
        assertThatThrownBy(() -> unsupported.generate(context(), messages, 20L, DEADLINE, () -> { },
                ignored -> { }, ignored -> 1L, UUID.randomUUID(), UUID.randomUUID()))
                .isInstanceOf(GenerationWorkFailure.class)
                .satisfies(failure -> assertThat(((GenerationWorkFailure) failure).failureCode())
                        .isEqualTo("MODEL_THINKING_UNSUPPORTED"));
        assertThat(calls.calls).isEmpty();
        assertThat(provider.generationRequest).isNull();

        provider.capabilities = new GenerationProvider.ProviderCapabilities(
                Set.of("general-model"), Set.of());
        QaModelCallGateway effortDenied = newGateway(provider, calls, settings());
        assertThatThrownBy(() -> effortDenied.generate(context(ThinkingLevel.MEDIUM), messages, 20L, DEADLINE, () -> { },
                ignored -> { }, ignored -> 1L, UUID.randomUUID(), UUID.randomUUID()))
                .isInstanceOf(GenerationWorkFailure.class)
                .satisfies(failure -> assertThat(((GenerationWorkFailure) failure).failureCode())
                        .isEqualTo("MODEL_REASONING_EFFORT_UNSUPPORTED"));
        assertThat(calls.calls).isEmpty();
        assertThat(provider.generationRequest).isNull();

        QaModelCallGateway enabled = newGateway(provider, calls, settings(),
                new GenerationProvider.ThinkingOptions(true, null));
        enabled.generate(context(), messages, 20L, DEADLINE, () -> { }, ignored -> { },
                ignored -> 1L, UUID.randomUUID(), UUID.randomUUID());
        assertThat(provider.generationRequest.options().enableThinking()).isTrue();
        assertThat(provider.generationRequest.options().reasoningEffort()).isNull();
        assertThat(calls.calls).hasSize(1);
    }

    @ParameterizedTest
    @CsvSource({"OFF, false, , 300", "LOW, true, LOW, 310", "MEDIUM, true, MEDIUM, 310", "HIGH, true, HIGH, 310"})
    void mapsFrozenThinkingLevelsAndReservesTheProviderOutputBound(ThinkingLevel level,
            boolean enableThinking, ReasoningEffort effort, long reservedTokens) {
        RecordingCalls calls = new RecordingCalls();
        FakeProvider provider = new FakeProvider();
        provider.capabilities = new GenerationProvider.ProviderCapabilities(
                Set.of("general-model"), Set.of("general-model"));
        provider.completionTolerance = 10L;
        provider.generationReply = new GenerationProvider.GenerationResult("gen-1", "stop",
                new GenerationProvider.Usage(20L, 15L, 35L, null, null, 10L), "ok", "");
        var gateway = newGateway(provider, calls, settings());

        gateway.generate(context(level), List.of(RagMessage.user("question", List.of())), 100L,
                DEADLINE, () -> { }, ignored -> { }, ignored -> 1L, UUID.randomUUID(), UUID.randomUUID());

        assertThat(provider.generationRequest.maxOutputTokens()).isEqualTo(200);
        assertThat(provider.generationRequest.enableThinking()).isEqualTo(enableThinking);
        assertThat(provider.generationRequest.reasoningEffort()).isEqualTo(effort);
        assertThat(calls.calls.getFirst().estimatedTokens()).isEqualTo(reservedTokens);
        assertThat(calls.calls.getFirst().deadline()).isEqualTo(DEADLINE);
        assertThat(calls.lastReply.usage().tokensOut()).isEqualTo(15L);
        assertThat(calls.lastReply.usage().totalTokens()).isEqualTo(35L);
    }

    @ParameterizedTest
    @CsvSource({"OFF,991808,8192", "LOW,983616,16374", "MEDIUM,983616,16374", "HIGH,983616,16374"})
    void capsOutputAtRemainingContextAndRejectsOneMoreInputToken(ThinkingLevel level,
            int input, int output) {
        var calls = new RecordingCalls();
        var provider = new FakeProvider();
        provider.capabilities = new GenerationProvider.ProviderCapabilities(
                Set.of("qwen3.8-flash"), Set.of("qwen3.8-flash"));
        provider.completionTolerance = 10L;
        provider.generationReply = new GenerationProvider.GenerationResult("gen-1", "stop",
                new GenerationProvider.Usage(20L, 15L, 35L, null), "ok");
        var limits = new RagPipeline.ModelLimits(1000000, 991808, 131072);
        var settings = new QaGenerationBridgeSettings("qwen3.8-flash", "rerank-model",
                limits, RagPipeline.Budget.defaults(), "price-v1", 2562L,
                new RetrievalOptions(null, false, 0.0), PlanSettings.defaultsFor(limits), 983616);
        var gateway = newGateway(provider, calls, settings);
        String text = "x".repeat(input - 20);
        gateway.generate(context(level), List.of(RagMessage.user(text, List.of())), 1L,
                DEADLINE, () -> { }, ignored -> { }, ignored -> 1L, UUID.randomUUID(), UUID.randomUUID());
        assertThat(provider.generationRequest.maxOutputTokens()).isEqualTo(output);
        assertThat(calls.calls.getFirst().estimatedTokens()).isEqualTo(1000000L);

        var overflow = List.of(RagMessage.user(text + "x", List.of()));
        assertThatThrownBy(() -> gateway.generate(context(level), overflow, 1L, DEADLINE,
                () -> { }, ignored -> { }, ignored -> 1L, UUID.randomUUID(), UUID.randomUUID()))
                .isInstanceOf(RagException.class);
        assertThat(calls.calls).hasSize(1);
    }

    @Test
    void rejectsContextThatCannotAccommodateTheProviderOutputBoundBeforeAuthorization() {
        RecordingCalls calls = new RecordingCalls();
        FakeProvider provider = new FakeProvider();
        provider.capabilities = new GenerationProvider.ProviderCapabilities(
                Set.of("general-model"), Set.of("general-model"));
        provider.completionTolerance = 10L;
        var limits = new RagPipeline.ModelLimits(260, 250, 200);
        var settings = new QaGenerationBridgeSettings("general-model", "rerank-model",
                limits, RagPipeline.Budget.defaults(), "price-v1", 100L,
                new RetrievalOptions(null, false, 0.0), PlanSettings.defaultsFor(limits));
        var gateway = newGateway(provider, calls, settings);
        // A ten-token provider tolerance would leave no room for any output.
        var messages = List.of(RagMessage.user("x".repeat(230), List.of()));

        assertThatThrownBy(() -> gateway.generate(context(ThinkingLevel.HIGH), messages, 1L, DEADLINE,
                () -> { }, ignored -> { }, ignored -> 1L, UUID.randomUUID(), UUID.randomUUID()))
                .isInstanceOfSatisfying(GenerationWorkFailure.class, failure ->
                        assertThat(failure.failureCode()).isEqualTo(RagException.CONTEXT_LIMIT_EXCEEDED));
        assertThat(calls.calls).isEmpty();
        assertThat(provider.generationRequest).isNull();
    }

    private static QaModelCallGateway newGateway(GenerationProvider provider, QaModelCalls calls,
            QaGenerationBridgeSettings settings) {
        return newGateway(provider, calls, settings, GenerationProvider.ThinkingOptions.NONE);
    }

    private static QaModelCallGateway newGateway(GenerationProvider provider, QaModelCalls calls,
            QaGenerationBridgeSettings settings, GenerationProvider.ThinkingOptions thinking) {
        return new QaModelCallGateway(provider, calls, settings, thinking, null, null,
                Clock.systemUTC());
    }

    private static QaGenerationBridgeSettings settings() {
        RagPipeline.ModelLimits limits = new RagPipeline.ModelLimits(32000, 24000, 200);
        return new QaGenerationBridgeSettings("general-model", "rerank-model",
                limits, RagPipeline.Budget.defaults(), "price-v1", 100L,
                new RetrievalOptions(null, false, 0.0), PlanSettings.defaultsFor(limits));
    }

    private static GenerationWorkContext context() {
        return context(DEFAULT_OPTIONS);
    }

    private static GenerationWorkContext context(ThinkingLevel level) {
        return context(QaGenerationOptions.resolve(new QaGenerationOptions.Request(false, level),
                QaGenerationOptions.Policy.dashScopeVerified()));
    }

    private static GenerationWorkContext context(QaGenerationOptions.Resolved options) {
        return new GenerationWorkContext(UUID.randomUUID(), UUID.randomUUID(), UUID.randomUUID(),
                AccessLevel.STUDENT, UUID.randomUUID(), UUID.randomUUID(), UUID.randomUUID(),
                List.of(QaPorts.MessageRef.user(UUID.randomUUID())), GenerationStage.ACCEPTED, 0, 1, 1,
                UUID.randomUUID(), 1L, 0L, NOW, NOW.plusSeconds(120), NOW.plusSeconds(60), options);
    }

    private static final class RecordingCalls implements QaModelCalls {
        private final List<QaCall> calls = new ArrayList<>();
        private final List<ProviderInvocation> invocations = new ArrayList<>();
        private CallResult forced;
        private ModelUsagePort.Operation forcedOperation;
        private ProviderReply lastReply;

        @Override
        public CallResult call(QaCall call, ProviderCallback callback) {
            calls.add(call);
            if (forced != null && call.operation() == forcedOperation) {
                return forced;
            }
            ProviderReply reply;
            try {
                ProviderInvocation invocation = new ProviderInvocation(call.callId(), call.taskId(),
                        call.itemId(), call.answerVersionId(), call.provider(), call.model(), call.operation(),
                        call.purpose(), NOW, call.deadline(), () -> { });
                invocations.add(invocation);
                reply = callback.invoke(invocation);
            } catch (Exception failure) {
                reply = ProviderReply.unknown("MODEL_PROVIDER_RESULT_UNKNOWN");
            }
            lastReply = reply;
            if (reply.success()) {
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
        public CallResult callStreamingTask(QaCall call, ProviderCallback callback) {
            return call(call, callback);
        }

        @Override
        public int recoverExpired() {
            return 0;
        }
    }

    private static final class FakeProvider implements GenerationProvider {
        private RerankRequest rerankRequest;
        private RerankResult rerankReply;
        private CallFailure rerankFailure;
        private GenerationRequest generationRequest;
        private GenerationResult generationReply;
        private List<GenerationDelta> deltas = List.of();
        private Runnable beforeStreamCheck = () -> { };
        private ProviderCapabilities capabilities = ProviderCapabilities.none();
        private long completionTolerance;

        @Override
        public String provider() {
            return "dashscope";
        }

        @Override
        public ProviderCapabilities capabilities() {
            return capabilities;
        }

        @Override
        public long outputTokenUpperBound(GenerationOptions options) {
            return GenerationProvider.super.outputTokenUpperBound(options)
                    + (options.reasoningEffort() == null ? 0L : completionTolerance);
        }

        @Override
        public GenerationResult stream(GenerationRequest request, Consumer<GenerationDelta> onDelta) {
            generationRequest = request;
            beforeStreamCheck.run();
            for (GenerationDelta delta : deltas) {
                onDelta.accept(delta);
            }
            return generationReply;
        }

        @Override
        public RerankResult rerank(RerankRequest request) {
            rerankRequest = request;
            if (rerankFailure != null) {
                throw rerankFailure;
            }
            return rerankReply;
        }
    }
}
