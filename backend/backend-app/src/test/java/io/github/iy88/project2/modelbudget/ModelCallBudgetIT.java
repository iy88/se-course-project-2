package io.github.iy88.project2.modelbudget;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.junit.jupiter.api.Assumptions.assumeTrue;

import io.github.iy88.project2.account.quota.AccountQuotaService;
import io.github.iy88.project2.account.quota.QuotaPolicySettings;
import io.github.iy88.project2.contracts.course.ModelBudgetPort;
import io.github.iy88.project2.contracts.course.ModelCosting;
import io.github.iy88.project2.contracts.course.ModelUsagePort;
import io.github.iy88.project2.search.embedding.JpaModelCallRepository;
import io.github.iy88.project2.search.embedding.ModelBudgetDeniedException;
import io.github.iy88.project2.search.embedding.ModelCall;
import io.github.iy88.project2.search.embedding.ModelCallRepository;
import jakarta.persistence.EntityManager;
import jakarta.persistence.EntityManagerFactory;
import java.math.BigDecimal;
import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.time.ZoneId;
import java.time.ZoneOffset;
import java.util.Map;
import java.util.UUID;
import org.flywaydb.core.Flyway;
import org.junit.jupiter.api.AfterAll;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.parallel.Isolated;
import org.postgresql.ds.PGSimpleDataSource;
import org.springframework.context.annotation.AnnotationConfigApplicationContext;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.orm.jpa.JpaTransactionManager;
import org.springframework.orm.jpa.LocalContainerEntityManagerFactoryBean;
import org.springframework.orm.jpa.SharedEntityManagerCreator;
import org.springframework.orm.jpa.vendor.HibernateJpaVendorAdapter;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.annotation.EnableTransactionManagement;

@Isolated("Truncates shared model and quota tables")
class ModelCallBudgetIT {
    private static PGSimpleDataSource source;
    private static AnnotationConfigApplicationContext context;
    private static JdbcTemplate jdbc;
    private static MutableClock clock;
    private UUID accountId;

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
        clock = new MutableClock(Instant.parse("2026-12-11T01:00:00Z"));
        context = new AnnotationConfigApplicationContext(TestConfiguration.class);
    }

    @AfterAll
    static void stop() {
        if (context != null) {
            context.close();
        }
    }

    @BeforeEach
    void clean() {
        jdbc.execute("""
                TRUNCATE public.model_attempt, public.account_llm_quota_usage,
                         public.account_llm_budget_reservation, public.account_llm_quota_state,
                         public.account_llm_quota_window, public.account_llm_quota_reset_event,
                         public.llm_quota_policy_change, public.llm_quota_policy CASCADE
                """);
        context.getBean(AccountQuotaService.class).bootstrapPolicy(
                new QuotaPolicySettings(new BigDecimal("0.01"), new BigDecimal("0.005"), "price-v1"));
        clock.reset(Instant.parse("2026-12-11T01:00:00Z"));
        accountId = UUID.randomUUID();
        jdbc.update("""
                INSERT INTO public.account
                (id, email_normalized, display_name, password_hash, email_verified_at, role,
                 teacher_qualification_status, account_status, credential_version, revision, created_at, updated_at)
                VALUES (?, ?, 'Budget Test', 'synthetic-hash', now(), 'STUDENT', 'NONE', 'ENABLED', 1, 1, now(), now())
                """, accountId, "model-budget-" + accountId + "@example.test");
    }

    @AfterEach
    void cleanup() {
        jdbc.execute("""
                TRUNCATE public.model_attempt, public.account_llm_quota_usage,
                         public.account_llm_budget_reservation, public.account_llm_quota_state,
                         public.account_llm_quota_window, public.account_llm_quota_reset_event,
                         public.llm_quota_policy_change, public.llm_quota_policy CASCADE
                """);
        jdbc.update("DELETE FROM public.account WHERE id = ?", accountId);
    }

    @Test
    void authorizationPersistsTheModelFactAndReservationAtomically() {
        var calls = context.getBean(ModelCallRepository.class);
        var budget = context.getBean(AccountQuotaService.class);
        UUID callId = UUID.randomUUID();
        ModelCall call = call(callId);
        var authorization = calls.prepareAuthorized(call, request(callId, 2000), budget);

        Map<String, Object> row = jdbc.queryForMap("""
                SELECT outcome, account_id, budget_mode, pricing_version, estimated_cost,
                       budget_reservation_id, authorized_at, send_before
                FROM public.model_attempt WHERE call_id = ?
                """, callId);
        assertThat(row.get("outcome")).isEqualTo("PREPARED");
        assertThat(row.get("account_id")).isEqualTo(accountId);
        assertThat(row.get("budget_mode")).isEqualTo("STUDENT_OR_TEACHER");
        assertThat(row.get("pricing_version")).isEqualTo("price-v1");
        assertThat((BigDecimal) row.get("estimated_cost")).isEqualByComparingTo("0.002000");
        assertThat(row.get("budget_reservation_id")).isEqualTo(authorization.reservationId());
        assertThat(row.get("authorized_at")).isNotNull();
        assertThat(row.get("send_before")).isNotNull();
        assertThat(count("SELECT count(*) FROM public.account_llm_budget_reservation")).isOne();

        // A failed model fact insert rolls back the reservation created in the same transaction.
        UUID duplicatedCall = callId;
        UUID rolledBackReservationAttempt = UUID.randomUUID();
        assertThatThrownBy(() -> calls.prepareAuthorized(call(duplicatedCall),
                request(rolledBackReservationAttempt, 1000), budget))
                .isInstanceOf(RuntimeException.class);
        assertThat(count("SELECT count(*) FROM public.model_attempt")).isOne();
        assertThat(count("SELECT count(*) FROM public.account_llm_budget_reservation")).isOne();
        assertThat(count("SELECT count(*) FROM public.account_llm_budget_reservation WHERE attempt_id = ?",
                rolledBackReservationAttempt)).isZero();
        assertThat(jdbc.queryForObject("""
                SELECT reserved_cost FROM public.account_llm_quota_window
                WHERE account_id = ? AND window_type = 'SEVEN_DAY'
                """, BigDecimal.class, accountId)).isEqualByComparingTo("0.002000");
    }

    @Test
    void localDenialDoesNotCreateAnAttemptAndExhaustionRollsBack() {
        var calls = context.getBean(ModelCallRepository.class);
        var budget = context.getBean(AccountQuotaService.class);
        UUID first = UUID.randomUUID();
        calls.prepareAuthorized(call(first), request(first, 5000), budget);
        UUID second = UUID.randomUUID();
        assertThatThrownBy(() -> calls.prepareAuthorized(call(second), request(second, 1000), budget))
                .isInstanceOf(ModelBudgetDeniedException.class);
        assertThat(count("SELECT count(*) FROM public.model_attempt")).isOne();
        assertThat(count("SELECT count(*) FROM public.model_attempt WHERE call_id = ?", second)).isZero();
        assertThat(count("SELECT count(*) FROM public.account_llm_budget_reservation")).isOne();
    }

    @Test
    void finishingARequestSettlesRealTokensAndTheAttemptInOneTransaction() {
        var calls = context.getBean(ModelCallRepository.class);
        var budget = context.getBean(AccountQuotaService.class);
        UUID callId = UUID.randomUUID();
        calls.prepareAuthorized(call(callId), request(callId, 2000), budget);
        var settlement = new ModelBudgetPort.Settlement(callId, new BigDecimal("0.004000"),
                new ModelBudgetPort.Usage(4000L, null, 4000L, null, null, null),
                ModelBudgetPort.SettlementState.ACTUAL);
        calls.finishSettled(callId, ModelUsagePort.Outcome.SUCCEEDED, clock.instant(), 12L, 3, 4000L, null,
                4000L, "provider-request", null, new BigDecimal("0.004000"), budget, settlement);

        Map<String, Object> row = jdbc.queryForMap("""
                SELECT outcome, tokens_in, tokens_out, total_tokens, actual_cost, provider_request_id
                FROM public.model_attempt WHERE call_id = ?
                """, callId);
        assertThat(row.get("outcome")).isEqualTo("SUCCEEDED");
        assertThat(row.get("tokens_in")).isEqualTo(4000L);
        assertThat(row.get("tokens_out")).isNull();
        assertThat(row.get("total_tokens")).isEqualTo(4000L);
        assertThat((BigDecimal) row.get("actual_cost")).isEqualByComparingTo("0.004000");
        assertThat(row.get("provider_request_id")).isEqualTo("provider-request");
        assertThat(count("SELECT count(*) FROM public.account_llm_budget_reservation WHERE reservation_status = 'SETTLED'"))
                .isOne();
        assertThat(jdbc.queryForObject("""
                SELECT settled_cost FROM public.account_llm_quota_window
                WHERE account_id = ? AND window_type = 'FIVE_HOUR'
                """, BigDecimal.class, accountId)).isEqualByComparingTo("0.004000");
    }

    private ModelCall call(UUID callId) {
        return new ModelCall(callId, "dashscope", "embedding-model", ModelUsagePort.Operation.EMBEDDING,
                ModelUsagePort.Purpose.SEARCH_QUERY, clock.instant(), ModelUsagePort.Outcome.PREPARED, null, 1,
                null, null, null, null, null, null, null, null, null, null, null, null);
    }

    @Test
    void restartedRepositoryRecoversAnExpiredReservationOnceWithoutResending() {
        var calls = context.getBean(ModelCallRepository.class);
        var budget = context.getBean(AccountQuotaService.class);
        UUID expired = UUID.randomUUID();
        calls.prepareAuthorized(call(expired), request(expired, 5000), budget);
        assertThatThrownBy(() -> {
            UUID denied = UUID.randomUUID();
            calls.prepareAuthorized(call(denied), request(denied, 1000), budget);
        }).isInstanceOf(ModelBudgetDeniedException.class);
        jdbc.update("""
                UPDATE public.model_attempt SET send_before = clock_timestamp() - interval '61 seconds'
                WHERE call_id = ?
                """, expired);

        calls.recoverExpiredReservations(budget);
        calls.recoverExpiredReservations(budget);
        assertThat(count("""
                SELECT count(*) FROM public.model_attempt
                WHERE outcome = 'UNKNOWN' AND error_code = 'EMBEDDING_RECOVERY_UNKNOWN'
                """)).isOne();
        assertThat(count("""
                SELECT count(*) FROM public.account_llm_budget_reservation
                WHERE reservation_status = 'RELEASED' AND usage_state = 'UNKNOWN'
                """)).isOne();
        assertThat(jdbc.queryForObject("""
                SELECT sum(unknown_count) FROM public.account_llm_quota_usage
                """, Long.class)).isEqualTo(2L);
        var filter = new ModelUsagePort.Filter(clock.instant().minusSeconds(1), clock.instant().plusSeconds(1),
                "dashscope", null, ModelUsagePort.Purpose.SEARCH_QUERY, null);
        assertThat(calls.totals(filter).sentCount()).isZero();
        assertThat(calls.daily(filter)).singleElement().satisfies(bucket -> {
            assertThat(bucket.totals().sentCount()).isZero();
            assertThat(bucket.totals().unknownOutcomeCount()).isZero();
            assertThat(bucket.totals().authorizedUnsentCount()).isOne();
        });
        UUID next = UUID.randomUUID();
        assertThat(calls.prepareAuthorized(call(next), request(next, 1000), budget).reservationId()).isNotNull();
    }

    private ModelBudgetPort.AuthorizationRequest request(UUID attemptId, long estimatedTokens) {
        return new ModelBudgetPort.AuthorizationRequest(attemptId, ModelBudgetPort.Actor.account(accountId),
                "dashscope", "embedding-model", ModelUsagePort.Operation.EMBEDDING,
                ModelUsagePort.Purpose.SEARCH_QUERY, "price-v1", estimatedTokens, null, null, "permit-" + attemptId,
                clock.instant().plusSeconds(2), clock.instant().plusSeconds(1));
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
        AccountQuotaService accountQuotaService(JdbcTemplate jdbc, PlatformTransactionManager transactions,
                Clock clock) {
            return new AccountQuotaService(jdbc, transactions,
                    request -> ModelCosting.INPUT_ONLY, "price-v1", clock);
        }

        @Bean
        JpaModelCallRepository modelCallRepository(EntityManager entities) {
            return new JpaModelCallRepository(entities);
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
