package io.github.iy88.project2.maintenance.database;

import io.github.iy88.project2.maintenance.cli.Maintenance;
import io.github.iy88.project2.maintenance.config.DatabaseSettings;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.io.UncheckedIOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.attribute.PosixFilePermissions;
import java.sql.SQLException;
import java.time.Duration;
import java.time.Instant;
import java.util.List;
import java.util.Map;
import java.util.Properties;
import java.util.UUID;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;

import io.github.iy88.project2.account.kernel.AccountPasswordHash;
import io.github.iy88.project2.core.async.consumer.DeliveryDisposition;
import io.github.iy88.project2.core.async.consumer.IdempotentConsumer;
import io.github.iy88.project2.core.async.message.MessageEnvelope;
import io.github.iy88.project2.core.async.message.MessageEnvelopeCodec;
import io.github.iy88.project2.core.async.message.MessageIntent;
import io.github.iy88.project2.core.async.message.MessageKind;
import io.github.iy88.project2.core.async.outbox.OutboxPublisher;
import io.github.iy88.project2.postgresql.JpaConsumerReceiptStore;
import io.github.iy88.project2.postgresql.JpaOutboxStore;
import io.github.iy88.project2.postgresql.JpaRuntimeStateStore;
import io.github.iy88.project2.postgresql.PostgresNotificationChannels;
import io.github.iy88.project2.postgresql.PostgresNotificationListener;
import io.github.iy88.project2.postgresql.PostgresOutboxNotification;
import io.github.iy88.project2.postgresql.SpringTransactionRunner;
import io.github.iy88.project2.rabbitmq.OutboxRabbitTransport;
import io.github.iy88.project2.rabbitmq.RabbitConsumer;
import io.github.iy88.project2.rabbitmq.RabbitPublisher;
import jakarta.persistence.EntityManagerFactory;
import org.flywaydb.core.api.exception.FlywayValidateException;
import org.hibernate.jpa.HibernatePersistenceProvider;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.springframework.amqp.rabbit.connection.CachingConnectionFactory;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.orm.jpa.JpaTransactionManager;
import org.springframework.orm.jpa.LocalContainerEntityManagerFactoryBean;
import org.springframework.orm.jpa.SharedEntityManagerCreator;
import org.springframework.orm.jpa.vendor.HibernateJpaVendorAdapter;
import org.springframework.transaction.support.TransactionTemplate;
import tools.jackson.databind.json.JsonMapper;

class PostgresqlIT {

    @TempDir
    Path directory;

    @Test
    void migratesEmptyDatabaseAndPreservesExistingRowsOnSeedRetry() throws Exception {
        Path file = Path.of(System.getProperty("it.envFile"));
        var settings = DatabaseSettings.load(file, Map.of());
        settings.requireLocalDevelopmentDatabase();

        var jdbc = new JdbcTemplate(settings.dataSource());
        var owner = new JdbcTemplate(settings.ownerDataSource());
        assertEquals(0, owner.queryForObject("""
                SELECT count(*) FROM pg_catalog.pg_tables WHERE schemaname = 'public'
                """, Integer.class), "Use a fresh integration database");
        assertEquals(18, owner.queryForObject("SHOW server_version_num", Integer.class) / 10000);

        var permissionsBeforeAuthenticationFailure = databasePermissions(owner);
        assertThrows(SQLException.class, () -> Maintenance.run(new String[]{"db", "migrate", "--env-file=" + file},
                Map.of("DATABASE_PASSWORD", UUID.randomUUID().toString())));
        assertEquals(permissionsBeforeAuthenticationFailure, databasePermissions(owner));

        assertTrue(execute("migrate", file).matches("Applied migrations: [1-9][0-9]*"));
        assertEquals("Applied migrations: 0", execute("migrate", file));
        assertFalse(jdbc.queryForObject("SELECT has_schema_privilege(current_user, 'public', 'CREATE')",
                Boolean.class));
        assertFalse(jdbc.queryForObject("""
                SELECT has_table_privilege(current_user, 'public.flyway_schema_history', 'SELECT')
                """, Boolean.class));
        assertFlywayFailurePreservesPermissions(file, owner);

        Path production = writeProductionEnv(settings);
        assertAccountSetup(production, settings, jdbc);
        assertEquals(0, jdbc.queryForObject("SELECT count(*) FROM public.async_runtime_state", Integer.class));
        assertAsyncRuntimeInitialization(production, jdbc);
        assertOutboxMessageClosure(file, settings, jdbc);
    }

    private void assertAsyncRuntimeInitialization(Path production, JdbcTemplate jdbc) throws Exception {
        var runtimeSettings = DatabaseSettings.load(production, Map.of());
        assertTrue(AsyncRuntimeInitializer.initialize(runtimeSettings));
        UUID epoch = jdbc.queryForObject("SELECT recovery_epoch FROM public.async_runtime_state", UUID.class);
        assertEquals(4, epoch.version());
        assertEquals("OPEN", jdbc.queryForObject("SELECT gate_state FROM public.async_runtime_state", String.class));
        jdbc.update("UPDATE public.async_runtime_state SET gate_state = 'FENCED'");
        assertFalse(AsyncRuntimeInitializer.initialize(runtimeSettings, "sk03-other"));
        assertEquals(Map.of("gate_state", "FENCED", "recovery_epoch", epoch, "topology_version", "sk03-test"),
                jdbc.queryForMap("SELECT gate_state, recovery_epoch, topology_version FROM public.async_runtime_state"));
    }

    private void assertAccountSetup(Path production, DatabaseSettings settings, JdbcTemplate jdbc) throws Exception {
        assertEquals(0, jdbc.queryForObject("SELECT count(*) FROM public.account", Integer.class));
        Path outputDirectory = production.getParent().resolve(".project2");
        Files.writeString(outputDirectory, "not a directory");
        assertThrows(UncheckedIOException.class, () -> runDemoSeed(production));
        assertEquals(0, jdbc.queryForObject("SELECT count(*) FROM public.account", Integer.class));
        Files.delete(outputDirectory);

        String operator = "operator@example.test";
        var notified = new CountDownLatch(1);
        try (var listener = new PostgresNotificationListener(settings.dataSource(),
                Map.of(PostgresNotificationChannels.ADMIN_INVITATION, notified::countDown))) {
            listener.start();
            assertTrue(listener.awaitReady(Duration.ofSeconds(5)));
            assertEquals("Administrator invitation queued", Maintenance.run(
                    accountInviteArgs(production, " Operator@example.test "), Map.of()));
            assertTrue(notified.await(5, TimeUnit.SECONDS));
        }
        assertEquals("Administrator invitation already pending", Maintenance.run(
                accountInviteArgs(production, operator), Map.of()));
        var invitation = jdbc.queryForMap("""
                SELECT role, invitation_status, inviter_account_id, initial_delivery_queued_at,
                    expires_at - created_at = interval '24 hours' AS full_lifetime
                FROM public.account_invitation WHERE email_normalized = ?
                """, operator);
        assertEquals("ADMIN", invitation.get("role"));
        assertEquals("PENDING", invitation.get("invitation_status"));
        assertNull(invitation.get("inviter_account_id"));
        assertNull(invitation.get("initial_delivery_queued_at"));
        assertEquals(Boolean.TRUE, invitation.get("full_lifetime"));
        assertEquals(0, jdbc.queryForObject("SELECT count(*) FROM public.account", Integer.class));
        jdbc.update("""
                UPDATE public.account_invitation SET created_at = clock_timestamp() - interval '2 days',
                    expires_at = clock_timestamp() - interval '1 day'
                WHERE email_normalized = ?
                """, operator);
        assertEquals(AccountSetup.AdminInvitationResult.CREATED, AccountSetup.inviteAdministrator(settings, operator));
        assertEquals(List.of("EXPIRED", "PENDING"), jdbc.queryForList("""
                SELECT invitation_status FROM public.account_invitation
                WHERE email_normalized = ? ORDER BY invitation_status
                """, String.class, operator));

        Path local = production.resolveSibling(".env.local-demo");
        Files.writeString(local, Files.readString(production).replace("APP_ENV=prod", "APP_ENV=dev"));
        assertDemoManifest(local, production, jdbc);
        assertEquals(List.of("ADMIN", "STUDENT"), jdbc.queryForList("""
                SELECT role FROM public.account WHERE email_normalized IN (?, ?) ORDER BY role
                """, String.class, AccountSetup.DEMO_ADMIN, AccountSetup.DEMO_STUDENT));
        assertEquals(AccountSetup.AdminInvitationResult.ALREADY_ACTIVE,
                AccountSetup.inviteAdministrator(settings, AccountSetup.DEMO_ADMIN));
        assertThrows(IllegalArgumentException.class, () -> AccountSetup.inviteAdministrator(
                settings, AccountSetup.DEMO_STUDENT));
    }

    private static String[] accountInviteArgs(Path file, String email) {
        return new String[]{"account", "create-admin", "--env-file=" + file, "--email", email};
    }

    private void assertDemoManifest(Path file, Path production, JdbcTemplate jdbc) throws Exception {
        String result = runDemoSeed(file);
        String prefix = "Demo accounts inserted: 2; credential manifest: ";
        assertTrue(result.startsWith(prefix));
        Path manifest = Path.of(result.substring(prefix.length()));
        var accounts = JsonMapper.builder().build().readTree(Files.readString(manifest)).required("accounts");
        assertEquals(2, accounts.size());
        String first = accounts.get(0).required("password").asText();
        String second = accounts.get(1).required("password").asText();
        assertFalse(first.equals(second));
        for (var account : accounts.valueStream().toList()) {
            String email = account.required("email").asText();
            String password = account.required("password").asText();
            assertFalse(result.contains(password));
            assertTrue(AccountPasswordHash.matches(password.toCharArray(), jdbc.queryForObject(
                    "SELECT password_hash FROM public.account WHERE email_normalized = ?", String.class, email)));
        }
        if (Files.getFileStore(manifest).supportsFileAttributeView("posix")) {
            assertEquals(PosixFilePermissions.fromString("rw-------"), Files.getPosixFilePermissions(manifest));
        }
        assertEquals("No new demo accounts; existing credentials unchanged", runDemoSeed(production));
        try (var files = Files.list(manifest.getParent())) {
            assertEquals(List.of(manifest), files.toList());
        }
    }

    private static String runDemoSeed(Path file) throws Exception {
        return Maintenance.run(new String[]{"db", "seed", "--env-file=" + file},
                Map.of("RABBITMQ_TOPOLOGY_VERSION", ""));
    }

    private Path writeProductionEnv(DatabaseSettings settings) throws Exception {
        var properties = new Properties();
        properties.setProperty("APP_ENV", "prod");
        properties.setProperty("RABBITMQ_TOPOLOGY_VERSION", "sk03-test");
        properties.setProperty("DATABASE_URL", settings.url());
        properties.setProperty("DATABASE_USERNAME", settings.username());
        properties.setProperty("DATABASE_PASSWORD", settings.password());
        Path file = directory.resolve(".env.maintenance");
        try (var writer = Files.newBufferedWriter(file)) {
            properties.store(writer, null);
        }
        return file;
    }

    private void assertFlywayFailurePreservesPermissions(Path file, JdbcTemplate owner) {
        owner.execute("GRANT CREATE ON SCHEMA public TO PUBLIC");
        String permissions = databasePermissions(owner);
        owner.update("UPDATE public.flyway_schema_history SET checksum = checksum + 1 WHERE checksum IS NOT NULL");
        try {
            assertThrows(FlywayValidateException.class, () -> execute("migrate", file));
            assertEquals(permissions, databasePermissions(owner));
        } finally {
            owner.update("UPDATE public.flyway_schema_history SET checksum = checksum - 1 WHERE checksum IS NOT NULL");
            owner.execute("REVOKE CREATE ON SCHEMA public FROM PUBLIC");
        }
    }

    private String databasePermissions(JdbcTemplate owner) {
        return owner.queryForObject("""
                SELECT json_build_array(datacl, nspacl)::text
                FROM pg_database
                CROSS JOIN pg_namespace
                WHERE datname = current_database() AND nspname = 'public'
                """, String.class);
    }

    private void assertOutboxMessageClosure(Path file, DatabaseSettings settings, JdbcTemplate jdbc)
            throws Exception {
        jdbc.update("UPDATE public.async_runtime_state SET gate_state = 'OPEN'");
        var properties = new Properties();
        try (var reader = Files.newBufferedReader(file)) {
            properties.load(reader);
        }

        String exchange = "project2.event";
        String queue = "project2.event.sk03." + UUID.randomUUID();
        String routingKey = "sk03." + UUID.randomUUID() + ".0";
        Duration timeout = Duration.ofSeconds(5);
        var adminClient = rabbitClient(properties, "RABBITMQ_ADMIN");
        try (var adminConnection = adminClient.newConnection(); var topology = adminConnection.createChannel()) {
            topology.queueDeclare(queue, true, false, false,
                    Map.of("x-queue-type", "quorum", "x-quorum-initial-group-size", 1,
                            "x-single-active-consumer", true));
            topology.queueBind(queue, exchange, routingKey);
            try {
                createDeliveryEffectTable(settings);

                try (EntityManagerFactory factory = entityManagerFactory(settings)) {
                    var manager = new JpaTransactionManager(factory);
                    var transactions = new SpringTransactionRunner(manager);
                    var entities = SharedEntityManagerCreator.createSharedEntityManager(factory);
                    var runtime = new JpaRuntimeStateStore(entities);
                    UUID epoch = runtime.current().orElseThrow().recoveryEpoch();
                    var outbox = new JpaOutboxStore(entities, new PostgresOutboxNotification(entities), manager);
                    var receipts = new JpaConsumerReceiptStore(entities);
                    var idempotent = new IdempotentConsumer(runtime, receipts, transactions);
                    var codec = new MessageEnvelopeCodec();

                    assertOutboxRollback(jdbc, transactions, outbox, message(epoch, routingKey));

                    var committed = message(epoch, routingKey);
                    transactions.inTransaction(() -> outbox.persist(committed.intent()));
                    assertEquals(1, jdbc.queryForObject("""
                            SELECT count(*) FROM public.async_outbox WHERE publish_state = 'PENDING'
                            """, Integer.class));
                    assertTrue(topology.messageCount(queue) == 0);

                    var publisherClient = rabbitClient(properties, "RABBITMQ_PUBLISHER");
                    var publisherConnection = new CachingConnectionFactory(publisherClient);
                    publisherConnection.setPublisherConfirmType(CachingConnectionFactory.ConfirmType.CORRELATED);
                    publisherConnection.setPublisherReturns(true);
                    try {
                        var rabbit = new RabbitPublisher(publisherConnection);
                        var transport = new OutboxRabbitTransport(rabbit, timeout);
                        var publisher = new OutboxPublisher(outbox, transport, codec);
                        assertEquals(new OutboxPublisher.BatchResult(1, 0),
                                publisher.publishDue(epoch, 10, Instant.now()));
                        assertEquals("CONFIRMED", jdbc.queryForObject("""
                                SELECT publish_state FROM public.async_outbox WHERE message_id = ?
                                """, String.class, committed.envelope().messageId()));

                        var consumer = new RabbitConsumer(rabbitClient(properties, "RABBITMQ_CONSUMER"));
                        var firstEffects = deliveryCount(jdbc, committed.envelope().eventOrTaskId());
                        assertThrows(IllegalStateException.class,
                                () -> consumer.consumeOne(queue, timeout, idempotent::canReceive, received -> {
                                    var envelope = codec.decode(received.body());
                                    assertEquals(committed.envelope().messageId(), envelope.messageId());
                                    return new TransactionTemplate(manager).execute(status -> {
                                        status.setRollbackOnly();
                                        return applyDelivery(idempotent, jdbc, envelope);
                                    });
                                }));
                        assertEquals(0, effectCount(jdbc, committed.envelope().eventOrTaskId()));
                        assertEquals(firstEffects, deliveryCount(jdbc, committed.envelope().eventOrTaskId()));
                        assertRecoveryDeferral(jdbc, idempotent, consumer, queue, timeout, codec);
                        consumer.consumeOne(queue, timeout, idempotent::canReceive, received -> {
                            assertTrue(received.redelivered());
                            var envelope = codec.decode(received.body());
                            assertEquals(committed.envelope().messageId(), envelope.messageId());
                            return applyDelivery(idempotent, jdbc, envelope);
                        });
                        assertEquals(firstEffects + 1, deliveryCount(jdbc, committed.envelope().eventOrTaskId()));
                        assertEquals(1, effectCount(jdbc, committed.envelope().eventOrTaskId()));

                        byte[] duplicate = codec.encode(committed.envelope());
                        assertEquals(RabbitPublisher.Outcome.CONFIRMED,
                                rabbit.publish(exchange, routingKey, committed.envelope().messageId(), duplicate,
                                        timeout));
                        consumer.consumeOne(queue, timeout, idempotent::canReceive, received -> {
                            var envelope = codec.decode(received.body());
                            var disposition = applyDelivery(idempotent, jdbc, envelope);
                            assertEquals(DeliveryDisposition.DUPLICATE, disposition);
                            return disposition;
                        });
                        assertEquals(1, effectCount(jdbc, committed.envelope().eventOrTaskId()));

                        var interrupted = message(epoch, routingKey);
                        transactions.inTransaction(() -> outbox.persist(interrupted.intent()));
                        assertEquals(new OutboxPublisher.BatchResult(1, 0),
                                publisher.publishDue(epoch, 10, Instant.now()));
                        assertCommittedEffectSurvivesRedelivery(
                                jdbc, idempotent, consumer, queue, timeout, codec, interrupted);
                        assertEquals(2, jdbc.queryForObject("""
                                SELECT count(*) FROM public.event_consumer_receipt
                                WHERE consumer_name = 'sk03-fixture' AND receipt_state = 'COMPLETED'
                                """, Integer.class));
                    } finally {
                        publisherConnection.destroy();
                    }
                }
            } finally {
                topology.queueDelete(queue);
            }
        }
    }

    private static void createDeliveryEffectTable(DatabaseSettings settings) {
        var owner = new JdbcTemplate(settings.ownerDataSource());
        owner.execute("""
                CREATE TABLE public.sk03_delivery_effect (
                    event_or_task_id uuid PRIMARY KEY,
                    applied_at timestamptz NOT NULL
                )
                """);
        owner.execute("GRANT SELECT, INSERT ON public.sk03_delivery_effect TO "
                + applicationIdentifier(owner, settings.username()));
    }

    private static void assertOutboxRollback(JdbcTemplate jdbc, SpringTransactionRunner transactions,
            JpaOutboxStore outbox, TestMessage rolledBack) {
        assertThrows(IllegalStateException.class, () -> transactions.inTransaction(() -> {
            outbox.persist(rolledBack.intent());
            throw new IllegalStateException("roll back business transaction");
        }));
        assertEquals(0, jdbc.queryForObject("SELECT count(*) FROM public.async_outbox", Integer.class));
    }

    private static void assertCommittedEffectSurvivesRedelivery(JdbcTemplate jdbc, IdempotentConsumer idempotent,
            RabbitConsumer consumer, String queue, Duration timeout, MessageEnvelopeCodec codec,
            TestMessage interrupted) throws Exception {
        assertThrows(SimulatedConsumerCrash.class, () -> consumer.consumeOne(queue, timeout, idempotent::canReceive,
                received -> {
                    var envelope = codec.decode(received.body());
                    assertEquals(DeliveryDisposition.PROCESSED, idempotent.consumeOnce(
                            envelope, "sk03-fixture", "root", Instant.now(),
                            () -> applyEffect(jdbc, envelope.eventOrTaskId())));
                    throw new SimulatedConsumerCrash();
                }));
        assertEquals(1, effectCount(jdbc, interrupted.envelope().eventOrTaskId()));

        consumer.consumeOne(queue, timeout, idempotent::canReceive, received -> {
            var envelope = codec.decode(received.body());
            assertEquals(interrupted.envelope().messageId(), envelope.messageId());
            var disposition = applyDelivery(idempotent, jdbc, envelope);
            assertEquals(DeliveryDisposition.DUPLICATE, disposition);
            return disposition;
        });
        assertEquals(1, effectCount(jdbc, interrupted.envelope().eventOrTaskId()));
    }

    private static void assertRecoveryDeferral(JdbcTemplate jdbc, IdempotentConsumer idempotent,
            RabbitConsumer consumer, String queue, Duration timeout, MessageEnvelopeCodec codec) throws Exception {
        jdbc.update("UPDATE public.async_runtime_state SET gate_state = 'FENCED'");
        consumer.consumeOne(queue, timeout, idempotent::canReceive, received -> {
            throw new AssertionError("Delivery started while recovery was fenced");
        });

        jdbc.update("UPDATE public.async_runtime_state SET gate_state = 'OPEN'");
        try {
            consumer.consumeOne(queue, timeout, idempotent::canReceive, received -> {
                assertTrue(received.redelivered(), "Delivery must survive the outer transaction rollback");
                jdbc.update("UPDATE public.async_runtime_state SET gate_state = 'FENCED'");
                var disposition = applyDelivery(idempotent, jdbc, codec.decode(received.body()));
                assertEquals(DeliveryDisposition.DEFERRED, disposition);
                return disposition;
            });
        } finally {
            jdbc.update("UPDATE public.async_runtime_state SET gate_state = 'OPEN'");
        }
    }

    private static DeliveryDisposition applyDelivery(IdempotentConsumer consumer, JdbcTemplate jdbc,
            MessageEnvelope envelope) {
        return consumer.consumeOnce(envelope, "sk03-fixture", "root", Instant.now(),
                () -> applyEffect(jdbc, envelope.eventOrTaskId()));
    }

    private static TestMessage message(UUID recoveryEpoch, String routingKey) {
        UUID messageId = UUID.randomUUID();
        UUID eventId = UUID.randomUUID();
        UUID sourceId = UUID.randomUUID();
        var envelope = new MessageEnvelope(messageId, recoveryEpoch, MessageKind.EVENT, "1", "sk03-fixture",
                "fixture", sourceId, 1, eventId, "project2.event", routingKey, 1,
                "fixture:" + eventId, UUID.randomUUID(), null);
        return new TestMessage(envelope, new MessageIntent(envelope, "digest:" + messageId, Instant.now()));
    }

    private static com.rabbitmq.client.ConnectionFactory rabbitClient(Properties properties, String prefix) {
        var client = new com.rabbitmq.client.ConnectionFactory();
        client.setHost(properties.getProperty("RABBITMQ_HOST"));
        client.setPort(Integer.parseInt(properties.getProperty("RABBITMQ_PORT")));
        client.setVirtualHost(properties.getProperty("RABBITMQ_VHOST"));
        client.setUsername(properties.getProperty(prefix + "_USERNAME"));
        client.setPassword(properties.getProperty(prefix + "_PASSWORD"));
        client.setAutomaticRecoveryEnabled(false);
        return client;
    }

    private static void applyEffect(JdbcTemplate jdbc, UUID eventId) {
        jdbc.update("""
                INSERT INTO public.sk03_delivery_effect (event_or_task_id, applied_at)
                VALUES (?, clock_timestamp())
                ON CONFLICT (event_or_task_id) DO NOTHING
                """, eventId);
    }

    private static int effectCount(JdbcTemplate jdbc, UUID eventId) {
        return jdbc.queryForObject("SELECT count(*) FROM public.sk03_delivery_effect WHERE event_or_task_id = ?",
                Integer.class, eventId);
    }

    private static int deliveryCount(JdbcTemplate jdbc, UUID eventId) {
        return jdbc.queryForObject("""
                SELECT count(*) FROM public.event_consumer_receipt
                WHERE event_or_task_id = ? AND consumer_name = 'sk03-fixture' AND receipt_state = 'COMPLETED'
                """, Integer.class, eventId);
    }

    private static String applicationIdentifier(JdbcTemplate owner, String username) {
        return owner.queryForObject("SELECT quote_ident(?)", String.class, username);
    }

    private static EntityManagerFactory entityManagerFactory(DatabaseSettings settings) {
        var factory = new LocalContainerEntityManagerFactoryBean();
        factory.setDataSource(settings.dataSource());
        factory.setPersistenceProvider(new HibernatePersistenceProvider());
        factory.setPackagesToScan("io.github.iy88.project2.postgresql");
        factory.setJpaVendorAdapter(new HibernateJpaVendorAdapter());
        factory.setJpaPropertyMap(Map.of(
                "hibernate.hbm2ddl.auto", "none",
                "hibernate.connection.provider_disables_autocommit", "false"));
        factory.afterPropertiesSet();
        return factory.getObject();
    }

    private String execute(String command, Path file) throws Exception {
        return Maintenance.run(new String[]{"db", command, "--env-file=" + file}, Map.of());
    }

    private record TestMessage(MessageEnvelope envelope, MessageIntent intent) {}

    private static final class SimulatedConsumerCrash extends RuntimeException {}
}
