package io.github.iy88.project2.qa.bridge;

import io.github.iy88.project2.llm.DashScopeGenerationProvider;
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
    private static final RagPipeline.ModelLimits PREVIOUS_LIMITS =
            new RagPipeline.ModelLimits(32768, 28672, 4096);

    public QaGenerationBridgeSettings(String generationModel, String rerankerModel,
            RagPipeline.ModelLimits limits, RagPipeline.Budget budget, String pricingVersion,
            long imageTokenUpperBound, RetrievalOptions retrievalOptions, PlanSettings planSettings) {
        this(generationModel, rerankerModel, limits, budget, pricingVersion, imageTokenUpperBound,
                retrievalOptions, planSettings, limits.inputLimitTokens());
    }

    public static RagPipeline.ModelLimits thinkingLimits(Environment environment, RagPipeline.ModelLimits base) {
        int input = boundedInt(environment, "LLM_THINKING_INPUT_LIMIT_TOKENS",
                base.inputLimitTokens(), base.inputLimitTokens());
        return new RagPipeline.ModelLimits(base.contextLimitTokens(), input, base.maxOutputTokens());
    }

    public RagPipeline.ModelLimits limitsFor(QaGenerationOptions.Resolved options) {
        if (options.version().startsWith(QaGenerationOptions.LEGACY_OPTIONS_VERSION + ":")) {
            return usesPreviousLimits(options.version()) ? PREVIOUS_LIMITS : limits;
        }
        if (Boolean.FALSE.equals(options.effective().providerEnableThinking())) {
            return limits;
        }
        return new RagPipeline.ModelLimits(limits.contextLimitTokens(), thinkingInputLimitTokens,
                limits.maxOutputTokens());
    }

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
        if (thinkingInputLimitTokens < 1 || thinkingInputLimitTokens > limits.inputLimitTokens()) {
            throw new IllegalArgumentException("LLM_THINKING_INPUT_LIMIT_TOKENS is outside the input limit");
        }
        budget = Objects.requireNonNull(budget, "budget");
        pricingVersion = pricingVersion == null || pricingVersion.isBlank() ? "unpriced" : pricingVersion.trim();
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
        return QaGenerationOptions.versionFor(QaGenerationOptions.OPTIONS_VERSION, generationModel,
                PromptAssembler.PROMPT_VERSION, toString());
    }

    public boolean supportsOptions(QaGenerationOptions.Resolved options) {
        String version = options.version();
        if (QaGenerationOptions.OPTIONS_VERSION.equals(version) || optionsVersion().equals(version)) {
            return true;
        }
        // The v1 enabled levels used token budgets and have no equivalent v2 snapshot.
        String legacy = QaGenerationOptions.LEGACY_OPTIONS_VERSION;
        return !Boolean.TRUE.equals(options.effective().providerEnableThinking())
                && (legacy.equals(version) || legacyOptionsVersion(limits).equals(version)
                        || usesPreviousLimits(version));
    }

    private boolean usesPreviousLimits(String version) {
        return DashScopeGenerationProvider.VERIFIED_VISION_MODEL.equals(generationModel)
                && limits.contextLimitTokens() >= PREVIOUS_LIMITS.contextLimitTokens()
                && thinkingInputLimitTokens >= PREVIOUS_LIMITS.inputLimitTokens()
                && limits.maxOutputTokens() >= PREVIOUS_LIMITS.maxOutputTokens()
                && legacyOptionsVersion(PREVIOUS_LIMITS).equals(version);
    }

    // Preserve the original record representation used in persisted v1 hashes.
    private String legacyOptionsVersion(RagPipeline.ModelLimits previous) {
        String profile = "QaGenerationBridgeSettings[generationModel=" + generationModel
                + ", rerankerModel=" + rerankerModel + ", limits=" + previous + ", budget=" + budget
                + ", pricingVersion=" + pricingVersion + ", imageTokenUpperBound=" + imageTokenUpperBound
                + ", retrievalOptions=" + retrievalOptions + ", planSettings=" + planSettings + "]";
        return QaGenerationOptions.versionFor(QaGenerationOptions.LEGACY_OPTIONS_VERSION, generationModel,
                PromptAssembler.PROMPT_VERSION, profile);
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
        int contextLimit = positiveInt(environment, "LLM_CONTEXT_LIMIT_TOKENS");
        int inputLimit = positiveInt(environment, "LLM_INPUT_LIMIT_TOKENS");
        int maxOutput = positiveInt(environment, "LLM_MAX_OUTPUT_TOKENS");
        var limits = new RagPipeline.ModelLimits(contextLimit, inputLimit, maxOutput);
        PlanSettings defaults = PlanSettings.defaultsFor(limits);
        PlanSettings plan = new PlanSettings(
                boundedInt(environment, "QA_PLAN_MAX_SUBQUERIES", defaults.maxSubqueries(),
                        PlanSettings.MAX_SUBQUERIES_LIMIT),
                boundedInt(environment, "QA_PLAN_MAX_INPUT_TOKENS", defaults.maxInputTokens(),
                        inputLimit),
                boundedInt(environment, "QA_PLAN_MAX_OUTPUT_TOKENS", defaults.maxOutputTokens(),
                        maxOutput),
                boundedLong(environment, "QA_PLAN_TIMEOUT_MS", defaults.timeoutMillis(),
                        PlanSettings.MAX_TIMEOUT_MILLIS));
        RetrievalOptions retrieval = new RetrievalOptions(
                threshold(environment, rerankerModel),
                booleanValue(environment, "QA_HISTORY_VECTOR_ENHANCEMENT_ENABLED", false),
                ratio(environment, "QA_HISTORY_VECTOR_WEIGHT", 0.0));
        String pricingVersion = environment.getProperty("APP_LLM_QUOTA_PRICING_VERSION");
        return new QaGenerationBridgeSettings(generationModel, rerankerModel, limits,
                RagPipeline.Budget.defaults(), pricingVersion, imageBound(environment), retrieval, plan,
                thinkingLimits(environment, limits).inputLimitTokens());
    }

    public Utf8UpperBoundTokenCounter tokenCounter() {
        return new Utf8UpperBoundTokenCounter(imageTokenUpperBound);
    }

    private static Double threshold(Environment environment, String model) {
        String key = "QA_RERANK_MIN_SCORE";
        String raw = environment.getProperty(key);
        if (raw == null) {
            return "qwen3.7-text-rerank".equals(model) ? 0.60 : null;
        }
        return raw.isBlank() ? null : ratio(environment, key, null);
    }

    private static double ratio(Environment environment, String key, double fallback) {
        Double value = ratio(environment, key, (Double) fallback);
        return value == null ? fallback : value;
    }

    private static Double ratio(Environment environment, String key, Double fallback) {
        String raw = environment.getProperty(key);
        if (raw == null || raw.isBlank()) {
            return fallback;
        }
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

    private static boolean booleanValue(Environment environment, String key, boolean fallback) {
        String raw = environment.getProperty(key);
        if (raw == null || raw.isBlank()) {
            return fallback;
        }
        if ("true".equalsIgnoreCase(raw.trim())) {
            return true;
        }
        if ("false".equalsIgnoreCase(raw.trim())) {
            return false;
        }
        throw new IllegalArgumentException(key + " must be true or false");
    }

    private static int boundedInt(Environment environment, String key, int fallback, int max) {
        long value = boundedLong(environment, key, fallback, max);
        if (value > Integer.MAX_VALUE) {
            throw new IllegalArgumentException(key + " is too large");
        }
        return (int) value;
    }

    private static long boundedLong(Environment environment, String key, long fallback, long max) {
        String raw = environment.getProperty(key);
        long value = fallback;
        if (raw != null && !raw.isBlank()) {
            try {
                value = Long.parseLong(raw.trim());
            } catch (NumberFormatException failure) {
                throw new IllegalArgumentException(key + " must be an integer", failure);
            }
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
