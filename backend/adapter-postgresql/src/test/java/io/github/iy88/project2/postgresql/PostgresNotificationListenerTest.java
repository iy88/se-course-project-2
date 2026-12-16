package io.github.iy88.project2.postgresql;

import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

import java.sql.Connection;
import java.sql.Statement;
import java.time.Duration;
import java.util.Map;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;

import javax.sql.DataSource;

import org.junit.jupiter.api.Test;
import org.postgresql.PGConnection;
import org.postgresql.PGNotification;

class PostgresNotificationListenerTest {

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

        try (var listener = new PostgresNotificationListener(dataSource,
                Map.of(PostgresNotificationChannels.OUTBOX, handled::countDown), listening::countDown)) {
            listener.start();
            org.assertj.core.api.Assertions.assertThat(listener.awaitReady(Duration.ofSeconds(2))).isTrue();
            org.assertj.core.api.Assertions.assertThat(listening.await(2, TimeUnit.SECONDS)).isTrue();
            org.assertj.core.api.Assertions.assertThat(handled.await(2, TimeUnit.SECONDS)).isTrue();
        }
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
}
