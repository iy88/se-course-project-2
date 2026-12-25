package io.github.iy88.project2.qa.rag;

/** Appends the retained answer to the provider's measured prefix without re-counting media. */
public final class QwenWindow {
    private QwenWindow() {
    }

    public static Long retained(String provider, String model, Long input, String level, String answer) {
        if (!"dashscope".equals(provider) || !"qwen3.8-flash".equals(model)
                || input == null || input <= 0 || answer == null || answer.isBlank()
                || level == null || controlToken(answer)) {
            return null;
        }
        // The receipt includes the assistant prefill. History keeps an empty reasoning block
        // even when thinking was enabled, then visible text, <|im_end|> and a newline.
        long prefill = switch (level) {
            case "OFF" -> 4L; // <think> LF LF </think> LF LF
            case "LOW", "MEDIUM", "HIGH" -> 2L; // <think> LF
            default -> 0L;
        };
        if (prefill == 0L || input < prefill) {
            return null;
        }
        long history = 3L + QwenTextTokens.count("\n\n" + answer) + 2L;
        return Math.addExact(input - prefill, history);
    }

    private static boolean controlToken(String answer) {
        return answer.contains("<|") || answer.contains("<think>") || answer.contains("</think>")
                || answer.contains("<tool_call>") || answer.contains("</tool_call>")
                || answer.contains("<tool_response>") || answer.contains("</tool_response>");
    }
}
