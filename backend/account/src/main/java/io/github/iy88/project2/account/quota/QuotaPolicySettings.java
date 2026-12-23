package io.github.iy88.project2.account.quota;

import java.math.BigDecimal;

public record QuotaPolicySettings(BigDecimal sevenDayCostLimit, BigDecimal fiveHourCostLimit,
        String pricingVersion) {
    public static final String CREDIT_UNIT = "CREDIT";

    public QuotaPolicySettings {
        var limits = new QuotaLimits(sevenDayCostLimit, fiveHourCostLimit);
        sevenDayCostLimit = limits.sevenDayCostLimit();
        fiveHourCostLimit = limits.fiveHourCostLimit();
        if (pricingVersion == null || pricingVersion.isBlank()) {
            throw new IllegalArgumentException("pricingVersion must not be blank");
        }
        pricingVersion = pricingVersion.trim();
    }
}
