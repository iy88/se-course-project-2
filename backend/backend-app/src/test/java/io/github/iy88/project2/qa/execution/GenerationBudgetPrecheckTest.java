package io.github.iy88.project2.qa.execution;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.mockito.Mockito.when;

import io.github.iy88.project2.account.quota.AccountQuotaViews.QuotaWindowState;
import io.github.iy88.project2.account.quota.AccountQuotaViews.SelfView;
import io.github.iy88.project2.account.quota.AccountQuotaViews.Window;
import io.github.iy88.project2.account.quota.OwnAccountQuota;
import io.github.iy88.project2.core.security.access.AccessLevel;
import io.github.iy88.project2.qa.QaPorts.BudgetResult;
import io.github.iy88.project2.qa.QaPorts.BudgetState;

import java.math.BigDecimal;
import java.time.Clock;
import java.time.Instant;
import java.time.ZoneOffset;
import java.util.UUID;

import org.junit.jupiter.api.Test;

class GenerationBudgetPrecheckTest {
    private final UUID actor = UUID.randomUUID();
    private final OwnAccountQuota quota = mock(OwnAccountQuota.class);
    private final GenerationBudgetPrecheck check = new GenerationBudgetPrecheck(quota,
            Clock.fixed(Instant.EPOCH, ZoneOffset.UTC));

    @Test
    void distinguishesReservationsFromSettledExhaustionAndWaitsForBothWindows() {
        Window available = new Window(BigDecimal.ONE, BigDecimal.ZERO, BigDecimal.ONE, null, null,
                QuotaWindowState.UNSTARTED);
        Window busy = new Window(BigDecimal.ONE, BigDecimal.ZERO, BigDecimal.ZERO, Instant.EPOCH,
                Instant.ofEpochSecond(30), QuotaWindowState.ACTIVE);
        when(quota.get(actor)).thenReturn(view(available, available), view(available, busy),
                view(exhausted(50), exhausted(30))).thenThrow(new IllegalStateException());
        assertEquals(BudgetState.ALLOW, check.precheck(actor, AccessLevel.STUDENT).state());
        assertEquals(BudgetState.CONCURRENCY_LIMITED, check.precheck(actor, AccessLevel.TEACHER).state());
        assertEquals(new BudgetResult(BudgetState.EXHAUSTED, 51L), check.precheck(actor, AccessLevel.STUDENT));
        assertEquals(BudgetState.UNAVAILABLE, check.precheck(actor, AccessLevel.STUDENT).state());
    }

    @Test
    void missingIdentityCannotClaimAdminExemption() {
        assertEquals(BudgetState.UNAVAILABLE, check.precheck(null, AccessLevel.ADMIN).state());
        assertEquals(BudgetState.ALLOW, check.precheck(actor, AccessLevel.ADMIN).state());
        verifyNoInteractions(quota);
    }

    private SelfView view(Window week, Window hours) {
        return new SelfView(actor, "STUDENT_OR_TEACHER", "CREDIT", week, hours);
    }

    private static Window exhausted(int seconds) {
        return new Window(BigDecimal.ONE, BigDecimal.ONE, BigDecimal.ZERO, Instant.EPOCH,
                Instant.ofEpochSecond(seconds, 1), QuotaWindowState.EXHAUSTED);
    }
}
