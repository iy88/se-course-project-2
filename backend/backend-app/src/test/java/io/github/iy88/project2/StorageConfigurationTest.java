package io.github.iy88.project2;

import static org.assertj.core.api.Assertions.assertThatThrownBy;

import java.util.Map;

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
}
