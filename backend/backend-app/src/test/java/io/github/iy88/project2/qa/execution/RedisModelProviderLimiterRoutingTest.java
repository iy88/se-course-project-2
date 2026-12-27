package io.github.iy88.project2.qa.execution;

import static org.assertj.core.api.Assertions.assertThat;

import io.github.iy88.project2.contracts.course.ModelUsagePort;
import io.github.iy88.project2.model.ModelProviderLimiter;
import io.lettuce.core.ScriptOutputType;
import io.lettuce.core.api.sync.RedisCommands;
import java.lang.reflect.Proxy;
import java.time.Instant;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;
import java.util.UUID;
import org.junit.jupiter.api.Test;

class RedisModelProviderLimiterRoutingTest {
    private static final Instant NOW = Instant.parse("2026-12-08T10:00:00Z");

    @Test
    void routesEachActualModelToOwnKeysAndSharesSameModelAcrossPurposes() {
        RecordingRedis redis = new RecordingRedis();
        RedisModelProviderLimiter first = limiter(redis);
        RedisModelProviderLimiter second = limiter(redis);

        var modelA = request("model-a", ModelUsagePort.Operation.GENERATION,
                ModelUsagePort.Purpose.QA_GENERATION);
        var sameModelOtherPurpose = request("model-a", ModelUsagePort.Operation.GENERATION,
                ModelUsagePort.Purpose.QA_TITLE);
        var modelB = request("model-b", ModelUsagePort.Operation.RERANK,
                ModelUsagePort.Purpose.QA_RERANK);

        var permitA = (ModelProviderLimiter.Permit) first.acquire(modelA);
        String[] keysA = redis.lastKeys();
        assertThat(first.acquire(sameModelOtherPurpose)).isInstanceOf(ModelProviderLimiter.Permit.class);
        assertThat(redis.lastKeys()).containsExactly(keysA);
        var permitB = (ModelProviderLimiter.Permit) second.acquire(modelB);
        String[] keysB = redis.lastKeys();
        assertThat(keysB).isNotEqualTo(keysA);
        assertThat(String.join("|", keysA)).contains("model-a");
        assertThat(String.join("|", keysB)).contains("model-b");
        assertThat(keysB).hasSize(3);

        assertThat(second.verify(permitA, NOW)).isTrue();
        assertThat(redis.lastKeys()).containsExactly(keysA[1], keysA[2], keysA[0]);
        assertThat(first.verify(permitB, NOW)).isTrue();
        assertThat(redis.lastKeys()).containsExactly(keysB[1], keysB[2], keysB[0]);
    }

    @Test
    void releaseOnIssuingInstanceUsesAcquiredModelKeysAndUnknownReleaseIsNoop() {
        RecordingRedis redis = new RecordingRedis();
        var limiter = limiter(redis);
        var modelA = request("model-a", ModelUsagePort.Operation.GENERATION,
                ModelUsagePort.Purpose.QA_GENERATION);
        var modelB = request("model-b", ModelUsagePort.Operation.RERANK,
                ModelUsagePort.Purpose.QA_RERANK);
        var permitA = (ModelProviderLimiter.Permit) limiter.acquire(modelA);
        String[] keysA = redis.lastKeys();
        limiter.acquire(modelB);
        redis.keys.clear();

        limiter.release(permitA);
        assertThat(redis.keys).hasSize(1);
        assertThat(redis.keys.getFirst()).containsExactly(keysA[1], keysA[2], keysA[0],
                keysA[0] + ":estimates");
        int afterRelease = redis.keys.size();
        limiter.release(ModelProviderLimiter.Permit.of(permitA.permitId(), "unknown", NOW,
                NOW.plusSeconds(1), NOW.plusSeconds(2)));
        assertThat(redis.keys).hasSize(afterRelease);
    }

    @Test
    void rejectsMismatchedConfiguredGroupWithoutTouchingRedis() {
        RecordingRedis redis = new RecordingRedis();
        var decision = limiter(redis).acquire(new ModelProviderLimiter.PermitRequest(UUID.randomUUID(),
                "other-group", "dashscope", "model-a", ModelUsagePort.Operation.GENERATION,
                ModelUsagePort.Purpose.QA_GENERATION, 10, NOW.plusSeconds(60)));

        assertThat(decision).isInstanceOfSatisfying(ModelProviderLimiter.Denied.class, denied -> {
            assertThat(denied.reason()).isEqualTo(ModelProviderLimiter.DenialReason.UNAVAILABLE);
            assertThat(denied.retryAt()).isNull();
        });
        assertThat(redis.keys).isEmpty();
    }

    @Test
    void cannotBypassRerankingThroughAnUnknownModelOrMismatchedOperation() {
        RecordingRedis redis = new RecordingRedis();
        var limiter = limiter(redis);
        for (var invalid : List.of(
                request("model-a", ModelUsagePort.Operation.RERANK, ModelUsagePort.Purpose.QA_RERANK),
                request("model-a", ModelUsagePort.Operation.GENERATION, ModelUsagePort.Purpose.QA_RERANK),
                request("model-b", ModelUsagePort.Operation.RERANK, ModelUsagePort.Purpose.QA_TITLE),
                request("model-b", ModelUsagePort.Operation.GENERATION, ModelUsagePort.Purpose.QA_PLAN),
                request("unknown", ModelUsagePort.Operation.GENERATION, ModelUsagePort.Purpose.QA_TITLE))) {
            assertThat(limiter.acquire(invalid)).isInstanceOf(ModelProviderLimiter.Denied.class);
            assertThat(limiter.acquireWhenReady(invalid)).isInstanceOf(ModelProviderLimiter.Denied.class);
        }
        assertThat(redis.keys).isEmpty();
    }

    private static RedisModelProviderLimiter limiter(RecordingRedis redis) {
        return new RedisModelProviderLimiter(redis.commands(), "ns", "group", "dashscope",
                new RedisModelProviderLimiter.Generation("model-a", 5000000, 16, 1000),
                new RedisModelProviderLimiter.Rerank("model-b", 2400, 7200000, 8, 1000), 1000);
    }

    private static ModelProviderLimiter.PermitRequest request(String model, ModelUsagePort.Operation operation,
            ModelUsagePort.Purpose purpose) {
        return new ModelProviderLimiter.PermitRequest(UUID.randomUUID(), "group", "dashscope", model,
                operation, purpose, 10, NOW.plusSeconds(60));
    }

    @SuppressWarnings("unchecked")
    private static final class RecordingRedis {
        private final List<String[]> keys = new ArrayList<>();

        RedisCommands<String, String> commands() {
            return (RedisCommands<String, String>) Proxy.newProxyInstance(RedisCommands.class.getClassLoader(),
                    new Class<?>[] {RedisCommands.class}, (proxy, method, arguments) -> {
                        if (method.getName().equals("eval")) {
                            String[] calledKeys = (String[]) arguments[2];
                            keys.add(Arrays.copyOf(calledKeys, calledKeys.length));
                            if (arguments[1] == ScriptOutputType.MULTI) {
                                return List.of(1L, 1_000L, 2_000L, 3_000L);
                            }
                            return 1L;
                        }
                        if (method.getName().equals("toString")) {
                            return "RecordingRedis";
                        }
                        if (method.getName().equals("hashCode")) {
                            return System.identityHashCode(proxy);
                        }
                        if (method.getName().equals("equals")) {
                            return proxy == arguments[0];
                        }
                        return null;
                    });
        }

        String[] lastKeys() {
            return keys.getLast();
        }
    }
}
