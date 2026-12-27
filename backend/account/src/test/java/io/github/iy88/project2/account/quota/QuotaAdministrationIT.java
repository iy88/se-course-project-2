package io.github.iy88.project2.account.quota;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import io.github.iy88.project2.account.QuotaDatabase;
import io.github.iy88.project2.account.kernel.AccountLifecycleFailure;
import io.github.iy88.project2.account.quota.AccountQuotaViews.QuotaWindowState;
import io.github.iy88.project2.account.quota.AdminQuotaViews.ChangeResult;
import io.github.iy88.project2.account.quota.AdminQuotaViews.Policy;
import io.github.iy88.project2.account.quota.AdminQuotaViews.PolicyChange;
import io.github.iy88.project2.account.quota.AdminQuotaViews.Reset;
import io.github.iy88.project2.account.quota.AdminQuotaViews.ResetResult;
import io.github.iy88.project2.account.quota.AdminQuotaViews.SelectedAccount;
import io.github.iy88.project2.contracts.course.ModelBudgetPort;
import io.github.iy88.project2.contracts.course.ModelCosting;
import io.github.iy88.project2.contracts.course.ModelUsagePort;

import java.io.IOException;
import java.math.BigDecimal;
import java.sql.Timestamp;
import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.time.ZoneOffset;
import java.util.ArrayList;
import java.util.List;
import java.util.UUID;
import java.util.concurrent.CyclicBarrier;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicReference;
import javax.sql.DataSource;

import org.flywaydb.core.Flyway;
import org.junit.jupiter.api.AfterAll;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.parallel.ResourceLock;
import org.postgresql.ds.PGSimpleDataSource;
import org.springframework.context.annotation.AnnotationConfigApplicationContext;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.datasource.DataSourceTransactionManager;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.annotation.EnableTransactionManagement;
import org.springframework.transaction.support.TransactionTemplate;

/**
 * T12 D7 administration checks on real PostgreSQL connections. The integration operator runs
 * this suite with an isolated database; unit validation lives in QuotaAdministrationValidationTest.
 */
@ResourceLock("postgres-account-llm-quota")
class QuotaAdministrationIT {
    private static final QuotaDatabase DATABASE = new QuotaDatabase();
    private static final UUID ADMIN = UUID.fromString("00000000-0000-4000-8000-000000000900");
    private static final UUID ACCOUNT_A = UUID.fromString("10000000-0000-4000-8000-000000000001");
    private static final UUID ACCOUNT_B = UUID.fromString("10000000-0000-4000-8000-000000000002");
    private static final UUID ACCOUNT_C = UUID.fromString("10000000-0000-4000-8000-000000000003");
    private static PGSimpleDataSource source;
    private static JdbcTemplate jdbc;
    private static AnnotationConfigApplicationContext context;
    private static QuotaAdministration administration;
    private static AccountQuotaService quotas;
    private static OwnAccountQuota own;
    private static PlatformTransactionManager transactions;
    private final List<UUID> accounts = new ArrayList<>();

    @BeforeAll
    static void startDatabase() throws IOException {
        source = DATABASE.open();
        Flyway.configure().dataSource(source).load().migrate();
        jdbc = new JdbcTemplate(source);
        insertAccount(ADMIN, "ADMIN", "APPROVED", "ENABLED", "管理员");
        context = new AnnotationConfigApplicationContext();
        context.registerBean(PGSimpleDataSource.class, () -> source);
        context.register(QuotaConfig.class, QuotaAdministration.class);
        context.refresh();
        administration = context.getBean(QuotaAdministration.class);
        quotas = context.getBean(AccountQuotaService.class);
        own = context.getBean(OwnAccountQuota.class);
        transactions = context.getBean(PlatformTransactionManager.class);
    }

    @AfterAll
    static void stop() {
        if (context != null) {
            context.close();
        }
        DATABASE.close();
    }

    @BeforeEach
    void clean() {
        truncateQuota();
        quotas.bootstrapPolicy(new QuotaPolicySettings(new BigDecimal("10"), new BigDecimal("5"), "price-v1"));
    }

    @AfterEach
    void removeAccounts() {
        truncateQuota();
        for (UUID account : accounts) {
            jdbc.update("DELETE FROM public.account WHERE id = ?", account);
        }
        accounts.clear();
    }

    @Test
    void policyUpdateReturnsStoredTimestampForNanosecondClock() {
        Clock clock = Clock.fixed(Instant.parse("2026-12-22T12:24:25.888477769Z"), ZoneOffset.UTC);
        AccountQuotaService service = new AccountQuotaService(jdbc, transactions,
                request -> ModelCosting.INPUT_ONLY, "price-v1", clock);
        QuotaPolicy updated = service.updatePolicy(
                new QuotaLimits(new BigDecimal("12"), new BigDecimal("6")),
                1L, ADMIN, "校验数据库时间精度");
        assertThat(updated).isEqualTo(service.currentPolicy().orElseThrow());
    }

    @Test
    void policyBootstrapAndUpdateAdvanceOnceAndReplayReturnsOriginalReceipt() {
        var bootstrap = administration.policy();
        assertThat(bootstrap.revision()).isOne();
        assertThat(bootstrap.globalResetEpoch()).isOne();
        assertThat(bootstrap.costUnit()).isEqualTo("CREDIT");
        assertThat(bootstrap.updatedBy()).isNull();
        assertThat(bootstrap.source()).isEqualTo("BOOTSTRAP_ENV");

        var input = new PolicyChange(new BigDecimal("12.5"), new BigDecimal("4.25"), 1L, "年度调整");
        ChangeResult updated = administration.change(ADMIN, "policy-key", input);
        assertThat(updated.policy().revision()).isEqualTo(2);
        assertThat(updated.policy().globalResetEpoch()).isEqualTo(2);
        assertThat(updated.globalResetEpoch()).isEqualTo(2);
        assertThat(updated.policy().sevenDayCostLimit()).isEqualByComparingTo("12.5");
        assertThat(updated.policy().fiveHourCostLimit()).isEqualByComparingTo("4.25");
        assertThat(updated.policy().pricingVersion()).isEqualTo(bootstrap.pricingVersion());
        assertThat(count("""
                SELECT count(*) FROM public.llm_quota_policy_change WHERE change_source = 'ADMIN_POLICY'
                  AND previous_pricing_version = 'price-v1' AND new_pricing_version = previous_pricing_version
                """)).isOne();
        assertThat(updated.policy().costUnit()).isEqualTo("CREDIT");
        assertThat(updated.policy().updatedBy().accountId()).isEqualTo(ADMIN);
        assertThat(updated.policy().updatedBy().displayName()).isEqualTo("管理员");
        assertThat(updated.policy().source()).isEqualTo("ADMIN");
        assertThat(updated.effectiveAt()).isEqualTo(updated.policy().updatedAt());
        assertPolicyEquivalent(administration.policy(), updated.policy());
        assertThat(count("SELECT count(*) FROM public.llm_quota_policy_change WHERE change_source = 'ADMIN_POLICY'"))
                .isOne();
        assertThat(count("SELECT count(*) FROM public.account_llm_quota_reset_event WHERE reset_scope = 'POLICY'"))
                .isOne();

        assertChangeResultEquivalent(administration.change(ADMIN, "policy-key", input), updated);
        assertThat(administration.policy().revision()).isEqualTo(2);
        assertThat(administration.policy().globalResetEpoch()).isEqualTo(2);
        assertThat(count("SELECT count(*) FROM public.llm_quota_policy_change WHERE change_source = 'ADMIN_POLICY'"))
                .isOne();
        assertFailure(() -> administration.change(ADMIN, "policy-stale",
                new PolicyChange(new BigDecimal("20"), new BigDecimal("6"), 1L, "旧版本")),
                409, "QUOTA_POLICY_REVISION_CONFLICT");
        assertFailure(() -> administration.change(ADMIN, "policy-key",
                new PolicyChange(new BigDecimal("12.5"), new BigDecimal("4.25"), 1L, "异负载")),
                409, "IDEMPOTENCY_CONFLICT");
        assertThat(administration.policy().revision()).isEqualTo(2);
        assertThat(administration.policy().globalResetEpoch()).isEqualTo(2);
    }

    @Test
    void selectedResetResetsBothWindowsAndReplayPrecedesStaleness() {
        UUID a = createAccount("STUDENT", "NONE", "ENABLED");
        UUID b = createAccount("TEACHER", "APPROVED", "ENABLED");
        consume(a, 2000);
        consume(b, 1000);
        UUID oldWeek = windowPointer(a, "SEVEN_DAY");
        UUID oldShort = windowPointer(a, "FIVE_HOUR");
        assertThat(accountEpoch(a)).isOne();
        var request = selectedReset(1, 1, "调整", new SelectedAccount(a, 1L), new SelectedAccount(b, 1L));
        ResetResult receipt = administration.reset(ADMIN, "sel-key", request);
        assertThat(receipt.scope()).isEqualTo("SELECTED");
        assertThat(receipt.affectedAccounts()).isEqualTo(2);
        assertThat(receipt.globalResetEpoch()).isOne();
        assertThat(receipt.accountResetEpochs()).containsEntry(a, 2L).containsEntry(b, 2L);
        assertThat(receipt.effectiveAt()).isNotBlank();
        assertThat(accountEpoch(a)).isEqualTo(2);
        assertThat(accountEpoch(b)).isEqualTo(2);
        assertThat(windowPointer(a, "SEVEN_DAY")).isNull();
        assertThat(windowPointer(a, "FIVE_HOUR")).isNull();
        assertThat(count("SELECT count(*) FROM public.account_llm_quota_window WHERE account_id = ?", a))
                .isEqualTo(2);
        assertThat(count("""
                SELECT count(*) FROM public.account_llm_quota_reset_event
                WHERE batch_id = ? AND reset_scope = 'SELECTED'
                """, receipt.resetId())).isEqualTo(2);
        assertThat(jdbc.queryForObject("""
                SELECT reason FROM public.account_llm_quota_reset_event WHERE account_id = ? AND batch_id = ?
                """, String.class, a, receipt.resetId())).isEqualTo("调整");
        assertThat(jdbc.queryForObject("""
                SELECT actor_id FROM public.account_llm_quota_reset_event WHERE account_id = ? AND batch_id = ?
                """, UUID.class, a, receipt.resetId())).isEqualTo(ADMIN);
        assertThat(jdbc.queryForObject("""
                SELECT occurred_at FROM public.account_llm_quota_reset_event WHERE account_id = ? AND batch_id = ?
                """, Timestamp.class, a, receipt.resetId()).toInstant().toString())
                .isEqualTo(receipt.effectiveAt());
        assertThat(windowSettled(oldWeek)).isEqualByComparingTo("0.002000");
        assertThat(windowSettled(oldShort)).isEqualByComparingTo("0.002000");

        consume(a, 3000);
        assertThat(accountEpoch(a)).isEqualTo(2);
        UUID newShort = windowPointer(a, "FIVE_HOUR");
        assertThat(newShort).isNotEqualTo(oldShort);
        assertThat(windowSettled(newShort)).isEqualByComparingTo("0.003000");

        ChangeResult changed = administration.change(ADMIN, "policy-for-replay",
                new PolicyChange(new BigDecimal("20"), new BigDecimal("8"), 1L, "更新"));
        assertThat(changed.globalResetEpoch()).isEqualTo(2);
        int eventsBeforeReplay = count("SELECT count(*) FROM public.account_llm_quota_reset_event");
        assertThat(administration.reset(ADMIN, "sel-key", request)).isEqualTo(receipt);
        assertThat(accountEpoch(a)).isEqualTo(2);
        assertThat(accountEpoch(b)).isEqualTo(2);
        assertThat(windowSettled(newShort)).isEqualByComparingTo("0.003000");
        assertThat(count("SELECT count(*) FROM public.account_llm_quota_reset_event"))
                .isEqualTo(eventsBeforeReplay);
        assertFailure(() -> administration.reset(ADMIN, "sel-key",
                selectedReset(1, 1, "另一个原因", new SelectedAccount(a, 1L), new SelectedAccount(b, 1L))),
                409, "IDEMPOTENCY_CONFLICT");
        assertFailure(() -> administration.reset(ADMIN, "sel-old-policy", request),
                409, "QUOTA_POLICY_REVISION_CONFLICT");
        assertFailure(() -> administration.reset(ADMIN, "sel-old-global",
                selectedReset(2, 1, "旧全局", new SelectedAccount(a, 2L), new SelectedAccount(b, 2L))),
                409, "ACCOUNT_SELECTION_STALE");
        assertFailure(() -> administration.reset(ADMIN, "sel-old-epoch",
                selectedReset(2, 2, "旧账号代次", new SelectedAccount(a, 1L), new SelectedAccount(b, 1L))),
                409, "ACCOUNT_SELECTION_STALE");
        assertThat(accountEpoch(a)).isEqualTo(2);
        assertThat(accountEpoch(b)).isEqualTo(2);
        assertThat(windowSettled(newShort)).isEqualByComparingTo("0.003000");
        assertThat(count("SELECT count(*) FROM public.account_llm_quota_command WHERE idempotency_key IN "
                + "('sel-old-policy', 'sel-old-global', 'sel-old-epoch')")).isZero();
    }

    @Test
    void reorderedSelectionPairsShareFingerprintAndReplayOnce() {
        UUID a = createAccount("STUDENT", "NONE", "ENABLED");
        UUID b = createAccount("TEACHER", "APPROVED", "ENABLED");
        ResetResult receipt = administration.reset(ADMIN, "order-key",
                selectedReset(1, 1, "排序", new SelectedAccount(a, 1L), new SelectedAccount(b, 1L)));
        assertThat(accountEpoch(a)).isEqualTo(2);
        assertThat(accountEpoch(b)).isEqualTo(2);
        assertThat(administration.reset(ADMIN, "order-key",
                selectedReset(1, 1, "排序", new SelectedAccount(b, 1L), new SelectedAccount(a, 1L))))
                .isEqualTo(receipt);
        assertThat(accountEpoch(a)).isEqualTo(2);
        assertThat(accountEpoch(b)).isEqualTo(2);
        assertThat(count("SELECT count(*) FROM public.account_llm_quota_reset_event WHERE reset_scope = 'SELECTED'"))
                .isEqualTo(2);
        assertThat(count("SELECT count(*) FROM public.account_llm_quota_command WHERE idempotency_key = 'order-key'"))
                .isOne();
    }

    @Test
    void staleSelectionRejectsWholeBatchAndPreservesLaterConsumption() {
        UUID a = createAccount(ACCOUNT_A, "STUDENT", "NONE", "ENABLED");
        UUID b = createAccount(ACCOUNT_B, "TEACHER", "APPROVED", "ENABLED");
        UUID c = createAccount(ACCOUNT_C, "STUDENT", "NONE", "ENABLED");
        var selection = selectedReset(1, 1, "批量", new SelectedAccount(a, 1L), new SelectedAccount(b, 1L));
        ResetResult first = administration.reset(ADMIN, "b-reset",
                selectedReset(1, 1, "先重置B", new SelectedAccount(b, 1L)));
        assertThat(first.accountResetEpochs()).containsEntry(b, 2L);
        consume(b, 2000);
        UUID newShort = windowPointer(b, "FIVE_HOUR");
        assertThat(windowSettled(newShort)).isEqualByComparingTo("0.002000");
        int eventsBefore = count("SELECT count(*) FROM public.account_llm_quota_reset_event");
        assertFailure(() -> administration.reset(ADMIN, "a-stale", selection),
                409, "ACCOUNT_SELECTION_STALE");
        assertThat(stateCount(a)).isZero();
        assertThat(count("SELECT count(*) FROM public.account_llm_quota_window WHERE account_id = ?", a)).isZero();
        assertThat(accountEpoch(a)).isOne();
        assertThat(accountEpoch(b)).isEqualTo(2);
        assertThat(accountEpoch(c)).isOne();
        assertThat(stateCount(c)).isZero();
        assertThat(count("SELECT count(*) FROM public.account_llm_quota_reset_event")).isEqualTo(eventsBefore);
        assertThat(count("SELECT count(*) FROM public.account_llm_quota_command WHERE idempotency_key = 'a-stale'"))
                .isZero();
        assertThat(windowPointer(b, "FIVE_HOUR")).isEqualTo(newShort);
        assertThat(windowSettled(newShort)).isEqualByComparingTo("0.002000");
        assertThat(windowReserved(newShort)).isZero();

        ResetResult unrelated = administration.reset(ADMIN, "c-reset",
                selectedReset(1, 1, "仅C变化", new SelectedAccount(c, 1L)));
        assertThat(unrelated.accountResetEpochs()).containsEntry(c, 2L);
        ResetResult accepted = administration.reset(ADMIN, "a-ok",
                selectedReset(1, 1, "仅C变化不影响A", new SelectedAccount(a, 1L)));
        assertThat(accepted.affectedAccounts()).isOne();
        assertThat(accepted.accountResetEpochs()).containsEntry(a, 2L);
        assertThat(stateCount(a)).isOne();
        assertThat(windowPointer(b, "FIVE_HOUR")).isEqualTo(newShort);
        assertThat(windowSettled(newShort)).isEqualByComparingTo("0.002000");
        ResetResult refreshed = administration.reset(ADMIN, "a-b-refreshed",
                selectedReset(1, 1, "刷新后确认", new SelectedAccount(a, 2L), new SelectedAccount(b, 2L)));
        assertThat(refreshed.accountResetEpochs()).containsEntry(a, 3L).containsEntry(b, 3L);
    }

    @Test
    void allResetKeepsLegacyConfirmationAndHidesOldGenerationFromReads() {
        UUID a = createAccount("STUDENT", "NONE", "ENABLED");
        UUID b = createAccount("TEACHER", "APPROVED", "ENABLED");
        consume(a, 2000);
        consume(b, 1000);
        assertThat(administration.reset(ADMIN, "sel-a",
                selectedReset(1, 1, "部分重置", new SelectedAccount(a, 1L))).accountResetEpochs())
                .containsEntry(a, 2L);
        assertThat(accountEpoch(a)).isEqualTo(2);
        assertThat(accountEpoch(b)).isOne();
        consume(a, 2000);
        UUID aShort = windowPointer(a, "FIVE_HOUR");
        UUID aWeek = windowPointer(a, "SEVEN_DAY");
        UUID bShort = windowPointer(b, "FIVE_HOUR");
        UUID oldAttempt = UUID.randomUUID();
        assertThat(quotas.authorize(request(oldAttempt, a, 1000))).isInstanceOf(ModelBudgetPort.Authorized.class);
        long rowVersionBefore = stateRowVersion(a);

        assertFailure(() -> administration.reset(ADMIN, "all-missing",
                new Reset("ALL", null, 1L, null, "全员", null)), 422, "QUOTA_RESET_CONFIRMATION_REQUIRED");
        assertFailure(() -> administration.reset(ADMIN, "all-wrong",
                new Reset("ALL", null, 1L, null, "全员", "RESET_SOME")), 422, "QUOTA_RESET_CONFIRMATION_REQUIRED");
        assertFailure(() -> administration.reset(ADMIN, "all-no-reason",
                new Reset("ALL", null, 1L, null, " ", "RESET_ALL_USERS")), 422, "QUOTA_RESET_CONFIRMATION_REQUIRED");
        assertFailure(() -> administration.reset(ADMIN, "all-old",
                new Reset("ALL", null, 99L, null, "全员", "RESET_ALL_USERS")), 409, "QUOTA_POLICY_REVISION_CONFLICT");
        var all = new Reset("ALL", null, 1L, null, "全员", "RESET_ALL_USERS");
        ResetResult receipt = administration.reset(ADMIN, "all-key", all);
        assertThat(receipt.scope()).isEqualTo("ALL");
        assertThat(receipt.affectedAccounts()).isNull();
        assertThat(receipt.globalResetEpoch()).isEqualTo(2);
        assertThat(receipt.accountResetEpochs()).isNull();
        assertThat(administration.policy().revision()).isOne();
        assertThat(administration.policy().globalResetEpoch()).isEqualTo(2);
        assertThat(accountEpoch(a)).isEqualTo(2);
        assertThat(accountEpoch(b)).isOne();
        assertThat(stateRowVersion(a)).isEqualTo(rowVersionBefore);
        assertThat(windowPointer(a, "FIVE_HOUR")).isEqualTo(aShort);
        assertThat(windowPointer(b, "FIVE_HOUR")).isEqualTo(bShort);
        assertThat(count("""
                SELECT count(*) FROM public.account_llm_quota_reset_event
                WHERE reset_scope = 'ALL' AND reset_id = ?
                """, receipt.resetId())).isOne();
        assertFailure(() -> administration.reset(ADMIN, "all-old-selection",
                selectedReset(1, 1, "旧全局选择", new SelectedAccount(a, 2L), new SelectedAccount(b, 1L))),
                409, "ACCOUNT_SELECTION_STALE");
        assertThat(accountEpoch(a)).isEqualTo(2);
        assertThat(accountEpoch(b)).isOne();
        assertThat(administration.reset(ADMIN, "all-key", all)).isEqualTo(receipt);
        assertThat(administration.policy().globalResetEpoch()).isEqualTo(2);
        assertFailure(() -> administration.reset(ADMIN, "all-key",
                new Reset("ALL", null, 1L, null, "另一个", "RESET_ALL_USERS")), 409, "IDEMPOTENCY_CONFLICT");

        assertThat(own.get(a).sevenDay().quotaWindowState()).isEqualTo(QuotaWindowState.UNSTARTED);
        assertThat(own.get(a).sevenDay().settledCost()).isEqualByComparingTo("0");
        assertThat(own.get(a).fiveHour().quotaWindowState()).isEqualTo(QuotaWindowState.UNSTARTED);
        quotas.settle(new ModelBudgetPort.Settlement(oldAttempt, null,
                new ModelBudgetPort.Usage(1000L, null, 1000L, null, null, null),
                ModelBudgetPort.SettlementState.ACTUAL));
        assertThat(windowSettled(aShort)).isEqualByComparingTo("0.003000");
        assertThat(windowSettled(aWeek)).isEqualByComparingTo("0.003000");
        assertThat(own.get(a).fiveHour().quotaWindowState()).isEqualTo(QuotaWindowState.UNSTARTED);

        UUID nextAttempt = UUID.randomUUID();
        var next = quotas.authorize(request(nextAttempt, a, 1000));
        assertThat(next).isInstanceOfSatisfying(ModelBudgetPort.Authorized.class, authorized -> {
            assertThat(authorized.authorization().globalResetEpoch()).isEqualTo(2);
            assertThat(authorized.authorization().accountResetEpoch()).isEqualTo(2);
            assertThat(authorized.authorization().policyRevision()).isOne();
        });
        UUID newShort = windowPointer(a, "FIVE_HOUR");
        assertThat(newShort).isNotEqualTo(aShort);
        assertThat(windowSettled(newShort)).isEqualByComparingTo("0");
        assertThat(windowReserved(newShort)).isEqualByComparingTo("0.001000");
        var view = own.get(a);
        assertThat(view.fiveHour().quotaWindowState()).isEqualTo(QuotaWindowState.ACTIVE);
        assertThat(view.fiveHour().settledCost()).isEqualByComparingTo("0");
        assertThat(view.fiveHour().remainingCost()).isEqualByComparingTo("4.999000");
    }

    @Test
    void consumptionExpiryStatusAndRoleChangesDoNotStaleSelection() {
        UUID account = createAccount("STUDENT", "NONE", "ENABLED");
        consume(account, 2000);
        assertThat(accountEpoch(account)).isOne();
        jdbc.update("""
                UPDATE public.account SET account_status = 'DISABLED', revision = revision + 1, updated_at = now()
                WHERE id = ?
                """, account);
        ResetResult afterDisable = administration.reset(ADMIN, "status-reset",
                selectedReset(1, 1, "停用不阻断", new SelectedAccount(account, 1L)));
        assertThat(afterDisable.accountResetEpochs()).containsEntry(account, 2L);
        assertThat(jdbc.queryForObject("SELECT account_status FROM public.account WHERE id = ?",
                String.class, account)).isEqualTo("DISABLED");

        jdbc.update("""
                UPDATE public.account SET role = 'TEACHER', teacher_qualification_status = 'APPROVED',
                    account_status = 'ENABLED', revision = revision + 1, updated_at = now()
                WHERE id = ?
                """, account);
        assertThat(accountEpoch(account)).isEqualTo(2);
        consume(account, 1000);
        assertThat(accountEpoch(account)).isEqualTo(2);
        ResetResult afterRole = administration.reset(ADMIN, "role-reset",
                selectedReset(1, 1, "角色切换不阻断", new SelectedAccount(account, 2L)));
        assertThat(afterRole.accountResetEpochs()).containsEntry(account, 3L);
        assertThat(jdbc.queryForObject("SELECT role FROM public.account WHERE id = ?", String.class, account))
                .isEqualTo("TEACHER");

        consume(account, 1000);
        assertThat(accountEpoch(account)).isEqualTo(3);
        jdbc.update("""
                UPDATE public.account_llm_quota_window w
                SET window_start = now() - interval '168 hours' - interval '1 second',
                    window_end = now() - interval '1 second'
                FROM public.account_llm_quota_state s
                WHERE w.window_id = s.seven_day_window_id AND s.account_id = ?
                """, account);
        jdbc.update("""
                UPDATE public.account_llm_quota_window w
                SET window_start = now() - interval '5 hours' - interval '1 second',
                    window_end = now() - interval '1 second'
                FROM public.account_llm_quota_state s
                WHERE w.window_id = s.five_hour_window_id AND s.account_id = ?
                """, account);
        assertThat(own.get(account).sevenDay().quotaWindowState()).isEqualTo(QuotaWindowState.UNSTARTED);
        assertThat(own.get(account).fiveHour().quotaWindowState()).isEqualTo(QuotaWindowState.UNSTARTED);
        assertThat(accountEpoch(account)).isEqualTo(3);
        ResetResult afterExpiry = administration.reset(ADMIN, "expiry-reset",
                selectedReset(1, 1, "窗口到期不阻断", new SelectedAccount(account, 3L)));
        assertThat(afterExpiry.accountResetEpochs()).containsEntry(account, 4L);
        assertThat(windowPointer(account, "SEVEN_DAY")).isNull();
        assertThat(windowPointer(account, "FIVE_HOUR")).isNull();
    }

    @Test
    void selectedResetSupportsHundredAccountsAndRejectsDeletedOrInapplicableAccounts() {
        List<SelectedAccount> hundred = new ArrayList<>();
        for (int index = 1; index <= 100; index++) {
            UUID id = new UUID(0x00002000L, index);
            createAccount(id, "STUDENT", "NONE", "ENABLED");
            hundred.add(new SelectedAccount(id, 1L));
        }
        ResetResult receipt = administration.reset(ADMIN, "hundred",
                selectedReset(1, 1, "百人批量", hundred.toArray(SelectedAccount[]::new)));
        assertThat(receipt.affectedAccounts()).isEqualTo(100);
        assertThat(receipt.accountResetEpochs()).hasSize(100);
        assertThat(count("SELECT count(*) FROM public.account_llm_quota_reset_event WHERE batch_id = ?",
                receipt.resetId())).isEqualTo(100);
        assertThat(accountEpoch(hundred.getFirst().accountId())).isEqualTo(2);
        assertThat(accountEpoch(hundred.getLast().accountId())).isEqualTo(2);

        UUID active = createAccount("STUDENT", "NONE", "ENABLED");
        UUID ghost = UUID.fromString("90000000-0000-4000-8000-000000000099");
        assertFailure(() -> administration.reset(ADMIN, "ghost",
                selectedReset(1, 1, "含已删除", new SelectedAccount(active, 1L), new SelectedAccount(ghost, 1L))),
                409, "ACCOUNT_SELECTION_STALE");
        assertThat(stateCount(active)).isZero();
        assertThat(accountEpoch(active)).isOne();
        assertFailure(() -> administration.reset(ADMIN, "admin-select",
                selectedReset(1, 1, "管理员不适用", new SelectedAccount(ADMIN, 1L))),
                409, "ACCOUNT_SELECTION_STALE");
        assertThat(stateCount(ADMIN)).isZero();
        assertThat(count("SELECT count(*) FROM public.account_llm_quota_command WHERE idempotency_key IN "
                + "('ghost', 'admin-select')")).isZero();
    }

    @Test
    void dualConnectionSameKeyReplayResetsOnlyOnce() throws Exception {
        UUID a = createAccount("STUDENT", "NONE", "ENABLED");
        UUID b = createAccount("TEACHER", "APPROVED", "ENABLED");
        var request = selectedReset(1, 1, "并发同键", new SelectedAccount(a, 1L), new SelectedAccount(b, 1L));
        List<Outcome> outcomes = runConcurrently(2,
                () -> administration.reset(ADMIN, "same-concurrent", request),
                () -> administration.reset(ADMIN, "same-concurrent", request));
        assertThat(outcomes).allSatisfy(outcome -> {
            assertThat(outcome.status()).isEqualTo(200);
            assertThat(outcome.code()).isNull();
        });
        assertThat(outcomes.get(0).receipt()).isEqualTo(outcomes.get(1).receipt());
        var receipt = outcomes.getFirst().receipt();
        assertThat(receipt.accountResetEpochs()).containsEntry(a, 2L).containsEntry(b, 2L);
        assertThat(accountEpoch(a)).isEqualTo(2);
        assertThat(accountEpoch(b)).isEqualTo(2);
        assertThat(stateRowVersion(a)).isEqualTo(2);
        assertThat(stateRowVersion(b)).isEqualTo(2);
        assertThat(count("SELECT count(*) FROM public.account_llm_quota_reset_event WHERE reset_scope = 'SELECTED'"))
                .isEqualTo(2);
        assertThat(count("""
                SELECT count(DISTINCT batch_id) FROM public.account_llm_quota_reset_event WHERE reset_scope = 'SELECTED'
                """)).isOne();
        assertThat(count("SELECT count(*) FROM public.account_llm_quota_command WHERE idempotency_key = 'same-concurrent'"))
                .isOne();
    }

    @Test
    void dualConnectionOverlappingBatchesWholeBatchRollbackWithoutDeadlock() throws Exception {
        UUID a = createAccount("STUDENT", "NONE", "ENABLED");
        UUID b = createAccount("TEACHER", "APPROVED", "ENABLED");
        UUID c = createAccount("STUDENT", "NONE", "ENABLED");
        consume(a, 1000);
        consume(c, 1000);
        long rowVersionA = stateRowVersion(a);
        long rowVersionC = stateRowVersion(c);
        UUID shortA = windowPointer(a, "FIVE_HOUR");
        UUID shortC = windowPointer(c, "FIVE_HOUR");
        var first = selectedReset(1, 1, "批次一", new SelectedAccount(a, 1L), new SelectedAccount(b, 1L));
        var second = selectedReset(1, 1, "批次二", new SelectedAccount(b, 1L), new SelectedAccount(c, 1L));
        List<Outcome> outcomes = runConcurrently(2,
                () -> administration.reset(ADMIN, "batch-one", first),
                () -> administration.reset(ADMIN, "batch-two", second));
        assertThat(outcomes).filteredOn(outcome -> outcome.status() == 200).hasSize(1);
        assertThat(outcomes).filteredOn(outcome -> outcome.status() == 409).singleElement()
                .satisfies(outcome -> assertThat(outcome.code()).isEqualTo("ACCOUNT_SELECTION_STALE"));
        Outcome winner = outcomes.stream().filter(outcome -> outcome.status() == 200).findFirst().orElseThrow();
        assertThat(accountEpoch(b)).isEqualTo(2);
        assertThat(count("SELECT count(*) FROM public.account_llm_quota_reset_event WHERE reset_scope = 'SELECTED'"))
                .isEqualTo(2);
        assertThat(count("""
                SELECT count(DISTINCT batch_id) FROM public.account_llm_quota_reset_event WHERE reset_scope = 'SELECTED'
                """)).isOne();
        if (winner.receipt().accountResetEpochs().containsKey(a)) {
            assertThat(accountEpoch(a)).isEqualTo(2);
            assertThat(accountEpoch(c)).isOne();
            assertThat(stateRowVersion(c)).isEqualTo(rowVersionC);
            assertThat(windowPointer(c, "FIVE_HOUR")).isEqualTo(shortC);
            assertThat(windowSettled(shortC)).isEqualByComparingTo("0.001000");
            assertThat(count("SELECT count(*) FROM public.account_llm_quota_command WHERE idempotency_key = 'batch-two'"))
                    .isZero();
        } else {
            assertThat(accountEpoch(c)).isEqualTo(2);
            assertThat(accountEpoch(a)).isOne();
            assertThat(stateRowVersion(a)).isEqualTo(rowVersionA);
            assertThat(windowPointer(a, "FIVE_HOUR")).isEqualTo(shortA);
            assertThat(windowSettled(shortA)).isEqualByComparingTo("0.001000");
            assertThat(count("SELECT count(*) FROM public.account_llm_quota_command WHERE idempotency_key = 'batch-one'"))
                    .isZero();
        }
    }

    @Test
    void dualConnectionLockedConflictRollsBackEarlierAccountAndKeepsNewConsumption() throws Exception {
        UUID a = createAccount(ACCOUNT_A, "STUDENT", "NONE", "ENABLED");
        UUID b = createAccount(ACCOUNT_B, "TEACHER", "APPROVED", "ENABLED");
        consume(a, 1000);
        consume(b, 1000);
        long rowVersionA = stateRowVersion(a);
        UUID weekA = windowPointer(a, "SEVEN_DAY");
        UUID shortA = windowPointer(a, "FIVE_HOUR");
        Timestamp lastUsedA = jdbc.queryForObject(
                "SELECT last_used_at FROM public.account_llm_quota_state WHERE account_id = ?", Timestamp.class, a);
        var staleSelection = selectedReset(1, 1, "并发旧选择",
                new SelectedAccount(a, 1L), new SelectedAccount(b, 1L));
        var transaction = new TransactionTemplate(transactions);
        ExecutorService pool = Executors.newSingleThreadExecutor();
        AtomicReference<Future<Outcome>> competing = new AtomicReference<>();
        ResetResult winner;
        try (pool) {
            winner = transaction.execute(status -> {
                jdbc.queryForObject(
                        "SELECT account_id FROM public.account_llm_quota_state WHERE account_id = ? FOR UPDATE",
                        UUID.class, b);
                competing.set(pool.submit(() -> outcome(() -> administration.reset(ADMIN, "a-key", staleSelection))));
                awaitNotGrantedLock();
                ResetResult result = administration.reset(ADMIN, "b-key",
                        selectedReset(1, 1, "先重置B", new SelectedAccount(b, 1L)));
                assertThat(result.accountResetEpochs()).containsEntry(b, 2L);
                return result;
            });
            assertThat(winner).isNotNull();
            Outcome loser = competing.get().get(15, TimeUnit.SECONDS);
            assertThat(loser.status()).isEqualTo(409);
            assertThat(loser.code()).isEqualTo("ACCOUNT_SELECTION_STALE");
        }
        assertThat(accountEpoch(a)).isOne();
        assertThat(stateRowVersion(a)).isEqualTo(rowVersionA);
        assertThat(windowPointer(a, "SEVEN_DAY")).isEqualTo(weekA);
        assertThat(windowPointer(a, "FIVE_HOUR")).isEqualTo(shortA);
        assertThat(jdbc.queryForObject(
                "SELECT last_used_at FROM public.account_llm_quota_state WHERE account_id = ?",
                Timestamp.class, a)).isEqualTo(lastUsedA);
        assertThat(windowSettled(shortA)).isEqualByComparingTo("0.001000");
        assertThat(count("SELECT count(*) FROM public.account_llm_quota_reset_event WHERE account_id = ?", a))
                .isZero();
        assertThat(count("""
                SELECT count(*) FROM public.account_llm_quota_reset_event
                WHERE account_id = ? AND batch_id = ? AND reason = '先重置B'
                """, b, winner.resetId())).isOne();
        assertThat(accountEpoch(b)).isEqualTo(2);
        assertThat(windowPointer(b, "FIVE_HOUR")).isNull();
        assertThat(count("SELECT count(*) FROM public.account_llm_quota_command WHERE idempotency_key = 'a-key'"))
                .isZero();
        assertThat(count("SELECT count(*) FROM public.account_llm_quota_command WHERE idempotency_key = 'b-key'"))
                .isOne();
    }

    private static void awaitNotGrantedLock() {
        long deadline = System.nanoTime() + TimeUnit.SECONDS.toNanos(5);
        try (var connection = source.getConnection();
                var statement = connection.prepareStatement("SELECT count(*) FROM pg_locks WHERE NOT granted")) {
            while (System.nanoTime() < deadline) {
                try (var rows = statement.executeQuery()) {
                    rows.next();
                    if (rows.getInt(1) > 0) {
                        return;
                    }
                }
                Thread.sleep(25);
            }
        } catch (Exception failure) {
            throw new IllegalStateException("Cannot observe the competing lock", failure);
        }
        throw new AssertionError("The competing reset did not block on the locked quota state");
    }

    @SafeVarargs
    private List<Outcome> runConcurrently(int threads, ThrowingSupplier<ResetResult>... actions) throws Exception {
        if (actions.length != threads) {
            throw new IllegalArgumentException("Each concurrent action needs its own thread");
        }
        try (ExecutorService pool = Executors.newFixedThreadPool(threads)) {
            var gate = new CyclicBarrier(threads);
            List<Future<Outcome>> futures = new ArrayList<>();
            for (ThrowingSupplier<ResetResult> action : actions) {
                futures.add(pool.submit(() -> {
                    gate.await(5, TimeUnit.SECONDS);
                    return outcome(action);
                }));
            }
            List<Outcome> outcomes = new ArrayList<>();
            for (Future<Outcome> future : futures) {
                outcomes.add(future.get(15, TimeUnit.SECONDS));
            }
            return outcomes;
        }
    }

    private static Outcome outcome(ThrowingSupplier<ResetResult> action) {
        try {
            return new Outcome(action.get(), null, 200);
        } catch (AccountLifecycleFailure failure) {
            return new Outcome(null, failure.code(), failure.statusCode());
        } catch (RuntimeException failure) {
            throw failure;
        } catch (Exception failure) {
            throw new IllegalStateException(failure);
        }
    }

    private void consume(UUID account, long tokens) {
        UUID attempt = UUID.randomUUID();
        assertThat(quotas.authorize(request(attempt, account, tokens))).isInstanceOf(ModelBudgetPort.Authorized.class);
        BigDecimal cost = BigDecimal.valueOf(tokens, 6);
        assertThat(quotas.settle(new ModelBudgetPort.Settlement(attempt, cost,
                new ModelBudgetPort.Usage(tokens, null, tokens, null, null, null),
                ModelBudgetPort.SettlementState.ACTUAL)).reservationStatus()).isEqualTo("SETTLED");
    }

    private static ModelBudgetPort.AuthorizationRequest request(UUID attempt, UUID account, long tokens) {
        Instant now = Instant.now();
        return new ModelBudgetPort.AuthorizationRequest(attempt, ModelBudgetPort.Actor.account(account),
                "dashscope", "embedding-model", ModelUsagePort.Operation.EMBEDDING,
                ModelUsagePort.Purpose.SEARCH_QUERY, "price-v1", tokens, null, null, "permit-" + attempt,
                now.plus(Duration.ofSeconds(30)), now.plus(Duration.ofSeconds(15)));
    }

    private static Reset selectedReset(long policyRevision, long globalEpoch, String reason,
            SelectedAccount... accounts) {
        return new Reset("SELECTED", List.of(accounts), policyRevision, globalEpoch, reason);
    }

    private static void assertFailure(Runnable action, int status, String code) {
        assertThatThrownBy(action::run).isInstanceOfSatisfying(AccountLifecycleFailure.class, failure -> {
            assertThat(failure.statusCode()).isEqualTo(status);
            assertThat(failure.code()).isEqualTo(code);
        });
    }

    private static void assertPolicyEquivalent(Policy actual, Policy expected) {
        assertThat(actual).isNotNull();
        assertThat(actual.revision()).isEqualTo(expected.revision());
        assertThat(actual.sevenDayCostLimit()).isEqualByComparingTo(expected.sevenDayCostLimit());
        assertThat(actual.fiveHourCostLimit()).isEqualByComparingTo(expected.fiveHourCostLimit());
        assertThat(actual.costUnit()).isEqualTo(expected.costUnit());
        assertThat(actual.pricingVersion()).isEqualTo(expected.pricingVersion());
        assertThat(actual.globalResetEpoch()).isEqualTo(expected.globalResetEpoch());
        assertThat(actual.updatedAt()).isEqualTo(expected.updatedAt());
        assertThat(actual.updatedBy()).isEqualTo(expected.updatedBy());
        assertThat(actual.source()).isEqualTo(expected.source());
    }

    private static void assertChangeResultEquivalent(ChangeResult actual, ChangeResult expected) {
        assertThat(actual).isNotNull();
        assertPolicyEquivalent(actual.policy(), expected.policy());
        assertThat(actual.globalResetEpoch()).isEqualTo(expected.globalResetEpoch());
        assertThat(actual.effectiveAt()).isEqualTo(expected.effectiveAt());
    }

    private UUID createAccount(String role, String qualification, String status) {
        UUID id = UUID.randomUUID();
        accounts.add(id);
        insertAccount(id, role, qualification, status, "额度测试");
        return id;
    }

    private UUID createAccount(UUID id, String role, String qualification, String status) {
        accounts.add(id);
        insertAccount(id, role, qualification, status, "额度测试");
        return id;
    }

    private static void insertAccount(UUID id, String role, String qualification, String status, String name) {
        jdbc.update("""
                INSERT INTO public.account
                (id, email_normalized, display_name, password_hash, email_verified_at, role,
                 teacher_qualification_status, account_status, credential_version, revision, created_at, updated_at)
                VALUES (?, ?, ?, 'synthetic-hash', now(), ?, ?, ?, 1, 1, now(), now())
                """, id, "quota-it-" + id + "@example.test", name, role, qualification, status);
    }

    private long accountEpoch(UUID account) {
        Long value = jdbc.queryForObject("""
                SELECT coalesce((SELECT account_reset_epoch FROM public.account_llm_quota_state WHERE account_id = ?), 1)
                """, Long.class, account);
        return value == null ? 1L : value;
    }

    private int stateCount(UUID account) {
        return count("SELECT count(*) FROM public.account_llm_quota_state WHERE account_id = ?", account);
    }

    private long stateRowVersion(UUID account) {
        Long value = jdbc.queryForObject(
                "SELECT row_version FROM public.account_llm_quota_state WHERE account_id = ?", Long.class, account);
        return value == null ? 0L : value;
    }

    private UUID windowPointer(UUID account, String type) {
        String column = "SEVEN_DAY".equals(type) ? "seven_day_window_id" : "five_hour_window_id";
        return jdbc.queryForObject(
                "SELECT " + column + " FROM public.account_llm_quota_state WHERE account_id = ?",
                UUID.class, account);
    }

    private BigDecimal windowSettled(UUID windowId) {
        return jdbc.queryForObject(
                "SELECT settled_cost FROM public.account_llm_quota_window WHERE window_id = ?",
                BigDecimal.class, windowId);
    }

    private BigDecimal windowReserved(UUID windowId) {
        return jdbc.queryForObject(
                "SELECT reserved_cost FROM public.account_llm_quota_window WHERE window_id = ?",
                BigDecimal.class, windowId);
    }

    private int count(String sql, Object... args) {
        Integer value = jdbc.queryForObject(sql, Integer.class, args);
        return value == null ? 0 : value;
    }

    private static void truncateQuota() {
        jdbc.execute("""
                TRUNCATE public.account_llm_quota_usage, public.account_llm_budget_reservation,
                         public.account_llm_quota_state, public.account_llm_quota_window,
                         public.account_llm_quota_reset_event, public.llm_quota_policy_change,
                         public.account_llm_quota_command, public.llm_quota_policy CASCADE
                """);
    }

    @FunctionalInterface
    interface ThrowingSupplier<T> {
        T get() throws Exception;
    }

    record Outcome(ResetResult receipt, String code, int status) { }

    @Configuration(proxyBeanMethods = false)
    @EnableTransactionManagement
    static class QuotaConfig {
        @Bean
        JdbcTemplate jdbcTemplate(DataSource dataSource) {
            return new JdbcTemplate(dataSource);
        }

        @Bean
        PlatformTransactionManager transactionManager(DataSource dataSource) {
            return new DataSourceTransactionManager(dataSource);
        }

        @Bean
        AccountQuotaService accountQuotaService(JdbcTemplate jdbc, PlatformTransactionManager transactions) {
            return new AccountQuotaService(jdbc, transactions,
                    request -> ModelCosting.INPUT_ONLY, "price-v1", Clock.systemUTC());
        }

        @Bean
        OwnAccountQuota ownAccountQuota(JdbcTemplate jdbc) {
            return new OwnAccountQuota(jdbc);
        }
    }
}
