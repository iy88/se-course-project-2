package io.github.iy88.project2.qa.bridge;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import io.github.iy88.project2.qa.QaGenerationOptions;
import io.github.iy88.project2.qa.QaGenerationOptions.ThinkingLevel;
import io.github.iy88.project2.qa.QaPorts;
import io.github.iy88.project2.qa.rag.RagPipeline;
import java.util.EnumSet;
import org.junit.jupiter.api.Test;
import org.springframework.mock.env.MockEnvironment;

class QaGenerationBridgeSettingsTest {
    @Test
    void readsModelAndContextLimitConfiguration() {
        MockEnvironment environment = new MockEnvironment()
                .withProperty("DASHSCOPE_GENERAL_MODEL", "qwen3.8-flash")
                .withProperty("DASHSCOPE_RERANKER_MODEL", "qwen3.7-text-rerank")
                .withProperty("LLM_CONTEXT_LIMIT_TOKENS", "32000")
                .withProperty("LLM_INPUT_LIMIT_TOKENS", "24000")
                .withProperty("LLM_MAX_OUTPUT_TOKENS", "4000")
                .withProperty("LLM_VERIFIED_IMAGE_TOKEN_BOUND", "2562")
                .withProperty("APP_LLM_QUOTA_PRICING_VERSION", "price-v1");

        QaGenerationBridgeSettings settings = QaGenerationBridgeSettings.fromEnvironment(environment);

        assertThat(settings.generationModel()).isEqualTo("qwen3.8-flash");
        assertThat(settings.rerankerModel()).isEqualTo("qwen3.7-text-rerank");
        assertThat(settings.limits()).isEqualTo(new RagPipeline.ModelLimits(32000, 24000, 4000));
        assertThat(settings.budget()).isEqualTo(RagPipeline.Budget.defaults());
        assertThat(settings.pricingVersion()).isEqualTo("price-v1");
        assertThat(settings.tokenCounter().countText("abc").tokens()).isEqualTo(3);
        assertThat(settings.tokenCounter().countText("abc").kind()).isEqualTo(QaPorts.CountKind.UPPER_BOUND);
        assertThat(settings.tokenCounter().countImage("image/png", new byte[] {1}, "p1").tokens())
                .isEqualTo(2562L);
    }

    @Test
    void usesFrozenThinkingModeForTheInputLimitAndVersionsBothLimits() {
        var env = validEnvironment().withProperty("LLM_CONTEXT_LIMIT_TOKENS", "1000000")
                .withProperty("LLM_INPUT_LIMIT_TOKENS", "991808")
                .withProperty("LLM_THINKING_INPUT_LIMIT_TOKENS", "983616");
        var settings = QaGenerationBridgeSettings.fromEnvironment(env);
        var policy = QaGenerationOptions.Policy.dashScopeVerified();
        for (ThinkingLevel level : ThinkingLevel.values()) {
            var resolved = QaGenerationOptions.resolve(new QaGenerationOptions.Request(false, level), policy);
            int expected = level == ThinkingLevel.OFF ? 991808 : 983616;
            assertThat(settings.limitsFor(resolved).inputLimitTokens()).isEqualTo(expected);
        }
        assertThat(settings.limitsFor(QaGenerationOptions.resolve(null, policy)).inputLimitTokens())
                .isEqualTo(983616);
        env.setProperty("LLM_THINKING_INPUT_LIMIT_TOKENS", "983615");
        assertThat(QaGenerationBridgeSettings.fromEnvironment(env).optionsVersion())
                .isNotEqualTo(settings.optionsVersion());
        env.setProperty("LLM_THINKING_INPUT_LIMIT_TOKENS", "991809");
        assertThatThrownBy(() -> QaGenerationBridgeSettings.fromEnvironment(env))
                .hasMessageContaining("LLM_THINKING_INPUT_LIMIT_TOKENS");
    }

    @Test
    void restoresThePriorDevelopmentLimitsOnlyForAnExactLegacyProfile() {
        var env = validEnvironment().withProperty("LLM_CONTEXT_LIMIT_TOKENS", "1000000")
                .withProperty("LLM_INPUT_LIMIT_TOKENS", "991808")
                .withProperty("LLM_THINKING_INPUT_LIMIT_TOKENS", "983616")
                .withProperty("LLM_MAX_OUTPUT_TOKENS", "131072");
        var settings = QaGenerationBridgeSettings.fromEnvironment(env);
        String previous = "qa-generation-options-v1:qwen3.8-flash:prompt-1:"
                + "9fc2ed2871dc183485a04f8d2b0a22e4523e2ceed23f32cce277c1c670d6b38a";
        var snapshot = QaGenerationOptions.resolve(null,
                new QaGenerationOptions.Policy(previous, true, EnumSet.allOf(ThinkingLevel.class)));
        assertThat(settings.supportsOptions(snapshot)).isTrue();
        assertThat(settings.limitsFor(snapshot)).isEqualTo(new RagPipeline.ModelLimits(32768, 28672, 4096));
        env.setProperty("DASHSCOPE_RERANKER_MODEL", "other-reranker");
        assertThat(QaGenerationBridgeSettings.fromEnvironment(env).supportsOptions(snapshot)).isFalse();
    }

    @Test
    void resumesOnlyLegacyThinkingModesCompatibleWithTheCurrentProfile() {
        var settings = QaGenerationBridgeSettings.fromEnvironment(validEnvironment());
        // Captured from the v1 implementation with the fixture environment.
        String legacyVersion = "qa-generation-options-v1:qwen3.8-flash:prompt-1:"
                + "94ad5e49dea80d0135b9875531996cbbf81d27d5e81f21f70310443dcb31e72e";
        var legacy = new QaGenerationOptions.Policy(legacyVersion, true, EnumSet.allOf(ThinkingLevel.class));
        var current = new QaGenerationOptions.Policy(settings.optionsVersion(), true,
                EnumSet.allOf(ThinkingLevel.class));
        var legacyDefault = QaGenerationOptions.resolve(null, legacy);
        var legacyOff = QaGenerationOptions.resolve(new QaGenerationOptions.Request(false, ThinkingLevel.OFF),
                legacy);
        var currentDefault = QaGenerationOptions.resolve(null, current);

        assertThat(settings.optionsVersion()).startsWith("qa-generation-options-v2:qwen3.8-flash:");
        assertThat(settings.supportsOptions(legacyDefault)).isTrue();
        assertThat(settings.supportsOptions(legacyOff)).isTrue();
        assertThat(settings.supportsOptions(currentDefault)).isTrue();
        for (ThinkingLevel level : EnumSet.of(ThinkingLevel.LOW, ThinkingLevel.MEDIUM, ThinkingLevel.HIGH)) {
            var explicit = new QaGenerationOptions.Request(false, level);
            assertThat(settings.supportsOptions(QaGenerationOptions.resolve(explicit, legacy))).isFalse();
            assertThat(settings.supportsOptions(QaGenerationOptions.resolve(explicit, current))).isTrue();
        }

        var changed = QaGenerationBridgeSettings.fromEnvironment(
                validEnvironment().withProperty("LLM_MAX_OUTPUT_TOKENS", "2000"));
        assertThat(changed.supportsOptions(legacyDefault)).isFalse();
        assertThat(changed.supportsOptions(legacyOff)).isFalse();
        assertThat(changed.supportsOptions(currentDefault)).isFalse();
    }

    @Test
    void derivesTheBoundOnlyForTheVerifiedTransportAndRejectsUnsafeOverrides() {
        var env = new MockEnvironment().withProperty("DASHSCOPE_GENERAL_MODEL", "qwen3.8-flash");
        assertThat(QaGenerationBridgeSettings.imageBound(env)).isEqualTo(2562L);
        env.setProperty("LLM_VERIFIED_IMAGE_TOKEN_BOUND", "2561");
        assertThatThrownBy(() -> QaGenerationBridgeSettings.imageBound(env))
                .isInstanceOf(IllegalArgumentException.class);
        env.setProperty("DASHSCOPE_GENERAL_MODEL", "unknown-model");
        env.setProperty("LLM_VERIFIED_IMAGE_TOKEN_BOUND", "2562");
        assertThatThrownBy(() -> QaGenerationBridgeSettings.imageBound(env))
                .isInstanceOf(IllegalArgumentException.class);
        env.setProperty("LLM_VERIFIED_IMAGE_TOKEN_BOUND", "");
        assertThat(QaGenerationBridgeSettings.imageBound(env)).isEqualTo(Long.MAX_VALUE);
    }

    @Test
    void rejectsMissingOrInvalidConfiguration() {
        MockEnvironment missing = new MockEnvironment()
                .withProperty("DASHSCOPE_GENERAL_MODEL", "general")
                .withProperty("LLM_CONTEXT_LIMIT_TOKENS", "1000");
        assertThatThrownBy(() -> QaGenerationBridgeSettings.fromEnvironment(missing))
                .isInstanceOf(IllegalArgumentException.class)
                .hasMessageContaining("DASHSCOPE_RERANKER_MODEL");

        MockEnvironment invalid = new MockEnvironment()
                .withProperty("DASHSCOPE_GENERAL_MODEL", "general")
                .withProperty("DASHSCOPE_RERANKER_MODEL", "rerank")
                .withProperty("LLM_CONTEXT_LIMIT_TOKENS", "1000")
                .withProperty("LLM_INPUT_LIMIT_TOKENS", "0")
                .withProperty("LLM_MAX_OUTPUT_TOKENS", "100");
        assertThatThrownBy(() -> QaGenerationBridgeSettings.fromEnvironment(invalid))
                .isInstanceOf(IllegalArgumentException.class)
                .hasMessageContaining("LLM_INPUT_LIMIT_TOKENS");

        MockEnvironment tooLargeOutput = new MockEnvironment()
                .withProperty("DASHSCOPE_GENERAL_MODEL", "general")
                .withProperty("DASHSCOPE_RERANKER_MODEL", "rerank")
                .withProperty("LLM_CONTEXT_LIMIT_TOKENS", "1000")
                .withProperty("LLM_INPUT_LIMIT_TOKENS", "800")
                .withProperty("LLM_MAX_OUTPUT_TOKENS", "1200");
        assertThatThrownBy(() -> QaGenerationBridgeSettings.fromEnvironment(tooLargeOutput))
                .isInstanceOf(IllegalArgumentException.class);
    }

    @Test
    void retrievalAndPlanConfigurationDefaultsValidateRangesAndKeepLegacyUncalibrated() {
        MockEnvironment legacy = validEnvironment();
        QaGenerationBridgeSettings defaults = QaGenerationBridgeSettings.fromEnvironment(legacy);
        assertThat(defaults.retrievalOptions().rerankMinScore()).isEqualTo(0.60);
        assertThat(QaGenerationBridgeSettings.fromEnvironment(validEnvironment()
                .withProperty("DASHSCOPE_RERANKER_MODEL", "unvalidated"))
                .retrievalOptions().rerankMinScore()).isNull();
        assertThat(QaGenerationBridgeSettings.fromEnvironment(validEnvironment()
                .withProperty("QA_RERANK_MIN_SCORE", ""))
                .retrievalOptions().rerankMinScore()).isNull();
        assertThat(defaults.retrievalOptions().historyVectorEnhancementEnabled()).isFalse();
        assertThat(defaults.retrievalOptions().historyVectorWeight()).isZero();
        assertThat(defaults.planSettings().maxSubqueries()).isEqualTo(4);
        assertThat(defaults.planSettings().maxInputTokens()).isEqualTo(2048);
        assertThat(defaults.planSettings().maxOutputTokens()).isEqualTo(256);
        assertThat(defaults.planSettings().timeoutMillis()).isEqualTo(15_000L);

        MockEnvironment tuned = validEnvironment()
                .withProperty("QA_PLAN_MAX_SUBQUERIES", "6")
                .withProperty("QA_PLAN_MAX_INPUT_TOKENS", "1024")
                .withProperty("QA_PLAN_MAX_OUTPUT_TOKENS", "128")
                .withProperty("QA_PLAN_TIMEOUT_MS", "5000")
                .withProperty("QA_RERANK_MIN_SCORE", "0.65")
                .withProperty("QA_HISTORY_VECTOR_ENHANCEMENT_ENABLED", "true")
                .withProperty("QA_HISTORY_VECTOR_WEIGHT", "0.25");
        QaGenerationBridgeSettings parsed = QaGenerationBridgeSettings.fromEnvironment(tuned);
        assertThat(parsed.planSettings().maxSubqueries()).isEqualTo(6);
        assertThat(parsed.planSettings().maxInputTokens()).isEqualTo(1024);
        assertThat(parsed.planSettings().maxOutputTokens()).isEqualTo(128);
        assertThat(parsed.planSettings().timeoutMillis()).isEqualTo(5000L);
        assertThat(parsed.retrievalOptions().rerankMinScore()).isEqualTo(0.65);
        assertThat(parsed.retrievalOptions().historyVectorEnhancementEnabled()).isTrue();
        assertThat(parsed.retrievalOptions().historyVectorWeight()).isEqualTo(0.25);

        for (String[] invalid : new String[][] {{"QA_RERANK_MIN_SCORE", "1.1"},
                {"QA_RERANK_MIN_SCORE", "-0.1"}, {"QA_RERANK_MIN_SCORE", "nan"},
                {"QA_HISTORY_VECTOR_WEIGHT", "2"}, {"QA_PLAN_MAX_SUBQUERIES", "0"},
                {"QA_PLAN_MAX_OUTPUT_TOKENS", "4001"}, {"QA_PLAN_MAX_INPUT_TOKENS", "24001"},
                {"QA_PLAN_TIMEOUT_MS", "120001"},
                {"QA_HISTORY_VECTOR_ENHANCEMENT_ENABLED", "yes"}}) {
            MockEnvironment bad = validEnvironment().withProperty(invalid[0], invalid[1]);
            assertThatThrownBy(() -> QaGenerationBridgeSettings.fromEnvironment(bad))
                    .as(invalid[0] + "=" + invalid[1])
                    .isInstanceOf(IllegalArgumentException.class)
                    .hasMessageContaining(invalid[0]);
        }
        MockEnvironment blankThreshold = validEnvironment().withProperty("QA_RERANK_MIN_SCORE", " ");
        assertThat(QaGenerationBridgeSettings.fromEnvironment(blankThreshold).retrievalOptions()
                .rerankMinScore()).isNull();
        MockEnvironment conflict = validEnvironment()
                .withProperty("QA_PLAN_MAX_INPUT_TOKENS", "30000")
                .withProperty("QA_PLAN_MAX_OUTPUT_TOKENS", "4000");
        assertThatThrownBy(() -> QaGenerationBridgeSettings.fromEnvironment(conflict))
                .isInstanceOf(IllegalArgumentException.class);
    }

    private static MockEnvironment validEnvironment() {
        return new MockEnvironment()
                .withProperty("DASHSCOPE_GENERAL_MODEL", "qwen3.8-flash")
                .withProperty("DASHSCOPE_RERANKER_MODEL", "qwen3.7-text-rerank")
                .withProperty("LLM_CONTEXT_LIMIT_TOKENS", "32000")
                .withProperty("LLM_INPUT_LIMIT_TOKENS", "24000")
                .withProperty("LLM_MAX_OUTPUT_TOKENS", "4000")
                .withProperty("LLM_VERIFIED_IMAGE_TOKEN_BOUND", "2562")
                .withProperty("APP_LLM_QUOTA_PRICING_VERSION", "price-v1");
    }
}
