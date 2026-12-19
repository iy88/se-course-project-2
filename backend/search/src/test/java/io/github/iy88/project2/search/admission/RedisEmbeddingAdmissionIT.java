package io.github.iy88.project2.search.admission;

import static org.assertj.core.api.Assertions.assertThat;
import static org.junit.jupiter.api.Assumptions.assumeTrue;

import io.github.iy88.project2.contracts.course.EmbeddingAdmissionPort;
import io.lettuce.core.RedisClient;
import io.lettuce.core.api.StatefulRedisConnection;
import java.util.Arrays;
import java.util.UUID;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.Executors;
import java.util.concurrent.TimeUnit;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

class RedisEmbeddingAdmissionIT {
    private RedisClient client;
    private StatefulRedisConnection<String, String> connection;
    private String namespace;

    @BeforeEach
    void connect() {
        String url = System.getenv("I02_REDIS_TEST_URL");
        assumeTrue(url != null && !url.isBlank(), "Set I02_REDIS_TEST_URL for the isolated Redis probe");
        client = RedisClient.create(url);
        connection = client.connect();
        namespace = "i0203-search-it:" + UUID.randomUUID();
    }

    @AfterEach
    void close() {
        if (connection != null) {
            connection.close();
        }
        if (client != null) {
            client.shutdown();
        }
    }

    @Test
    void reusesAnActivePermitAndSeparatesRequestFromInputBudget() throws InterruptedException {
        // Keep the acquisitions inside one Redis budget window, including on a busy runner.
        var time = connection.sync().time();
        long millisInWindow = (Long.parseLong(time.getFirst()) % 60) * 1000
                + Long.parseLong(time.getLast()) / 1000;
        long remainingMillis = 60_000 - millisInWindow;
        if (remainingMillis < 5000) {
            Thread.sleep(remainingMillis + 20);
        }
        var settings = new EmbeddingAdmissionSettings("it", 2, 20, 3, 10_000);
        var admission = new RedisEmbeddingAdmission(connection.sync(), namespace, settings);
        UUID first = UUID.randomUUID();
        var allocated = (EmbeddingAdmissionPort.Allocated) admission.acquire(first, 5);
        assertThat(allocated.permitId()).isEqualTo(first);
        assertThat(admission.budgetKey()).contains(namespace, "{embedding:it}:budget");
        assertThat(connection.sync().hget(admission.budgetKey(), "requests")).isEqualTo("1");
        assertThat(connection.sync().hget(admission.budgetKey(), "units")).isEqualTo("5");
        assertThat(connection.sync().ttl(admission.budgetKey())).isBetween(1L, 120L);

        var reused = (EmbeddingAdmissionPort.Allocated) admission.acquire(first, 5);
        assertThat(reused.permitId()).isEqualTo(first);
        assertThat(connection.sync().hget(admission.budgetKey(), "requests")).isEqualTo("1");

        var second = (EmbeddingAdmissionPort.Allocated) admission.acquire(UUID.randomUUID(), 1);
        assertThat(admission.acquire(UUID.randomUUID(), 1))
                .isInstanceOfSatisfying(EmbeddingAdmissionPort.Denied.class,
                        denied -> assertThat(denied.reason()).isEqualTo(EmbeddingAdmissionPort.Reason.REQUEST_BUDGET));
        admission.release(first);
        admission.release(second.permitId());
        assertThat(connection.sync().zcard(admission.inflightKey())).isZero();

        var inputLimited = new RedisEmbeddingAdmission(connection.sync(), namespace + ":input",
                new EmbeddingAdmissionSettings("it-input", 10, 5, 2, 1000));
        assertThat(inputLimited.acquire(UUID.randomUUID(), 6))
                .isInstanceOfSatisfying(EmbeddingAdmissionPort.Denied.class,
                        denied -> assertThat(denied.reason()).isEqualTo(EmbeddingAdmissionPort.Reason.INPUT_BUDGET));
        assertThat(connection.sync().hget(inputLimited.budgetKey(), "requests")).isEqualTo("0");
    }

    @Test
    void refusesOneOfTwoConcurrentCallsWhenTheLastSlotIsContended() throws Exception {
        var admission = new RedisEmbeddingAdmission(connection.sync(), namespace,
                new EmbeddingAdmissionSettings("it", 100, 1000, 1, 1000));
        var ready = new CountDownLatch(1);
        var results = new EmbeddingAdmissionPort.Admission[2];
        try (var executor = Executors.newVirtualThreadPerTaskExecutor()) {
            for (int index = 0; index < 2; index++) {
                int position = index;
                executor.submit(() -> {
                    ready.await();
                    results[position] = admission.acquire(UUID.randomUUID(), 1);
                    return null;
                });
            }
            ready.countDown();
            executor.shutdown();
            assertThat(executor.awaitTermination(5, TimeUnit.SECONDS)).isTrue();
        }
        assertThat(Arrays.stream(results).filter(EmbeddingAdmissionPort.Allocated.class::isInstance))
                .hasSize(1);
        assertThat(Arrays.stream(results).filter(EmbeddingAdmissionPort.Denied.class::isInstance))
                .singleElement().isInstanceOfSatisfying(EmbeddingAdmissionPort.Denied.class,
                        denied -> assertThat(denied.reason()).isEqualTo(EmbeddingAdmissionPort.Reason.IN_FLIGHT));
    }

    @Test
    void anUnavailableRedisDoesNotIssueAnAdmission() {
        var admission = new RedisEmbeddingAdmission(connection.sync(), namespace,
                new EmbeddingAdmissionSettings("it", 10, 100, 1, 1000));
        connection.close();
        assertThat(admission.acquire(UUID.randomUUID(), 1))
                .isInstanceOfSatisfying(EmbeddingAdmissionPort.Denied.class,
                        denied -> assertThat(denied.reason()).isEqualTo(EmbeddingAdmissionPort.Reason.UNAVAILABLE));
    }
}
