package io.github.iy88.project2.qa.generation;

import java.util.Objects;

public record GenerationWorkResult(GenerationState terminalState, String failureCode,
        boolean retryable) {
    public GenerationWorkResult {
        Objects.requireNonNull(terminalState, "terminalState");
        if (!terminalState.terminal()) {
            throw new IllegalArgumentException("work result must be terminal");
        }
        if (terminalState == GenerationState.FAILED && (failureCode == null || failureCode.isBlank())) {
            throw new IllegalArgumentException("failed work result requires a failure code");
        }
        if (terminalState == GenerationState.COMPLETED && failureCode != null) {
            throw new IllegalArgumentException("completed work result must not carry a failure code");
        }
        if (retryable && terminalState != GenerationState.FAILED) {
            throw new IllegalArgumentException("only failed results may request safe retry");
        }
    }

    public static GenerationWorkResult completed() {
        return new GenerationWorkResult(GenerationState.COMPLETED, null, false);
    }

    public static GenerationWorkResult failed(String failureCode) {
        return new GenerationWorkResult(GenerationState.FAILED, failureCode, false);
    }

    public static GenerationWorkResult retryable(String failureCode) {
        return new GenerationWorkResult(GenerationState.FAILED, failureCode, true);
    }
}
