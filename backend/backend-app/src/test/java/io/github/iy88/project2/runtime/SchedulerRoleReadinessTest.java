package io.github.iy88.project2.runtime;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

import io.github.iy88.project2.runtime.outbox.SchedulerOutboxPublisher;
import org.junit.jupiter.api.Test;

class SchedulerRoleReadinessTest {
    @Test
    void requiresBothHeldLockAndReadyListenerAndPublisher() {
        var lock = mock(SchedulerLock.class);
        var publisher = mock(SchedulerOutboxPublisher.class);
        var readiness = new SchedulerRoleReadiness(lock, publisher);
        when(lock.checkLock()).thenReturn(true);
        when(publisher.ready()).thenReturn(true);
        assertThat(readiness.ready()).isTrue();

        when(publisher.ready()).thenReturn(false);
        assertThat(readiness.ready()).isFalse();

        when(publisher.ready()).thenReturn(true);
        when(lock.checkLock()).thenReturn(false);
        assertThat(readiness.ready()).isFalse();
    }

    @Test
    void failsClosedWhenLockOrPublisherReadinessThrows() {
        var lock = mock(SchedulerLock.class);
        var publisher = mock(SchedulerOutboxPublisher.class);
        var readiness = new SchedulerRoleReadiness(lock, publisher);
        when(lock.checkLock()).thenThrow(new IllegalStateException("lock check failed")).thenReturn(true);
        assertThat(readiness.ready()).isFalse();

        when(publisher.ready()).thenThrow(new IllegalStateException("broker unavailable"));
        assertThat(readiness.ready()).isFalse();
    }
}
