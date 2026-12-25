package io.github.iy88.project2.maintenance.database;

import java.math.BigDecimal;
import java.math.RoundingMode;
import java.util.List;

/** Sets up the demo quota policy within the seed transaction. */
final class DemoQuotaSeed {
    private DemoQuotaSeed() { }

    static void ensureQuotaPolicy(DemoContext ctx) {
        var values = ctx.external.values();
        List<String> keys = List.of("APP_LLM_QUOTA_SEVEN_DAY_LIMIT_CREDIT",
                "APP_LLM_QUOTA_FIVE_HOUR_LIMIT_CREDIT", "APP_LLM_QUOTA_PRICING_VERSION");
        if (keys.stream().noneMatch(key -> values.getProperty(key) != null)) {
            return;
        }
        Integer existing = ctx.jdbc.queryForObject("SELECT count(*) FROM public.llm_quota_policy",
                Integer.class);
        if (existing != null && existing > 0) {
            return;
        }
        String pricingVersion = values.getProperty("APP_LLM_QUOTA_PRICING_VERSION");
        if (pricingVersion == null || pricingVersion.isBlank()) {
            throw new IllegalArgumentException("APP_LLM_QUOTA_PRICING_VERSION must be configured");
        }
        pricingVersion = pricingVersion.trim();
        BigDecimal sevenDay = quotaLimit(values.getProperty("APP_LLM_QUOTA_SEVEN_DAY_LIMIT_CREDIT"),
                "APP_LLM_QUOTA_SEVEN_DAY_LIMIT_CREDIT", "150");
        BigDecimal fiveHour = quotaLimit(values.getProperty("APP_LLM_QUOTA_FIVE_HOUR_LIMIT_CREDIT"),
                "APP_LLM_QUOTA_FIVE_HOUR_LIMIT_CREDIT", "30");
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

    private static BigDecimal quotaLimit(String raw, String key, String fallback) {
        String value = raw == null || raw.isBlank() ? fallback : raw.trim();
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
