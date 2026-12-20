package io.github.iy88.project2.statistics;

import static org.assertj.core.api.Assertions.assertThat;
import static org.junit.jupiter.api.Assumptions.assumeTrue;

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
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.function.BooleanSupplier;
import org.flywaydb.core.Flyway;
import org.hibernate.jpa.HibernatePersistenceProvider;
import org.junit.jupiter.api.Test;
import org.postgresql.ds.PGSimpleDataSource;
import org.springframework.amqp.rabbit.connection.CachingConnectionFactory;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.orm.jpa.JpaTransactionManager;
import org.springframework.orm.jpa.LocalContainerEntityManagerFactoryBean;
import org.springframework.orm.jpa.SharedEntityManagerCreator;
import org.springframework.orm.jpa.vendor.HibernateJpaVendorAdapter;

/**
 * Real RabbitMQ redelivery regression for the material-open statistics consumer. Legacy runs use
 * it.dbInitEnvFile and it.testRabbitPort; explicit runs use -Dit.statisticsRabbit=true with the
 * isolated local RabbitMQ settings loaded from it.envFile.
 */
class StatisticsMaterialOpenRabbitIT {

    @Test
    void interruptedProjectionIsRedeliveredAndProjectsReceiptOnce() throws Exception {
        var environment = loadTestEnvironment();
        var admin = environment.admin();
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
                runBrokerScenario(jdbc, factory, environment.rabbit(), facts, factId, epoch);
            }
        } finally {
            adminJdbc.execute("DROP DATABASE IF EXISTS " + database + " WITH (FORCE)");
        }
    }

    private static TestEnvironment loadTestEnvironment() throws IOException {
        boolean explicitRabbit = Boolean.getBoolean("it.statisticsRabbit");
        if (!explicitRabbit) {
            String port = System.getProperty("it.testRabbitPort");
            String dbFile = System.getProperty("it.dbInitEnvFile");
            assumeTrue(dbFile != null && !dbFile.isBlank() && port != null && port.matches("[0-9]+"),
                    "Set -Dit.statisticsRabbit=true or provide it.dbInitEnvFile and it.testRabbitPort");
        }
        String dbInitFile = System.getProperty("it.dbInitEnvFile");
        if (dbInitFile == null || dbInitFile.isBlank()) {
            throw new IllegalStateException("it.dbInitEnvFile is required when it.statisticsRabbit=true");
        }
        var admin = AdminSettings.load(Path.of(dbInitFile));
        var rabbit = explicitRabbit ? loadRabbitFromEnvFile() : StatisticsRabbitTestEnvironment.legacy();
        return new TestEnvironment(admin, rabbit);
    }

    private static void runBrokerScenario(JdbcTemplate jdbc, EntityManagerFactory factory,
            StatisticsRabbitTestEnvironment rabbit, CommittedFactsWithoutScan facts,
            UUID factId, UUID epoch) throws Exception {
        var manager = new JpaTransactionManager(factory);
        var entities = SharedEntityManagerCreator.createSharedEntityManager(factory);
        var projector = new MaterialOpenProjector(new LearningRepository(entities), facts);
        var worker = new MaterialOpenProjectionWorker(projector, ignored -> { });
        var runtime = new JpaRuntimeStateStore(entities);
        var receipts = new InterruptingReceiptStore(new JpaConsumerReceiptStore(entities));
        var client = rabbit.connectionFactory();
        try (var connection = client.newConnection();
                var channel = connection.createChannel()) {
            declareTopology(channel);
            assertThat(queueMessageCount(channel)).isZero();
            var consumerFactory = new CachingConnectionFactory(client);
            try (var messaging = new StatisticsMessaging(runtime, receipts,
                    new SpringTransactionRunner(manager), worker, Clock.systemUTC(),
                    consumerFactory, new StatisticsMessaging.Limits(1, 4))) {
                messaging.start();
                await("consumer subscribed", () -> Boolean.TRUE.equals(
                        messaging.queueSubscriptions().get(StatisticsMessaging.QUEUE)));
                MessageEnvelope envelope = validEnvelope(epoch, factId);
                publish(channel, envelope);
                verifyInterruptedDelivery(jdbc, rabbit, facts, receipts, factId);
                verifyRedeliveredCommit(jdbc, rabbit, facts, receipts, factId);
                verifyDuplicateDelivery(channel, jdbc, rabbit, facts, envelope, factId);
                verifyReconnectResubscribes(messaging, consumerFactory);
            }
            await("processed delivery acknowledged before close", () -> queueMessageCount(channel) == 0);
        }
    }

    private static void verifyInterruptedDelivery(JdbcTemplate jdbc, StatisticsRabbitTestEnvironment rabbit,
            CommittedFactsWithoutScan facts, InterruptingReceiptStore receipts, UUID factId) {
        try {
            await("failed delivery requeued and redelivered",
                    () -> receipts.redeliveredClaimEntered.getCount() == 0);
            assertThat(receipts.failNextCompletion.get()).isFalse();
            assertThat(receipts.claimAttempts.get()).isEqualTo(2);
            assertThat(rabbit.requeuedNacks()).isOne();
            assertThat(rabbit.redeliveries()).isOne();
            assertThat(projectionCount(jdbc, factId)).isZero();
            assertThat(receiptCount(jdbc, factId)).isZero();
            assertThat(completedReceiptCount(jdbc, factId)).isZero();
            assertThat(facts.readCount()).isEqualTo(1);
            assertThat(facts.scanCount()).isZero();
        } finally {
            receipts.releaseRedeliveredClaim.countDown();
        }
    }

    private static void verifyRedeliveredCommit(JdbcTemplate jdbc, StatisticsRabbitTestEnvironment rabbit,
            CommittedFactsWithoutScan facts, InterruptingReceiptStore receipts, UUID factId) {
        await("redelivered projection committed", () -> projectionCount(jdbc, factId) == 1
                && completedReceiptCount(jdbc, factId) == 1);
        assertThat(receipts.failNextCompletion.get()).isFalse();
        assertThat(facts.readCount()).isEqualTo(2);
        assertThat(facts.scanCount()).isZero();
        assertThat(projectionCount(jdbc, factId)).isOne();
        assertThat(receiptCount(jdbc, factId)).isOne();
        assertThat(rabbit.redeliveries()).isOne();
    }

    private static void verifyDuplicateDelivery(com.rabbitmq.client.Channel channel, JdbcTemplate jdbc,
            StatisticsRabbitTestEnvironment rabbit, CommittedFactsWithoutScan facts,
            MessageEnvelope envelope, UUID factId) throws IOException {
        publish(channel, envelope);
        await("duplicate delivery acknowledged", () -> queueMessageCount(channel) == 0
                && rabbit.acknowledgements() >= 2);
        assertThat(projectionCount(jdbc, factId)).isOne();
        assertThat(receiptCount(jdbc, factId)).isOne();
        assertThat(facts.readCount()).isEqualTo(2);
        assertThat(facts.scanCount()).isZero();
        assertThat(rabbit.redeliveries()).isOne();
    }

    private static void verifyReconnectResubscribes(
            StatisticsMessaging messaging, CachingConnectionFactory consumerFactory) {
        consumerFactory.resetConnection();
        await("lost subscription is unready", () -> !Boolean.TRUE.equals(
                messaging.queueSubscriptions().get(StatisticsMessaging.QUEUE)));
        await("consumer resubscribed", () -> Boolean.TRUE.equals(
                messaging.queueSubscriptions().get(StatisticsMessaging.QUEUE)));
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

    private static StatisticsRabbitTestEnvironment loadRabbitFromEnvFile() throws IOException {
        String envFile = System.getProperty("it.envFile");
        if (envFile == null || envFile.isBlank()) {
            throw new IllegalStateException("it.envFile is required when it.statisticsRabbit=true");
        }
        return StatisticsRabbitTestEnvironment.load(Path.of(envFile));
    }

    private static void awaitLatch(CountDownLatch latch) {
        try {
            if (!latch.await(20, TimeUnit.SECONDS)) {
                throw new IllegalStateException("Timed out waiting for the redelivered claim to be released");
            }
        } catch (InterruptedException interrupted) {
            Thread.currentThread().interrupt();
            throw new IllegalStateException("Interrupted while waiting for the redelivered claim", interrupted);
        }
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

    private static final class InterruptingReceiptStore implements ConsumerReceiptStore {
        private final ConsumerReceiptStore delegate;
        private final AtomicBoolean failNextCompletion = new AtomicBoolean(true);
        private final AtomicInteger claimAttempts = new AtomicInteger();
        private final CountDownLatch redeliveredClaimEntered = new CountDownLatch(1);
        private final CountDownLatch releaseRedeliveredClaim = new CountDownLatch(1);

        InterruptingReceiptStore(ConsumerReceiptStore delegate) {
            this.delegate = delegate;
        }

        @Override
        public boolean claim(ConsumerReceiptKey key, Instant claimedAt) {
            if (claimAttempts.incrementAndGet() == 2) {
                redeliveredClaimEntered.countDown();
                awaitLatch(releaseRedeliveredClaim);
            }
            return delegate.claim(key, claimedAt);
        }

        @Override
        public void complete(ConsumerReceiptKey key) {
            if (failNextCompletion.getAndSet(false)) {
                throw new IllegalStateException("receipt completion interrupted before commit");
            }
            delegate.complete(key);
        }
    }

    private record TestEnvironment(AdminSettings admin, StatisticsRabbitTestEnvironment rabbit) { }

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
