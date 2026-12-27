package io.github.iy88.project2.account.quota;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import io.github.iy88.project2.account.QuotaDatabase;
import io.github.iy88.project2.account.kernel.AccountLifecycleFailure;

import io.github.iy88.project2.account.quota.AccountQuotaViews.QuotaWindowState;
import io.github.iy88.project2.account.quota.AccountQuotaViews.SelfView;
import io.github.iy88.project2.account.quota.AccountQuotaViews.Window;
import io.github.iy88.project2.contracts.course.ModelBudgetPort;
import io.github.iy88.project2.contracts.course.ModelCosting;
import io.github.iy88.project2.contracts.course.ModelUsagePort;

import java.io.IOException;
import java.math.BigDecimal;
import java.sql.Connection;
import java.sql.PreparedStatement;
import java.time.Clock;
import java.time.Instant;
import java.util.ArrayList;
import java.util.List;
import java.util.UUID;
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

@ResourceLock("postgres-account-llm-quota")
class OwnAccountQuotaIT {
    private static final QuotaDatabase DATABASE = new QuotaDatabase();
    private static PGSimpleDataSource source;
    private static JdbcTemplate jdbc;
    private final List<UUID> accounts = new ArrayList<>();
    private final Clock clock = Clock.systemUTC();
    private AccountQuotaService service;
    private OwnAccountQuota quota;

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
    void setUp() {
        truncateQuota();
        service = new AccountQuotaService(jdbc, new DataSourceTransactionManager(source),
                request -> ModelCosting.INPUT_ONLY, "price-v1", clock);
        service.bootstrapPolicy(new QuotaPolicySettings(new BigDecimal("10"), new BigDecimal("5"), "price-v1"));
        quota = new OwnAccountQuota(jdbc);
    }

    @AfterEach
    void cleanUp() {
        truncateQuota();
        accounts.forEach(id -> jdbc.update("DELETE FROM public.account WHERE id = ?", id));
        accounts.clear();
    }

    @Test
    void scopesToTheRequestedAccountAndNeverWritesOrCreatesWindows() {
        UUID student = createAccount("STUDENT");
        UUID teacher = createAccount("TEACHER");

        SelfView emptyStudent = quota.get(student);
        SelfView emptyTeacher = quota.get(teacher);
        assertThat(emptyStudent.accountId()).isEqualTo(student);
        assertThat(emptyTeacher.accountId()).isEqualTo(teacher);
        assertUnstarted(emptyStudent, "10.000000", "5.000000");
        assertUnstarted(emptyTeacher, "10.000000", "5.000000");
        assertThat(count("SELECT count(*) FROM public.account_llm_quota_state")).isZero();
        assertThat(count("SELECT count(*) FROM public.account_llm_quota_window")).isZero();
        assertThat(count("SELECT count(*) FROM public.account_llm_budget_reservation")).isZero();

        settleAuthorized(student, ModelBudgetPort.Actor.account(student), "2.000000");
        SelfView loadedStudent = quota.get(student);
        SelfView unaffectedTeacher = quota.get(teacher);
        assertThat(loadedStudent.accountId()).isEqualTo(student);
        assertWindow(loadedStudent.sevenDay(), "10.000000", "2.000000", "8.000000",
                QuotaWindowState.ACTIVE);
        assertWindow(loadedStudent.fiveHour(), "5.000000", "2.000000", "3.000000",
                QuotaWindowState.ACTIVE);
        assertThat(unaffectedTeacher.accountId()).isEqualTo(teacher);
        assertUnstarted(unaffectedTeacher, "10.000000", "5.000000");
        assertThat(count("SELECT count(*) FROM public.account_llm_quota_window WHERE account_id = ?", teacher)).isZero();

        long rowVersion = jdbc.queryForObject(
                "SELECT row_version FROM public.account_llm_quota_state WHERE account_id = ?", Long.class, student);
        quota.get(student);
        assertThat(jdbc.queryForObject(
                "SELECT row_version FROM public.account_llm_quota_state WHERE account_id = ?", Long.class, student))
                .isEqualTo(rowVersion);
        assertThat(count("SELECT count(*) FROM public.account_llm_quota_window WHERE account_id = ?", student))
                .isEqualTo(2);
    }

    @Test
    void projectsIndependentWindowsAndExpiredWindowsWithoutMutatingState() {
        UUID student = createAccount("STUDENT");
        ModelBudgetPort.Actor actor = ModelBudgetPort.Actor.account(student);
        settleAuthorized(student, actor, "4.000000");
        UUID inFlight = UUID.randomUUID();
        assertThat(service.authorize(request(inFlight, student, 1_000_000)))
                .isInstanceOf(ModelBudgetPort.Authorized.class);

        SelfView active = quota.get(student);
        assertWindow(active.sevenDay(), "10.000000", "4.000000", "5.000000",
                QuotaWindowState.ACTIVE);
        assertWindow(active.fiveHour(), "5.000000", "4.000000", "0.000000",
                QuotaWindowState.ACTIVE);
        assertThat(active.sevenDay().windowStartedAt()).isNotNull();
        assertThat(active.sevenDay().windowEndsAt()).isNotNull();
        assertThat(active.fiveHour().windowStartedAt()).isNotNull();
        assertThat(active.fiveHour().windowEndsAt()).isNotNull();

        long rowVersion = stateRowVersion(student);
        int windowCount = count("SELECT count(*) FROM public.account_llm_quota_window WHERE account_id = ?", student);
        jdbc.update("""
                UPDATE public.account_llm_quota_window
                SET window_start = statement_timestamp() - interval '5 hours' - interval '1 second',
                    window_end = statement_timestamp() - interval '1 second'
                WHERE window_id = (SELECT five_hour_window_id FROM public.account_llm_quota_state WHERE account_id = ?)
                """, student);
        SelfView shortExpired = quota.get(student);
        assertWindow(shortExpired.sevenDay(), "10.000000", "4.000000", "5.000000",
                QuotaWindowState.ACTIVE);
        assertThat(shortExpired.sevenDay().windowEndsAt()).isNotNull();
        assertUnstartedWindow(shortExpired.fiveHour(), "5.000000");
        assertThat(stateRowVersion(student)).isEqualTo(rowVersion);
        assertThat(count("SELECT count(*) FROM public.account_llm_quota_window WHERE account_id = ?", student))
                .isEqualTo(windowCount);

        jdbc.update("""
                UPDATE public.account_llm_quota_window
                SET window_start = statement_timestamp() - interval '168 hours' - interval '1 second',
                    window_end = statement_timestamp() - interval '1 second'
                WHERE window_id = (SELECT seven_day_window_id FROM public.account_llm_quota_state WHERE account_id = ?)
                """, student);
        SelfView bothExpired = quota.get(student);
        assertUnstarted(bothExpired, "10.000000", "5.000000");
        assertThat(stateRowVersion(student)).isEqualTo(rowVersion);
        assertThat(count("SELECT count(*) FROM public.account_llm_quota_window WHERE account_id = ?", student))
                .isEqualTo(windowCount);
    }

    @Test
    void projectionsFollowPolicyAndAccountGenerationsWithoutWriting() {
        UUID student = createAccount("STUDENT");
        UUID other = createAccount("TEACHER");
        settleAuthorized(student, ModelBudgetPort.Actor.account(student), "2.000000");
        settleAuthorized(other, ModelBudgetPort.Actor.account(other), "3.000000");
        assertThat(quota.get(student).sevenDay().quotaWindowState()).isEqualTo(QuotaWindowState.ACTIVE);

        int windowsBefore = count("SELECT count(*) FROM public.account_llm_quota_window");
        service.updatePolicy(new QuotaLimits(new BigDecimal("20"), new BigDecimal("8")), 1,
                UUID.randomUUID(), "adjust limits");
        SelfView staleStudent = quota.get(student);
        SelfView staleOther = quota.get(other);
        assertUnstarted(staleStudent, "20.000000", "8.000000");
        assertUnstarted(staleOther, "20.000000", "8.000000");
        assertThat(jdbc.queryForObject(
                "SELECT policy_revision FROM public.account_llm_quota_state WHERE account_id = ?", Long.class, student))
                .isOne();
        assertThat(count("SELECT count(*) FROM public.account_llm_quota_window")).isEqualTo(windowsBefore);

        settleAuthorized(student, ModelBudgetPort.Actor.account(student), "2.000000");
        SelfView renewedStudent = quota.get(student);
        assertWindow(renewedStudent.sevenDay(), "20.000000", "2.000000", "18.000000",
                QuotaWindowState.ACTIVE);
        assertWindow(renewedStudent.fiveHour(), "8.000000", "2.000000", "6.000000",
                QuotaWindowState.ACTIVE);
        assertThat(renewedStudent.sevenDay().windowEndsAt()).isNotNull();
        assertThat(quota.get(other).sevenDay().quotaWindowState()).isEqualTo(QuotaWindowState.UNSTARTED);

        settleAuthorized(other, ModelBudgetPort.Actor.account(other), "1.000000");
        service.resetAccounts(java.util.Map.of(student, 1L),
                service.currentPolicy().orElseThrow().globalResetEpoch(), UUID.randomUUID(), "reset one account");
        SelfView resetStudent = quota.get(student);
        SelfView activeOther = quota.get(other);
        assertUnstarted(resetStudent, "20.000000", "8.000000");
        assertWindow(activeOther.sevenDay(), "20.000000", "1.000000", "19.000000",
                QuotaWindowState.ACTIVE);
        assertThat(activeOther.sevenDay().windowEndsAt()).isNotNull();
    }

    @Test
    void readsOneSnapshotWithoutBlockingAnOpenModelWriteTransaction() throws Exception {
        UUID student = createAccount("STUDENT");
        settleAuthorized(student, ModelBudgetPort.Actor.account(student), "4.000000");

        try (Connection writer = source.getConnection()) {
            writer.setAutoCommit(false);
            try (PreparedStatement update = writer.prepareStatement("""
                    UPDATE public.account_llm_quota_window
                    SET reserved_cost = reserved_cost + 1
                    WHERE account_id = ?
                    """)) {
                update.setObject(1, student);
                assertThat(update.executeUpdate()).isEqualTo(2);
            }
            try (ExecutorService reader = Executors.newSingleThreadExecutor()) {
                Future<SelfView> pending = reader.submit(() -> quota.get(student));
                SelfView beforeCommit = pending.get(5, TimeUnit.SECONDS);
                assertWindow(beforeCommit.sevenDay(), "10.000000", "4.000000", "6.000000",
                        QuotaWindowState.ACTIVE);
                assertWindow(beforeCommit.fiveHour(), "5.000000", "4.000000", "1.000000",
                        QuotaWindowState.ACTIVE);
            }
            writer.commit();
        }

        SelfView afterCommit = quota.get(student);
        assertWindow(afterCommit.sevenDay(), "10.000000", "4.000000", "5.000000",
                QuotaWindowState.ACTIVE);
        assertWindow(afterCommit.fiveHour(), "5.000000", "4.000000", "0.000000",
                QuotaWindowState.ACTIVE);
    }

    @Test
    void allowsPendingTeachersAndRejectsAdminsAndDisabledAccountsWithoutWriting() {
        UUID pendingTeacher = createAccount("STUDENT", "PENDING", "ENABLED");
        UUID admin = createAccount("ADMIN", "NONE", "ENABLED");
        UUID disabled = createAccount("STUDENT", "PENDING", "DISABLED");

        SelfView view = quota.get(pendingTeacher);
        assertThat(view.quotaMode()).isEqualTo("STUDENT_OR_TEACHER");
        assertUnstarted(view, "10.000000", "5.000000");
        assertThatThrownBy(() -> quota.get(admin))
                .isInstanceOfSatisfying(AccountLifecycleFailure.class, failure -> {
                    assertThat(failure.statusCode()).isEqualTo(403);
                    assertThat(failure.code()).isEqualTo("FORBIDDEN");
                });
        assertThatThrownBy(() -> quota.get(disabled))
                .isInstanceOfSatisfying(AccountLifecycleFailure.class, failure -> {
                    assertThat(failure.statusCode()).isEqualTo(401);
                    assertThat(failure.code()).isEqualTo("AUTHENTICATION_REQUIRED");
                });
        assertThat(count("SELECT count(*) FROM public.account_llm_quota_state")).isZero();
        assertThat(count("SELECT count(*) FROM public.account_llm_quota_window")).isZero();
        assertThat(count("SELECT count(*) FROM public.account_llm_budget_reservation")).isZero();
    }

    private ModelBudgetPort.AuthorizationRequest request(UUID attempt, UUID account, long estimatedTokens) {
        Instant now = clock.instant();
        return new ModelBudgetPort.AuthorizationRequest(attempt, ModelBudgetPort.Actor.account(account),
                "dashscope", "embedding-model", ModelUsagePort.Operation.EMBEDDING,
                ModelUsagePort.Purpose.SEARCH_QUERY, "price-v1", estimatedTokens, null, null, "permit-" + attempt,
                now.plusSeconds(2), now.plusSeconds(1));
    }

    private void settleAuthorized(UUID account, ModelBudgetPort.Actor actor, String cost) {
        UUID attempt = UUID.randomUUID();
        assertThat(service.authorize(request(attempt, account, 1_000_000)))
                .isInstanceOf(ModelBudgetPort.Authorized.class);
        BigDecimal actual = new BigDecimal(cost);
        long tokens = actual.movePointRight(6).longValueExact();
        service.settle(new ModelBudgetPort.Settlement(attempt, actual,
                new ModelBudgetPort.Usage(tokens, null, tokens, null, null, null),
                ModelBudgetPort.SettlementState.ACTUAL));
    }

    private UUID createAccount(String role) {
        return createAccount(role, "TEACHER".equals(role) ? "APPROVED" : "NONE", "ENABLED");
    }

    private UUID createAccount(String role, String qualification, String status) {
        UUID id = UUID.randomUUID();
        jdbc.update("""
                INSERT INTO public.account
                (id, email_normalized, display_name, password_hash, email_verified_at, role,
                 teacher_qualification_status, account_status, credential_version, revision, created_at, updated_at)
                VALUES (?, ?, 'Own Quota Test', 'synthetic-hash', now(), ?, ?, ?, 1, 1, now(), now())
                """, id, "own-quota-" + id + "@example.test", role, qualification, status);
        accounts.add(id);
        return id;
    }

    private static void assertUnstarted(SelfView view, String weeklyLimit, String fiveLimit) {
        assertUnstartedWindow(view.sevenDay(), weeklyLimit);
        assertUnstartedWindow(view.fiveHour(), fiveLimit);
    }

    private static void assertUnstartedWindow(Window window, String limit) {
        assertThat(window.limit()).isEqualByComparingTo(limit);
        assertThat(window.settledCost()).isEqualByComparingTo("0.000000");
        assertThat(window.remainingCost()).isEqualByComparingTo(limit);
        assertThat(window.windowStartedAt()).isNull();
        assertThat(window.windowEndsAt()).isNull();
        assertThat(window.quotaWindowState()).isEqualTo(QuotaWindowState.UNSTARTED);
    }

    private static void assertWindow(Window window, String limit, String settled,
            String remaining, QuotaWindowState state) {
        assertThat(window.limit()).isEqualByComparingTo(limit);
        assertThat(window.settledCost()).isEqualByComparingTo(settled);
        assertThat(window.remainingCost()).isEqualByComparingTo(remaining);
        assertThat(window.quotaWindowState()).isEqualTo(state);
    }

    private long stateRowVersion(UUID account) {
        Long value = jdbc.queryForObject(
                "SELECT row_version FROM public.account_llm_quota_state WHERE account_id = ?", Long.class, account);
        return value == null ? 0L : value;
    }

    private static int count(String sql, Object... args) {
        Integer value = jdbc.queryForObject(sql, Integer.class, args);
        return value == null ? 0 : value;
    }

    private static void truncateQuota() {
        jdbc.execute("""
                TRUNCATE public.account_llm_quota_usage, public.account_llm_budget_reservation,
                         public.account_llm_quota_state, public.account_llm_quota_window,
                         public.account_llm_quota_reset_event, public.llm_quota_policy_change,
                         public.llm_quota_policy CASCADE
                """);
    }
}
