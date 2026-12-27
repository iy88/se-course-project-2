package io.github.iy88.project2.postgresql;

import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.times;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

import java.sql.Connection;
import java.sql.SQLException;
import java.sql.Statement;
import java.time.Duration;
import java.time.Instant;
import java.util.Map;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;

import javax.sql.DataSource;

import jakarta.persistence.EntityManager;
import org.hibernate.Session;
import org.junit.jupiter.api.Test;
import org.springframework.transaction.support.TransactionSynchronizationManager;
import org.postgresql.PGConnection;
import org.postgresql.PGNotification;

class PostgresNotificationListenerTest {

    @Test
    void coalescesOutboxWakesOnlyUntilCommitOrSavepointRollback() {
        var entities = mock(EntityManager.class);
        var session = mock(Session.class);
        when(entities.unwrap(Session.class)).thenReturn(session);
        var notifications = new PostgresOutboxNotification(entities);
        TransactionSynchronizationManager.setActualTransactionActive(true);
        try {
            TransactionSynchronizationManager.initSynchronization();
            notifications.outboxChanged();
            notifications.outboxChanged();
            verify(session).doWork(any());
            TransactionSynchronizationManager.getSynchronizations().forEach(s -> s.savepointRollback(new Object()));
            notifications.outboxChanged();
            notifications.outboxChanged();
            verify(session, times(2)).doWork(any());
            TransactionSynchronizationManager.clearSynchronization();
            TransactionSynchronizationManager.initSynchronization();
            notifications.outboxChanged();
            verify(session, times(3)).doWork(any());
        } finally {
            TransactionSynchronizationManager.clear();
        }
    }

    @Test
    void listensOnDedicatedConnectionAndDispatchesNamedChannels() throws Exception {
        var dataSource = mock(DataSource.class);
        var connection = mock(Connection.class);
        var statement = mock(Statement.class);
        var postgres = mock(PGConnection.class);
        var notification = mock(PGNotification.class);
        var handled = new CountDownLatch(1);
        var listening = new CountDownLatch(1);
        when(dataSource.getConnection()).thenReturn(connection);
        when(connection.createStatement()).thenReturn(statement);
        when(connection.unwrap(PGConnection.class)).thenReturn(postgres);
        when(notification.getName()).thenReturn(PostgresNotificationChannels.OUTBOX);
        when(postgres.getNotifications(1_000)).thenReturn(
                new PGNotification[] {notification}, new PGNotification[0]);

        var listener = new PostgresNotificationListener(dataSource,
                Map.of(PostgresNotificationChannels.OUTBOX, handled::countDown), listening::countDown);
        try (listener) {
            listener.start();
            org.assertj.core.api.Assertions.assertThat(listener.awaitReady(Duration.ofSeconds(2))).isTrue();
            assertThat(listening.await(2, TimeUnit.SECONDS)).isTrue();
            assertThat(listener.isListening()).isTrue();
            assertThat(handled.await(2, TimeUnit.SECONDS)).isTrue();
        }
        assertThat(listener.isListening()).isFalse();
        verify(statement).execute("LISTEN " + PostgresNotificationChannels.OUTBOX);
    }

    @Test
    void rejectsUnsafeOrEmptyChannelConfiguration() {
        var dataSource = mock(DataSource.class);
        assertThatThrownBy(() -> new PostgresNotificationListener(dataSource, Map.of()))
                .isInstanceOf(IllegalArgumentException.class);
        assertThatThrownBy(() -> new PostgresNotificationListener(dataSource, Map.of("bad-channel", () -> { })))
                .isInstanceOf(IllegalArgumentException.class);
    }

    @Test
    void reportsNotListeningWhileTheConnectionIsBrokenUntilReconnected() throws Exception {
        var dataSource = mock(DataSource.class);
        var firstConnection = mock(Connection.class);
        var secondConnection = mock(Connection.class);
        var firstStatement = mock(Statement.class);
        var secondStatement = mock(Statement.class);
        var firstPostgres = mock(PGConnection.class);
        var secondPostgres = mock(PGConnection.class);
        when(dataSource.getConnection()).thenReturn(firstConnection, secondConnection);
        when(firstConnection.createStatement()).thenReturn(firstStatement);
        when(secondConnection.createStatement()).thenReturn(secondStatement);
        when(firstConnection.unwrap(PGConnection.class)).thenReturn(firstPostgres);
        when(secondConnection.unwrap(PGConnection.class)).thenReturn(secondPostgres);
        when(firstPostgres.getNotifications(1_000)).thenThrow(new SQLException("connection lost"));
        when(secondPostgres.getNotifications(1_000)).thenReturn(new PGNotification[0]);
        var reconnected = new CountDownLatch(1);
        var starts = new java.util.concurrent.atomic.AtomicInteger();

        var listener = new PostgresNotificationListener(dataSource,
                Map.of(PostgresNotificationChannels.OUTBOX, () -> { }), () -> {
                    if (starts.incrementAndGet() == 2) {
                        reconnected.countDown();
                    }
                });
        try {
            listener.start();
            assertThat(listener.awaitReady(Duration.ofSeconds(2))).isTrue();
            Instant deadline = Instant.now().plusSeconds(1);
            while (listener.isListening() && Instant.now().isBefore(deadline)) {
                Thread.sleep(10);
            }
            assertThat(listener.isListening()).isFalse();
            assertThat(reconnected.await(3, TimeUnit.SECONDS)).isTrue();
            assertThat(listener.isListening()).isTrue();
        } finally {
            listener.close();
        }
        assertThat(listener.isListening()).isFalse();
    }
}
