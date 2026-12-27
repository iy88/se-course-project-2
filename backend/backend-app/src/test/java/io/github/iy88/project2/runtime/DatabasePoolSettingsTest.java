package io.github.iy88.project2.runtime;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;
import org.springframework.mock.env.MockEnvironment;

class DatabasePoolSettingsTest {

    private static MockEnvironment environment() {
        return new MockEnvironment().withProperty("APP_ROLE", "api")
                .withProperty("API_DATABASE_POOL_MAX_SIZE", "16")
                .withProperty("WORKER_DATABASE_POOL_MAX_SIZE", "22")
                .withProperty("SCHEDULER_DATABASE_POOL_MAX_SIZE", "8")
                .withProperty("DATABASE_POOL_MIN_IDLE", "2")
                .withProperty("DATABASE_POOL_CONNECTION_TIMEOUT_MS", "10000")
                .withProperty("DATABASE_POOL_MAX_LIFETIME_MS", "1800000")
                .withProperty("DATABASE_POOL_LEAK_DETECTION_THRESHOLD_MS", "0")
                .withProperty("QA_SSE_MAX_CONCURRENT_READS", "2");
    }

    @ParameterizedTest
    @ValueSource(strings = {"0", "-1", "3", "4", "2147483647", "bad"})
    void apiRejectsInvalidReadBudgetsAgainstTheEffectivePoolOnly(String value) {
        var env = environment().withProperty("API_DATABASE_POOL_MAX_SIZE", "4")
                .withProperty("QA_SSE_MAX_CONCURRENT_READS", value);
        assertThatThrownBy(() -> DatabasePoolSettings.from(env))
                .isInstanceOf(IllegalArgumentException.class)
                .hasMessageContaining("QA_SSE_MAX_CONCURRENT_READS");
        env.setProperty("APP_ROLE", "worker");
        assertThat(DatabasePoolSettings.from(env).maxSize()).isEqualTo(22);
    }

    @Test
    void apiRequiresReservedConnectionsAndAllowsTheBoundary() {
        var env = environment().withProperty("API_DATABASE_POOL_MAX_SIZE", "3");
        assertThatThrownBy(() -> DatabasePoolSettings.from(env))
                .hasMessageContaining("QA_SSE_MAX_CONCURRENT_READS");
        env.setProperty("QA_SSE_MAX_CONCURRENT_READS", "1");
        assertThat(DatabasePoolSettings.from(env).maxSize()).isEqualTo(3);
        assertThat(DatabasePoolSettings.sseConcurrentReads(env)).isOne();
    }

    @Test
    void requiresRoleSpecificPoolAndExplicitStreamConcurrency() {
        assertThatThrownBy(() -> DatabasePoolSettings.from(new MockEnvironment())).hasMessageContaining("APP_ROLE");
        var env = new MockEnvironment().withProperty("APP_ROLE", "worker")
                .withProperty("DATABASE_POOL_MAX_SIZE", "12");
        assertThatThrownBy(() -> DatabasePoolSettings.from(env)).hasMessageContaining("WORKER_DATABASE_POOL_MAX_SIZE");
        assertThatThrownBy(() -> DatabasePoolSettings.sseConcurrentReads(env))
                .hasMessageContaining("QA_SSE_MAX_CONCURRENT_READS");
    }

    @Test
    void activeRoleSelectsItsOwnPool() {
        var env = environment();
        assertThat(DatabasePoolSettings.from(env).maxSize()).isEqualTo(16);
        env.setProperty("APP_ROLE", "worker");
        assertThat(DatabasePoolSettings.from(env).maxSize()).isEqualTo(22);
        env.setProperty("APP_ROLE", "scheduler");
        assertThat(DatabasePoolSettings.from(env).maxSize()).isEqualTo(8);
    }

    @Test
    void schedulerReservesCapacityForTheLockAndListener() {
        var environment = environment().withProperty("APP_ROLE", "scheduler")
                .withProperty("SCHEDULER_DATABASE_POOL_MAX_SIZE", "8");
        assertThat(DatabasePoolSettings.from(environment).maxSize()).isEqualTo(8);
        environment.setProperty("SCHEDULER_DATABASE_POOL_MAX_SIZE", "3");
        assertThatThrownBy(() -> DatabasePoolSettings.from(environment))
                .isInstanceOf(IllegalArgumentException.class);
    }

    @Test
    void readsExplicitPoolLimits() {
        var environment = environment()
                .withProperty("API_DATABASE_POOL_MAX_SIZE", "12")
                .withProperty(DatabasePoolSettings.MIN_IDLE_KEY, "3")
                .withProperty(DatabasePoolSettings.CONNECTION_TIMEOUT_MS_KEY, "4000")
                .withProperty(DatabasePoolSettings.MAX_LIFETIME_MS_KEY, "600000")
                .withProperty(DatabasePoolSettings.LEAK_DETECTION_THRESHOLD_MS_KEY, "0");
        var settings = DatabasePoolSettings.from(environment);
        assertThat(settings).isEqualTo(new DatabasePoolSettings(12, 3, 4000L, 600000L, 0L));
    }

    @ParameterizedTest
    @ValueSource(strings = {"API_DATABASE_POOL_MAX_SIZE", DatabasePoolSettings.MIN_IDLE_KEY,
        DatabasePoolSettings.CONNECTION_TIMEOUT_MS_KEY, DatabasePoolSettings.MAX_LIFETIME_MS_KEY,
        DatabasePoolSettings.LEAK_DETECTION_THRESHOLD_MS_KEY})
    void rejectsNonNumericValues(String key) {
        var environment = environment().withProperty(key, "not-a-number");
        assertThatThrownBy(() -> DatabasePoolSettings.from(environment))
                .hasMessageContaining(key);
    }

    @Test
    void rejectsUnsafePoolCombinations() {
        var environment = environment();
        assertThatThrownBy(() -> DatabasePoolSettings.from(
                environment.withProperty("API_DATABASE_POOL_MAX_SIZE", "0")))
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
                environment.withProperty("API_DATABASE_POOL_MAX_SIZE", "")))
                .hasMessageContaining(DatabasePoolSettings.MAX_SIZE_KEY);
    }
}
