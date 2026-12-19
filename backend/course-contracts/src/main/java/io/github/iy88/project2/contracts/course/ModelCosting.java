package io.github.iy88.project2.contracts.course;

import java.math.BigDecimal;
import java.math.RoundingMode;

/** Converts provider token usage into application credits. */
public final class ModelCosting {
    public static final int COST_SCALE = 12;
    private static final int RATE_SCALE = 6;
    private static final BigDecimal ZERO = BigDecimal.ZERO.setScale(COST_SCALE);
    public static final Rates INPUT_ONLY = new Rates(BigDecimal.ONE, null, null);
    public static final Rates GENERATION = new Rates(BigDecimal.ONE, BigDecimal.ONE, BigDecimal.ONE);

    private ModelCosting() { }

    /** Rates are expressed in credits per million tokens. */
    public record Rates(BigDecimal input, BigDecimal output, BigDecimal cacheHit) {
        public Rates {
            input = requireRate(input);
            output = output == null ? null : requireRate(output);
            cacheHit = cacheHit == null ? null : requireRate(cacheHit);
        }

        public BigDecimal estimate(long tokens) {
            return weighted(Math.max(1L, tokens), input).max(minimumPositiveCost());
        }

        public BigDecimal cost(ModelBudgetPort.Usage usage) {
            if (usage == null || !usage.hasReportedUsage()) {
                return null;
            }
            if (output == null) {
                Long billable = usage.totalTokens() == null ? usage.tokensIn() : usage.totalTokens();
                return billable == null ? null : weighted(billable, input);
            }
            // A total without a breakdown cannot be priced at distinct input and output rates.
            if (usage.tokensIn() == null && usage.tokensOut() == null) {
                return null;
            }
            long cached = cacheHit == null || usage.cacheHitTokens() == null ? 0L : usage.cacheHitTokens();
            BigDecimal cost = weighted(orZero(usage.tokensIn()) - cached, input)
                    .add(weighted(orZero(usage.tokensOut()), output));
            return cached == 0L ? cost : cost.add(weighted(cached, cacheHit));
        }
    }

    private static long orZero(Long tokens) {
        return tokens == null ? 0L : tokens;
    }

    private static BigDecimal weighted(long tokens, BigDecimal rate) {
        return BigDecimal.valueOf(tokens).multiply(rate).movePointLeft(6).setScale(COST_SCALE);
    }

    private static BigDecimal requireRate(BigDecimal rate) {
        if (rate == null || rate.signum() < 0) {
            throw new IllegalArgumentException("A token credit rate must be non-negative");
        }
        try {
            BigDecimal normalized = rate.setScale(RATE_SCALE, RoundingMode.UNNECESSARY);
            if (normalized.precision() <= 18) {
                return normalized;
            }
        } catch (ArithmeticException invalid) {
            throw new IllegalArgumentException("A token credit rate allows six decimal places", invalid);
        }
        throw new IllegalArgumentException("A token credit rate is too large");
    }

    public static BigDecimal costForTokens(Long tokens) {
        if (tokens == null) {
            return null;
        }
        if (tokens < 0) {
            throw new IllegalArgumentException("Token usage must not be negative");
        }
        return weighted(tokens, BigDecimal.ONE);
    }

    public static BigDecimal costForUsage(ModelBudgetPort.Usage usage) {
        return INPUT_ONLY.cost(usage);
    }

    public static BigDecimal estimateForInputUnits(long inputUnits) {
        return INPUT_ONLY.estimate(inputUnits);
    }

    public static BigDecimal normalizeCost(BigDecimal value) {
        if (value == null) {
            return null;
        }
        return value.setScale(COST_SCALE, RoundingMode.HALF_UP);
    }

    public static BigDecimal requirePositiveCost(BigDecimal value, String name) {
        if (value == null || value.signum() <= 0) {
            throw new IllegalArgumentException(name + " must be a positive credit value");
        }
        BigDecimal normalized;
        try {
            normalized = value.setScale(RATE_SCALE, RoundingMode.UNNECESSARY);
        } catch (ArithmeticException invalid) {
            throw new IllegalArgumentException(name + " has too many decimal places", invalid);
        }
        if (normalized.signum() <= 0) {
            throw new IllegalArgumentException(name + " must be a positive credit value");
        }
        return normalized;
    }

    public static BigDecimal minimumPositiveCost() {
        return BigDecimal.ONE.movePointLeft(COST_SCALE);
    }
}
