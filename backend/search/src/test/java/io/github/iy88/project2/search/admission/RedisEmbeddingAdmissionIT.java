package io.github.iy88.project2.search.admission;

import static org.assertj.core.api.Assertions.assertThat;
import static org.junit.jupiter.api.Assumptions.assumeTrue;

import io.github.iy88.project2.contracts.course.EmbeddingAdmissionPort;
import io.github.iy88.project2.contracts.course.EmbeddingAdmissionPort.Allocated;
import io.github.iy88.project2.contracts.course.EmbeddingAdmissionPort.Admission;
import io.github.iy88.project2.contracts.course.EmbeddingAdmissionPort.Denied;
import io.github.iy88.project2.contracts.course.EmbeddingAdmissionPort.Reason;
import io.lettuce.core.RedisClient;
import io.lettuce.core.api.StatefulRedisConnection;
import io.lettuce.core.api.sync.RedisCommands;
import java.time.Instant;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;
import java.util.UUID;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.Executors;
import java.util.concurrent.TimeUnit;
import java.util.function.BiConsumer;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

class RedisEmbeddingAdmissionIT {
    private final List<RedisClient> clients = new ArrayList<>();
    private final List<StatefulRedisConnection<String, String>> connections = new ArrayList<>();
    private StatefulRedisConnection<String, String> connection;
    private String url;
    private String namespace;

    @BeforeEach
    void connect() {
        url = System.getenv("I02_REDIS_TEST_URL");
        assumeTrue(url != null && !url.isBlank(), "Set I02_REDIS_TEST_URL for the isolated Redis probe");
        connection = openConnection();
        namespace = "i0203-search-it:" + UUID.randomUUID();
    }

    @AfterEach
    void close() {
        for (var open : connections) {
            if (open.isOpen()) {
                open.close();
            }
        }
        connections.clear();
        for (var client : clients) {
            client.shutdown();
        }
        clients.clear();
    }

    private StatefulRedisConnection<String, String> openConnection() {
        var client = RedisClient.create(url);
        clients.add(client);
        var opened = client.connect();
        connections.add(opened);
        return opened;
    }

    private RedisEmbeddingAdmission recoveredAdmission(StatefulRedisConnection<String, String> redis,
            String targetNamespace, EmbeddingAdmissionSettings settings) {
        var admission = new RedisEmbeddingAdmission(redis.sync(), targetNamespace, settings);
        expectDenied(admission.acquire(UUID.randomUUID(), 1), Reason.UNAVAILABLE);
        fastForwardBarrier(admission, redis);
        return admission;
    }

    private static void fastForwardBarrier(RedisEmbeddingAdmission admission,
            StatefulRedisConnection<String, String> redis) {
        long past = redisNowMillis(redis) - 1;
        redis.sync().hset(admission.continuityKey(), "quarantineUntil", Long.toString(past));
    }

    private static Denied expectDenied(Admission admission, Reason reason) {
        assertThat(admission).isInstanceOfSatisfying(Denied.class,
                denied -> assertThat(denied.reason()).isEqualTo(reason));
        return (Denied) admission;
    }

    private static long redisNowMillis(StatefulRedisConnection<String, String> redis) {
        List<String> time = redis.sync().time();
        return Long.parseLong(time.getFirst()) * 1000 + Long.parseLong(time.getLast()) / 1000;
    }

    private static void alignToSafeWindow(StatefulRedisConnection<String, String> redis)
            throws InterruptedException {
        var time = redis.sync().time();
        long millisInWindow = (Long.parseLong(time.getFirst()) % 60) * 1000
                + Long.parseLong(time.getLast()) / 1000;
        long remainingMillis = 60_000 - millisInWindow;
        if (remainingMillis < 5000) {
            Thread.sleep(remainingMillis + 20);
        }
    }

    @Test
    void freshStateQuarantinesForWindowAndPermitLifetimeBeforeFirstAdmission() {
        var settings = new EmbeddingAdmissionSettings("it-fresh", 10, 1000, 2, 250, 5000);
        var admission = new RedisEmbeddingAdmission(connection.sync(), namespace, settings);
        long before = redisNowMillis(connection);
        var denied = expectDenied(admission.acquire(UUID.randomUUID(), 1), Reason.UNAVAILABLE);
        long after = redisNowMillis(connection);
        long retryAt = denied.retryNotBefore().toEpochMilli();
        long barrier = 60_000L + 5_000L + settings.callTimeoutMillis();
        assertThat(retryAt).isBetween(before + barrier, after + barrier + 50);
        assertThat(connection.sync().exists(admission.budgetKey())).isZero();
        assertThat(connection.sync().exists(admission.inflightKey())).isZero();
        assertThat(connection.sync().exists(admission.continuityKey())).isEqualTo(1L);

        var secondInstance = new RedisEmbeddingAdmission(connection.sync(), namespace, settings);
        var shared = expectDenied(secondInstance.acquire(UUID.randomUUID(), 1), Reason.UNAVAILABLE);
        assertThat(shared.retryNotBefore()).isEqualTo(denied.retryNotBefore());

        fastForwardBarrier(admission, connection);
        var recovered = (Allocated) secondInstance.acquire(UUID.randomUUID(), 7);
        assertThat(recovered.permitId()).isNotNull();
        assertThat(connection.sync().hget(admission.budgetKey(), "requests")).isEqualTo("1");
        assertThat(connection.sync().hget(admission.budgetKey(), "units")).isEqualTo("7");
        assertThat(connection.sync().hget(admission.continuityKey(), "quarantineUntil")).isEqualTo("0");
    }

    @Test
    void twoInstancesShareGroupBudgetAndFreshInstanceJoinsHealthyContinuity() throws InterruptedException {
        alignToSafeWindow(connection);
        var settings = new EmbeddingAdmissionSettings("it-shared", 2, 100, 3, 1000, 1000);
        var first = recoveredAdmission(connection, namespace, settings);
        assertThat(first.acquire(UUID.randomUUID(), 3)).isInstanceOf(Allocated.class);
        assertThat(connection.sync().hget(first.budgetKey(), "requests")).isEqualTo("1");
        assertThat(connection.sync().hget(first.budgetKey(), "units")).isEqualTo("3");

        var secondConnection = openConnection();
        var second = new RedisEmbeddingAdmission(secondConnection.sync(), namespace, settings);
        var secondPermit = (Allocated) second.acquire(UUID.randomUUID(), 4);
        assertThat(secondPermit.permitId()).isNotNull();
        assertThat(connection.sync().hget(first.budgetKey(), "requests")).isEqualTo("2");
        assertThat(connection.sync().hget(first.budgetKey(), "units")).isEqualTo("7");

        var rejected = expectDenied(first.acquire(UUID.randomUUID(), 1), Reason.REQUEST_BUDGET);
        assertThat(rejected.retryNotBefore()).isAfter(Instant.now());
        assertThat(connection.sync().hget(first.budgetKey(), "requests")).isEqualTo("2");
        assertThat(connection.sync().hget(first.budgetKey(), "units")).isEqualTo("7");
        assertThat(connection.sync().zcard(first.inflightKey())).isEqualTo(2L);
        assertThat(connection.sync().zrange(first.inflightKey(), 0, -1)).hasSize(2);
    }

    @Test
    void requestInputAndInflightLimitsRejectIndependentlyWithoutDeductions() throws InterruptedException {
        alignToSafeWindow(connection);
        var requestSettings = new EmbeddingAdmissionSettings("it-request", 1, 100, 5, 1000, 1000);
        var requestAdmission = recoveredAdmission(connection, namespace + ":request", requestSettings);
        UUID first = UUID.randomUUID();
        assertThat(requestAdmission.acquire(first, 5)).isInstanceOf(Allocated.class);
        UUID rejectedRequest = UUID.randomUUID();
        expectDenied(requestAdmission.acquire(rejectedRequest, 2), Reason.REQUEST_BUDGET);
        assertThat(connection.sync().hget(requestAdmission.budgetKey(), "requests")).isEqualTo("1");
        assertThat(connection.sync().hget(requestAdmission.budgetKey(), "units")).isEqualTo("5");
        assertThat(connection.sync().zcard(requestAdmission.inflightKey())).isEqualTo(1L);
        assertThat(connection.sync().zscore(requestAdmission.inflightKey(), rejectedRequest.toString())).isNull();

        var inputSettings = new EmbeddingAdmissionSettings("it-input", 5, 5, 5, 1000, 1000);
        var inputAdmission = recoveredAdmission(connection, namespace + ":input", inputSettings);
        UUID rejectedInput = UUID.randomUUID();
        expectDenied(inputAdmission.acquire(rejectedInput, 6), Reason.INPUT_BUDGET);
        assertThat(connection.sync().hget(inputAdmission.budgetKey(), "requests")).isEqualTo("0");
        assertThat(connection.sync().hget(inputAdmission.budgetKey(), "units")).isEqualTo("0");
        assertThat(connection.sync().pttl(inputAdmission.budgetKey())).isPositive();
        assertThat(connection.sync().zcard(inputAdmission.inflightKey())).isZero();
        assertThat(inputAdmission.acquire(UUID.randomUUID(), 5)).isInstanceOf(Allocated.class);
        expectDenied(inputAdmission.acquire(UUID.randomUUID(), 1), Reason.INPUT_BUDGET);
        assertThat(connection.sync().hget(inputAdmission.budgetKey(), "requests")).isEqualTo("1");
        assertThat(connection.sync().hget(inputAdmission.budgetKey(), "units")).isEqualTo("5");
        assertThat(connection.sync().zcard(inputAdmission.inflightKey())).isEqualTo(1L);

        var inflightSettings = new EmbeddingAdmissionSettings("it-inflight", 5, 100, 1, 1000, 1000);
        var inflightAdmission = recoveredAdmission(connection, namespace + ":inflight", inflightSettings);
        assertThat(inflightAdmission.acquire(UUID.randomUUID(), 3)).isInstanceOf(Allocated.class);
        UUID rejectedInflight = UUID.randomUUID();
        expectDenied(inflightAdmission.acquire(rejectedInflight, 4), Reason.IN_FLIGHT);
        assertThat(connection.sync().hget(inflightAdmission.budgetKey(), "requests")).isEqualTo("1");
        assertThat(connection.sync().hget(inflightAdmission.budgetKey(), "units")).isEqualTo("3");
        assertThat(connection.sync().zcard(inflightAdmission.inflightKey())).isEqualTo(1L);
        assertThat(connection.sync().zscore(inflightAdmission.inflightKey(), rejectedInflight.toString())).isNull();
    }

    @Test
    void lastInFlightSlotIsAtomicAcrossTwoInstances() throws Exception {
        alignToSafeWindow(connection);
        var settings = new EmbeddingAdmissionSettings("it-last-slot", 100, 1000, 1, 1000, 1000);
        var first = recoveredAdmission(connection, namespace, settings);
        var secondConnection = openConnection();
        var second = new RedisEmbeddingAdmission(secondConnection.sync(), namespace, settings);
        var ready = new CountDownLatch(1);
        var results = new Admission[2];
        try (var executor = Executors.newVirtualThreadPerTaskExecutor()) {
            for (int index = 0; index < 2; index++) {
                int position = index;
                executor.submit(() -> {
                    ready.await();
                    results[position] = (position == 0 ? first : second).acquire(UUID.randomUUID(), 1);
                    return null;
                });
            }
            ready.countDown();
            executor.shutdown();
            assertThat(executor.awaitTermination(5, TimeUnit.SECONDS)).isTrue();
        }
        assertThat(Arrays.stream(results).filter(Allocated.class::isInstance)).hasSize(1);
        assertThat(Arrays.stream(results).filter(Denied.class::isInstance)).singleElement()
                .isInstanceOfSatisfying(Denied.class,
                        denied -> assertThat(denied.reason()).isEqualTo(Reason.IN_FLIGHT));
        assertThat(connection.sync().hget(first.budgetKey(), "requests")).isEqualTo("1");
        assertThat(connection.sync().hget(first.budgetKey(), "units")).isEqualTo("1");
        assertThat(connection.sync().zcard(first.inflightKey())).isEqualTo(1L);
    }

    @Test
    void activePermitIdempotencyAndReleaseDoNotRefundOrDoubleDeduct() throws InterruptedException {
        alignToSafeWindow(connection);
        var settings = new EmbeddingAdmissionSettings("it-idempotent", 2, 100, 2, 1000, 5000);
        var admission = recoveredAdmission(connection, namespace, settings);
        UUID attemptId = UUID.randomUUID();
        var allocated = (Allocated) admission.acquire(attemptId, 5);
        var reused = (Allocated) admission.acquire(attemptId, 7);
        assertThat(reused.permitId()).isEqualTo(attemptId);
        assertThat(reused.grantedAt()).isEqualTo(allocated.grantedAt());
        assertThat(reused.sendBefore()).isEqualTo(allocated.sendBefore());
        assertThat(allocated.sendBefore()).isEqualTo(allocated.grantedAt().plusSeconds(5));
        assertThat(allocated.expiresAt()).isEqualTo(allocated.sendBefore().plusSeconds(1));
        assertThat(admission.verify(allocated)).isTrue();
        assertThat(admission.verify(new Allocated(attemptId, allocated.grantedAt(),
                allocated.sendBefore().plusSeconds(1), allocated.expiresAt()))).isFalse();
        assertThat(reused.expiresAt()).isEqualTo(allocated.expiresAt());
        assertThat(connection.sync().hget(admission.budgetKey(), "requests")).isEqualTo("1");
        assertThat(connection.sync().hget(admission.budgetKey(), "units")).isEqualTo("5");
        assertThat(connection.sync().zcard(admission.inflightKey())).isEqualTo(1L);

        admission.release(attemptId);
        assertThat(admission.verify(allocated)).isFalse();
        admission.release(attemptId);
        assertThat(connection.sync().zcard(admission.inflightKey())).isZero();
        assertThat(connection.sync().hget(admission.budgetKey(), "requests")).isEqualTo("1");
        assertThat(connection.sync().hget(admission.budgetKey(), "units")).isEqualTo("5");
        assertThat(connection.sync().exists(admission.budgetKey())).isEqualTo(1L);

        var next = (Allocated) new RedisEmbeddingAdmission(connection.sync(), namespace, settings)
                .acquire(UUID.randomUUID(), 1);
        assertThat(next.permitId()).isNotNull();
        assertThat(connection.sync().hget(admission.budgetKey(), "requests")).isEqualTo("2");
        assertThat(connection.sync().hget(admission.budgetKey(), "units")).isEqualTo("6");
        assertThat(connection.sync().zcard(admission.inflightKey())).isEqualTo(1L);
    }

    @Test
    void expiredPermitFreesInFlightSlotWithoutRefundingBudget() throws Exception {
        alignToSafeWindow(connection);
        var settings = new EmbeddingAdmissionSettings("it-expiry", 10, 100, 1, 50, 1000);
        var admission = recoveredAdmission(connection, namespace, settings);
        UUID firstId = UUID.randomUUID();
        var first = (Allocated) admission.acquire(firstId, 2);
        expectDenied(admission.acquire(UUID.randomUUID(), 2), Reason.IN_FLIGHT);
        long waitMillis = Math.max(0, first.expiresAt().toEpochMilli() - redisNowMillis(connection)) + 100;
        Thread.sleep(waitMillis);
        UUID secondId = UUID.randomUUID();
        var second = (Allocated) admission.acquire(secondId, 2);
        assertThat(second.permitId()).isEqualTo(secondId);
        assertThat(connection.sync().zscore(admission.inflightKey(), firstId.toString())).isNull();
        assertThat(connection.sync().zcard(admission.inflightKey())).isEqualTo(1L);
        assertThat(connection.sync().hget(admission.budgetKey(), "requests")).isEqualTo("2");
        assertThat(connection.sync().hget(admission.budgetKey(), "units")).isEqualTo("4");
    }

    @Test
    void unavailableRedisFailsClosed() {
        var closedClient = RedisClient.create(url);
        var closed = closedClient.connect();
        closed.close();
        closedClient.shutdown();
        var admission = new RedisEmbeddingAdmission(closed.sync(), namespace,
                new EmbeddingAdmissionSettings("it-unavailable", 10, 100, 1, 1000, 1000));
        expectDenied(admission.acquire(UUID.randomUUID(), 1), Reason.UNAVAILABLE);
    }

    @Test
    void redisRestartWithEmptyStateSharesBarrierAcrossNewInstances() throws InterruptedException {
        alignToSafeWindow(connection);
        var settings = new EmbeddingAdmissionSettings("it-restart", 10, 100, 2, 100, 5000);
        var beforeRestart = recoveredAdmission(connection, namespace, settings);
        assertThat(beforeRestart.acquire(UUID.randomUUID(), 2)).isInstanceOf(Allocated.class);
        connection.sync().del(beforeRestart.budgetKey(), beforeRestart.inflightKey(),
                beforeRestart.continuityKey());

        var firstNew = new RedisEmbeddingAdmission(connection.sync(), namespace, settings);
        long before = redisNowMillis(connection);
        var firstDenied = expectDenied(firstNew.acquire(UUID.randomUUID(), 1), Reason.UNAVAILABLE);
        long barrier = 60_000L + 5_000L + settings.callTimeoutMillis();
        assertThat(firstDenied.retryNotBefore().toEpochMilli()).isGreaterThanOrEqualTo(before + barrier);
        var secondNew = new RedisEmbeddingAdmission(connection.sync(), namespace, settings);
        var secondDenied = expectDenied(secondNew.acquire(UUID.randomUUID(), 1), Reason.UNAVAILABLE);
        assertThat(secondDenied.retryNotBefore()).isEqualTo(firstDenied.retryNotBefore());
        assertThat(connection.sync().exists(firstNew.budgetKey())).isZero();
        assertThat(connection.sync().exists(firstNew.inflightKey())).isZero();

        fastForwardBarrier(firstNew, connection);
        var recovered = (Allocated) secondNew.acquire(UUID.randomUUID(), 3);
        assertThat(recovered.permitId()).isNotNull();
        assertThat(connection.sync().hget(firstNew.budgetKey(), "requests")).isEqualTo("1");
        assertThat(connection.sync().hget(firstNew.budgetKey(), "units")).isEqualTo("3");
    }

    @Test
    void changedRedisRunIdInvalidatesPreservedKeysForNewInstances() {
        var settings = new EmbeddingAdmissionSettings("it-run-id", 10, 100, 2, 100, 1000);
        var admission = recoveredAdmission(connection, namespace, settings);
        assertThat(admission.acquire(UUID.randomUUID(), 2)).isInstanceOf(Allocated.class);
        connection.sync().hset(admission.continuityKey(), "runId", "stale-run-id");
        var fresh = new RedisEmbeddingAdmission(connection.sync(), namespace, settings);
        var denied = expectDenied(fresh.acquire(UUID.randomUUID(), 1), Reason.UNAVAILABLE);
        assertThat(denied.retryNotBefore()).isAfter(Instant.now().plusSeconds(55));
        assertThat(connection.sync().exists(admission.budgetKey())).isZero();
        assertThat(connection.sync().exists(admission.inflightKey())).isZero();
        assertThat(connection.sync().hget(admission.continuityKey(), "runId")).isNotEqualTo("stale-run-id");
        fastForwardBarrier(fresh, connection);
        var recovered = (Allocated) fresh.acquire(UUID.randomUUID(), 4);
        assertThat(recovered.permitId()).isNotNull();
    }

    @Test
    void partialKeyLossUnderSameRunIdFailsClosedAndRecoversWithFirstAdmission() {
        var settings = new EmbeddingAdmissionSettings("it-loss", 5, 100, 2, 100, 1000);
        assertLossTriggersSharedBarrier("budget-deleted", settings,
                (admission, redis) -> redis.del(admission.budgetKey()));
        assertLossTriggersSharedBarrier("inflight-deleted", settings,
                (admission, redis) -> redis.del(admission.inflightKey()));
        assertLossTriggersSharedBarrier("budget-field-deleted", settings,
                (admission, redis) -> redis.hdel(admission.budgetKey(), "units"));
        assertLossTriggersSharedBarrier("budget-persisted", settings,
                (admission, redis) -> redis.persist(admission.budgetKey()));
        assertLossTriggersSharedBarrier("budget-wrong-type", settings,
                (admission, redis) -> redis.set(admission.budgetKey(), "corrupt"));
        assertLossTriggersSharedBarrier("continuity-deleted", settings,
                (admission, redis) -> redis.del(admission.continuityKey()));
    }

    private void assertLossTriggersSharedBarrier(String label, EmbeddingAdmissionSettings settings,
            BiConsumer<RedisEmbeddingAdmission, RedisCommands<String, String>> corrupt) {
        String targetNamespace = namespace + ":" + label;
        var redis = connection.sync();
        var admission = recoveredAdmission(connection, targetNamespace, settings);
        assertThat(admission.acquire(UUID.randomUUID(), 4)).isInstanceOf(Allocated.class);
        corrupt.accept(admission, redis);

        var fresh = new RedisEmbeddingAdmission(redis, targetNamespace, settings);
        var denied = expectDenied(fresh.acquire(UUID.randomUUID(), 1), Reason.UNAVAILABLE);
        assertThat(denied.retryNotBefore()).isAfter(Instant.now().plusSeconds(55));
        assertThat(redis.exists(admission.budgetKey())).isZero();
        assertThat(redis.exists(admission.inflightKey())).isZero();
        var other = new RedisEmbeddingAdmission(redis, targetNamespace, settings);
        var repeated = expectDenied(other.acquire(UUID.randomUUID(), 1), Reason.UNAVAILABLE);
        assertThat(repeated.retryNotBefore()).isEqualTo(denied.retryNotBefore());

        fastForwardBarrier(fresh, connection);
        var recovered = (Allocated) other.acquire(UUID.randomUUID(), 6);
        assertThat(recovered.permitId()).isNotNull();
        assertThat(redis.hget(admission.budgetKey(), "requests")).isEqualTo("1");
        assertThat(redis.hget(admission.budgetKey(), "units")).isEqualTo("6");
        assertThat(redis.zcard(admission.inflightKey())).isEqualTo(1L);
        assertThat(redis.hget(admission.continuityKey(), "quarantineUntil")).isEqualTo("0");
    }

    @Test
    void concurrentStartsAfterLossShareSingleBarrierWithoutAdmission() throws Exception {
        alignToSafeWindow(connection);
        var settings = new EmbeddingAdmissionSettings("it-concurrent", 100, 1000, 10, 100, 1000);
        var redis = connection.sync();
        var admission = recoveredAdmission(connection, namespace, settings);
        assertThat(admission.acquire(UUID.randomUUID(), 2)).isInstanceOf(Allocated.class);
        redis.del(admission.budgetKey());

        int callers = 4;
        var ready = new CountDownLatch(1);
        var results = new Admission[callers];
        try (var executor = Executors.newVirtualThreadPerTaskExecutor()) {
            for (int index = 0; index < callers; index++) {
                int position = index;
                executor.submit(() -> {
                    ready.await();
                    results[position] = new RedisEmbeddingAdmission(redis, namespace, settings)
                            .acquire(UUID.randomUUID(), 1);
                    return null;
                });
            }
            ready.countDown();
            executor.shutdown();
            assertThat(executor.awaitTermination(5, TimeUnit.SECONDS)).isTrue();
        }
        assertThat(results).allSatisfy(result -> assertThat(result).isInstanceOfSatisfying(Denied.class,
                denied -> assertThat(denied.reason()).isEqualTo(Reason.UNAVAILABLE)));
        var retryTimes = Arrays.stream(results).map(result -> ((Denied) result).retryNotBefore())
                .distinct().toList();
        assertThat(retryTimes).hasSize(1);
        assertThat(redis.exists(admission.budgetKey())).isZero();
        assertThat(redis.exists(admission.inflightKey())).isZero();
        assertThat(redis.exists(admission.continuityKey())).isEqualTo(1L);
    }

    @Test
    void naturalWindowRolloverAndNaturalKeyExpiryDoNotQuarantine() throws Exception {
        var rolloverSettings = new EmbeddingAdmissionSettings("it-rollover", 1, 100, 5, 1000, 1000);
        alignToSafeWindow(connection);
        var redis = connection.sync();
        var rollover = recoveredAdmission(connection, namespace + ":rollover", rolloverSettings);
        assertThat(rollover.acquire(UUID.randomUUID(), 5)).isInstanceOf(Allocated.class);
        long currentMinute = redisNowMillis(connection) / 60_000;
        redis.hset(rollover.budgetKey(), "minute", Long.toString(currentMinute - 1));
        var nextMinute = (Allocated) new RedisEmbeddingAdmission(redis, namespace + ":rollover",
                rolloverSettings).acquire(UUID.randomUUID(), 3);
        assertThat(nextMinute.permitId()).isNotNull();
        assertThat(redis.hget(rollover.budgetKey(), "requests")).isEqualTo("1");
        assertThat(redis.hget(rollover.budgetKey(), "units")).isEqualTo("3");
        assertThat(redis.hget(rollover.continuityKey(), "quarantineUntil")).isEqualTo("0");

        var budgetExpirySettings = new EmbeddingAdmissionSettings("it-budget-expiry", 5, 100, 5, 50, 1000);
        var budgetExpiry = recoveredAdmission(connection, namespace + ":budget-expiry", budgetExpirySettings);
        var held = (Allocated) budgetExpiry.acquire(UUID.randomUUID(), 4);
        budgetExpiry.release(held.permitId());
        long budgetExpiryAt = redisNowMillis(connection) + 200;
        redis.pexpire(budgetExpiry.budgetKey(), 200);
        redis.hset(budgetExpiry.continuityKey(), "budgetUntil", Long.toString(budgetExpiryAt));
        Thread.sleep(300);
        assertThat(redis.exists(budgetExpiry.budgetKey())).isZero();
        Admission afterBudgetExpiry = new RedisEmbeddingAdmission(redis,
                namespace + ":budget-expiry", budgetExpirySettings).acquire(UUID.randomUUID(), 4);
        assertThat(afterBudgetExpiry).isInstanceOf(Allocated.class);
        assertThat(redis.hget(budgetExpiry.budgetKey(), "requests")).isEqualTo("1");
        assertThat(redis.hget(budgetExpiry.budgetKey(), "units")).isEqualTo("4");
        assertThat(redis.hget(budgetExpiry.continuityKey(), "quarantineUntil")).isEqualTo("0");

        var inflightSettings = new EmbeddingAdmissionSettings("it-inflight-expiry", 5, 100, 1, 50, 1000);
        var inflightExpiry = recoveredAdmission(connection, namespace + ":inflight-expiry", inflightSettings);
        var inflightPermit = (Allocated) inflightExpiry.acquire(UUID.randomUUID(), 2);
        inflightExpiry.release(inflightPermit.permitId());
        assertThat(redis.zcard(inflightExpiry.inflightKey())).isZero();
        redis.del(inflightExpiry.inflightKey());
        redis.hset(inflightExpiry.continuityKey(), "inflightUntil", "0");
        var afterInflightExpiry = (Allocated) new RedisEmbeddingAdmission(redis,
                namespace + ":inflight-expiry", inflightSettings).acquire(UUID.randomUUID(), 2);
        assertThat(afterInflightExpiry.permitId()).isNotNull();
        assertThat(redis.hget(inflightExpiry.continuityKey(), "quarantineUntil")).isEqualTo("0");
    }
}
