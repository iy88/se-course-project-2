package io.github.iy88.project2.account.verification;

import org.springframework.mock.env.MockEnvironment;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import java.time.Duration;
import org.junit.jupiter.api.Test;
import io.github.iy88.project2.account.testsupport.RuntimeTestProperties;


class AccountVerificationRuntimeSettingsTest {
    @Test
    void readsPublishAndCleanupTimingsFromTheEnvironment() {
        var environment = RuntimeTestProperties.environment()
                .withProperty("ACCOUNT_MQ_PUBLISH_CONFIRM_TIMEOUT_MS", "4500")
                .withProperty("ACCOUNT_MQ_PUBLISH_SCAN_INTERVAL_MS", "2500")
                .withProperty("ACCOUNT_VERIFICATION_CLEANUP_INTERVAL_MS", "90000");

        var settings = AccountVerificationRuntimeSettings.from(environment);

        assertThat(settings.publishConfirmTimeout()).isEqualTo(Duration.ofMillis(4_500));
        assertThat(settings.publishScanIntervalMs()).isEqualTo(2_500);
        assertThat(settings.cleanupIntervalMs()).isEqualTo(90_000);
    }

    @Test
    void rejectsMissingAndBlankRuntimeProperties() {
        assertThatThrownBy(() -> AccountVerificationRuntimeSettings.from(
                new MockEnvironment()))
                .isInstanceOf(IllegalArgumentException.class).hasMessageContaining("ACCOUNT_MQ_PUBLISH_BATCH");
        assertThatThrownBy(() -> AccountVerificationRuntimeSettings.from(
                RuntimeTestProperties.environment().withProperty("ACCOUNT_MQ_CONSUMER_PREFETCH", "")))
                .isInstanceOf(IllegalArgumentException.class).hasMessageContaining("ACCOUNT_MQ_CONSUMER_PREFETCH");
    }

    @Test
    void rejectsInvalidTimingValues() {
        assertThatThrownBy(() -> AccountVerificationRuntimeSettings.from(RuntimeTestProperties.environment()
                .withProperty("ACCOUNT_MQ_PUBLISH_CONFIRM_TIMEOUT_MS", "0")))
                .isInstanceOf(IllegalArgumentException.class)
                .hasMessageContaining("ACCOUNT_MQ_PUBLISH_CONFIRM_TIMEOUT_MS");
        assertThatThrownBy(() -> AccountVerificationRuntimeSettings.from(RuntimeTestProperties.environment()
                .withProperty("ACCOUNT_MQ_PUBLISH_SCAN_INTERVAL_MS", "not-a-number")))
                .isInstanceOf(IllegalArgumentException.class)
                .hasMessageContaining("ACCOUNT_MQ_PUBLISH_SCAN_INTERVAL_MS");
        assertThatThrownBy(() -> AccountVerificationRuntimeSettings.from(RuntimeTestProperties.environment()
                .withProperty("ACCOUNT_VERIFICATION_CLEANUP_INTERVAL_MS", "3600001")))
                .isInstanceOf(IllegalArgumentException.class)
                .hasMessageContaining("ACCOUNT_VERIFICATION_CLEANUP_INTERVAL_MS");
    }
}
