package io.github.iy88.project2.statistics;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.Mockito.doThrow;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.times;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

import java.util.ArrayDeque;
import java.util.UUID;
import java.util.concurrent.Executor;
import java.util.concurrent.atomic.AtomicInteger;

import org.junit.jupiter.api.Test;

class MaterialOpenProjectionWorkerTest {
    private final MaterialOpenProjector projector = mock(MaterialOpenProjector.class);
    private final QueueingExecutor executor = new QueueingExecutor();
    private final MaterialOpenProjectionWorker worker = new MaterialOpenProjectionWorker(projector, executor);

    @Test
    void coalescesWakeupsIntoOneQueuedRun() {
        when(projector.projectNextBatch()).thenReturn(new MaterialOpenProjector.BatchResult(false, 0));

        for (int index = 0; index < 100; index++) {
            worker.wake();
        }

        assertThat(executor.queued()).isEqualTo(1);
        executor.runNext();
        assertThat(executor.executions()).isEqualTo(1);
        verify(projector).projectNextBatch();

        worker.wake();
        assertThat(executor.queued()).isEqualTo(1);
    }

    @Test
    void keepsHintArrivingDuringARunWithoutGrowingTheQueue() {
        var invocations = new AtomicInteger();
        when(projector.projectNextBatch()).thenAnswer(invocation -> {
            if (invocations.incrementAndGet() == 1) {
                for (int index = 0; index < 50; index++) {
                    worker.wake();
                }
            }
            return new MaterialOpenProjector.BatchResult(false, 0);
        });

        worker.wake();
        executor.runNext();

        assertThat(executor.queued()).isEqualTo(1);
        executor.runNext();
        assertThat(executor.queued()).isZero();
        assertThat(invocations).hasValue(2);
    }

    @Test
    void boundsBatchesPerRunAndSchedulesContinuation() {
        var invocations = new AtomicInteger();
        when(projector.projectNextBatch()).thenAnswer(invocation ->
                new MaterialOpenProjector.BatchResult(invocations.incrementAndGet() <= 12, 1));

        worker.wake();
        executor.runNext();

        assertThat(invocations).hasValue(MaterialOpenProjectionWorker.MAX_BATCHES_PER_RUN);
        assertThat(executor.queued()).isEqualTo(1);
        executor.runNext();
        assertThat(invocations).hasValue(13);
        assertThat(executor.queued()).isZero();
    }

    @Test
    void failureEndsRunAndLeavesRetryToRecoveryWake() {
        when(projector.projectNextBatch()).thenThrow(new IllegalStateException("transient"))
                .thenReturn(new MaterialOpenProjector.BatchResult(false, 0));

        worker.wake();
        executor.runNext();

        assertThat(executor.queued()).isZero();
        verify(projector, times(1)).projectNextBatch();
        worker.wake();
        executor.runNext();
        verify(projector, times(2)).projectNextBatch();
    }

    @Test
    void rejectedWakeCanBeRetriedByNextHint() {
        var attempts = new AtomicInteger();
        Executor rejecting = task -> {
            if (attempts.getAndIncrement() == 0) {
                throw new IllegalStateException("saturated");
            }
            task.run();
        };
        var retrying = new MaterialOpenProjectionWorker(projector, rejecting);
        when(projector.projectNextBatch()).thenReturn(new MaterialOpenProjector.BatchResult(false, 0));

        retrying.wake();
        retrying.wake();

        assertThat(attempts).hasValue(2);
        verify(projector).projectNextBatch();
    }

    @Test
    void projectNowRunsInTheCallerTransactionThreadWithoutUsingTheExecutor() {
        var eventId = UUID.randomUUID();

        worker.projectNow(eventId);

        verify(projector).projectFact(eventId);
        assertThat(executor.queued()).isZero();
        assertThat(executor.executions()).isZero();

        doThrow(new IllegalStateException("projection interrupted"))
                .when(projector).projectFact(eventId);
        assertThatThrownBy(() -> worker.projectNow(eventId))
                .isInstanceOf(IllegalStateException.class)
                .hasMessageContaining("projection interrupted");
    }

    private static final class QueueingExecutor implements Executor {
        private final ArrayDeque<Runnable> tasks = new ArrayDeque<>();
        private int executions;

        @Override
        public void execute(Runnable task) {
            tasks.add(task);
        }

        int queued() {
            return tasks.size();
        }

        int executions() {
            return executions;
        }

        void runNext() {
            executions++;
            tasks.removeFirst().run();
        }
    }
}
