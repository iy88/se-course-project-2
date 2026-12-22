package io.github.iy88.project2.account.quota;

import io.github.iy88.project2.account.kernel.AccountLifecycleFailure;
import io.github.iy88.project2.account.quota.AccountQuotaViews.QuotaWindowState;
import io.github.iy88.project2.account.quota.AccountQuotaViews.SelfView;
import io.github.iy88.project2.account.quota.AccountQuotaViews.Window;

import io.github.iy88.project2.contracts.course.ModelBudgetPort.BudgetMode;

import java.math.BigDecimal;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.time.Duration;
import java.time.Instant;
import java.util.List;
import java.util.Objects;
import java.util.UUID;

import org.springframework.dao.DataAccessException;
import org.springframework.jdbc.core.JdbcTemplate;

/**
 * Read-only projection of the current account's own LLM quota windows. The snapshot is one
 * PostgreSQL statement, so policy, state generation and both windows share one MVCC snapshot and
 * plain SELECTs never take row locks that could delay model authorization or settlement.
 */
public class OwnAccountQuota {
    private static final BigDecimal ZERO = new BigDecimal("0.000000");
    private static final String QUOTA_MODE = "STUDENT_OR_TEACHER";
    private static final String SNAPSHOT_SELECT = """
            SELECT a.id AS account_id, a.role AS account_role, a.account_status,
                   p.config_revision AS policy_revision,
                   p.global_reset_epoch AS policy_global_reset_epoch,
                   p.seven_day_cost_limit, p.five_hour_cost_limit, p.cost_unit,
                   s.account_id AS state_account_id,
                   s.policy_revision AS state_policy_revision,
                   s.global_reset_epoch AS state_global_reset_epoch,
                   s.account_reset_epoch AS state_account_reset_epoch,
                   w7.window_id AS weekly_window_id,
                   w7.policy_revision AS weekly_policy_revision,
                   w7.global_reset_epoch AS weekly_global_reset_epoch,
                   w7.account_reset_epoch AS weekly_account_reset_epoch,
                   w7.window_type AS weekly_window_type,
                   w7.window_start AS weekly_window_start,
                   w7.window_end AS weekly_window_end,
                   w7.reserved_cost AS weekly_reserved_cost,
                   w7.settled_cost AS weekly_settled_cost,
                   w5.window_id AS five_hour_window_id,
                   w5.policy_revision AS five_hour_policy_revision,
                   w5.global_reset_epoch AS five_hour_global_reset_epoch,
                   w5.account_reset_epoch AS five_hour_account_reset_epoch,
                   w5.window_type AS five_hour_window_type,
                   w5.window_start AS five_hour_window_start,
                   w5.window_end AS five_hour_window_end,
                   w5.reserved_cost AS five_hour_reserved_cost,
                   w5.settled_cost AS five_hour_settled_cost,
                   statement_timestamp() AS observed_at
            FROM public.account a
            LEFT JOIN public.llm_quota_policy p ON p.singleton
            LEFT JOIN public.account_llm_quota_state s ON s.account_id = a.id
            LEFT JOIN public.account_llm_quota_window w7 ON w7.window_id = s.seven_day_window_id AND w7.account_id = a.id
            LEFT JOIN public.account_llm_quota_window w5 ON w5.window_id = s.five_hour_window_id AND w5.account_id = a.id
            WHERE a.id = ?
            """;

    private final JdbcTemplate jdbc;

    public OwnAccountQuota(JdbcTemplate jdbc) {
        this.jdbc = Objects.requireNonNull(jdbc);
    }

    public SelfView get(UUID accountId) {
        Objects.requireNonNull(accountId);
        List<Snapshot> snapshots = jdbc.query(SNAPSHOT_SELECT, OwnAccountQuota::map, accountId);
        if (snapshots.isEmpty()) {
            throw new AccountLifecycleFailure(404, "ACCOUNT_NOT_FOUND", "Account not found.");
        }
        Snapshot snapshot = snapshots.getFirst();
        return project(snapshot, snapshot.observedAt());
    }

    public enum PrecheckOutcome {
        ALLOW, EXHAUSTED, UNAVAILABLE
    }

    public record Precheck(PrecheckOutcome outcome, Long retryAfterSeconds) {}

    public Precheck precheck(UUID actorId, BudgetMode mode) {
        var unavailable = new Precheck(PrecheckOutcome.UNAVAILABLE, null);
        var allow = new Precheck(PrecheckOutcome.ALLOW, null);
        if (actorId == null) {
            return mode == BudgetMode.SYSTEM_EXEMPT ? allow : unavailable;
        }
        try {
            var snapshots = jdbc.query(SNAPSHOT_SELECT, OwnAccountQuota::map, actorId);
            if (snapshots.isEmpty()) {
                return unavailable;
            }
            Snapshot snapshot = snapshots.getFirst();
            if (mode == BudgetMode.ADMIN_EXEMPT && "ADMIN".equals(snapshot.account().role())
                    && "ENABLED".equals(snapshot.account().accountStatus())) {
                return allow;
            }
            if (mode != BudgetMode.STUDENT_OR_TEACHER) {
                return unavailable;
            }
            SelfView view = project(snapshot, snapshot.observedAt());
            Instant end = List.of(view.sevenDay(), view.fiveHour()).stream()
                    .filter(window -> window.quotaWindowState() == QuotaWindowState.EXHAUSTED)
                    .map(Window::windowEndsAt).max(Instant::compareTo).orElse(null);
            if (end == null) {
                return allow;
            }
            long millis = Duration.between(snapshot.observedAt(), end).toMillis();
            return new Precheck(PrecheckOutcome.EXHAUSTED, Math.max(1L, (millis + 999L) / 1000L));
        } catch (DataAccessException | AccountLifecycleFailure unavailableAccount) {
            return unavailable;
        }
    }

    static SelfView project(Snapshot snapshot, Instant observedAt) {
        AccountRow account = snapshot.account();
        if (account == null) {
            throw new AccountLifecycleFailure(404, "ACCOUNT_NOT_FOUND", "Account not found.");
        }
        if (!"ENABLED".equals(account.accountStatus())) {
            throw new AccountLifecycleFailure(401, "AUTHENTICATION_REQUIRED", "Sign in to continue.");
        }
        if (!"STUDENT".equals(account.role()) && !"TEACHER".equals(account.role())) {
            throw new AccountLifecycleFailure(403, "FORBIDDEN", "Permission denied.");
        }
        PolicyRow policy = snapshot.policy();
        if (policy == null) {
            throw new AccountLifecycleFailure(503, "DEPENDENCY_UNAVAILABLE", "Please try again later.");
        }
        StateRow state = snapshot.state();
        boolean currentGeneration = state != null
                && state.policyRevision() == policy.configRevision()
                && state.globalResetEpoch() == policy.globalResetEpoch();
        Window sevenDay = window(policy.sevenDayCostLimit(), state, currentGeneration,
                snapshot.sevenDay(), "SEVEN_DAY", policy, observedAt);
        Window fiveHour = window(policy.fiveHourCostLimit(), state, currentGeneration,
                snapshot.fiveHour(), "FIVE_HOUR", policy, observedAt);
        return new SelfView(snapshot.accountId(), QUOTA_MODE, policy.costUnit(), sevenDay, fiveHour);
    }

    private static Window window(BigDecimal limit, StateRow state, boolean currentGeneration,
            WindowRow window, String expectedType, PolicyRow policy, Instant observedAt) {
        if (!currentGeneration || window == null
                || !expectedType.equals(window.type())
                || window.policyRevision() != policy.configRevision()
                || window.globalResetEpoch() != policy.globalResetEpoch()
                || window.accountResetEpoch() != state.accountResetEpoch()
                || observedAt.isBefore(window.start()) || !observedAt.isBefore(window.end())) {
            return new Window(limit, ZERO, limit, null, null, QuotaWindowState.UNSTARTED);
        }
        BigDecimal reserved = window.reservedCost();
        BigDecimal settled = window.settledCost();
        BigDecimal remaining = limit.subtract(settled).subtract(reserved).max(ZERO);
        QuotaWindowState quotaWindowState = settled.compareTo(limit) >= 0
                ? QuotaWindowState.EXHAUSTED : QuotaWindowState.ACTIVE;
        return new Window(limit, settled, remaining, window.start(), window.end(), quotaWindowState);
    }

    private static Snapshot map(ResultSet rs, int rowNum) throws SQLException {
        UUID accountId = rs.getObject("account_id", UUID.class);
        AccountRow account = new AccountRow(rs.getString("account_role"), rs.getString("account_status"));
        PolicyRow policy = rs.getObject("policy_revision") == null ? null : new PolicyRow(
                rs.getLong("policy_revision"), rs.getLong("policy_global_reset_epoch"),
                rs.getBigDecimal("seven_day_cost_limit"), rs.getBigDecimal("five_hour_cost_limit"),
                rs.getString("cost_unit"));
        StateRow state = rs.getObject("state_account_id") == null ? null : new StateRow(
                rs.getLong("state_policy_revision"), rs.getLong("state_global_reset_epoch"),
                rs.getLong("state_account_reset_epoch"));
        WindowRow sevenDay = mapWindow(rs, "weekly_");
        WindowRow fiveHour = mapWindow(rs, "five_hour_");
        Instant observedAt = rs.getTimestamp("observed_at").toInstant();
        return new Snapshot(accountId, account, policy, state, sevenDay, fiveHour, observedAt);
    }

    private static WindowRow mapWindow(ResultSet rs, String prefix) throws SQLException {
        if (rs.getObject(prefix + "window_id") == null) {
            return null;
        }
        return new WindowRow(rs.getLong(prefix + "policy_revision"),
                rs.getLong(prefix + "global_reset_epoch"), rs.getLong(prefix + "account_reset_epoch"),
                rs.getString(prefix + "window_type"),
                rs.getTimestamp(prefix + "window_start").toInstant(),
                rs.getTimestamp(prefix + "window_end").toInstant(),
                rs.getBigDecimal(prefix + "reserved_cost"), rs.getBigDecimal(prefix + "settled_cost"));
    }

    record Snapshot(UUID accountId, AccountRow account, PolicyRow policy, StateRow state, WindowRow sevenDay,
            WindowRow fiveHour, Instant observedAt) { }

    record AccountRow(String role, String accountStatus) { }

    record PolicyRow(long configRevision, long globalResetEpoch, BigDecimal sevenDayCostLimit,
            BigDecimal fiveHourCostLimit, String costUnit) { }

    record StateRow(long policyRevision, long globalResetEpoch, long accountResetEpoch) { }

    record WindowRow(long policyRevision, long globalResetEpoch, long accountResetEpoch, String type,
            Instant start, Instant end, BigDecimal reservedCost, BigDecimal settledCost) { }
}
