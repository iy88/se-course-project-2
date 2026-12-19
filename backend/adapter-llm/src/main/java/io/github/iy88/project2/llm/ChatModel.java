package io.github.iy88.project2.llm;

import java.util.function.Consumer;

public interface ChatModel {

    Completion stream(String prompt, Consumer<String> onText);

    record Completion(String finishReason, int inputTokens, int outputTokens, Integer cacheHitTokens) {
        public Completion(String finishReason, int inputTokens, int outputTokens) {
            this(finishReason, inputTokens, outputTokens, null);
        }
    }
}
