package io.github.iy88.project2.qa.bridge;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import io.github.iy88.project2.qa.QaPorts;
import io.github.iy88.project2.qa.rag.RagPipeline;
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
                .withProperty("LLM_VERIFIED_IMAGE_TOKEN_BOUND", "1600")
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
                .isEqualTo(1600L);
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
}
