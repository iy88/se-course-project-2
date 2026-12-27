package io.github.iy88.project2.account.quota;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import io.github.iy88.project2.account.QuotaDatabase;

import io.github.iy88.project2.contracts.course.ModelBudgetPort;
import io.github.iy88.project2.contracts.course.ModelCosting;
import io.github.iy88.project2.contracts.course.ModelUsagePort;
import java.io.IOException;
import java.math.BigDecimal;
import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.time.ZoneId;
import java.time.ZoneOffset;
import java.util.ArrayList;
import java.util.List;
import java.util.UUID;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.TimeUnit;
import org.flywaydb.core.Flyway;
import org.junit.jupiter.api.AfterAll;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.parallel.ResourceLock;
import org.postgresql.ds.PGSimpleDataSource;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.datasource.DataSourceTransactionManager;
import org.springframework.transaction.support.TransactionTemplate;

@ResourceLock("postgres-account-llm-quota")
class AccountQuotaServiceIT {
    private static final QuotaDatabase DATABASE = new QuotaDatabase();
    private static PGSimpleDataSource source;
    private static JdbcTemplate jdbc;
    private final MutableClock clock = new MutableClock(Instant.parse("2026-12-11T01:00:00Z"));
    private final List<UUID> accounts = new ArrayList<>();
    private AccountQuotaService service;

    @BeforeAll
    static void startDatabase() throws IOException {
        source = DATABASE.open();
        Flyway.configure().dataSource(source).load().migrate();
        jdbc = new JdbcTemplate(source);
    }

    @AfterAll
    static void stop() {
        DATABASE.close();
    }

    @BeforeEach
    void clean() {
        jdbc.execute("""
                TRUNCATE public.account_llm_quota_usage, public.account_llm_budget_reservation,
                         public.account_llm_quota_state, public.account_llm_quota_window,
                         public.account_llm_quota_reset_event, public.llm_quota_policy_change,
                         public.llm_quota_policy CASCADE
                """);
        service = new AccountQuotaService(jdbc, new DataSourceTransactionManager(source),
                request -> request.operation() == ModelUsagePort.Operation.GENERATION
                        ? ModelCosting.GENERATION : ModelCosting.INPUT_ONLY,
                "price-v1", clock);
        service.bootstrapPolicy(new QuotaPolicySettings(new BigDecimal("0.01"), new BigDecimal("0.005"), "price-v1"));
    }

    @AfterEach
    void removeAccounts() {
        jdbc.execute("""
                TRUNCATE public.account_llm_quota_usage, public.account_llm_budget_reservation,
                         public.account_llm_quota_state, public.account_llm_quota_window,
                         public.account_llm_quota_reset_event, public.llm_quota_policy_change,
                         public.llm_quota_policy CASCADE
                """);
        accounts.forEach(id -> jdbc.update("DELETE FROM public.account WHERE id = ?", id));
        accounts.clear();
    }

    @Test
    void rolesAreAttributedFromTheCurrentAccountAndExemptCallersReserveNothing() {
        UUID anonymous = UUID.randomUUID();
        assertThat(service.authorize(request(anonymous, ModelBudgetPort.Actor.anonymous(), 1000)))
                .isInstanceOfSatisfying(ModelBudgetPort.Authorized.class, authorized -> {
                    assertThat(authorized.authorization().budgetMode())
                            .isEqualTo(ModelBudgetPort.BudgetMode.SYSTEM_EXEMPT);
                    assertThat(authorized.authorization().exempt()).isTrue();
                    assertThat(authorized.authorization().reservationId()).isNull();
                });
        assertThat(service.authorize(request(UUID.randomUUID(), ModelBudgetPort.Actor.system(), 1000)))
                .isInstanceOf(ModelBudgetPort.Authorized.class);
        UUID admin = createAccount("ADMIN", "ENABLED");
        UUID student = createAccount("STUDENT", "ENABLED");
        UUID teacher = createAccount("TEACHER", "ENABLED");
        var adminDecision = (ModelBudgetPort.Authorized) service.authorize(
                request(UUID.randomUUID(), ModelBudgetPort.Actor.account(admin), 1000));
        assertThat(adminDecision.authorization().budgetMode()).isEqualTo(ModelBudgetPort.BudgetMode.ADMIN_EXEMPT);
        assertThat(adminDecision.authorization().exempt()).isTrue();
        assertThat(adminDecision.authorization().reservationId()).isNull();
        assertThat(count("SELECT count(*) FROM public.account_llm_quota_window WHERE account_id = ?", admin)).isZero();
        var studentDecision = (ModelBudgetPort.Authorized) service.authorize(
                request(UUID.randomUUID(), ModelBudgetPort.Actor.account(student), 1000));
        assertThat(studentDecision.authorization().budgetMode())
                .isEqualTo(ModelBudgetPort.BudgetMode.STUDENT_OR_TEACHER);
        assertThat(studentDecision.authorization().exempt()).isFalse();
        assertThat(studentDecision.authorization().accountId()).isEqualTo(student);
        assertThat(studentDecision.authorization().pricingVersion()).isEqualTo("price-v1");
        var teacherDecision = (ModelBudgetPort.Authorized) service.authorize(
                request(UUID.randomUUID(), ModelBudgetPort.Actor.account(teacher), 1000));
        assertThat(teacherDecision.authorization().exempt()).isFalse();
        assertThat(teacherDecision.authorization().accountId()).isEqualTo(teacher);
        assertThat(count("SELECT count(*) FROM public.account_llm_budget_reservation WHERE account_id IN (?, ?)",
                admin, student)).isOne();
        assertThat(count("SELECT count(*) FROM public.account_llm_budget_reservation WHERE account_id = ?",
                teacher)).isOne();
    }

    @Test
    void systemExemptionStillRequiresAReadyPricingPolicy() {
        jdbc.execute("TRUNCATE public.llm_quota_policy_change, public.llm_quota_policy CASCADE");
        var call = request(UUID.randomUUID(), ModelBudgetPort.Actor.system(), 1000);
        assertThatThrownBy(() -> service.authorize(call))
                .isInstanceOf(IllegalStateException.class).hasMessageContaining("policy is not initialized");
    }

    @Test
    void concurrentBootstrapKeepsOnePolicyAndExistingPolicyIsNeverOverwritten() throws Exception {
        jdbc.execute("TRUNCATE public.llm_quota_policy_change, public.llm_quota_policy CASCADE");
        var first = new QuotaPolicySettings(new BigDecimal("0.01"), new BigDecimal("0.005"), "price-v1");
        var second = new QuotaPolicySettings(new BigDecimal("0.02"), new BigDecimal("0.008"), "price-v2");
        CountDownLatch start = new CountDownLatch(1);
        try (ExecutorService pool = Executors.newFixedThreadPool(2)) {
            Future<QuotaPolicy> one = pool.submit(() -> {
                start.await();
                return service.bootstrapPolicy(first);
            });
            Future<QuotaPolicy> two = pool.submit(() -> {
                start.await();
                return service.bootstrapPolicy(second);
            });
            start.countDown();
            QuotaPolicy left = one.get(10, TimeUnit.SECONDS);
            QuotaPolicy right = two.get(10, TimeUnit.SECONDS);
            assertThat(left).isEqualTo(right);
            assertThat(left.configRevision()).isOne();
            assertThat(left.globalResetEpoch()).isOne();
        }
        QuotaPolicy stored = service.currentPolicy().orElseThrow();
        assertThat(stored.costUnit()).isEqualTo("CREDIT");
        assertThat(count("SELECT count(*) FROM public.llm_quota_policy")).isOne();
        assertThat(count("SELECT count(*) FROM public.llm_quota_policy_change WHERE change_source = 'BOOTSTRAP_ENV'"))
                .isOne();
        assertThat(stored.pricingVersion()).isEqualTo("price-v1");
        QuotaPolicySettings other = stored.sevenDayCostLimit().compareTo(first.sevenDayCostLimit()) == 0
                ? second : first;
        QuotaPolicy retained = service.bootstrapPolicy(other);
        assertThat(retained).isEqualTo(stored);
        assertThat(count("SELECT count(*) FROM public.llm_quota_policy_change")).isOne();
    }

    @Test
    void firstAuthorizationAnchorsBothWindowsAndSettlementIsIdempotent() {
        UUID student = createAccount("STUDENT", "ENABLED");
        UUID attempt = UUID.randomUUID();
        var authorized = (ModelBudgetPort.Authorized) service.authorize(
                request(attempt, ModelBudgetPort.Actor.account(student), 2000));
        var auth = authorized.authorization();
        assertThat(auth.estimatedCost()).isEqualByComparingTo("0.002000");
        assertThat(auth.sevenDayWindow().start()).isEqualTo(clock.instant());
        assertThat(auth.fiveHourWindow().start()).isEqualTo(clock.instant());
        assertThat(Duration.between(auth.sevenDayWindow().start(), auth.sevenDayWindow().end()))
                .isEqualTo(Duration.ofDays(7));
        assertThat(Duration.between(auth.fiveHourWindow().start(), auth.fiveHourWindow().end()))
                .isEqualTo(Duration.ofHours(5));
        assertThat(windowReserved(student, "SEVEN_DAY")).isEqualByComparingTo("0.002000");
        assertThat(windowReserved(student, "FIVE_HOUR")).isEqualByComparingTo("0.002000");

        var settlement = new ModelBudgetPort.Settlement(attempt, new BigDecimal("0.004000"),
                new ModelBudgetPort.Usage(4000L, null, 4000L, null, null, null),
                ModelBudgetPort.SettlementState.ACTUAL);
        var settled = service.settle(settlement);
        assertThat(settled.reservationStatus()).isEqualTo("SETTLED");
        assertThat(windowReserved(student, "SEVEN_DAY")).isEqualByComparingTo("0");
        assertThat(windowSettled(student, "SEVEN_DAY")).isEqualByComparingTo("0.004000");
        assertThat(windowSettled(student, "FIVE_HOUR")).isEqualByComparingTo("0.004000");
        assertThat(service.settle(settlement).reservationStatus()).isEqualTo("SETTLED");
        assertThat(windowSettled(student, "SEVEN_DAY")).isEqualByComparingTo("0.004000");
        assertThat(count("SELECT attempts FROM public.account_llm_quota_usage WHERE window_id = ?",
                auth.fiveHourWindow().windowId())).isOne();
        assertThat(count("SELECT tokens_in FROM public.account_llm_quota_usage WHERE window_id = ?",
                auth.fiveHourWindow().windowId())).isEqualTo(4000);
    }

    @Test
    void preSendReleaseKeepsTheStartedWindowAnchor() {
        UUID student = createAccount("STUDENT", "ENABLED");
        ModelBudgetPort.Actor actor = ModelBudgetPort.Actor.account(student);
        UUID first = UUID.randomUUID();
        var initial = ((ModelBudgetPort.Authorized) service.authorize(request(first, actor, 1000)))
                .authorization();
        service.release(first, new ModelBudgetPort.ReleaseBasis(
                ModelBudgetPort.ReleaseKind.NO_SEND_OR_NO_CHARGE, "PRE_SEND", "PRE_SEND_CANCELLED"));
        assertThat(windowReserved(student, "SEVEN_DAY")).isEqualByComparingTo("0");
        assertThat(windowReserved(student, "FIVE_HOUR")).isEqualByComparingTo("0");
        assertThat(windowSettled(student, "SEVEN_DAY")).isEqualByComparingTo("0");
        assertThat(windowSettled(student, "FIVE_HOUR")).isEqualByComparingTo("0");
        UUID second = UUID.randomUUID();
        var next = ((ModelBudgetPort.Authorized) service.authorize(request(second, actor, 1000)))
                .authorization();
        assertThat(next.sevenDayWindow().windowId()).isEqualTo(initial.sevenDayWindow().windowId());
        assertThat(next.sevenDayWindow().start()).isEqualTo(initial.sevenDayWindow().start());
        assertThat(next.fiveHourWindow().windowId()).isEqualTo(initial.fiveHourWindow().windowId());
        assertThat(next.fiveHourWindow().start()).isEqualTo(initial.fiveHourWindow().start());
        assertThat(count("SELECT count(*) FROM public.account_llm_quota_window WHERE account_id = ?",
                student)).isEqualTo(2);
        service.release(second, new ModelBudgetPort.ReleaseBasis(
                ModelBudgetPort.ReleaseKind.NO_SEND_OR_NO_CHARGE, "PRE_SEND", "PRE_SEND_CANCELLED"));
    }

    @Test
    void bothWindowsBlockAndConcurrencyUsesOnlyExistingReservations() {
        UUID student = createAccount("STUDENT", "ENABLED");
        ModelBudgetPort.Actor actor = ModelBudgetPort.Actor.account(student);
        UUID firstAttempt = UUID.randomUUID();
        service.authorize(request(firstAttempt, actor, 2000));
        service.settle(new ModelBudgetPort.Settlement(firstAttempt, new BigDecimal("0.004000"),
                new ModelBudgetPort.Usage(4000L, null, 4000L, null, null, null),
                ModelBudgetPort.SettlementState.ACTUAL));
        UUID reservedAttempt = UUID.randomUUID();
        service.authorize(request(reservedAttempt, actor, 1000));
        var limited = (ModelBudgetPort.Denied) service.authorize(request(UUID.randomUUID(), actor, 1000));
        assertThat(limited.reason()).isEqualTo(ModelBudgetPort.DenialReason.BUDGET_CONCURRENCY_LIMITED);
        assertThat(limited.blockingWindows()).containsExactly(ModelBudgetPort.WindowType.FIVE_HOUR);
        assertThat(windowReserved(student, "FIVE_HOUR")).isEqualByComparingTo("0.001000");
        service.release(reservedAttempt, new ModelBudgetPort.ReleaseBasis(
                ModelBudgetPort.ReleaseKind.NO_SEND_OR_NO_CHARGE, "PRE_SEND", "PRE_SEND_CANCELLED"));
        assertThat(windowReserved(student, "FIVE_HOUR")).isEqualByComparingTo("0");
        assertThat(count("SELECT count(*) FROM public.account_llm_budget_reservation WHERE attempt_id = ? "
                + "AND reservation_status = 'RELEASED'", reservedAttempt)).isOne();
        service.release(reservedAttempt, new ModelBudgetPort.ReleaseBasis(
                ModelBudgetPort.ReleaseKind.NO_SEND_OR_NO_CHARGE, "PRE_SEND", "PRE_SEND_CANCELLED"));
        assertThat(windowReserved(student, "SEVEN_DAY")).isEqualByComparingTo("0");
        assertThat(count("SELECT count(*) FROM public.account_llm_quota_window WHERE account_id = ?",
                student)).isEqualTo(2);
        UUID overageAttempt = UUID.randomUUID();
        service.authorize(request(overageAttempt, actor, 1000));
        service.settle(new ModelBudgetPort.Settlement(overageAttempt, new BigDecimal("0.002000"),
                new ModelBudgetPort.Usage(2000L, null, 2000L, null, null, null),
                ModelBudgetPort.SettlementState.ACTUAL));
        assertThat(windowSettled(student, "FIVE_HOUR")).isEqualByComparingTo("0.006000");
        var exceeded = (ModelBudgetPort.Denied) service.authorize(request(UUID.randomUUID(), actor, 1000));
        assertThat(exceeded.reason()).isEqualTo(ModelBudgetPort.DenialReason.BUDGET_EXCEEDED);
        assertThat(exceeded.blockingWindows()).containsExactly(ModelBudgetPort.WindowType.FIVE_HOUR);
        assertThat(exceeded.retryAfterSeconds()).isEqualTo(Duration.ofHours(5).toSeconds());
        assertThat(exceeded.retryAt()).isEqualTo(clock.instant().plus(Duration.ofHours(5)));
    }

    @Test
    void eachWindowCanExhaustIndependentlyAndBothBlockWithTheLaterEnd() {
        UUID student = createAccount("STUDENT", "ENABLED");
        ModelBudgetPort.Actor actor = ModelBudgetPort.Actor.account(student);
        Instant origin = clock.instant();
        settleAuthorized(student, actor, "0.004000");
        clock.advance(Duration.ofHours(5).plusSeconds(1));
        settleAuthorized(student, actor, "0.004000");
        clock.advance(Duration.ofHours(5).plusSeconds(1));
        settleAuthorized(student, actor, "0.002000");
        assertThat(windowSettled(student, "SEVEN_DAY")).isEqualByComparingTo("0.010000");
        assertThat(windowSettled(student, "FIVE_HOUR")).isEqualByComparingTo("0.002000");
        var weeklyExhausted = (ModelBudgetPort.Denied) service.authorize(
                request(UUID.randomUUID(), actor, 1000));
        assertThat(weeklyExhausted.reason()).isEqualTo(ModelBudgetPort.DenialReason.BUDGET_EXCEEDED);
        assertThat(weeklyExhausted.blockingWindows()).containsExactly(ModelBudgetPort.WindowType.SEVEN_DAY);
        assertThat(weeklyExhausted.retryAt()).isEqualTo(origin.plus(Duration.ofDays(7)));

        UUID both = createAccount("TEACHER", "ENABLED");
        ModelBudgetPort.Actor teacher = ModelBudgetPort.Actor.account(both);
        Instant teacherOrigin = clock.instant();
        settleAuthorized(both, teacher, "0.005000");
        clock.advance(Duration.ofHours(5).plusSeconds(1));
        settleAuthorized(both, teacher, "0.005000");
        var bothExhausted = (ModelBudgetPort.Denied) service.authorize(
                request(UUID.randomUUID(), teacher, 1000));
        assertThat(bothExhausted.reason()).isEqualTo(ModelBudgetPort.DenialReason.BUDGET_EXCEEDED);
        assertThat(bothExhausted.blockingWindows()).containsExactlyInAnyOrder(
                ModelBudgetPort.WindowType.SEVEN_DAY, ModelBudgetPort.WindowType.FIVE_HOUR);
        assertThat(bothExhausted.retryAt()).isEqualTo(teacherOrigin.plus(Duration.ofDays(7)));
        assertThat(bothExhausted.retryAfterSeconds()).isEqualTo(
                Duration.between(clock.instant(), teacherOrigin.plus(Duration.ofDays(7))).toSeconds());
    }

    @Test
    void eachWindowRenewsIndependentlyOnSuccessfulAuthorization() {
        UUID student = createAccount("STUDENT", "ENABLED");
        ModelBudgetPort.Actor actor = ModelBudgetPort.Actor.account(student);
        UUID first = UUID.randomUUID();
        var initial = ((ModelBudgetPort.Authorized) service.authorize(request(first, actor, 1000)))
                .authorization();
        service.settle(new ModelBudgetPort.Settlement(first, new BigDecimal("0.001000"),
                new ModelBudgetPort.Usage(1000L, null, 1000L, null, null, null),
                ModelBudgetPort.SettlementState.ACTUAL));
        clock.advance(Duration.ofDays(6).plusHours(23).plusMinutes(30));
        UUID renewedFiveAttempt = UUID.randomUUID();
        var renewedFive = ((ModelBudgetPort.Authorized) service.authorize(
                request(renewedFiveAttempt, actor, 1000))).authorization();
        assertThat(renewedFive.sevenDayWindow().windowId()).isEqualTo(initial.sevenDayWindow().windowId());
        assertThat(renewedFive.sevenDayWindow().start()).isEqualTo(initial.sevenDayWindow().start());
        assertThat(renewedFive.fiveHourWindow().windowId()).isNotEqualTo(initial.fiveHourWindow().windowId());
        assertThat(renewedFive.fiveHourWindow().start()).isEqualTo(clock.instant());
        assertThat(renewedFive.fiveHourWindow().end()).isEqualTo(clock.instant().plus(Duration.ofHours(5)));
        service.release(renewedFiveAttempt, new ModelBudgetPort.ReleaseBasis(
                ModelBudgetPort.ReleaseKind.NO_SEND_OR_NO_CHARGE, "PRE_SEND", "PRE_SEND_CANCELLED"));
        clock.advance(Duration.ofHours(2));
        UUID renewedWeekAttempt = UUID.randomUUID();
        var renewedWeek = ((ModelBudgetPort.Authorized) service.authorize(
                request(renewedWeekAttempt, actor, 1000))).authorization();
        assertThat(renewedWeek.sevenDayWindow().windowId()).isNotEqualTo(initial.sevenDayWindow().windowId());
        assertThat(renewedWeek.sevenDayWindow().start()).isEqualTo(clock.instant());
        assertThat(renewedWeek.fiveHourWindow().windowId()).isEqualTo(renewedFive.fiveHourWindow().windowId());
        assertThat(renewedWeek.fiveHourWindow().start()).isEqualTo(renewedFive.fiveHourWindow().start());
        service.release(renewedWeekAttempt, new ModelBudgetPort.ReleaseBasis(
                ModelBudgetPort.ReleaseKind.NO_SEND_OR_NO_CHARGE, "PRE_SEND", "PRE_SEND_CANCELLED"));
        assertThat(count("SELECT count(*) FROM public.account_llm_quota_window WHERE account_id = ?",
                student)).isEqualTo(4);
    }

    @Test
    void expiredFiveHourWindowCapsSettlementWhileWeeklyRecordsFullAmount() {
        UUID student = createAccount("STUDENT", "ENABLED");
        ModelBudgetPort.Actor actor = ModelBudgetPort.Actor.account(student);
        UUID first = UUID.randomUUID();
        service.authorize(request(first, actor, 1000));
        service.settle(new ModelBudgetPort.Settlement(first, new BigDecimal("0.004000"),
                new ModelBudgetPort.Usage(4000L, null, 4000L, null, null, null),
                ModelBudgetPort.SettlementState.ACTUAL));
        UUID reserved = UUID.randomUUID();
        service.authorize(request(reserved, actor, 1000));
        clock.advance(Duration.ofHours(5).plusSeconds(1));
        service.settle(new ModelBudgetPort.Settlement(reserved, new BigDecimal("0.002000"),
                new ModelBudgetPort.Usage(2000L, null, 2000L, null, null, null),
                ModelBudgetPort.SettlementState.ACTUAL));
        assertThat(windowSettled(student, "FIVE_HOUR")).isEqualByComparingTo("0.005000");
        assertThat(windowSettled(student, "SEVEN_DAY")).isEqualByComparingTo("0.006000");
        assertThat(count("SELECT count(*) FROM public.account_llm_quota_window WHERE account_id = ?",
                student)).isEqualTo(2);
    }

    @Test
    void lastCreditRaceSerializesAcrossConnectionsAndNeverReservesTwice() throws Exception {
        UUID student = createAccount("STUDENT", "ENABLED");
        ModelBudgetPort.Actor actor = ModelBudgetPort.Actor.account(student);
        UUID setup = UUID.randomUUID();
        service.authorize(request(setup, actor, 1000));
        service.settle(new ModelBudgetPort.Settlement(setup, new BigDecimal("0.004000"),
                new ModelBudgetPort.Usage(4000L, null, 4000L, null, null, null),
                ModelBudgetPort.SettlementState.ACTUAL));
        UUID first = UUID.randomUUID();
        UUID second = UUID.randomUUID();
        CountDownLatch start = new CountDownLatch(1);
        try (ExecutorService pool = Executors.newFixedThreadPool(2)) {
            Future<ModelBudgetPort.Decision> firstResult = pool.submit(() -> {
                start.await();
                return service.authorize(request(first, actor, 1000));
            });
            Future<ModelBudgetPort.Decision> secondResult = pool.submit(() -> {
                start.await();
                return service.authorize(request(second, actor, 1000));
            });
            start.countDown();
            ModelBudgetPort.Decision one = firstResult.get(10, TimeUnit.SECONDS);
            ModelBudgetPort.Decision two = secondResult.get(10, TimeUnit.SECONDS);
            List<ModelBudgetPort.Decision> results = List.of(one, two);
            assertThat(results).filteredOn(decision -> decision instanceof ModelBudgetPort.Authorized).hasSize(1);
            assertThat(results).filteredOn(decision -> decision instanceof ModelBudgetPort.Denied).singleElement()
                    .satisfies(decision -> assertThat(((ModelBudgetPort.Denied) decision).reason())
                            .isEqualTo(ModelBudgetPort.DenialReason.BUDGET_CONCURRENCY_LIMITED));
        }
        assertThat(windowReserved(student, "FIVE_HOUR")).isEqualByComparingTo("0.001000");
        assertThat(count("SELECT count(*) FROM public.account_llm_budget_reservation WHERE account_id = ?",
                student)).isEqualTo(2);
    }

    @Test
    void cumulativeCountersCannotRegressEvenWhenThePriceIncreasesAndUnknownKeepsTrustedUsage() {
        UUID student = createAccount("STUDENT", "ENABLED");
        UUID id = UUID.randomUUID();
        service.authorize(new ModelBudgetPort.AuthorizationRequest(id, ModelBudgetPort.Actor.account(student),
                "provider", "generator", ModelUsagePort.Operation.GENERATION, ModelUsagePort.Purpose.SEARCH_QUERY,
                "price-v1", 1000, null, null, "permit", clock.instant().plusSeconds(30), clock.instant().plusSeconds(15)));
        var trusted = new ModelBudgetPort.Usage(1000L, 100L, 1100L, 10L, null, null, 50L);
        service.updateInFlightUsage(id, 1, trusted);
        service.updateInFlightUsage(id, 2, new ModelBudgetPort.Usage(900L, 600L, 1500L, 10L, null, null, 60L));
        service.updateInFlightUsage(id, 3, new ModelBudgetPort.Usage(1200L, 300L, 1500L, 10L, null, null, 20L));
        service.updateInFlightUsage(id, 4, new ModelBudgetPort.Usage(1200L, 300L, 1500L, null, null, null, 60L));
        assertThat(windowReserved(student, "FIVE_HOUR")).isEqualByComparingTo("0.001100");
        var unknown = new ModelBudgetPort.Settlement(id, null, ModelBudgetPort.Usage.EMPTY,
                ModelBudgetPort.SettlementState.UNKNOWN);
        assertThat(service.settle(unknown).settledCost()).isEqualByComparingTo("0.001100");
        assertThat(service.settle(new ModelBudgetPort.Settlement(id, null,
                new ModelBudgetPort.Usage(8000L, 1L, null, null, null, null),
                ModelBudgetPort.SettlementState.ACTUAL)).settledCost()).isEqualByComparingTo("0.001100");
        assertThat(windowReserved(student, "SEVEN_DAY")).isZero();
        assertThat(jdbc.queryForObject("SELECT usage_state FROM public.account_llm_budget_reservation WHERE attempt_id = ?",
                String.class, id)).isEqualTo("PARTIAL");
        assertThat(count("SELECT count(*) FROM public.account_llm_quota_usage WHERE tokens_in = ? AND tokens_out = ?",
                1000, 100)).isEqualTo(2);
    }

    @Test
    void timeoutAloneCannotReleaseAndRecoveryRollsBackWithItsTerminalTransaction() {
        UUID student = createAccount("STUDENT", "ENABLED");
        UUID id = UUID.randomUUID();
        var actor = ModelBudgetPort.Actor.account(student);
        service.authorize(request(id, actor, 1000));
        for (String proof : List.of("", "TIMEOUT", "NO_CREDIBLE_USAGE", "PRE_SEND")) {
            var invalid = new ModelBudgetPort.ReleaseBasis(ModelBudgetPort.ReleaseKind.NO_SEND_OR_NO_CHARGE,
                    proof, "EMBEDDING_TIMEOUT");
            assertThatThrownBy(() -> service.release(id, invalid)).isInstanceOf(IllegalArgumentException.class);
        }
        var recovery = new ModelBudgetPort.ReleaseBasis(ModelBudgetPort.ReleaseKind.RECOVERY_FAILURE,
                "EXPIRED_EXECUTION", "EMBEDDING_RECOVERY_UNKNOWN");
        assertThatThrownBy(() -> service.release(id, recovery)).isInstanceOf(IllegalStateException.class);
        var transaction = new TransactionTemplate(new DataSourceTransactionManager(source));
        transaction.executeWithoutResult(status -> {
            service.release(id, recovery);
            assertThat(windowReserved(student, "FIVE_HOUR")).isZero();
            status.setRollbackOnly();
        });
        assertThat(windowReserved(student, "FIVE_HOUR")).isEqualByComparingTo("0.001");
        service.updateInFlightUsage(id, 1, new ModelBudgetPort.Usage(700L, null, null, null, null, null));
        transaction.executeWithoutResult(status -> service.release(id, recovery));
        transaction.executeWithoutResult(status -> service.release(id, recovery));
        assertThat(windowSettled(student, "SEVEN_DAY")).isEqualByComparingTo("0.0007");
        UUID free = UUID.randomUUID();
        service.authorize(request(free, actor, 1000));
        service.release(free, new ModelBudgetPort.ReleaseBasis(ModelBudgetPort.ReleaseKind.NO_SEND_OR_NO_CHARGE,
                "PROVIDER_NO_CHARGE", "NO_CHARGE"));
        assertThat(windowReserved(student, "SEVEN_DAY")).isZero();
        assertThat(windowSettled(student, "FIVE_HOUR")).isEqualByComparingTo("0.0007");
    }

    @Test
    void configuredVersionFollowsTheBackendAcrossLimitChanges() {
        var actor = ModelBudgetPort.Actor.account(createAccount("STUDENT", "ENABLED"));
        var priced = new AccountQuotaService(jdbc, new DataSourceTransactionManager(source),
                request -> ModelCosting.GENERATION, "configured-v2");
        assertThat(priced.currentPolicy().orElseThrow().pricingVersion()).isEqualTo("configured-v2");
        var updated = priced.updatePolicy(new QuotaLimits(BigDecimal.TEN, BigDecimal.ONE),
                1, UUID.randomUUID(), "adjust limits");
        assertThat(updated.pricingVersion()).isEqualTo("configured-v2");
        assertThat(jdbc.queryForObject("SELECT pricing_version FROM public.llm_quota_policy", String.class))
                .isEqualTo("price-v1");
        UUID attempt = generation(priced, actor);
        assertThat(jdbc.queryForObject("SELECT pricing_version FROM public.account_llm_budget_reservation "
                + "WHERE attempt_id = ?", String.class, attempt)).isEqualTo("configured-v2");
    }

    @Test
    void generationReceiptsUseTheCacheRateFrozenAtAuthorization() {
        var actor = ModelBudgetPort.Actor.account(createAccount("STUDENT", "ENABLED"));
        var rate = new java.util.concurrent.atomic.AtomicReference<>(new BigDecimal("12.5"));
        var priced = new AccountQuotaService(jdbc, new DataSourceTransactionManager(source),
                request -> new ModelCosting.Rates(new BigDecimal("100"), new BigDecimal("337.5"), rate.get()),
                "price-v1");
        priced.updatePolicy(new QuotaLimits(BigDecimal.TEN, BigDecimal.ONE),
                1, UUID.randomUUID(), "raise allowance");
        UUID first = generation(priced, actor);
        rate.set(new BigDecimal("25"));
        UUID second = generation(priced, actor);
        var reported = new ModelBudgetPort.Usage(1000L, 100L, null, null, null, null, 200L);
        var receipt = new ModelBudgetPort.Settlement(first, null, reported, ModelBudgetPort.SettlementState.ACTUAL);
        assertThat(priced.settle(receipt).settledCost()).isEqualByComparingTo("0.116250");
        assertThat(priced.settle(receipt).settledCost()).isEqualByComparingTo("0.116250");
        assertThat(priced.settle(new ModelBudgetPort.Settlement(second, null, reported,
                ModelBudgetPort.SettlementState.ACTUAL)).settledCost()).isEqualByComparingTo("0.118750");
        assertThat(windowSettled(actor.accountId(), "SEVEN_DAY")).isEqualByComparingTo("0.235000");
    }

    private static UUID generation(AccountQuotaService service, ModelBudgetPort.Actor actor) {
        UUID id = UUID.randomUUID();
        var request = new ModelBudgetPort.AuthorizationRequest(id, actor, "provider", "generator",
                ModelUsagePort.Operation.GENERATION, ModelUsagePort.Purpose.SEARCH_QUERY, "price-v2",
                1000, null, null, "permit", Instant.now().plusSeconds(30), Instant.now().plusSeconds(15));
        assertThat(service.authorize(request)).isInstanceOf(ModelBudgetPort.Authorized.class);
        return id;
    }

    @Test
    void attemptAndQuotaCommitTogetherAndResetWaitsForAuthorization() throws Exception {
        UUID student = createAccount("STUDENT", "ENABLED");
        UUID admin = createAccount("ADMIN", "ENABLED");
        UUID attempt = UUID.randomUUID();
        var actor = ModelBudgetPort.Actor.account(student);
        var input = request(attempt, actor, 1000);
        var transaction = new TransactionTemplate(new DataSourceTransactionManager(source));
        assertThatThrownBy(() -> service.authorizeInTx(input)).isInstanceOf(IllegalStateException.class);
        transaction.executeWithoutResult(status -> {
            assertThat(service.authorizeInTx(input)).isInstanceOf(ModelBudgetPort.Authorized.class);
            status.setRollbackOnly();
        });
        assertThat(count("SELECT count(*) FROM public.account_llm_quota_state WHERE account_id = ?", student)).isZero();
        var resetStarted = new CountDownLatch(1);
        try (var pool = Executors.newSingleThreadExecutor()) {
            Future<Integer> reset = transaction.execute(status -> {
                assertThat(service.authorizeInTx(input)).isInstanceOf(ModelBudgetPort.Authorized.class);
                var pending = pool.submit(() -> {
                    resetStarted.countDown();
                    return service.resetAccounts(java.util.Map.of(student, 1L), 1L, admin,
                            "reset during send");
                });
                try {
                    assertThat(resetStarted.await(5, TimeUnit.SECONDS)).isTrue();
                } catch (InterruptedException interrupted) {
                    Thread.currentThread().interrupt();
                    throw new IllegalStateException(interrupted);
                }
                assertThat(pending.isDone()).isFalse();
                return pending;
            });
            assertThat(reset.get(10, TimeUnit.SECONDS)).isOne();
        }
        assertThat(service.authorize(input)).isInstanceOf(ModelBudgetPort.AlreadyAuthorized.class);
        var next = (ModelBudgetPort.Authorized) service.authorize(request(UUID.randomUUID(), actor, 1000));
        assertThat(next.authorization().accountResetEpoch()).isEqualTo(2);
        service.settle(new ModelBudgetPort.Settlement(attempt, null,
                new ModelBudgetPort.Usage(3000L, null, 3000L, null, null, null),
                ModelBudgetPort.SettlementState.ACTUAL));
        assertThat(windowSettledForWindow(next.authorization().fiveHourWindow().windowId())).isZero();
        assertThat(windowSettledForWindow(next.authorization().sevenDayWindow().windowId())).isZero();
    }

    @Test
    void policyUpdateAndResetKeepOldAuthorizationHistoryOutOfNewWindows() {
        UUID student = createAccount("STUDENT", "ENABLED");
        ModelBudgetPort.Actor actor = ModelBudgetPort.Actor.account(student);
        UUID oldAttempt = UUID.randomUUID();
        var oldAuth = ((ModelBudgetPort.Authorized) service.authorize(request(oldAttempt, actor, 1000)))
                .authorization();
        assertThat(oldAuth.pricingVersion()).isEqualTo("price-v1");
        service.updatePolicy(new QuotaLimits(new BigDecimal("0.02"), new BigDecimal("0.008")), 1,
                UUID.randomUUID(), "adjust limits");
        UUID newAttempt = UUID.randomUUID();
        var newAuth = ((ModelBudgetPort.Authorized) service.authorize(request(newAttempt, actor, 1000)))
                .authorization();
        assertThat(newAuth.pricingVersion()).isEqualTo("price-v1");
        assertThat(newAuth.estimatedCost()).isEqualByComparingTo("0.001000");
        assertThat(newAuth.sevenDayWindow().windowId()).isNotEqualTo(oldAuth.sevenDayWindow().windowId());
        assertThat(newAuth.fiveHourWindow().windowId()).isNotEqualTo(oldAuth.fiveHourWindow().windowId());
        assertThat(windowSettledForWindow(oldAuth.sevenDayWindow().windowId())).isEqualByComparingTo("0");
        assertThat(windowSettledForWindow(oldAuth.fiveHourWindow().windowId())).isEqualByComparingTo("0");
        service.settle(new ModelBudgetPort.Settlement(oldAttempt, new BigDecimal("0.003000"),
                new ModelBudgetPort.Usage(3000L, null, 3000L, null, null, null),
                ModelBudgetPort.SettlementState.ACTUAL));
        assertThat(windowSettledForWindow(oldAuth.sevenDayWindow().windowId())).isEqualByComparingTo("0.003000");
        assertThat(windowSettledForWindow(oldAuth.fiveHourWindow().windowId())).isEqualByComparingTo("0.003000");
        assertThat(windowSettledForWindow(newAuth.sevenDayWindow().windowId())).isEqualByComparingTo("0");
        assertThat(windowSettledForWindow(newAuth.fiveHourWindow().windowId())).isEqualByComparingTo("0");
        assertThat(jdbc.queryForObject("SELECT pricing_version FROM public.account_llm_budget_reservation "
                + "WHERE attempt_id = ?", String.class, oldAttempt)).isEqualTo("price-v1");
        assertThat(jdbc.queryForObject("SELECT pricing_version FROM public.account_llm_budget_reservation "
                + "WHERE attempt_id = ?", String.class, newAttempt)).isEqualTo("price-v1");
        assertThat(jdbc.queryForObject("SELECT cost_points FROM public.account_llm_quota_usage "
                + "WHERE window_id = ? AND pricing_version = 'price-v1'", BigDecimal.class,
                oldAuth.sevenDayWindow().windowId())).isEqualByComparingTo("0.003000");
        assertThat(service.currentPolicy().orElseThrow().pricingVersion()).isEqualTo("price-v1");
        assertThat(service.currentPolicy().orElseThrow().configRevision()).isEqualTo(2);
        service.settle(new ModelBudgetPort.Settlement(newAttempt, null,
                new ModelBudgetPort.Usage(1000L, null, 1000L, null, null, null),
                ModelBudgetPort.SettlementState.ACTUAL));
        assertThat(windowSettledForWindow(newAuth.sevenDayWindow().windowId())).isEqualByComparingTo("0.001000");
        QuotaPolicy reused = service.updatePolicy(
                new QuotaLimits(new BigDecimal("0.02"), new BigDecimal("0.008")),
                2, UUID.randomUUID(), "retain version when updating limits");
        assertThat(reused.pricingVersion()).isEqualTo("price-v1");
        assertThat(reused.costUnit()).isEqualTo("CREDIT");
        assertThat(reused.configRevision()).isEqualTo(3);
    }

    @Test
    void sampleCreditAllowancesKeepTokenEquivalentAndExactSixDecimalScale() {
        jdbc.execute("TRUNCATE public.llm_quota_policy_change, public.llm_quota_policy CASCADE");
        service = new AccountQuotaService(jdbc, new DataSourceTransactionManager(source),
                request -> ModelCosting.INPUT_ONLY, "price-credit-sample", clock);
        service.bootstrapPolicy(new QuotaPolicySettings(new BigDecimal("0.03"), new BigDecimal("0.005"),
                "price-credit-sample"));
        UUID student = createAccount("STUDENT", "ENABLED");
        ModelBudgetPort.Actor actor = ModelBudgetPort.Actor.account(student);

        UUID first = UUID.randomUUID();
        var firstAuth = ((ModelBudgetPort.Authorized) service.authorize(request(first, actor, 250)))
                .authorization();
        assertThat(firstAuth.pricingVersion()).isEqualTo("price-credit-sample");
        assertThat(firstAuth.estimatedCost()).isEqualByComparingTo("0.000250");
        assertThat(windowReserved(student, "SEVEN_DAY")).isEqualByComparingTo("0.000250");
        assertThat(windowReserved(student, "FIVE_HOUR")).isEqualByComparingTo("0.000250");
        service.settle(new ModelBudgetPort.Settlement(first, new BigDecimal("0.000250"),
                new ModelBudgetPort.Usage(250L, null, 250L, null, null, null),
                ModelBudgetPort.SettlementState.ACTUAL));
        assertThat(windowSettled(student, "SEVEN_DAY")).isEqualByComparingTo("0.000250");
        assertThat(windowSettled(student, "FIVE_HOUR")).isEqualByComparingTo("0.000250");

        UUID second = UUID.randomUUID();
        var secondAuth = ((ModelBudgetPort.Authorized) service.authorize(request(second, actor, 5000)))
                .authorization();
        assertThat(secondAuth.estimatedCost()).isEqualByComparingTo("0.005000");
        service.settle(new ModelBudgetPort.Settlement(second, new BigDecimal("0.005000"),
                new ModelBudgetPort.Usage(5000L, null, 5000L, null, null, null),
                ModelBudgetPort.SettlementState.ACTUAL));
        assertThat(windowSettled(student, "FIVE_HOUR")).isEqualByComparingTo("0.005250");
        assertThat(windowSettled(student, "SEVEN_DAY")).isEqualByComparingTo("0.005250");
        assertThat(jdbc.queryForMap("SELECT tokens_in, total_tokens, embedding_tokens, pricing_version "
                + "FROM public.account_llm_quota_usage WHERE window_id = ?",
                firstAuth.sevenDayWindow().windowId()))
                .containsEntry("tokens_in", 5250L)
                .containsEntry("total_tokens", 5250L)
                .containsEntry("embedding_tokens", 5250L)
                .containsEntry("pricing_version", "price-credit-sample");

        var denied = (ModelBudgetPort.Denied) service.authorize(request(UUID.randomUUID(), actor, 1));
        assertThat(denied.reason()).isEqualTo(ModelBudgetPort.DenialReason.BUDGET_EXCEEDED);
        assertThat(denied.blockingWindows()).containsExactly(ModelBudgetPort.WindowType.FIVE_HOUR);
    }

    private ModelBudgetPort.AuthorizationRequest request(UUID attempt, ModelBudgetPort.Actor actor,
            long estimatedTokens) {
        return new ModelBudgetPort.AuthorizationRequest(attempt, actor, "dashscope", "embedding-model",
                ModelUsagePort.Operation.EMBEDDING, ModelUsagePort.Purpose.SEARCH_QUERY, "price-v1",
                estimatedTokens, null, null, "permit-" + attempt, clock.instant().plusSeconds(2),
                clock.instant().plusSeconds(1));
    }

    private void settleAuthorized(UUID account, ModelBudgetPort.Actor actor, String cost) {
        UUID attempt = UUID.randomUUID();
        var decision = service.authorize(request(attempt, actor, 1000));
        assertThat(decision).isInstanceOf(ModelBudgetPort.Authorized.class);
        BigDecimal actual = new BigDecimal(cost);
        long tokens = actual.movePointRight(6).longValueExact();
        service.settle(new ModelBudgetPort.Settlement(attempt, actual,
                new ModelBudgetPort.Usage(tokens, null, tokens, null, null, null),
                ModelBudgetPort.SettlementState.ACTUAL));
    }

    private UUID createAccount(String role, String status) {
        UUID id = UUID.randomUUID();
        String suffix = id.toString().substring(0, 8);
        jdbc.update("""
                INSERT INTO public.account
                (id, email_normalized, display_name, password_hash, email_verified_at, role,
                 teacher_qualification_status, account_status, credential_version, revision, created_at, updated_at)
                VALUES (?, ?, 'Budget Test', 'synthetic-hash', now(), ?, ?, ?, 1, 1, now(), now())
                """, id, "budget-" + suffix + "@example.test", role,
                "TEACHER".equals(role) ? "APPROVED" : "NONE", status);
        accounts.add(id);
        return id;
    }

    private BigDecimal windowReserved(UUID account, String type) {
        return jdbc.queryForObject("""
                SELECT reserved_cost FROM public.account_llm_quota_window
                WHERE account_id = ? AND window_type = ? ORDER BY window_start DESC LIMIT 1
                """, BigDecimal.class, account, type);
    }

    private BigDecimal windowSettled(UUID account, String type) {
        return jdbc.queryForObject("""
                SELECT settled_cost FROM public.account_llm_quota_window
                WHERE account_id = ? AND window_type = ? ORDER BY window_start DESC LIMIT 1
                """, BigDecimal.class, account, type);
    }

    private BigDecimal windowSettledForWindow(UUID windowId) {
        return jdbc.queryForObject("SELECT settled_cost FROM public.account_llm_quota_window WHERE window_id = ?",
                BigDecimal.class, windowId);
    }

    private int count(String sql, Object... args) {
        Integer value = jdbc.queryForObject(sql, Integer.class, args);
        return value == null ? 0 : value;
    }

    static final class MutableClock extends Clock {
        private Instant now;

        MutableClock(Instant now) {
            this.now = now;
        }

        void advance(Duration duration) {
            now = now.plus(duration);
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
