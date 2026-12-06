package io.github.iy88.project2;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.mockStatic;
import static org.mockito.Mockito.when;


import java.util.Map;

import javax.sql.DataSource;

import io.github.iy88.project2.postgresql.VectorFixtureStore;
import io.github.iy88.project2.redis.RedisStringCache;
import io.lettuce.core.RedisClient;
import io.lettuce.core.api.StatefulRedisConnection;
import org.junit.jupiter.api.Test;
import org.springframework.boot.test.context.runner.ApplicationContextRunner;
import org.springframework.core.env.SystemEnvironmentPropertySource;

class StorageConfigurationTest {

    private final ApplicationContextRunner runner = new ApplicationContextRunner()
            .withUserConfiguration(StorageConfiguration.class);

    @Test
    void leavesBothAdaptersDisabledWithoutUrls() {
        withEnvironment(Map.of()).run(context -> {
            assertThat(context).hasNotFailed();
            assertThat(context).doesNotHaveBean(VectorFixtureStore.class).doesNotHaveBean(RedisStringCache.class);
        });
    }

    @Test
    void treatsEmptyAndWhitespaceUrlsAsUnconfigured() {
        withEnvironment(Map.of("DATABASE_URL", "", "REDIS_URL", "  ")).run(context -> {
            assertThat(context).hasNotFailed();
            assertThat(context).doesNotHaveBean(VectorFixtureStore.class).doesNotHaveBean(RedisStringCache.class);
        });
    }

    @Test
    void enablesPostgresqlWithoutRedis() {
        withEnvironment(Map.of("DATABASE_URL", "jdbc:postgresql://127.0.0.1/project2_test", "REDIS_URL", ""))
                .withPropertyValues("project2.database.username=project2")
                .run(context -> assertThat(context).hasSingleBean(VectorFixtureStore.class)
                        .hasSingleBean(DataSource.class).doesNotHaveBean(RedisStringCache.class));
    }

    @Test
    @SuppressWarnings("unchecked")
    void enablesRedisWithoutPostgresql() {
        String url = "redis://127.0.0.1:6379";
        var client = mock(RedisClient.class);
        StatefulRedisConnection<String, String> connection = mock(StatefulRedisConnection.class);
        when(client.connect()).thenReturn(connection);

        try (var factory = mockStatic(RedisClient.class)) {
            factory.when(() -> RedisClient.create(url)).thenReturn(client);
            withEnvironment(Map.of("REDIS_URL", url, "DATABASE_URL", " "))
                    .withPropertyValues("project2.redis.namespace=project2")
                    .run(context -> assertThat(context).hasSingleBean(RedisStringCache.class)
                            .doesNotHaveBean(VectorFixtureStore.class).doesNotHaveBean(DataSource.class));
        }
    }

    private ApplicationContextRunner withEnvironment(Map<String, Object> variables) {
        return runner.withInitializer(context -> context.getEnvironment().getPropertySources()
                .replace("systemEnvironment", new SystemEnvironmentPropertySource("systemEnvironment", variables)));
    }
}
