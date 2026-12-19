package io.github.iy88.project2.course.contracts.model;

import io.github.iy88.project2.contracts.course.ModelBudgetPort;
import java.util.List;
import java.util.function.Consumer;

/**
 * Provider-neutral boundary for one streaming multimodal generation request or one rerank
 * request. Implementations never retry a request themselves: a failure after a request may
 * have been accepted by the provider must stay visible to the caller. Missing provider usage
 * fields remain {@code null} and callers must not turn them into zero.
 */
public interface GenerationProvider {

    /** Stable provider identifier recorded in usage facts, for example {@code dashscope}. */
    String provider();

    /**
     * Streams one generation request. Incremental deltas are delivered in provider order before
     * this method returns the final result. An exception thrown by {@code onDelta} aborts the
     * stream without being reclassified as a provider failure.
     */
    GenerationResult stream(GenerationRequest request, Consumer<GenerationDelta> onDelta);

    /** Sends one rerank request and returns provider-ordered relevance scores. */
    RerankResult rerank(RerankRequest request);

    enum Role {
        SYSTEM,
        USER,
        ASSISTANT
    }

    enum DeltaKind {
        TEXT,
        REASONING_SUMMARY
    }

    /** Inline image bytes. Providers must not require or expose object keys or signed URLs. */
    record Image(String mediaType, byte[] data) {
        public Image {
            if (mediaType == null || !mediaType.matches("image/[A-Za-z0-9.+-]+")) {
                throw new IllegalArgumentException("An image media type such as image/png is required");
            }
            if (data == null || data.length == 0) {
                throw new IllegalArgumentException("Image bytes must not be empty");
            }
            data = data.clone();
        }

        @Override
        public byte[] data() {
            return data.clone();
        }
    }

    /** One conversation message; images are allowed on user messages only. */
    record Message(Role role, String text, List<Image> images) {
        public Message {
            if (role == null) {
                throw new IllegalArgumentException("A message role is required");
            }
            text = text == null ? "" : text;
            if (images == null) {
                images = List.of();
            } else {
                for (Image image : images) {
                    if (image == null) {
                        throw new IllegalArgumentException("A message image must not be null");
                    }
                }
                images = List.copyOf(images);
            }
            if (role != Role.USER && text.isBlank()) {
                throw new IllegalArgumentException("System and assistant messages require text");
            }
            if (role != Role.USER && !images.isEmpty()) {
                throw new IllegalArgumentException("Only user messages may include images");
            }
            if (text.isBlank() && images.isEmpty()) {
                throw new IllegalArgumentException("A message requires text or images");
            }
        }

        public Message(Role role, String text) {
            this(role, text, List.of());
        }

        public static Message system(String text) {
            return new Message(Role.SYSTEM, text);
        }

        public static Message user(String text) {
            return new Message(Role.USER, text);
        }

        public static Message user(String text, List<Image> images) {
            return new Message(Role.USER, text, images);
        }

        public static Message assistant(String text) {
            return new Message(Role.ASSISTANT, text);
        }
    }

    /**
     * One generation request. {@code maxOutputTokens} is always sent to the provider. Images are
     * inline bytes only; callers must not pass stored object keys or signed URLs.
     */
    record GenerationRequest(List<Message> messages, String model, int maxOutputTokens,
            Double temperature, Double topP, Boolean enableThinking) {
        public GenerationRequest {
            if (messages == null || messages.isEmpty()) {
                throw new IllegalArgumentException("A generation request requires messages");
            }
            for (Message message : messages) {
                if (message == null) {
                    throw new IllegalArgumentException("A generation message must not be null");
                }
            }
            messages = List.copyOf(messages);
            if (model == null || model.isBlank()) {
                throw new IllegalArgumentException("A generation model is required");
            }
            if (maxOutputTokens < 1) {
                throw new IllegalArgumentException("maxOutputTokens must be positive");
            }
            if (temperature != null && (temperature < 0 || temperature > 2)) {
                throw new IllegalArgumentException("temperature must be within 0-2");
            }
            if (topP != null && (topP <= 0 || topP > 1)) {
                throw new IllegalArgumentException("topP must be within (0, 1]");
            }
        }

        public GenerationRequest(List<Message> messages, String model, int maxOutputTokens) {
            this(messages, model, maxOutputTokens, null, null, null);
        }
    }

    record GenerationDelta(DeltaKind kind, String text) {
        public GenerationDelta {
            if (kind == null) {
                throw new IllegalArgumentException("A delta kind is required");
            }
            if (text == null || text.isEmpty()) {
                throw new IllegalArgumentException("A delta text must not be empty");
            }
        }
    }

    /**
     * Provider-reported usage. {@code cacheHitInputTokens} is a subset of {@code inputTokens};
     * rerank reports only total tokens and represents them as input tokens because rerank is
     * billed at the input rate.
     */
    record Usage(Long inputTokens, Long outputTokens, Long totalTokens, Long cacheHitInputTokens,
            Long imageInputTokens, Long reasoningTokens) {
        public static final Usage EMPTY = new Usage(null, null, null, null, null, null);

        public Usage {
            requireNonNegative(inputTokens, "inputTokens");
            requireNonNegative(outputTokens, "outputTokens");
            requireNonNegative(totalTokens, "totalTokens");
            requireNonNegative(cacheHitInputTokens, "cacheHitInputTokens");
            requireNonNegative(imageInputTokens, "imageInputTokens");
            requireNonNegative(reasoningTokens, "reasoningTokens");
            if (cacheHitInputTokens != null
                    && (inputTokens == null || cacheHitInputTokens > inputTokens)) {
                throw new IllegalArgumentException("Cache-hit tokens must be included in input tokens");
            }
        }

        public Usage(Long inputTokens, Long outputTokens, Long totalTokens, Long cacheHitInputTokens) {
            this(inputTokens, outputTokens, totalTokens, cacheHitInputTokens, null, null);
        }

        private static void requireNonNegative(Long value, String name) {
            if (value != null && value < 0) {
                throw new IllegalArgumentException(name + " must not be negative");
            }
        }

        public boolean hasReportedUsage() {
            return inputTokens != null || outputTokens != null || totalTokens != null;
        }

        public ModelBudgetPort.Usage toBudgetUsage() {
            return new ModelBudgetPort.Usage(inputTokens, outputTokens, totalTokens, imageInputTokens,
                    null, null, cacheHitInputTokens);
        }
    }

    record GenerationResult(String providerRequestId, String finishReason, Usage usage, String text,
            String reasoningSummary) {
        public GenerationResult {
            if (finishReason == null || finishReason.isBlank()) {
                throw new IllegalArgumentException("A finish reason is required");
            }
            usage = usage == null ? Usage.EMPTY : usage;
            text = text == null ? "" : text;
            reasoningSummary = reasoningSummary == null ? "" : reasoningSummary;
        }
    }

    record RerankRequest(String model, String query, List<String> documents, Integer topN,
            Boolean returnDocuments, String instruct) {
        public RerankRequest {
            if (model == null || model.isBlank()) {
                throw new IllegalArgumentException("A rerank model is required");
            }
            if (query == null || query.isBlank()) {
                throw new IllegalArgumentException("A rerank query is required");
            }
            if (documents == null || documents.isEmpty()) {
                throw new IllegalArgumentException("Rerank documents must not be empty");
            }
            for (String document : documents) {
                if (document == null || document.isBlank()) {
                    throw new IllegalArgumentException("Rerank documents must not be blank");
                }
            }
            documents = List.copyOf(documents);
            if (topN != null && (topN < 1 || topN > documents.size())) {
                throw new IllegalArgumentException("topN must be within the document count");
            }
            returnDocuments = Boolean.TRUE.equals(returnDocuments);
            instruct = instruct == null || instruct.isBlank() ? null : instruct;
        }

        public RerankRequest(String model, String query, List<String> documents, Integer topN) {
            this(model, query, documents, topN, null, null);
        }
    }

    record RerankItem(int index, double relevanceScore) {
        public RerankItem {
            if (index < 0) {
                throw new IllegalArgumentException("A rerank index must not be negative");
            }
            if (!Double.isFinite(relevanceScore)) {
                throw new IllegalArgumentException("A rerank score must be finite");
            }
        }
    }

    record RerankResult(String providerRequestId, List<RerankItem> items, Usage usage) {
        public RerankResult {
            if (items == null) {
                items = List.of();
            } else {
                for (RerankItem item : items) {
                    if (item == null) {
                        throw new IllegalArgumentException("A rerank item must not be null");
                    }
                }
                items = List.copyOf(items);
            }
            usage = usage == null ? Usage.EMPTY : usage;
        }
    }

    /**
     * Stable provider failure. Provider messages are deliberately not exposed; {@code cause} is
     * retained for restricted diagnostics. {@code sent} is false only when no request left the
     * adapter. {@code unknownOutcome} means the provider may have accepted or billed the request.
     */
    class CallFailure extends RuntimeException {
        @java.io.Serial
        private static final long serialVersionUID = 1L;

        private final boolean sent;
        private final boolean unknownOutcome;
        private final boolean retryable;
        private final String errorCode;
        private final String providerRequestId;
        private final Integer httpStatusCode;
        private final Usage usage;

        public CallFailure(boolean sent, boolean unknownOutcome, boolean retryable, String errorCode,
                String providerRequestId, Integer httpStatusCode, Usage usage, Throwable cause) {
            super(errorCode, cause);
            if (errorCode == null || errorCode.isBlank()) {
                throw new IllegalArgumentException("An error code is required");
            }
            this.sent = sent;
            this.unknownOutcome = unknownOutcome;
            this.retryable = retryable;
            this.errorCode = errorCode;
            this.providerRequestId = providerRequestId;
            this.httpStatusCode = httpStatusCode;
            this.usage = usage == null ? Usage.EMPTY : usage;
        }

        public boolean sent() {
            return sent;
        }

        public boolean unknownOutcome() {
            return unknownOutcome;
        }

        public boolean retryable() {
            return retryable;
        }

        public String errorCode() {
            return errorCode;
        }

        public String providerRequestId() {
            return providerRequestId;
        }

        public Integer httpStatusCode() {
            return httpStatusCode;
        }

        public Usage usage() {
            return usage;
        }
    }
}
