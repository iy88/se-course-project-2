package io.github.iy88.project2.account.quota;

import io.github.iy88.project2.account.kernel.AccountLifecycleViews.AdminWindow;

import java.math.BigDecimal;
import java.time.Instant;
import java.util.List;
import java.util.Map;
import java.util.UUID;

public final class AdminQuotaViews {
    private AdminQuotaViews() {}

    public record Editor(UUID accountId, String displayName) {}

    public record Policy(long revision, BigDecimal sevenDayCostLimit, BigDecimal fiveHourCostLimit,
            String costUnit, String pricingVersion, long globalResetEpoch, String updatedAt,
            Editor updatedBy, String source) {}

    public record PolicyChange(BigDecimal sevenDayCostLimit, BigDecimal fiveHourCostLimit,
            String pricingVersion, Long expectedRevision, String reason) {}

    public record ChangeResult(Policy policy, long globalResetEpoch, String effectiveAt) {}

    public record Reset(String scope, List<UUID> accountIds, Long expectedPolicyRevision,
            String reason, String confirmation) {}

    public record ResetResult(UUID resetId, String scope, Integer affectedAccounts, long globalResetEpoch,
            Map<UUID, Long> accountResetEpochs, String effectiveAt) {}

    public record RecentReset(UUID resetId, String scope, UUID actorId, String reason, Instant effectiveAt) {}

    public record RawUsage(Long inputTokens, Long outputTokens, Long totalTokens, Long imageInputs,
            Long embeddingTokens, Long rerankQueries, Long rerankDocuments, Long attempts, Long unknownUsageAttempts) {}

    public record StageUsage(String stage, long attempts, BigDecimal settledCost, RawUsage rawUsage) {}

    public record ModelUsage(String modelId, String pricingVersion, long attempts, BigDecimal settledCost,
            RawUsage rawUsage) {}

    public record Detail(UUID accountId, String quotaMode, long policyRevision, long globalResetEpoch,
            long accountResetEpoch, long rowVersion, AdminWindow sevenDay, AdminWindow fiveHour, RawUsage rawUsage,
            List<StageUsage> usageByStage, List<ModelUsage> usageByModel, BigDecimal debtCost,
            Instant lastConsumedAt, List<RecentReset> recentResets) {}
}
