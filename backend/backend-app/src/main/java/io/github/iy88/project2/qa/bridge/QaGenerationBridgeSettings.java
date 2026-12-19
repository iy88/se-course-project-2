package io.github.iy88.project2.qa.bridge;

import io.github.iy88.project2.llm.DashScopeGenerationProvider;
import io.github.iy88.project2.qa.rag.RagPipeline;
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
        long imageTokenUpperBound) {
    static long imageBound(Environment env) {
        String configured = env.getProperty("LLM_VERIFIED_IMAGE_TOKEN_BOUND");
        String model = env.getProperty("DASHSCOPE_GENERAL_MODEL", "").trim();
        boolean verified = DashScopeGenerationProvider.VERIFIED_VISION_MODEL.equals(model);
        if (configured == null || configured.isBlank()) {
            return verified ? DashScopeGenerationProvider.IMAGE_TOKEN_BOUND : Long.MAX_VALUE;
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
        budget = Objects.requireNonNull(budget, "budget");
        pricingVersion = pricingVersion == null || pricingVersion.isBlank() ? "unpriced" : pricingVersion.trim();
        if (imageTokenUpperBound < 1) {
            throw new IllegalArgumentException("imageTokenUpperBound must be positive");
        }
    }

    public static QaGenerationBridgeSettings fromEnvironment(Environment environment) {
        Objects.requireNonNull(environment, "environment");
        String generationModel = required(environment, "DASHSCOPE_GENERAL_MODEL");
        String rerankerModel = required(environment, "DASHSCOPE_RERANKER_MODEL");
        int contextLimit = positiveInt(environment, "LLM_CONTEXT_LIMIT_TOKENS");
        int inputLimit = positiveInt(environment, "LLM_INPUT_LIMIT_TOKENS");
        int maxOutput = positiveInt(environment, "LLM_MAX_OUTPUT_TOKENS");
        String pricingVersion = environment.getProperty("APP_LLM_QUOTA_PRICING_VERSION");
        return new QaGenerationBridgeSettings(generationModel, rerankerModel,
                new RagPipeline.ModelLimits(contextLimit, inputLimit, maxOutput),
                RagPipeline.Budget.defaults(), pricingVersion, imageBound(environment));
    }

    public Utf8UpperBoundTokenCounter tokenCounter() {
        return new Utf8UpperBoundTokenCounter(imageTokenUpperBound);
    }

    private static String required(Environment environment, String key) {
        String value = environment.getProperty(key);
        if (value == null || value.isBlank()) {
            throw new IllegalArgumentException(key + " must be configured");
        }
        return value.trim();
    }

    private static int positiveInt(Environment environment, String key) {
        String value = required(environment, key);
        int parsed;
        try {
            parsed = Integer.parseInt(value);
        } catch (NumberFormatException failure) {
            throw new IllegalArgumentException(key + " must be an integer", failure);
        }
        if (parsed < 1) {
            throw new IllegalArgumentException(key + " must be positive");
        }
        return parsed;
    }
}
