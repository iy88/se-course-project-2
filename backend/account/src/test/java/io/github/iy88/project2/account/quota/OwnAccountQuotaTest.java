package io.github.iy88.project2.account.quota;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import io.github.iy88.project2.account.kernel.AccountLifecycleFailure;
import io.github.iy88.project2.account.quota.AccountQuotaViews.QuotaWindowState;
import io.github.iy88.project2.account.quota.AccountQuotaViews.SelfView;
import io.github.iy88.project2.account.quota.AccountQuotaViews.Window;
import io.github.iy88.project2.account.quota.OwnAccountQuota.AccountRow;
import io.github.iy88.project2.account.quota.OwnAccountQuota.PolicyRow;
import io.github.iy88.project2.account.quota.OwnAccountQuota.Snapshot;
import io.github.iy88.project2.account.quota.OwnAccountQuota.StateRow;
import io.github.iy88.project2.account.quota.OwnAccountQuota.WindowRow;

import java.math.BigDecimal;
import java.time.Duration;
import java.time.Instant;
import java.util.UUID;

import org.junit.jupiter.api.Test;

class OwnAccountQuotaTest {
    private static final UUID ACCOUNT = UUID.fromString("00000000-0000-4000-8000-000000000101");
    private static final Instant NOW = Instant.parse("2026-12-11T01:00:00Z");
    private static final BigDecimal TEN = new BigDecimal("10.000000");
    private static final BigDecimal FIVE = new BigDecimal("5.000000");
    private static final BigDecimal ZERO = new BigDecimal("0.000000");
    private static final AccountRow STUDENT = new AccountRow("STUDENT", "ENABLED");
    private static final PolicyRow POLICY = new PolicyRow(1, 1, TEN, FIVE, "CREDIT");
    private static final StateRow STATE = new StateRow(1, 1, 1);

    @Test
    void projectsUnstartedWindowsWithFullAvailableLimitsAndNoResetTimes() {
        SelfView view = OwnAccountQuota.project(snapshot(STUDENT, POLICY, null, null, null), NOW);

        assertThat(view.accountId()).isEqualTo(ACCOUNT);
        assertThat(view.quotaMode()).isEqualTo("STUDENT_OR_TEACHER");
        assertThat(view.costUnit()).isEqualTo("CREDIT");
        assertWindow(view.sevenDay(), TEN, ZERO, ZERO, TEN, null, null, QuotaWindowState.UNSTARTED);
        assertWindow(view.fiveHour(), FIVE, ZERO, ZERO, FIVE, null, null, QuotaWindowState.UNSTARTED);

        SelfView teacher = OwnAccountQuota.project(snapshot(new AccountRow("TEACHER", "ENABLED"),
                POLICY, STATE, null, null), NOW);
        assertThat(teacher.quotaMode()).isEqualTo("STUDENT_OR_TEACHER");
        assertWindow(teacher.sevenDay(), TEN, ZERO, ZERO, TEN, null, null, QuotaWindowState.UNSTARTED);
        assertWindow(teacher.fiveHour(), FIVE, ZERO, ZERO, FIVE, null, null, QuotaWindowState.UNSTARTED);
    }

    @Test
    void projectsIndependentWindowsAndAvailableAfterSettledAndReserved() {
        Instant weeklyStart = NOW.minus(Duration.ofDays(1));
        Instant weeklyEnd = weeklyStart.plus(Duration.ofDays(7));
        Instant fiveStart = NOW.minus(Duration.ofHours(1));
        Instant fiveEnd = fiveStart.plus(Duration.ofHours(5));
        WindowRow weekly = new WindowRow(1, 1, 1, "SEVEN_DAY", weeklyStart, weeklyEnd,
                new BigDecimal("1.000000"), new BigDecimal("3.000000"));
        WindowRow five = new WindowRow(1, 1, 1, "FIVE_HOUR", fiveStart, fiveEnd,
                new BigDecimal("2.000000"), new BigDecimal("4.000000"));

        SelfView view = OwnAccountQuota.project(snapshot(STUDENT, POLICY, STATE, weekly, five), NOW);

        assertWindow(view.sevenDay(), TEN, new BigDecimal("1.000000"), new BigDecimal("3.000000"),
                new BigDecimal("6.000000"), weeklyStart, weeklyEnd, QuotaWindowState.ACTIVE);
        // Reserved in-flight cost counts against availability; settled remains below the limit.
        assertWindow(view.fiveHour(), FIVE, new BigDecimal("2.000000"), new BigDecimal("4.000000"), ZERO,
                fiveStart, fiveEnd, QuotaWindowState.ACTIVE);
    }

    @Test
    void distinguishesExhaustedFromActiveWithReservedCostFillingTheGap() {
        Instant start = NOW.minus(Duration.ofMinutes(5));
        Instant weeklyEnd = start.plus(Duration.ofDays(7));
        Instant fiveEnd = start.plus(Duration.ofHours(5));
        WindowRow weekly = new WindowRow(1, 1, 1, "SEVEN_DAY", start, weeklyEnd,
                ZERO, new BigDecimal("12.000000"));
        WindowRow five = new WindowRow(1, 1, 1, "FIVE_HOUR", start, fiveEnd,
                BigDecimal.ONE, new BigDecimal("4.000000"));

        SelfView view = OwnAccountQuota.project(snapshot(STUDENT, POLICY, STATE, weekly, five), NOW);

        assertWindow(view.sevenDay(), TEN, ZERO, new BigDecimal("12.000000"), ZERO,
                start, weeklyEnd, QuotaWindowState.EXHAUSTED);
        assertWindow(view.fiveHour(), FIVE, BigDecimal.ONE, new BigDecimal("4.000000"), ZERO,
                start, fiveEnd, QuotaWindowState.ACTIVE);

        WindowRow exhaustedFive = new WindowRow(1, 1, 1, "FIVE_HOUR", start, fiveEnd,
                ZERO, new BigDecimal("5.000000"));
        SelfView exhausted = OwnAccountQuota.project(snapshot(STUDENT, POLICY, STATE, weekly, exhaustedFive), NOW);
        assertThat(exhausted.fiveHour().quotaWindowState()).isEqualTo(QuotaWindowState.EXHAUSTED);
        assertThat(exhausted.fiveHour().remainingCost()).isEqualByComparingTo(ZERO);
    }

    @Test
    void treatsExpiredAndFutureWindowsAsUnstartedWithoutResetTimestamps() {
        Instant weeklyStart = NOW.minus(Duration.ofDays(1));
        Instant weeklyEnd = weeklyStart.plus(Duration.ofDays(7));
        WindowRow weekly = new WindowRow(1, 1, 1, "SEVEN_DAY", weeklyStart, weeklyEnd,
                new BigDecimal("1.000000"), new BigDecimal("2.000000"));
        WindowRow expiredFive = new WindowRow(1, 1, 1, "FIVE_HOUR", NOW.minus(Duration.ofHours(5)), NOW,
                new BigDecimal("2.000000"), new BigDecimal("4.000000"));

        SelfView view = OwnAccountQuota.project(snapshot(STUDENT, POLICY, STATE, weekly, expiredFive), NOW);

        assertWindow(view.sevenDay(), TEN, new BigDecimal("1.000000"), new BigDecimal("2.000000"),
                new BigDecimal("7.000000"), weeklyStart, weeklyEnd, QuotaWindowState.ACTIVE);
        assertWindow(view.fiveHour(), FIVE, ZERO, ZERO, FIVE, null, null, QuotaWindowState.UNSTARTED);

        WindowRow futureFive = new WindowRow(1, 1, 1, "FIVE_HOUR", NOW.plusSeconds(1), NOW.plus(Duration.ofHours(5)),
                new BigDecimal("2.000000"), new BigDecimal("4.000000"));
        SelfView future = OwnAccountQuota.project(snapshot(STUDENT, POLICY, STATE, weekly, futureFive), NOW);
        assertWindow(future.fiveHour(), FIVE, ZERO, ZERO, FIVE, null, null, QuotaWindowState.UNSTARTED);
    }

    @Test
    void projectsOldGenerationsAsFullAvailableWithoutTimestamps() {
        Instant start = NOW.minus(Duration.ofMinutes(5));
        Instant weeklyEnd = start.plus(Duration.ofDays(7));
        Instant fiveEnd = start.plus(Duration.ofHours(5));
        WindowRow weekly = new WindowRow(1, 1, 1, "SEVEN_DAY", start, weeklyEnd,
                new BigDecimal("1.000000"), new BigDecimal("2.000000"));
        WindowRow five = new WindowRow(1, 1, 1, "FIVE_HOUR", start, fiveEnd,
                new BigDecimal("2.000000"), new BigDecimal("4.000000"));

        SelfView stalePolicy = OwnAccountQuota.project(snapshot(STUDENT, POLICY,
                new StateRow(0, 1, 1), weekly, five), NOW);
        assertUnstarted(stalePolicy);

        SelfView staleGlobal = OwnAccountQuota.project(snapshot(STUDENT, POLICY,
                new StateRow(1, 0, 1), weekly, five), NOW);
        assertUnstarted(staleGlobal);

        WindowRow staleAccountFive = new WindowRow(1, 1, 0, "FIVE_HOUR", start, fiveEnd,
                new BigDecimal("2.000000"), new BigDecimal("4.000000"));
        SelfView staleAccount = OwnAccountQuota.project(snapshot(STUDENT, POLICY, STATE, weekly, staleAccountFive), NOW);
        assertThat(staleAccount.sevenDay().quotaWindowState()).isEqualTo(QuotaWindowState.ACTIVE);
        assertThat(staleAccount.sevenDay().windowEndsAt()).isEqualTo(weeklyEnd);
        assertWindow(staleAccount.fiveHour(), FIVE, ZERO, ZERO, FIVE, null, null, QuotaWindowState.UNSTARTED);

        WindowRow mismatchedType = new WindowRow(1, 1, 1, "FIVE_HOUR", start, weeklyEnd,
                new BigDecimal("1.000000"), new BigDecimal("2.000000"));
        SelfView wrongType = OwnAccountQuota.project(snapshot(STUDENT, POLICY, STATE, mismatchedType, five), NOW);
        assertWindow(wrongType.sevenDay(), TEN, ZERO, ZERO, TEN, null, null, QuotaWindowState.UNSTARTED);
        assertThat(wrongType.fiveHour().quotaWindowState()).isEqualTo(QuotaWindowState.ACTIVE);

        SelfView stalePolicyAndWindow = OwnAccountQuota.project(snapshot(STUDENT,
                new PolicyRow(2, 1, new BigDecimal("20.000000"), new BigDecimal("8.000000"), "CREDIT"),
                new StateRow(1, 1, 1), weekly, five), NOW);
        assertThat(stalePolicyAndWindow.sevenDay().limit()).isEqualByComparingTo("20.000000");
        assertThat(stalePolicyAndWindow.sevenDay().remainingCost()).isEqualByComparingTo("20.000000");
        assertThat(stalePolicyAndWindow.fiveHour().limit()).isEqualByComparingTo("8.000000");
        assertThat(stalePolicyAndWindow.fiveHour().remainingCost()).isEqualByComparingTo("8.000000");
        assertThat(stalePolicyAndWindow.sevenDay().windowEndsAt()).isNull();
        assertThat(stalePolicyAndWindow.fiveHour().windowEndsAt()).isNull();
    }

    @Test
    void rejectsAdminsDisabledUnknownAccountsAndMissingPolicy() {
        assertFailure(snapshot(new AccountRow("ADMIN", "ENABLED"), POLICY, STATE, null, null),
                403, "FORBIDDEN");
        assertFailure(snapshot(new AccountRow("STUDENT", "DISABLED"), POLICY, STATE, null, null),
                401, "AUTHENTICATION_REQUIRED");
        assertFailure(snapshot(new AccountRow("OTHER", "ENABLED"), POLICY, STATE, null, null),
                403, "FORBIDDEN");
        assertFailure(snapshot(null, POLICY, STATE, null, null), 404, "ACCOUNT_NOT_FOUND");
        assertFailure(snapshot(STUDENT, null, STATE, null, null), 503, "DEPENDENCY_UNAVAILABLE");
    }

    private static void assertFailure(Snapshot snapshot, int status, String code) {
        assertThatThrownBy(() -> OwnAccountQuota.project(snapshot, NOW))
                .isInstanceOfSatisfying(AccountLifecycleFailure.class, failure -> {
                    assertThat(failure.statusCode()).isEqualTo(status);
                    assertThat(failure.code()).isEqualTo(code);
                });
    }

    private static void assertUnstarted(SelfView view) {
        assertWindow(view.sevenDay(), TEN, ZERO, ZERO, TEN, null, null, QuotaWindowState.UNSTARTED);
        assertWindow(view.fiveHour(), FIVE, ZERO, ZERO, FIVE, null, null, QuotaWindowState.UNSTARTED);
    }

    private static Snapshot snapshot(AccountRow account, PolicyRow policy, StateRow state,
            WindowRow sevenDay, WindowRow fiveHour) {
        return new Snapshot(ACCOUNT, account, policy, state, sevenDay, fiveHour, NOW);
    }

    private static void assertWindow(Window window, BigDecimal limit, BigDecimal reserved, BigDecimal settled,
            BigDecimal remaining, Instant start, Instant end, QuotaWindowState state) {
        assertThat(window.limit()).isEqualByComparingTo(limit);
        assertThat(window.reservedCost()).isEqualByComparingTo(reserved);
        assertThat(window.settledCost()).isEqualByComparingTo(settled);
        assertThat(window.remainingCost()).isEqualByComparingTo(remaining);
        assertThat(window.windowStartedAt()).isEqualTo(start);
        assertThat(window.windowEndsAt()).isEqualTo(end);
        assertThat(window.quotaWindowState()).isEqualTo(state);
    }
}
