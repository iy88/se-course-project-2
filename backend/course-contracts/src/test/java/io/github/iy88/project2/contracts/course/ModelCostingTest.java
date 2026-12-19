package io.github.iy88.project2.contracts.course;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import java.math.BigDecimal;
import org.junit.jupiter.api.Test;

class ModelCostingTest {
    @Test
    void defaultRateCostsOneCreditPerMillionTokens() {
        assertThat(ModelCosting.costForTokens(1_000_000L))
                .isEqualByComparingTo("1.000000")
                .hasScaleOf(12);
        assertThat(ModelCosting.costForTokens(30_000L))
                .isEqualByComparingTo("0.030000")
                .hasScaleOf(12);
        assertThat(ModelCosting.costForTokens(5_000L))
                .isEqualByComparingTo("0.005000")
                .hasScaleOf(12);
        assertThat(ModelCosting.costForTokens(250L))
                .isEqualByComparingTo("0.000250")
                .hasScaleOf(12);
        assertThat(ModelCosting.costForTokens(1L))
                .isEqualByComparingTo("0.000001")
                .hasScaleOf(12);
        assertThat(ModelCosting.costForTokens(0L))
                .isEqualByComparingTo("0.000000")
                .hasScaleOf(12);
    }

    @Test
    void usageConversionPrefersTotalTokensThenInputTokensAndPreservesUnknown() {
        var total = new ModelBudgetPort.Usage(999L, null, 1_000_000L, null, null, null);
        var inputOnly = new ModelBudgetPort.Usage(250L, null, null, null, null, null);
        var unknown = new ModelBudgetPort.Usage(null, null, null, null, null, null);

        assertThat(ModelCosting.costForUsage(total)).isEqualByComparingTo("1.000000");
        assertThat(ModelCosting.costForUsage(inputOnly)).isEqualByComparingTo("0.000250");
        assertThat(ModelCosting.costForUsage(unknown)).isNull();
        assertThat(ModelCosting.costForUsage(null)).isNull();
    }

    @Test
    void inputEstimatesUseAtLeastOneTokenAndRejectNegativeUsage() {
        assertThat(ModelCosting.estimateForInputUnits(250L)).isEqualByComparingTo("0.000250");
        assertThat(ModelCosting.estimateForInputUnits(0L)).isEqualByComparingTo("0.000001");
        assertThat(ModelCosting.estimateForInputUnits(-5L)).isEqualByComparingTo("0.000001");
        assertThat(ModelCosting.minimumPositiveCost()).isEqualByComparingTo("0.000000000001");
        assertThatThrownBy(() -> ModelCosting.costForTokens(-1L))
                .isInstanceOf(IllegalArgumentException.class);
    }

    @Test
    void fractionalRatesPriceCachedInputOnceAndRetainSubMicrocreditCharges() {
        var rates = new ModelCosting.Rates(new BigDecimal("0.5"), new BigDecimal("2.25"),
                new BigDecimal("0.125"));
        var usage = new ModelBudgetPort.Usage(100L, 10L, 110L, null, null, null, 40L);
        assertThat(rates.cost(usage)).isEqualByComparingTo("0.0000575");
        assertThat(rates.estimate(1L)).isEqualByComparingTo("0.0000005");
        assertThat(rates.cost(new ModelBudgetPort.Usage(100L, 10L, 110L, null, null, null)))
                .isEqualByComparingTo("0.0000725");
        assertThat(rates.cost(new ModelBudgetPort.Usage(null, null, 110L, null, null, null))).isNull();
    }

    @Test
    void positiveCreditLimitsMustFitExactSixDecimalScale() {
        assertThat(ModelCosting.requirePositiveCost(new BigDecimal("0.03"), "sevenDayCostLimit"))
                .isEqualByComparingTo("0.030000")
                .hasScaleOf(6);
        assertThatThrownBy(() -> ModelCosting.requirePositiveCost(new BigDecimal("0.0000001"), "limit"))
                .isInstanceOf(IllegalArgumentException.class)
                .hasMessageContaining("too many decimal places");
        assertThatThrownBy(() -> ModelCosting.requirePositiveCost(BigDecimal.ZERO, "limit"))
                .isInstanceOf(IllegalArgumentException.class)
                .hasMessageContaining("positive credit");
    }
}
