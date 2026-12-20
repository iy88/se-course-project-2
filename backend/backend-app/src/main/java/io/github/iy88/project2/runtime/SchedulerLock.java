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
import io.github.iy88.project2.core.async.outbox.OutboxOwnership;
import io.github.iy88.project2.core.async.outbox.PublishOutcome;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

public final class SchedulerLock implements OutboxOwnership, AutoCloseable {
    private static final Logger LOG = LoggerFactory.getLogger(SchedulerLock.class);
    // The first key is ASCII "P2MQ" in PostgreSQL's two-integer advisory lock space.
    static final int LOCK_CLASS_ID = 0x50324D51;
    static final int LOCK_OBJECT_ID = 1;
    private static final int PUBLISH_HANDOFF_KEY = 2;
    private static final String ACQUIRE_SQL = """
            SELECT CASE WHEN pg_try_advisory_xact_lock(?, ?)
                THEN pg_try_advisory_lock(?, ?) ELSE false END
            """;
    private static final String PUBLISH_GUARD_SQL = "SELECT pg_try_advisory_xact_lock_shared(?, ?)";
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

    @Override
    public void requireOwned() {
        if (closed.get() || lost.get()) {
            throw new OwnershipLostException("Scheduler lock is not owned");
        }
        boolean lostDetected = false;
        synchronized (monitor) {
            if (closed.get() || lost.get() || !started || connection == null) {
                throw new OwnershipLostException("Scheduler lock is not owned");
            }
            try {
                if (!connection.isValid(2) || !lockStillHeld(connection)) {
                    closeConnectionLocked();
                    lostDetected = true;
                }
            } catch (SQLException | RuntimeException failure) {
                LOG.debug("Failed to prove scheduler lock ownership", failure);
                closeConnectionLocked();
                lostDetected = true;
            }
        }
        if (lostDetected) {
            reportLost();
            throw new OwnershipLostException("Scheduler database lock was lost");
        }
    }

    @Override
    public PublishOutcome publish(PublishWork work) throws InterruptedException {
        Objects.requireNonNull(work, "work");
        // Keep takeover fenced on a second session even if the owner session disconnects mid-send.
        try (Connection barrier = dataSource.getConnection()) {
            barrier.setAutoCommit(false);
            try {
                if (!tryLock(barrier, PUBLISH_GUARD_SQL, false)) {
                    throw new IllegalStateException("Scheduler publication handoff is in progress");
                }
                requireOwned();
                PublishOutcome outcome = work.send();
                requireOwned();
                return outcome;
            } finally {
                barrier.rollback();
            }
        } catch (SQLException failure) {
            throw new IllegalStateException("Could not guard scheduler broker publication", failure);
        }
    }

    @Override
    public <T> T inOwnedTransaction(OwnedWork<T> work) {
        Objects.requireNonNull(work, "work");
        if (closed.get() || lost.get()) {
            throw new OwnershipLostException("Scheduler lock is not owned");
        }
        synchronized (monitor) {
            if (closed.get() || lost.get() || !started || connection == null) {
                throw new OwnershipLostException("Scheduler lock is not owned");
            }
            try {
                return executeTransaction(connection, work);
            } catch (OwnershipLostException failure) {
                closeConnectionLocked();
                reportLost();
                throw failure;
            }
        }
    }

    private static <T> T executeTransaction(Connection current, OwnedWork<T> work) {
        try {
            setTransactionMode(current, false);
            T result;
            try {
                if (!lockStillHeld(current)) {
                    throw new OwnershipLostException("Scheduler database lock was lost");
                }
                result = work.execute(current);
                current.commit();
            } catch (SQLException | RuntimeException | Error failure) {
                recoverTransaction(current, failure);
                throw failure;
            }
            setTransactionMode(current, true);
            return result;
        } catch (SQLException failure) {
            throw new IllegalStateException("Scheduler-owned transaction failed", failure);
        }
    }

    private static void recoverTransaction(Connection current, Throwable failure) {
        try {
            // PostgreSQL rejects ownership queries until an aborted transaction is rolled back.
            current.rollback();
            current.setAutoCommit(true);
            if (current.isValid(2) && lockStillHeld(current)) {
                return;
            }
        } catch (SQLException | RuntimeException recoveryFailure) {
            failure.addSuppressed(recoveryFailure);
        }
        throw new OwnershipLostException("Scheduler database lock was lost", failure);
    }

    private static void setTransactionMode(Connection current, boolean autoCommit) {
        try {
            current.setAutoCommit(autoCommit);
        } catch (SQLException | RuntimeException failure) {
            throw new OwnershipLostException("Could not configure scheduler transaction", failure);
        }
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
        return tryLock(connection, ACQUIRE_SQL, true);
    }

    private static boolean tryLock(Connection connection, String sql, boolean acquireOwner) throws SQLException {
        try (PreparedStatement statement = connection.prepareStatement(sql)) {
            statement.setQueryTimeout(2);
            statement.setInt(1, LOCK_CLASS_ID);
            statement.setInt(2, PUBLISH_HANDOFF_KEY);
            if (acquireOwner) {
                statement.setInt(3, LOCK_CLASS_ID);
                statement.setInt(4, LOCK_OBJECT_ID);
            }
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
        if (current == null) {
            return;
        }
        try (PreparedStatement unlock = current.prepareStatement("SELECT pg_advisory_unlock(?, ?)")) {
            unlock.setQueryTimeout(2);
            unlock.setInt(1, LOCK_CLASS_ID);
            unlock.setInt(2, LOCK_OBJECT_ID);
            unlock.execute();
        } catch (SQLException | RuntimeException failure) {
            LOG.debug("Failed to unlock the scheduler session", failure);
            try {
                current.abort(Runnable::run);
            } catch (SQLException | RuntimeException abortFailure) {
                failure.addSuppressed(abortFailure);
            }
        } finally {
            closeQuietly(current);
        }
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
