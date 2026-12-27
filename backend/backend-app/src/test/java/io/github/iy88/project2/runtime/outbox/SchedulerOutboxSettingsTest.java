package io.github.iy88.project2.runtime.outbox;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import org.junit.jupiter.api.Test;
import org.springframework.mock.env.MockEnvironment;

class SchedulerOutboxSettingsTest {
    @Test
    void readsAllConfiguredValuesIncludingAnExplicitZeroRecoveryInterval() {
        var environment = configured().withProperty("OUTBOX_RECOVERY_INTERVAL_MS", "0");
        var settings = SchedulerOutboxSettings.from(environment);
        assertThat(settings.publishBatchSize()).isEqualTo(7);
        assertThat(settings.publishConfirmTimeoutMs()).isEqualTo(1_500);
        assertThat(settings.recoveryIntervalMs()).isZero();
        assertThat(settings.periodicRecoveryEnabled()).isFalse();
        assertThat(settings.publishConfirmTimeout()).isEqualTo(java.time.Duration.ofMillis(1500));
        assertThat(SchedulerOutboxSettings.from(configured()).periodicRecoveryEnabled()).isTrue();
    }

    private static MockEnvironment configured() {
        return new MockEnvironment()
                .withProperty("OUTBOX_PUBLISH_BATCH_SIZE", "7")
                .withProperty("OUTBOX_PUBLISH_CONFIRM_TIMEOUT_MS", "1500")
                .withProperty("OUTBOX_RECOVERY_INTERVAL_MS", "3000");
    }

    @Test
    void rejectsAbsentAndBlankSettings() {
        assertThatThrownBy(() -> SchedulerOutboxSettings.from(new MockEnvironment()))
                .hasMessageContaining("OUTBOX_PUBLISH_BATCH_SIZE");
        for (String key : java.util.List.of("OUTBOX_PUBLISH_BATCH_SIZE", "OUTBOX_PUBLISH_CONFIRM_TIMEOUT_MS",
                "OUTBOX_RECOVERY_INTERVAL_MS")) {
            assertThatThrownBy(() -> SchedulerOutboxSettings.from(configured().withProperty(key, "  ")))
                    .isInstanceOf(IllegalArgumentException.class).hasMessageContaining(key);
        }
    }

    @Test
    void rejectsInvalidBoundsAndNonNumericValues() {
        assertThatThrownBy(() -> new SchedulerOutboxSettings(0, 3_000, 3_000))
                .isInstanceOf(IllegalArgumentException.class)
                .hasMessageContaining("OUTBOX_PUBLISH_BATCH_SIZE");
        assertThatThrownBy(() -> new SchedulerOutboxSettings(1_001, 3_000, 3_000))
                .isInstanceOf(IllegalArgumentException.class)
                .hasMessageContaining("OUTBOX_PUBLISH_BATCH_SIZE");
        assertThatThrownBy(() -> new SchedulerOutboxSettings(20, 60_001, 3_000))
                .isInstanceOf(IllegalArgumentException.class)
                .hasMessageContaining("OUTBOX_PUBLISH_CONFIRM_TIMEOUT_MS");
        assertThatThrownBy(() -> new SchedulerOutboxSettings(20, 3_000, -1))
                .isInstanceOf(IllegalArgumentException.class)
                .hasMessageContaining("OUTBOX_RECOVERY_INTERVAL_MS");
        assertThatThrownBy(() -> SchedulerOutboxSettings.from(
                configured().withProperty("OUTBOX_RECOVERY_INTERVAL_MS", "many")))
                .isInstanceOf(IllegalArgumentException.class)
                .hasMessageContaining("OUTBOX_RECOVERY_INTERVAL_MS");
    }
}
