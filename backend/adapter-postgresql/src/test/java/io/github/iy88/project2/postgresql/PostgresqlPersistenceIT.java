package io.github.iy88.project2.postgresql;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Instant;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Properties;
import java.util.UUID;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicBoolean;

import io.github.iy88.project2.core.async.consumer.ConsumerReceiptKey;
import io.github.iy88.project2.core.async.message.MessageEnvelope;
import io.github.iy88.project2.core.async.message.MessageEnvelopeCodec;
import io.github.iy88.project2.core.async.message.MessageIntent;
import io.github.iy88.project2.core.async.message.MessageKind;
import io.github.iy88.project2.core.async.outbox.OutboxPublisher;
import io.github.iy88.project2.core.async.outbox.OutboxRecord;
import io.github.iy88.project2.core.async.outbox.OutboxRoute;
import io.github.iy88.project2.core.async.outbox.PublishOutcome;
import jakarta.persistence.EntityManagerFactory;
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

@EnabledIfSystemProperty(named = "it.dbInitEnvFile", matches = ".+")
class PostgresqlPersistenceIT {

    private static final Instant NOW = Instant.parse("2026-12-07T12:00:00Z");

    @Test
    void readsRuntimeStateAndKeepsOutboxAndReceiptAtomicityOnPostgresql() throws Exception {
        var admin = AdminSettings.load(Path.of(System.getProperty("it.dbInitEnvFile")));
        String suffix = UUID.randomUUID().toString().replace("-", "");
        String database = "sk_pg_" + suffix;
        String ownerRole = "sk_pg_owner_" + suffix;
        String appRole = "sk_pg_app_" + suffix;
        String ownerPassword = UUID.randomUUID().toString();
        String appPassword = UUID.randomUUID().toString();
        var adminJdbc = new JdbcTemplate(admin.source(admin.database()));
        try {
            createDatabase(adminJdbc, database, ownerRole, ownerPassword, appRole, appPassword);
            var ownerSource = admin.source(database, ownerRole, ownerPassword);
            new JdbcTemplate(admin.source(database)).execute("CREATE EXTENSION IF NOT EXISTS vector");
            migrate(ownerSource);
            grantApplicationAccess(new JdbcTemplate(ownerSource), appRole);
            var app = new JdbcTemplate(admin.source(database, appRole, appPassword));

            try (EntityManagerFactory factory = entityManagerFactory(admin.source(database, appRole, appPassword))) {
                var manager = new JpaTransactionManager(factory);
                var transactions = new TransactionTemplate(manager);
                var entities = SharedEntityManagerCreator.createSharedEntityManager(factory);
                var runtime = new JpaRuntimeStateStore(entities);
                var outbox = new JpaOutboxStore(entities, new PostgresOutboxNotification(entities), manager);
                var receipts = new JpaConsumerReceiptStore(entities);

                UUID epoch = UUID.randomUUID();
                app.update("""
                        INSERT INTO public.async_runtime_state (singleton, gate_state, recovery_epoch, topology_version)
                        VALUES (true, 'OPEN', ?, 'adapter-it')
                        """, epoch);
                assertThat(runtime.current()).hasValueSatisfying(state -> {
                    assertThat(state.gateState().name()).isEqualTo("OPEN");
                    assertThat(state.recoveryEpoch()).isEqualTo(epoch);
                    assertThat(state.topologyVersion()).isEqualTo("adapter-it");
                });

                var competing = new JdbcTemplate(admin.source(database, appRole, appPassword));
                String lock = "SELECT singleton FROM public.async_runtime_state FOR UPDATE NOWAIT";
                transactions.executeWithoutResult(status -> {
                    assertThat(runtime.lockCurrent().orElseThrow().recoveryEpoch()).isEqualTo(epoch);
                    assertThatThrownBy(() -> competing.queryForObject(lock, Boolean.class))
                            .cause().isInstanceOfSatisfying(java.sql.SQLException.class,
                                    failure -> assertThat(failure.getSQLState()).isEqualTo("55P03"));
                });
                assertThat(competing.queryForObject(lock, Boolean.class)).isTrue();

                assertOutbox(outbox, transactions, app, admin.source(database, appRole, appPassword), epoch);
                assertReceipts(receipts, transactions, app);
            }
        } finally {
            dropDatabase(adminJdbc, database, ownerRole, appRole);
        }
    }

    private static void assertOutbox(JpaOutboxStore outbox, TransactionTemplate transactions, JdbcTemplate app,
            PGSimpleDataSource appSource, UUID epoch) throws InterruptedException {
        var notified = new CountDownLatch(1);
        var adminInvitationNotified = new CountDownLatch(1);
        var listener = new PostgresNotificationListener(appSource,
                Map.of(PostgresNotificationChannels.OUTBOX, notified::countDown,
                        PostgresNotificationChannels.ADMIN_INVITATION, adminInvitationNotified::countDown));
        listener.start();
        try {
            assertThat(listener.awaitReady(java.time.Duration.ofSeconds(5))).isTrue();
        var first = message(epoch, NOW);
        var second = message(epoch, NOW.plusSeconds(5));
        transactions.executeWithoutResult(status -> {
            assertThat(outbox.persist(first.intent())).isEqualTo(first.envelope().messageId());
            assertThat(outbox.persist(second.intent())).isEqualTo(second.envelope().messageId());
        });
        assertThat(notified.await(5, TimeUnit.SECONDS)).isTrue();
        PostgresNotificationSender.send(app, PostgresNotificationChannels.ADMIN_INVITATION);
        assertThat(adminInvitationNotified.await(5, TimeUnit.SECONDS)).isTrue();
        assertThat(app.queryForObject("SELECT count(*) FROM public.async_outbox", Integer.class)).isEqualTo(2);

        var due = transactions.execute(status -> outbox.due(epoch, 10, NOW.plusSeconds(10)));
        assertThat(due).extracting(record -> record.envelope().messageId())
                .containsExactly(first.envelope().messageId(), second.envelope().messageId());
        var firstPage = transactions.execute(status -> outbox.due(epoch, 1, NOW.plusSeconds(10)));
        assertThat(firstPage).singleElement().satisfies(record -> assertThat(record.envelope().messageId())
                .isEqualTo(first.envelope().messageId()));

        transactions.executeWithoutResult(status ->
                assertThat(outbox.persist(first.intent())).isEqualTo(first.envelope().messageId()));
        assertThat(app.queryForObject("SELECT count(*) FROM public.async_outbox", Integer.class)).isEqualTo(2);
        var conflicting = new MessageIntent(first.envelope(), "different-digest", NOW);
        assertThatThrownBy(() -> transactions.executeWithoutResult(status -> outbox.persist(conflicting)))
                .isInstanceOf(IllegalStateException.class)
                .hasMessageContaining("different digest");

        assertThat(outbox.recordConfirmed(first.envelope().messageId(), UUID.randomUUID(), NOW)).isFalse();
        assertThat(outbox.recordConfirmed(first.envelope().messageId(), epoch, NOW)).isTrue();
        assertThat(outbox.recordConfirmed(first.envelope().messageId(), epoch, NOW)).isFalse();
        assertThat(app.queryForObject("SELECT publish_state FROM public.async_outbox WHERE message_id = ?",
                String.class, first.envelope().messageId())).isEqualTo("CONFIRMED");

        assertThat(outbox.recordFailure(second.envelope().messageId(), UUID.randomUUID(), "IT", NOW)).isFalse();
        assertThat(outbox.recordFailure(second.envelope().messageId(), epoch, "IT", NOW.plusSeconds(30))).isTrue();
        assertThat(app.queryForObject("""
                SELECT publish_attempts FROM public.async_outbox WHERE message_id = ?
                """, Integer.class, second.envelope().messageId())).isEqualTo(1);

        var rolledBack = message(epoch, NOW.plusSeconds(60));
        transactions.executeWithoutResult(status -> {
            outbox.persist(rolledBack.intent());
            status.setRollbackOnly();
        });
        assertThat(app.queryForObject("SELECT count(*) FROM public.async_outbox WHERE message_id = ?",
                Integer.class, rolledBack.envelope().messageId())).isZero();

        var retried = transactions.execute(status -> outbox.due(epoch, 10, NOW.plusSeconds(60)));
        assertThat(retried).extracting(OutboxRecord::publishAttempts).containsExactly(1);

        assertRouteFiltering(outbox, transactions, app, UUID.randomUUID());
        } finally {
            listener.close();
        }
    }

    private static void assertRouteFiltering(JpaOutboxStore outbox, TransactionTemplate transactions,
            JdbcTemplate app, UUID epoch) throws InterruptedException {
        var route = new OutboxRoute("project2.task", "account.email-verification");
        var older = new ArrayList<TestMessage>();
        for (int index = 0; index < 5; index++) {
            older.add(message(epoch, NOW.plusSeconds(index), "identity.changed.course",
                    "identity.changed.course.0"));
        }
        var firstEmail = message(epoch, NOW.plusSeconds(10), route.destination(), route.routingKey());
        var secondEmail = message(epoch, NOW.plusSeconds(11), route.destination(), route.routingKey());
        var retryEmail = message(epoch, NOW.plusSeconds(30), route.destination(), route.routingKey());
        transactions.executeWithoutResult(status -> {
            older.forEach(item -> outbox.persist(item.intent()));
            outbox.persist(firstEmail.intent());
            outbox.persist(secondEmail.intent());
            outbox.persist(retryEmail.intent());
        });

        var unfiltered = transactions.execute(status -> outbox.due(epoch, 5, NOW.plusSeconds(20)));
        assertThat(unfiltered).extracting(record -> record.envelope().messageId())
                .containsExactlyElementsOf(older.stream().map(item -> item.envelope().messageId()).toList());
        Optional<Instant> earliest = transactions.execute(status -> outbox.nextPendingAt(epoch, route));
        assertThat(earliest).contains(NOW.plusSeconds(10));
        Optional<Instant> missing = transactions.execute(status -> outbox.nextPendingAt(UUID.randomUUID(), route));
        assertThat(missing).isEmpty();
        List<OutboxRecord> stale = transactions.execute(
                status -> outbox.due(UUID.randomUUID(), route, 10, NOW.plusSeconds(20)));
        assertThat(stale).isEmpty();
        var filtered = transactions.execute(status -> outbox.due(epoch, route, 1, NOW.plusSeconds(20)));
        assertThat(filtered).singleElement().satisfies(record ->
                assertThat(record.envelope().messageId()).isEqualTo(firstEmail.envelope().messageId()));

        var published = new ArrayList<UUID>();
        var publisher = new OutboxPublisher(outbox, (envelope, body) -> {
            published.add(envelope.messageId());
            return PublishOutcome.CONFIRMED;
        }, new MessageEnvelopeCodec());
        assertThat(publisher.publishDue(epoch, route, 2, NOW.plusSeconds(20)))
                .isEqualTo(new OutboxPublisher.BatchResult(2, 0));
        assertThat(published).containsExactly(firstEmail.envelope().messageId(),
                secondEmail.envelope().messageId());
        assertThat(app.queryForObject("""
                SELECT count(*) FROM public.async_outbox
                WHERE recovery_epoch = ? AND destination = 'identity.changed.course'
                  AND publish_state = 'PENDING' AND publish_attempts = 0 AND last_error_code IS NULL
                """, Integer.class, epoch)).isEqualTo(5);

        var failOnce = new AtomicBoolean(true);
        var retryPublisher = new OutboxPublisher(outbox, (envelope, body) -> {
            if (envelope.messageId().equals(retryEmail.envelope().messageId()) && failOnce.getAndSet(false)) {
                return PublishOutcome.UNROUTABLE;
            }
            return PublishOutcome.CONFIRMED;
        }, new MessageEnvelopeCodec());
        assertThat(retryPublisher.publishDue(epoch, route, 10, NOW.plusSeconds(30)))
                .isEqualTo(new OutboxPublisher.BatchResult(0, 1));
        List<OutboxRecord> notYetRetried = transactions.execute(
                status -> outbox.due(epoch, route, 10, NOW.plusSeconds(30)));
        assertThat(notYetRetried).isEmpty();
        var retryDue = transactions.execute(status -> outbox.due(epoch, route, 10, NOW.plusSeconds(31)));
        assertThat(retryDue).singleElement().satisfies(record -> {
            assertThat(record.envelope().messageId()).isEqualTo(retryEmail.envelope().messageId());
            assertThat(record.publishAttempts()).isEqualTo(1);
        });
        assertThat(retryPublisher.publishDue(epoch, route, 10, NOW.plusSeconds(31)))
                .isEqualTo(new OutboxPublisher.BatchResult(1, 0));
    }

    private static void assertReceipts(JpaConsumerReceiptStore receipts, TransactionTemplate transactions,
            JdbcTemplate app) {
        UUID eventId = UUID.randomUUID();
        String consumer = "consumer' OR '1'='1";
        var key = new ConsumerReceiptKey(eventId, consumer, "root");
        transactions.executeWithoutResult(status -> assertThat(receipts.claim(key, NOW)).isTrue());
        transactions.executeWithoutResult(status -> assertThat(receipts.claim(key, NOW)).isFalse());
        assertThat(app.queryForObject("""
                SELECT count(*) FROM public.event_consumer_receipt WHERE consumer_name = ?
                """, Integer.class, consumer)).isEqualTo(1);
        assertThat(app.queryForObject("SELECT receipt_state FROM public.event_consumer_receipt "
                + "WHERE event_or_task_id = ? AND consumer_name = ? AND scope_key = ?",
                String.class, eventId, consumer, "root")).isEqualTo("PROCESSING");

        transactions.executeWithoutResult(status -> receipts.complete(key));
        assertThat(app.queryForObject("SELECT receipt_state FROM public.event_consumer_receipt "
                + "WHERE event_or_task_id = ?", String.class, eventId)).isEqualTo("COMPLETED");
        assertThat(app.queryForObject("SELECT completed_at FROM public.event_consumer_receipt "
                + "WHERE event_or_task_id = ?", java.sql.Timestamp.class, eventId)).isNotNull();
        assertThatThrownBy(() -> transactions.executeWithoutResult(status -> receipts.complete(key)))
                .isInstanceOf(IllegalStateException.class)
                .hasMessageContaining("claim was lost");

        var rolledBack = new ConsumerReceiptKey(UUID.randomUUID(), "it-rollback", "root");
        transactions.executeWithoutResult(status -> {
            assertThat(receipts.claim(rolledBack, NOW)).isTrue();
            status.setRollbackOnly();
        });
        assertThat(app.queryForObject("SELECT count(*) FROM public.event_consumer_receipt "
                + "WHERE consumer_name = 'it-rollback'", Integer.class)).isZero();
    }

    private static TestMessage message(UUID epoch, Instant availableAt) {
        return message(epoch, availableAt, "project2.event", "adapter.it.0");
    }

    private static TestMessage message(UUID epoch, Instant availableAt, String destination, String routingKey) {
        UUID messageId = UUID.randomUUID();
        UUID eventId = UUID.randomUUID();
        var envelope = new MessageEnvelope(messageId, epoch, MessageKind.EVENT, "1", "adapter-it", "fixture",
                UUID.randomUUID(), 1, eventId, destination, routingKey, 1, eventId.toString(), null, null);
        return new TestMessage(envelope, new MessageIntent(envelope, "digest:" + messageId, availableAt));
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

    private static void createDatabase(JdbcTemplate admin, String database, String ownerRole, String ownerPassword,
            String appRole, String appPassword) {
        admin.execute("CREATE ROLE " + ownerRole + " LOGIN PASSWORD '" + ownerPassword + "'");
        admin.execute("CREATE ROLE " + appRole + " LOGIN PASSWORD '" + appPassword + "'");
        admin.execute("CREATE DATABASE " + database + " OWNER " + ownerRole);
    }

    private static void migrate(PGSimpleDataSource ownerSource) {
        Flyway.configure().dataSource(ownerSource).defaultSchema("public").load().migrate();
    }

    private static void grantApplicationAccess(JdbcTemplate owner, String appRole) {
        owner.execute("GRANT USAGE ON SCHEMA public TO " + appRole);
        owner.execute("GRANT SELECT, INSERT, UPDATE, DELETE ON ALL TABLES IN SCHEMA public TO " + appRole);
        owner.execute("REVOKE ALL ON TABLE public.flyway_schema_history FROM " + appRole);
    }

    private static void dropDatabase(JdbcTemplate admin, String database, String ownerRole, String appRole) {
        admin.execute("SELECT pg_terminate_backend(pid) FROM pg_stat_activity WHERE datname = '" + database + "'");
        admin.execute("DROP DATABASE IF EXISTS " + database);
        admin.execute("DROP ROLE IF EXISTS " + appRole + ", " + ownerRole);
    }

    private record TestMessage(MessageEnvelope envelope, MessageIntent intent) { }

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
                    required(properties, "DATABASE_USERNAME"), required(properties, "DATABASE_PASSWORD"));
        }

        String database() {
            return url.substring(url.lastIndexOf('/') + 1);
        }

        PGSimpleDataSource source(String targetDatabase) {
            return source(targetDatabase, username, password);
        }

        PGSimpleDataSource source(String targetDatabase, String user, String secret) {
            int slash = url.lastIndexOf('/');
            var source = new PGSimpleDataSource();
            source.setUrl(url.substring(0, slash + 1) + targetDatabase);
            source.setUser(user);
            source.setPassword(secret);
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
