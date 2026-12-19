package io.github.iy88.project2.account.quota;

import io.github.iy88.project2.contracts.course.ModelCosting;
import java.math.BigDecimal;

public record QuotaPolicySettings(BigDecimal sevenDayCostLimit, BigDecimal fiveHourCostLimit,
        String pricingVersion) {
    public static final String CREDIT_UNIT = "CREDIT";

    public QuotaPolicySettings {
        sevenDayCostLimit = ModelCosting.requirePositiveCost(sevenDayCostLimit, "sevenDayCostLimit");
        fiveHourCostLimit = ModelCosting.requirePositiveCost(fiveHourCostLimit, "fiveHourCostLimit");
        if (pricingVersion == null || pricingVersion.isBlank()) {
            throw new IllegalArgumentException("pricingVersion must not be blank");
        }
        pricingVersion = pricingVersion.trim();
    }
}
