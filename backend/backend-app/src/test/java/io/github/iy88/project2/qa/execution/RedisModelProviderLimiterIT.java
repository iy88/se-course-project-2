package io.github.iy88.project2.qa.execution;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.junit.jupiter.api.Assumptions.assumeTrue;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.ArgumentMatchers.isNull;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

import io.github.iy88.project2.contracts.course.ModelBudgetPort;
import io.github.iy88.project2.contracts.course.ModelCosting;
import io.github.iy88.project2.contracts.course.ModelUsagePort;
import io.github.iy88.project2.course.contracts.model.GenerationProvider;
import io.github.iy88.project2.model.ModelAttemptStore;
import io.github.iy88.project2.model.ModelProviderLimiter;
import io.github.iy88.project2.model.ModelProviderLimiter.Decision;
import io.github.iy88.project2.model.ModelProviderLimiter.DenialReason;
import io.github.iy88.project2.model.ModelProviderLimiter.Denied;
import io.github.iy88.project2.model.ModelProviderLimiter.Permit;
import io.github.iy88.project2.model.ModelProviderLimiter.PermitRequest;
import io.github.iy88.project2.model.QaModelCallService;
import io.github.iy88.project2.model.QaModelCalls;
import io.lettuce.core.RedisClient;
import io.lettuce.core.api.StatefulRedisConnection;
import java.math.BigDecimal;
import java.time.Clock;
import java.time.Duration;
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
import org.springframework.mock.env.MockEnvironment;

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
        return new RedisModelProviderLimiter(redis.sync(), namespace, group, "dashscope",
                new RedisModelProviderLimiter.Generation("qwen", tokens, inFlight, 1000),
                new RedisModelProviderLimiter.Rerank("rerank", requests, tokens, inFlight, 1000), timeoutMillis);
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
        var operation = purpose == ModelUsagePort.Purpose.QA_RERANK
                ? ModelUsagePort.Operation.RERANK : ModelUsagePort.Operation.GENERATION;
        return new PermitRequest(callId, group, provider, model, operation, purpose, tokens, Instant.now().plusSeconds(60));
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
    void sharedQueueGrantsThreeForegroundCallsThenATitleInFifoOrderWithoutChargingWaiters()
            throws Exception {
        alignToSafeWindow(firstConnection);
        var one = recovered(firstConnection, "qa", 60_000, 100, 1, 30_000);
        var two = limiter(secondConnection, "qa", 60_000, 100, 1, 30_000);
        var redis = firstConnection.sync();
        String key = one.budgetKey("dashscope", "qwen");
        var active = (Permit) one.acquire(turn(ModelUsagePort.Purpose.QA_GENERATION));
        var requests = List.of(turn(ModelUsagePort.Purpose.QA_TITLE), turn(ModelUsagePort.Purpose.QA_GENERATION),
                turn(ModelUsagePort.Purpose.QA_PLAN), turn(ModelUsagePort.Purpose.QA_GENERATION),
                turn(ModelUsagePort.Purpose.QA_GENERATION), turn(ModelUsagePort.Purpose.QA_GENERATION));
        try (var executor = Executors.newVirtualThreadPerTaskExecutor()) {
            var pending = new ArrayList<java.util.concurrent.Future<Decision>>();
            for (var request : requests) {
                var worker = pending.size() % 2 == 0 ? two : one;
                pending.add(executor.submit(() -> worker.acquireWhenReady(request)));
                awaitWaiter(key, request);
            }
            assertThat(redis.hgetall(key)).containsEntry("tokens", "2").doesNotContainKeys("requests", "nextAt");
            one.release(active);
            for (int i : List.of(1, 2, 3, 0, 4, 5)) {
                var permit = (Permit) pending.get(i).get(3, TimeUnit.SECONDS);
                assertThat(permit.permitId()).isEqualTo(requests.get(i).callId());
                assertThat(redis.zcard(one.inflightKey("dashscope", "qwen"))).isOne();
                (i % 2 == 0 ? two : one).release(permit);
            }
            assertThat(redis.exists(key + ":waiters", key + ":foreground", key + ":titles")).isZero();
            assertThat(redis.hgetall(key)).containsEntry("tokens", "14").doesNotContainKeys("requests", "nextAt");
            assertThat(two.admissionCounters()).containsEntry("QA_TITLE.waited", 1L)
                    .containsEntry("QA_TITLE.granted", 1L);
        }
    }

    @Test
    void titleCannotFillOtherSlotsAndExpiredWaitersCannotBlockTheNextAnswer() throws Exception {
        var one = recovered(firstConnection, "qa", 60_000, 100, 2, 30_000);
        var two = limiter(secondConnection, "qa", 60_000, 100, 2, 30_000);
        String key = one.budgetKey("dashscope", "qwen");
        var first = (Permit) one.acquireWhenReady(turn(ModelUsagePort.Purpose.QA_TITLE));
        var waiting = turn(ModelUsagePort.Purpose.QA_TITLE);
        try (var executor = Executors.newVirtualThreadPerTaskExecutor()) {
            var next = executor.submit(() -> two.acquireWhenReady(waiting));
            awaitWaiter(key, waiting);
            firstConnection.sync().zadd(key + ":foreground", 0, "lost-lease");
            firstConnection.sync().zadd(key + ":foreground", 1, "dead-worker");
            firstConnection.sync().zadd(key + ":waiters", 1, "dead-worker");
            var answer = (Permit) one.acquireWhenReady(turn(ModelUsagePort.Purpose.QA_GENERATION));
            assertThat(next.isDone()).isFalse();
            one.release(first);
            two.release((Permit) next.get(3, TimeUnit.SECONDS));
            one.release(answer);
            assertThat(firstConnection.sync().exists(key + ":waiters", key + ":foreground", key + ":titles"))
                    .isZero();
        }
    }

    @Test
    void anInterruptedWaiterDoesNotConsumeCapacityOrKeepItsPlace() throws Exception {
        alignToSafeWindow(firstConnection);
        var one = recovered(firstConnection, "qa", 60_000, 100, 1, 30_000);
        var two = limiter(secondConnection, "qa", 60_000, 100, 1, 30_000);
        String key = one.budgetKey("dashscope", "qwen");
        var active = (Permit) one.acquireWhenReady(turn(ModelUsagePort.Purpose.QA_GENERATION));
        var waiting = turn(ModelUsagePort.Purpose.QA_TITLE);
        var result = new java.util.concurrent.CompletableFuture<Decision>();
        var waiter = Thread.startVirtualThread(() -> result.complete(two.acquireWhenReady(waiting)));
        awaitWaiter(key, waiting);
        waiter.interrupt();
        expectDenied(result.get(3, TimeUnit.SECONDS), DenialReason.UNAVAILABLE);
        assertThat(firstConnection.sync().hget(key, "requests")).isNull();
        assertThat(firstConnection.sync().hget(key, "tokens")).isEqualTo("2");
        one.release(active);
        var next = (Permit) one.acquireWhenReady(turn(ModelUsagePort.Purpose.QA_TITLE));
        one.release(next);
        assertThat(firstConnection.sync().exists(key + ":titles", key + ":waiters")).isZero();
    }

    @Test
    void confirmedReceiptReleasesOnlyUnusedTokensOnceAndWakesAnotherWorker() throws Exception {
        alignToSafeWindow(firstConnection);
        var one = recovered(firstConnection, "qa", 60_000, 100, 2, 30_000);
        var two = limiter(secondConnection, "qa", 60_000, 100, 2, 30_000);
        var redis = firstConnection.sync();
        String key = one.budgetKey("dashscope", "qwen");
        var active = (Permit) one.acquireWhenReady(request("qa", UUID.randomUUID(), "dashscope", "qwen",
                ModelUsagePort.Purpose.QA_GENERATION, 100));
        var waiting = turn(ModelUsagePort.Purpose.QA_TITLE);
        try (var executor = Executors.newVirtualThreadPerTaskExecutor()) {
            var pending = executor.submit(() -> two.acquireWhenReady(waiting));
            awaitWaiter(key, waiting);
            assertThat(redis.hget(key, "tokens")).isEqualTo("100");
            one.release(active, 5L, false);
            var title = (Permit) pending.get(3, TimeUnit.SECONDS);
            one.release(active, 1L, false);
            assertThat(redis.hget(key, "requests")).isNull();
            assertThat(redis.hget(key, "tokens")).isEqualTo("7");
            two.release(title, 4L, false);
            assertThat(redis.hget(key, "tokens")).isEqualTo("9");
            assertThat(two.admissionCounters()).containsEntry("QA_TITLE.wait.TOKEN_LIMIT", 1L);
            assertThat(redis.pttl(key + ":estimates")).isPositive().isLessThanOrEqualTo(60_000L);
        }
    }

    @Test
    void staleOrMissingReceiptsCannotCreditANewWindowAndThrottlingIsShared() throws Exception {
        alignToSafeWindow(firstConnection);
        var one = recovered(firstConnection, "qa", 60_000, 100, 2, 30_000);
        var two = limiter(secondConnection, "qa", 60_000, 100, 2, 30_000);
        var redis = firstConnection.sync();
        String key = one.budgetKey("dashscope", "qwen");
        var expired = (Permit) one.acquireWhenReady(turn(ModelUsagePort.Purpose.QA_GENERATION));
        redis.del(key + ":estimates");
        one.release(expired, 1L, false);
        assertThat(redis.hget(key, "tokens")).isEqualTo("2");
        var throttled = (Permit) one.acquireWhenReady(turn(ModelUsagePort.Purpose.QA_TITLE));
        one.release(throttled, null, true);
        var next = turn(ModelUsagePort.Purpose.QA_GENERATION);
        expectDenied(two.acquire(next), DenialReason.PROVIDER_BACKOFF);
        assertThat(redis.hget(key, "requests")).isNull();
        assertThat(redis.hget(key, "tokens")).isEqualTo("4");
        var resumed = (Permit) two.acquireWhenReady(next);
        assertThat(two.admissionCounters()).containsEntry("QA_GENERATION.wait.PROVIDER_BACKOFF", 1L);
        two.release(resumed, null, true);
        assertThat(redis.hget(key, "throttleMs")).isEqualTo("2000");
    }

    @Test
    void aConfirmedThrottleBlocksAnotherWorkerBeforeSettlementEvenWhenSettlementFails() throws Exception {
        var store = mock(ModelAttemptStore.class);
        var budget = mock(ModelBudgetPort.class);
        UUID id = UUID.randomUUID();
        UUID accountId = UUID.randomUUID();
        var actor = ModelBudgetPort.Actor.account(accountId);
        var one = recovered(firstConnection, "qa", 60_000, 100, 4, 30_000);
        var two = limiter(secondConnection, "qa", 60_000, 100, 4, 30_000);
        var service = new QaModelCallService(store, budget, one, "qa", Clock.systemUTC(),
                Duration.ofSeconds(60), Duration.ofSeconds(60), Duration.ofMinutes(3));
        when(store.prepareAuthorized(any(), any(), eq(budget))).thenAnswer(invocation -> {
            ModelBudgetPort.AuthorizationRequest request = invocation.getArgument(1);
            return new ModelBudgetPort.Authorization(id, ModelBudgetPort.BudgetMode.STUDENT_OR_TEACHER,
                    false, accountId, "v1", UUID.randomUUID(), 1L, 1L, 1L, null, null,
                    BigDecimal.ONE, Instant.now(), request.sendBefore(), ModelCosting.GENERATION);
        });
        when(store.confirmDispatch(eq(id), any())).thenReturn(true);
        var next = turn(ModelUsagePort.Purpose.QA_TITLE);
        when(store.finishSettled(any(), any(), any(), eq("GENERATION_RATE_LIMITED"), eq(budget),
                eq(false), isNull())).thenAnswer(invocation -> {
                    expectDenied(two.acquire(next), DenialReason.PROVIDER_BACKOFF);
                    throw new IllegalStateException("settlement failed");
                });
        alignToSafeWindow(firstConnection);
        var call = new QaModelCalls.QaCall(null, null, id, null, 0L, null, null, null, null,
                null, "dashscope", "qwen", ModelUsagePort.Operation.GENERATION, ModelUsagePort.Purpose.QA_GENERATION,
                actor, "v1", ModelCosting.GENERATION, 42L, Instant.now().plusSeconds(30), null, null, null);
        assertThatThrownBy(() -> service.call(call, invocation -> {
            invocation.verifySendWindow();
            return QaModelCalls.ProviderReply.failure("GENERATION_RATE_LIMITED", true);
        })).isInstanceOf(IllegalStateException.class).hasMessage("settlement failed");
        expectDenied(two.acquire(next), DenialReason.PROVIDER_BACKOFF);
        var key = one.budgetKey("dashscope", "qwen");
        assertThat(firstConnection.sync().hgetall(key)).doesNotContainKeys("requests", "nextAt")
                .containsEntry("tokens", "42").containsEntry("throttleMs", "1000");
        assertThat(one.admissionCounters()).containsEntry("provider.throttled", 1L);
    }

    @Test
    void aThrottleStopsPreviouslyGrantedDispatchButNotTheRenewalOfAnActiveStream() throws Exception {
        alignToSafeWindow(firstConnection);
        var one = recovered(firstConnection, "qa", 60_000, 100, 4, 30_000);
        var two = limiter(secondConnection, "qa", 60_000, 100, 4, 30_000);
        var pending = (Permit) two.acquireWhenReady(turn(ModelUsagePort.Purpose.QA_GENERATION));
        var limited = (Permit) one.acquireWhenReady(turn(ModelUsagePort.Purpose.QA_GENERATION));
        assertThat(two.verify(pending, Instant.now())).isTrue();
        one.release(limited, null, true);
        assertThat(two.verify(pending, Instant.now())).isFalse();
        assertThat(two.renew(pending)).isTrue();
        two.release(pending);
    }

    @Test
    void workersRetainTheirFifoOrderAcrossAProviderCooldownLongerThanTheWaiterLease() throws Exception {
        alignToSafeWindow(firstConnection);
        var one = recovered(firstConnection, "qa", 60_000, 100, 1, 30_000);
        var two = limiter(secondConnection, "qa", 60_000, 100, 1, 30_000);
        var redis = firstConnection.sync();
        String key = one.budgetKey("dashscope", "qwen");
        var active = (Permit) one.acquireWhenReady(turn(ModelUsagePort.Purpose.QA_GENERATION));
        redis.hset(key, "lastThrottle", Long.toString(redisNowMillis(firstConnection)));
        redis.hset(key, "throttleMs", "2000");
        one.release(active, null, true);
        assertThat(redis.hget(key, "throttleMs")).isEqualTo("4000");
        var earlier = turn(ModelUsagePort.Purpose.QA_GENERATION);
        var later = turn(ModelUsagePort.Purpose.QA_PLAN);
        try (var executor = Executors.newVirtualThreadPerTaskExecutor()) {
            var first = executor.submit(() -> two.acquireWhenReady(earlier));
            awaitWaiter(key, earlier);
            var second = executor.submit(() -> one.acquireWhenReady(later));
            awaitWaiter(key, later);
            assertThat(redis.zrange(key + ":foreground", 0, -1))
                    .containsExactly(earlier.callId().toString(), later.callId().toString());
            assertThat(redis.hget(key, "requests")).isNull();
            var granted = (Permit) first.get(6, TimeUnit.SECONDS);
            assertThat(second.isDone()).isFalse();
            two.release(granted);
            one.release((Permit) second.get(3, TimeUnit.SECONDS));
            assertThat(redis.exists(key + ":waiters", key + ":foreground")).isZero();
        }
    }

    @Test
    void stopsBeforeDeadlineAndNeverEnqueuesImpossibleOrQuarantinedRequests() throws Exception {
        alignToSafeWindow(firstConnection);
        var one = recovered(firstConnection, "qa", 1, 100, 1, 30_000);
        String key = one.budgetKey("dashscope", "qwen");
        var active = (Permit) one.acquireWhenReady(turn(ModelUsagePort.Purpose.QA_GENERATION));
        var shortCall = new PermitRequest(UUID.randomUUID(), "qa", "dashscope", "qwen",
                ModelUsagePort.Operation.GENERATION, ModelUsagePort.Purpose.QA_GENERATION, 2,
                Instant.now().plusSeconds(1));
        expectDenied(one.acquireWhenReady(shortCall), DenialReason.IN_FLIGHT);
        expectDenied(one.acquireWhenReady(request("qa", UUID.randomUUID(), "dashscope", "qwen",
                ModelUsagePort.Purpose.QA_TITLE, 101)), DenialReason.TOKEN_LIMIT);
        assertThat(firstConnection.sync().hget(key, "requests")).isNull();
        one.release(active);
        firstConnection.sync().del(one.continuityKey("dashscope", "qwen"));
        expectDenied(one.acquireWhenReady(turn(ModelUsagePort.Purpose.QA_TITLE)), DenialReason.UNAVAILABLE);
        assertThat(firstConnection.sync().exists(key + ":waiters", key + ":foreground", key + ":titles"))
                .isZero();
    }

    private static PermitRequest turn(ModelUsagePort.Purpose purpose) {
        return request("qa", UUID.randomUUID(), "dashscope", "qwen", purpose, 2);
    }

    private void awaitWaiter(String key, PermitRequest request) throws InterruptedException {
        long until = System.nanoTime() + TimeUnit.SECONDS.toNanos(3);
        while (firstConnection.sync().zscore(key + ":waiters", request.callId().toString()) == null) {
            assertThat(System.nanoTime()).isLessThan(until);
            Thread.sleep(10);
        }
    }

    @Test
    void freshAuthorizationCannotErasePartialStateOrShortenAnExistingBarrier() {
        var limiter = limiter(firstConnection, "incomplete", 10, 100, 1, 60000);
        var redis = firstConnection.sync();
        redis.hset(limiter.budgetKey("dashscope", "qwen"), "tokens", "3");
        limiter.initialize((kind, prepare) -> prepare.accept(true));
        String guard = limiter.continuityKey("dashscope", "qwen");
        String until = redis.hget(guard, "quarantineUntil");
        assertThat(Long.parseLong(until)).isGreaterThan(redisNowMillis(firstConnection));
        limiter.initialize((kind, prepare) -> prepare.accept(true));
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
        assertThat(firstConnection.sync().hget(first.budgetKey("dashscope", "qwen"), "requests")).isNull();
        assertThat(firstConnection.sync().hget(first.budgetKey("dashscope", "qwen"), "tokens")).isEqualTo("7");
        assertThat(firstConnection.sync().zcard(first.inflightKey("dashscope", "qwen"))).isEqualTo(1L);
        assertThat(firstConnection.sync().zscore(first.inflightKey("dashscope", "qwen"), callId.toString()))
                .isEqualTo((double) permit.expiresAt().toEpochMilli());
        assertThat(first.verify(permit, Instant.now())).isTrue();
        assertThat(second.verify(permit, Instant.now())).isTrue();

        var duplicate = (Permit) first.acquire(request(group, callId, "dashscope", "qwen",
                ModelUsagePort.Purpose.QA_GENERATION, 99));
        assertThat(duplicate).isEqualTo(permit);
        assertThat(firstConnection.sync().hget(first.budgetKey("dashscope", "qwen"), "requests")).isNull();
        assertThat(firstConnection.sync().hget(first.budgetKey("dashscope", "qwen"), "tokens")).isEqualTo("7");

        var sharedPermit = (Permit) second.acquire(request(group, UUID.randomUUID(), "dashscope", "qwen",
                ModelUsagePort.Purpose.QA_PLAN, 4));
        assertThat(sharedPermit.permitRef()).isNotEqualTo(callId.toString());
        assertThat(firstConnection.sync().hget(first.budgetKey("dashscope", "qwen"), "requests")).isNull();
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
        assertThat(firstConnection.sync().hget(first.budgetKey("dashscope", "qwen"), "requests")).isNull();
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
        assertThat(firstConnection.sync().hget(first.budgetKey("dashscope", "qwen"), "requests")).isNull();
        assertThat(firstConnection.sync().hget(first.budgetKey("dashscope", "qwen"), "tokens")).isEqualTo("20");
        assertThat(firstConnection.sync().zcard(first.inflightKey("dashscope", "qwen"))).isEqualTo(1L);

        first.release(winner);
        first.release(winner);
        assertThat(firstConnection.sync().zcard(first.inflightKey("dashscope", "qwen"))).isZero();
        assertThat(firstConnection.sync().hget(first.budgetKey("dashscope", "qwen"), "requests")).isNull();
        assertThat(firstConnection.sync().hget(first.budgetKey("dashscope", "qwen"), "tokens")).isEqualTo("20");
        assertThat(first.verify(winner, Instant.now())).isFalse();

        var next = (Permit) second.acquire(request(group, UUID.randomUUID(), "dashscope", "qwen",
                ModelUsagePort.Purpose.QA_GENERATION, 30));
        assertThat(firstConnection.sync().hget(first.budgetKey("dashscope", "qwen"), "requests")).isNull();
        assertThat(firstConnection.sync().hget(first.budgetKey("dashscope", "qwen"), "tokens")).isEqualTo("50");
        var tokenDenied = expectDenied(first.acquire(request(group, UUID.randomUUID(), "dashscope", "qwen",
                ModelUsagePort.Purpose.QA_GENERATION, 951)), DenialReason.TOKEN_LIMIT);
        assertThat(tokenDenied.retryAt()).isAfter(Instant.now());
        assertThat(firstConnection.sync().hget(first.budgetKey("dashscope", "qwen"), "requests")).isNull();
        assertThat(firstConnection.sync().hget(first.budgetKey("dashscope", "qwen"), "tokens")).isEqualTo("50");
        assertThat(firstConnection.sync().zcard(first.inflightKey("dashscope", "qwen"))).isEqualTo(1L);
        first.release(next);
    }

    @Test
    void rerankRequestBudgetIsSharedAndDoesNotPacePlanningAnswersOrTitles() throws Exception {
        alignToSafeWindow(firstConnection);
        var first = limiter(firstConnection, "qa", 1, 1000, 1, 30_000);
        var second = limiter(secondConnection, "qa", 1, 1000, 1, 30_000);
        first.initialize((kind, prepare) -> prepare.accept(true));
        var redis = firstConnection.sync();
        String rankKey = first.budgetKey("dashscope", "rerank");
        var rank = (Permit) first.acquireWhenReady(rerank(10));
        second.release(rank, 7L, false);
        var rejected = rerank(5);
        expectDenied(second.acquire(rejected), DenialReason.REQUEST_LIMIT);
        assertThat(redis.zscore(first.inflightKey("dashscope", "rerank"), rejected.callId().toString())).isNull();
        var shortCall = new PermitRequest(UUID.randomUUID(), "qa", "dashscope", "rerank",
                ModelUsagePort.Operation.RERANK, ModelUsagePort.Purpose.QA_RERANK, 3, Instant.now().plusSeconds(2));
        expectDenied(second.acquireWhenReady(shortCall), DenialReason.PACING);
        assertThat(redis.hgetall(rankKey)).containsEntry("requests", "1").containsEntry("tokens", "7")
                .containsKey("nextAt");
        for (int i = 0; i < 24; ++i) {
            for (var purpose : List.of(ModelUsagePort.Purpose.QA_PLAN, ModelUsagePort.Purpose.QA_GENERATION,
                    ModelUsagePort.Purpose.QA_TITLE)) {
                var permit = (Permit) second.acquireWhenReady(turn(purpose));
                first.release(permit, 1L, false);
            }
        }
        assertThat(redis.hgetall(first.budgetKey("dashscope", "qwen"))).containsEntry("tokens", "72")
                .doesNotContainKeys("requests", "nextAt");
        assertThat(second.admissionCounters()).containsEntry("QA_RERANK.wait.PACING", 1L)
                .doesNotContainKeys("QA_PLAN.wait.PACING", "QA_GENERATION.wait.PACING", "QA_TITLE.wait.PACING");
    }

    @Test
    void workerConfigurationEnforcesSeparateSharedBudgetsAcrossInstances() throws Exception {
        alignToSafeWindow(firstConnection);
        var provider = mock(GenerationProvider.class);
        when(provider.provider()).thenReturn("dashscope");
        var env = new MockEnvironment().withProperty("REDIS_NAMESPACE", namespace)
                .withProperty("MODEL_QUOTA_GROUP", "qa")
                .withProperty("MODEL_EXECUTION_LEASE_MS", "60000")
                .withProperty("DASHSCOPE_GENERAL_MODEL", "qwen")
                .withProperty("DASHSCOPE_RERANKER_MODEL", "rerank")
                .withProperty("MODEL_TOKENS_PER_MINUTE", "5000000")
                .withProperty("MODEL_MAX_INFLIGHT", "16")
                .withProperty("RERANK_REQUESTS_PER_MINUTE", "2400")
                .withProperty("RERANK_TOKENS_PER_MINUTE", "7200000")
                .withProperty("MODEL_SEND_WINDOW_MS", "5000")
                .withProperty("RERANK_SEND_WINDOW_MS", "3100")
                .withProperty("RERANK_MAX_INFLIGHT", "8");
        var config = new ModelExecutionConfiguration();
        var one = config.modelProviderLimiter(firstConnection, env, provider, (kind, prepare) -> prepare.accept(true));
        var two = config.modelProviderLimiter(secondConnection, env, provider, (kind, prepare) -> prepare.accept(false));
        var held = new ArrayList<Permit>();
        for (int i = 0; i < 16; i++) {
            var worker = (i % 2 == 0 ? one : two);
            held.add((Permit) worker.acquireWhenReady(turn(ModelUsagePort.Purpose.QA_GENERATION)));
            if (i < 8) {
                held.add((Permit) worker.acquire(rerank(1)));
            }
        }
        assertThat(held.get(0).sendBefore()).isEqualTo(held.get(0).grantedAt().plusMillis(5000));
        assertThat(held.get(1).sendBefore()).isEqualTo(held.get(1).grantedAt().plusMillis(3100));
        assertThat(held).allSatisfy(p -> assertThat(p.expiresAt()).isEqualTo(p.sendBefore().plusSeconds(60)));
        expectDenied(one.acquire(turn(ModelUsagePort.Purpose.QA_TITLE)), DenialReason.IN_FLIGHT);
        expectDenied(two.acquire(rerank(1)), DenialReason.IN_FLIGHT);
        held.forEach(two::release);
        expectDenied(two.acquire(request("qa", UUID.randomUUID(), "dashscope", "qwen",
                ModelUsagePort.Purpose.QA_PLAN, 5_000_000)), DenialReason.TOKEN_LIMIT);
        expectDenied(one.acquire(rerank(7_200_000)), DenialReason.TOKEN_LIMIT);
        assertThat(one.acquire(rerank(7_199_992))).isInstanceOf(Permit.class);
        assertThat(two.acquire(request("qa", UUID.randomUUID(), "dashscope", "qwen",
                ModelUsagePort.Purpose.QA_PLAN, 4_999_968))).isInstanceOf(Permit.class);
    }

    private static PermitRequest rerank(long tokens) {
        return request("qa", UUID.randomUUID(), "dashscope", "rerank", ModelUsagePort.Purpose.QA_RERANK, tokens);
    }

    @Test
    void rerankHasIndependentTokensSlotsAndProviderCooldownAcrossWorkers() throws Exception {
        alignToSafeWindow(firstConnection);
        var one = distinct(firstConnection);
        var two = distinct(secondConnection);
        one.initialize((kind, prepare) -> prepare.accept(true));
        expectDenied(one.acquireWhenReady(rerank(81)), DenialReason.TOKEN_LIMIT);
        var first = (Permit) one.acquireWhenReady(rerank(30));
        expectDenied(two.acquire(rerank(51)), DenialReason.TOKEN_LIMIT);
        expectDenied(two.acquire(rerank(3)), DenialReason.IN_FLIGHT);
        var body = (Permit) two.acquireWhenReady(request("qa", UUID.randomUUID(), "dashscope", "qwen",
                ModelUsagePort.Purpose.QA_GENERATION, 200));
        assertThat(two.verify(first, Instant.now())).isTrue();
        two.release(first, 5L, true);
        expectDenied(one.acquire(rerank(5)), DenialReason.PROVIDER_BACKOFF);
        assertThat(one.verify(body, Instant.now())).isTrue();
        assertThat(firstConnection.sync().hgetall(two.budgetKey("dashscope", "rerank")))
                .containsEntry("tokens", "5").containsEntry("requests", "1").containsKey("blockedUntil");
        one.release(body, 100L, true);
        assertThat(firstConnection.sync().hgetall(one.budgetKey("dashscope", "qwen")))
                .containsEntry("tokens", "100").containsKey("blockedUntil").doesNotContainKeys("requests", "nextAt");
    }

    private RedisModelProviderLimiter distinct(StatefulRedisConnection<String, String> connection) {
        return new RedisModelProviderLimiter(connection.sync(), namespace, "qa", "dashscope",
                new RedisModelProviderLimiter.Generation("qwen", 500, 2, 1000),
                new RedisModelProviderLimiter.Rerank("rerank", 2400, 80, 1, 1000), 30_000);
    }

    @Test
    void losingRerankRequestCountOrGenerationTokenCountInvalidatesOnlyThatGroup() {
        var one = distinct(firstConnection);
        var two = distinct(secondConnection);
        one.initialize((kind, prepare) -> prepare.accept(true));
        var redis = firstConnection.sync();
        var rank = (Permit) one.acquire(rerank(1));
        one.release(rank);
        redis.hdel(one.budgetKey("dashscope", "rerank"), "requests");
        expectDenied(two.acquire(rerank(1)), DenialReason.UNAVAILABLE);
        var title = (Permit) two.acquire(turn(ModelUsagePort.Purpose.QA_TITLE));
        one.release(title);
        redis.hdel(one.budgetKey("dashscope", "qwen"), "tokens");
        expectDenied(one.acquire(turn(ModelUsagePort.Purpose.QA_GENERATION)), DenialReason.UNAVAILABLE);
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
        assertThat(firstConnection.sync().hget(first.budgetKey("dashscope", "qwen"), "requests")).isNull();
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
        assertThat(firstConnection.sync().hget(first.budgetKey("dashscope", "qwen"), "requests")).isNull();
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
        unavailable.release(Permit.of(UUID.randomUUID(), "it-closed", Instant.now(),
                Instant.now().plusSeconds(1), Instant.now().plusSeconds(2)));
    }

    @Test
    void naturalWindowRolloverDoesNotQuarantine() throws Exception {
        alignToSafeWindow(firstConnection);
        String group = "it-rollover";
        var limiter = recovered(firstConnection, group, 1, 100, 5, 1000);
        var first = (Permit) limiter.acquire(request(group, UUID.randomUUID(), "dashscope", "qwen",
                ModelUsagePort.Purpose.QA_GENERATION, 5));
        limiter.release(first);
        long currentMinute = redisNowMillis(firstConnection) / 60_000;
        firstConnection.sync().hset(limiter.budgetKey("dashscope", "qwen"), "minute", Long.toString(currentMinute - 1));
        var next = (Permit) limiter(secondConnection, group, 1, 100, 5, 1000).acquire(request(group, UUID.randomUUID(), "dashscope", "qwen",
                ModelUsagePort.Purpose.QA_GENERATION, 3));
        assertThat(next.permitId()).isNotNull();
        assertThat(firstConnection.sync().hget(limiter.budgetKey("dashscope", "qwen"), "requests")).isNull();
        assertThat(firstConnection.sync().hget(limiter.budgetKey("dashscope", "qwen"), "tokens")).isEqualTo("3");
        assertThat(firstConnection.sync().hget(limiter.continuityKey("dashscope", "qwen"), "quarantineUntil")).isEqualTo("0");
    }

    @Test
    void separateModelsKeepIndependentQuotasAndUseDifferentRedisKeys() throws Exception {
        alignToSafeWindow(firstConnection);
        String group = "it-models";
        var first = limiter(firstConnection, group, 2, 100, 2, 1000);
        var second = limiter(secondConnection, group, 2, 100, 2, 1000);
        expectDenied(first.acquire(request(group, UUID.randomUUID(), "dashscope", "qwen",
                ModelUsagePort.Purpose.QA_GENERATION, 1)), DenialReason.UNAVAILABLE);
        expectDenied(first.acquire(request(group, UUID.randomUUID(), "dashscope", "rerank",
                ModelUsagePort.Purpose.QA_RERANK, 1)), DenialReason.UNAVAILABLE);
        fastForwardBarrier(first, firstConnection, "qwen");
        fastForwardBarrier(first, firstConnection, "rerank");
        UUID firstCall = UUID.randomUUID();
        var permitA = (ModelProviderLimiter.Permit) first.acquire(request(group, firstCall, "dashscope",
                "qwen", ModelUsagePort.Purpose.QA_GENERATION, 60));
        assertThat(first.budgetKey("dashscope", "qwen"))
                .isNotEqualTo(first.budgetKey("dashscope", "rerank"));
        expectDenied(second.acquire(request(group, UUID.randomUUID(), "dashscope", "qwen",
                ModelUsagePort.Purpose.QA_TITLE, 50)), DenialReason.TOKEN_LIMIT);
        var permitB = (ModelProviderLimiter.Permit) second.acquire(request(group, UUID.randomUUID(), "dashscope",
                "rerank", ModelUsagePort.Purpose.QA_RERANK, 60));
        assertThat(second.verify(permitA, Instant.now())).isTrue();
        assertThat(firstConnection.sync().hget(first.budgetKey("dashscope", "qwen"), "requests")).isNull();
        assertThat(firstConnection.sync().hget(first.budgetKey("dashscope", "rerank"), "requests"))
                .isEqualTo("1");
        firstConnection.sync().del(first.budgetKey("dashscope", "qwen"));
        expectDenied(first.acquire(request(group, UUID.randomUUID(), "dashscope", "qwen",
                ModelUsagePort.Purpose.QA_GENERATION, 1)), DenialReason.UNAVAILABLE);
        var permitB2 = (ModelProviderLimiter.Permit) second.acquire(request(group, UUID.randomUUID(), "dashscope",
                "rerank", ModelUsagePort.Purpose.QA_RERANK, 30));
        assertThat(permitB2.permitId()).isNotNull();
        first.release(permitA);
        second.release(permitB);
        second.release(permitB2);
    }
}
