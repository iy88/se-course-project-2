package io.github.iy88.project2.account.quota;

import io.github.iy88.project2.account.kernel.AccountLifecycleViews.AdminWindow;
import io.github.iy88.project2.account.kernel.AccountLifecycleViews.QuotaState;
import io.github.iy88.project2.account.kernel.AccountLifecycleViews.QuotaSummary;

import java.math.BigDecimal;
import java.time.Instant;
import java.util.UUID;

import jakarta.persistence.Entity;
import jakarta.persistence.EnumType;
import jakarta.persistence.Enumerated;
import jakarta.persistence.Id;
import jakarta.persistence.Table;
import org.hibernate.annotations.Immutable;

@Entity
@Immutable
@Table(name = "account_llm_quota_consumption")
public class QuotaSnapshot {
    @Id
    private UUID id;
    @Enumerated(EnumType.STRING)
    private QuotaState quotaState;
    private boolean activeWindow;
    private Instant lastConsumedAt;
    private UUID weekId;
    private Instant weekStart;
    private Instant weekEnd;
    private BigDecimal weekLimit;
    private BigDecimal weekUsed;
    private BigDecimal weekReserved;
    private UUID shortId;
    private Instant shortStart;
    private Instant shortEnd;
    private BigDecimal shortLimit;
    private BigDecimal shortUsed;
    private BigDecimal shortReserved;
    long configRevision;
    long globalResetEpoch;
    long accountResetEpoch;
    long rowVersion;

    protected QuotaSnapshot() {}

    public QuotaSummary summary() {
        String mode = quotaState == QuotaState.EXEMPT ? "ADMIN_EXEMPT" : "STUDENT_OR_TEACHER";
        return new QuotaSummary(mode, quotaState,
                window(weekLimit, weekUsed, weekReserved, weekStart, weekEnd),
                window(shortLimit, shortUsed, shortReserved, shortStart, shortEnd), lastConsumedAt,
                configRevision, globalResetEpoch, accountResetEpoch);
    }

    UUID usageWindow() {
        return weekId == null ? shortId : weekId;
    }

    private static AdminWindow window(BigDecimal limit, BigDecimal used, BigDecimal reserved,
            Instant start, Instant end) {
        String state = start == null ? "UNSTARTED" : "ACTIVE";
        if (used.compareTo(limit) >= 0) {
            state = "EXHAUSTED";
        }
        return new AdminWindow(limit, used, reserved, limit.subtract(used).subtract(reserved).max(BigDecimal.ZERO),
                start, end, state);
    }
}
