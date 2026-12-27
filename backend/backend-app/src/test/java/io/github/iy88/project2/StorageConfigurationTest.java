package io.github.iy88.project2;

import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.assertj.core.api.Assertions.assertThat;

import java.util.Map;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;
import org.springframework.mock.env.MockEnvironment;

class StorageConfigurationTest {

    @ParameterizedTest
    @ValueSource(strings = {"DATABASE_URL", "DATABASE_USERNAME", "DATABASE_PASSWORD", "REDIS_URL",
        "REDIS_NAMESPACE"})
    void rejectsMissingStorageConfiguration(String key) {
        var settings = Map.of(
                "DATABASE_URL", "jdbc:postgresql://example.invalid/unused",
                "DATABASE_USERNAME", "unused",
                "DATABASE_PASSWORD", "placeholder",
                "REDIS_URL", "redis://example.invalid:6379",
                "REDIS_NAMESPACE", "project2:test");
        var environment = new MockEnvironment();
        settings.forEach((name, value) -> {
            if (!name.equals(key)) {
                environment.setProperty(name, value);
            }
        });

        assertThatThrownBy(() -> new StorageConfiguration(environment)).hasMessageContaining(key);
    }

    @Test
    void appliesConfiguredConnectionPoolLimits() {
        var environment = new MockEnvironment()
                .withProperty("DATABASE_URL", "jdbc:postgresql://example.invalid/unused")
                .withProperty("DATABASE_USERNAME", "unused")
                .withProperty("DATABASE_PASSWORD", "placeholder")
                .withProperty("REDIS_URL", "redis://example.invalid:6379")
                .withProperty("REDIS_NAMESPACE", "project2:test")
                .withProperty("APP_ROLE", "api")
                .withProperty("API_DATABASE_POOL_MAX_SIZE", "12")
                .withProperty("QA_SSE_MAX_CONCURRENT_READS", "2")
                .withProperty("DATABASE_POOL_MIN_IDLE", "3")
                .withProperty("DATABASE_POOL_CONNECTION_TIMEOUT_MS", "4000")
                .withProperty("DATABASE_POOL_MAX_LIFETIME_MS", "600000")
                .withProperty("DATABASE_POOL_LEAK_DETECTION_THRESHOLD_MS", "45000");

        var config = new StorageConfiguration(environment).hikariConfig();

        assertThat(config.getMaximumPoolSize()).isEqualTo(12);
        assertThat(config.getMinimumIdle()).isEqualTo(3);
        assertThat(config.getConnectionTimeout()).isEqualTo(4000L);
        assertThat(config.getMaxLifetime()).isEqualTo(600000L);
        assertThat(config.getLeakDetectionThreshold()).isEqualTo(45000L);
    }
}
