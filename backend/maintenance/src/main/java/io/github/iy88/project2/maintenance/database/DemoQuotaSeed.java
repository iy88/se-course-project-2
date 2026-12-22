package io.github.iy88.project2.maintenance.database;

import java.math.BigDecimal;
import java.math.RoundingMode;
import java.time.Duration;
import java.time.Instant;
import java.time.temporal.ChronoUnit;
import java.util.List;
import java.util.UUID;

/** Sets up the demo quota policy and settled account windows within the seed transaction. */
final class DemoQuotaSeed {
    private DemoQuotaSeed() { }

    static void seed(DemoContext ctx) {
        ensureQuotaPolicy(ctx);
        seedQuota(ctx, "student", "0.10", "0.05");
        seedQuota(ctx, "field5", "0.40", "1.00");
        seedQuota(ctx, "field0", "0.20", "0.35");
    }

    private static void seedQuota(DemoContext ctx, String accountKey, String weeklyFraction, String fiveHourFraction) {
        UUID accountId = ctx.account(accountKey).id();
        Integer existingState = ctx.jdbc.queryForObject(
                "SELECT count(*) FROM public.account_llm_quota_state WHERE account_id = ?",
                Integer.class, accountId);
        if (existingState != null && existingState > 0) {
            return;
        }
        List<QuotaPolicyRow> policies = ctx.jdbc.query("""
                SELECT config_revision, global_reset_epoch, seven_day_cost_limit, five_hour_cost_limit
                FROM public.llm_quota_policy WHERE singleton
                """, (rs, rowNum) -> new QuotaPolicyRow(rs.getLong(1), rs.getLong(2),
                rs.getBigDecimal(3), rs.getBigDecimal(4)));
        long revision;
        long globalEpoch;
        BigDecimal weeklyLimit;
        BigDecimal fiveHourLimit;
        if (!policies.isEmpty()) {
            QuotaPolicyRow policy = policies.getFirst();
            revision = policy.configRevision();
            globalEpoch = policy.globalResetEpoch();
            weeklyLimit = policy.sevenDayCostLimit();
            fiveHourLimit = policy.fiveHourCostLimit();
        } else {
            revision = 1;
            globalEpoch = 1;
            weeklyLimit = new BigDecimal("150.000000000000");
            fiveHourLimit = new BigDecimal("30.000000000000");
        }
        BigDecimal weeklyTarget = usedFraction(weeklyLimit, weeklyFraction);
        BigDecimal fiveHourSettled = usedFraction(fiveHourLimit, fiveHourFraction);
        if (policies.isEmpty() && "student".equals(accountKey)) {
            weeklyTarget = new BigDecimal("0.000001000000");
            fiveHourSettled = weeklyTarget;
        } else if (!"field5".equals(accountKey)) {
            fiveHourSettled = fiveHourSettled.min(weeklyTarget);
        }
        // The short window's entire usage also belongs to the current seven-day window.
        BigDecimal weeklySettled = weeklyTarget.max(fiveHourSettled);
        Instant shortStart = ctx.now.truncatedTo(ChronoUnit.SECONDS).minus(Duration.ofMinutes(1));
        Instant weekStart = shortStart.minus(Duration.ofHours(6));
        Instant weekEnd = weekStart.plus(Duration.ofHours(168));
        Instant shortEnd = shortStart.plus(Duration.ofHours(5));
        UUID weekWindow = ctx.id("qa-quota-window:" + accountKey + ":seven-day");
        UUID shortWindow = ctx.id("qa-quota-window:" + accountKey + ":five-hour");
        insertQuotaWindow(ctx, weekWindow, accountId, revision, globalEpoch, "SEVEN_DAY", weekStart,
                weekEnd, weeklyLimit, weeklySettled);
        insertQuotaWindow(ctx, shortWindow, accountId, revision, globalEpoch, "FIVE_HOUR", shortStart,
                shortEnd, fiveHourLimit, fiveHourSettled);
        ctx.insert("""
                INSERT INTO public.account_llm_quota_state (
                    account_id, policy_revision, global_reset_epoch, account_reset_epoch,
                    seven_day_window_id, five_hour_window_id, row_version
                ) VALUES (?, ?, ?, 1, ?, ?, 1)
                """, accountId, revision, globalEpoch, weekWindow, shortWindow);
    }

    private static void ensureQuotaPolicy(DemoContext ctx) {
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

    private static BigDecimal usedFraction(BigDecimal limit, String fraction) {
        BigDecimal used = limit.multiply(new BigDecimal(fraction)).setScale(12, RoundingMode.DOWN);
        return used.signum() > 0 ? used : new BigDecimal("0.000000000001");
    }

    private static void insertQuotaWindow(DemoContext ctx, UUID windowId, UUID accountId, long revision,
            long globalEpoch, String type, Instant start, Instant end, BigDecimal limit, BigDecimal settled) {
        ctx.insert("""
                INSERT INTO public.account_llm_quota_window (
                    window_id, account_id, policy_revision, global_reset_epoch, account_reset_epoch,
                    window_type, window_start, window_end, cost_limit, reserved_cost, settled_cost, created_at
                ) VALUES (?, ?, ?, ?, 1, ?, ?, ?, ?, 0, ?, ?)
                """, windowId, accountId, revision, globalEpoch, type, DemoContext.ts(start),
                DemoContext.ts(end), limit, settled, DemoContext.ts(start));
    }

    private record QuotaPolicyRow(long configRevision, long globalResetEpoch, BigDecimal sevenDayCostLimit,
            BigDecimal fiveHourCostLimit) { }
}
