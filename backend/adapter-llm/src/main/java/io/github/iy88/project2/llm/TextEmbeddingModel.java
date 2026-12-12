package io.github.iy88.project2.llm;

import java.util.List;

/** Native synchronous text embedding transport. Callers retain request and usage facts. */
public interface TextEmbeddingModel {

    enum TextType {
        QUERY,
        DOCUMENT
    }

    record Request(List<String> texts, TextType textType, String model, int dimensions) {
        public Request {
            texts = List.copyOf(texts);
            if (texts.isEmpty() || textType == null || model == null || model.isBlank() || dimensions < 1) {
                throw new IllegalArgumentException("Embedding request fields are invalid");
            }
        }
    }

    record Item(int index, float[] vector) {
        public Item {
            vector = vector.clone();
        }

        @Override
        public float[] vector() {
            return vector.clone();
        }
    }

    record Result(String requestId, Long promptTokens, Long totalTokens, List<Item> items) {
        public Result {
            items = List.copyOf(items);
        }
    }

    Result embed(Request request);

    /**
     * A failure after a request may still carry the provider request ID and reported usage. A
     * caller must not retry an unknown send automatically.
     */
    class CallFailure extends RuntimeException {
        @java.io.Serial
        private static final long serialVersionUID = 1L;

        private final boolean sent;
        private final boolean unknownOutcome;
        private final String errorCode;
        private final String providerRequestId;
        private final Long promptTokens;
        private final Long totalTokens;

        public CallFailure(boolean sent, boolean unknownOutcome, String errorCode,
                String providerRequestId, Long promptTokens, Long totalTokens, Throwable cause) {
            super(errorCode, cause);
            this.sent = sent;
            this.unknownOutcome = unknownOutcome;
            this.errorCode = errorCode;
            this.providerRequestId = providerRequestId;
            this.promptTokens = promptTokens;
            this.totalTokens = totalTokens;
        }

        public boolean sent() {
            return sent;
        }

        public boolean unknownOutcome() {
            return unknownOutcome;
        }

        public String errorCode() {
            return errorCode;
        }

        public String providerRequestId() {
            return providerRequestId;
        }

        public Long promptTokens() {
            return promptTokens;
        }

        public Long totalTokens() {
            return totalTokens;
        }
    }
}
