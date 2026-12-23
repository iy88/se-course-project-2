package io.github.iy88.project2.material.messaging;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyInt;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

import com.rabbitmq.client.AMQP;
import com.rabbitmq.client.Channel;
import com.rabbitmq.client.Command;
import com.rabbitmq.client.ConnectionFactory;
import com.rabbitmq.client.GetResponse;
import com.rabbitmq.client.TrafficListener;
import io.github.iy88.project2.contracts.course.IndexMessageCodec;
import io.github.iy88.project2.contracts.course.PublicationPort;
import io.github.iy88.project2.core.async.message.MessageEnvelope;
import io.github.iy88.project2.core.async.message.MessageEnvelopeCodec;
import io.github.iy88.project2.core.async.outbox.OutboxPublishLauncher;
import io.github.iy88.project2.core.async.outbox.OutboxPublisher;
import io.github.iy88.project2.material.extraction.MaterialExtractions;
import io.github.iy88.project2.material.tasks.MaterialTasks;
import io.github.iy88.project2.material.upload.MaterialCleanups;
import io.github.iy88.project2.postgresql.JpaConsumerReceiptStore;
import io.github.iy88.project2.postgresql.JpaOutboxStore;
import io.github.iy88.project2.postgresql.JpaRuntimeStateStore;
import io.github.iy88.project2.postgresql.PostgresNotificationChannels;
import io.github.iy88.project2.postgresql.PostgresNotificationListener;
import io.github.iy88.project2.postgresql.PostgresOutboxNotification;
import io.github.iy88.project2.postgresql.SpringTransactionRunner;
import io.github.iy88.project2.rabbitmq.OutboxRabbitTransport;
import io.github.iy88.project2.rabbitmq.RabbitPublisher;
import jakarta.persistence.EntityManager;
import jakarta.persistence.EntityManagerFactory;
import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Properties;
import java.util.Set;
import java.util.UUID;
import java.util.function.BooleanSupplier;
import java.util.concurrent.atomic.AtomicInteger;
import org.flywaydb.core.Flyway;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.condition.EnabledIfSystemProperty;
import org.postgresql.ds.PGSimpleDataSource;
import org.springframework.amqp.rabbit.connection.CachingConnectionFactory;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.orm.jpa.JpaTransactionManager;
import org.springframework.orm.jpa.LocalContainerEntityManagerFactoryBean;
import org.springframework.orm.jpa.SharedEntityManagerCreator;
import org.springframework.orm.jpa.vendor.HibernateJpaVendorAdapter;
import org.springframework.transaction.support.TransactionTemplate;
import org.hibernate.jpa.HibernatePersistenceProvider;

/** Real PostgreSQL LISTEN/NOTIFY + RabbitMQ delivery for material outbox routes without recovery scan. */
@EnabledIfSystemProperty(named = "it.dbInitEnvFile", matches = ".+")
@EnabledIfSystemProperty(named = "it.testRabbitPort", matches = "[0-9]+")
class MaterialOutboxRabbitIT {

    @Test
    void committedTasksDeliverThroughNotifyWhileRollbackAndFutureRetriesWait() throws Exception {
        var admin = adminSettings();
        String database = "material_outbox_it_" + UUID.randomUUID().toString().replace("-", "");
        var adminJdbc = new JdbcTemplate(admin.source(admin.database()));
        adminJdbc.execute("CREATE DATABASE " + database);
        try {
            var source = admin.source(database);
            Flyway.configure().dataSource(source).defaultSchema("public").load().migrate();
            var jdbc = new JdbcTemplate(source);
            UUID epoch = UUID.randomUUID();
            jdbc.update("""
                    INSERT INTO public.async_runtime_state (singleton, gate_state, recovery_epoch, topology_version)
                    VALUES (true, 'OPEN', ?, 'material-outbox-it')
                    """, epoch);
            runScenario(source, jdbc, epoch);
        } finally {
            adminJdbc.execute("DROP DATABASE " + database + " WITH (FORCE)");
        }
    }

    private static void runScenario(PGSimpleDataSource source, JdbcTemplate jdbc, UUID epoch) throws Exception {
        var client = rabbitClient();
        try (var connection = client.newConnection(); var channel = connection.createChannel();
                var factory = entityManagerFactory(source)) {
            channel.exchangeDeclare(MaterialTasks.EXCHANGE, "direct", true);
            declareQueue(channel, MaterialTasks.EXTRACT_QUEUE, MaterialTasks.EXTRACT_ROUTING_KEY);
            declareQueue(channel, MaterialTasks.CLEANUP_QUEUE, MaterialTasks.CLEANUP_ROUTING_KEY);
            declareQueue(channel, IndexMessageCodec.DESTINATION + "." + IndexMessageCodec.MATERIAL_ROUTING_KEY,
                    IndexMessageCodec.MATERIAL_ROUTING_KEY);
            declareQueue(channel, IndexMessageCodec.DESTINATION + "." + IndexMessageCodec.CLEANUP_ROUTING_KEY,
                    IndexMessageCodec.CLEANUP_ROUTING_KEY);
            assertEquals(0, queueMessageCount(channel, MaterialTasks.EXTRACT_QUEUE),
                    "extract queue is not empty; use a dedicated it.materialRabbitVhost");
            assertEquals(0, queueMessageCount(channel, MaterialTasks.CLEANUP_QUEUE),
                    "cleanup queue is not empty; use a dedicated it.materialRabbitVhost");
            String probe = channel.queueDeclare().getQueue();
            for (String key : List.of(MaterialTasks.EXTRACT_ROUTING_KEY, MaterialTasks.CLEANUP_ROUTING_KEY,
                    IndexMessageCodec.MATERIAL_ROUTING_KEY, IndexMessageCodec.CLEANUP_ROUTING_KEY)) {
                channel.queueBind(probe, MaterialTasks.EXCHANGE, key);
            }

            var manager = new JpaTransactionManager(factory);
            var transactions = new TransactionTemplate(manager);
            var entities = SharedEntityManagerCreator.createSharedEntityManager(factory);
            var runtime = new JpaRuntimeStateStore(entities);
            var outbox = new JpaOutboxStore(entities, new PostgresOutboxNotification(entities), manager);
            var tasks = new MaterialTasks(runtime, outbox);
            var publish = publisherConnection(client);
            var outboxPublisher = new OutboxPublisher(outbox,
                    new OutboxRabbitTransport(new RabbitPublisher(publish), Duration.ofSeconds(5)),
                    new MessageEnvelopeCodec());
            var launcher = new OutboxPublishLauncher(outbox, outboxPublisher, runtime, Clock.systemUTC(),
                    MaterialTasks.PUBLISHED_ROUTES, 20);
            var extractions = mock(MaterialExtractions.class);
            when(extractions.run(any(UUID.class), anyInt(), eq(epoch), any(Instant.class))).thenReturn(true);
            var cleanups = mock(MaterialCleanups.class);
            var traffic = new ConsumerTraffic();
            var consumeClient = rabbitClient();
            consumeClient.setTrafficListener(traffic);
            var messaging = materialMessaging(runtime, entities, manager, extractions, cleanups, consumeClient);
            var listener = new PostgresNotificationListener(source,
                    Map.of(PostgresNotificationChannels.OUTBOX, launcher::signalChanged), launcher::recoverNow);
            try {
                launcher.start();
                messaging.start();
                listener.start();
                assertTrue(listener.awaitReady(Duration.ofSeconds(5)), "LISTEN connection did not become ready");
                await("material consumers subscribed", () -> Boolean.TRUE.equals(
                        messaging.queueSubscriptions().get(MaterialTasks.EXTRACT_QUEUE))
                        && Boolean.TRUE.equals(messaging.queueSubscriptions().get(MaterialTasks.CLEANUP_QUEUE)));
                verifyOutboxDelivery(channel, probe, jdbc, transactions, tasks, traffic, extractions, cleanups, epoch);
            } finally {
                listener.close();
                launcher.close();
                messaging.close();
                publish.destroy();
            }
        }
    }

    private static MaterialMessaging materialMessaging(JpaRuntimeStateStore runtime, EntityManager entities,
            JpaTransactionManager manager, MaterialExtractions extractions, MaterialCleanups cleanups,
            ConnectionFactory consumeClient) {
        return new MaterialMessaging(runtime, new JpaConsumerReceiptStore(entities),
                new SpringTransactionRunner(manager), extractions, cleanups, Clock.systemUTC(),
                new CachingConnectionFactory(consumeClient), new MaterialMessaging.Limits(1, 1, 1, 1));
    }

    private static void verifyOutboxDelivery(Channel channel, String probe, JdbcTemplate jdbc,
            TransactionTemplate transactions, MaterialTasks tasks, ConsumerTraffic traffic,
            MaterialExtractions extractions, MaterialCleanups cleanups, UUID epoch) throws Exception {
        UUID rolledBack = UUID.randomUUID();
        transactions.executeWithoutResult(status -> {
            tasks.extraction(rolledBack, 0, 1, Instant.now());
            status.setRollbackOnly();
        });
        assertTrue(await(channel, probe, Duration.ofMillis(1200)).isEmpty(),
                "rolled-back task was delivered");

        UUID extract = UUID.randomUUID();
        UUID cleanup = UUID.randomUUID();
        UUID material = UUID.randomUUID();
        UUID version = extract;
        var deletion = new MaterialCleanups.Deletion(cleanup, "test/object", false, false);
        when(cleanups.claim(eq(cleanup), eq("test/object"), any(Instant.class)))
                .thenReturn(Optional.of(deletion));
        var candidate = new PublicationPort.Candidate(PublicationPort.Kind.MATERIAL, material, version, 2,
                "fp-index");
        var intent = new PublicationPort.Intent(candidate, null, 1L, "fp-index");
        var retired = new PublicationPort.RetiredScope(candidate, "scope-index");
        transactions.executeWithoutResult(status -> {
            tasks.extraction(extract, 0, 1, Instant.now());
            tasks.cleanup(cleanup, "test/object", Instant.now());
            tasks.indexWrite(intent, Instant.now());
            tasks.indexCleanup(retired, Instant.now());
        });
        List<MessageEnvelope> delivered = new ArrayList<>();
        Instant deadline = Instant.now().plusSeconds(8);
        while (delivered.size() < 4 && Instant.now().isBefore(deadline)) {
            delivered.addAll(await(channel, probe, Duration.ofMillis(200)));
        }
        assertEquals(4, delivered.size(), "expected four committed tasks");
        assertEquals(Set.of(extract, cleanup, material), delivered.stream()
                .map(MessageEnvelope::sourceId).collect(java.util.stream.Collectors.toSet()));
        var write = delivered.stream().filter(m -> m.routingKey().equals(IndexMessageCodec.MATERIAL_ROUTING_KEY))
                .findFirst().orElseThrow();
        assertEquals(intent, new IndexMessageCodec().decodeIntent(write));
        var indexCleanup = delivered.stream()
                .filter(m -> m.routingKey().equals(IndexMessageCodec.CLEANUP_ROUTING_KEY))
                .findFirst().orElseThrow();
        assertEquals(retired, new IndexMessageCodec().decodeRetiredScope(indexCleanup));
        verifyMaterialTasks(jdbc, traffic, extractions, cleanups, extract, cleanup, deletion, epoch);

        Instant due = Instant.now().plusSeconds(2);
        UUID retry = UUID.randomUUID();
        transactions.executeWithoutResult(status -> tasks.extraction(retry, 1, 2, due));
        assertTrue(await(channel, probe, Duration.ofMillis(800)).isEmpty(),
                "future retry was delivered before its available time");
        List<MessageEnvelope> early = await(channel, probe, Duration.ofSeconds(8));
        assertEquals(1, early.size());
        assertEquals(retry, early.getFirst().sourceId());
        assertFalse(Instant.now().isBefore(due), "future retry was delivered early");
        await("retry extraction acknowledged and receipt completed", () ->
                traffic.deliveries() >= 3 && traffic.acknowledgements() >= 3
                        && completedReceipts(jdbc, retry, "material.extraction", "1") == 1);
        assertEquals(3, traffic.deliveries(), "expected three material task deliveries");
        assertEquals(3, traffic.acknowledgements(), "expected three material task acknowledgements");
        assertEquals(1, completedReceipts(jdbc, retry, "material.extraction", "1"));
        verify(extractions).run(eq(retry), eq(1), eq(epoch), any(Instant.class));
    }

    private static void verifyMaterialTasks(JdbcTemplate jdbc, ConsumerTraffic traffic,
            MaterialExtractions extractions, MaterialCleanups cleanups, UUID extract, UUID cleanup,
            MaterialCleanups.Deletion deletion, UUID epoch) throws Exception {
        await("two material tasks completed and acknowledged", () ->
                completedReceipts(jdbc, extract, "material.extraction", "0") == 1
                        && completedReceipts(jdbc, cleanup, "material.cleanup", "1") == 1
                        && traffic.deliveries() >= 2 && traffic.acknowledgements() >= 2);
        assertEquals(1, completedReceipts(jdbc, extract, "material.extraction", "0"));
        assertEquals(1, completedReceipts(jdbc, cleanup, "material.cleanup", "1"));
        assertEquals(2, traffic.deliveries(), "expected two material task deliveries");
        assertEquals(2, traffic.acknowledgements(), "expected two material task acknowledgements");
        verify(extractions).run(eq(extract), eq(0), eq(epoch), any(Instant.class));
        verify(cleanups).delete(deletion);
        verify(cleanups).markDeleted(eq(deletion), any(Instant.class));
    }

    private static int completedReceipts(JdbcTemplate jdbc, UUID taskId, String consumerName, String scopeKey) {
        Integer count = jdbc.queryForObject("""
                SELECT count(*) FROM public.event_consumer_receipt
                WHERE event_or_task_id = ? AND consumer_name = ? AND scope_key = ?
                  AND receipt_state = 'COMPLETED'
                """, Integer.class, taskId, consumerName, scopeKey);
        return count == null ? 0 : count;
    }

    private static void declareQueue(Channel channel, String queue, String routingKey) throws IOException {
        channel.queueDeclare(queue, true, false, false, null);
        channel.queueBind(queue, MaterialTasks.EXCHANGE, routingKey);
    }

    private static int queueMessageCount(Channel channel, String queue) throws IOException {
        return channel.queueDeclarePassive(queue).getMessageCount();
    }

    private static void await(String description, BooleanSupplier condition) {
        long deadline = System.nanoTime() + Duration.ofSeconds(10).toNanos();
        while (System.nanoTime() < deadline) {
            if (condition.getAsBoolean()) {
                return;
            }
            try {
                Thread.sleep(50);
            } catch (InterruptedException interrupted) {
                Thread.currentThread().interrupt();
                throw new IllegalStateException("Waiting for " + description + " was interrupted", interrupted);
            }
        }
        throw new IllegalStateException("Timed out waiting for " + description);
    }

    private static List<MessageEnvelope> await(Channel channel, String queue, Duration timeout) throws Exception {
        var codec = new MessageEnvelopeCodec();
        Instant deadline = Instant.now().plus(timeout);
        List<MessageEnvelope> messages = new ArrayList<>();
        while (Instant.now().isBefore(deadline)) {
            GetResponse delivery = channel.basicGet(queue, true);
            if (delivery != null) {
                messages.add(codec.decode(delivery.getBody()));
            } else {
                Thread.sleep(20);
            }
        }
        return messages;
    }

    private static ConnectionFactory rabbitClient() {
        String value = System.getProperty("it.testRabbitPort");
        if (value == null || !value.matches("[0-9]+")) {
            throw new IllegalStateException("it.testRabbitPort is required");
        }
        int port = Integer.parseInt(value);
        if (port < 1 || port > 65535) {
            throw new IllegalArgumentException("it.testRabbitPort must be a valid TCP port");
        }
        String vhost = System.getProperty("it.materialRabbitVhost");
        var client = new ConnectionFactory();
        client.setHost("127.0.0.1");
        client.setPort(port);
        client.setVirtualHost(vhost == null || vhost.isBlank() ? "/" : vhost);
        client.setUsername("guest");
        client.setPassword("guest");
        client.setAutomaticRecoveryEnabled(false);
        client.setConnectionTimeout(3000);
        return client;
    }

    private static CachingConnectionFactory publisherConnection(ConnectionFactory client) {
        var connection = new CachingConnectionFactory(client);
        connection.setPublisherConfirmType(CachingConnectionFactory.ConfirmType.CORRELATED);
        connection.setPublisherReturns(true);
        return connection;
    }

    private static final class ConsumerTraffic implements TrafficListener {
        private final AtomicInteger deliveries = new AtomicInteger();
        private final AtomicInteger acknowledgements = new AtomicInteger();

        @Override
        public void read(Command command) {
            if (command.getMethod() instanceof AMQP.Basic.Deliver) {
                deliveries.incrementAndGet();
            }
        }

        @Override
        public void write(Command command) {
            if (command.getMethod() instanceof AMQP.Basic.Ack) {
                acknowledgements.incrementAndGet();
            }
        }

        int deliveries() {
            return deliveries.get();
        }

        int acknowledgements() {
            return acknowledgements.get();
        }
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

    private record AdminSettings(String url, String username, String password) {
        static AdminSettings load(Path file) throws IOException {
            var properties = new Properties();
            try (var reader = Files.newBufferedReader(file)) {
                properties.load(reader);
            }
            return new AdminSettings(properties.getProperty("DATABASE_URL"),
                    properties.getProperty("DATABASE_USERNAME"), properties.getProperty("DATABASE_PASSWORD"));
        }

        String database() {
            return url.substring(url.lastIndexOf('/') + 1);
        }

        PGSimpleDataSource source(String targetDatabase) {
            var source = new PGSimpleDataSource();
            source.setUrl(url.substring(0, url.lastIndexOf('/') + 1) + targetDatabase);
            source.setUser(username);
            source.setPassword(password);
            return source;
        }
    }

    private static AdminSettings adminSettings() throws IOException {
        return AdminSettings.load(Path.of(System.getProperty("it.dbInitEnvFile")));
    }
}
