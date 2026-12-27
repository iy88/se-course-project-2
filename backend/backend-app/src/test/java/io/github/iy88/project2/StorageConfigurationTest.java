package io.github.iy88.project2;

import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.assertj.core.api.Assertions.assertThat;

import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyLong;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

import io.github.iy88.project2.runtime.RedisProjectionCache;
import io.lettuce.core.KeyValue;
import io.lettuce.core.RedisFuture;
import io.lettuce.core.api.StatefulRedisConnection;
import io.lettuce.core.api.async.RedisAsyncCommands;
import java.util.Arrays;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.atomic.AtomicInteger;
import org.springframework.transaction.support.TransactionSynchronizationManager;
import tools.jackson.databind.json.JsonMapper;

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
    void readThroughUsesOnlyMissingVersionsAndIgnoresBrokenOrMisplacedPayloads() {
        var redis = new CacheFixture();
        UUID first = UUID.randomUUID();
        UUID next = UUID.randomUUID();
        assertThat(redis.cache.list("outline", first, String.class, () -> List.of("A"))).containsExactly("A");
        var values = redis.cache.load("outline", List.of(first, next), String.class, missing -> {
            assertThat(missing).containsExactly(next);
            return Map.of(next, List.of("B"));
        });
        assertThat(values).containsEntry(first, List.of("A")).containsEntry(next, List.of("B"));
        assertThat(redis.reads.get()).isEqualTo(2);
        assertThat(redis.data).hasSize(2);
        String prefix = "test:{projection-v1}:outline:";
        redis.data.put(prefix + next, redis.data.get(prefix + first));
        redis.data.put(prefix + first, "malformed");
        assertThat(redis.cache.load("outline", List.of(first, next), String.class, missing -> {
            assertThat(missing).containsExactly(first, next);
            return values;
        })).isEqualTo(values);
        assertThat(redis.cache.list("outline", next, String.class, () -> {
            throw new AssertionError("A hit must skip the database loader");
        })).containsExactly("B");
    }

    @Test
    void cacheWritesWaitForCommitAndDatabaseErrorsAreNotRetriedOnRedisFailure() {
        var redis = new CacheFixture();
        UUID version = UUID.randomUUID();
        TransactionSynchronizationManager.initSynchronization();
        try {
            redis.cache.list("outline", version, String.class, () -> List.of("A"));
            assertThat(redis.data).isEmpty();
            TransactionSynchronizationManager.getSynchronizations().forEach(sync -> sync.afterCommit());
            assertThat(redis.data).hasSize(1);
        } finally {
            TransactionSynchronizationManager.clearSynchronization();
        }
        when(redis.connection.async()).thenThrow(new IllegalStateException("offline"));
        assertThat(redis.cache.list("outline", version, String.class, () -> List.of("fresh")))
                .containsExactly("fresh");
        AtomicInteger calls = new AtomicInteger();
        assertThatThrownBy(() -> redis.cache.list("outline", version, String.class, () -> {
            calls.incrementAndGet();
            throw new IllegalStateException("database failure");
        })).hasMessage("database failure");
        assertThat(calls.get()).isOne();
    }

    @SuppressWarnings("unchecked")
    private static final class CacheFixture {
        final Map<String, String> data = new HashMap<>();
        final AtomicInteger reads = new AtomicInteger();
        final StatefulRedisConnection<String, String> connection = mock(StatefulRedisConnection.class);
        final RedisProjectionCache cache = new RedisProjectionCache(connection, "test", JsonMapper.builder().build());

        CacheFixture() {
            RedisAsyncCommands<String, String> commands = mock(RedisAsyncCommands.class);
            when(connection.async()).thenReturn(commands);
            when(commands.mget(any(String[].class))).thenAnswer(call -> {
                reads.incrementAndGet();
                String[] keys = (String[]) call.getRawArguments()[0];
                return done(Arrays.stream(keys).map(key -> KeyValue.fromNullable(key, data.get(key))).toList());
            });
            when(commands.setex(anyString(), anyLong(), anyString())).thenAnswer(call -> {
                assertThat(call.getArgument(1, Long.class)).isPositive().isLessThanOrEqualTo(180L);
                data.put(call.getArgument(0), call.getArgument(2));
                return done("OK");
            });
        }

        private static <T> RedisFuture<T> done(T value) {
            RedisFuture<T> future = mock(RedisFuture.class);
            when(future.toCompletableFuture()).thenReturn(CompletableFuture.completedFuture(value));
            return future;
        }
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
