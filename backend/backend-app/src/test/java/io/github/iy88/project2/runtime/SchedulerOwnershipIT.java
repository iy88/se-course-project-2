package io.github.iy88.project2.runtime;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import io.github.iy88.project2.core.async.message.MessageEnvelope;
import io.github.iy88.project2.core.async.message.MessageEnvelopeCodec;
import io.github.iy88.project2.core.async.message.MessageIntent;
import io.github.iy88.project2.core.async.message.MessageKind;
import io.github.iy88.project2.core.async.message.MessagePublisher;
import io.github.iy88.project2.core.async.outbox.OutboxPublishLauncher;
import io.github.iy88.project2.core.async.outbox.OutboxPublisher;
import io.github.iy88.project2.core.async.outbox.OutboxOwnership;
import io.github.iy88.project2.core.async.outbox.PublishOutcome;
import io.github.iy88.project2.postgresql.JpaOutboxStore;
import io.github.iy88.project2.postgresql.JpaRuntimeStateStore;
import io.github.iy88.project2.postgresql.PostgresOutboxNotification;
import io.github.iy88.project2.runtime.outbox.SchedulerOutboxRouteRegistry;
import jakarta.persistence.EntityManagerFactory;
import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Clock;
import java.time.Instant;
import java.util.List;
import java.util.Properties;
import java.util.UUID;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;
import java.util.function.BooleanSupplier;
import org.flywaydb.core.Flyway;
import org.hibernate.jpa.HibernatePersistenceProvider;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.condition.EnabledIfSystemProperty;
import org.postgresql.ds.PGSimpleDataSource;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.orm.jpa.JpaTransactionManager;
import org.springframework.orm.jpa.LocalContainerEntityManagerFactoryBean;
import org.springframework.orm.jpa.SharedEntityManagerCreator;
import org.springframework.orm.jpa.vendor.HibernateJpaVendorAdapter;
import org.springframework.transaction.support.TransactionTemplate;

/** Real PostgreSQL regressions for scheduler lock loss during publication and confirmation. */
@EnabledIfSystemProperty(named = "it.dbInitEnvFile", matches = ".+")
class SchedulerOwnershipIT {
    private static final long NO_MONITOR_MS = 3_600_000L;
    private static final Instant NOW = Instant.parse("2026-12-20T08:00:00Z");

    @Test
    void headsAndConfirmationRespectRouteEpochAndPendingState() throws Exception {
        try (var fixture = Fixture.create();
                var factory = entityManagerFactory(fixture.source);
                var lock = new SchedulerLock(fixture.source, NO_MONITOR_MS, () -> { })) {
            lock.start();
            var outbox = outbox(factory, lock);
            var route = SchedulerOutboxRouteRegistry.ACCOUNT_EMAIL_VERIFICATION;
            var empty = SchedulerOutboxRouteRegistry.COURSE_SEARCH;
            UUID first = enqueue(factory, outbox, fixture.epoch);
            UUID second = enqueue(factory, outbox, fixture.epoch);
            UUID third = enqueue(factory, outbox, fixture.epoch);
            UUID foreign = enqueue(factory, outbox, UUID.randomUUID());
            var ids = List.of(first, second, third, foreign);
            assertThat(outbox.pendingHeads(fixture.epoch, List.of(empty))).isEmpty();
            assertThat(outbox.pendingHeads(fixture.epoch, List.of(empty, route)))
                    .containsOnlyKeys(route).containsEntry(route, NOW.minusSeconds(1));
            assertThat(outbox.recordConfirmed(first, fixture.epoch, NOW)).isTrue();
            assertThat(outbox.confirmBatch(ids, fixture.epoch, NOW)).isEqualTo(2);
            assertThat(outbox.confirmBatch(ids, fixture.epoch, NOW)).isZero();
            assertThat(outbox.pendingHeads(fixture.epoch, List.of(route))).isEmpty();
            assertThat(publishState(fixture.jdbc, foreign)).isEqualTo("PENDING");
        }
    }

    @Test
    void statementFailureRollsBackWithoutLosingTheSchedulerLock() throws Exception {
        try (var fixture = Fixture.create();
                var lock = new SchedulerLock(fixture.source, NO_MONITOR_MS, () -> { })) {
            lock.start();
            assertThatThrownBy(() -> lock.inOwnedTransaction(connection -> {
                try (var statement = connection.createStatement()) {
                    return statement.execute("SELECT 1 / 0");
                }
            })).isInstanceOf(IllegalStateException.class).hasCauseInstanceOf(java.sql.SQLException.class);
            assertThat(lock.checkLock()).isTrue();
            boolean committed = lock.inOwnedTransaction(connection -> !connection.getAutoCommit());
            assertThat(committed).isTrue();
        }
    }

    @Test
    void disconnectedOldSchedulerDoesNotStartPublishingAfterNewSchedulerTakesTheLock() throws Exception {
        var fixture = Fixture.create();
        try {
            var latch = new CountDownLatch(1);
            var oldLock = new SchedulerLock(fixture.source, NO_MONITOR_MS, latch::countDown);
            var newLock = new SchedulerLock(fixture.source, NO_MONITOR_MS, () -> { });
            oldLock.start();
            try (var factory = entityManagerFactory(fixture.source)) {
                var runtime = runtimeStore(factory);
                var outbox = outbox(factory, oldLock);
                UUID messageId = enqueue(factory, outbox, fixture.epoch);
                disconnect(fixture);
                startWithRetry(newLock);
                var delivered = new CopyOnWriteArrayList<UUID>();
                MessagePublisher transport = (envelope, body) -> {
                    delivered.add(envelope.messageId());
                    return PublishOutcome.CONFIRMED;
                };
                var publisher = new OutboxPublisher(outbox, transport, new MessageEnvelopeCodec(), oldLock);
                try (var launcher = new OutboxPublishLauncher(outbox, publisher, runtime,
                        Clock.systemUTC(), List.of(SchedulerOutboxRouteRegistry.ACCOUNT_EMAIL_VERIFICATION),
                        20, oldLock)) {
                    launcher.start();
                    launcher.recoverNow();
                    launcher.signalChanged();
                    Thread.sleep(250);
                    assertThat(delivered).isEmpty();
                    assertThat(publishState(fixture.jdbc, messageId)).isEqualTo("PENDING");
                }
                assertThat(latch.await(2, TimeUnit.SECONDS)).isTrue();
            } finally {
                oldLock.close();
                newLock.close();
            }
        } finally {
            fixture.close();
        }
    }

    @Test
    void disconnectedOldSchedulerCannotConfirmOrFailAfterNewSchedulerTakesTheLock() throws Exception {
        var fixture = Fixture.create();
        try {
            var latch = new CountDownLatch(1);
            var oldLock = new SchedulerLock(fixture.source, NO_MONITOR_MS, latch::countDown);
            var newLock = new SchedulerLock(fixture.source, NO_MONITOR_MS, () -> { });
            oldLock.start();
            try (var factory = entityManagerFactory(fixture.source)) {
                var oldOutbox = outbox(factory, oldLock);
                var newOutbox = outbox(factory, newLock);
                UUID messageId = enqueue(factory, oldOutbox, fixture.epoch);
                disconnect(fixture);
                startWithRetry(newLock);

                assertThat(oldOutbox.recordConfirmed(messageId, fixture.epoch, NOW)).isFalse();
                assertThat(oldOutbox.recordFailure(messageId, fixture.epoch, "LATE", NOW.plusSeconds(5))).isFalse();
                assertThat(publishState(fixture.jdbc, messageId)).isEqualTo("PENDING");
                assertThat(publishAttempts(fixture.jdbc, messageId)).isZero();
                assertThat(latch.await(2, TimeUnit.SECONDS)).isTrue();

                assertThat(newOutbox.recordConfirmed(messageId, fixture.epoch, NOW)).isTrue();
                assertThat(publishState(fixture.jdbc, messageId)).isEqualTo("CONFIRMED");
            } finally {
                oldLock.close();
                newLock.close();
            }
        } finally {
            fixture.close();
        }
    }

    @Test
    void takeoverWaitsForAnInFlightBrokerSendAfterTheOwnerSessionDisconnects() throws Exception {
        try (var fixture = Fixture.create();
                var oldLock = new SchedulerLock(fixture.source, NO_MONITOR_MS, () -> { });
                var newLock = new SchedulerLock(fixture.source, NO_MONITOR_MS, () -> { })) {
            oldLock.start();
            assertThatThrownBy(() -> oldLock.publish(() -> {
                disconnect(fixture);
                assertThatThrownBy(newLock::start)
                        .isInstanceOf(IllegalStateException.class)
                        .hasMessageContaining("already held");
                return PublishOutcome.CONFIRMED;
            })).isInstanceOf(OutboxOwnership.OwnershipLostException.class);
            newLock.start();
            assertThat(newLock.checkLock()).isTrue();
        }
    }

    @Test
    void oldSchedulerCannotDequeuePublishOrWriteBackAfterNewSchedulerTakesOver() throws Exception {
        var fixture = Fixture.create();
        try {
            var oldLock = new SchedulerLock(fixture.source, NO_MONITOR_MS, () -> { });
            var newLock = new SchedulerLock(fixture.source, NO_MONITOR_MS, () -> { });
            oldLock.start();
            try (var factory = entityManagerFactory(fixture.source)) {
                var oldOutbox = outbox(factory, oldLock);
                var newOutbox = outbox(factory, newLock);
                UUID messageId = enqueue(factory, oldOutbox, fixture.epoch);
                var oldDelivered = new CopyOnWriteArrayList<UUID>();
                MessagePublisher oldTransport = (envelope, body) -> {
                    oldDelivered.add(envelope.messageId());
                    disconnect(fixture);
                    assertThatThrownBy(newLock::start)
                            .isInstanceOf(IllegalStateException.class)
                            .hasMessageContaining("already held");
                    return PublishOutcome.CONFIRMED;
                };
                var oldPublisher = new OutboxPublisher(oldOutbox, oldTransport,
                        new MessageEnvelopeCodec(), oldLock);

                assertThatThrownBy(() -> oldPublisher.publishDue(fixture.epoch,
                        SchedulerOutboxRouteRegistry.ACCOUNT_EMAIL_VERIFICATION, 20, NOW))
                        .isInstanceOf(OutboxOwnership.OwnershipLostException.class);
                assertThat(oldDelivered).containsExactly(messageId);
                assertThat(publishState(fixture.jdbc, messageId)).isEqualTo("PENDING");
                assertThat(oldOutbox.recordConfirmed(messageId, fixture.epoch, NOW)).isFalse();
                assertThatThrownBy(() -> oldOutbox.due(fixture.epoch,
                        SchedulerOutboxRouteRegistry.ACCOUNT_EMAIL_VERIFICATION, 20, NOW))
                        .isInstanceOf(OutboxOwnership.OwnershipLostException.class);
                assertThatThrownBy(() -> oldOutbox.nextPendingAt(fixture.epoch,
                        SchedulerOutboxRouteRegistry.ACCOUNT_EMAIL_VERIFICATION))
                        .isInstanceOf(OutboxOwnership.OwnershipLostException.class);

                startWithRetry(newLock);
                var newDelivered = new CopyOnWriteArrayList<UUID>();
                var newPublisher = new OutboxPublisher(newOutbox, (envelope, body) -> {
                    newDelivered.add(envelope.messageId());
                    return PublishOutcome.CONFIRMED;
                }, new MessageEnvelopeCodec(), newLock);
                assertThat(newPublisher.publishDue(fixture.epoch,
                        SchedulerOutboxRouteRegistry.ACCOUNT_EMAIL_VERIFICATION, 20, NOW))
                        .isEqualTo(new OutboxPublisher.BatchResult(1, 0));
                assertThat(newDelivered).containsExactly(messageId);
                assertThat(publishState(fixture.jdbc, messageId)).isEqualTo("CONFIRMED");
            } finally {
                oldLock.close();
                newLock.close();
            }
        } finally {
            fixture.close();
        }
    }

    private static void disconnect(Fixture fixture) {
        Integer pid = fixture.jdbc.queryForObject("""
                SELECT pid
                FROM pg_locks
                WHERE locktype = 'advisory' AND objsubid = 2 AND granted
                  AND classid::text = ? AND objid::text = ?
                  AND database = (SELECT oid FROM pg_database WHERE datname = current_database())
                LIMIT 1
                """, Integer.class, Integer.toString(SchedulerLock.LOCK_CLASS_ID),
                Integer.toString(SchedulerLock.LOCK_OBJECT_ID));
        assertThat(pid).as("scheduler lock backend pid").isNotNull();
        assertThat(fixture.jdbc.queryForObject("SELECT pg_terminate_backend(?)", Boolean.class, pid)).isTrue();
        await("lock backend released", () -> fixture.jdbc.queryForObject("""
                SELECT count(*) FROM pg_locks
                WHERE locktype = 'advisory' AND objsubid = 2 AND granted
                  AND classid::text = ? AND objid::text = ?
                  AND database = (SELECT oid FROM pg_database WHERE datname = current_database())
                """, Integer.class, Integer.toString(SchedulerLock.LOCK_CLASS_ID),
                Integer.toString(SchedulerLock.LOCK_OBJECT_ID)) == 0);
    }

    private static void startWithRetry(SchedulerLock lock) throws InterruptedException {
        Instant deadline = Instant.now().plusSeconds(5);
        while (true) {
            try {
                lock.start();
                return;
            } catch (IllegalStateException busy) {
                if (Instant.now().isAfter(deadline)) {
                    throw busy;
                }
                Thread.sleep(50);
            }
        }
    }

    private static UUID enqueue(EntityManagerFactory factory, JpaOutboxStore outbox, UUID epoch) {
        UUID messageId = UUID.randomUUID();
        UUID eventId = UUID.randomUUID();
        var route = SchedulerOutboxRouteRegistry.ACCOUNT_EMAIL_VERIFICATION;
        var envelope = new MessageEnvelope(messageId, epoch, MessageKind.TASK, "1", "test",
                "scheduler-ownership-it", eventId, 1, eventId, route.destination(), route.routingKey(), 1,
                eventId.toString(), null, null);
        var transactions = new TransactionTemplate(new JpaTransactionManager(factory));
        transactions.executeWithoutResult(status ->
                outbox.persist(new MessageIntent(envelope, eventId.toString(), NOW.minusSeconds(1))));
        return messageId;
    }

    private static JpaOutboxStore outbox(EntityManagerFactory factory, SchedulerLock ownership) {
        var manager = new JpaTransactionManager(factory);
        var entities = SharedEntityManagerCreator.createSharedEntityManager(factory);
        return new JpaOutboxStore(entities, new PostgresOutboxNotification(entities), manager, ownership);
    }

    private static JpaRuntimeStateStore runtimeStore(EntityManagerFactory factory) {
        return new JpaRuntimeStateStore(SharedEntityManagerCreator.createSharedEntityManager(factory));
    }

    private static String publishState(JdbcTemplate jdbc, UUID messageId) {
        return jdbc.queryForObject("SELECT publish_state FROM public.async_outbox WHERE message_id = ?",
                String.class, messageId);
    }

    private static int publishAttempts(JdbcTemplate jdbc, UUID messageId) {
        Integer attempts = jdbc.queryForObject(
                "SELECT publish_attempts FROM public.async_outbox WHERE message_id = ?", Integer.class, messageId);
        return attempts == null ? 0 : attempts;
    }

    private static void await(String description, BooleanSupplier condition) {
        long deadline = System.nanoTime() + TimeUnit.SECONDS.toNanos(5);
        while (System.nanoTime() < deadline) {
            if (condition.getAsBoolean()) {
                return;
            }
            try {
                Thread.sleep(25);
            } catch (InterruptedException interrupted) {
                Thread.currentThread().interrupt();
                throw new IllegalStateException("Interrupted while waiting for " + description, interrupted);
            }
        }
        throw new AssertionError("Timed out waiting for " + description);
    }

    private static EntityManagerFactory entityManagerFactory(PGSimpleDataSource source) {
        var factory = new LocalContainerEntityManagerFactoryBean();
        factory.setDataSource(source);
        factory.setPersistenceProvider(new HibernatePersistenceProvider());
        factory.setPackagesToScan("io.github.iy88.project2.postgresql");
        factory.setJpaVendorAdapter(new HibernateJpaVendorAdapter());
        factory.setJpaPropertyMap(java.util.Map.of(
                "hibernate.hbm2ddl.auto", "none",
                "hibernate.connection.provider_disables_autocommit", "false"));
        factory.afterPropertiesSet();
        return factory.getObject();
    }

    private static final class Fixture implements AutoCloseable {
        private final PGSimpleDataSource source;
        private final JdbcTemplate jdbc;
        private final UUID epoch;
        private final JdbcTemplate adminJdbc;
        private final String database;

        private Fixture(PGSimpleDataSource source, JdbcTemplate jdbc, UUID epoch,
                JdbcTemplate adminJdbc, String database) {
            this.source = source;
            this.jdbc = jdbc;
            this.epoch = epoch;
            this.adminJdbc = adminJdbc;
            this.database = database;
        }

        static Fixture create() throws IOException {
            var admin = AdminSettings.load(Path.of(System.getProperty("it.dbInitEnvFile")));
            String database = "scheduler_ownership_it_" + UUID.randomUUID().toString().replace("-", "");
            var adminJdbc = new JdbcTemplate(admin.source(admin.database()));
            adminJdbc.execute("CREATE DATABASE " + database);
            var source = admin.source(database);
            Flyway.configure().dataSource(source).defaultSchema("public").load().migrate();
            var jdbc = new JdbcTemplate(source);
            UUID epoch = UUID.randomUUID();
            jdbc.update("""
                    INSERT INTO public.async_runtime_state (singleton, gate_state, recovery_epoch, topology_version)
                    VALUES (true, 'OPEN', ?, 'scheduler-ownership-it')
                    """, epoch);
            return new Fixture(source, jdbc, epoch, adminJdbc, database);
        }

        @Override
        public void close() {
            adminJdbc.execute("DROP DATABASE IF EXISTS " + database + " WITH (FORCE)");
        }
    }

    private record AdminSettings(String url, String username, String password) {
        static AdminSettings load(Path file) throws IOException {
            var properties = new Properties();
            try (var reader = Files.newBufferedReader(file)) {
                properties.load(reader);
            }
            if (!"dev".equals(properties.getProperty("APP_ENV"))) {
                throw new IllegalArgumentException("The PostgreSQL integration file must set APP_ENV=dev");
            }
            return new AdminSettings(required(properties, "DATABASE_URL"),
                    required(properties, "DATABASE_USERNAME"),
                    required(properties, "DATABASE_PASSWORD"));
        }

        String database() {
            return url.substring(url.lastIndexOf('/') + 1);
        }

        PGSimpleDataSource source(String targetDatabase) {
            int slash = url.lastIndexOf('/');
            var source = new PGSimpleDataSource();
            source.setUrl(url.substring(0, slash + 1) + targetDatabase);
            source.setUser(username);
            source.setPassword(password);
            return source;
        }

        private static String required(Properties properties, String key) {
            String value = properties.getProperty(key);
            if (value == null || value.isBlank()) {
                throw new IllegalArgumentException(key + " is required");
            }
            return value;
        }
    }
}
