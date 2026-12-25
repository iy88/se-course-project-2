package io.github.iy88.project2.runtime;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;
import org.springframework.mock.env.MockEnvironment;

class DatabasePoolSettingsTest {

    @ParameterizedTest
    @ValueSource(strings = {"0", "-1", "3", "4", "2147483647", "bad"})
    void apiRejectsInvalidReadBudgetsAgainstTheEffectivePoolOnly(String value) {
        var env = new MockEnvironment().withProperty("APP_ROLE", "api")
                .withProperty("DATABASE_POOL_MAX_SIZE", "16")
                .withProperty("API_DATABASE_POOL_MAX_SIZE", "4")
                .withProperty("QA_SSE_MAX_CONCURRENT_READS", value);
        assertThatThrownBy(() -> DatabasePoolSettings.from(env))
                .isInstanceOf(IllegalArgumentException.class)
                .hasMessageContaining("QA_SSE_MAX_CONCURRENT_READS");
        env.setProperty("APP_ROLE", "worker");
        assertThat(DatabasePoolSettings.from(env).maxSize()).isEqualTo(16);
    }

    @Test
    void apiAllowsTheBoundaryAndValidatesTheDefaultBudgetAgainstSharedPool() {
        var env = new MockEnvironment().withProperty("DATABASE_POOL_MAX_SIZE", "3");
        assertThatThrownBy(() -> DatabasePoolSettings.from(env))
                .hasMessageContaining("QA_SSE_MAX_CONCURRENT_READS");
        env.setProperty("QA_SSE_MAX_CONCURRENT_READS", "1");
        assertThat(DatabasePoolSettings.from(env).maxSize()).isEqualTo(3);
        assertThat(DatabasePoolSettings.sseConcurrentReads(env)).isOne();
    }

    @Test
    void usesDocumentedDefaults() {
        var settings = DatabasePoolSettings.from(new MockEnvironment());
        assertThat(settings.maxSize()).isEqualTo(16);
        assertThat(settings.minIdle()).isEqualTo(DatabasePoolSettings.DEFAULT_MIN_IDLE);
        assertThat(settings.connectionTimeoutMs())
                .isEqualTo(DatabasePoolSettings.DEFAULT_CONNECTION_TIMEOUT_MS);
        assertThat(settings.maxLifetimeMs()).isEqualTo(DatabasePoolSettings.DEFAULT_MAX_LIFETIME_MS);
        assertThat(settings.leakDetectionThresholdMs())
                .isEqualTo(DatabasePoolSettings.DEFAULT_LEAK_DETECTION_THRESHOLD_MS);
    }

    @Test
    void roleOverridesTakePrecedenceOverSharedLimitsAndPresets() {
        var environment = new MockEnvironment().withProperty("APP_ROLE", "worker");
        assertThat(DatabasePoolSettings.from(environment).maxSize()).isEqualTo(22);
        environment.setProperty("APP_ROLE", "scheduler");
        assertThat(DatabasePoolSettings.from(environment).maxSize()).isEqualTo(8);
        environment.setProperty("DATABASE_POOL_MAX_SIZE", "12");
        assertThat(DatabasePoolSettings.from(environment).maxSize()).isEqualTo(12);
        environment.setProperty("SCHEDULER_DATABASE_POOL_MAX_SIZE", "10");
        assertThat(DatabasePoolSettings.from(environment).maxSize()).isEqualTo(10);
    }

    @Test
    void schedulerReservesCapacityForTheLockAndListener() {
        var environment = new MockEnvironment().withProperty("APP_ROLE", "scheduler")
                .withProperty("SCHEDULER_DATABASE_POOL_MAX_SIZE", "8");
        assertThat(DatabasePoolSettings.from(environment).maxSize()).isEqualTo(8);
        environment.setProperty("SCHEDULER_DATABASE_POOL_MAX_SIZE", "3");
        assertThatThrownBy(() -> DatabasePoolSettings.from(environment))
                .isInstanceOf(IllegalArgumentException.class);
    }

    @Test
    void readsExplicitPoolLimits() {
        var environment = new MockEnvironment()
                .withProperty(DatabasePoolSettings.MAX_SIZE_KEY, "12")
                .withProperty(DatabasePoolSettings.MIN_IDLE_KEY, "3")
                .withProperty(DatabasePoolSettings.CONNECTION_TIMEOUT_MS_KEY, "4000")
                .withProperty(DatabasePoolSettings.MAX_LIFETIME_MS_KEY, "600000")
                .withProperty(DatabasePoolSettings.LEAK_DETECTION_THRESHOLD_MS_KEY, "0");
        var settings = DatabasePoolSettings.from(environment);
        assertThat(settings).isEqualTo(new DatabasePoolSettings(12, 3, 4000L, 600000L, 0L));
    }

    @ParameterizedTest
    @ValueSource(strings = {DatabasePoolSettings.MAX_SIZE_KEY, DatabasePoolSettings.MIN_IDLE_KEY,
        DatabasePoolSettings.CONNECTION_TIMEOUT_MS_KEY, DatabasePoolSettings.MAX_LIFETIME_MS_KEY,
        DatabasePoolSettings.LEAK_DETECTION_THRESHOLD_MS_KEY})
    void rejectsNonNumericValues(String key) {
        var environment = new MockEnvironment().withProperty(key, "not-a-number");
        assertThatThrownBy(() -> DatabasePoolSettings.from(environment))
                .hasMessageContaining(key);
    }

    @Test
    void rejectsUnsafePoolCombinations() {
        var environment = new MockEnvironment();
        assertThatThrownBy(() -> DatabasePoolSettings.from(
                environment.withProperty(DatabasePoolSettings.MAX_SIZE_KEY, "0")))
                .hasMessageContaining(DatabasePoolSettings.MAX_SIZE_KEY);
        assertThatThrownBy(() -> new DatabasePoolSettings(4, 5, 1000L, 30000L, 0L))
                .hasMessageContaining(DatabasePoolSettings.MIN_IDLE_KEY);
        assertThatThrownBy(() -> new DatabasePoolSettings(4, 0, 249L, 30000L, 0L))
                .hasMessageContaining(DatabasePoolSettings.CONNECTION_TIMEOUT_MS_KEY);
        assertThatThrownBy(() -> new DatabasePoolSettings(4, 0, 1000L, 29_999L, 0L))
                .hasMessageContaining(DatabasePoolSettings.MAX_LIFETIME_MS_KEY);
        assertThatThrownBy(() -> new DatabasePoolSettings(4, 0, 1000L, 30000L, -1L))
                .hasMessageContaining(DatabasePoolSettings.LEAK_DETECTION_THRESHOLD_MS_KEY);
        assertThatThrownBy(() -> DatabasePoolSettings.from(
                environment.withProperty(DatabasePoolSettings.MAX_SIZE_KEY, "")))
                .hasMessageContaining(DatabasePoolSettings.MAX_SIZE_KEY);
    }
}
