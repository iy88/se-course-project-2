package io.github.iy88.project2.material.messaging;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.Mockito.mock;

import com.rabbitmq.client.Channel;
import com.rabbitmq.client.GetResponse;
import io.github.iy88.project2.contracts.course.IndexMessageCodec;
import io.github.iy88.project2.contracts.course.PublicationPort;
import io.github.iy88.project2.core.async.consumer.ConsumerReceiptStore;
import io.github.iy88.project2.core.async.message.MessageEnvelope;
import io.github.iy88.project2.core.async.message.MessageEnvelopeCodec;
import io.github.iy88.project2.core.async.outbox.OutboxPublisher;
import io.github.iy88.project2.core.async.transaction.TransactionRunner;
import io.github.iy88.project2.material.extraction.MaterialExtractions;
import io.github.iy88.project2.material.tasks.MaterialTasks;
import io.github.iy88.project2.material.upload.MaterialCleanups;
import io.github.iy88.project2.postgresql.JpaOutboxStore;
import io.github.iy88.project2.postgresql.JpaRuntimeStateStore;
import io.github.iy88.project2.postgresql.PostgresNotificationListener;
import io.github.iy88.project2.postgresql.PostgresOutboxNotification;
import io.github.iy88.project2.rabbitmq.OutboxRabbitTransport;
import io.github.iy88.project2.rabbitmq.RabbitPublisher;
import jakarta.persistence.EntityManagerFactory;
import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.util.ArrayList;
import java.util.List;
import java.util.Properties;
import java.util.Set;
import java.util.UUID;
import java.util.function.Supplier;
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
            runScenario(source, epoch);
        } finally {
            adminJdbc.execute("DROP DATABASE " + database + " WITH (FORCE)");
        }
    }

    private static void runScenario(PGSimpleDataSource source, UUID epoch) throws Exception {
        int port = Integer.getInteger("it.testRabbitPort");
        var client = new com.rabbitmq.client.ConnectionFactory();
        client.setHost("127.0.0.1");
        client.setPort(port);
        client.setUsername("guest");
        client.setPassword("guest");
        try (var connection = client.newConnection(); var channel = connection.createChannel();
                var factory = entityManagerFactory(source)) {
            channel.exchangeDeclare(MaterialTasks.EXCHANGE, "direct", true);
            declareQueue(channel, MaterialTasks.EXTRACT_QUEUE, MaterialTasks.EXTRACT_ROUTING_KEY);
            declareQueue(channel, MaterialTasks.CLEANUP_QUEUE, MaterialTasks.CLEANUP_ROUTING_KEY);
            declareQueue(channel, IndexMessageCodec.DESTINATION + "." + IndexMessageCodec.MATERIAL_ROUTING_KEY,
                    IndexMessageCodec.MATERIAL_ROUTING_KEY);
            declareQueue(channel, IndexMessageCodec.DESTINATION + "." + IndexMessageCodec.CLEANUP_ROUTING_KEY,
                    IndexMessageCodec.CLEANUP_ROUTING_KEY);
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
            var publish = new CachingConnectionFactory(client);
            publish.setPublisherConfirmType(CachingConnectionFactory.ConfirmType.CORRELATED);
            publish.setPublisherReturns(true);
            var consume = new CachingConnectionFactory(client);
            TransactionRunner runner = new TransactionRunner() {
                @Override
                public <T> T inTransaction(Supplier<T> work) {
                    return work.get();
                }
            };
            var messaging = new MaterialMessaging(outbox, runtime, mock(ConsumerReceiptStore.class), runner,
                    mock(MaterialExtractions.class), mock(MaterialCleanups.class), Clock.systemUTC(), publish,
                    consume, Duration.ofSeconds(5), new MaterialMessaging.Limits(20, 1, 1, 1, 1), source);
            try {
                messaging.start();
                PostgresNotificationListener listener = listenerOf(messaging);
                assertTrue(listener.awaitReady(Duration.ofSeconds(5)), "LISTEN connection did not become ready");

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
                UUID version = UUID.randomUUID();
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

                Instant due = Instant.now().plusSeconds(2);
                UUID retry = UUID.randomUUID();
                transactions.executeWithoutResult(status -> tasks.extraction(retry, 1, 2, due));
                assertTrue(await(channel, probe, Duration.ofMillis(800)).isEmpty(),
                        "future retry was delivered before its available time");
                List<MessageEnvelope> early = await(channel, probe, Duration.ofSeconds(8));
                assertEquals(1, early.size());
                assertEquals(retry, early.getFirst().sourceId());
                assertFalse(Instant.now().isBefore(due), "future retry was delivered early");
            } finally {
                if (listenerOf(messaging) != null) {
                    listenerOf(messaging).close();
                }
                messaging.close();
            }
        }
    }

    private static PostgresNotificationListener listenerOf(MaterialMessaging messaging) {
        try {
            var field = MaterialMessaging.class.getDeclaredField("listener");
            field.setAccessible(true);
            return (PostgresNotificationListener) field.get(messaging);
        } catch (ReflectiveOperationException failure) {
            throw new IllegalStateException(failure);
        }
    }

    private static void declareQueue(Channel channel, String queue, String routingKey) throws IOException {
        channel.queueDeclare(queue, true, false, false, null);
        channel.queueBind(queue, MaterialTasks.EXCHANGE, routingKey);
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
