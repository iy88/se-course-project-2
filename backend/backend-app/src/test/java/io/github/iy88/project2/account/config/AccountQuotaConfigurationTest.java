package io.github.iy88.project2.account.config;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.verify;

import io.github.iy88.project2.account.quota.AccountQuotaService;
import io.github.iy88.project2.account.quota.QuotaPolicySettings;
import io.github.iy88.project2.contracts.course.ModelBudgetPort;
import io.github.iy88.project2.contracts.course.ModelUsagePort;
import java.util.UUID;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;
import org.mockito.ArgumentCaptor;
import org.springframework.mock.env.MockEnvironment;

class AccountQuotaConfigurationTest {
    private final AccountQuotaConfiguration configuration = new AccountQuotaConfiguration();

    @Test
    void bootstrapsTheConfiguredWindowLimitsAndVersion() throws Exception {
        AccountQuotaService service = mock(AccountQuotaService.class);
        MockEnvironment environment = new MockEnvironment()
                .withProperty("APP_LLM_QUOTA_SEVEN_DAY_LIMIT_CREDIT", "0.03")
                .withProperty("APP_LLM_QUOTA_FIVE_HOUR_LIMIT_CREDIT", "0.005")
                .withProperty("APP_LLM_QUOTA_PRICING_VERSION", "price-2026-12-05");

        configuration.llmQuotaPolicyBootstrap(service, configuration.quotaPolicySettings(environment)).run(null);

        ArgumentCaptor<QuotaPolicySettings> captured = ArgumentCaptor.forClass(QuotaPolicySettings.class);
        verify(service).bootstrapPolicy(captured.capture());
        assertThat(captured.getValue().sevenDayCostLimit()).isEqualByComparingTo("0.030000");
        assertThat(captured.getValue().fiveHourCostLimit()).isEqualByComparingTo("0.005000");
        assertThat(captured.getValue().pricingVersion()).isEqualTo("price-2026-12-05");
        assertThat(captured.getValue().sevenDayCostLimit().scale()).isEqualTo(6);
        assertThat(captured.getValue().fiveHourCostLimit().scale()).isEqualTo(6);
    }

    @ParameterizedTest
    @ValueSource(strings = {"APP_LLM_QUOTA_SEVEN_DAY_LIMIT_CREDIT", "APP_LLM_QUOTA_FIVE_HOUR_LIMIT_CREDIT",
        "APP_LLM_QUOTA_PRICING_VERSION"})
    void requiresEveryPolicySettingBeforeBootstrap(String key) {
        var env = new MockEnvironment()
                .withProperty("APP_LLM_QUOTA_SEVEN_DAY_LIMIT_CREDIT", "20")
                .withProperty("APP_LLM_QUOTA_FIVE_HOUR_LIMIT_CREDIT", "10")
                .withProperty("APP_LLM_QUOTA_PRICING_VERSION", "v1");
        assertThatThrownBy(() -> configuration.quotaPolicySettings(new MockEnvironment()))
                .isInstanceOf(IllegalArgumentException.class);
        env.setProperty(key, " ");
        assertThatThrownBy(() -> configuration.quotaPolicySettings(env)).hasMessageContaining(key);
        if (key.endsWith("_CREDIT")) {
            env.setProperty(key, "0");
            assertThatThrownBy(() -> configuration.quotaPolicySettings(env))
                    .isInstanceOf(IllegalArgumentException.class);
        }
    }

    @ParameterizedTest
    @ValueSource(strings = {"DASHSCOPE_GENERAL_MODEL", "DASHSCOPE_RERANKER_MODEL", "DASHSCOPE_EMBEDDING_MODEL",
        "APP_LLM_QUOTA_EMBEDDING_INPUT_CREDITS_PER_MILLION_TOKENS",
        "APP_LLM_QUOTA_RERANKER_INPUT_CREDITS_PER_MILLION_TOKENS",
        "APP_LLM_QUOTA_GENERAL_INPUT_CREDITS_PER_MILLION_TOKENS",
        "APP_LLM_QUOTA_GENERAL_OUTPUT_CREDITS_PER_MILLION_TOKENS",
        "APP_LLM_QUOTA_GENERAL_CACHE_HIT_CREDITS_PER_MILLION_TOKENS"})
    void requiresAnExplicitPriceForEveryModelAndTokenClass(String key) {
        var env = prices().withProperty(key, " ");
        assertThatThrownBy(() -> AccountQuotaConfiguration.configuredRates(env)).hasMessageContaining(key);
        if (key.endsWith("_TOKENS")) {
            env.setProperty(key, "-0.25");
            assertThatThrownBy(() -> AccountQuotaConfiguration.configuredRates(env))
                    .isInstanceOf(IllegalArgumentException.class);
        }
    }

    @Test
    void resolvesOnlyTheConfiguredProviderAndOperation() {
        var rates = AccountQuotaConfiguration.configuredRates(prices());
        var general = rates.apply(call("dashscope", "general", ModelUsagePort.Operation.GENERATION));
        assertThat(general.input()).isEqualByComparingTo("100");
        assertThat(general.output()).isEqualByComparingTo("337.5");
        assertThat(general.cacheHit()).isEqualByComparingTo("12.5");
        assertThat(rates.apply(call("dashscope", "rank", ModelUsagePort.Operation.RERANK)).input())
                .isEqualByComparingTo("62.5");
        assertThat(rates.apply(call("dashscope", "embed", ModelUsagePort.Operation.EMBEDDING)).input())
                .isEqualByComparingTo("15.625");
        assertThatThrownBy(() -> rates.apply(call("other", "general", ModelUsagePort.Operation.GENERATION)))
                .isInstanceOf(IllegalArgumentException.class);
        assertThatThrownBy(() -> rates.apply(call("dashscope", "general", ModelUsagePort.Operation.RERANK)))
                .isInstanceOf(IllegalArgumentException.class);
    }

    private static ModelBudgetPort.AuthorizationRequest call(String provider, String model,
            ModelUsagePort.Operation operation) {
        return new ModelBudgetPort.AuthorizationRequest(UUID.randomUUID(), ModelBudgetPort.Actor.system(),
                provider, model, operation, ModelUsagePort.Purpose.SEARCH_QUERY, "v1", 15, null,
                null, null, null, null);
    }

    private static MockEnvironment prices() {
        return new MockEnvironment()
                .withProperty("DASHSCOPE_GENERAL_MODEL", "general")
                .withProperty("DASHSCOPE_RERANKER_MODEL", "rank")
                .withProperty("DASHSCOPE_EMBEDDING_MODEL", "embed")
                .withProperty("APP_LLM_QUOTA_EMBEDDING_INPUT_CREDITS_PER_MILLION_TOKENS", "15.625")
                .withProperty("APP_LLM_QUOTA_RERANKER_INPUT_CREDITS_PER_MILLION_TOKENS", "62.5")
                .withProperty("APP_LLM_QUOTA_GENERAL_INPUT_CREDITS_PER_MILLION_TOKENS", "100")
                .withProperty("APP_LLM_QUOTA_GENERAL_OUTPUT_CREDITS_PER_MILLION_TOKENS", "337.5")
                .withProperty("APP_LLM_QUOTA_GENERAL_CACHE_HIT_CREDITS_PER_MILLION_TOKENS", "12.5");
    }
}
