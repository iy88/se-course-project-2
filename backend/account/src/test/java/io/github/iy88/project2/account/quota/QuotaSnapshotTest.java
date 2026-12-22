package io.github.iy88.project2.account.quota;

import static org.assertj.core.api.Assertions.assertThat;

import io.github.iy88.project2.account.kernel.AccountLifecycleViews.AdminWindow;
import io.github.iy88.project2.account.kernel.AccountLifecycleViews.QuotaState;
import io.github.iy88.project2.account.kernel.AccountLifecycleViews.QuotaSummary;

import java.math.BigDecimal;
import java.time.Instant;
import java.util.UUID;

import org.junit.jupiter.api.Test;
import org.springframework.test.util.ReflectionTestUtils;

class QuotaSnapshotTest {
    private static final UUID ACCOUNT = UUID.fromString("00000000-0000-4000-8000-000000000301");
    private static final Instant NOW = Instant.parse("2026-12-19T00:00:00Z");

    @Test
    void summaryCarriesEffectiveEpochsAndCurrentWindowsFromOneViewRow() {
        QuotaSnapshot snapshot = new QuotaSnapshot();
        ReflectionTestUtils.setField(snapshot, "id", ACCOUNT);
        ReflectionTestUtils.setField(snapshot, "quotaState", QuotaState.ACTIVE);
        ReflectionTestUtils.setField(snapshot, "activeWindow", true);
        ReflectionTestUtils.setField(snapshot, "lastConsumedAt", NOW);
        ReflectionTestUtils.setField(snapshot, "weekId", UUID.randomUUID());
        ReflectionTestUtils.setField(snapshot, "weekStart", NOW.minusSeconds(3600));
        ReflectionTestUtils.setField(snapshot, "weekEnd", NOW.plusSeconds(6 * 86_400L));
        ReflectionTestUtils.setField(snapshot, "weekLimit", new BigDecimal("10.000000"));
        ReflectionTestUtils.setField(snapshot, "weekUsed", new BigDecimal("3.000000"));
        ReflectionTestUtils.setField(snapshot, "weekReserved", new BigDecimal("1.000000"));
        ReflectionTestUtils.setField(snapshot, "shortId", UUID.randomUUID());
        ReflectionTestUtils.setField(snapshot, "shortStart", NOW.minusSeconds(1800));
        ReflectionTestUtils.setField(snapshot, "shortEnd", NOW.plusSeconds(4 * 3600L));
        ReflectionTestUtils.setField(snapshot, "shortLimit", new BigDecimal("5.000000"));
        ReflectionTestUtils.setField(snapshot, "shortUsed", new BigDecimal("5.000000"));
        ReflectionTestUtils.setField(snapshot, "shortReserved", BigDecimal.ZERO);
        ReflectionTestUtils.setField(snapshot, "configRevision", 8L);
        ReflectionTestUtils.setField(snapshot, "globalResetEpoch", 4L);
        ReflectionTestUtils.setField(snapshot, "accountResetEpoch", 2L);
        ReflectionTestUtils.setField(snapshot, "rowVersion", 3L);

        QuotaSummary summary = snapshot.summary();

        assertThat(summary.quotaMode()).isEqualTo("STUDENT_OR_TEACHER");
        assertThat(summary.quotaState()).isEqualTo(QuotaState.ACTIVE);
        assertThat(summary.policyRevision()).isEqualTo(8L);
        assertThat(summary.globalResetEpoch()).isEqualTo(4L);
        assertThat(summary.accountResetEpoch()).isEqualTo(2L);
        assertThat(summary.lastConsumedAt()).isEqualTo(NOW);
        assertWindow(summary.sevenDay(), "10.000000", "3.000000", "1.000000", "6.000000", "ACTIVE");
        assertWindow(summary.fiveHour(), "5.000000", "5.000000", "0.000000", "0.000000", "EXHAUSTED");
        assertThat(snapshot.usageWindow()).isEqualTo(ReflectionTestUtils.getField(snapshot, "weekId"));
    }

    @Test
    void unstartedSummaryProjectsDefaultEpochsAndFullRemainingLimits() {
        QuotaSnapshot snapshot = new QuotaSnapshot();
        ReflectionTestUtils.setField(snapshot, "id", ACCOUNT);
        ReflectionTestUtils.setField(snapshot, "quotaState", QuotaState.UNSTARTED);
        ReflectionTestUtils.setField(snapshot, "activeWindow", false);
        ReflectionTestUtils.setField(snapshot, "weekLimit", new BigDecimal("10.000000"));
        ReflectionTestUtils.setField(snapshot, "weekUsed", BigDecimal.ZERO);
        ReflectionTestUtils.setField(snapshot, "weekReserved", BigDecimal.ZERO);
        ReflectionTestUtils.setField(snapshot, "shortLimit", new BigDecimal("5.000000"));
        ReflectionTestUtils.setField(snapshot, "shortUsed", BigDecimal.ZERO);
        ReflectionTestUtils.setField(snapshot, "shortReserved", BigDecimal.ZERO);
        ReflectionTestUtils.setField(snapshot, "configRevision", 1L);
        ReflectionTestUtils.setField(snapshot, "globalResetEpoch", 1L);
        ReflectionTestUtils.setField(snapshot, "accountResetEpoch", 1L);

        QuotaSummary summary = snapshot.summary();

        assertThat(summary.policyRevision()).isEqualTo(1L);
        assertThat(summary.globalResetEpoch()).isEqualTo(1L);
        assertThat(summary.accountResetEpoch()).isEqualTo(1L);
        assertWindow(summary.sevenDay(), "10.000000", "0", "0", "10.000000", "UNSTARTED");
        assertWindow(summary.fiveHour(), "5.000000", "0", "0", "5.000000", "UNSTARTED");
    }

    private static void assertWindow(AdminWindow window, String limit, String settled, String reserved,
            String remaining, String state) {
        assertThat(window.limit()).isEqualByComparingTo(limit);
        assertThat(window.settledCost()).isEqualByComparingTo(settled);
        assertThat(window.reservedCost()).isEqualByComparingTo(reserved);
        assertThat(window.remainingCost()).isEqualByComparingTo(remaining);
        assertThat(window.quotaWindowState()).isEqualTo(state);
    }
}
