package io.github.iy88.project2.statistics;

import static org.assertj.core.api.Assertions.assertThat;

import com.rabbitmq.client.AMQP;
import io.github.iy88.project2.contracts.course.LearningPorts;
import io.github.iy88.project2.core.async.consumer.ConsumerReceiptKey;
import io.github.iy88.project2.core.async.consumer.ConsumerReceiptStore;
import io.github.iy88.project2.core.async.message.MessageEnvelope;
import io.github.iy88.project2.core.async.message.MessageEnvelopeCodec;
import io.github.iy88.project2.core.async.message.MessageKind;
import io.github.iy88.project2.material.access.MaterialOpenProjectionOutbox;
import io.github.iy88.project2.postgresql.JpaConsumerReceiptStore;
import io.github.iy88.project2.postgresql.JpaRuntimeStateStore;
import io.github.iy88.project2.postgresql.SpringTransactionRunner;
import io.github.iy88.project2.statistics.messaging.StatisticsMessaging;
import jakarta.persistence.EntityManagerFactory;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Clock;
import java.time.Instant;
import java.util.LinkedHashMap;
import java.util.Map;
import java.util.Optional;
import java.util.Properties;
import java.util.UUID;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.function.BooleanSupplier;
import org.flywaydb.core.Flyway;
import org.hibernate.jpa.HibernatePersistenceProvider;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.condition.EnabledIfSystemProperty;
import org.postgresql.ds.PGSimpleDataSource;
import org.springframework.amqp.rabbit.connection.CachingConnectionFactory;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.orm.jpa.JpaTransactionManager;
import org.springframework.orm.jpa.LocalContainerEntityManagerFactoryBean;
import org.springframework.orm.jpa.SharedEntityManagerCreator;
import org.springframework.orm.jpa.vendor.HibernateJpaVendorAdapter;

/** Real RabbitMQ redelivery regression for the material-open statistics consumer. */
@EnabledIfSystemProperty(named = "it.dbInitEnvFile", matches = ".+")
@EnabledIfSystemProperty(named = "it.testRabbitPort", matches = "[0-9]+")
class StatisticsMaterialOpenRabbitIT {

    @Test
    void interruptedProjectionIsRedeliveredAndProjectsReceiptOnce() throws Exception {
        var admin = AdminSettings.load(Path.of(System.getProperty("it.dbInitEnvFile")));
        String database = "statistics_material_open_it_" + UUID.randomUUID().toString().replace("-", "");
        var adminJdbc = new JdbcTemplate(admin.source(admin.database()));
        adminJdbc.execute("CREATE DATABASE " + database);
        try {
            var source = admin.source(database);
            Flyway.configure().dataSource(source).defaultSchema("public").load().migrate();
            var jdbc = new JdbcTemplate(source);
            UUID epoch = UUID.randomUUID();
            jdbc.update("""
                    INSERT INTO public.async_runtime_state (singleton, gate_state, recovery_epoch, topology_version)
                    VALUES (true, 'OPEN', ?, 'statistics-material-open-it')
                    """, epoch);

            var facts = new CommittedFactsWithoutScan();
            var factId = UUID.randomUUID();
            for (int index = 0; index < 201; index++) {
                facts.add(materialOpen(UUID.randomUUID()));
            }
            facts.add(materialOpen(factId));
            try (var factory = entityManagerFactory(source)) {
                var manager = new JpaTransactionManager(factory);
                var entities = SharedEntityManagerCreator.createSharedEntityManager(factory);
                var projector = new MaterialOpenProjector(new LearningRepository(entities), facts);
                var worker = new MaterialOpenProjectionWorker(projector, ignored -> { });
                var runtime = new JpaRuntimeStateStore(entities);
                var storedReceipts = new JpaConsumerReceiptStore(entities);
                var failNextCompletion = new AtomicBoolean(true);
                ConsumerReceiptStore receipts = new ConsumerReceiptStore() {
                    @Override
                    public boolean claim(ConsumerReceiptKey key, Instant claimedAt) {
                        return storedReceipts.claim(key, claimedAt);
                    }

                    @Override
                    public void complete(ConsumerReceiptKey key) {
                        if (failNextCompletion.getAndSet(false)) {
                            throw new IllegalStateException("receipt completion interrupted before commit");
                        }
                        storedReceipts.complete(key);
                    }
                };
                var client = new com.rabbitmq.client.ConnectionFactory();
                client.setHost("127.0.0.1");
                client.setPort(Integer.getInteger("it.testRabbitPort"));
                client.setUsername(System.getProperty("it.testRabbitUsername", "guest"));
                client.setPassword(System.getProperty("it.testRabbitPassword", "guest"));
                String vhost = System.getProperty("it.testRabbitVhost");
                if (vhost != null && !vhost.isBlank()) {
                    client.setVirtualHost(vhost);
                }
                try (var connection = client.newConnection();
                        var channel = connection.createChannel()) {
                    declareTopology(channel);
                    assertThat(queueMessageCount(channel)).isZero();
                    var consumerFactory = new CachingConnectionFactory(client);
                    try (var messaging = new StatisticsMessaging(runtime, receipts,
                            new SpringTransactionRunner(manager), worker, Clock.systemUTC(),
                            consumerFactory, new StatisticsMessaging.Limits(1, 1))) {
                        messaging.start();
                        await("consumer subscribed", () -> Boolean.TRUE.equals(
                                messaging.queueSubscriptions().get(StatisticsMessaging.QUEUE)));
                        MessageEnvelope envelope = validEnvelope(epoch, factId);
                        publish(channel, envelope);

                        await("redelivered projection committed", () -> projectionCount(jdbc, factId) == 1
                                && completedReceiptCount(jdbc, factId) == 1);
                        assertThat(failNextCompletion.get()).isFalse();
                        assertThat(facts.readCount()).isEqualTo(2);
                        assertThat(facts.scanCount()).isZero();
                        assertThat(projectionCount(jdbc, factId)).isOne();
                        assertThat(receiptCount(jdbc, factId)).isOne();

                        publish(channel, envelope);
                        await("duplicate delivery acknowledged", () -> queueMessageCount(channel) == 0);
                        Thread.sleep(150);
                        assertThat(projectionCount(jdbc, factId)).isOne();
                        assertThat(receiptCount(jdbc, factId)).isOne();
                        assertThat(facts.readCount()).isEqualTo(2);
                        assertThat(facts.scanCount()).isZero();

                        consumerFactory.resetConnection();
                        await("lost subscription is unready", () -> !Boolean.TRUE.equals(
                                messaging.queueSubscriptions().get(StatisticsMessaging.QUEUE)));
                        await("consumer resubscribed", () -> Boolean.TRUE.equals(
                                messaging.queueSubscriptions().get(StatisticsMessaging.QUEUE)));
                    }
                    await("processed delivery acknowledged before close", () -> queueMessageCount(channel) == 0);
                }
            }
        } finally {
            adminJdbc.execute("DROP DATABASE IF EXISTS " + database + " WITH (FORCE)");
        }
    }

    private static void declareTopology(com.rabbitmq.client.Channel channel) throws IOException {
        channel.exchangeDeclare(MaterialOpenProjectionOutbox.EXCHANGE, "direct", true);
        String queue = StatisticsMessaging.QUEUE;
        channel.queueDeclare(queue, true, false, false, null);
        channel.queueBind(queue, MaterialOpenProjectionOutbox.EXCHANGE,
                MaterialOpenProjectionOutbox.ROUTING_KEY);
    }

    private static void publish(com.rabbitmq.client.Channel channel, MessageEnvelope envelope) throws IOException {
        var properties = new AMQP.BasicProperties.Builder()
                .messageId(envelope.messageId().toString())
                .contentType("application/json")
                .deliveryMode(2)
                .build();
        channel.basicPublish(MaterialOpenProjectionOutbox.EXCHANGE, MaterialOpenProjectionOutbox.ROUTING_KEY,
                properties, new MessageEnvelopeCodec().encode(envelope));
    }

    private static int queueMessageCount(com.rabbitmq.client.Channel channel) {
        try {
            return channel.queueDeclarePassive(StatisticsMessaging.QUEUE).getMessageCount();
        } catch (IOException failure) {
            return -1;
        }
    }

    private static MessageEnvelope validEnvelope(UUID epoch, UUID factId) {
        return new MessageEnvelope(UUID.randomUUID(), epoch, MessageKind.TASK,
                MaterialOpenProjectionOutbox.SCHEMA_VERSION, MaterialOpenProjectionOutbox.PRODUCER,
                MaterialOpenProjectionOutbox.SOURCE_TYPE, factId, 1, factId,
                MaterialOpenProjectionOutbox.EXCHANGE, MaterialOpenProjectionOutbox.ROUTING_KEY, 1,
                factId.toString(), null, null);
    }

    private static LearningPorts.MaterialOpen materialOpen(UUID eventId) {
        return new LearningPorts.MaterialOpen(eventId, UUID.randomUUID(), UUID.randomUUID(),
                LearningPorts.ActorRole.STUDENT, true, Instant.now(), UUID.randomUUID(), UUID.randomUUID(),
                UUID.randomUUID(), LearningPorts.MaterialSource.DIRECT_LINK, null, null, null);
    }

    private static int projectionCount(JdbcTemplate jdbc, UUID eventId) {
        Integer count = jdbc.queryForObject(
                "SELECT count(*) FROM public.material_open_projection WHERE event_id = ?", Integer.class, eventId);
        return count == null ? 0 : count;
    }

    private static int receiptCount(JdbcTemplate jdbc, UUID factId) {
        Integer count = jdbc.queryForObject("""
                SELECT count(*) FROM public.event_consumer_receipt
                WHERE event_or_task_id = ? AND consumer_name = ? AND scope_key = ?
                """, Integer.class, factId, StatisticsMessaging.CONSUMER_NAME, StatisticsMessaging.SCOPE_KEY);
        return count == null ? 0 : count;
    }

    private static int completedReceiptCount(JdbcTemplate jdbc, UUID factId) {
        Integer count = jdbc.queryForObject("""
                SELECT count(*) FROM public.event_consumer_receipt
                WHERE event_or_task_id = ? AND consumer_name = ? AND scope_key = ?
                  AND receipt_state = 'COMPLETED'
                """, Integer.class, factId, StatisticsMessaging.CONSUMER_NAME, StatisticsMessaging.SCOPE_KEY);
        return count == null ? 0 : count;
    }

    private static void await(String description, BooleanSupplier condition) {
        long deadline = System.nanoTime() + TimeUnit.SECONDS.toNanos(20);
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
        factory.setPackagesToScan("io.github.iy88.project2.postgresql", "io.github.iy88.project2.statistics");
        factory.setJpaVendorAdapter(new HibernateJpaVendorAdapter());
        factory.setJpaPropertyMap(Map.of(
                "hibernate.hbm2ddl.auto", "none",
                "hibernate.physical_naming_strategy",
                "org.hibernate.boot.model.naming.PhysicalNamingStrategySnakeCaseImpl",
                "hibernate.connection.provider_disables_autocommit", "false"));
        factory.afterPropertiesSet();
        return factory.getObject();
    }

    private static final class CommittedFactsWithoutScan implements LearningPorts.MaterialOpenFacts {
        private final Map<UUID, LearningPorts.MaterialOpen> facts = new LinkedHashMap<>();
        private int reads;
        private int scans;

        synchronized void add(LearningPorts.MaterialOpen fact) {
            facts.put(fact.eventId(), fact);
        }

        synchronized int readCount() {
            return reads;
        }

        synchronized int scanCount() {
            return scans;
        }

        @Override
        public synchronized Optional<LearningPorts.MaterialOpen> findCommitted(UUID eventId) {
            reads++;
            return Optional.ofNullable(facts.get(eventId));
        }

        @Override
        public synchronized LearningPorts.MaterialOpenPage readCommitted(String cursor, int limit) {
            scans++;
            throw new AssertionError("The broker test does not run the feed scan");
        }
    }

    private record AdminSettings(String url, String username, String password) {
        static AdminSettings load(Path file) throws IOException {
            var properties = new Properties();
            try (var reader = Files.newBufferedReader(file, StandardCharsets.UTF_8)) {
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
