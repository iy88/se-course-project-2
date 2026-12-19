package io.github.iy88.project2.account.quota;

import java.math.BigDecimal;
import java.time.Instant;
import java.util.UUID;

/** Wire projections for the current student or teacher account's own LLM quota. */
public final class AccountQuotaViews {
    private AccountQuotaViews() { }

    public record SelfView(UUID accountId, String quotaMode, String costUnit, Window sevenDay, Window fiveHour) { }

    public record Window(BigDecimal limit, BigDecimal reservedCost, BigDecimal settledCost,
            BigDecimal remainingCost, Instant windowStartedAt, Instant windowEndsAt,
            QuotaWindowState quotaWindowState) { }

    public enum QuotaWindowState {
        UNSTARTED,
        ACTIVE,
        EXHAUSTED
    }
}
