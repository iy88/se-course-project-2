package io.github.iy88.project2.runtime;

import java.sql.Connection;
import java.sql.PreparedStatement;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.util.Objects;
import java.util.concurrent.Executors;
import java.util.concurrent.ScheduledExecutorService;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicBoolean;
import javax.sql.DataSource;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

final class SchedulerLock implements AutoCloseable {
    private static final Logger LOG = LoggerFactory.getLogger(SchedulerLock.class);
    // The first key is ASCII "P2SC" in PostgreSQL's two-integer advisory lock space.
    static final int LOCK_CLASS_ID = 0x50325343;
    static final int LOCK_OBJECT_ID = 1;
    private static final String ACQUIRE_SQL = "SELECT pg_try_advisory_lock(?, ?)";
    private static final String HELD_SQL = """
            SELECT EXISTS (
                SELECT 1
                FROM pg_locks
                WHERE locktype = 'advisory'
                  AND pid = pg_backend_pid()
                  AND objsubid = 2
                  AND classid::text = ?
                  AND objid::text = ?
                  AND granted
            )
            """;

    private final DataSource dataSource;
    private final long checkIntervalMs;
    private final Runnable shutdownAction;
    private final Object monitor = new Object();
    private final AtomicBoolean lost = new AtomicBoolean();
    private final AtomicBoolean closed = new AtomicBoolean();
    private Connection connection;
    private ScheduledExecutorService monitorExecutor;
    private boolean started;

    SchedulerLock(DataSource dataSource, long checkIntervalMs, Runnable shutdownAction) {
        if (checkIntervalMs <= 0L) {
            throw new IllegalArgumentException("SCHEDULER_LOCK_CHECK_INTERVAL_MS must be positive");
        }
        this.dataSource = Objects.requireNonNull(dataSource, "dataSource");
        this.checkIntervalMs = checkIntervalMs;
        this.shutdownAction = Objects.requireNonNull(shutdownAction, "shutdownAction");
    }

    void start() {
        synchronized (monitor) {
            if (started) {
                return;
            }
            if (closed.get()) {
                throw new IllegalStateException("Scheduler lock is closed");
            }
            Connection acquired = null;
            try {
                acquired = dataSource.getConnection();
                if (acquired == null) {
                    throw new IllegalStateException("Database connection is unavailable for the scheduler lock");
                }
                acquired.setAutoCommit(true);
                if (!tryAcquire(acquired)) {
                    throw new IllegalStateException("Scheduler database lock is already held by another instance");
                }
                connection = acquired;
                monitorExecutor = Executors.newSingleThreadScheduledExecutor(runnable -> {
                    Thread thread = new Thread(runnable, "scheduler-lock-monitor");
                    thread.setDaemon(true);
                    return thread;
                });
                monitorExecutor.scheduleWithFixedDelay(this::checkAndReport, checkIntervalMs, checkIntervalMs,
                        TimeUnit.MILLISECONDS);
                started = true;
            } catch (SQLException failure) {
                cleanupFailedStartLocked(acquired);
                throw new IllegalStateException("Could not acquire scheduler database lock", failure);
            } catch (RuntimeException failure) {
                cleanupFailedStartLocked(acquired);
                throw failure;
            }
        }
    }

    private void cleanupFailedStartLocked(Connection acquired) {
        connection = null;
        started = false;
        if (monitorExecutor != null) {
            monitorExecutor.shutdownNow();
            monitorExecutor = null;
        }
        closeQuietly(acquired);
    }

    boolean checkLock() {
        boolean held = false;
        synchronized (monitor) {
            if (connection != null && started) {
                try {
                    held = connection.isValid(2) && lockStillHeld(connection);
                } catch (SQLException | RuntimeException failure) {
                    held = false;
                }
                if (!held) {
                    closeConnectionLocked();
                }
            }
        }
        if (!held) {
            reportLost();
        }
        return held;
    }

    private void checkAndReport() {
        if (closed.get() || lost.get()) {
            return;
        }
        checkLock();
    }

    private void reportLost() {
        if (closed.get() || !started || !lost.compareAndSet(false, true)) {
            return;
        }
        LOG.error("Scheduler database lock was lost; shutting down");
        stopMonitor();
        Thread shutdown = new Thread(shutdownAction, "scheduler-lock-shutdown");
        shutdown.setDaemon(true);
        shutdown.start();
    }

    private static boolean tryAcquire(Connection connection) throws SQLException {
        try (PreparedStatement statement = connection.prepareStatement(ACQUIRE_SQL)) {
            statement.setQueryTimeout(2);
            statement.setInt(1, LOCK_CLASS_ID);
            statement.setInt(2, LOCK_OBJECT_ID);
            try (ResultSet result = statement.executeQuery()) {
                return result.next() && result.getBoolean(1);
            }
        }
    }

    private static boolean lockStillHeld(Connection connection) throws SQLException {
        try (PreparedStatement statement = connection.prepareStatement(HELD_SQL)) {
            statement.setQueryTimeout(2);
            statement.setString(1, Integer.toString(LOCK_CLASS_ID));
            statement.setString(2, Integer.toString(LOCK_OBJECT_ID));
            try (ResultSet result = statement.executeQuery()) {
                return result.next() && result.getBoolean(1);
            }
        }
    }

    private void closeConnectionLocked() {
        Connection current = connection;
        connection = null;
        closeQuietly(current);
    }

    private void stopMonitor() {
        synchronized (monitor) {
            if (monitorExecutor != null) {
                monitorExecutor.shutdownNow();
                monitorExecutor = null;
            }
        }
    }

    @Override
    public void close() {
        if (!closed.compareAndSet(false, true)) {
            return;
        }
        synchronized (monitor) {
            started = false;
            closeConnectionLocked();
            if (monitorExecutor != null) {
                monitorExecutor.shutdownNow();
                monitorExecutor = null;
            }
        }
    }

    private static void closeQuietly(Connection connection) {
        if (connection == null) {
            return;
        }
        try {
            connection.close();
        } catch (SQLException | RuntimeException failure) {
            LOG.debug("Failed to close scheduler lock connection", failure);
        }
    }
}
