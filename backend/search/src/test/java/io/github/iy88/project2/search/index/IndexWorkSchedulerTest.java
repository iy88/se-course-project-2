package io.github.iy88.project2.search.index;

import static org.assertj.core.api.Assertions.assertThat;

import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicInteger;
import org.junit.jupiter.api.Test;

class IndexWorkSchedulerTest {
    @Test
    void coalescesWakesWhileRunningWithoutOverlapOrLostWake() throws Exception {
        try (var scheduler = new IndexWorkScheduler(Clock.systemUTC())) {
            AtomicInteger runs = new AtomicInteger();
            AtomicInteger active = new AtomicInteger();
            AtomicInteger maxActive = new AtomicInteger();
            CountDownLatch firstEntered = new CountDownLatch(1);
            CountDownLatch releaseFirst = new CountDownLatch(1);
            CountDownLatch secondEntered = new CountDownLatch(1);
            scheduler.bind(() -> {
                int concurrent = active.incrementAndGet();
                maxActive.accumulateAndGet(concurrent, Math::max);
                int run = runs.incrementAndGet();
                try {
                    if (run == 1) {
                        firstEntered.countDown();
                        if (!releaseFirst.await(5, TimeUnit.SECONDS)) {
                            throw new AssertionError("first scheduler run was not released");
                        }
                    } else {
                        secondEntered.countDown();
                    }
                } catch (InterruptedException interrupted) {
                    Thread.currentThread().interrupt();
                } finally {
                    active.decrementAndGet();
                }
            });
            scheduler.wake();
            assertThat(firstEntered.await(5, TimeUnit.SECONDS)).isTrue();
            for (int count = 0; count < 12; count++) {
                scheduler.wake();
            }
            releaseFirst.countDown();
            assertThat(secondEntered.await(5, TimeUnit.SECONDS)).isTrue();
            Thread.sleep(150);
            assertThat(runs.get()).isEqualTo(2);
            assertThat(maxActive.get()).isEqualTo(1);
        }
    }

    @Test
    void doesNotRunBeforeTheScheduledDueInstant() throws Exception {
        try (var scheduler = new IndexWorkScheduler(Clock.systemUTC())) {
            CountDownLatch ran = new CountDownLatch(1);
            scheduler.bind(ran::countDown);
            Instant start = Instant.now();
            scheduler.wakeAt(start.plusMillis(300));
            assertThat(ran.await(100, TimeUnit.MILLISECONDS)).isFalse();
            assertThat(ran.await(5, TimeUnit.SECONDS)).isTrue();
            assertThat(Duration.between(start, Instant.now())).isGreaterThanOrEqualTo(Duration.ofMillis(250));
        }
    }

    @Test
    void anEarlierWakeReplacesALaterPendingWake() throws Exception {
        try (var scheduler = new IndexWorkScheduler(Clock.systemUTC())) {
            CountDownLatch ran = new CountDownLatch(1);
            scheduler.bind(ran::countDown);
            scheduler.wakeAt(Instant.now().plusSeconds(30));
            scheduler.wake();
            assertThat(ran.await(5, TimeUnit.SECONDS)).isTrue();
        }
    }
}
