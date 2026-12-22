package io.github.iy88.project2.generation;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.Mockito.mock;

import io.github.iy88.project2.qa.QaGenerationOptions;
import io.github.iy88.project2.qa.QaPorts;
import io.github.iy88.project2.qa.generation.QaGenerationRepository;
import org.junit.jupiter.api.Test;
import org.springframework.mock.env.MockEnvironment;

class QaGenerationOptionsConfigurationTest {
    private final QaGenerationOptionsConfiguration configuration =
            new QaGenerationOptionsConfiguration();

    @Test
    void verifiedDashScopeModelExposesMeasuredThinkingLevelsAndAllowsRewrite() {
        QaGenerationOptions.Policy policy = configuration.qaGenerationOptionsPolicy(
                new MockEnvironment().withProperty("DASHSCOPE_GENERAL_MODEL", "qwen3.8-flash"));

        assertThat(policy.version()).isEqualTo("qa-generation-options-v1");
        assertThat(policy.queryRewriteSupported()).isTrue();
        assertThat(policy.supportedThinkingLevels())
                .containsExactlyInAnyOrder(QaGenerationOptions.ThinkingLevel.values());
        assertThat(policy.supportedThinkingLevelNames()).containsExactly("OFF", "LOW", "MEDIUM", "HIGH");
    }

    @Test
    void unverifiedModelConfigurationDoesNotClaimExplicitThinkingLevels() {
        QaGenerationOptions.Policy missing = configuration.qaGenerationOptionsPolicy(new MockEnvironment());
        QaGenerationOptions.Policy other = configuration.qaGenerationOptionsPolicy(
                new MockEnvironment().withProperty("DASHSCOPE_GENERAL_MODEL", "other-model"));

        for (QaGenerationOptions.Policy policy : new QaGenerationOptions.Policy[] {missing, other}) {
            assertThat(policy.queryRewriteSupported()).isTrue();
            assertThat(policy.supportedThinkingLevels()).isEmpty();
            assertThat(policy.supportedThinkingLevelNames()).isEmpty();
        }
    }

    @Test
    void readerBeanPublishesCapabilitiesForTheConfiguredPolicy() {
        QaGenerationRepository repository = mock(QaGenerationRepository.class);
        QaGenerationOptions.Policy policy = QaGenerationOptions.Policy.dashScopeVerified();
        QaPorts.GenerationOptionsReader reader = configuration.qaGenerationOptionsReader(repository, policy);

        assertThat(reader.capabilities().queryRewriteEnabledSupported()).isTrue();
        assertThat(reader.capabilities().supportedThinkingLevels()).containsExactly("OFF", "LOW", "MEDIUM", "HIGH");
        assertThat(reader.capabilities().defaultThinkingLevel()).isEqualTo("PROVIDER_DEFAULT");
        assertThat(reader.capabilities().optionsVersion()).isEqualTo("qa-generation-options-v1");
    }
}
