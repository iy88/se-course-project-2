package io.github.iy88.project2.qa.execution;

import io.github.iy88.project2.account.quota.AccountQuotaViews.QuotaWindowState;
import io.github.iy88.project2.account.quota.AccountQuotaViews.Window;
import io.github.iy88.project2.account.quota.OwnAccountQuota;
import io.github.iy88.project2.core.security.access.AccessLevel;
import io.github.iy88.project2.qa.QaPorts.BudgetPrecheck;
import io.github.iy88.project2.qa.QaPorts.BudgetResult;
import io.github.iy88.project2.qa.QaPorts.BudgetState;

import java.time.Clock;
import java.time.Duration;
import java.util.List;
import java.util.UUID;

import org.springframework.stereotype.Component;

@Component
record GenerationBudgetPrecheck(OwnAccountQuota quota, Clock clock) implements BudgetPrecheck {
    @Override
    public BudgetResult precheck(UUID actorId, AccessLevel accessLevel) {
        if (actorId == null || accessLevel == null) {
            return new BudgetResult(BudgetState.UNAVAILABLE, null);
        }
        if (accessLevel == AccessLevel.ADMIN) {
            return new BudgetResult(BudgetState.ALLOW, null);
        }
        try {
            var view = quota.get(actorId);
            var windows = List.of(view.sevenDay(), view.fiveHour());
            var blockedUntil = windows.stream()
                    .filter(window -> window.quotaWindowState() == QuotaWindowState.EXHAUSTED)
                    .map(Window::windowEndsAt).max(java.time.Instant::compareTo);
            if (blockedUntil.isPresent()) {
                var delay = Duration.between(clock.instant(), blockedUntil.get());
                return new BudgetResult(BudgetState.EXHAUSTED, Math.max(1L, delay.plusNanos(999_999_999).toSeconds()));
            }
            boolean reserved = windows.stream().anyMatch(window -> window.remainingCost().signum() <= 0);
            return new BudgetResult(reserved ? BudgetState.CONCURRENCY_LIMITED : BudgetState.ALLOW, null);
        } catch (RuntimeException unavailable) {
            return new BudgetResult(BudgetState.UNAVAILABLE, null);
        }
    }
}
