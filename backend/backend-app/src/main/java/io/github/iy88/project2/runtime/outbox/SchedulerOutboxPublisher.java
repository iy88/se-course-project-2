package io.github.iy88.project2.runtime.outbox;

import io.github.iy88.project2.core.async.message.MessageEnvelopeCodec;
import io.github.iy88.project2.core.async.message.MessagePublisher;
import io.github.iy88.project2.core.async.outbox.OutboxPublishLauncher;
import io.github.iy88.project2.core.async.outbox.OutboxPublisher;
import io.github.iy88.project2.core.async.outbox.OutboxStore;
import io.github.iy88.project2.core.async.runtime.RuntimeStateStore;
import io.github.iy88.project2.postgresql.PostgresNotificationChannels;
import io.github.iy88.project2.postgresql.PostgresNotificationListener;
import io.github.iy88.project2.rabbitmq.OutboxRabbitTransport;
import io.github.iy88.project2.rabbitmq.RabbitPublisher;
import java.time.Clock;
import java.util.Map;
import java.util.Objects;
import java.util.concurrent.ScheduledFuture;
import java.util.concurrent.ScheduledThreadPoolExecutor;
import java.util.concurrent.TimeUnit;
import javax.sql.DataSource;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.amqp.rabbit.connection.CachingConnectionFactory;
import org.springframework.boot.context.event.ApplicationReadyEvent;
import org.springframework.context.event.EventListener;

/**
 * Owns the scheduler-role outbox publisher lifecycle. Every committed outbox notification wakes
 * the earliest-due timer, and each LISTEN start or reconnect rescans for missed notifications.
 */
public final class SchedulerOutboxPublisher implements AutoCloseable {
    private static final Logger LOG = LoggerFactory.getLogger(SchedulerOutboxPublisher.class);

    interface NotificationSubscription extends AutoCloseable {
        void start();

        @Override
        void close();
    }

    @FunctionalInterface
    interface NotificationSubscriptionFactory {
        NotificationSubscription open(Runnable onNotification, Runnable onListening);
    }

    private final SchedulerOutboxSettings settings;
    private final OutboxPublishLauncher launcher;
    private final NotificationSubscription notifications;
    private final Runnable connectionCleanup;
    private final Object lifecycleLock = new Object();
    private boolean started;
    private volatile boolean closed;
    private ScheduledFuture<?> periodicRecovery;
    private ScheduledThreadPoolExecutor recoveryExecutor;

    public SchedulerOutboxPublisher(OutboxStore outbox, RuntimeStateStore runtime,
            SchedulerOutboxRouteRegistry routes, SchedulerOutboxSettings settings,
            DataSource dataSource, CachingConnectionFactory publishConnection, Clock clock, Runnable enqueueInvitation) {
        this(outbox, runtime, routes, settings, clock,
                rabbitTransport(publishConnection, settings),
                postgresNotifications(dataSource, enqueueInvitation),
                connectionCleanup(publishConnection));
    }

    SchedulerOutboxPublisher(OutboxStore outbox, RuntimeStateStore runtime,
            SchedulerOutboxRouteRegistry routes, SchedulerOutboxSettings settings, Clock clock,
            MessagePublisher transport, NotificationSubscriptionFactory notificationFactory,
            Runnable connectionCleanup) {
        Objects.requireNonNull(outbox, "outbox");
        Objects.requireNonNull(runtime, "runtime");
        Objects.requireNonNull(routes, "routes");
        this.settings = Objects.requireNonNull(settings, "settings");
        Objects.requireNonNull(clock, "clock");
        Objects.requireNonNull(transport, "transport");
        Objects.requireNonNull(notificationFactory, "notificationFactory");
        this.connectionCleanup = Objects.requireNonNull(connectionCleanup, "connectionCleanup");
        OutboxPublisher publisher = new OutboxPublisher(outbox, transport, new MessageEnvelopeCodec());
        OutboxPublishLauncher createdLauncher = new OutboxPublishLauncher(outbox, publisher, runtime,
                clock, routes.routes(), settings.publishBatchSize());
        NotificationSubscription createdNotifications;
        try {
            createdNotifications = Objects.requireNonNull(
                    notificationFactory.open(this::outboxChanged, this::listening),
                    "notification subscription");
        } catch (RuntimeException failure) {
            createdLauncher.close();
            throw failure;
        }
        this.launcher = createdLauncher;
        this.notifications = createdNotifications;
    }

    /** Starts publication once per process after the application is ready. */
    @EventListener(ApplicationReadyEvent.class)
    public void start() {
        synchronized (lifecycleLock) {
            if (closed || started) {
                return;
            }
            started = true;
            try {
                launcher.start();
                notifications.start();
                schedulePeriodicRecovery();
            } catch (RuntimeException failure) {
                close();
                throw failure;
            }
        }
        // Boot catches up rows committed without a notification before this process started.
        launcher.recoverNow();
    }

    @Override
    public void close() {
        ScheduledFuture<?> scheduled;
        ScheduledThreadPoolExecutor executor;
        synchronized (lifecycleLock) {
            if (closed) {
                return;
            }
            closed = true;
            started = false;
            scheduled = periodicRecovery;
            periodicRecovery = null;
            executor = recoveryExecutor;
            recoveryExecutor = null;
        }
        if (scheduled != null) {
            scheduled.cancel(false);
        }
        if (executor != null) {
            executor.shutdownNow();
            try {
                executor.awaitTermination(1, TimeUnit.SECONDS);
            } catch (InterruptedException interrupted) {
                Thread.currentThread().interrupt();
            }
        }
        RuntimeException failure = null;
        try {
            notifications.close();
        } catch (RuntimeException closeFailure) {
            failure = closeFailure;
        }
        try {
            launcher.close();
        } catch (RuntimeException closeFailure) {
            failure = accumulate(failure, closeFailure);
        }
        try {
            connectionCleanup.run();
        } catch (RuntimeException closeFailure) {
            failure = accumulate(failure, closeFailure);
        }
        if (failure != null) {
            throw failure;
        }
    }

    private void outboxChanged() {
        launcher.signalChanged();
    }

    private void listening() {
        // Notifications sent while LISTEN was disconnected are recovered by rescanning PG.
        launcher.recoverNow();
    }

    private void schedulePeriodicRecovery() {
        if (!settings.periodicRecoveryEnabled()) {
            return;
        }
        var executor = new ScheduledThreadPoolExecutor(1, runnable -> {
            Thread thread = new Thread(runnable, "scheduler-outbox-recovery");
            thread.setDaemon(true);
            return thread;
        });
        executor.setRemoveOnCancelPolicy(true);
        executor.setExecuteExistingDelayedTasksAfterShutdownPolicy(false);
        executor.setContinueExistingPeriodicTasksAfterShutdownPolicy(false);
        recoveryExecutor = executor;
        long interval = settings.recoveryIntervalMs();
        periodicRecovery = executor.scheduleWithFixedDelay(this::runPeriodicRecovery, interval, interval,
                TimeUnit.MILLISECONDS);
    }

    private void runPeriodicRecovery() {
        if (closed) {
            return;
        }
        try {
            launcher.recoverNow();
        } catch (RuntimeException failure) {
            LOG.warn("Scheduled outbox recovery failed and will retry", failure);
        }
    }

    private static RuntimeException accumulate(RuntimeException current, RuntimeException added) {
        if (current == null) {
            return added;
        }
        current.addSuppressed(added);
        return current;
    }

    private static MessagePublisher rabbitTransport(CachingConnectionFactory publishConnection,
            SchedulerOutboxSettings settings) {
        Objects.requireNonNull(settings, "settings");
        Objects.requireNonNull(publishConnection, "publishConnection");
        return new OutboxRabbitTransport(new RabbitPublisher(publishConnection),
                settings.publishConfirmTimeout());
    }

    private static NotificationSubscriptionFactory postgresNotifications(DataSource dataSource, Runnable enqueueInvitation) {
        DataSource required = Objects.requireNonNull(dataSource, "dataSource");
        return (onNotification, onListening) -> new NotificationSubscription() {
            private final PostgresNotificationListener listener = new PostgresNotificationListener(
                    required, Map.of(PostgresNotificationChannels.OUTBOX, onNotification,
                            PostgresNotificationChannels.ADMIN_INVITATION, enqueueInvitation), () -> {
                                onListening.run();
                                enqueueInvitation.run();
                            });

            @Override
            public void start() {
                listener.start();
            }

            @Override
            public void close() {
                listener.close();
            }
        };
    }

    private static Runnable connectionCleanup(CachingConnectionFactory publishConnection) {
        CachingConnectionFactory required = Objects.requireNonNull(publishConnection, "publishConnection");
        return required::destroy;
    }
}
