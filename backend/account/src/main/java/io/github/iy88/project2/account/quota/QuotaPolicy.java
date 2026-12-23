package io.github.iy88.project2.account.quota;

import io.github.iy88.project2.contracts.course.ModelCosting;
import java.math.BigDecimal;
import java.time.Instant;
import java.util.UUID;

public record QuotaPolicy(BigDecimal sevenDayCostLimit, BigDecimal fiveHourCostLimit, String costUnit,
        String pricingVersion, long configRevision, long globalResetEpoch, UUID updatedBy,
        Instant updatedAt) {
    public QuotaPolicy {
        sevenDayCostLimit = sevenDayCostLimit.setScale(ModelCosting.COST_SCALE);
        fiveHourCostLimit = fiveHourCostLimit.setScale(ModelCosting.COST_SCALE);
    }
}
