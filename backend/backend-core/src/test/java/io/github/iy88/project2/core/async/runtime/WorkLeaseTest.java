package io.github.iy88.project2.core.async.runtime;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import java.time.Duration;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicInteger;
import org.junit.jupiter.api.Test;

class WorkLeaseTest {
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
