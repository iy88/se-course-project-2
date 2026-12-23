package io.github.iy88.project2.account.quota;

import io.github.iy88.project2.contracts.course.ModelCosting;
import java.math.BigDecimal;

public record QuotaLimits(BigDecimal sevenDayCostLimit, BigDecimal fiveHourCostLimit) {
    public QuotaLimits {
        sevenDayCostLimit = ModelCosting.requirePositiveCost(sevenDayCostLimit, "sevenDayCostLimit");
        fiveHourCostLimit = ModelCosting.requirePositiveCost(fiveHourCostLimit, "fiveHourCostLimit");
    }
}
