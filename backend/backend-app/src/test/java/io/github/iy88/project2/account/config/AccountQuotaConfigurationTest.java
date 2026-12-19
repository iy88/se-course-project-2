package io.github.iy88.project2.account.config;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.verifyNoInteractions;

import io.github.iy88.project2.account.quota.AccountQuotaService;
import io.github.iy88.project2.account.quota.QuotaPolicySettings;
import org.junit.jupiter.api.Test;
import org.mockito.ArgumentCaptor;
import org.springframework.boot.ApplicationRunner;
import org.springframework.mock.env.MockEnvironment;

class AccountQuotaConfigurationTest {
    private final AccountQuotaConfiguration configuration = new AccountQuotaConfiguration();

    @Test
    void bootstrapsFromTheExactCreditLimitKeysWithoutAnyRateVariable() throws Exception {
        AccountQuotaService service = mock(AccountQuotaService.class);
        MockEnvironment environment = new MockEnvironment()
                .withProperty("APP_LLM_QUOTA_SEVEN_DAY_LIMIT_CREDIT", "0.03")
                .withProperty("APP_LLM_QUOTA_FIVE_HOUR_LIMIT_CREDIT", "0.005")
                .withProperty("APP_LLM_QUOTA_PRICING_VERSION", "price-2026-12-05");

        configuration.llmQuotaPolicyBootstrap(service, environment).run(null);

        ArgumentCaptor<QuotaPolicySettings> captured = ArgumentCaptor.forClass(QuotaPolicySettings.class);
        verify(service).bootstrapPolicy(captured.capture());
        assertThat(captured.getValue().sevenDayCostLimit()).isEqualByComparingTo("0.030000");
        assertThat(captured.getValue().fiveHourCostLimit()).isEqualByComparingTo("0.005000");
        assertThat(captured.getValue().pricingVersion()).isEqualTo("price-2026-12-05");
        assertThat(captured.getValue().sevenDayCostLimit().scale()).isEqualTo(6);
        assertThat(captured.getValue().fiveHourCostLimit().scale()).isEqualTo(6);
    }

    @Test
    void defaultsToOneHundredFiftyWeeklyCreditsAndThirtyFiveHourCredits() throws Exception {
        AccountQuotaService service = mock(AccountQuotaService.class);
        MockEnvironment environment = new MockEnvironment()
                .withProperty("APP_LLM_QUOTA_PRICING_VERSION", "price-2026-12-05");

        configuration.llmQuotaPolicyBootstrap(service, environment).run(null);

        ArgumentCaptor<QuotaPolicySettings> captured = ArgumentCaptor.forClass(QuotaPolicySettings.class);
        verify(service).bootstrapPolicy(captured.capture());
        assertThat(captured.getValue().sevenDayCostLimit()).isEqualByComparingTo("150");
        assertThat(captured.getValue().fiveHourCostLimit()).isEqualByComparingTo("30");
    }

    @Test
    void doesNothingWhenNoCurrentQuotaKeyIsConfigured() throws Exception {
        AccountQuotaService service = mock(AccountQuotaService.class);
        MockEnvironment environment = new MockEnvironment()
                .withProperty("UNRELATED_QUOTA_SETTING", "1");

        ApplicationRunner runner = configuration.llmQuotaPolicyBootstrap(service, environment);
        runner.run(null);

        verifyNoInteractions(service);
    }

    @Test
    void rejectsMissingOrInvalidCreditLimitsAndPricingVersion() {
        AccountQuotaService service = mock(AccountQuotaService.class);
        MockEnvironment missingPricing = new MockEnvironment()
                .withProperty("APP_LLM_QUOTA_SEVEN_DAY_LIMIT_CREDIT", "0.03")
                .withProperty("APP_LLM_QUOTA_FIVE_HOUR_LIMIT_CREDIT", "0.005");
        assertThatThrownBy(() -> configuration.llmQuotaPolicyBootstrap(service, missingPricing).run(null))
                .isInstanceOf(IllegalArgumentException.class)
                .hasMessageContaining("APP_LLM_QUOTA_PRICING_VERSION");

        MockEnvironment zeroLimit = new MockEnvironment()
                .withProperty("APP_LLM_QUOTA_SEVEN_DAY_LIMIT_CREDIT", "0")
                .withProperty("APP_LLM_QUOTA_FIVE_HOUR_LIMIT_CREDIT", "0.005")
                .withProperty("APP_LLM_QUOTA_PRICING_VERSION", "price-v1");
        assertThatThrownBy(() -> configuration.llmQuotaPolicyBootstrap(service, zeroLimit).run(null))
                .isInstanceOf(IllegalArgumentException.class);
    }
}
