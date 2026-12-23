package io.github.iy88.project2.account.quota;

import io.github.iy88.project2.contracts.course.ModelBudgetPort.WindowType;
import io.github.iy88.project2.contracts.course.ModelCosting;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.sql.Timestamp;
import java.time.Instant;
import java.util.UUID;

final class AccountQuotaRows {
    static final String POLICY_SELECT = """
            SELECT p.seven_day_cost_limit, p.five_hour_cost_limit, p.cost_unit, p.pricing_version,
                   p.config_revision, p.global_reset_epoch, p.updated_by, p.updated_at
            FROM public.llm_quota_policy p
            WHERE p.singleton
            """;
    static final String STATE_SELECT = """
            SELECT account_id, policy_revision, global_reset_epoch, account_reset_epoch,
                   seven_day_window_id, five_hour_window_id, last_used_at, row_version
            FROM public.account_llm_quota_state WHERE account_id = ?
            """;
    static final String WINDOW_SELECT = """
            SELECT window_id, account_id, policy_revision, global_reset_epoch, account_reset_epoch,
                   window_type, window_start, window_end, cost_limit, reserved_cost, settled_cost
            FROM public.account_llm_quota_window
            """;
    static final String RESERVATION_SELECT = """
            SELECT attempt_id, reservation_id, account_id, policy_revision, global_reset_epoch,
                   account_reset_epoch, pricing_version, seven_day_window_id, five_hour_window_id,
                   budget_mode, provider, model_id, operation, stage, estimated_cost, reserved_cost,
                   settled_cost, released_cost, reservation_status, authorized_at, send_before,
                   provider_request_id, usage_state, settled_at, released_at,
                   input_credit_rate, output_credit_rate, cache_hit_credit_rate, progress_seq,
                   progress_input, progress_output, progress_total, progress_image,
                   progress_queries, progress_documents, progress_cache_hit
            FROM public.account_llm_budget_reservation
            """;

    private AccountQuotaRows() {}

    static QuotaPolicy mapPolicy(ResultSet rs, String pricingVersion) throws SQLException {
        return new QuotaPolicy(rs.getBigDecimal("seven_day_cost_limit"), rs.getBigDecimal("five_hour_cost_limit"),
                rs.getString("cost_unit"), pricingVersion == null ? rs.getString("pricing_version") : pricingVersion,
                rs.getLong("config_revision"),
                rs.getLong("global_reset_epoch"), rs.getObject("updated_by", UUID.class),
                instant(rs, "updated_at"));
    }

    static AccountQuotaService.StateRow mapState(ResultSet rs, int rowNum) throws SQLException {
        return new AccountQuotaService.StateRow(rs.getObject("account_id", UUID.class), rs.getLong("policy_revision"),
                rs.getLong("global_reset_epoch"), rs.getLong("account_reset_epoch"),
                rs.getObject("seven_day_window_id", UUID.class),
                rs.getObject("five_hour_window_id", UUID.class), instant(rs, "last_used_at"),
                rs.getLong("row_version"));
    }

    static AccountQuotaService.WindowRow mapWindow(ResultSet rs, int rowNum) throws SQLException {
        return new AccountQuotaService.WindowRow(rs.getObject("window_id", UUID.class),
                rs.getObject("account_id", UUID.class), rs.getLong("policy_revision"),
                rs.getLong("global_reset_epoch"), rs.getLong("account_reset_epoch"),
                WindowType.valueOf(rs.getString("window_type")),
                instant(rs, "window_start"), instant(rs, "window_end"), rs.getBigDecimal("cost_limit"),
                rs.getBigDecimal("reserved_cost"), rs.getBigDecimal("settled_cost"));
    }

    static AccountQuotaService.ReservationRow mapReservation(ResultSet rs, int rowNum) throws SQLException {
        return new AccountQuotaService.ReservationRow(rs.getObject("attempt_id", UUID.class),
                rs.getObject("reservation_id", UUID.class), rs.getObject("account_id", UUID.class),
                rs.getLong("policy_revision"), rs.getLong("global_reset_epoch"),
                rs.getLong("account_reset_epoch"), rs.getString("pricing_version"),
                rs.getObject("seven_day_window_id", UUID.class),
                rs.getObject("five_hour_window_id", UUID.class), rs.getString("budget_mode"),
                rs.getString("provider"), rs.getString("model_id"), rs.getString("operation"),
                rs.getString("stage"), rs.getBigDecimal("estimated_cost"), rs.getBigDecimal("reserved_cost"),
                rs.getBigDecimal("settled_cost"), rs.getBigDecimal("released_cost"),
                rs.getString("reservation_status"), instant(rs, "authorized_at"), instant(rs, "send_before"),
                rs.getString("provider_request_id"), rs.getString("usage_state"), instant(rs, "settled_at"),
                instant(rs, "released_at"), new ModelCosting.Rates(rs.getBigDecimal("input_credit_rate"),
                        rs.getBigDecimal("output_credit_rate"), rs.getBigDecimal("cache_hit_credit_rate")),
                QuotaProgress.read(rs));
    }

    private static Instant instant(ResultSet rs, String column) throws SQLException {
        Timestamp value = rs.getTimestamp(column);
        return value == null ? null : value.toInstant();
    }
}
