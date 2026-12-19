package io.github.iy88.project2.account.quota;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import java.math.BigDecimal;
import org.junit.jupiter.api.Test;

class QuotaPolicySettingsTest {
    @Test
    void normalizesCreditLimitsToExactSixDecimalScaleAndUsesCreditUnit() {
        var settings = new QuotaPolicySettings(new BigDecimal("0.03"), new BigDecimal("0.005"), " price-v1 ");

        assertThat(settings.sevenDayCostLimit()).isEqualByComparingTo("0.030000").hasScaleOf(6);
        assertThat(settings.fiveHourCostLimit()).isEqualByComparingTo("0.005000").hasScaleOf(6);
        assertThat(settings.pricingVersion()).isEqualTo("price-v1");
        assertThat(QuotaPolicySettings.CREDIT_UNIT).isEqualTo("CREDIT");
    }

    @Test
    void rejectsBlankPricingVersionAndInvalidCreditLimits() {
        assertThatThrownBy(() -> new QuotaPolicySettings(BigDecimal.ONE, BigDecimal.ONE, "  "))
                .isInstanceOf(IllegalArgumentException.class);
        assertThatThrownBy(() -> new QuotaPolicySettings(BigDecimal.ZERO, BigDecimal.ONE, "price-v1"))
                .isInstanceOf(IllegalArgumentException.class);
        assertThatThrownBy(() -> new QuotaPolicySettings(new BigDecimal("0.0000001"), BigDecimal.ONE, "price-v1"))
                .isInstanceOf(IllegalArgumentException.class);
    }
}
