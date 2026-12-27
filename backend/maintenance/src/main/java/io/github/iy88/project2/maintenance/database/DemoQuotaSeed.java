package io.github.iy88.project2.maintenance.database;

import java.math.BigDecimal;
import java.math.RoundingMode;
import java.util.List;
import java.util.Properties;

/** Sets up the demo quota policy within the seed transaction. */
final class DemoQuotaSeed {
    private DemoQuotaSeed() { }

    static void ensureQuotaPolicy(DemoContext ctx) {
        var values = ctx.external.values();
        String pricingVersion = required(values, "APP_LLM_QUOTA_PRICING_VERSION");
        BigDecimal sevenDay = quotaLimit(values, "APP_LLM_QUOTA_SEVEN_DAY_LIMIT_CREDIT");
        BigDecimal fiveHour = quotaLimit(values, "APP_LLM_QUOTA_FIVE_HOUR_LIMIT_CREDIT");
        Integer existing = ctx.jdbc.queryForObject("SELECT count(*) FROM public.llm_quota_policy",
                Integer.class);
        if (existing != null && existing > 0) {
            return;
        }
        int inserted = ctx.insert("""
                INSERT INTO public.llm_quota_policy (
                    singleton, seven_day_cost_limit, five_hour_cost_limit, cost_unit, pricing_version,
                    config_revision, global_reset_epoch, updated_by, updated_at
                ) VALUES (true, ?, ?, 'CREDIT', ?, 1, 1, NULL, ?)
                ON CONFLICT (singleton) DO NOTHING
                """, sevenDay, fiveHour, pricingVersion, DemoContext.ts(ctx.now));
        if (inserted == 1) {
            ctx.insert("""
                    INSERT INTO public.llm_quota_policy_change (
                        change_id, change_source, previous_config_revision, new_config_revision,
                        previous_global_reset_epoch, new_global_reset_epoch,
                        previous_seven_day_cost_limit, new_seven_day_cost_limit,
                        previous_five_hour_cost_limit, new_five_hour_cost_limit,
                        previous_pricing_version, new_pricing_version, reason, actor_id, occurred_at
                    ) VALUES (?, 'BOOTSTRAP_ENV', 0, 1, 0, 1, NULL, ?, NULL, ?, NULL, ?,
                        'Initial policy from environment', NULL, ?)
                    """, ctx.id("qa-quota-policy-change:demo"), sevenDay, fiveHour, pricingVersion,
                    DemoContext.ts(ctx.now));
        }
    }

    static void bindPolicy(DemoContext ctx) {
        for (String key : List.of("student", "field0", "field5")) {
            var account = ctx.account(key).id();
            ctx.insert("""
                    UPDATE public.account_llm_quota_window w
                    SET policy_revision = p.config_revision, global_reset_epoch = p.global_reset_epoch,
                        cost_limit = CASE WHEN w.window_type = 'SEVEN_DAY'
                            THEN p.seven_day_cost_limit ELSE p.five_hour_cost_limit END
                    FROM public.llm_quota_policy p WHERE p.singleton AND w.account_id = ?
                    """, account);
            ctx.insert("""
                    UPDATE public.account_llm_quota_state
                    SET policy_revision = p.config_revision, global_reset_epoch = p.global_reset_epoch
                    FROM public.llm_quota_policy p WHERE p.singleton AND account_id = ?
                    """, account);
            ctx.insert("""
                    UPDATE public.account_llm_budget_reservation
                    SET policy_revision = p.config_revision, global_reset_epoch = p.global_reset_epoch
                    FROM public.llm_quota_policy p WHERE p.singleton AND account_id = ?
                    """, account);
        }
    }

    private static String required(Properties values, String key) {
        String raw = values.getProperty(key);
        if (raw == null || raw.isBlank()) {
            throw new IllegalArgumentException(key + " must be configured");
        }
        return raw.trim();
    }

    private static BigDecimal quotaLimit(Properties values, String key) {
        String value = required(values, key);
        BigDecimal parsed;
        try {
            parsed = new BigDecimal(value).setScale(6, RoundingMode.UNNECESSARY);
        } catch (NumberFormatException | ArithmeticException failure) {
            throw new IllegalArgumentException(key + " must be a positive credit value", failure);
        }
        if (parsed.signum() <= 0) {
            throw new IllegalArgumentException(key + " must be a positive credit value");
        }
        return parsed;
    }
}
