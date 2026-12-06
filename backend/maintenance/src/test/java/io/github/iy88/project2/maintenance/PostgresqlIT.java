package io.github.iy88.project2.maintenance;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.nio.file.Files;
import java.nio.file.Path;
import java.sql.SQLException;
import java.time.Duration;
import java.time.Instant;
import java.util.List;
import java.util.Map;
import java.util.Properties;
import java.util.UUID;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.CyclicBarrier;
import java.util.concurrent.Executors;
import java.util.concurrent.TimeUnit;

import javax.sql.DataSource;

import io.github.iy88.project2.core.async.DeliveryDisposition;
import io.github.iy88.project2.core.async.IdempotentConsumer;
import io.github.iy88.project2.core.async.MessageEnvelope;
import io.github.iy88.project2.core.async.MessageEnvelopeCodec;
import io.github.iy88.project2.core.async.MessageIntent;
import io.github.iy88.project2.core.async.MessageKind;
import io.github.iy88.project2.core.async.OutboxPublisher;
import io.github.iy88.project2.postgresql.JdbcConsumerReceiptStore;
import io.github.iy88.project2.postgresql.JdbcOutboxStore;
import io.github.iy88.project2.postgresql.JdbcRuntimeStateStore;
import io.github.iy88.project2.postgresql.SpringTransactionRunner;
import io.github.iy88.project2.postgresql.VectorFixtureStore;
import io.github.iy88.project2.rabbitmq.OutboxRabbitTransport;
import io.github.iy88.project2.rabbitmq.RabbitConsumer;
import io.github.iy88.project2.rabbitmq.RabbitPublisher;
import org.flywaydb.core.api.exception.FlywayValidateException;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.springframework.amqp.rabbit.connection.CachingConnectionFactory;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.datasource.DataSourceTransactionManager;
import org.springframework.jdbc.datasource.SingleConnectionDataSource;
import org.springframework.transaction.support.TransactionTemplate;

class PostgresqlIT {

    @TempDir
    Path directory;

    @Test
    void migratesEmptyDatabaseAndPreservesExistingRowsOnSeedRetry() throws Exception {
        Path file = Path.of(System.getProperty("it.envFile"));
        var settings = DatabaseSettings.load(file, Map.of());
        settings.requireLocalFixtureDatabase();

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

        var vectors = new VectorFixtureStore(jdbc);
        UUID missing = UUID.randomUUID();
        assertTrue(vectors.find(missing).isEmpty());
        assertTrue(vectors.distance(missing, List.of(0f, 0f, 0f)).isEmpty());

        var fixtureId = Maintenance.FIXTURE_ID;
        Path production = writeProductionEnv(settings);
        assertAsyncStateSeed(production, jdbc);
        assertTrue(vectors.find(fixtureId).isEmpty());
        assertThrows(IllegalArgumentException.class, () -> execute("seed-fixtures", production));
        assertTrue(vectors.find(fixtureId).isEmpty());

        assertEquals("Inserted SK-02 fixture", execute("seed-fixtures", file));
        assertEquals(List.of(1f, 0f, 0f), vectors.find(fixtureId).orElseThrow());
        assertEquals(5d, vectors.distance(fixtureId, List.of(4f, 4f, 0f)).orElseThrow(), 0.000001);

        jdbc.update("UPDATE sk02_vector_fixture SET embedding = CAST(? AS vector) WHERE id = ?", "[2,0,0]", fixtureId);
        assertEquals("SK-02 fixture already exists", execute("seed-fixtures", file));
        assertFalse(vectors.insertIfAbsent(fixtureId, List.of(4f, 4f, 4f)));
        assertEquals(List.of(2f, 0f, 0f), vectors.find(fixtureId).orElseThrow());
        assertConcurrentInsert(settings.dataSource(), jdbc, vectors);
        assertOutboxMessageClosure(file, settings, jdbc);
    }

    private void assertAsyncStateSeed(Path production, JdbcTemplate jdbc) throws Exception {
        assertEquals("Initialized async runtime state", execute("seed", production));
        UUID epoch = jdbc.queryForObject("SELECT recovery_epoch FROM public.async_runtime_state", UUID.class);
        assertEquals(4, epoch.version());
        assertEquals("OPEN", jdbc.queryForObject("SELECT gate_state FROM public.async_runtime_state", String.class));
        jdbc.update("UPDATE public.async_runtime_state SET gate_state = 'FENCED'");
        assertEquals("Async runtime state already exists", Maintenance.run(
                new String[]{"db", "seed", "--env-file=" + production},
                Map.of("RABBITMQ_TOPOLOGY_VERSION", "sk03-other")));
        assertEquals(Map.of("gate_state", "FENCED", "recovery_epoch", epoch, "topology_version", "sk03-test"),
                jdbc.queryForMap("SELECT gate_state, recovery_epoch, topology_version FROM public.async_runtime_state"));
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

    private void assertConcurrentInsert(DataSource source, JdbcTemplate jdbc, VectorFixtureStore vectors)
            throws Exception {
        var id = UUID.randomUUID();
        var firstVector = List.of(1f, 2f, 3f);
        var secondVector = List.of(4f, 5f, 6f);
        var start = new CyclicBarrier(2);

        try (var executor = Executors.newFixedThreadPool(2)) {
            var first = executor.submit(() -> insertConcurrently(source, start, id, firstVector));
            var second = executor.submit(() -> insertConcurrently(source, start, id, secondVector));
            boolean firstWon = first.get(15, TimeUnit.SECONDS);
            boolean secondWon = second.get(15, TimeUnit.SECONDS);
            assertTrue(firstWon ^ secondWon, "Exactly one writer must insert the vector");
            assertEquals(firstWon ? firstVector : secondVector, vectors.find(id).orElseThrow());
            assertEquals(1, jdbc.queryForObject("SELECT count(*) FROM sk02_vector_fixture WHERE id = ?",
                    Integer.class, id));
        }
    }

    private boolean insertConcurrently(DataSource source, CyclicBarrier start, UUID id, List<Float> vector)
            throws Exception {
        try (var connection = source.getConnection()) {
            var jdbc = new JdbcTemplate(new SingleConnectionDataSource(connection, true));
            jdbc.setQueryTimeout(5);
            start.await(5, TimeUnit.SECONDS);
            return new VectorFixtureStore(jdbc).insertIfAbsent(id, vector);
        }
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

                var runtime = new JdbcRuntimeStateStore(jdbc);
                UUID epoch = runtime.current().orElseThrow().recoveryEpoch();
                var outbox = new JdbcOutboxStore(jdbc);
                var receipts = new JdbcConsumerReceiptStore(jdbc);
                var manager = new DataSourceTransactionManager(jdbc.getDataSource());
                var transactions = new SpringTransactionRunner(manager);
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
                            rabbit.publish(exchange, routingKey, committed.envelope().messageId(), duplicate, timeout));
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
            JdbcOutboxStore outbox, TestMessage rolledBack) {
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

    private String execute(String command, Path file) throws Exception {
        return Maintenance.run(new String[]{"db", command, "--env-file=" + file}, Map.of());
    }

    private record TestMessage(MessageEnvelope envelope, MessageIntent intent) {}

    private static final class SimulatedConsumerCrash extends RuntimeException {}
}
