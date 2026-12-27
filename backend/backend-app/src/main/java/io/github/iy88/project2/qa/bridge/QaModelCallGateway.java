package io.github.iy88.project2.qa.bridge;

import io.github.iy88.project2.contracts.course.ModelBudgetPort;
import io.github.iy88.project2.contracts.course.ModelCosting;
import io.github.iy88.project2.contracts.course.ModelUsagePort;
import io.github.iy88.project2.core.async.transaction.TransactionRunner;
import io.github.iy88.project2.course.contracts.model.GenerationProvider;
import io.github.iy88.project2.model.QaModelCalls;
import io.github.iy88.project2.qa.prompt.QaPrompts;
import io.github.iy88.project2.qa.QaGenerationOptions;
import io.github.iy88.project2.qa.QaPorts;
import io.github.iy88.project2.qa.QaSessionTitles;
import io.github.iy88.project2.qa.call.QaLlmTrace;
import io.github.iy88.project2.qa.generation.GenerationWorkContext;
import io.github.iy88.project2.qa.generation.GenerationWorkFailure;
import io.github.iy88.project2.qa.rag.ContextMeter;
import io.github.iy88.project2.qa.rag.RagException;
import io.github.iy88.project2.qa.rag.RagMessage;
import io.github.iy88.project2.qa.rag.RagPipeline;
import java.nio.charset.StandardCharsets;
import java.time.Clock;
import java.time.Instant;
import java.util.ArrayList;
import java.util.HashSet;
import java.util.List;
import java.util.Objects;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicReference;
import java.util.function.Consumer;
import java.util.function.ToLongFunction;

/**
 * Adapts provider-neutral rerank and streaming generation calls to QaModelCalls so provider
 * permits, one-time outbound authorization, settlement and attempt facts stay in the model slice.
 * When an explicit trace is configured, actual invocation call IDs are linked to ordered immutable
 * messages and output bindings in separately committed transactions before outbound I/O.
 */
public final class QaModelCallGateway {
    private static final String CALLER = "qa-generation";
    private static final String RERANK_FAILED = "RAG_RERANK_INVALID";

    private final GenerationProvider provider;
    private final Clock clock;
    private final QaModelCalls calls;
    private final QaGenerationBridgeSettings settings;
    private final QaModelCallTrace trace;

    /** Trace transactions commit separately before outbound I/O when a trace is configured. */
    public QaModelCallGateway(GenerationProvider provider, QaModelCalls calls,
            QaGenerationBridgeSettings settings, QaLlmTrace trace,
            TransactionRunner transactions, Clock clock) {
        this.provider = Objects.requireNonNull(provider, "provider");
        this.clock = clock;
        this.calls = Objects.requireNonNull(calls, "calls");
        this.settings = Objects.requireNonNull(settings, "settings");
        this.trace = new QaModelCallTrace(trace, transactions, clock, settings.pricingVersion());
    }

    public List<RagPipeline.RerankScore> rerank(GenerationWorkContext context, String query,
            List<RagPipeline.RerankCandidate> candidates, Instant deadline, Runnable beforeProvider) {
        Objects.requireNonNull(query, "query");
        if (candidates == null || candidates.isEmpty()) {
            throw new GenerationWorkFailure(RERANK_FAILED, false);
        }
        List<String> documents = rerankDocuments(candidates);
        long estimatedTokens = rerankTokens(query, documents);
        UUID retryOfCallId = retryOfCallId(context, "RERANK");
        QaModelCalls.QaCall call = call(context, settings.rerankerModel(),
                ModelUsagePort.Operation.RERANK, ModelUsagePort.Purpose.QA_RERANK,
                ModelCosting.INPUT_ONLY, Math.max(1L, estimatedTokens), deadline, "RERANK",
                "qa:" + context.generationId() + ":rerank:" + context.executionEpoch(),
                candidates.size(), retryOfCallId);
        GenerationProvider.RerankResult reply = rerankProvider(call, context, query, documents,
                candidates, beforeProvider);
        return rerankScores(reply, candidates);
    }

    public String title(QaSessionTitles.Input input, Runnable beforeProvider) {
        return title(input, UUID.randomUUID(), beforeProvider);
    }

    String title(QaSessionTitles.Input input, UUID callId, Runnable beforeProvider) {
        String system = QaPrompts.titleSystem();
        String body = QaPrompts.titleTurn(input.question(), input.answer());
        List<RagMessage> messages = List.of(RagMessage.system(system), RagMessage.user(body, List.of()));
        long tokens = new ContextMeter(settings.tokenCounter()).enforce(messages, settings.limits())
                .usedInputTokens();
        int output = Math.min(64, settings.limits().maxOutputTokens());
        String model = settings.generationModel();
        var capabilities = provider.capabilities();
        Boolean thinking = capabilities != null && capabilities.supportsEnableThinking(model)
                ? Boolean.FALSE : null;
        var request = new GenerationProvider.GenerationRequest(providerMessages(messages),
                model, output, null, null, thinking);
        var turn = input.request();
        // A pre-send capacity retry receives a new, durably claimed call ID.
        String key = "qa:title:" + turn.sessionId() + ":" + callId;
        var call = new QaModelCalls.QaCall(null, null, callId, null, 1,
                turn.answerId(), turn.generationId(), CALLER, turn.generationId().toString(), "TITLE",
                provider.provider(), model, ModelUsagePort.Operation.GENERATION, ModelUsagePort.Purpose.QA_TITLE,
                ModelBudgetPort.Actor.account(input.ownerId()), settings.pricingVersion(), ModelCosting.GENERATION,
                tokens + output, clock.instant().plusSeconds(30), key, messages.size(), null);
        List<QaPorts.LlmMessage> inputs = List.of(
                new QaPorts.LlmMessage(UUID.randomUUID(), "SYSTEM", "SYSTEM_TEMPLATE", null, system, null, List.of()),
                new QaPorts.LlmMessage(UUID.randomUUID(), "USER", "EFFECTIVE_INPUT", null, body, null, List.of()));
        return new QaAuxiliaryCall(provider, trace, call, request, inputs, beforeProvider).execute(calls);
    }

    /** Runs one bounded QA_PLAN generation call through the shared model accounting boundary. */
    public String plan(GenerationWorkContext context, List<RagMessage> messages,
            long measuredInputTokens, int maxOutputTokens, Instant deadline,
            Runnable beforeProvider) {
        Objects.requireNonNull(context, "context");
        Objects.requireNonNull(messages, "messages");
        Objects.requireNonNull(beforeProvider, "beforeProvider");
        if (measuredInputTokens < 1
                || measuredInputTokens > settings.planSettings().maxInputTokens()) {
            throw new GenerationWorkFailure("PLAN_INPUT_LIMIT", false);
        }
        if (maxOutputTokens < 1 || maxOutputTokens > settings.planSettings().maxOutputTokens()) {
            throw new GenerationWorkFailure("PLAN_RESPONSE_INVALID", false);
        }
        long estimatedTokens = Math.addExact(Math.max(1L, measuredInputTokens), maxOutputTokens);
        UUID retryOfCallId = retryOfCallId(context, "PLAN");
        QaModelCalls.QaCall call = call(context, settings.generationModel(),
                ModelUsagePort.Operation.GENERATION, ModelUsagePort.Purpose.QA_PLAN,
                ModelCosting.GENERATION, estimatedTokens, deadline, "PLAN",
                "qa:" + context.generationId() + ":plan:" + context.executionEpoch(),
                messages.size(), retryOfCallId);
        GenerationProvider.ProviderCapabilities capabilities = provider.capabilities();
        Boolean thinking = capabilities != null && capabilities.supportsEnableThinking(settings.generationModel())
                ? Boolean.FALSE : null;
        GenerationProvider.GenerationRequest request = new GenerationProvider.GenerationRequest(
                providerMessages(messages), settings.generationModel(), maxOutputTokens, null, null, thinking);
        List<QaPorts.LlmMessage> traceInputs = trace.inputs(context, messages);
        return new QaAuxiliaryCall(provider, trace, call, request, traceInputs, beforeProvider)
                .execute(calls);
    }

    private static List<String> rerankDocuments(List<RagPipeline.RerankCandidate> candidates) {
        List<String> documents = new ArrayList<>(candidates.size());
        for (RagPipeline.RerankCandidate candidate : candidates) {
            documents.add(rerankDocument(candidate));
        }
        return documents;
    }

    private static String rerankDocument(RagPipeline.RerankCandidate candidate) {
        Objects.requireNonNull(candidate, "candidate");
        String title = candidate.title() == null ? "" : candidate.title().trim();
        String text = candidate.text() == null ? "" : candidate.text().trim();
        String document = QaPrompts.rerankDocument(title, text);
        if (document.isEmpty()) {
            document = candidate.evidenceId() == null ? "" : candidate.evidenceId();
        }
        if (document.isBlank()) {
            throw new GenerationWorkFailure(RERANK_FAILED, false);
        }
        return document;
    }

    private static long rerankTokens(String query, List<String> documents) {
        long estimatedTokens = utf8(query);
        for (String document : documents) {
            estimatedTokens += utf8(document);
        }
        return estimatedTokens;
    }

    private GenerationProvider.RerankResult rerankProvider(QaModelCalls.QaCall call,
            GenerationWorkContext context, String query, List<String> documents,
            List<RagPipeline.RerankCandidate> candidates, Runnable beforeProvider) {
        AtomicReference<RuntimeException> aborted = new AtomicReference<>();
        AtomicReference<RuntimeException> traceFailureRef = new AtomicReference<>();
        AtomicReference<GenerationProvider.RerankResult> resultRef = new AtomicReference<>();
        AtomicReference<UUID> actualCallId = new AtomicReference<>();
        AtomicBoolean tracePrepared = new AtomicBoolean();
        AtomicBoolean sentRecorded = new AtomicBoolean();
        QaModelCalls.CallResult result = calls.call(call, invocation -> {
            UUID callId = invocation.callId();
            actualCallId.set(callId);
            try {
                if (trace.enabled()) {
                    try {
                        trace.prepare(invocation, context.answerVersionId(), ModelUsagePort.Purpose.QA_RERANK,
                                "RERANK", List.of());
                        tracePrepared.set(true);
                    } catch (RuntimeException failure) {
                        aborted.compareAndSet(null, QaModelCallTrace.traceFailure(failure));
                        return QaModelCalls.ProviderReply.failure(RERANK_FAILED, false);
                    }
                }
                GenerationProvider.RerankRequest request = new GenerationProvider.RerankRequest(
                        settings.rerankerModel(), query, documents, candidates.size());
                try {
                    invocation.timing().recheck(beforeProvider);
                    verifySendWindow(invocation);
                } catch (RuntimeException failure) {
                    aborted.compareAndSet(null, failure);
                    return QaModelCalls.ProviderReply.failure(RERANK_FAILED, false);
                }
                if (trace.enabled()) {
                    try {
                        trace.recordSent(callId);
                        sentRecorded.set(true);
                    } catch (RuntimeException failure) {
                        aborted.compareAndSet(null, QaModelCallTrace.traceFailure(failure));
                        return QaModelCalls.ProviderReply.failure(RERANK_FAILED, false);
                    }
                }
                GenerationProvider.RerankResult reply = provider.rerank(request);
                if (reply == null) {
                    return QaModelCalls.ProviderReply.failure("RERANK_RESPONSE_INVALID", false);
                }
                resultRef.set(reply);
                return QaModelCalls.ProviderReply.success(reply.providerRequestId(),
                        reply.usage().toBudgetUsage());
            } catch (GenerationProvider.CallFailure failure) {
                return failureReply(failure);
            } catch (RuntimeException failure) {
                return QaModelCalls.ProviderReply.unknown("RERANK_RESULT_UNKNOWN");
            }
        });
        trace.recordOutcomeIfPrepared(actualCallId, tracePrepared, sentRecorded, aborted, result,
                RERANK_FAILED);
        if (aborted.get() != null) {
            QaModelCallTrace.attachSuppressed(aborted.get(), traceFailureRef.get());
            throw aborted.get();
        }
        requireSuccess(result, RERANK_FAILED, traceFailureRef.get());
        GenerationProvider.RerankResult reply = resultRef.get();
        if (reply == null) {
            throw new GenerationWorkFailure(RERANK_FAILED, false);
        }
        return reply;
    }

    private static List<RagPipeline.RerankScore> rerankScores(
            GenerationProvider.RerankResult reply, List<RagPipeline.RerankCandidate> candidates) {
        Set<Integer> seen = new HashSet<>();
        List<RagPipeline.RerankScore> scores = new ArrayList<>(reply.items().size());
        for (GenerationProvider.RerankItem item : reply.items()) {
            if (item.index() >= candidates.size() || !seen.add(item.index())) {
                throw new GenerationWorkFailure(RagException.RERANK_INVALID, false);
            }
            String evidenceId = candidates.get(item.index()).evidenceId();
            if (evidenceId == null || evidenceId.isBlank()) {
                throw new GenerationWorkFailure(RagException.RERANK_INVALID, false);
            }
            scores.add(new RagPipeline.RerankScore(evidenceId, item.relevanceScore()));
        }
        return List.copyOf(scores);
    }

    /** Streams the already-claimed generation stage with its durable task and item identities. */
    public GenerationProvider.GenerationResult generate(GenerationWorkContext context,
            List<RagMessage> messages, long estimatedInputTokens, Instant deadline,
            Runnable beforeProvider, Consumer<GenerationProvider.GenerationDelta> onDelta,
            ToLongFunction<GenerationProvider.GenerationResult> seal, UUID taskId, UUID itemId) {
        Objects.requireNonNull(taskId, "taskId");
        Objects.requireNonNull(itemId, "itemId");
        Objects.requireNonNull(messages, "messages");
        Objects.requireNonNull(beforeProvider, "beforeProvider");
        Objects.requireNonNull(onDelta, "onDelta");
        Objects.requireNonNull(seal, "seal");
        var limits = settings.limitsFor(context.generationOptions());
        long measuredInput = new ContextMeter(settings.tokenCounter())
                .enforce(messages, limits).usedInputTokens();
        long input = Math.max(measuredInput, estimatedInputTokens);
        var options = frozenOptions(context, limits, input);
        long estimatedTokens = Math.addExact(input, provider.outputTokenUpperBound(options));
        UUID retryOfCallId = retryOfCallId(context, "GENERATE");
        QaModelCalls.QaCall call = call(context, settings.generationModel(),
                ModelUsagePort.Operation.GENERATION, ModelUsagePort.Purpose.QA_GENERATION,
                ModelCosting.GENERATION, estimatedTokens, deadline, "GENERATE",
                "qa:" + context.generationId() + ":generate:" + context.executionEpoch(),
                messages.size(), retryOfCallId, taskId, itemId);
        GenerationProvider.GenerationRequest request = new GenerationProvider.GenerationRequest(
                providerMessages(messages), settings.generationModel(), options);
        List<QaPorts.LlmMessage> traceInputs = trace.inputs(context, messages);
        return new QaGenerationCall(provider, trace, context, call, request, traceInputs,
                beforeProvider, onDelta, seal).execute(calls);
    }

    private GenerationProvider.GenerationOptions frozenOptions(GenerationWorkContext context,
            RagPipeline.ModelLimits limits, long input) {
        var level = QaGenerationOptions.ThinkingLevel.valueOf(context.generationOptions().effective().thinkingLevel());
        var effort = switch (level) {
            case OFF -> null;
            case LOW -> GenerationProvider.ReasoningEffort.LOW;
            case MEDIUM -> GenerationProvider.ReasoningEffort.MEDIUM;
            case HIGH -> GenerationProvider.ReasoningEffort.HIGH;
        };
        var thinking = new GenerationProvider.ThinkingOptions(level.providerEnableThinking(), effort);
        String model = settings.generationModel();
        GenerationProvider.ProviderCapabilities capabilities = provider.capabilities();
        if (capabilities == null) {
            capabilities = GenerationProvider.ProviderCapabilities.none();
        }
        if (!capabilities.supportsEnableThinking(model)) {
            throw new GenerationWorkFailure("MODEL_THINKING_UNSUPPORTED", false);
        }
        if (thinking.reasoningEffort() != null && !capabilities.supportsReasoningEffort(model)) {
            throw new GenerationWorkFailure("MODEL_REASONING_EFFORT_UNSUPPORTED", false);
        }
        var ceiling = new GenerationProvider.GenerationOptions(limits.maxOutputTokens(), null, null, thinking);
        long available = limits.contextLimitTokens() - input;
        long tolerance = provider.outputTokenUpperBound(ceiling) - ceiling.maxOutputTokens();
        long cap = Math.min(ceiling.maxOutputTokens(), available - tolerance);
        if (input > limits.effectiveInputLimitTokens() || cap < 1) {
            throw new GenerationWorkFailure(RagException.CONTEXT_LIMIT_EXCEEDED, false);
        }
        return new GenerationProvider.GenerationOptions((int) cap, null, null, thinking);
    }

    private QaModelCalls.QaCall call(GenerationWorkContext context, String model,
            ModelUsagePort.Operation operation, ModelUsagePort.Purpose purpose,
            ModelCosting.Rates rates, long estimatedTokens, Instant deadline, String stage,
            String requestKey, int inputCount, UUID retryOfCallId) {
        return call(context, model, operation, purpose, rates, estimatedTokens, deadline, stage,
                requestKey, inputCount, retryOfCallId, null, null);
    }

    private QaModelCalls.QaCall call(GenerationWorkContext context, String model,
            ModelUsagePort.Operation operation, ModelUsagePort.Purpose purpose,
            ModelCosting.Rates rates, long estimatedTokens, Instant deadline, String stage,
            String requestKey, int inputCount, UUID retryOfCallId, UUID taskId, UUID itemId) {
        UUID callId = taskId == null ? UUID.randomUUID() : UUID.nameUUIDFromBytes(
                ("qa-stream:" + taskId).getBytes(java.nio.charset.StandardCharsets.UTF_8));
        return new QaModelCalls.QaCall(taskId, itemId, callId, retryOfCallId,
                context.executionEpoch(), context.answerVersionId(), context.requestId(), CALLER,
                context.generationId().toString(), stage, provider.provider(), model, operation,
                purpose, ModelBudgetPort.Actor.account(context.actorId()),
                settings.pricingVersion(), rates, Math.max(1L, estimatedTokens), deadline,
                requestKey, inputCount, null);
    }

    private static List<GenerationProvider.Message> providerMessages(List<RagMessage> messages) {
        if (messages.isEmpty()) {
            throw new GenerationWorkFailure(RagException.INVALID_REQUEST, false);
        }
        List<GenerationProvider.Message> converted = new ArrayList<>(messages.size());
        for (RagMessage message : messages) {
            Objects.requireNonNull(message, "message");
            GenerationProvider.Role role = switch (message.role().toLowerCase(java.util.Locale.ROOT)) {
                case "system" -> GenerationProvider.Role.SYSTEM;
                case "user" -> GenerationProvider.Role.USER;
                case "assistant" -> GenerationProvider.Role.ASSISTANT;
                default -> throw new GenerationWorkFailure(RagException.INVALID_REQUEST, false);
            };
            String text = message.text();
            List<GenerationProvider.Image> images = message.images().stream()
                    .map(image -> new GenerationProvider.Image(image.mediaType(), image.content()))
                    .toList();
            if (role != GenerationProvider.Role.USER && !images.isEmpty()) {
                throw new GenerationWorkFailure(RagException.INVALID_REQUEST, false);
            }
            converted.add(new GenerationProvider.Message(role, text, images));
        }
        return List.copyOf(converted);
    }

    private UUID retryOfCallId(GenerationWorkContext context, String stage) {
        return trace.retryOfCallId(context, stage);
    }

    static void verifySendWindow(QaModelCalls.ProviderInvocation invocation) {
        try {
            invocation.verifySendWindow();
        } catch (QaModelCalls.DispatchGuardException rejected) {
            throw new GenerationWorkFailure(rejected.code(), false, rejected);
        }
    }

    static QaModelCalls.ProviderReply failureReply(GenerationProvider.CallFailure failure) {
        return new QaModelCalls.ProviderReply(false, failure.usage().toBudgetUsage(),
                failure.providerRequestId(), failure.errorCode(), failure.unknownOutcome(),
                failure.retryable(), null);
    }

    static void requireSuccess(QaModelCalls.CallResult result, String fallbackCode,
            RuntimeException traceFailure) {
        if (traceFailure != null) {
            throw QaModelCallTrace.traceFailure(traceFailure);
        }
        if (result != null && result.succeeded()) {
            return;
        }
        String code = result == null || result.errorCode() == null || result.errorCode().isBlank()
                ? fallbackCode : result.errorCode();
        boolean safeRetry = result != null && result.retryable()
                && result.outcome() != ModelUsagePort.Outcome.UNKNOWN
                && (result.state() == QaModelCalls.CallState.FAILED
                        || (result.state() == QaModelCalls.CallState.PROVIDER_LIMITED
                                && !result.sent() && !result.providerInvoked()));
        GenerationWorkFailure failure = new GenerationWorkFailure(code, safeRetry,
                safeRetry ? result.retryAt() : null);
        throw failure;
    }

    private static long utf8(String text) {
        return text.getBytes(StandardCharsets.UTF_8).length;
    }

}
