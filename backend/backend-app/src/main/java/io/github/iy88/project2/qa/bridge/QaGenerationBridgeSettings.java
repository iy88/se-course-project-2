package io.github.iy88.project2.qa.bridge;

import io.github.iy88.project2.llm.DashScopeGenerationProvider;
import io.github.iy88.project2.qa.prompt.QaPrompts;
import io.github.iy88.project2.qa.QaGenerationOptions;
import io.github.iy88.project2.qa.rag.PlanSettings;
import io.github.iy88.project2.qa.rag.PromptAssembler;
import io.github.iy88.project2.qa.rag.RagPipeline;
import io.github.iy88.project2.qa.rag.RetrievalOptions;
import io.github.iy88.project2.qa.rag.Utf8UpperBoundTokenCounter;
import java.util.Objects;
import org.springframework.core.env.Environment;

/** Runtime settings owned by the QA generation bridge. */
public record QaGenerationBridgeSettings(
        String generationModel,
        String rerankerModel,
        RagPipeline.ModelLimits limits,
        RagPipeline.Budget budget,
        String pricingVersion,
        long imageTokenUpperBound,
        RetrievalOptions retrievalOptions,
        PlanSettings planSettings,
        int thinkingInputLimitTokens) {

    public static RagPipeline.ModelLimits modelLimits(Environment environment) {
        return new RagPipeline.ModelLimits(
                positiveInt(environment, "LLM_CONTEXT_LIMIT_TOKENS"),
                positiveInt(environment, "LLM_INPUT_LIMIT_TOKENS"),
                positiveInt(environment, "LLM_MAX_OUTPUT_TOKENS"));
    }

    public static RagPipeline.ModelLimits thinkingLimits(Environment environment, RagPipeline.ModelLimits base) {
        int input = boundedInt(environment, "LLM_THINKING_INPUT_LIMIT_TOKENS", base.inputLimitTokens());
        return new RagPipeline.ModelLimits(base.contextLimitTokens(), input, base.maxOutputTokens());
    }

    public RagPipeline.ModelLimits limitsFor(QaGenerationOptions.Resolved options) {
        if (!options.effective().providerEnableThinking()) {
            return limits;
        }
        return new RagPipeline.ModelLimits(limits.contextLimitTokens(), thinkingInputLimitTokens,
                limits.maxOutputTokens());
    }

    static long imageBound(Environment env) {
        String model = required(env, "DASHSCOPE_GENERAL_MODEL");
        boolean verified = DashScopeGenerationProvider.VERIFIED_VISION_MODEL.equals(model);
        if (!verified && !env.containsProperty("LLM_VERIFIED_IMAGE_TOKEN_BOUND")) {
            // Models without a verified image contract cannot admit media.
            return Long.MAX_VALUE;
        }
        int bound = positiveInt(env, "LLM_VERIFIED_IMAGE_TOKEN_BOUND");
        if (!verified || bound < DashScopeGenerationProvider.IMAGE_TOKEN_BOUND) {
            throw new IllegalArgumentException("LLM_VERIFIED_IMAGE_TOKEN_BOUND is unsafe for this model");
        }
        return bound;
    }

    public QaGenerationBridgeSettings {
        if (generationModel == null || generationModel.isBlank()) {
            throw new IllegalArgumentException("DASHSCOPE_GENERAL_MODEL must be configured");
        }
        if (rerankerModel == null || rerankerModel.isBlank()) {
            throw new IllegalArgumentException("DASHSCOPE_RERANKER_MODEL must be configured");
        }
        limits = Objects.requireNonNull(limits, "limits");
        if (thinkingInputLimitTokens < 1 || thinkingInputLimitTokens > limits.inputLimitTokens()) {
            throw new IllegalArgumentException("LLM_THINKING_INPUT_LIMIT_TOKENS is outside the input limit");
        }
        budget = Objects.requireNonNull(budget, "budget");
        if (pricingVersion == null || pricingVersion.isBlank()) {
            throw new IllegalArgumentException("APP_LLM_QUOTA_PRICING_VERSION must be configured");
        }
        pricingVersion = pricingVersion.trim();
        if (imageTokenUpperBound < 1) {
            throw new IllegalArgumentException("imageTokenUpperBound must be positive");
        }
        retrievalOptions = Objects.requireNonNull(retrievalOptions, "retrievalOptions");
        planSettings = Objects.requireNonNull(planSettings, "planSettings");
        if (planSettings.maxInputTokens() > limits.inputLimitTokens()) {
            throw new IllegalArgumentException("QA_PLAN_MAX_INPUT_TOKENS exceeds LLM_INPUT_LIMIT_TOKENS");
        }
        if (planSettings.maxOutputTokens() > limits.maxOutputTokens()) {
            throw new IllegalArgumentException("QA_PLAN_MAX_OUTPUT_TOKENS exceeds LLM_MAX_OUTPUT_TOKENS");
        }
        if ((long) planSettings.maxInputTokens() + planSettings.maxOutputTokens()
                > limits.contextLimitTokens()) {
            throw new IllegalArgumentException("QA plan token limits exceed LLM_CONTEXT_LIMIT_TOKENS");
        }
    }

    public String optionsVersion() {
        return QaGenerationOptions.versionFor(generationModel, PromptAssembler.PROMPT_VERSION,
                toString() + QaPrompts.profile());
    }

    public boolean supportsOptions(QaGenerationOptions.Resolved options) {
        return optionsVersion().equals(options.version());
    }

    public String planProfile() {
        return generationModel + ":" + planSettings.maxSubqueries() + ":"
                + planSettings.maxInputTokens() + ":" + planSettings.maxOutputTokens() + ":"
                + planSettings.timeoutMillis();
    }

    public static QaGenerationBridgeSettings fromEnvironment(Environment environment) {
        Objects.requireNonNull(environment, "environment");
        String generationModel = required(environment, "DASHSCOPE_GENERAL_MODEL");
        String rerankerModel = required(environment, "DASHSCOPE_RERANKER_MODEL");
        if (generationModel.equals(rerankerModel)) {
            throw new IllegalArgumentException("DASHSCOPE_RERANKER_MODEL must differ from DASHSCOPE_GENERAL_MODEL");
        }
        var limits = modelLimits(environment);
        PlanSettings plan = new PlanSettings(
                boundedInt(environment, "QA_PLAN_MAX_SUBQUERIES", PlanSettings.MAX_SUBQUERIES_LIMIT),
                boundedInt(environment, "QA_PLAN_MAX_INPUT_TOKENS", limits.inputLimitTokens()),
                boundedInt(environment, "QA_PLAN_MAX_OUTPUT_TOKENS", limits.maxOutputTokens()),
                boundedLong(environment, "QA_PLAN_TIMEOUT_MS", PlanSettings.MAX_TIMEOUT_MILLIS));
        RetrievalOptions retrieval = new RetrievalOptions(
                ratio(environment, "QA_RERANK_MIN_SCORE"),
                booleanValue(environment, "QA_HISTORY_VECTOR_ENHANCEMENT_ENABLED"),
                ratio(environment, "QA_HISTORY_VECTOR_WEIGHT"));
        String pricingVersion = required(environment, "APP_LLM_QUOTA_PRICING_VERSION");
        return new QaGenerationBridgeSettings(generationModel, rerankerModel, limits,
                RagPipeline.Budget.defaults(), pricingVersion, imageBound(environment), retrieval, plan,
                thinkingLimits(environment, limits).inputLimitTokens());
    }

    public Utf8UpperBoundTokenCounter tokenCounter() {
        return new Utf8UpperBoundTokenCounter(imageTokenUpperBound);
    }

    private static double ratio(Environment environment, String key) {
        String raw = required(environment, key);
        double parsed;
        try {
            parsed = Double.parseDouble(raw.trim());
        } catch (NumberFormatException failure) {
            throw new IllegalArgumentException(key + " must be a number", failure);
        }
        if (!Double.isFinite(parsed) || parsed < 0.0 || parsed > 1.0) {
            throw new IllegalArgumentException(key + " must be within 0..1");
        }
        return parsed;
    }

    private static boolean booleanValue(Environment environment, String key) {
        String raw = required(environment, key);
        if ("true".equalsIgnoreCase(raw.trim())) {
            return true;
        }
        if ("false".equalsIgnoreCase(raw.trim())) {
            return false;
        }
        throw new IllegalArgumentException(key + " must be true or false");
    }

    private static int boundedInt(Environment environment, String key, int max) {
        return (int) boundedLong(environment, key, max);
    }

    private static long boundedLong(Environment environment, String key, long max) {
        String raw = required(environment, key);
        long value;
        try {
            value = Long.parseLong(raw);
        } catch (NumberFormatException failure) {
            throw new IllegalArgumentException(key + " must be an integer", failure);
        }
        if (value < 1 || value > max) {
            throw new IllegalArgumentException(key + " must be within 1.." + max);
        }
        return value;
    }

    private static String required(Environment environment, String key) {
        String value = environment.getProperty(key);
        if (value == null || value.isBlank()) {
            throw new IllegalArgumentException(key + " must be configured");
        }
        return value.trim();
    }

    private static int positiveInt(Environment environment, String key) {
        return boundedInt(environment, key, Integer.MAX_VALUE);
    }
}
