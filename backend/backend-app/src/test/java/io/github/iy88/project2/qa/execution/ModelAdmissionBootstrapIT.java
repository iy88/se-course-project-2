package io.github.iy88.project2.qa.execution;

import static org.assertj.core.api.Assertions.assertThat;
import static org.junit.jupiter.api.Assumptions.assumeTrue;

import io.github.iy88.project2.contracts.course.EmbeddingAdmissionPort;
import io.github.iy88.project2.contracts.course.ModelUsagePort;
import io.github.iy88.project2.model.ModelProviderLimiter;
import io.github.iy88.project2.redis.RedisNamespace;
import io.github.iy88.project2.search.admission.EmbeddingAdmissionSettings;
import io.github.iy88.project2.search.admission.RedisEmbeddingAdmission;
import io.lettuce.core.RedisClient;
import io.lettuce.core.api.StatefulRedisConnection;
import java.time.Instant;
import java.util.UUID;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.Executors;
import java.util.concurrent.TimeUnit;
import org.flywaydb.core.Flyway;
import org.junit.jupiter.api.Test;
import org.postgresql.ds.PGSimpleDataSource;
import org.springframework.jdbc.core.JdbcTemplate;

class ModelAdmissionBootstrapIT {
    private final String namespace = "cold:" + UUID.randomUUID();
    private static final String PROVIDER = "dashscope";
    private static final String MODEL = "qwen3.8-flash";
    private static final String RERANK = "qwen3.7-text-rerank";

    @Test
    void replicasShareOneFreshStartAndNeverRecreateItAfterRedisLoss() throws Exception {
        String pg = System.getenv("I02_PG_TEST_URL");
        String cache = System.getenv("I02_REDIS_TEST_URL");
        assumeTrue(pg != null && pg.matches("jdbc:postgresql://127[.]0[.]0[.]1:[0-9]+/issue81_scope_it"));
        assumeTrue(cache != null && cache.matches("redis://127[.]0[.]0[.]1:[0-9]+/[0-9]+"));
        var admin = new JdbcTemplate(source(pg));
        String name = "admission_" + UUID.randomUUID().toString().replace("-", "");
        var client = RedisClient.create(cache);
        admin.execute("CREATE DATABASE " + name);
        try (var first = client.connect(); var second = client.connect()) {
            var database = source(pg.substring(0, pg.lastIndexOf('/') + 1) + name);
            var jdbc = new JdbcTemplate(database);
            jdbc.execute("CREATE EXTENSION vector");
            Flyway.configure().dataSource(database).load().migrate();
            try {
                concurrentStartup(database, first, second);
                assertThat(jdbc.queryForObject("""
                        SELECT count(*) FROM public.model_admission_bootstrap WHERE initialized_at IS NOT NULL
                        """, Integer.class)).isEqualTo(3);
                verifyAdmissionAndRestart(database, first, second);
                verifyLoss(database, first, second);
            } finally {
                new RedisNamespace(first.sync(), namespace).clearNamespace();
            }
        } finally {
            client.shutdown();
            admin.execute("DROP DATABASE " + name);
        }
    }

    private void concurrentStartup(PGSimpleDataSource database, StatefulRedisConnection<String, String> one,
            StatefulRedisConnection<String, String> two) throws Exception {
        var start = new CountDownLatch(1);
        try (var pool = Executors.newVirtualThreadPerTaskExecutor()) {
            var a = pool.submit(() -> {
                start.await();
                return initialize(database, one);
            });
            var b = pool.submit(() -> {
                start.await();
                return initialize(database, two);
            });
            start.countDown();
            var limiter = a.get(15, TimeUnit.SECONDS);
            b.get(15, TimeUnit.SECONDS);
            assertThat(one.sync().exists(limiter.budgetKey(PROVIDER, MODEL), limiter.inflightKey(PROVIDER, MODEL),
                    limiter.budgetKey(PROVIDER, RERANK), limiter.inflightKey(PROVIDER, RERANK),
                    namespace + ":{embedding:it}:inflight", namespace + ":{embedding:it}:budget")).isZero();
        }
    }

    private void verifyAdmissionAndRestart(PGSimpleDataSource database,
            StatefulRedisConnection<String, String> one, StatefulRedisConnection<String, String> two) {
        var redis = one.sync();
        var limiter = initialize(database, one);
        assertThat(embedding(one).acquire(UUID.randomUUID(), 7)).isInstanceOf(EmbeddingAdmissionPort.Allocated.class);
        assertThat(limiter.acquire(request(RERANK))).isInstanceOf(ModelProviderLimiter.Permit.class);
        var permit = (ModelProviderLimiter.Permit) limiter.acquire(request(MODEL));
        String budget = limiter.budgetKey(PROVIDER, MODEL);
        var before = redis.hgetall(budget);
        assertThat(before).containsEntry("tokens", "77").doesNotContainKeys("requests", "nextAt");
        assertThat(redis.hgetall(limiter.budgetKey(PROVIDER, RERANK)))
                .containsEntry("requests", "1").containsEntry("tokens", "77");
        var next = initialize(database, two);
        assertThat(redis.hgetall(budget)).isEqualTo(before);
        assertThat(redis.zscore(limiter.inflightKey(PROVIDER, MODEL), permit.permitRef())).isNotNull();
        assertThat(next.acquire(request(MODEL))).isInstanceOfSatisfying(ModelProviderLimiter.Denied.class,
                denied -> assertThat(denied.reason()).isEqualTo(ModelProviderLimiter.DenialReason.IN_FLIGHT));
        next.release(permit);
        assertThat(next.acquire(request(MODEL))).isInstanceOf(ModelProviderLimiter.Permit.class);
    }

    private void verifyLoss(PGSimpleDataSource database,
            StatefulRedisConnection<String, String> one, StatefulRedisConnection<String, String> two) {
        var redis = one.sync();
        new RedisNamespace(redis, namespace).clearNamespace();
        long before = Long.parseLong(redis.time().getFirst()) * 1000;
        var limiter = initialize(database, one);
        String key = limiter.continuityKey(PROVIDER, MODEL);
        long until = Long.parseLong(redis.hget(key, "quarantineUntil"));
        assertThat(until).isGreaterThanOrEqualTo(before + 121_000);
        var next = initialize(database, two);
        assertThat(redis.hget(key, "quarantineUntil")).isEqualTo(Long.toString(until));
        assertThat(next.acquire(request(MODEL))).isInstanceOfSatisfying(ModelProviderLimiter.Denied.class,
                denied -> assertThat(denied.retryAt()).isEqualTo(Instant.ofEpochMilli(until)));
        assertThat(next.acquire(request(RERANK))).isInstanceOf(ModelProviderLimiter.Denied.class);
        assertThat(embedding(two).acquire(UUID.randomUUID(), 7))
                .isInstanceOfSatisfying(EmbeddingAdmissionPort.Denied.class, denied ->
                        assertThat(denied.retryNotBefore().toEpochMilli()).isGreaterThanOrEqualTo(before + 71_000));
    }

    private RedisModelProviderLimiter initialize(PGSimpleDataSource database,
            StatefulRedisConnection<String, String> connection) {
        var bootstrap = new ModelAdmissionBootstrap(database);
        embedding(connection).initialize(bootstrap);
        var limiter = new RedisModelProviderLimiter(connection.sync(), namespace, "it", PROVIDER,
                new RedisModelProviderLimiter.Generation(MODEL, 10000, 1, 1000),
                new RedisModelProviderLimiter.Rerank(RERANK, 100, 10000, 1, 1000), 60000);
        limiter.initialize(bootstrap);
        return limiter;
    }

    private RedisEmbeddingAdmission embedding(StatefulRedisConnection<String, String> connection) {
        return new RedisEmbeddingAdmission(connection.sync(), namespace,
                new EmbeddingAdmissionSettings("it", 100, 10000, 1, 10000, 1000));
    }

    private static ModelProviderLimiter.PermitRequest request(String model) {
        return new ModelProviderLimiter.PermitRequest(UUID.randomUUID(), "it", PROVIDER, model,
                model.equals(RERANK) ? ModelUsagePort.Operation.RERANK : ModelUsagePort.Operation.GENERATION,
                model.equals(RERANK) ? ModelUsagePort.Purpose.QA_RERANK : ModelUsagePort.Purpose.QA_GENERATION, 77,
                Instant.now().plusSeconds(180));
    }

    private static PGSimpleDataSource source(String url) {
        var source = new PGSimpleDataSource();
        source.setURL(url);
        source.setUser(System.getenv("I02_PG_TEST_USERNAME"));
        source.setPassword(System.getenv("I02_PG_TEST_PASSWORD"));
        return source;
    }
}
