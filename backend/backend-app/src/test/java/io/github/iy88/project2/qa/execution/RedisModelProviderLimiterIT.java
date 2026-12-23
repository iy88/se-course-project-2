package io.github.iy88.project2.qa.execution;

import static org.assertj.core.api.Assertions.assertThat;
import static org.junit.jupiter.api.Assumptions.assumeTrue;

import io.github.iy88.project2.contracts.course.ModelUsagePort;
import io.github.iy88.project2.model.ModelProviderLimiter;
import io.github.iy88.project2.model.ModelProviderLimiter.Decision;
import io.github.iy88.project2.model.ModelProviderLimiter.DenialReason;
import io.github.iy88.project2.model.ModelProviderLimiter.Denied;
import io.github.iy88.project2.model.ModelProviderLimiter.Permit;
import io.github.iy88.project2.model.ModelProviderLimiter.PermitRequest;
import io.lettuce.core.RedisClient;
import io.lettuce.core.api.StatefulRedisConnection;
import java.time.Instant;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;
import java.util.UUID;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.Executors;
import java.util.concurrent.TimeUnit;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

class RedisModelProviderLimiterIT {
    private final List<RedisClient> clients = new ArrayList<>();
    private final List<StatefulRedisConnection<String, String>> connections = new ArrayList<>();
    private StatefulRedisConnection<String, String> firstConnection;
    private StatefulRedisConnection<String, String> secondConnection;
    private String url;
    private String namespace;

    @BeforeEach
    void connect() {
        url = System.getenv("I02_REDIS_TEST_URL");
        assumeTrue(url != null && !url.isBlank(), "Set I02_REDIS_TEST_URL for the isolated Redis probe");
        firstConnection = openConnection();
        secondConnection = openConnection();
        namespace = "i03-model-it:" + UUID.randomUUID();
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

    private RedisModelProviderLimiter limiter(StatefulRedisConnection<String, String> redis,
            String group, int requests, long tokens, int inFlight, long timeoutMillis) {
        return new RedisModelProviderLimiter(redis.sync(), namespace, group, requests, tokens, inFlight,
                timeoutMillis);
    }

    private RedisModelProviderLimiter recovered(StatefulRedisConnection<String, String> redis,
            String group, int requests, long tokens, int inFlight, long timeoutMillis) {
        var limiter = limiter(redis, group, requests, tokens, inFlight, timeoutMillis);
        expectDenied(limiter.acquire(request(group, UUID.randomUUID(), "dashscope", "qwen",
                ModelUsagePort.Purpose.QA_GENERATION, 1)), DenialReason.UNAVAILABLE);
        fastForwardBarrier(limiter, redis);
        return limiter;
    }

    private static void fastForwardBarrier(RedisModelProviderLimiter limiter,
            StatefulRedisConnection<String, String> redis) {
        fastForwardBarrier(limiter, redis, "qwen");
    }

    private static void fastForwardBarrier(RedisModelProviderLimiter limiter,
            StatefulRedisConnection<String, String> redis, String model) {
        redis.sync().hset(limiter.continuityKey("dashscope", model), "quarantineUntil",
                Long.toString(redisNowMillis(redis) - 1));
    }

    private static PermitRequest request(String group, UUID callId, String provider, String model,
            ModelUsagePort.Purpose purpose, long tokens) {
        return new PermitRequest(callId, group, provider, model, ModelUsagePort.Operation.GENERATION,
                purpose, tokens, Instant.now().plusSeconds(60));
    }

    private static Denied expectDenied(Decision decision, DenialReason reason) {
        assertThat(decision).isInstanceOfSatisfying(Denied.class,
                denied -> assertThat(denied.reason()).isEqualTo(reason));
        return (Denied) decision;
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
    void freshAuthorizationCannotErasePartialStateOrShortenAnExistingBarrier() {
        var limiter = limiter(firstConnection, "incomplete", 10, 100, 1, 60000);
        var redis = firstConnection.sync();
        redis.hset(limiter.budgetKey("dashscope", "qwen"), "requests", "3");
        limiter.initialize((kind, prepare) -> prepare.accept(true), "dashscope", "qwen", "rerank");
        String guard = limiter.continuityKey("dashscope", "qwen");
        String until = redis.hget(guard, "quarantineUntil");
        assertThat(Long.parseLong(until)).isGreaterThan(redisNowMillis(firstConnection));
        limiter.initialize((kind, prepare) -> prepare.accept(true), "dashscope", "qwen", "rerank");
        assertThat(redis.hget(guard, "quarantineUntil")).isEqualTo(until);
        assertThat(redis.hget(limiter.continuityKey("dashscope", "rerank"), "quarantineUntil")).isEqualTo("0");
    }

    @Test
    void unprovenEmptyStateQuarantinesAcrossWorkersThenSharesGroupBudgetWithCallIdPermit() {
        String group = "it-fresh";
        var first = limiter(firstConnection, group, 10, 1000, 2, 250);
        var second = limiter(secondConnection, group, 10, 1000, 2, 250);
        assertThat(first.budgetKey("dashscope", "qwen"))
                .isEqualTo(namespace + ":{model:" + group + ".dashscope.qwen}:budget");
        assertThat(first.inflightKey("dashscope", "qwen"))
                .isEqualTo(namespace + ":{model:" + group + ".dashscope.qwen}:inflight");
        assertThat(first.continuityKey("dashscope", "qwen"))
                .isEqualTo(namespace + ":{model:" + group + ".dashscope.qwen}:continuity");

        long before = redisNowMillis(firstConnection);
        var denied = expectDenied(first.acquire(request(group, UUID.randomUUID(), "dashscope", "qwen",
                ModelUsagePort.Purpose.QA_GENERATION, 7)), DenialReason.UNAVAILABLE);
        long after = redisNowMillis(firstConnection);
        long barrier = 60_000L + 1_000L + 250L;
        assertThat(denied.retryAt().toEpochMilli()).isBetween(before + barrier, after + barrier + 100);
        assertThat(firstConnection.sync().exists(first.budgetKey("dashscope", "qwen"))).isZero();
        assertThat(firstConnection.sync().exists(first.inflightKey("dashscope", "qwen"))).isZero();
        assertThat(firstConnection.sync().exists(first.continuityKey("dashscope", "qwen"))).isEqualTo(1L);
        var shared = expectDenied(second.acquire(request(group, UUID.randomUUID(), "dashscope", "qwen",
                ModelUsagePort.Purpose.QA_GENERATION, 3)), DenialReason.UNAVAILABLE);
        assertThat(shared.retryAt()).isEqualTo(denied.retryAt());

        fastForwardBarrier(first, firstConnection);
        UUID callId = UUID.randomUUID();
        var permit = (Permit) first.acquire(request(group, callId, "dashscope", "qwen",
                ModelUsagePort.Purpose.QA_GENERATION, 7));
        assertThat(permit.permitRef()).isEqualTo(callId.toString());
        assertThat(permit.permitId()).isEqualTo(callId);
        assertThat(permit.grantedAt().toEpochMilli()).isEqualTo(permit.sendBefore().toEpochMilli() - 1000L);
        assertThat(permit.expiresAt().toEpochMilli()).isEqualTo(permit.grantedAt().toEpochMilli() + 1250L);
        assertThat(firstConnection.sync().hget(first.budgetKey("dashscope", "qwen"), "requests")).isEqualTo("1");
        assertThat(firstConnection.sync().hget(first.budgetKey("dashscope", "qwen"), "tokens")).isEqualTo("7");
        assertThat(firstConnection.sync().zcard(first.inflightKey("dashscope", "qwen"))).isEqualTo(1L);
        assertThat(firstConnection.sync().zscore(first.inflightKey("dashscope", "qwen"), callId.toString()))
                .isEqualTo((double) permit.expiresAt().toEpochMilli());
        assertThat(first.verify(permit, Instant.now())).isTrue();
        assertThat(second.verify(permit, Instant.now())).isTrue();

        var duplicate = (Permit) first.acquire(request(group, callId, "dashscope", "qwen",
                ModelUsagePort.Purpose.QA_GENERATION, 99));
        assertThat(duplicate).isEqualTo(permit);
        assertThat(firstConnection.sync().hget(first.budgetKey("dashscope", "qwen"), "requests")).isEqualTo("1");
        assertThat(firstConnection.sync().hget(first.budgetKey("dashscope", "qwen"), "tokens")).isEqualTo("7");

        var sharedPermit = (Permit) second.acquire(request(group, UUID.randomUUID(), "dashscope", "qwen",
                ModelUsagePort.Purpose.QA_RERANK, 4));
        assertThat(sharedPermit.permitRef()).isNotEqualTo(callId.toString());
        assertThat(firstConnection.sync().hget(first.budgetKey("dashscope", "qwen"), "requests")).isEqualTo("2");
        assertThat(firstConnection.sync().hget(first.budgetKey("dashscope", "qwen"), "tokens")).isEqualTo("11");
        assertThat(firstConnection.sync().zcard(first.inflightKey("dashscope", "qwen"))).isEqualTo(2L);
    }

    @Test
    void renewalHoldsSlotWithoutReopeningDispatchAndExpiresAfterHeartbeatsStop() throws Exception {
        alignToSafeWindow(firstConnection);
        String group = "renewal";
        var first = recovered(firstConnection, group, 10, 1000, 1, 1200);
        var second = limiter(secondConnection, group, 10, 1000, 1, 1200);
        var permit = (Permit) first.acquire(request(group, UUID.randomUUID(), "dashscope", "qwen",
                ModelUsagePort.Purpose.QA_GENERATION, 7));
        var other = request(group, UUID.randomUUID(), "dashscope", "qwen",
                ModelUsagePort.Purpose.QA_GENERATION, 9);
        Thread.sleep(1500);
        assertThat(first.renew(permit)).isTrue();
        assertThat(second.verify(permit, Instant.now())).isFalse();
        Thread.sleep(850);
        expectDenied(second.acquire(other), DenialReason.IN_FLIGHT);
        assertThat(firstConnection.sync().hget(first.budgetKey("dashscope", "qwen"), "tokens")).isEqualTo("7");
        assertThat(firstConnection.sync().hget(first.budgetKey("dashscope", "qwen"), "requests")).isEqualTo("1");
        Thread.sleep(500);
        assertThat(first.renew(permit)).isFalse();
        assertThat(second.acquire(other)).isInstanceOf(Permit.class);
    }

    @Test
    void twoWorkersShareLastInflightSlotAtomically() throws Exception {
        alignToSafeWindow(firstConnection);
        String group = "it-slot";
        var first = recovered(firstConnection, group, 100, 1000, 1, 1000);
        var second = limiter(secondConnection, group, 100, 1000, 1, 1000);
        var ready = new CountDownLatch(1);
        var results = new Decision[2];
        try (var executor = Executors.newVirtualThreadPerTaskExecutor()) {
            for (int index = 0; index < 2; index++) {
                int position = index;
                executor.submit(() -> {
                    ready.await();
                    results[position] = (position == 0 ? first : second).acquire(request(group,
                            UUID.randomUUID(), "dashscope", "qwen", ModelUsagePort.Purpose.QA_GENERATION, 20));
                    return null;
                });
            }
            ready.countDown();
            executor.shutdown();
            assertThat(executor.awaitTermination(5, TimeUnit.SECONDS)).isTrue();
        }
        assertThat(Arrays.stream(results).filter(Permit.class::isInstance)).hasSize(1);
        var denied = (Denied) Arrays.stream(results).filter(Denied.class::isInstance).findFirst().orElseThrow();
        assertThat(denied.reason()).isEqualTo(DenialReason.IN_FLIGHT);
        var winner = (Permit) Arrays.stream(results).filter(Permit.class::isInstance).findFirst().orElseThrow();
        assertThat(firstConnection.sync().hget(first.budgetKey("dashscope", "qwen"), "requests")).isEqualTo("1");
        assertThat(firstConnection.sync().hget(first.budgetKey("dashscope", "qwen"), "tokens")).isEqualTo("20");
        assertThat(firstConnection.sync().zcard(first.inflightKey("dashscope", "qwen"))).isEqualTo(1L);

        first.release(winner.permitRef());
        first.release(winner.permitRef());
        assertThat(firstConnection.sync().zcard(first.inflightKey("dashscope", "qwen"))).isZero();
        assertThat(firstConnection.sync().hget(first.budgetKey("dashscope", "qwen"), "requests")).isEqualTo("1");
        assertThat(firstConnection.sync().hget(first.budgetKey("dashscope", "qwen"), "tokens")).isEqualTo("20");
        assertThat(first.verify(winner, Instant.now())).isFalse();

        var next = (Permit) second.acquire(request(group, UUID.randomUUID(), "dashscope", "qwen",
                ModelUsagePort.Purpose.QA_GENERATION, 30));
        assertThat(firstConnection.sync().hget(first.budgetKey("dashscope", "qwen"), "requests")).isEqualTo("2");
        assertThat(firstConnection.sync().hget(first.budgetKey("dashscope", "qwen"), "tokens")).isEqualTo("50");
        var tokenDenied = expectDenied(first.acquire(request(group, UUID.randomUUID(), "dashscope", "qwen",
                ModelUsagePort.Purpose.QA_GENERATION, 951)), DenialReason.TOKEN_LIMIT);
        assertThat(tokenDenied.retryAt()).isAfter(Instant.now());
        assertThat(firstConnection.sync().hget(first.budgetKey("dashscope", "qwen"), "requests")).isEqualTo("2");
        assertThat(firstConnection.sync().hget(first.budgetKey("dashscope", "qwen"), "tokens")).isEqualTo("50");
        assertThat(firstConnection.sync().zcard(first.inflightKey("dashscope", "qwen"))).isEqualTo(1L);
        first.release(next.permitRef());
    }

    @Test
    void requestLimitDenialDoesNotConsumeBudgetOrCreatePermit() throws Exception {
        alignToSafeWindow(firstConnection);
        String group = "it-requests";
        var limiter = recovered(firstConnection, group, 1, 100, 3, 1000);
        assertThat(limiter.acquire(request(group, UUID.randomUUID(), "dashscope", "qwen",
                ModelUsagePort.Purpose.QA_GENERATION, 10))).isInstanceOf(Permit.class);
        UUID rejectedCall = UUID.randomUUID();
        expectDenied(limiter.acquire(request(group, rejectedCall, "dashscope", "qwen",
                ModelUsagePort.Purpose.QA_RERANK, 5)), DenialReason.REQUEST_LIMIT);
        assertThat(firstConnection.sync().hget(limiter.budgetKey("dashscope", "qwen"), "requests")).isEqualTo("1");
        assertThat(firstConnection.sync().hget(limiter.budgetKey("dashscope", "qwen"), "tokens")).isEqualTo("10");
        assertThat(firstConnection.sync().zscore(limiter.inflightKey("dashscope", "qwen"), rejectedCall.toString())).isNull();
    }

    @Test
    void expiredPermitFreesSlotAndVerifyFailsClosed() throws Exception {
        alignToSafeWindow(firstConnection);
        String group = "it-expiry";
        var first = recovered(firstConnection, group, 10, 100, 1, 50);
        var second = limiter(secondConnection, group, 10, 100, 1, 50);
        UUID firstId = UUID.randomUUID();
        var held = (Permit) first.acquire(request(group, firstId, "dashscope", "qwen",
                ModelUsagePort.Purpose.QA_GENERATION, 2));
        expectDenied(second.acquire(request(group, UUID.randomUUID(), "dashscope", "qwen",
                ModelUsagePort.Purpose.QA_GENERATION, 2)), DenialReason.IN_FLIGHT);
        long waitMillis = Math.max(0, held.expiresAt().toEpochMilli() - redisNowMillis(firstConnection)) + 100;
        Thread.sleep(waitMillis);
        assertThat(first.verify(held, Instant.now())).isFalse();
        var nextId = UUID.randomUUID();
        var next = (Permit) second.acquire(request(group, nextId, "dashscope", "qwen",
                ModelUsagePort.Purpose.QA_GENERATION, 2));
        assertThat(next.permitRef()).isEqualTo(nextId.toString());
        assertThat(firstConnection.sync().zscore(first.inflightKey("dashscope", "qwen"), firstId.toString())).isNull();
        assertThat(firstConnection.sync().zcard(first.inflightKey("dashscope", "qwen"))).isEqualTo(1L);
        assertThat(firstConnection.sync().hget(first.budgetKey("dashscope", "qwen"), "requests")).isEqualTo("2");
        assertThat(firstConnection.sync().hget(first.budgetKey("dashscope", "qwen"), "tokens")).isEqualTo("4");
    }

    @Test
    void partialKeyLossAndContinuityLossQuarantineEveryWorker() {
        String group = "it-loss";
        var first = recovered(firstConnection, group, 10, 100, 2, 100);
        var second = limiter(secondConnection, group, 10, 100, 2, 100);
        assertThat(first.acquire(request(group, UUID.randomUUID(), "dashscope", "qwen",
                ModelUsagePort.Purpose.QA_GENERATION, 2))).isInstanceOf(Permit.class);
        firstConnection.sync().del(first.budgetKey("dashscope", "qwen"));

        long before = redisNowMillis(firstConnection);
        var denied = expectDenied(first.acquire(request(group, UUID.randomUUID(), "dashscope", "qwen",
                ModelUsagePort.Purpose.QA_GENERATION, 1)), DenialReason.UNAVAILABLE);
        long barrier = 60_000L + 1_000L + 100L;
        assertThat(denied.retryAt().toEpochMilli()).isGreaterThanOrEqualTo(before + barrier);
        assertThat(firstConnection.sync().exists(first.budgetKey("dashscope", "qwen"))).isZero();
        assertThat(firstConnection.sync().exists(first.inflightKey("dashscope", "qwen"))).isZero();
        var shared = expectDenied(second.acquire(request(group, UUID.randomUUID(), "dashscope", "qwen",
                ModelUsagePort.Purpose.QA_GENERATION, 1)), DenialReason.UNAVAILABLE);
        assertThat(shared.retryAt()).isEqualTo(denied.retryAt());

        fastForwardBarrier(first, firstConnection);
        var recovered = (Permit) second.acquire(request(group, UUID.randomUUID(), "dashscope", "qwen",
                ModelUsagePort.Purpose.QA_GENERATION, 3));
        assertThat(recovered.permitId()).isNotNull();
        assertThat(firstConnection.sync().hget(first.budgetKey("dashscope", "qwen"), "requests")).isEqualTo("1");
        assertThat(firstConnection.sync().hget(first.budgetKey("dashscope", "qwen"), "tokens")).isEqualTo("3");

        firstConnection.sync().del(first.continuityKey("dashscope", "qwen"));
        expectDenied(second.acquire(request(group, UUID.randomUUID(), "dashscope", "qwen",
                ModelUsagePort.Purpose.QA_GENERATION, 1)), DenialReason.UNAVAILABLE);
        assertThat(firstConnection.sync().exists(first.budgetKey("dashscope", "qwen"))).isZero();
        assertThat(firstConnection.sync().exists(first.inflightKey("dashscope", "qwen"))).isZero();
    }

    @Test
    void changedRunIdQuarantinesAndUnavailableRedisFailsClosed() {
        String group = "it-run";
        var limiter = recovered(firstConnection, group, 10, 100, 2, 100);
        assertThat(limiter.acquire(request(group, UUID.randomUUID(), "dashscope", "qwen",
                ModelUsagePort.Purpose.QA_GENERATION, 2))).isInstanceOf(Permit.class);
        firstConnection.sync().hset(limiter.continuityKey("dashscope", "qwen"), "runId", "stale-run-id");
        var fresh = limiter(secondConnection, group, 10, 100, 2, 100);
        expectDenied(fresh.acquire(request(group, UUID.randomUUID(), "dashscope", "qwen",
                ModelUsagePort.Purpose.QA_GENERATION, 1)), DenialReason.UNAVAILABLE);
        assertThat(firstConnection.sync().exists(limiter.budgetKey("dashscope", "qwen"))).isZero();
        assertThat(firstConnection.sync().exists(limiter.inflightKey("dashscope", "qwen"))).isZero();

        var closedClient = RedisClient.create(url);
        var closed = closedClient.connect();
        closed.close();
        closedClient.shutdown();
        var unavailable = limiter(closed, "it-closed", 10, 100, 1, 100);
        expectDenied(unavailable.acquire(request("it-closed", UUID.randomUUID(), "dashscope", "qwen",
                ModelUsagePort.Purpose.QA_GENERATION, 1)), DenialReason.UNAVAILABLE);
        assertThat(unavailable.verify(Permit.of(UUID.randomUUID(), "it-closed", Instant.now(),
                Instant.now().plusSeconds(1), Instant.now().plusSeconds(2)), Instant.now())).isFalse();
        unavailable.release(UUID.randomUUID().toString());
    }

    @Test
    void naturalWindowRolloverDoesNotQuarantine() throws Exception {
        alignToSafeWindow(firstConnection);
        String group = "it-rollover";
        var limiter = recovered(firstConnection, group, 1, 100, 5, 1000);
        var first = (Permit) limiter.acquire(request(group, UUID.randomUUID(), "dashscope", "qwen",
                ModelUsagePort.Purpose.QA_GENERATION, 5));
        limiter.release(first.permitRef());
        long currentMinute = redisNowMillis(firstConnection) / 60_000;
        firstConnection.sync().hset(limiter.budgetKey("dashscope", "qwen"), "minute", Long.toString(currentMinute - 1));
        var next = (Permit) new RedisModelProviderLimiter(secondConnection.sync(), namespace, group, 1, 100,
                5, 1000).acquire(request(group, UUID.randomUUID(), "dashscope", "qwen",
                ModelUsagePort.Purpose.QA_GENERATION, 3));
        assertThat(next.permitId()).isNotNull();
        assertThat(firstConnection.sync().hget(limiter.budgetKey("dashscope", "qwen"), "requests")).isEqualTo("1");
        assertThat(firstConnection.sync().hget(limiter.budgetKey("dashscope", "qwen"), "tokens")).isEqualTo("3");
        assertThat(firstConnection.sync().hget(limiter.continuityKey("dashscope", "qwen"), "quarantineUntil")).isEqualTo("0");
    }

    @Test
    void separateModelsKeepIndependentQuotasAndUseDifferentRedisKeys() throws Exception {
        alignToSafeWindow(firstConnection);
        String group = "it-models";
        var first = limiter(firstConnection, group, 2, 100, 2, 1000);
        var second = limiter(secondConnection, group, 2, 100, 2, 1000);
        for (String model : java.util.List.of("model-a", "model-b")) {
            expectDenied(first.acquire(request(group, UUID.randomUUID(), "dashscope", model,
                    ModelUsagePort.Purpose.QA_GENERATION, 1)), DenialReason.UNAVAILABLE);
        }
        fastForwardBarrier(first, firstConnection, "model-a");
        fastForwardBarrier(first, firstConnection, "model-b");
        UUID firstCall = UUID.randomUUID();
        var permitA = (ModelProviderLimiter.Permit) first.acquire(request(group, firstCall, "dashscope",
                "model-a", ModelUsagePort.Purpose.QA_GENERATION, 60));
        assertThat(first.budgetKey("dashscope", "model-a"))
                .isNotEqualTo(first.budgetKey("dashscope", "model-b"));
        expectDenied(second.acquire(request(group, UUID.randomUUID(), "dashscope", "model-a",
                ModelUsagePort.Purpose.QA_RERANK, 50)), DenialReason.TOKEN_LIMIT);
        var permitB = (ModelProviderLimiter.Permit) second.acquire(request(group, UUID.randomUUID(), "dashscope",
                "model-b", ModelUsagePort.Purpose.QA_GENERATION, 60));
        assertThat(second.verify(permitA, Instant.now())).isTrue();
        assertThat(firstConnection.sync().hget(first.budgetKey("dashscope", "model-a"), "requests"))
                .isEqualTo("1");
        assertThat(firstConnection.sync().hget(first.budgetKey("dashscope", "model-b"), "requests"))
                .isEqualTo("1");
        firstConnection.sync().del(first.budgetKey("dashscope", "model-a"));
        expectDenied(first.acquire(request(group, UUID.randomUUID(), "dashscope", "model-a",
                ModelUsagePort.Purpose.QA_GENERATION, 1)), DenialReason.UNAVAILABLE);
        var permitB2 = (ModelProviderLimiter.Permit) second.acquire(request(group, UUID.randomUUID(), "dashscope",
                "model-b", ModelUsagePort.Purpose.QA_RERANK, 30));
        assertThat(permitB2.permitId()).isNotNull();
        first.release(permitA.permitRef());
        second.release(permitB.permitRef());
        second.release(permitB2.permitRef());
    }
}
