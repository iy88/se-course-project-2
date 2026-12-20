package io.github.iy88.project2.qa.bridge;

import io.github.iy88.project2.contracts.course.ModelBudgetPort;
import io.github.iy88.project2.contracts.course.ModelCosting;
import io.github.iy88.project2.contracts.course.ModelUsagePort;
import io.github.iy88.project2.course.contracts.model.GenerationProvider;
import io.github.iy88.project2.model.ModelCompletionReceipt;
import io.github.iy88.project2.model.QaModelCalls;
import io.github.iy88.project2.qa.QaGenerationOptions;
import io.github.iy88.project2.qa.generation.GenerationWorkContext;
import io.github.iy88.project2.qa.generation.GenerationWorkFailure;
import io.github.iy88.project2.qa.rag.ContextMeter;
import io.github.iy88.project2.qa.rag.RagException;
import io.github.iy88.project2.qa.rag.RagMessage;
import io.github.iy88.project2.qa.rag.RagPipeline;
import java.nio.charset.StandardCharsets;
import java.time.Instant;
import java.util.ArrayList;
import java.util.HashSet;
import java.util.List;
import java.util.Objects;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.atomic.AtomicReference;
import java.util.function.Consumer;
import java.util.function.ToLongFunction;

/**
 * Adapts provider-neutral rerank and streaming generation calls to QaModelCalls so provider
 * permits, one-time outbound authorization, settlement and attempt facts stay in the model slice.
 */
public final class QaModelCallGateway {
    private static final String CALLER = "qa-generation";
    private static final String STREAM_FAILED = "QA_STREAM_WRITE_FAILED";
    private static final String GENERATION_FAILED = "QA_GENERATION_FAILED";
    private static final String RERANK_FAILED = "RAG_RERANK_INVALID";

    private final GenerationProvider provider;
    private final QaModelCalls calls;
    private final QaGenerationBridgeSettings settings;
    private final GenerationProvider.ThinkingOptions requestedThinking;

    public QaModelCallGateway(GenerationProvider provider, QaModelCalls calls,
            QaGenerationBridgeSettings settings) {
        this(provider, calls, settings, GenerationProvider.ThinkingOptions.NONE);
    }

    public QaModelCallGateway(GenerationProvider provider, QaModelCalls calls,
            QaGenerationBridgeSettings settings,
            GenerationProvider.ThinkingOptions requestedThinking) {
        this.provider = Objects.requireNonNull(provider, "provider");
        this.calls = Objects.requireNonNull(calls, "calls");
        this.settings = Objects.requireNonNull(settings, "settings");
        this.requestedThinking = requestedThinking == null
                ? GenerationProvider.ThinkingOptions.NONE : requestedThinking;
    }

    public List<RagPipeline.RerankScore> rerank(GenerationWorkContext context, String query,
            List<RagPipeline.RerankCandidate> candidates, Instant deadline) {
        return rerank(context, query, candidates, deadline, () -> { });
    }

    public List<RagPipeline.RerankScore> rerank(GenerationWorkContext context, String query,
            List<RagPipeline.RerankCandidate> candidates, Instant deadline, Runnable beforeProvider) {
        Objects.requireNonNull(query, "query");
        if (candidates == null || candidates.isEmpty()) {
            throw new GenerationWorkFailure(RERANK_FAILED, false);
        }
        List<String> documents = rerankDocuments(candidates);
        long estimatedTokens = rerankTokens(query, documents);
        QaModelCalls.QaCall call = call(context, settings.rerankerModel(),
                ModelUsagePort.Operation.RERANK, ModelUsagePort.Purpose.QA_RERANK,
                ModelCosting.INPUT_ONLY, Math.max(1L, estimatedTokens), deadline, "RERANK",
                "qa:" + context.generationId() + ":rerank:" + context.executionEpoch(),
                candidates.size());
        GenerationProvider.RerankResult reply = rerankProvider(call, query, documents, candidates,
                beforeProvider);
        return rerankScores(reply, candidates);
    }

    public String plan(GenerationWorkContext context, List<RagMessage> messages,
            long measuredInputTokens, int maxOutputTokens, Instant deadline) {
        return plan(context, messages, measuredInputTokens, maxOutputTokens, deadline, () -> { });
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
        QaModelCalls.QaCall call = call(context, settings.generationModel(),
                ModelUsagePort.Operation.GENERATION, ModelUsagePort.Purpose.QA_PLAN,
                ModelCosting.GENERATION, estimatedTokens, deadline, "PLAN",
                "qa:" + context.generationId() + ":plan:" + context.executionEpoch(),
                messages.size());
        GenerationProvider.ProviderCapabilities capabilities = provider.capabilities();
        Boolean thinking = capabilities != null && capabilities.supportsEnableThinking(settings.generationModel())
                ? Boolean.FALSE : null;
        GenerationProvider.GenerationRequest request = new GenerationProvider.GenerationRequest(
                providerMessages(messages), settings.generationModel(), maxOutputTokens, null, null, thinking);
        AtomicReference<String> textRef = new AtomicReference<>();
        AtomicReference<RuntimeException> abortRef = new AtomicReference<>();
        QaModelCalls.CallResult result = calls.call(call, invocation -> {
            try {
                try {
                    beforeProvider.run();
                    invocation.verifySendWindow();
                } catch (RuntimeException failure) {
                    abortRef.compareAndSet(null, failure);
                    throw new StreamAborted(failure);
                }
                StringBuilder collected = new StringBuilder();
                GenerationProvider.GenerationResult reply = provider.stream(request, delta -> {
                    if (delta.kind() == GenerationProvider.DeltaKind.TEXT) {
                        collected.append(delta.text());
                    }
                });
                if (reply == null) {
                    return QaModelCalls.ProviderReply.failure("PLAN_RESPONSE_INVALID", false);
                }
                String text = reply.text().isBlank() ? collected.toString() : reply.text();
                textRef.set(text);
                return QaModelCalls.ProviderReply.success(reply.providerRequestId(),
                        reply.usage().toBudgetUsage());
            } catch (StreamAborted aborted) {
                throw aborted;
            } catch (GenerationProvider.CallFailure failure) {
                return failureReply(failure);
            } catch (RuntimeException failure) {
                if (failure.getCause() instanceof StreamAborted aborted) {
                    throw aborted;
                }
                return QaModelCalls.ProviderReply.unknown("PLAN_RESULT_UNKNOWN");
            }
        });
        RuntimeException abort = abortRef.get();
        if (abort != null) {
            throw abort;
        }
        requireSuccess(result, "PLAN_FAILED");
        String text = textRef.get();
        if (text == null) {
            throw new GenerationWorkFailure("PLAN_RESPONSE_INVALID", false);
        }
        return text;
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
        String document = title.isEmpty() ? text : text.isEmpty() ? title : title + "\n" + text;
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

    private GenerationProvider.RerankResult rerankProvider(QaModelCalls.QaCall call, String query,
            List<String> documents, List<RagPipeline.RerankCandidate> candidates, Runnable beforeProvider) {
        AtomicReference<RuntimeException> aborted = new AtomicReference<>();
        AtomicReference<GenerationProvider.RerankResult> resultRef = new AtomicReference<>();
        QaModelCalls.CallResult result = calls.call(call, invocation -> {
            try {
                GenerationProvider.RerankRequest request = new GenerationProvider.RerankRequest(
                        settings.rerankerModel(), query, documents, candidates.size());
                try {
                    beforeProvider.run();
                } catch (RuntimeException failure) {
                    aborted.set(failure);
                    return QaModelCalls.ProviderReply.failure(RERANK_FAILED, false);
                }
                invocation.verifySendWindow();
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
        if (aborted.get() != null) {
            throw aborted.get();
        }
        requireSuccess(result, RERANK_FAILED);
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

    public GenerationProvider.GenerationResult generate(GenerationWorkContext context,
            List<RagMessage> messages, long estimatedInputTokens, Instant deadline,
            Runnable beforeProvider, Consumer<GenerationProvider.GenerationDelta> onDelta,
            ToLongFunction<GenerationProvider.GenerationResult> seal) {
        return generate(context, messages, estimatedInputTokens, deadline, beforeProvider, onDelta, seal,
                null);
    }

    /**
     * Variant used by staged workers so the immutable completion receipt is bound to the persisted
     * stage task identity held by the generation aggregate.
     */
    public GenerationProvider.GenerationResult generate(GenerationWorkContext context,
            List<RagMessage> messages, long estimatedInputTokens, Instant deadline,
            Runnable beforeProvider, Consumer<GenerationProvider.GenerationDelta> onDelta,
            ToLongFunction<GenerationProvider.GenerationResult> seal, UUID completionTaskId) {
        Objects.requireNonNull(messages, "messages");
        Objects.requireNonNull(beforeProvider, "beforeProvider");
        Objects.requireNonNull(onDelta, "onDelta");
        Objects.requireNonNull(seal, "seal");
        var options = frozenOptions(context);
        long measuredInput = new ContextMeter(settings.tokenCounter())
                .enforce(messages, settings.limits()).usedInputTokens();
        long replyTokens = options.maxOutputTokens()
                + (options.thinkingBudgetTokens() == null ? 0L : options.thinkingBudgetTokens());
        if (measuredInput + replyTokens > settings.limits().contextLimitTokens()) {
            throw new GenerationWorkFailure(RagException.CONTEXT_LIMIT_EXCEEDED, false);
        }
        long estimatedTokens = Math.addExact(Math.max(measuredInput, estimatedInputTokens), replyTokens);
        QaModelCalls.QaCall call = call(context, settings.generationModel(),
                ModelUsagePort.Operation.GENERATION, ModelUsagePort.Purpose.QA_GENERATION,
                ModelCosting.GENERATION, estimatedTokens, deadline, "GENERATE",
                "qa:" + context.generationId() + ":generate:" + context.executionEpoch(),
                messages.size());
        GenerationProvider.GenerationRequest request = new GenerationProvider.GenerationRequest(
                providerMessages(messages), settings.generationModel(), options);
        AtomicReference<GenerationProvider.GenerationResult> resultRef = new AtomicReference<>();
        AtomicReference<RuntimeException> abortRef = new AtomicReference<>();
        QaModelCalls.CallResult result = calls.call(call, invocation -> {
            try {
                try {
                    beforeProvider.run();
                    invocation.verifySendWindow();
                } catch (RuntimeException failure) {
                    abortRef.compareAndSet(null, failure);
                    throw new StreamAborted(failure);
                }
                GenerationProvider.GenerationResult reply = provider.stream(request, delta -> {
                    if (abortRef.get() != null) {
                        throw new StreamAborted(abortRef.get());
                    }
                    try {
                        onDelta.accept(delta);
                    } catch (RuntimeException failure) {
                        abortRef.compareAndSet(null, failure);
                        throw new StreamAborted(failure);
                    }
                });
                if (reply == null) {
                    return QaModelCalls.ProviderReply.failure("GENERATION_RESPONSE_INVALID", false);
                }
                ModelCompletionReceipt receipt;
                try {
                    long finalBatchNo = seal.applyAsLong(reply);
                    UUID taskId = completionTaskId != null ? completionTaskId
                            : invocation.taskId() == null ? call.callId() : invocation.taskId();
                    receipt = new ModelCompletionReceipt(context.generationId(), taskId,
                            context.streamAttemptId(), context.streamProducerExecutionEpoch(), finalBatchNo);
                } catch (RuntimeException failure) {
                    abortRef.compareAndSet(null, failure);
                    throw new StreamAborted(failure);
                }
                resultRef.set(reply);
                return new QaModelCalls.ProviderReply(true, reply.usage().toBudgetUsage(),
                        reply.providerRequestId(), null, false, false, receipt);
            } catch (StreamAborted aborted) {
                throw aborted;
            } catch (GenerationProvider.CallFailure failure) {
                return failureReply(failure);
            } catch (RuntimeException failure) {
                if (failure.getCause() instanceof StreamAborted aborted) {
                    throw aborted;
                }
                return QaModelCalls.ProviderReply.unknown("GENERATION_RESULT_UNKNOWN");
            }
        });
        RuntimeException abort = abortRef.get();
        if (abort != null) {
            throw new GenerationWorkFailure(STREAM_FAILED, false, abort);
        }
        requireSuccess(result, GENERATION_FAILED);
        GenerationProvider.GenerationResult reply = resultRef.get();
        if (reply == null) {
            throw new GenerationWorkFailure(GENERATION_FAILED, false);
        }
        return reply;
    }

    private GenerationProvider.GenerationOptions frozenOptions(GenerationWorkContext context) {
        var effective = context.generationOptions().effective();
        GenerationProvider.ThinkingOptions thinking = QaGenerationOptions.PROVIDER_DEFAULT
                .equals(effective.thinkingLevel()) ? requestedThinking
                : new GenerationProvider.ThinkingOptions(effective.providerEnableThinking(),
                        QaGenerationOptions.thinkingBudget(effective.thinkingLevel()));
        String model = settings.generationModel();
        GenerationProvider.ProviderCapabilities capabilities = provider.capabilities();
        if (capabilities == null) {
            capabilities = GenerationProvider.ProviderCapabilities.none();
        }
        boolean supportsEnableThinking = capabilities.supportsEnableThinking(model);
        boolean supportsThinkingBudget = capabilities.supportsThinkingBudget(model);
        if (thinking.enableThinking() != null
                && !supportsEnableThinking) {
            throw new GenerationWorkFailure("MODEL_THINKING_UNSUPPORTED", false);
        }
        if (thinking.thinkingBudgetTokens() != null && !supportsThinkingBudget) {
            throw new GenerationWorkFailure("MODEL_THINKING_BUDGET_UNSUPPORTED", false);
        }
        Boolean enable = supportsEnableThinking ? thinking.enableThinking() : null;
        Integer budget = supportsThinkingBudget ? thinking.thinkingBudgetTokens() : null;
        if (budget != null && !Boolean.TRUE.equals(enable)) {
            budget = null;
        }
        return new GenerationProvider.GenerationOptions(settings.limits().maxOutputTokens(), null,
                null, new GenerationProvider.ThinkingOptions(enable, budget));
    }

    private QaModelCalls.QaCall call(GenerationWorkContext context, String model,
            ModelUsagePort.Operation operation, ModelUsagePort.Purpose purpose,
            ModelCosting.Rates rates, long estimatedTokens, Instant deadline, String stage,
            String requestKey, int inputCount) {
        return new QaModelCalls.QaCall(null, null, UUID.randomUUID(), null, context.executionEpoch(),
                context.answerVersionId(), context.requestId(), CALLER, context.generationId().toString(),
                stage, provider.provider(), model, operation, purpose,
                ModelBudgetPort.Actor.account(context.actorId()), settings.pricingVersion(), rates,
                Math.max(1L, estimatedTokens), deadline, requestKey, inputCount, null);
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

    private static QaModelCalls.ProviderReply failureReply(GenerationProvider.CallFailure failure) {
        return new QaModelCalls.ProviderReply(false, failure.usage().toBudgetUsage(),
                failure.providerRequestId(), failure.errorCode(), failure.unknownOutcome(),
                failure.retryable());
    }

    private static void requireSuccess(QaModelCalls.CallResult result, String fallbackCode) {
        if (result != null && result.succeeded()) {
            return;
        }
        String code = result == null || result.errorCode() == null || result.errorCode().isBlank()
                ? fallbackCode : result.errorCode();
        boolean safeRetry = result != null
                && result.state() == QaModelCalls.CallState.FAILED
                && result.outcome() != ModelUsagePort.Outcome.UNKNOWN
                && result.retryable();
        throw new GenerationWorkFailure(code, safeRetry);
    }

    private static long utf8(String text) {
        return text.getBytes(StandardCharsets.UTF_8).length;
    }

    /** Internal marker so provider callback exceptions abort the stream rather than retry it. */
    private static final class StreamAborted extends RuntimeException {
        @java.io.Serial
        private static final long serialVersionUID = 1L;

        private StreamAborted(Throwable cause) {
            super(cause);
        }
    }
}
