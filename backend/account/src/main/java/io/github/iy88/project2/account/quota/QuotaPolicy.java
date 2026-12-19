package io.github.iy88.project2.account.quota;

import java.math.BigDecimal;
import java.time.Instant;
import java.util.UUID;

public record QuotaPolicy(BigDecimal sevenDayCostLimit, BigDecimal fiveHourCostLimit, String costUnit,
        String pricingVersion, long configRevision, long globalResetEpoch, UUID updatedBy,
        Instant updatedAt) { }
