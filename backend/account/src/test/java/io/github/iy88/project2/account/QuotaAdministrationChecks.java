package io.github.iy88.project2.account;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import io.github.iy88.project2.account.admin.AccountAdministration;
import io.github.iy88.project2.account.kernel.AccountLifecycleFailure;
import io.github.iy88.project2.account.kernel.AccountLifecycleViews.PageQuery;
import io.github.iy88.project2.account.kernel.AccountLifecycleViews.QuotaState;
import io.github.iy88.project2.account.quota.AccountQuotaService;
import io.github.iy88.project2.account.quota.AdminQuotaDetail;
import io.github.iy88.project2.account.quota.AdminQuotaViews.Detail;
import io.github.iy88.project2.account.quota.AdminQuotaViews.PolicyChange;
import io.github.iy88.project2.account.quota.AdminQuotaViews.Reset;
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

import org.springframework.context.ApplicationContext;
import org.springframework.jdbc.core.JdbcTemplate;

final class QuotaAdministrationChecks {
    private QuotaAdministrationChecks() {}

    static void verify(ApplicationContext context, UUID student, UUID teacher, UUID disabled, UUID admin) throws Exception {
        var management = context.getBean(QuotaAdministration.class);
        var details = context.getBean(AdminQuotaDetail.class);
        var service = context.getBean(AccountQuotaService.class);
        var accounts = context.getBean(AccountAdministration.class);
        fails(management::policy, "DEPENDENCY_UNAVAILABLE");
        service.bootstrapPolicy(new QuotaPolicySettings(BigDecimal.ONE, new BigDecimal("0.002"), "plan1"));
        assertThat(management.policy().source()).isEqualTo("BOOTSTRAP_ENV");
        assertThat(details.get(admin).quotaMode()).isEqualTo("ADMIN_EXEMPT");
        assertThat(details.get(disabled).fiveHour().windowStartedAt()).isNull();
        fails(() -> details.get(UUID.randomUUID()), "ACCOUNT_NOT_FOUND");
        var page = new PageQuery(1, 5, "fiveHourUsed", true);
        fails(() -> accounts.search("x", null, null, null, page), "INPUT_INVALID");
        assertThat(accounts.search(null, null, null, null, QuotaState.UNSTARTED, false, page).total()).isEqualTo(3);
        var quota = new OwnAccountQuota(context.getBean(JdbcTemplate.class));
        var mode = ModelBudgetPort.BudgetMode.STUDENT_OR_TEACHER;
        assertThat(quota.precheck(student, mode).outcome()).isEqualTo(OwnAccountQuota.PrecheckOutcome.ALLOW);
        assertThat(quota.precheck(disabled, mode).outcome()).isEqualTo(OwnAccountQuota.PrecheckOutcome.UNAVAILABLE);
        var initial = details.get(student);
        assertThat(initial.rowVersion()).isZero();
        assertNoUsage(initial);
        assertThat(accounts.search("%_", null, null, null, page).total()).isZero();
        assertThat(accounts.search("STUDENT@", null, null, null, page).total()).isPositive();
        assertThat(context.getBean(JdbcTemplate.class).queryForObject("""
                SELECT count(*) FROM pg_indexes WHERE schemaname = 'public' AND tablename = 'account'
                AND indexdef LIKE '%gin_trgm_ops%'
                """, Integer.class)).isEqualTo(2);
        verifyProgress(service, details, student);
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
        verifySelected(management, details, admin, disabled, student);
        assertThat(accounts.get(student).quotaSummary().lastConsumedAt()).isNull();
        verifyPolicy(management, details, service, teacher, admin);
    }

    private static void assertNoUsage(Detail detail) {
        assertThat(detail.rawUsage().attempts()).isZero();
        assertThat(detail.rawUsage().unknownUsageAttempts()).isZero();
        assertThat(detail.rawUsage().inputTokens()).isNull();
        assertThat(detail.rawUsage().totalTokens()).isNull();
        assertThat(detail.usageByStage()).isEmpty();
        assertThat(detail.usageByModel()).isEmpty();
    }

    private static void verifyProgress(AccountQuotaService service, AdminQuotaDetail details, UUID student) {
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
    }

    private static void verifySelected(QuotaAdministration management, AdminQuotaDetail details, UUID admin,
            UUID disabled, UUID student) throws Exception {
        var invalid = new Reset("SELECTED", List.of(student, new UUID(-1, -1)), 1L, "invalid", null);
        fails(() -> management.reset(admin, "bad", invalid), "ACCOUNT_SELECTION_STALE");
        assertThat(details.get(student).debtCost()).isEqualByComparingTo("0.003");
        var selected = new Reset("SELECTED", List.of(disabled, student), 1L, "reset both", null);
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
            var result = first.get(10, TimeUnit.SECONDS);
            assertThat(second.get(10, TimeUnit.SECONDS)).isEqualTo(result);
            assertThat(result.accountResetEpochs()).containsEntry(student, 2L).containsEntry(disabled, 2L);
            assertThat(details.get(student).recentResets().getFirst().resetId()).isEqualTo(result.resetId());
        }
        var afterReset = details.get(student);
        assertThat(afterReset.debtCost()).isZero();
        assertNoUsage(afterReset);
        assertThat(details.get(disabled).accountResetEpoch()).isEqualTo(2);
        fails(() -> management.reset(admin, "same", invalid), "IDEMPOTENCY_CONFLICT");
    }

    private static void verifyPolicy(QuotaAdministration management, AdminQuotaDetail details,
            AccountQuotaService service, UUID teacher, UUID admin) {
        var attempt = authorize(service, teacher);
        var input = new PolicyChange(new BigDecimal("3.000002"), BigDecimal.ONE, "plan2", 1L, "change");
        var updated = management.change(admin, "same", input);
        assertThat(updated.policy().updatedBy().accountId()).isEqualTo(admin);
        assertThat(updated.globalResetEpoch()).isEqualTo(2);
        fails(() -> management.change(admin, "stale", input), "QUOTA_POLICY_REVISION_CONFLICT");
        settle(service, attempt);
        assertThat(details.get(teacher).lastConsumedAt()).isNull();
        assertThat(details.get(teacher).sevenDay().windowStartedAt()).isNull();
        assertThat(details.get(teacher).sevenDay().remainingCost()).isEqualByComparingTo("3.000002");
        assertNoUsage(details.get(teacher));
        var unconfirmed = new Reset("ALL", null, 2L, "all", null);
        fails(() -> management.reset(admin, "all", unconfirmed), "QUOTA_RESET_CONFIRMATION_REQUIRED");
        var all = new Reset("ALL", null, 2L, "all", "RESET_ALL_USERS");
        var reset = management.reset(admin, "all", all);
        assertThat(reset.globalResetEpoch()).isEqualTo(3);
        assertNoUsage(details.get(teacher));
        assertThat(management.reset(admin, "all", all)).isEqualTo(reset);
        assertThat(management.change(admin, "same", input)).isEqualTo(updated);
        assertThat(management.policy().revision()).isEqualTo(2);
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
}
