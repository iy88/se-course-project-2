package io.github.iy88.project2.llm;

import com.alibaba.dashscope.aigc.multimodalconversation.MultiModalConversation;
import com.alibaba.dashscope.aigc.multimodalconversation.MultiModalConversationOutput;
import com.alibaba.dashscope.aigc.multimodalconversation.MultiModalConversationParam;
import com.alibaba.dashscope.aigc.multimodalconversation.MultiModalConversationResult;
import com.alibaba.dashscope.aigc.multimodalconversation.MultiModalConversationUsage;
import com.alibaba.dashscope.common.MultiModalMessage;
import com.alibaba.dashscope.common.Status;
import com.alibaba.dashscope.exception.ApiException;
import com.alibaba.dashscope.exception.InputRequiredException;
import com.alibaba.dashscope.exception.NoApiKeyException;
import com.alibaba.dashscope.exception.UploadFileException;
import com.alibaba.dashscope.protocol.ConnectionOptions;
import com.alibaba.dashscope.rerank.TextReRank;
import com.alibaba.dashscope.rerank.TextReRankOutput;
import com.alibaba.dashscope.rerank.TextReRankParam;
import com.alibaba.dashscope.rerank.TextReRankResult;
import com.alibaba.dashscope.rerank.TextReRankUsage;
import com.google.gson.JsonElement;
import com.google.gson.JsonObject;
import io.github.iy88.project2.course.contracts.model.GenerationProvider;
import io.reactivex.Flowable;
import java.net.URI;
import java.time.Duration;
import java.util.ArrayList;
import java.util.Base64;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Objects;
import java.util.Set;
import java.util.function.Consumer;

/**
 * Direct DashScope transport for streaming multimodal generation and text rerank. The adapter
 * sends inline image bytes as data URIs, maps content and thinking as independent raw channels
 * from whitelisted response fields, maps provider usage without inventing missing fields, and
 * classifies failures without retrying requests that may have reached the provider.
 */
public final class DashScopeGenerationProvider implements GenerationProvider {
    // DashScope Qwen3.8 uses 32x32 visual patches and two image boundary tokens.
    // https://help.aliyun.com/zh/model-studio/vision/
    public static final String VERIFIED_VISION_MODEL = "qwen3.8-flash";
    private static final int MAX_PIXELS = 2_621_440;
    public static final int IMAGE_TOKEN_BOUND = MAX_PIXELS / (32 * 32) + 2;
    private static final String PROVIDER_NAME = "dashscope";
    /** Clear delimiter injected only when the transport must merge consecutive user messages. */
    public static final String USER_MESSAGE_BOUNDARY = "\n\n[user message]\n\n";
    private static final ProviderCapabilities CAPABILITIES = new ProviderCapabilities(
            Set.of(VERIFIED_VISION_MODEL), Set.of(VERIFIED_VISION_MODEL));
    private static final String OPERATION_GENERATION = "GENERATION";
    private static final String OPERATION_RERANK = "RERANK";
    private static final int MIN_TIMEOUT_MILLIS = 1;
    private static final int MAX_TIMEOUT_MILLIS = 600_000;
    private static final int HTTP_UNAUTHORIZED = 401;
    private static final int HTTP_REQUEST_TIMEOUT = 408;
    private static final int HTTP_TOO_MANY_REQUESTS = 429;
    private static final int HTTP_SERVER_ERROR = 500;

    private final MultiModalConversation conversation;
    private final TextReRank reranker;
    private final String apiKey;

    /**
     * Creates one provider instance suitable for application assembly. The endpoint must be an
     * Alibaba Cloud DashScope HTTPS {@code /api/v1} endpoint. Timeouts apply to the SDK transport.
     */
    public DashScopeGenerationProvider(String endpoint, String apiKey, int timeoutMillis) {
        validateEndpoint(endpoint);
        if (apiKey == null || apiKey.isBlank()) {
            throw new IllegalArgumentException("DashScope generation requires an API key");
        }
        if (timeoutMillis < MIN_TIMEOUT_MILLIS || timeoutMillis > MAX_TIMEOUT_MILLIS) {
            throw new IllegalArgumentException("Model timeout must be within 1-600000 ms");
        }
        Duration timeout = Duration.ofMillis(timeoutMillis);
        var connection = ConnectionOptions.builder().connectTimeout(timeout).readTimeout(timeout)
                .writeTimeout(timeout).build();
        this.conversation = new MultiModalConversation("http", endpoint, connection);
        this.reranker = new TextReRank("http", endpoint, connection);
        this.apiKey = apiKey;
    }

    @Override
    public String provider() {
        return PROVIDER_NAME;
    }

    @Override
    public ProviderCapabilities capabilities() {
        return CAPABILITIES;
    }

    @Override
    public GenerationResult stream(GenerationRequest request, Consumer<GenerationDelta> onDelta) {
        Objects.requireNonNull(request, "request");
        Objects.requireNonNull(onDelta, "onDelta");
        long startedNanos = System.nanoTime();
        GenerationOptions requestedOptions = request.options();
        GenerationOptions appliedOptions = appliedOptions(request.model(), requestedOptions);
        var param = generationParam(request, appliedOptions);
        boolean exposeThinking = !Boolean.FALSE.equals(appliedOptions.enableThinking());
        var stream = new StreamResult(onDelta, exposeThinking);
        try {
            Flowable<MultiModalConversationResult> events = conversation.streamCall(param);
            if (events == null) {
                throw new CallFailure(true, true, false, OPERATION_GENERATION + "_RESULT_UNKNOWN",
                        null, null, Usage.EMPTY, null);
            }
            events.blockingForEach(stream::accept);
        } catch (CallbackFailure failure) {
            throw failure.callback();
        } catch (CallFailure failure) {
            throw failure;
        } catch (ApiException failure) {
            throw providerFailure(OPERATION_GENERATION, failure.getStatus(), stream.requestId(),
                    stream.usage(), failure);
        } catch (NoApiKeyException failure) {
            throw new CallFailure(false, false, false, OPERATION_GENERATION + "_AUTHENTICATION",
                    null, null, Usage.EMPTY, failure);
        } catch (UploadFileException failure) {
            throw new CallFailure(false, false, false, OPERATION_GENERATION + "_REQUEST_INVALID",
                    stream.requestId(), null, stream.usage(), failure);
        } catch (RuntimeException failure) {
            if (failure.getCause() instanceof CallbackFailure callback) {
                throw callback.callback();
            }
            if (failure.getCause() instanceof CallFailure callFailure) {
                throw callFailure;
            }
            if (failure.getCause() instanceof ApiException apiFailure) {
                throw providerFailure(OPERATION_GENERATION, apiFailure.getStatus(), stream.requestId(),
                        stream.usage(), apiFailure);
            }
            throw unknownFailure(OPERATION_GENERATION, stream.requestId(), stream.usage(), failure);
        }
        if (stream.finishReason() == null) {
            throw invalidResponse(OPERATION_GENERATION, stream.requestId(), stream.usage(), null);
        }
        CallMetadata metadata = new CallMetadata(PROVIDER_NAME, request.model(), requestedOptions,
                appliedOptions, elapsedMillis(startedNanos));
        return new GenerationResult(stream.requestId(), stream.finishReason(), stream.usage(),
                stream.text(), stream.thinking(), metadata);
    }

    @Override
    public RerankResult rerank(RerankRequest request) {
        Objects.requireNonNull(request, "request");
        long startedNanos = System.nanoTime();
        var param = rerankParam(request);
        TextReRankResult result;
        try {
            result = reranker.call(param);
        } catch (ApiException failure) {
            throw providerFailure(OPERATION_RERANK, failure.getStatus(), null, Usage.EMPTY, failure);
        } catch (NoApiKeyException failure) {
            throw new CallFailure(false, false, false, OPERATION_RERANK + "_AUTHENTICATION",
                    null, null, Usage.EMPTY, failure);
        } catch (InputRequiredException failure) {
            throw new CallFailure(false, false, false, OPERATION_RERANK + "_REQUEST_INVALID",
                    null, null, Usage.EMPTY, failure);
        } catch (RuntimeException failure) {
            throw unknownFailure(OPERATION_RERANK, null, Usage.EMPTY, failure);
        }
        if (result == null) {
            throw invalidResponse(OPERATION_RERANK, null, Usage.EMPTY, null);
        }
        String requestId = blankToNull(result.getRequestId());
        Usage usage = rerankUsage(result.getUsage());
        Integer statusCode = result.getStatusCode();
        String code = result.getCode();
        if (statusCode != null && statusCode >= 400 || code != null && !code.isBlank()) {
            throw failureFor(OPERATION_RERANK, requestId, statusCode, code, usage, null);
        }
        List<RerankItem> items = rerankItems(result.getOutput(), request.documents().size(),
                requestId, usage);
        return new RerankResult(requestId, items, usage,
                new RerankMetadata(request.model(), request.topN(), elapsedMillis(startedNanos)));
    }

    private static GenerationOptions appliedOptions(String model, GenerationOptions requested) {
        boolean enableSupported = CAPABILITIES.supportsEnableThinking(model);
        boolean budgetSupported = CAPABILITIES.supportsThinkingBudget(model);
        Boolean enable = enableSupported ? requested.enableThinking() : null;
        Integer budget = budgetSupported ? requested.thinkingBudgetTokens() : null;
        if (budget != null && !Boolean.TRUE.equals(enable)) {
            budget = null;
        }
        return new GenerationOptions(requested.maxOutputTokens(), requested.temperature(),
                requested.topP(), new ThinkingOptions(enable, budget));
    }

    private MultiModalConversationParam generationParam(GenerationRequest request,
            GenerationOptions appliedOptions) {
        var param = MultiModalConversationParam.builder()
                .apiKey(apiKey)
                .model(request.model())
                .incrementalOutput(true)
                .maxTokens(appliedOptions.maxOutputTokens())
                .messages(messages(request.messages(), request.model()))
                .build();
        if (appliedOptions.temperature() != null) {
            param.setTemperature(appliedOptions.temperature().floatValue());
        }
        if (appliedOptions.topP() != null) {
            param.setTopP(appliedOptions.topP());
        }
        if (appliedOptions.enableThinking() != null) {
            param.setEnableThinking(appliedOptions.enableThinking());
        }
        if (appliedOptions.thinkingBudgetTokens() != null) {
            param.setThinkingBudget(appliedOptions.thinkingBudgetTokens());
        }
        return param;
    }

    private static List<MultiModalMessage> messages(List<Message> messages, String model) {
        List<Message> normalized = VERIFIED_VISION_MODEL.equals(model)
                ? messages : mergeConsecutiveUserMessages(messages);
        List<MultiModalMessage> result = new ArrayList<>(normalized.size());
        for (Message message : normalized) {
            List<Map<String, Object>> content = new ArrayList<>();
            for (Image image : message.images()) {
                Map<String, Object> part = new LinkedHashMap<>();
                part.put("image", dataUri(image));
                if (VERIFIED_VISION_MODEL.equals(model)) {
                    part.put("max_pixels", MAX_PIXELS);
                }
                content.add(part);
            }
            if (!message.text().isEmpty()) {
                Map<String, Object> part = new LinkedHashMap<>();
                part.put("text", message.text());
                content.add(part);
            }
            result.add(MultiModalMessage.builder().role(message.role().name().toLowerCase(Locale.ROOT))
                    .content(content).build());
        }
        return result;
    }

    static List<Message> mergeConsecutiveUserMessages(List<Message> messages) {
        List<Message> merged = new ArrayList<>(messages.size());
        for (Message message : messages) {
            if (message.role() == Role.USER && !merged.isEmpty()
                    && merged.getLast().role() == Role.USER) {
                Message previous = merged.removeLast();
                List<Image> images = new ArrayList<>(previous.images());
                images.addAll(message.images());
                merged.add(new Message(Role.USER,
                        previous.text() + USER_MESSAGE_BOUNDARY + message.text(), images));
            } else {
                merged.add(message);
            }
        }
        return merged;
    }

    private static String dataUri(Image image) {
        return "data:" + image.mediaType() + ";base64,"
                + Base64.getEncoder().encodeToString(image.data());
    }

    private TextReRankParam rerankParam(RerankRequest request) {
        var param = TextReRankParam.builder()
                .apiKey(apiKey)
                .model(request.model())
                .query(request.query())
                .documents(request.documents())
                .build();
        param.setTopN(request.topN());
        param.setReturnDocuments(request.returnDocuments());
        param.setInstruct(request.instruct());
        return param;
    }

    private static List<RerankItem> rerankItems(TextReRankOutput output, int documentCount,
            String requestId, Usage usage) {
        if (output == null || output.getResults() == null) {
            throw invalidResponse(OPERATION_RERANK, requestId, usage, null);
        }
        List<RerankItem> items = new ArrayList<>(output.getResults().size());
        Set<Integer> seen = new HashSet<>();
        for (TextReRankOutput.Result entry : output.getResults()) {
            if (entry == null || entry.getIndex() == null || entry.getRelevanceScore() == null) {
                throw invalidResponse(OPERATION_RERANK, requestId, usage, null);
            }
            int index = entry.getIndex();
            double score = entry.getRelevanceScore();
            if (index < 0 || index >= documentCount || !seen.add(index) || !Double.isFinite(score)) {
                throw invalidResponse(OPERATION_RERANK, requestId, usage, null);
            }
            items.add(new RerankItem(index, score));
        }
        return items;
    }

    private static Usage rerankUsage(TextReRankUsage usage) {
        if (usage == null) {
            return Usage.EMPTY;
        }
        Long total = tokens(usage.getTotalTokens());
        if (total == null) {
            return Usage.EMPTY;
        }
        // Rerank reports total tokens only and is billed at the input rate.
        return new Usage(total, null, total, null, null, null);
    }

    private static Usage usageFromStatus(String operation, JsonObject usage) {
        if (usage == null) {
            return Usage.EMPTY;
        }
        if (OPERATION_RERANK.equals(operation)) {
            Long total = jsonLong(usage, "total_tokens");
            return total == null ? Usage.EMPTY : new Usage(total, null, total, null, null, null);
        }
        return usageFromJson(usage);
    }

    private static Usage usageFromJson(JsonObject object) {
        Long input = jsonLong(object, "input_tokens");
        Long output = jsonLong(object, "output_tokens");
        Long total = jsonLong(object, "total_tokens");
        Long image = jsonLong(object, "image_tokens");
        Long cached = firstNonNull(detailLong(object, "prompt_tokens_details", "cached_tokens"),
                detailLong(object, "input_tokens_details", "cached_tokens"));
        if (image == null) {
            image = firstNonNull(detailLong(object, "input_tokens_details", "image_tokens"),
                    detailLong(object, "prompt_tokens_details", "image_tokens"));
        }
        Long reasoning = detailLong(object, "output_tokens_details", "reasoning_tokens");
        return buildUsage(input, output, total, cached, image, reasoning);
    }

    private static Usage buildUsage(Long input, Long output, Long total, Long cached, Long image,
            Long reasoning) {
        Long cache = cached != null && input != null && cached <= input ? cached : null;
        return new Usage(input, output, total, cache, image, reasoning);
    }

    private static CallFailure providerFailure(String operation, Status status, String fallbackRequestId,
            Usage fallbackUsage, Throwable cause) {
        if (status == null) {
            return unknownFailure(operation, fallbackRequestId, fallbackUsage, cause);
        }
        String requestId = firstNonBlank(status.getRequestId(), fallbackRequestId);
        Usage statusUsage = usageFromStatus(operation, status.getUsage());
        Usage usage = statusUsage.hasReportedUsage() ? statusUsage
                : fallbackUsage == null ? Usage.EMPTY : fallbackUsage;
        Integer statusCode = status.getStatusCode();
        if (statusCode == null || statusCode <= 0) {
            return unknownFailure(operation, requestId, usage, cause);
        }
        return failureFor(operation, requestId, statusCode, status.getCode(), usage, cause);
    }

    private static CallFailure failureFor(String operation, String requestId, Integer statusCode,
            String providerCode, Usage usage, Throwable cause) {
        int status = statusCode == null ? 0 : statusCode;
        Integer reportedStatus = status >= 400 ? statusCode : null;
        boolean authentication = status == HTTP_UNAUTHORIZED || "InvalidApiKey".equals(providerCode);
        boolean rateLimited = status == HTTP_TOO_MANY_REQUESTS || throttled(providerCode);
        boolean timeout = status == HTTP_REQUEST_TIMEOUT;
        if (authentication) {
            return new CallFailure(true, false, false, operation + "_AUTHENTICATION", requestId,
                    reportedStatus, usage, cause);
        }
        if (rateLimited) {
            return new CallFailure(true, false, true, operation + "_RATE_LIMITED", requestId,
                    reportedStatus, usage, cause);
        }
        if (timeout) {
            return new CallFailure(true, false, true, operation + "_TIMEOUT", requestId,
                    reportedStatus, usage, cause);
        }
        if (status >= HTTP_SERVER_ERROR) {
            return new CallFailure(true, false, true, operation + "_UNAVAILABLE", requestId,
                    reportedStatus, usage, cause);
        }
        String errorCode = providerCode == null || providerCode.isBlank()
                ? operation + "_REJECTED"
                : operation + "_PROVIDER_" + sanitize(providerCode);
        return new CallFailure(true, false, false, errorCode, requestId, reportedStatus, usage, cause);
    }

    private static boolean throttled(String providerCode) {
        if (providerCode == null) {
            return false;
        }
        String normalized = providerCode.toLowerCase(Locale.ROOT);
        return normalized.startsWith("throttling") || normalized.contains("ratelimit")
                || normalized.contains("rate_limit");
    }

    private static String sanitize(String providerCode) {
        return providerCode.replaceAll("[^A-Za-z0-9_]", "_").toUpperCase(Locale.ROOT);
    }

    private static CallFailure unknownFailure(String operation, String requestId, Usage usage,
            Throwable cause) {
        return new CallFailure(true, true, false, operation + "_RESULT_UNKNOWN", requestId, null,
                usage == null ? Usage.EMPTY : usage, cause);
    }

    private static CallFailure invalidResponse(String operation, String requestId, Usage usage,
            Throwable cause) {
        return new CallFailure(true, false, false, operation + "_RESPONSE_INVALID", requestId, null,
                usage == null ? Usage.EMPTY : usage, cause);
    }

    private static Long tokens(Integer value) {
        return value == null || value < 0 ? null : value.longValue();
    }

    private static Long jsonLong(JsonObject object, String name) {
        if (object == null) {
            return null;
        }
        JsonElement element = object.get(name);
        if (element == null || !element.isJsonPrimitive() || !element.getAsJsonPrimitive().isNumber()) {
            return null;
        }
        long value = element.getAsLong();
        return value < 0 ? null : value;
    }

    private static Long detailLong(JsonObject object, String section, String field) {
        if (object == null) {
            return null;
        }
        JsonElement element = object.get(section);
        if (element == null || !element.isJsonObject()) {
            return null;
        }
        return jsonLong(element.getAsJsonObject(), field);
    }

    private static <T> T firstNonNull(T first, T second) {
        return first != null ? first : second;
    }

    private static String firstNonBlank(String first, String second) {
        return first != null && !first.isBlank() ? first : second;
    }

    private static String blankToNull(String value) {
        return value == null || value.isBlank() ? null : value;
    }

    private static long elapsedMillis(long startedNanos) {
        return Math.max(0L, Duration.ofNanos(System.nanoTime() - startedNanos).toMillis());
    }

    private static void validateEndpoint(String endpoint) {
        URI uri;
        try {
            uri = URI.create(endpoint);
        } catch (IllegalArgumentException failure) {
            throw new IllegalArgumentException("DashScope generation endpoint must be a valid URL", failure);
        }
        String host = uri.getHost();
        if (!"https".equals(uri.getScheme()) || host == null
                || !(host.matches("dashscope(-intl|-us)?\\.aliyuncs\\.com")
                        || host.endsWith(".maas.aliyuncs.com"))
                || !"/api/v1".equals(uri.getPath()) || uri.getRawUserInfo() != null
                || uri.getPort() != -1 || uri.getRawQuery() != null || uri.getRawFragment() != null) {
            throw new IllegalArgumentException(
                    "Expected an Alibaba Cloud DashScope HTTPS /api/v1 endpoint");
        }
    }

    private static final class StreamResult {
        private final Consumer<GenerationDelta> onDelta;
        private final boolean exposeThinking;
        private final ChannelAccumulator content = new ChannelAccumulator();
        private final ChannelAccumulator thinking = new ChannelAccumulator();
        private String requestId;
        private String finishReason;
        private Long inputTokens;
        private Long outputTokens;
        private Long totalTokens;
        private Long cacheHitTokens;
        private Long imageTokens;
        private Long reasoningTokens;

        private StreamResult(Consumer<GenerationDelta> onDelta, boolean exposeThinking) {
            this.onDelta = onDelta;
            this.exposeThinking = exposeThinking;
        }

        private void accept(MultiModalConversationResult result) {
            if (result == null) {
                return;
            }
            if (result.getRequestId() != null && !result.getRequestId().isBlank()) {
                requestId = result.getRequestId();
            }
            mergeUsage(result.getUsage());
            Integer statusCode = result.getStatusCode();
            String code = result.getCode();
            if (statusCode != null && statusCode >= 400 || code != null && !code.isBlank()) {
                throw failureFor(OPERATION_GENERATION, requestId, statusCode, code, usage(), null);
            }
            MultiModalConversationOutput output = result.getOutput();
            if (output != null) {
                String outputFinish = finishReason(output.getFinishReason());
                boolean outputTerminal = outputFinish != null;
                if (output.getChoices() != null) {
                    output.getChoices().forEach(choice -> acceptChoice(choice, outputTerminal));
                }
                if (finishReason == null && outputFinish != null) {
                    finishReason = outputFinish;
                }
            }
        }

        private void acceptChoice(MultiModalConversationOutput.Choice choice,
                boolean outputTerminal) {
            if (choice == null) {
                return;
            }
            String choiceFinish = finishReason(choice.getFinishReason());
            if (choiceFinish != null) {
                finishReason = choiceFinish;
            }
            boolean finalFrame = outputTerminal || choiceFinish != null;
            MultiModalMessage message = choice.getMessage();
            if (message != null) {
                if (exposeThinking && message.getReasoningContent() != null) {
                    emit(DeltaKind.THINKING,
                            thinking.accept(message.getReasoningContent(), finalFrame));
                }
                List<Map<String, Object>> parts = message.getContent();
                if (parts != null) {
                    for (Map<String, Object> part : parts) {
                        if (part == null) {
                            continue;
                        }
                        Object value = part.get("text");
                        if (value instanceof String chunk && !chunk.isEmpty()) {
                            emit(DeltaKind.CONTENT, content.accept(chunk, finalFrame));
                        }
                    }
                }
            }
        }

        private void emit(DeltaKind kind, String chunk) {
            if (chunk == null || chunk.isEmpty()) {
                return;
            }
            try {
                onDelta.accept(new GenerationDelta(kind, chunk));
            } catch (RuntimeException failure) {
                throw new CallbackFailure(failure);
            }
        }

        private void mergeUsage(MultiModalConversationUsage usage) {
            if (usage == null) {
                return;
            }
            // Frames carry cumulative request snapshots, sometimes partial or repeated.
            // Keep reported fields only; never sum frames or infer usage from text length.
            Long input = tokens(usage.getInputTokens());
            if (input != null) {
                inputTokens = input;
            }
            Long output = tokens(usage.getOutputTokens());
            if (output != null) {
                outputTokens = output;
            }
            Long total = tokens(usage.getTotalTokens());
            if (total != null) {
                totalTokens = total;
            }
            var promptDetails = usage.getPromptTokensDetails();
            var inputDetails = usage.getInputTokensDetails();
            Long cached = firstNonNull(
                    tokens(promptDetails == null ? null : promptDetails.getCachedTokens()),
                    tokens(inputDetails == null ? null : inputDetails.getCachedTokens()));
            if (cached != null) {
                cacheHitTokens = cached;
            }
            Long image = tokens(usage.getImageTokens());
            if (image == null) {
                image = firstNonNull(
                        tokens(inputDetails == null ? null : inputDetails.getImageTokens()),
                        tokens(promptDetails == null ? null : promptDetails.getImageTokens()));
            }
            if (image != null) {
                imageTokens = image;
            }
            var outputDetails = usage.getOutputTokensDetails();
            Long reasoningOutput = tokens(outputDetails == null ? null
                    : outputDetails.getReasoningTokens());
            if (reasoningOutput != null) {
                reasoningTokens = reasoningOutput;
            }
        }

        private Usage usage() {
            return buildUsage(inputTokens, outputTokens, totalTokens, cacheHitTokens, imageTokens,
                    reasoningTokens);
        }

        private String requestId() {
            return requestId;
        }

        private String finishReason() {
            return finishReason;
        }

        private String text() {
            return content.value();
        }

        private String thinking() {
            return thinking.value();
        }

        private static String finishReason(String reason) {
            return reason == null || reason.isBlank() || "null".equals(reason) ? null : reason;
        }
    }

    /**
     * Concatenates incremental deltas but reconciles cumulative receipts from providers or SDK
     * compatibility merging so a full snapshot is never appended twice.
     */
    private static final class ChannelAccumulator {
        private final StringBuilder value = new StringBuilder();
        private boolean cumulative;

        private String accept(String chunk, boolean finalFrame) {
            if (chunk == null || chunk.isEmpty()) {
                return "";
            }
            String current = value.toString();
            if (cumulative) {
                if (chunk.startsWith(current)) {
                    String suffix = chunk.substring(current.length());
                    value.append(suffix);
                    return suffix;
                }
                if (current.startsWith(chunk)) {
                    return "";
                }
                value.append(chunk);
                return chunk;
            }
            if (!current.isEmpty() && chunk.equals(current) && finalFrame) {
                cumulative = true;
                return "";
            }
            if (!current.isEmpty() && chunk.startsWith(current)) {
                cumulative = true;
                String suffix = chunk.substring(current.length());
                value.append(suffix);
                return suffix;
            }
            value.append(chunk);
            return chunk;
        }

        private String value() {
            return value.toString();
        }
    }

    private static final class CallbackFailure extends RuntimeException {
        @java.io.Serial
        private static final long serialVersionUID = 1L;

        private CallbackFailure(RuntimeException cause) {
            super(cause);
        }

        private RuntimeException callback() {
            return (RuntimeException) getCause();
        }
    }
}
