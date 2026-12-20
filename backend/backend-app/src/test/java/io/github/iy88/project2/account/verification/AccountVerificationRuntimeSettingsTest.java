package io.github.iy88.project2.account.verification;

import org.springframework.mock.env.MockEnvironment;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import org.junit.jupiter.api.Test;
import io.github.iy88.project2.account.testsupport.RuntimeTestProperties;


class AccountVerificationRuntimeSettingsTest {
    @Test
    void readsConsumerAndCleanupTimingsFromTheEnvironment() {
        var environment = RuntimeTestProperties.environment()
                .withProperty("ACCOUNT_MQ_CONSUMER_CONCURRENCY", "3")
                .withProperty("ACCOUNT_MQ_CONSUMER_PREFETCH", "4")
                .withProperty("ACCOUNT_VERIFICATION_CLEANUP_INTERVAL_MS", "90000");

        var settings = AccountVerificationRuntimeSettings.from(environment);

        assertThat(settings.consumerConcurrency()).isEqualTo(3);
        assertThat(settings.consumerPrefetch()).isEqualTo(4);
        assertThat(settings.cleanupIntervalMs()).isEqualTo(90_000);
    }

    @Test
    void rejectsMissingAndBlankRuntimeProperties() {
        assertThatThrownBy(() -> AccountVerificationRuntimeSettings.from(
                new MockEnvironment()))
                .isInstanceOf(IllegalArgumentException.class).hasMessageContaining("ACCOUNT_MQ_CONSUMER_CONCURRENCY");
        assertThatThrownBy(() -> AccountVerificationRuntimeSettings.from(
                RuntimeTestProperties.environment().withProperty("ACCOUNT_MQ_CONSUMER_PREFETCH", "")))
                .isInstanceOf(IllegalArgumentException.class).hasMessageContaining("ACCOUNT_MQ_CONSUMER_PREFETCH");
    }

    @Test
    void rejectsInvalidTimingValues() {
        assertThatThrownBy(() -> AccountVerificationRuntimeSettings.from(RuntimeTestProperties.environment()
                .withProperty("ACCOUNT_MQ_CONSUMER_PREFETCH", "0")))
                .isInstanceOf(IllegalArgumentException.class)
                .hasMessageContaining("ACCOUNT_MQ_CONSUMER_PREFETCH");
        assertThatThrownBy(() -> AccountVerificationRuntimeSettings.from(RuntimeTestProperties.environment()
                .withProperty("ACCOUNT_MQ_CONSUMER_CONCURRENCY", "not-a-number")))
                .isInstanceOf(IllegalArgumentException.class)
                .hasMessageContaining("ACCOUNT_MQ_CONSUMER_CONCURRENCY");
        assertThatThrownBy(() -> AccountVerificationRuntimeSettings.from(RuntimeTestProperties.environment()
                .withProperty("ACCOUNT_VERIFICATION_CLEANUP_INTERVAL_MS", "3600001")))
                .isInstanceOf(IllegalArgumentException.class)
                .hasMessageContaining("ACCOUNT_VERIFICATION_CLEANUP_INTERVAL_MS");
    }
}
