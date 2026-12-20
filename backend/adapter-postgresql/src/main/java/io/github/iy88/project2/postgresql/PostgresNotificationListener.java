package io.github.iy88.project2.postgresql;

import java.sql.Connection;
import java.sql.SQLException;
import java.sql.Statement;
import java.time.Duration;
import java.util.Map;
import java.util.Objects;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.regex.Pattern;

import javax.sql.DataSource;

import org.postgresql.PGConnection;
import org.postgresql.PGNotification;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

/**
 * Holds dedicated PostgreSQL LISTEN connections open so inserted work wakes its dispatcher without
 * waiting for a polling interval. Periodic jobs remain responsible for recovery and retries.
 */
public final class PostgresNotificationListener implements AutoCloseable {
    private static final Logger LOGGER = LoggerFactory.getLogger(PostgresNotificationListener.class);
    private static final Pattern CHANNEL = Pattern.compile("[a-z_][a-z0-9_]*");
    private static final long RECONNECT_DELAY_MILLIS = 1_000;

    private final DataSource dataSource;
    private final Map<String, Runnable> handlers;
    private final Runnable onListening;
    private final AtomicBoolean running = new AtomicBoolean();
    private final AtomicBoolean listening = new AtomicBoolean();
    private final CountDownLatch ready = new CountDownLatch(1);
    private Thread thread;

    public PostgresNotificationListener(DataSource dataSource, Map<String, Runnable> handlers) {
        this(dataSource, handlers, () -> { });
    }

    public PostgresNotificationListener(DataSource dataSource, Map<String, Runnable> handlers,
            Runnable onListening) {
        this.dataSource = Objects.requireNonNull(dataSource);
        this.handlers = Map.copyOf(handlers);
        this.onListening = Objects.requireNonNull(onListening);
        if (this.handlers.isEmpty() || this.handlers.keySet().stream().anyMatch(channel -> !validChannel(channel))) {
            throw new IllegalArgumentException("PostgreSQL notification channels are invalid");
        }
    }

    public synchronized void start() {
        if (!running.compareAndSet(false, true)) {
            return;
        }
        thread = new Thread(this::listen, "postgres-notification-listener");
        thread.setDaemon(true);
        thread.start();
    }

    public boolean awaitReady(Duration timeout) throws InterruptedException {
        return ready.await(timeout.toMillis(), TimeUnit.MILLISECONDS);
    }

    public boolean isListening() {
        return running.get() && listening.get();
    }

    private void listen() {
        while (running.get()) {
            try (Connection connection = dataSource.getConnection()) {
                connection.setAutoCommit(true);
                try (Statement statement = connection.createStatement()) {
                    for (String channel : handlers.keySet()) {
                        statement.execute("LISTEN " + channel);
                    }
                }
                PGConnection postgres = connection.unwrap(PGConnection.class);
                listening.set(true);
                try {
                    listening();
                    ready.countDown();
                    while (running.get()) {
                        PGNotification[] notifications = postgres.getNotifications(1_000);
                        if (notifications == null) {
                            continue;
                        }
                        for (PGNotification notification : notifications) {
                            dispatch(notification.getName());
                        }
                    }
                } finally {
                    listening.set(false);
                }
            } catch (SQLException | RuntimeException failure) {
                listening.set(false);
                if (running.get()) {
                    LOGGER.warn("PostgreSQL notification listener will reconnect");
                    pause();
                }
            }
        }
    }

    private void listening() {
        try {
            onListening.run();
        } catch (RuntimeException failure) {
            LOGGER.warn("PostgreSQL notification listener callback failed");
        }
    }

    private void dispatch(String channel) {
        Runnable handler = handlers.get(channel);
        if (handler == null) {
            return;
        }
        try {
            handler.run();
        } catch (RuntimeException failure) {
            LOGGER.warn("PostgreSQL notification handler failed for channel {}", channel);
        }
    }

    private void pause() {
        try {
            Thread.sleep(RECONNECT_DELAY_MILLIS);
        } catch (InterruptedException interrupted) {
            Thread.currentThread().interrupt();
        }
    }

    static boolean validChannel(String channel) {
        return channel != null && CHANNEL.matcher(channel).matches();
    }

    @Override
    public synchronized void close() {
        running.set(false);
        listening.set(false);
        if (thread != null) {
            thread.interrupt();
            try {
                thread.join(2_000);
            } catch (InterruptedException interrupted) {
                Thread.currentThread().interrupt();
            }
            thread = null;
        }
    }
}
