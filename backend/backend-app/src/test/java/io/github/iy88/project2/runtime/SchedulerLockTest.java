package io.github.iy88.project2.runtime;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.ArgumentMatchers.contains;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.times;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

import java.sql.Connection;
import java.sql.PreparedStatement;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicBoolean;
import javax.sql.DataSource;
import io.github.iy88.project2.core.async.outbox.OutboxOwnership;
import io.github.iy88.project2.core.async.outbox.PublishOutcome;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

class SchedulerLockTest {
    private static final long FAR_FUTURE_MS = 3_600_000L;

    private DataSource dataSource;
    private Connection connection;
    private PreparedStatement acquireStatement;
    private ResultSet acquireResult;
    private PreparedStatement heldStatement;
    private ResultSet heldResult;

    @BeforeEach
    void setUp() throws Exception {
        dataSource = mock(DataSource.class);
        connection = mock(Connection.class);
        acquireStatement = mock(PreparedStatement.class);
        acquireResult = mock(ResultSet.class);
        heldStatement = mock(PreparedStatement.class);
        heldResult = mock(ResultSet.class);
        when(dataSource.getConnection()).thenReturn(connection);
        when(connection.isValid(2)).thenReturn(true);
        when(connection.prepareStatement(contains("pg_try_advisory_lock"))).thenReturn(acquireStatement);
        when(connection.prepareStatement(contains("pg_locks"))).thenReturn(heldStatement);
        when(acquireStatement.executeQuery()).thenReturn(acquireResult);
        when(acquireResult.next()).thenReturn(true);
        when(acquireResult.getBoolean(1)).thenReturn(true);
        when(heldStatement.executeQuery()).thenReturn(heldResult);
        when(heldResult.next()).thenReturn(true);
        when(heldResult.getBoolean(1)).thenReturn(true);
    }

    @Test
    void holdsAdvisoryLockUntilClosed() throws Exception {
        try (var lock = new SchedulerLock(dataSource, FAR_FUTURE_MS, () -> { })) {
            lock.start();
            assertThat(lock.checkLock()).isTrue();
            verify(acquireStatement).setInt(3, SchedulerLock.LOCK_CLASS_ID);
            verify(acquireStatement).setInt(4, SchedulerLock.LOCK_OBJECT_ID);
            lock.close();
            verify(connection).close();
            lock.close();
            verify(connection, times(1)).close();
        }
    }

    @Test
    void refusesToStartWhenAnotherSchedulerHoldsTheLock() throws Exception {
        when(acquireResult.getBoolean(1)).thenReturn(false);
        var lock = new SchedulerLock(dataSource, FAR_FUTURE_MS, () -> { });
        assertThatThrownBy(lock::start)
                .isInstanceOf(IllegalStateException.class)
                .hasMessageContaining("already held");
        verify(connection).close();
        verify(connection, never()).isValid(2);
    }

    @Test
    void reportsAcquisitionConnectionFailureAndClosesConnection() throws Exception {
        when(dataSource.getConnection()).thenThrow(new SQLException("database unavailable"));
        var lock = new SchedulerLock(dataSource, FAR_FUTURE_MS, () -> { });
        assertThatThrownBy(lock::start)
                .isInstanceOf(IllegalStateException.class)
                .hasMessageContaining("Could not acquire")
                .hasCauseInstanceOf(SQLException.class);
    }

    @Test
    void shutsDownWhenTheConnectionIsLost() throws Exception {
        var shuttingDown = new CountDownLatch(1);
        var lock = new SchedulerLock(dataSource, FAR_FUTURE_MS, shuttingDown::countDown);
        lock.start();
        when(connection.isValid(2)).thenReturn(false);
        assertThat(lock.checkLock()).isFalse();
        assertThat(shuttingDown.await(2, TimeUnit.SECONDS)).isTrue();
        verify(connection).close();
        lock.close();
    }

    @Test
    void shutsDownWhenTheAdvisoryLockIsNoLongerHeld() throws Exception {
        var shuttingDown = new AtomicBoolean();
        var latch = new CountDownLatch(1);
        var lock = new SchedulerLock(dataSource, FAR_FUTURE_MS, () -> {
            shuttingDown.set(true);
            latch.countDown();
        });
        lock.start();
        when(heldResult.getBoolean(1)).thenReturn(false);
        assertThat(lock.checkLock()).isFalse();
        assertThat(latch.await(2, TimeUnit.SECONDS)).isTrue();
        assertThat(shuttingDown).isTrue();
        verify(connection).close();
        lock.close();
    }

    @Test
    void rejectsNonPositiveCheckInterval() {
        assertThatThrownBy(() -> new SchedulerLock(dataSource, 0L, () -> { }))
                .hasMessageContaining("SCHEDULER_LOCK_CHECK_INTERVAL_MS");
    }

    @Test
    void ownedTransactionCommitsOnTheLockSession() throws Exception {
        try (var lock = new SchedulerLock(dataSource, FAR_FUTURE_MS, () -> { })) {
            lock.start();
            org.mockito.Mockito.clearInvocations(connection);
            String result = lock.inOwnedTransaction(connection -> {
                assertThat(connection).isSameAs(this.connection);
                return "committed";
            });
            assertThat(result).isEqualTo("committed");
            verify(connection).setAutoCommit(false);
            verify(connection).commit();
            verify(connection).setAutoCommit(true);
        }
    }

    @Test
    void rejectsOwnedTransactionAfterTheLockSessionIsNoLongerHeld() throws Exception {
        var shuttingDown = new CountDownLatch(1);
        var lock = new SchedulerLock(dataSource, FAR_FUTURE_MS, shuttingDown::countDown);
        lock.start();
        when(heldResult.getBoolean(1)).thenReturn(false);

        assertThatThrownBy(() -> lock.inOwnedTransaction(connection -> "never"))
                .isInstanceOf(OutboxOwnership.OwnershipLostException.class);

        verify(connection, never()).commit();
        verify(connection).close();
        assertThat(shuttingDown.await(2, TimeUnit.SECONDS)).isTrue();
        lock.close();
    }

    @Test
    void publishRejectsOwnershipLostDuringBrokerSendAndReleasesHandoffGuard() throws Exception {
        var barrier = mock(Connection.class);
        var guardStatement = mock(PreparedStatement.class);
        var guardResult = mock(ResultSet.class);
        when(barrier.prepareStatement(contains("pg_try_advisory_xact_lock_shared"))).thenReturn(guardStatement);
        when(guardStatement.executeQuery()).thenReturn(guardResult);
        when(guardResult.next()).thenReturn(true);
        when(guardResult.getBoolean(1)).thenReturn(true);
        var shuttingDown = new CountDownLatch(1);
        var lock = new SchedulerLock(dataSource, FAR_FUTURE_MS, shuttingDown::countDown);
        lock.start();
        when(dataSource.getConnection()).thenReturn(barrier);
        when(heldResult.getBoolean(1)).thenReturn(true, false);
        var sent = new AtomicBoolean();

        assertThatThrownBy(() -> lock.publish(() -> {
            sent.set(true);
            return PublishOutcome.CONFIRMED;
        })).isInstanceOf(OutboxOwnership.OwnershipLostException.class);

        assertThat(sent).isTrue();
        verify(barrier).rollback();
        verify(barrier).close();
        assertThat(shuttingDown.await(2, TimeUnit.SECONDS)).isTrue();
        lock.close();
    }
}
