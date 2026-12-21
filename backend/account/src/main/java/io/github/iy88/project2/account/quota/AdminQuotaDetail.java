package io.github.iy88.project2.account.quota;

import io.github.iy88.project2.account.kernel.AccountLifecycleFailure;
import io.github.iy88.project2.account.quota.AdminQuotaViews.Detail;
import io.github.iy88.project2.account.quota.AdminQuotaViews.ModelUsage;
import io.github.iy88.project2.account.quota.AdminQuotaViews.RawUsage;
import io.github.iy88.project2.account.quota.AdminQuotaViews.RecentReset;
import io.github.iy88.project2.account.quota.AdminQuotaViews.StageUsage;

import java.math.BigDecimal;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.util.List;
import java.util.UUID;

import jakarta.persistence.EntityManager;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Isolation;
import org.springframework.transaction.annotation.Transactional;

@Service
public class AdminQuotaDetail {
    private final EntityManager em;
    private final JdbcTemplate jdbc;

    public AdminQuotaDetail(EntityManager em, JdbcTemplate jdbc) {
        this.em = em;
        this.jdbc = jdbc;
    }

    @Transactional(readOnly = true, isolation = Isolation.REPEATABLE_READ)
    public Detail get(UUID accountId) {
        QuotaSnapshot q = em.find(QuotaSnapshot.class, accountId);
        if (q == null) {
            if (Boolean.TRUE.equals(jdbc.queryForObject("SELECT EXISTS(SELECT 1 FROM public.account WHERE id = ?)",
                    Boolean.class, accountId))) {
                throw AccountLifecycleFailure.unavailable();
            }
            throw new AccountLifecycleFailure(404, "ACCOUNT_NOT_FOUND", "Account not found.");
        }
        var summary = q.summary();
        var week = summary.sevenDay();
        var shortWindow = summary.fiveHour();
        // Both windows record the same attempt. Count one current ledger only.
        var aggregates = jdbc.query("""
                SELECT stage, model_id, pricing_version, sum(cost_points), sum(tokens_in)::bigint,
                       sum(tokens_out)::bigint, sum(total_tokens)::bigint, sum(image_input_tokens)::bigint,
                       sum(embedding_tokens)::bigint, sum(rerank_query_units)::bigint,
                       sum(rerank_document_units)::bigint, coalesce(sum(attempts), 0)::bigint,
                       coalesce(sum(unknown_count), 0)::bigint
                FROM public.account_llm_quota_usage WHERE window_id = ?
                GROUP BY GROUPING SETS ((), (stage), (model_id, pricing_version))
                ORDER BY stage NULLS FIRST, model_id NULLS FIRST, pricing_version
                """, AdminQuotaDetail::aggregate, q.usageWindow());
        var stages = aggregates.stream().filter(row -> row.stage() != null)
                .map(row -> new StageUsage(row.stage(), row.raw().attempts(), row.cost(), row.raw())).toList();
        var models = aggregates.stream().filter(row -> row.model() != null)
                .map(row -> new ModelUsage(row.model(), row.version(), row.raw().attempts(), row.cost(), row.raw()))
                .toList();
        return new Detail(accountId, summary.quotaMode(), q.configRevision, q.globalResetEpoch,
                q.accountResetEpoch, q.rowVersion, week, shortWindow, aggregates.getFirst().raw(), stages, models,
                week.debt().max(shortWindow.debt()), summary.lastConsumedAt(), history(accountId));
    }

    private List<RecentReset> history(UUID accountId) {
        return jdbc.query("""
                SELECT coalesce(batch_id, reset_id), reset_scope, actor_id, reason, occurred_at
                FROM public.account_llm_quota_reset_event WHERE account_id IS NULL OR account_id = ?
                ORDER BY occurred_at DESC, reset_id LIMIT 10
                """, (row, index) -> new RecentReset(row.getObject(1, UUID.class), row.getString(2),
                row.getObject(3, UUID.class), row.getString(4), row.getTimestamp(5).toInstant()), accountId);
    }

    private static Aggregate aggregate(ResultSet row, int index) throws SQLException {
        return new Aggregate(row.getString(1), row.getString(2), row.getString(3), row.getBigDecimal(4),
                new RawUsage(row.getObject(5, Long.class), row.getObject(6, Long.class), row.getObject(7, Long.class),
                        row.getObject(8, Long.class), row.getObject(9, Long.class), row.getObject(10, Long.class),
                        row.getObject(11, Long.class), row.getLong(12), row.getLong(13)));
    }

    private record Aggregate(String stage, String model, String version, BigDecimal cost, RawUsage raw) {}
}
