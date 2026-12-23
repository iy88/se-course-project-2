package io.github.iy88.project2.search.index;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.ArgumentMatchers.isNull;
import static org.mockito.Mockito.doAnswer;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.times;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.mockito.Mockito.when;

import io.github.iy88.project2.contracts.course.PublicationPort;
import io.github.iy88.project2.core.async.runtime.RecoveryRequested;
import io.github.iy88.project2.search.SearchProjection;
import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.util.Optional;
import java.util.UUID;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicInteger;
import org.junit.jupiter.api.Test;
import org.springframework.context.annotation.AnnotationConfigApplicationContext;

class IndexWorkerSchedulingTest {
    @Test
    void drainsMoreThanEightDueAttemptsAndCleanupsInOneRun() {
        var store = mock(IndexExecutionStore.class);
        var executor = mock(IndexExecutor.class);
        var generations = mock(IndexGenerationStore.class);
        var projection = mock(SearchProjection.class);
        when(generations.indexName("gtest")).thenReturn(Optional.of("index"));
        when(projection.exists("index")).thenReturn(true);
        when(store.cleanupStillSafe(any())).thenReturn(true);
        when(store.isCurrentRecovery(any())).thenReturn(true);
        when(store.renewCleanup(any())).thenReturn(true);
        var claims = new java.util.ArrayList<Optional<IndexExecutionStore.Claim>>();
        for (int index = 0; index < 9; index++) {
            claims.add(Optional.of(claim(index)));
        }
        claims.add(Optional.empty());
        when(store.claimDue()).thenReturn(claims.get(0), claims.subList(1, claims.size()).toArray(Optional[]::new));
        var cleanups = new java.util.ArrayList<Optional<IndexExecutionStore.Cleanup>>();
        for (int index = 0; index < 9; index++) {
            cleanups.add(Optional.of(new IndexExecutionStore.Cleanup("gtest:candidate-" + index + ":1:1",
                    PublicationPort.Kind.COURSE, UUID.randomUUID(), UUID.randomUUID(), 1, 2,
                    UUID.randomUUID())));
        }
        cleanups.add(Optional.empty());
        when(store.claimCleanup()).thenReturn(cleanups.get(0),
                cleanups.subList(1, cleanups.size()).toArray(Optional[]::new));

        new IndexWorker(store, executor, projection, generations, mock(IndexWorkScheduler.class), Clock.systemUTC()).runDue();

        verify(executor, times(9)).execute(any());
        verify(projection, times(9)).deleteScope(eq("index"), anyString());
        verify(store, times(9)).finishCleanup(any(), eq(true), isNull());
    }

    @Test
    void schedulesTheNextPersistedDueInstantAndDoesNotRescheduleWhenItIsAlreadyPast() {
        var store = mock(IndexExecutionStore.class);
        var executor = mock(IndexExecutor.class);
        var generations = mock(IndexGenerationStore.class);
        var projection = mock(SearchProjection.class);
        when(store.claimDue()).thenReturn(Optional.empty());
        when(store.claimCleanup()).thenReturn(Optional.empty());
        var clock = Clock.fixed(Instant.parse("2026-12-16T00:00:00Z"), java.time.ZoneOffset.UTC);
        var scheduler = mock(IndexWorkScheduler.class);
        var worker = new IndexWorker(store, executor, projection, generations, scheduler, clock);
        verify(scheduler).bind(any());
        var future = clock.instant().plusSeconds(5);
        when(store.nextDueAt(any())).thenReturn(Optional.of(future));
        worker.runDue();
        verify(scheduler).wakeAt(future);
        verify(scheduler, never()).wake();
        var past = clock.instant().minusSeconds(5);
        when(store.nextDueAt(any())).thenReturn(Optional.of(past));
        worker.runDue();
        verify(scheduler, never()).wakeAt(past);
    }

    @Test
    void reconcileOnlySignalsTheScheduler() {
        var store = mock(IndexExecutionStore.class);
        var executor = mock(IndexExecutor.class);
        var generations = mock(IndexGenerationStore.class);
        var projection = mock(SearchProjection.class);
        var scheduler = mock(IndexWorkScheduler.class);
        var worker = new IndexWorker(store, executor, projection, generations, scheduler, Clock.systemUTC());
        worker.reconcile();
        verify(scheduler).wake();
        verifyNoInteractions(store, executor);
    }

    @Test
    void recoveryRequestedEventOnlySignalsTheWorkerScheduler() {
        var store = mock(IndexExecutionStore.class);
        var executor = mock(IndexExecutor.class);
        var generations = mock(IndexGenerationStore.class);
        var projection = mock(SearchProjection.class);
        var scheduler = mock(IndexWorkScheduler.class);
        var worker = new IndexWorker(store, executor, projection, generations, scheduler, Clock.systemUTC());
        try (var context = new AnnotationConfigApplicationContext()) {
            context.registerBean(IndexWorker.class, () -> worker);
            context.refresh();
            context.publishEvent(new RecoveryRequested(UUID.randomUUID()));
        }
        verify(scheduler).wake();
        verifyNoInteractions(store, executor);
    }

    @Test
    void closedGateAndPastDueRowsDoNotBusyLoop() throws Exception {
        var store = mock(IndexExecutionStore.class);
        var executor = mock(IndexExecutor.class);
        var generations = mock(IndexGenerationStore.class);
        var projection = mock(SearchProjection.class);
        var calls = new AtomicInteger();
        var firstDrain = new CountDownLatch(1);
        when(store.claimDue()).thenAnswer(invocation -> {
            calls.incrementAndGet();
            firstDrain.countDown();
            return Optional.empty();
        });
        when(store.claimCleanup()).thenReturn(Optional.empty());
        when(store.nextDueAt(any())).thenReturn(Optional.of(Instant.now().minusSeconds(60)));
        try (var scheduler = new IndexWorkScheduler(Clock.systemUTC())) {
            var worker = new IndexWorker(store, executor, projection, generations, scheduler, Clock.systemUTC());
            worker.wake();
            assertThat(firstDrain.await(5, TimeUnit.SECONDS)).isTrue();
            Thread.sleep(200);
            assertThat(calls.get()).isEqualTo(1);
            verifyNoInteractions(executor);
        }
    }

    @Test
    void schedulesAPersistedFutureDueTimeWithoutManualWake() throws Exception {
        var store = mock(IndexExecutionStore.class);
        var executor = mock(IndexExecutor.class);
        var generations = mock(IndexGenerationStore.class);
        var projection = mock(SearchProjection.class);
        var first = new AtomicBoolean(true);
        var calls = new AtomicInteger();
        var secondDrain = new CountDownLatch(1);
        var firstTime = new java.util.concurrent.atomic.AtomicLong();
        when(store.claimDue()).thenAnswer(invocation -> {
            calls.incrementAndGet();
            firstTime.compareAndSet(0, System.nanoTime());
            secondDrain.countDown();
            return Optional.empty();
        });
        when(store.claimCleanup()).thenReturn(Optional.empty());
        when(store.nextDueAt(any())).thenAnswer(invocation -> first.compareAndSet(true, false)
                ? Optional.of(Instant.now().plusMillis(250)) : Optional.empty());
        try (var scheduler = new IndexWorkScheduler(Clock.systemUTC())) {
            var worker = new IndexWorker(store, executor, projection, generations, scheduler, Clock.systemUTC());
            worker.wake();
            assertThat(secondDrain.await(5, TimeUnit.SECONDS)).isTrue();
            long deadline = System.nanoTime() + TimeUnit.SECONDS.toNanos(5);
            while (calls.get() < 2 && System.nanoTime() < deadline) {
                Thread.sleep(10);
            }
            assertThat(calls.get()).isGreaterThanOrEqualTo(2);
            assertThat(TimeUnit.NANOSECONDS.toMillis(System.nanoTime() - firstTime.get()))
                    .isGreaterThanOrEqualTo(200);
            verifyNoInteractions(executor);
        }
    }

    @Test
    void oneWorkerKeepsDrainingWithOneStalledJobAndBoundsDetachedWork() throws Exception {
        var store = mock(IndexExecutionStore.class);
        var executor = mock(IndexExecutor.class);
        var generations = mock(IndexGenerationStore.class);
        var projection = mock(SearchProjection.class);
        var first = claim(1);
        var quick = claim(2);
        var second = claim(3);
        var last = claim(4);
        var interrupted = new CountDownLatch(2);
        var releaseFirst = new CountDownLatch(1);
        var releaseSecond = new CountDownLatch(1);
        var finishedQuick = new CountDownLatch(1);
        var finishedLast = new CountDownLatch(1);
        when(store.claimDue()).thenReturn(Optional.of(first), Optional.of(quick),
                Optional.of(second), Optional.of(last), Optional.empty());
        doAnswer(invocation -> {
            stallUntilReleased(releaseFirst, interrupted);
            return null;
        }).when(executor).execute(first);
        doAnswer(invocation -> {
            finishedQuick.countDown();
            return null;
        }).when(executor).execute(quick);
        doAnswer(invocation -> {
            stallUntilReleased(releaseSecond, interrupted);
            return null;
        }).when(executor).execute(second);
        doAnswer(invocation -> {
            finishedLast.countDown();
            return null;
        }).when(executor).execute(last);

        var clock = Clock.systemUTC();
        try (var scheduler = new IndexWorkScheduler(clock)) {
            new IndexWorker(store, executor, projection, generations, scheduler, clock, Duration.ofMillis(350)).wake();
            assertThat(finishedQuick.await(5, TimeUnit.SECONDS)).isTrue();
            assertThat(interrupted.await(5, TimeUnit.SECONDS)).isTrue();
            assertThat(finishedLast.await(500, TimeUnit.MILLISECONDS)).isFalse();
            verify(store, times(3)).claimDue();
            releaseSecond.countDown();
            assertThat(finishedLast.await(5, TimeUnit.SECONDS)).isTrue();
        } finally {
            releaseFirst.countDown();
            releaseSecond.countDown();
        }
    }

    static void stallUntilReleased(CountDownLatch release, CountDownLatch interrupted) {
        while (true) {
            try {
                release.await();
                return;
            } catch (InterruptedException abandoned) {
                interrupted.countDown();
            }
        }
    }

    private static IndexExecutionStore.Claim claim(int index) {
        var attempt = new IndexAttempt(PublicationPort.Kind.COURSE, UUID.randomUUID(), UUID.randomUUID(), 1, 1,
                "sha256:input-" + index, null, null, null, "RUNNING", null, null, null, null, null, null, null,
                null, null);
        return new IndexExecutionStore.Claim(attempt, UUID.randomUUID());
    }
}
