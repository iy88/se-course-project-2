package io.github.iy88.project2.model;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.junit.jupiter.api.Assumptions.assumeTrue;

import io.github.iy88.project2.contracts.course.ModelUsagePort;
import jakarta.persistence.EntityManager;
import jakarta.persistence.EntityManagerFactory;
import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.time.ZoneId;
import java.time.ZoneOffset;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import org.flywaydb.core.Flyway;
import org.junit.jupiter.api.AfterAll;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.postgresql.ds.PGSimpleDataSource;
import org.springframework.context.annotation.AnnotationConfigApplicationContext;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.dao.DataAccessException;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.orm.jpa.JpaTransactionManager;
import org.springframework.orm.jpa.LocalContainerEntityManagerFactoryBean;
import org.springframework.orm.jpa.SharedEntityManagerCreator;
import org.springframework.orm.jpa.vendor.HibernateJpaVendorAdapter;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.annotation.EnableTransactionManagement;

class ModelTaskPersistenceIT {
    private static final Duration LEASE = Duration.ofSeconds(30);
    private static final Instant BASE = Instant.parse("2026-12-11T01:00:00Z");

    private static PGSimpleDataSource source;
    private static AnnotationConfigApplicationContext context;
    private static JdbcTemplate jdbc;
    private static MutableClock clock;

    @BeforeAll
    static void start() {
        String url = System.getenv("I02_PG_TEST_URL");
        String username = System.getenv("I02_PG_TEST_USERNAME");
        assumeTrue(url != null && url.matches("jdbc:postgresql://127[.]0[.]0[.]1:[0-9]+/.+") && username != null,
                "Set I02_PG_TEST_URL and I02_PG_TEST_USERNAME to an isolated loopback PostgreSQL database");
        source = new PGSimpleDataSource();
        source.setURL(url);
        source.setUser(username);
        source.setPassword(System.getenv().getOrDefault("I02_PG_TEST_PASSWORD", ""));
        Flyway.configure().dataSource(source).load().migrate();
        jdbc = new JdbcTemplate(source);
        clock = new MutableClock(BASE);
        context = new AnnotationConfigApplicationContext(TestConfiguration.class);
    }

    @AfterAll
    static void stop() {
        if (context != null) {
            context.close();
        }
    }

    @BeforeEach
    void resetClock() {
        clock.reset(BASE);
    }

    @Test
    void submitsLoadsClaimsAndCompletesIdempotently() {
        var service = context.getBean(ModelTaskService.class);
        var store = context.getBean(ModelTaskStore.class);
        String caller = randomRef("qa-caller");
        UUID requestId = UUID.randomUUID();
        String businessRef = randomRef("business");
        var request = request(caller, requestId, businessRef, randomRef("hash"), BASE.plusSeconds(120),
                "input-a", "input-b");
        var submitted = service.submit(request);

        assertThat(submitted.state()).isEqualTo(ModelTask.State.QUEUED);
        assertThat(submitted.stage()).isEqualTo("GENERATE");
        assertThat(submitted.createdAt()).isEqualTo(BASE);
        assertThat(submitted.dispatchNo()).isZero();
        assertThat(submitted.executionEpoch()).isZero();
        assertThat(submitted.endedAt()).isNull();
        assertThat(submitted.items()).hasSize(2);
        assertThat(submitted.items().get(0).ordinal()).isZero();
        assertThat(submitted.items().get(0).inputRef()).isEqualTo("input-a");
        assertThat(submitted.items().get(1).ordinal()).isOne();
        assertThat(submitted.items().get(1).inputRef()).isEqualTo("input-b");
        assertThat(store.find(submitted.id())).contains(submitted);
        assertThat(store.findByCallerRequest(caller, requestId)).contains(submitted);

        var claimed = service.claim(submitted.id()).orElseThrow();
        assertThat(claimed.state()).isEqualTo(ModelTask.State.RUNNING);
        assertThat(claimed.dispatchNo()).isOne();
        assertThat(claimed.executionEpoch()).isOne();
        assertThat(claimed.executionDeadline()).isEqualTo(BASE.plus(LEASE));
        assertThat(service.verifyExecution(submitted.id(), claimed.executionEpoch())).isTrue();
        assertThat(service.claim(submitted.id())).isEmpty();

        String resultRef = randomRef("result");
        assertThat(service.complete(submitted.id(), claimed.executionEpoch(), ModelTask.State.SUCCEEDED,
                resultRef)).isTrue();
        var completed = store.find(submitted.id()).orElseThrow();
        assertThat(completed.state()).isEqualTo(ModelTask.State.SUCCEEDED);
        assertThat(completed.resultRef()).isEqualTo(resultRef);
        assertThat(completed.endedAt()).isEqualTo(BASE);
        assertThat(completed.terminal()).isTrue();
        assertThat(service.verifyExecution(submitted.id(), claimed.executionEpoch())).isFalse();
        assertThat(service.claim(submitted.id())).isEmpty();

        clock.reset(BASE.plusSeconds(5));
        assertThat(service.complete(submitted.id(), claimed.executionEpoch(), ModelTask.State.SUCCEEDED,
                resultRef)).isTrue();
        assertThat(store.find(submitted.id()).orElseThrow().endedAt()).isEqualTo(BASE);
        assertThat(service.complete(submitted.id(), claimed.executionEpoch(), ModelTask.State.FAILED,
                resultRef)).isFalse();
        assertThat(service.complete(submitted.id(), claimed.executionEpoch(), ModelTask.State.SUCCEEDED,
                resultRef + "-other")).isFalse();
        assertThat(store.find(submitted.id()).orElseThrow().state()).isEqualTo(ModelTask.State.SUCCEEDED);
    }

    @Test
    void replaysSubmissionWithoutDuplicatesAndRejectsConflictingPayload() {
        var service = context.getBean(ModelTaskService.class);
        var store = context.getBean(ModelTaskStore.class);
        String caller = randomRef("replay-caller");
        UUID requestId = UUID.randomUUID();
        String businessRef = randomRef("replay-business");
        var request = request(caller, requestId, businessRef, randomRef("hash"), BASE.plusSeconds(120),
                "input-a", "input-b");
        var accepted = service.submit(request);
        var replay = service.submit(request);

        assertThat(replay.id()).isEqualTo(accepted.id());
        assertThat(replay.items()).isEqualTo(accepted.items());
        assertThat(store.insert(accepted)).isFalse();
        assertThat(count("SELECT count(*) FROM public.model_task WHERE caller = ?", caller)).isOne();
        assertThat(count("SELECT count(*) FROM public.model_task_item WHERE task_id = ?", accepted.id()))
                .isEqualTo(2);

        var conflict = request(caller, requestId, businessRef, randomRef("hash"), BASE.plusSeconds(120),
                "input-a", "input-b");
        assertThatThrownBy(() -> service.submit(conflict))
                .isInstanceOf(IllegalArgumentException.class)
                .hasMessage("MODEL_TASK_IDEMPOTENCY_CONFLICT");
        assertThat(store.findByCallerRequest(caller, requestId).orElseThrow()).isEqualTo(accepted);
        assertThat(count("SELECT count(*) FROM public.model_task WHERE caller = ?", caller)).isOne();
    }

    @Test
    void retryWaitAndFailureRejectStaleExecutions() {
        var service = context.getBean(ModelTaskService.class);
        var store = context.getBean(ModelTaskStore.class);
        var task = service.submit(request(randomRef("retry-caller"), UUID.randomUUID(),
                randomRef("retry-business"), randomRef("hash"), BASE.plusSeconds(120), "input-a"));
        var first = service.claim(task.id()).orElseThrow();

        clock.reset(BASE.plusSeconds(5));
        assertThat(service.markRetryWait(task.id(), first.executionEpoch(), clock.instant())).isTrue();
        var waiting = store.find(task.id()).orElseThrow();
        assertThat(waiting.state()).isEqualTo(ModelTask.State.RETRY_WAIT);
        assertThat(waiting.executionDeadline()).isEqualTo(BASE.plusSeconds(5));
        assertThat(waiting.endedAt()).isNull();
        assertThat(service.verifyExecution(task.id(), first.executionEpoch())).isFalse();

        var second = service.claim(task.id()).orElseThrow();
        assertThat(second.state()).isEqualTo(ModelTask.State.RUNNING);
        assertThat(second.dispatchNo()).isEqualTo(2L);
        assertThat(second.executionEpoch()).isEqualTo(2L);
        assertThat(second.executionDeadline()).isEqualTo(BASE.plusSeconds(35));
        assertThat(service.verifyExecution(task.id(), first.executionEpoch())).isFalse();
        assertThat(service.complete(task.id(), first.executionEpoch(), ModelTask.State.FAILED,
                randomRef("stale"))).isFalse();
        assertThat(service.markRetryWait(task.id(), first.executionEpoch(), clock.instant())).isFalse();

        String failureRef = randomRef("failure");
        assertThat(service.complete(task.id(), second.executionEpoch(), ModelTask.State.FAILED, failureRef))
                .isTrue();
        var failed = store.find(task.id()).orElseThrow();
        assertThat(failed.state()).isEqualTo(ModelTask.State.FAILED);
        assertThat(failed.resultRef()).isEqualTo(failureRef);
        assertThat(failed.endedAt()).isEqualTo(BASE.plusSeconds(5));
        assertThat(service.verifyExecution(task.id(), second.executionEpoch())).isFalse();
        assertThat(service.claim(task.id())).isEmpty();
        assertThat(service.complete(task.id(), second.executionEpoch(), ModelTask.State.FAILED, failureRef))
                .isTrue();
        assertThat(service.complete(task.id(), second.executionEpoch(), ModelTask.State.SUCCEEDED, failureRef))
                .isFalse();
        assertThat(store.find(task.id()).orElseThrow().state()).isEqualTo(ModelTask.State.FAILED);
    }

    @Test
    void expiredLeaseIsRecoveredWithANewEpochAndExpiredDeadlineCannotBeClaimed() {
        var service = context.getBean(ModelTaskService.class);
        var store = context.getBean(ModelTaskStore.class);
        var task = service.submit(request(randomRef("recovery-caller"), UUID.randomUUID(),
                randomRef("recovery-business"), randomRef("hash"), BASE.plusSeconds(120), "input-a"));
        var first = service.claim(task.id()).orElseThrow();

        clock.reset(BASE.plus(LEASE).plusSeconds(1));
        assertThat(service.verifyExecution(task.id(), first.executionEpoch())).isFalse();
        var recovered = service.claim(task.id()).orElseThrow();
        assertThat(recovered.state()).isEqualTo(ModelTask.State.RUNNING);
        assertThat(recovered.dispatchNo()).isEqualTo(2L);
        assertThat(recovered.executionEpoch()).isEqualTo(2L);
        assertThat(recovered.executionDeadline()).isEqualTo(BASE.plusSeconds(61));
        assertThat(service.verifyExecution(task.id(), recovered.executionEpoch())).isTrue();
        assertThat(service.complete(task.id(), first.executionEpoch(), ModelTask.State.SUCCEEDED,
                randomRef("stale"))).isFalse();
        String partialRef = randomRef("partial");
        assertThat(service.complete(task.id(), recovered.executionEpoch(), ModelTask.State.PARTIAL_FAILED,
                partialRef)).isTrue();
        var partial = store.find(task.id()).orElseThrow();
        assertThat(partial.state()).isEqualTo(ModelTask.State.PARTIAL_FAILED);
        assertThat(partial.resultRef()).isEqualTo(partialRef);
        assertThat(partial.endedAt()).isEqualTo(BASE.plusSeconds(31));

        clock.reset(BASE);
        var expiring = service.submit(request(randomRef("deadline-caller"), UUID.randomUUID(),
                randomRef("deadline-business"), randomRef("hash"), BASE.plusSeconds(20), "input-a"));
        var claimed = service.claim(expiring.id()).orElseThrow();
        assertThat(claimed.executionDeadline()).isEqualTo(BASE.plusSeconds(20));
        clock.reset(BASE.plusSeconds(20));
        assertThat(service.verifyExecution(expiring.id(), claimed.executionEpoch())).isFalse();
        assertThat(service.claim(expiring.id())).isEmpty();
    }

    @Test
    void retryWaitIsNotClaimableEarlyAndLateCompletionIsFencedByLease() {
        var service = context.getBean(ModelTaskService.class);
        var task = service.submit(request(randomRef("fence-caller"), UUID.randomUUID(),
                randomRef("fence-business"), randomRef("hash"), BASE.plusSeconds(120), "input-a"));
        var first = service.claim(task.id()).orElseThrow();

        clock.reset(BASE.plusSeconds(1));
        assertThat(service.markRetryWait(task.id(), first.executionEpoch(), BASE.plusSeconds(20)))
                .isTrue();
        assertThat(service.status(task.id()).orElseThrow().nextRetryAt())
                .isEqualTo(BASE.plusSeconds(20));
        assertThat(service.claim(task.id())).isEmpty();
        clock.reset(BASE.plusSeconds(19));
        assertThat(service.claim(task.id())).isEmpty();

        clock.reset(BASE.plusSeconds(20));
        var second = service.claim(task.id()).orElseThrow();
        assertThat(second.executionEpoch()).isEqualTo(2L);
        assertThat(second.executionDeadline()).isEqualTo(BASE.plusSeconds(50));
        clock.reset(BASE.plusSeconds(51));
        assertThat(service.complete(task.id(), second.executionEpoch(), ModelTask.State.SUCCEEDED,
                randomRef("late"))).isFalse();

        String resultRef = randomRef("on-time");
        clock.reset(BASE.plusSeconds(21));
        assertThat(service.complete(task.id(), second.executionEpoch(), ModelTask.State.SUCCEEDED,
                resultRef)).isTrue();
        clock.reset(BASE.plusSeconds(500));
        assertThat(service.complete(task.id(), second.executionEpoch(), ModelTask.State.SUCCEEDED,
                resultRef)).isTrue();
        assertThat(service.complete(task.id(), second.executionEpoch(), ModelTask.State.FAILED,
                resultRef)).isFalse();
    }

    @Test
    void completionReceiptIsIdempotentImmutableAndRejectsConflicts() {
        var service = context.getBean(ModelTaskService.class);
        var attempts = context.getBean(ModelAttemptStore.class);
        var task = service.submit(request(randomRef("receipt-caller"), UUID.randomUUID(),
                randomRef("receipt-business"), randomRef("hash"), BASE.plusSeconds(120), "input-a"));
        var claimed = service.claim(task.id()).orElseThrow();
        assertThat(service.complete(task.id(), claimed.executionEpoch(), ModelTask.State.SUCCEEDED,
                randomRef("result"))).isTrue();

        UUID generationId = UUID.randomUUID();
        UUID attemptId = UUID.randomUUID();
        var receipt = new ModelCompletionReceipt(generationId, task.id(), attemptId,
                claimed.executionEpoch(), 7L);
        assertThat(attempts.findCompletionReceipt(task.id())).isEmpty();
        assertThat(attempts.findLatestCompletionReceipt(generationId)).isEmpty();
        assertThat(attempts.recordCompletionReceipt(receipt)).isTrue();
        assertThat(attempts.recordCompletionReceipt(receipt)).isTrue();
        assertThat(attempts.findCompletionReceipt(task.id())).contains(receipt);
        assertThat(attempts.findLatestCompletionReceipt(generationId)).contains(receipt);
        assertThat(count("SELECT count(*) FROM public.model_completion_receipt WHERE task_id = ?", task.id()))
                .isOne();

        var conflict = new ModelCompletionReceipt(generationId, task.id(), attemptId,
                claimed.executionEpoch(), 8L);
        assertThatThrownBy(() -> attempts.recordCompletionReceipt(conflict))
                .isInstanceOf(IllegalStateException.class)
                .hasMessage("MODEL_COMPLETION_RECEIPT_CONFLICT");
        assertThat(attempts.findCompletionReceipt(task.id())).contains(receipt);
        assertThatThrownBy(() -> jdbc.update(
                "UPDATE public.model_completion_receipt SET final_batch_no = 9 WHERE task_id = ?", task.id()))
                .isInstanceOf(DataAccessException.class);
        assertThatThrownBy(() -> jdbc.update(
                "DELETE FROM public.model_completion_receipt WHERE task_id = ?", task.id()))
                .isInstanceOf(DataAccessException.class);
        assertThat(attempts.findCompletionReceipt(task.id())).contains(receipt);
    }

    private static ModelTaskService.NewTask request(String caller, UUID requestId, String businessRef,
            String payloadHash, Instant deadline, String... inputRefs) {
        List<ModelTaskService.NewItem> items = List.of(inputRefs).stream()
                .map(ModelTaskService.NewItem::new).toList();
        return new ModelTaskService.NewTask(caller, requestId, businessRef,
                ModelUsagePort.Operation.GENERATION, "GENERATE", "dashscope", "qwen", deadline,
                payloadHash, items);
    }

    private static String randomRef(String prefix) {
        return prefix + "-" + UUID.randomUUID();
    }

    private static int count(String sql, Object... args) {
        Integer value = jdbc.queryForObject(sql, Integer.class, args);
        return value == null ? 0 : value;
    }

    @Configuration
    @EnableTransactionManagement
    static class TestConfiguration {
        @Bean
        PGSimpleDataSource dataSource() {
            return source;
        }

        @Bean
        JdbcTemplate jdbcTemplate(PGSimpleDataSource dataSource) {
            return new JdbcTemplate(dataSource);
        }

        @Bean
        EntityManagerFactory entityManagerFactory(PGSimpleDataSource dataSource) {
            var factory = new LocalContainerEntityManagerFactoryBean();
            factory.setDataSource(dataSource);
            factory.setPackagesToScan("io.github.iy88.project2.search.embedding");
            factory.setJpaVendorAdapter(new HibernateJpaVendorAdapter());
            factory.setJpaPropertyMap(Map.of("hibernate.hbm2ddl.auto", "none",
                    "hibernate.dialect", "org.hibernate.dialect.PostgreSQLDialect"));
            factory.afterPropertiesSet();
            return factory.getObject();
        }

        @Bean
        EntityManager entityManager(EntityManagerFactory factory) {
            return SharedEntityManagerCreator.createSharedEntityManager(factory);
        }

        @Bean
        PlatformTransactionManager transactionManager(EntityManagerFactory factory, PGSimpleDataSource dataSource) {
            var manager = new JpaTransactionManager(factory);
            manager.setDataSource(dataSource);
            return manager;
        }

        @Bean
        Clock clock() {
            return clock;
        }

        @Bean
        ModelTaskStore modelTaskStore(EntityManager entities) {
            return new JpaModelTaskStore(entities);
        }

        @Bean
        ModelTaskService modelTaskService(ModelTaskStore store, Clock clock) {
            return new ModelTaskService(store, clock, LEASE);
        }

        @Bean
        ModelAttemptStore modelAttemptStore(EntityManager entities) {
            return new JpaModelAttemptStore(entities);
        }
    }

    static final class MutableClock extends Clock {
        private Instant now;

        MutableClock(Instant now) {
            this.now = now;
        }

        void reset(Instant value) {
            now = value;
        }

        @Override
        public ZoneId getZone() {
            return ZoneOffset.UTC;
        }

        @Override
        public Clock withZone(ZoneId zone) {
            return this;
        }

        @Override
        public Instant instant() {
            return now;
        }
    }
}
