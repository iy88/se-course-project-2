package io.github.iy88.project2.qa.rag;

/** Bounds for one PLAN model call; all values are validated before assembly. */
public record PlanSettings(int maxSubqueries, int maxInputTokens, int maxOutputTokens,
        long timeoutMillis) {
    public static final int MAX_SUBQUERIES_LIMIT = 8;
    public static final long MAX_TIMEOUT_MILLIS = 120_000L;

    public PlanSettings {
        if (maxSubqueries < 1 || maxSubqueries > MAX_SUBQUERIES_LIMIT) {
            throw new IllegalArgumentException("QA_PLAN_MAX_SUBQUERIES must be between 1 and 8");
        }
        if (maxInputTokens < 1) {
            throw new IllegalArgumentException("QA_PLAN_MAX_INPUT_TOKENS must be positive");
        }
        if (maxOutputTokens < 1) {
            throw new IllegalArgumentException("QA_PLAN_MAX_OUTPUT_TOKENS must be positive");
        }
        if (timeoutMillis < 1 || timeoutMillis > MAX_TIMEOUT_MILLIS) {
            throw new IllegalArgumentException("QA_PLAN_TIMEOUT_MS must be within 1..120000");
        }
    }

    public static PlanSettings defaultsFor(RagPipeline.ModelLimits limits) {
        int output = Math.min(256, limits.maxOutputTokens());
        output = Math.min(output, Math.max(1, limits.contextLimitTokens() - 1));
        int input = Math.min(2048, limits.inputLimitTokens());
        input = Math.min(input, Math.max(1, limits.contextLimitTokens() - output));
        return new PlanSettings(4, Math.max(1, input), Math.max(1, output), 15_000L);
    }
}
