package io.github.iy88.project2.account;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import io.github.iy88.project2.account.admin.AccountAdministration;
import io.github.iy88.project2.account.kernel.AccountLifecycleFailure;
import io.github.iy88.project2.account.kernel.AccountLifecycleViews.PageQuery;
import io.github.iy88.project2.account.kernel.AccountLifecycleViews.QuotaState;
import io.github.iy88.project2.account.kernel.AccountLifecycleViews.QuotaSummary;
import io.github.iy88.project2.account.quota.AccountQuotaService;
import io.github.iy88.project2.account.quota.AdminQuotaDetail;
import io.github.iy88.project2.account.quota.AdminQuotaViews.Detail;
import io.github.iy88.project2.account.quota.AdminQuotaViews.PolicyChange;
import io.github.iy88.project2.account.quota.AdminQuotaViews.Reset;
import io.github.iy88.project2.account.quota.AdminQuotaViews.ResetResult;
import io.github.iy88.project2.account.quota.AdminQuotaViews.SelectedAccount;
import io.github.iy88.project2.account.quota.OwnAccountQuota;
import io.github.iy88.project2.account.quota.QuotaAdministration;
import io.github.iy88.project2.account.quota.QuotaPolicySettings;
import io.github.iy88.project2.contracts.course.ModelBudgetPort;
import io.github.iy88.project2.contracts.course.ModelUsagePort;

import java.math.BigDecimal;
import java.time.Instant;
import java.util.List;
import java.util.UUID;
import java.util.concurrent.CyclicBarrier;
import java.util.concurrent.Executors;
import java.util.concurrent.TimeUnit;
import java.util.stream.Stream;

import org.springframework.context.ApplicationContext;
import org.springframework.jdbc.core.JdbcTemplate;

final class QuotaAdministrationChecks {
    private QuotaAdministrationChecks() {}

    static void verify(ApplicationContext context, UUID student, UUID teacher, UUID disabled, UUID admin) throws Exception {
        var management = context.getBean(QuotaAdministration.class);
        var details = context.getBean(AdminQuotaDetail.class);
        var service = context.getBean(AccountQuotaService.class);
        var accounts = context.getBean(AccountAdministration.class);
        var jdbc = context.getBean(JdbcTemplate.class);
        fails(management::policy, "DEPENDENCY_UNAVAILABLE");
        service.bootstrapPolicy(new QuotaPolicySettings(BigDecimal.ONE, new BigDecimal("0.002"), "plan1"));
        var bootstrap = management.policy();
        assertThat(bootstrap.source()).isEqualTo("BOOTSTRAP_ENV");
        assertThat(bootstrap.updatedBy()).isNull();
        assertThat(bootstrap.revision()).isOne();
        assertThat(bootstrap.globalResetEpoch()).isOne();
        assertThat(bootstrap.costUnit()).isEqualTo("CREDIT");
        assertThat(details.get(admin).quotaMode()).isEqualTo("ADMIN_EXEMPT");
        assertThat(details.get(disabled).fiveHour().windowStartedAt()).isNull();
        fails(() -> details.get(UUID.randomUUID()), "ACCOUNT_NOT_FOUND");
        var page = new PageQuery(1, 5, "fiveHourUsed", true);
        fails(() -> accounts.search("x", null, null, null, page), "INPUT_INVALID");
        assertThat(accounts.search(null, null, null, null, QuotaState.UNSTARTED, false, page).total()).isEqualTo(3);
        assertThat(count(jdbc, "SELECT count(*) FROM public.account_llm_quota_state")).isZero();
        assertThat(count(jdbc, "SELECT count(*) FROM public.account_llm_quota_window")).isZero();
        var initial = details.get(student);
        var initialSummary = accounts.get(student).quotaSummary();
        assertSameBaseline(initialSummary, initial);
        assertThat(initialSummary.accountResetEpoch()).isEqualTo(1L);
        assertThat(initial.policyRevision()).isOne();
        assertThat(initial.globalResetEpoch()).isOne();
        assertThat(initial.accountResetEpoch()).isOne();
        assertThat(initial.sevenDay().limit()).isEqualByComparingTo("1");
        assertThat(initial.sevenDay().remainingCost()).isEqualByComparingTo("1");
        assertThat(initial.sevenDay().quotaWindowState()).isEqualTo("UNSTARTED");
        assertThat(initial.fiveHour().limit()).isEqualByComparingTo("0.002");
        assertThat(initial.fiveHour().remainingCost()).isEqualByComparingTo("0.002");
        assertThat(initial.fiveHour().quotaWindowState()).isEqualTo("UNSTARTED");
        assertThat(initial.lastConsumedAt()).isNull();
        assertNoUsage(initial);
        var adminSummary = accounts.get(admin).quotaSummary();
        assertThat(adminSummary.quotaState()).isEqualTo(QuotaState.EXEMPT);
        assertThat(adminSummary.policyRevision()).isEqualTo(1L);
        assertThat(adminSummary.globalResetEpoch()).isEqualTo(1L);
        assertThat(adminSummary.accountResetEpoch()).isEqualTo(1L);
        assertThat(count(jdbc, "SELECT count(*) FROM public.account_llm_quota_state")).isZero();
        assertThat(count(jdbc, "SELECT count(*) FROM public.account_llm_quota_window")).isZero();
        var sorted = accounts.search(null, null, null, null, new PageQuery(1, 20, "fiveHourUsed", true));
        var orderedIds = sorted.items().stream().map(item -> item.accountId().toString()).toList();
        assertThat(orderedIds).isSorted();
        var firstPage = accounts.search(null, null, null, null, new PageQuery(1, 2, "fiveHourUsed", true));
        var secondPage = accounts.search(null, null, null, null, new PageQuery(2, 2, "fiveHourUsed", true));
        assertThat(Stream.concat(firstPage.items().stream(), secondPage.items().stream())
                .map(item -> item.accountId().toString()).toList()).containsExactlyElementsOf(orderedIds);
        var quota = new OwnAccountQuota(jdbc);
        var mode = ModelBudgetPort.BudgetMode.STUDENT_OR_TEACHER;
        assertThat(quota.precheck(student, mode).outcome()).isEqualTo(OwnAccountQuota.PrecheckOutcome.ALLOW);
        assertThat(quota.precheck(disabled, mode).outcome()).isEqualTo(OwnAccountQuota.PrecheckOutcome.UNAVAILABLE);
        assertThat(initial.rowVersion()).isZero();
        assertNoUsage(initial);
        assertThat(accounts.search("%_", null, null, null, page).total()).isZero();
        assertThat(accounts.search("STUDENT@", null, null, null, page).total()).isPositive();
        assertThat(count(jdbc, """
                SELECT count(*) FROM pg_indexes WHERE schemaname = 'public' AND tablename = 'account'
                AND indexdef LIKE '%gin_trgm_ops%'
                """)).isEqualTo(2);
        verifyProgress(service, details, accounts, student);
        assertThat(quota.precheck(student, mode).outcome()).isEqualTo(OwnAccountQuota.PrecheckOutcome.EXHAUSTED);
        assertThat(quota.precheck(student, mode).retryAfterSeconds()).isPositive();
        assertThat(accounts.get(student).quotaSummary().quotaState()).isEqualTo(QuotaState.DEBT);
        var recent = accounts.search(null, null, null, null, new PageQuery(1, 5, "lastActivityAt", true));
        assertThat(recent.items().getFirst().accountId()).isEqualTo(student);
        assertThat(recent.items().getFirst().quotaSummary().lastConsumedAt())
                .isNotNull().isEqualTo(details.get(student).lastConsumedAt());
        assertThat(accounts.search(null, null, null, null, QuotaState.DEBT, true, page).items())
                .singleElement().satisfies(account -> assertThat(account.accountId()).isEqualTo(student));
        assertThat(accounts.search(null, null, null, null, page).items().getFirst().accountId()).isEqualTo(student);
        verifySelected(management, details, accounts, jdbc, admin, disabled, student);
        assertThat(accounts.get(student).quotaSummary().lastConsumedAt()).isNull();
        verifyPolicy(management, details, accounts, service, teacher, admin);
    }

    private static void assertSameBaseline(QuotaSummary summary, Detail detail) {
        assertThat(summary).isNotNull();
        assertThat(summary.policyRevision()).isEqualTo(detail.policyRevision());
        assertThat(summary.globalResetEpoch()).isEqualTo(detail.globalResetEpoch());
        assertThat(summary.accountResetEpoch()).isEqualTo(detail.accountResetEpoch());
        assertThat(summary.lastConsumedAt()).isEqualTo(detail.lastConsumedAt());
        assertThat(summary.sevenDay().limit()).isEqualByComparingTo(detail.sevenDay().limit());
        assertThat(summary.sevenDay().settledCost()).isEqualByComparingTo(detail.sevenDay().settledCost());
        assertThat(summary.sevenDay().reservedCost()).isEqualByComparingTo(detail.sevenDay().reservedCost());
        assertThat(summary.sevenDay().remainingCost()).isEqualByComparingTo(detail.sevenDay().remainingCost());
        assertThat(summary.sevenDay().windowStartedAt()).isEqualTo(detail.sevenDay().windowStartedAt());
        assertThat(summary.sevenDay().windowEndsAt()).isEqualTo(detail.sevenDay().windowEndsAt());
        assertThat(summary.sevenDay().quotaWindowState()).isEqualTo(detail.sevenDay().quotaWindowState());
        assertThat(summary.fiveHour().limit()).isEqualByComparingTo(detail.fiveHour().limit());
        assertThat(summary.fiveHour().settledCost()).isEqualByComparingTo(detail.fiveHour().settledCost());
        assertThat(summary.fiveHour().reservedCost()).isEqualByComparingTo(detail.fiveHour().reservedCost());
        assertThat(summary.fiveHour().remainingCost()).isEqualByComparingTo(detail.fiveHour().remainingCost());
        assertThat(summary.fiveHour().windowStartedAt()).isEqualTo(detail.fiveHour().windowStartedAt());
        assertThat(summary.fiveHour().windowEndsAt()).isEqualTo(detail.fiveHour().windowEndsAt());
        assertThat(summary.fiveHour().quotaWindowState()).isEqualTo(detail.fiveHour().quotaWindowState());
    }

    private static void assertNoUsage(Detail detail) {
        assertThat(detail.rawUsage().attempts()).isZero();
        assertThat(detail.rawUsage().unknownUsageAttempts()).isZero();
        assertThat(detail.rawUsage().inputTokens()).isNull();
        assertThat(detail.rawUsage().totalTokens()).isNull();
        assertThat(detail.usageByStage()).isEmpty();
        assertThat(detail.usageByModel()).isEmpty();
    }

    private static void verifyProgress(AccountQuotaService service, AdminQuotaDetail details,
            AccountAdministration accounts, UUID student) {
        UUID attempt = authorize(service, student);
        assertThat(details.get(student).fiveHour().reservedCost()).isEqualByComparingTo("0.003");
        service.updateInFlightUsage(attempt, 2, usage(1000));
        service.updateInFlightUsage(attempt, 2, usage(3500));
        service.updateInFlightUsage(attempt, 1, usage(6000));
        service.updateInFlightUsage(attempt, 3, usage(500));
        assertThat(details.get(student).fiveHour().remainingCost()).isEqualByComparingTo("0.001");
        var unknown = authorize(service, student);
        service.settle(new ModelBudgetPort.Settlement(unknown, null, ModelBudgetPort.Usage.EMPTY,
                ModelBudgetPort.SettlementState.UNKNOWN));
        var unmeasured = details.get(student);
        assertThat(unmeasured.lastConsumedAt()).isNull();
        assertThat(unmeasured.rawUsage().attempts()).isOne();
        assertThat(unmeasured.rawUsage().unknownUsageAttempts()).isOne();
        assertThat(unmeasured.rawUsage().inputTokens()).isNull();
        settle(service, attempt);
        service.updateInFlightUsage(attempt, 3, usage(9999));
        var detail = details.get(student);
        assertThat(detail.debtCost()).isEqualByComparingTo("0.003");
        assertThat(detail.sevenDay().reservedCost()).isZero();
        assertThat(detail.rawUsage().attempts()).isEqualTo(2);
        assertThat(detail.rawUsage().unknownUsageAttempts()).isOne();
        assertThat(detail.rawUsage().inputTokens()).isEqualTo(5000);
        assertThat(detail.rawUsage().totalTokens()).isNull();
        assertThat(detail.rawUsage().imageInputs()).isZero();
        assertThat(detail.usageByModel()).singleElement().satisfies(model -> {
            assertThat(model.pricingVersion()).isEqualTo("plan1");
            assertThat(model.rawUsage().embeddingTokens()).isEqualTo(5000);
        });
        assertThat(detail.usageByStage()).singleElement().satisfies(stage -> assertThat(stage.attempts()).isEqualTo(2));
        var summary = accounts.get(student).quotaSummary();
        assertSameBaseline(summary, detail);
        assertThat(detail.accountResetEpoch()).isOne();
        assertThat(summary.accountResetEpoch()).isOne();
    }

    private static void verifySelected(QuotaAdministration management, AdminQuotaDetail details,
            AccountAdministration accounts, JdbcTemplate jdbc, UUID admin, UUID disabled, UUID student)
            throws Exception {
        var unknown = new UUID(-1, -1);
        var invalid = new Reset("SELECTED",
                List.of(new SelectedAccount(student, 1L), new SelectedAccount(unknown, 1L)), 1L, 1L,
                "invalid");
        fails(() -> management.reset(admin, "bad", invalid), "ACCOUNT_SELECTION_STALE");
        assertThat(details.get(student).debtCost()).isEqualByComparingTo("0.003");
        assertThat(count(jdbc, "SELECT count(*) FROM public.account_llm_quota_command WHERE idempotency_key = ?",
                "bad")).isZero();
        var selected = new Reset("SELECTED",
                List.of(new SelectedAccount(disabled, 1L), new SelectedAccount(student, 1L)), 1L, 1L,
                "reset both");
        ResetResult result;
        try (var executor = Executors.newFixedThreadPool(2)) {
            var gate = new CyclicBarrier(2);
            var first = executor.submit(() -> {
                gate.await(5, TimeUnit.SECONDS);
                return management.reset(admin, "same", selected);
            });
            var second = executor.submit(() -> {
                gate.await(5, TimeUnit.SECONDS);
                return management.reset(admin, "same", selected);
            });
            result = first.get(10, TimeUnit.SECONDS);
            assertThat(second.get(10, TimeUnit.SECONDS)).isEqualTo(result);
            assertThat(result.scope()).isEqualTo("SELECTED");
            assertThat(result.affectedAccounts()).isEqualTo(2);
            assertThat(result.globalResetEpoch()).isOne();
            assertThat(result.effectiveAt()).isNotBlank();
            assertThat(result.accountResetEpochs()).containsEntry(student, 2L).containsEntry(disabled, 2L);
            var recent = details.get(student).recentResets().getFirst();
            assertThat(recent.resetId()).isEqualTo(result.resetId());
            assertThat(recent.scope()).isEqualTo("SELECTED");
            assertThat(recent.actorId()).isEqualTo(admin);
            assertThat(recent.reason()).isEqualTo("reset both");
        }
        var reordered = new Reset("SELECTED",
                List.of(new SelectedAccount(student, 1L), new SelectedAccount(disabled, 1L)), 1L, 1L,
                "reset both");
        assertThat(management.reset(admin, "same", reordered)).isEqualTo(result);
        assertThat(details.get(student).accountResetEpoch()).isEqualTo(2);
        assertThat(count(jdbc, """
                SELECT count(*) FROM public.account_llm_quota_reset_event WHERE reset_scope = 'SELECTED'
                """)).isEqualTo(2);
        var afterReset = details.get(student);
        assertThat(afterReset.accountResetEpoch()).isEqualTo(2);
        assertThat(afterReset.debtCost()).isZero();
        assertNoUsage(afterReset);
        assertSameBaseline(accounts.get(student).quotaSummary(), afterReset);
        assertThat(details.get(disabled).accountResetEpoch()).isEqualTo(2);
        fails(() -> management.reset(admin, "same", invalid), "IDEMPOTENCY_CONFLICT");
        fails(() -> management.reset(admin, "stale-after-refresh",
                new Reset("SELECTED",
                        List.of(new SelectedAccount(student, 1L), new SelectedAccount(disabled, 1L)),
                        1L, 1L, "old baseline")), "ACCOUNT_SELECTION_STALE");
        assertThat(details.get(student).accountResetEpoch()).isEqualTo(2);
        assertThat(details.get(disabled).accountResetEpoch()).isEqualTo(2);
    }

    private static void verifyPolicy(QuotaAdministration management, AdminQuotaDetail details,
            AccountAdministration accounts, AccountQuotaService service, UUID teacher, UUID admin) {
        var attempt = authorize(service, teacher);
        var input = new PolicyChange(new BigDecimal("3.000002"), BigDecimal.ONE, "plan2", 1L, "change");
        var updated = management.change(admin, "same", input);
        assertThat(updated.policy().revision()).isEqualTo(2);
        assertThat(updated.policy().globalResetEpoch()).isEqualTo(2);
        assertThat(updated.globalResetEpoch()).isEqualTo(2);
        assertThat(updated.effectiveAt()).isEqualTo(updated.policy().updatedAt());
        assertThat(updated.policy().costUnit()).isEqualTo("CREDIT");
        assertThat(updated.policy().source()).isEqualTo("ADMIN");
        assertThat(updated.policy().updatedBy()).isNotNull();
        assertThat(updated.policy().updatedBy().accountId()).isEqualTo(admin);
        assertThat(updated.policy().updatedBy().displayName()).isEqualTo("示例管理员");
        assertThat(management.policy()).isEqualTo(updated.policy());
        fails(() -> management.change(admin, "stale", input), "QUOTA_POLICY_REVISION_CONFLICT");
        settle(service, attempt);
        var teacherDetail = details.get(teacher);
        assertThat(teacherDetail.lastConsumedAt()).isNull();
        assertThat(teacherDetail.sevenDay().windowStartedAt()).isNull();
        assertThat(teacherDetail.sevenDay().remainingCost()).isEqualByComparingTo("3.000002");
        assertThat(teacherDetail.policyRevision()).isEqualTo(2);
        assertThat(teacherDetail.globalResetEpoch()).isEqualTo(2);
        assertThat(teacherDetail.accountResetEpoch()).isOne();
        assertNoUsage(teacherDetail);
        assertSameBaseline(accounts.get(teacher).quotaSummary(), teacherDetail);
        assertThat(teacherDetail.recentResets()).anySatisfy(reset -> {
            assertThat(reset.scope()).isEqualTo("POLICY");
            assertThat(reset.reason()).isEqualTo("change");
            assertThat(reset.actorId()).isEqualTo(admin);
        });
        var unconfirmed = new Reset("ALL", null, 2L, null, "all", null);
        fails(() -> management.reset(admin, "all", unconfirmed), "QUOTA_RESET_CONFIRMATION_REQUIRED");
        fails(() -> management.reset(admin, "all-reason",
                new Reset("ALL", null, 2L, null, " ", "RESET_ALL_USERS")), "QUOTA_RESET_CONFIRMATION_REQUIRED");
        fails(() -> management.reset(admin, "all-baseline",
                new Reset("ALL", List.of(new SelectedAccount(teacher, 1L)), 2L, 3L, "all",
                        "RESET_ALL_USERS")), "INPUT_INVALID");
        var all = new Reset("ALL", null, 2L, null, "all", "RESET_ALL_USERS");
        var reset = management.reset(admin, "all", all);
        assertThat(reset.scope()).isEqualTo("ALL");
        assertThat(reset.affectedAccounts()).isNull();
        assertThat(reset.globalResetEpoch()).isEqualTo(3);
        assertThat(reset.accountResetEpochs()).isNull();
        assertThat(reset.effectiveAt()).isNotBlank();
        assertNoUsage(details.get(teacher));
        var afterAll = details.get(teacher);
        assertThat(afterAll.policyRevision()).isEqualTo(2);
        assertThat(afterAll.globalResetEpoch()).isEqualTo(3);
        assertThat(afterAll.accountResetEpoch()).isOne();
        assertThat(afterAll.recentResets()).anySatisfy(value -> assertThat(value.scope()).isEqualTo("ALL"));
        assertThat(management.reset(admin, "all", all)).isEqualTo(reset);
        assertThat(management.policy().globalResetEpoch()).isEqualTo(3);
        assertThat(management.change(admin, "same", input)).isEqualTo(updated);
        assertThat(management.policy().revision()).isEqualTo(2);
        assertThat(management.policy().globalResetEpoch()).isEqualTo(3);
        fails(() -> management.reset(admin, "all-old-revision",
                new Reset("ALL", null, 1L, null, "old", "RESET_ALL_USERS")), "QUOTA_POLICY_REVISION_CONFLICT");
        assertThat(management.policy().globalResetEpoch()).isEqualTo(3);
    }

    private static void fails(Runnable action, String code) {
        assertThatThrownBy(action::run).isInstanceOfSatisfying(AccountLifecycleFailure.class,
                failure -> assertThat(failure.code()).isEqualTo(code));
    }

    private static UUID authorize(AccountQuotaService service, UUID account) {
        UUID id = UUID.randomUUID();
        var request = new ModelBudgetPort.AuthorizationRequest(id, ModelBudgetPort.Actor.account(account),
                "provider", "model", ModelUsagePort.Operation.EMBEDDING, ModelUsagePort.Purpose.SEARCH_QUERY,
                "plan1", 3000, null, null, "permit-" + id, Instant.now().plusSeconds(60), Instant.now().plusSeconds(30));
        assertThat(service.authorize(request)).isInstanceOf(ModelBudgetPort.Authorized.class);
        return id;
    }

    private static ModelBudgetPort.Usage usage(long tokens) {
        return new ModelBudgetPort.Usage(tokens, null, null, 0L, null, null);
    }

    private static void settle(AccountQuotaService service, UUID attempt) {
        service.settle(new ModelBudgetPort.Settlement(attempt, new BigDecimal("0.005"), usage(5000),
                ModelBudgetPort.SettlementState.ACTUAL));
    }

    private static int count(JdbcTemplate jdbc, String sql, Object... args) {
        Integer value = jdbc.queryForObject(sql, Integer.class, args);
        return value == null ? 0 : value;
    }
}
