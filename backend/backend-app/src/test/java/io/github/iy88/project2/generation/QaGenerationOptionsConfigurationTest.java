package io.github.iy88.project2.generation;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.Mockito.mock;

import io.github.iy88.project2.qa.QaGenerationOptions;
import io.github.iy88.project2.qa.QaPorts;
import io.github.iy88.project2.qa.generation.QaGenerationRepository;
import org.junit.jupiter.api.Test;
import org.springframework.mock.env.MockEnvironment;

class QaGenerationOptionsConfigurationTest {
    private final QaGenerationOptionsConfiguration configuration =
            new QaGenerationOptionsConfiguration();

    private MockEnvironment configured() {
        return new MockEnvironment()
                .withProperty("DASHSCOPE_GENERAL_MODEL", "qwen3.8-flash")
                .withProperty("DASHSCOPE_RERANKER_MODEL", "rerank-test")
                .withProperty("LLM_CONTEXT_LIMIT_TOKENS", "32000")
                .withProperty("LLM_INPUT_LIMIT_TOKENS", "24000")
                .withProperty("LLM_MAX_OUTPUT_TOKENS", "4000")
                .withProperty("LLM_VERIFIED_IMAGE_TOKEN_BOUND", "2562")
                .withProperty("APP_LLM_QUOTA_PRICING_VERSION", "price-test")
                .withProperty("LLM_THINKING_INPUT_LIMIT_TOKENS", "24000")
                .withProperty("QA_PLAN_MAX_SUBQUERIES", "4")
                .withProperty("QA_PLAN_MAX_INPUT_TOKENS", "2048")
                .withProperty("QA_PLAN_MAX_OUTPUT_TOKENS", "256")
                .withProperty("QA_PLAN_TIMEOUT_MS", "15000")
                .withProperty("QA_RERANK_MIN_SCORE", "0.60")
                .withProperty("QA_HISTORY_VECTOR_ENHANCEMENT_ENABLED", "false")
                .withProperty("QA_HISTORY_VECTOR_WEIGHT", "0.0");
    }

    @Test
    void verifiedDashScopeModelExposesThinkingLevelsAndAllowsRewrite() {
        var policy = configuration.qaGenerationOptionsPolicy(configured());

        assertThat(policy.version()).startsWith("qa-generation-options-v2:qwen3.8-flash:");
        assertThat(policy.queryRewriteSupported()).isTrue();
        assertThat(policy.supportedThinkingLevels())
                .containsExactlyInAnyOrder(QaGenerationOptions.ThinkingLevel.values());
        assertThat(policy.supportedThinkingLevelNames()).containsExactly("OFF", "LOW", "MEDIUM", "HIGH");
    }

    @Test
    void requiresModelSettingsBeforeIssuingAVersionedPolicy() {
        assertThatThrownBy(() -> configuration.qaGenerationOptionsPolicy(new MockEnvironment()))
                .hasMessageContaining("DASHSCOPE_GENERAL_MODEL");
        assertThatThrownBy(() -> configuration.qaGenerationOptionsPolicy(configured()
                .withProperty("LLM_THINKING_INPUT_LIMIT_TOKENS", "")))
                .hasMessageContaining("LLM_THINKING_INPUT_LIMIT_TOKENS");
    }

    @Test
    void readerBeanPublishesCapabilitiesForTheConfiguredPolicy() {
        QaGenerationRepository repository = mock(QaGenerationRepository.class);
        QaGenerationOptions.Policy policy = QaGenerationOptions.Policy.dashScopeVerified();
        QaPorts.GenerationOptionsReader reader = configuration.qaGenerationOptionsReader(repository, policy);

        assertThat(reader.capabilities().queryRewriteEnabledSupported()).isTrue();
        assertThat(reader.capabilities().supportedThinkingLevels()).containsExactly("OFF", "LOW", "MEDIUM", "HIGH");
        assertThat(reader.capabilities().defaultThinkingLevel()).isEqualTo("MEDIUM");
        assertThat(reader.capabilities().optionsVersion()).isEqualTo("qa-generation-options-v2");
    }
}
