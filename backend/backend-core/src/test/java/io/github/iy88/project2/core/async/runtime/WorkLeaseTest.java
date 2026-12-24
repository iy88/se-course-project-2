package io.github.iy88.project2.core.async.runtime;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import java.time.Duration;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicInteger;
import org.junit.jupiter.api.Test;

class WorkLeaseTest {
    @Test
    void abandonedWorkKeepsItsSlotAndCannotPublishLate() throws Exception {
        var guard = new GuardedWork(1, Duration.ofMillis(300));
        var release = new CompletableFuture<Void>();
        var late = new CompletableFuture<Void>();
        try {
            assertThatThrownBy(() -> guard.run(() -> {
                release.join();
                try {
                    GuardedWork.checkCurrent();
                    late.complete(null);
                } catch (GuardedWork.Unavailable lost) {
                    late.completeExceptionally(lost);
                }
                return true;
            })).isInstanceOf(GuardedWork.Unavailable.class);
            assertThatThrownBy(() -> guard.run(() -> true))
                    .isInstanceOf(GuardedWork.Unavailable.class).hasMessageContaining("capacity");
        } finally {
            release.complete(null);
        }
        assertThatThrownBy(() -> late.get(5, TimeUnit.SECONDS)).hasCauseInstanceOf(GuardedWork.Unavailable.class);
    }

    @Test
    void claimedDeadlineWakesCallerBeforeIdleTimeout() {
        var guard = new GuardedWork(1, Duration.ofSeconds(30));
        var release = new CompletableFuture<Void>();
        try {
            var result = CompletableFuture.supplyAsync(() -> guard.run(() -> {
                GuardedWork.claimCurrent(Duration.ofMillis(100));
                return release.join();
            }));
            assertThatThrownBy(() -> result.get(5, TimeUnit.SECONDS))
                    .hasCauseInstanceOf(GuardedWork.Unavailable.class);
        } finally {
            release.complete(null);
        }
    }

    @Test
    void lostRenewalWakesCallerBeforeIdleTimeout() {
        var release = new CompletableFuture<Void>();
        try {
            var guard = new GuardedWork(1, Duration.ofSeconds(30));
            assertThatThrownBy(() -> guard.run(() -> {
                try (var lease = WorkLease.start(Duration.ofMillis(20), () -> false)) {
                    lease.check();
                    return release.orTimeout(5, TimeUnit.SECONDS).join();
                }
            })).isInstanceOf(GuardedWork.Unavailable.class);
        } finally {
            release.complete(null);
        }
    }

    @Test
    void renewalStopsAfterTakeoverAndCannotResume() throws InterruptedException {
        var calls = new AtomicInteger();
        var attempted = new CountDownLatch(1);
        try (var lease = WorkLease.start(Duration.ofMillis(5), () -> {
            if (calls.incrementAndGet() == 2) {
                attempted.countDown();
                return false;
            }
            return true;
        })) {
            assertThat(attempted.await(5, TimeUnit.SECONDS)).isTrue();
            awaitLoss(lease);
            assertThatThrownBy(lease::progress).isInstanceOf(IllegalStateException.class);
        }
        assertThat(calls.get()).isEqualTo(2);
    }

    @Test
    void heartbeatAloneCannotKeepStalledWorkAlive() throws InterruptedException {
        assertThat(WorkLease.interval(Duration.ofMinutes(1))).isEqualTo(Duration.ofSeconds(15));
        assertThat(WorkLease.interval(Duration.ofSeconds(9))).isEqualTo(Duration.ofSeconds(3));
        try (var lease = WorkLease.start(Duration.ofMillis(5), Duration.ofMillis(80), () -> true)) {
            awaitLoss(lease);
            assertThatThrownBy(lease::progress).isInstanceOf(IllegalStateException.class);
        }
    }

    @Test
    void storageFailureFencesWorkAndPreservesCause() throws InterruptedException {
        try (var lease = WorkLease.start(Duration.ofMillis(5), () -> {
            throw new IllegalArgumentException("storage unavailable");
        })) {
            awaitLoss(lease);
            assertThatThrownBy(lease::check).hasCauseInstanceOf(IllegalArgumentException.class);
        }
    }

    private static void awaitLoss(WorkLease lease) throws InterruptedException {
        for (int attempt = 0; attempt < 500; attempt++) {
            try {
                lease.check();
            } catch (IllegalStateException expected) {
                return;
            }
            Thread.sleep(5);
        }
        throw new AssertionError("Lease did not expire");
    }
}
