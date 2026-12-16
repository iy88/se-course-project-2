package io.github.iy88.project2.search;

import static org.assertj.core.api.Assertions.assertThat;
import static org.junit.jupiter.api.Assumptions.assumeTrue;

import com.rabbitmq.client.Channel;
import com.rabbitmq.client.Connection;
import com.rabbitmq.client.ConnectionFactory;
import io.github.iy88.project2.contracts.course.CoursePorts;
import io.github.iy88.project2.contracts.course.IndexMessageCodec;
import io.github.iy88.project2.contracts.course.MaterialPorts;
import io.github.iy88.project2.contracts.course.PublicationPort;
import io.github.iy88.project2.core.async.message.MessageEnvelope;
import io.github.iy88.project2.core.async.message.MessageEnvelopeCodec;
import io.github.iy88.project2.core.async.message.MessageKind;
import io.github.iy88.project2.core.async.runtime.AsyncRuntimeState;
import io.github.iy88.project2.core.async.runtime.RuntimeStateStore;
import io.github.iy88.project2.rabbitmq.RabbitPublisher;
import io.github.iy88.project2.search.embedding.EmbeddingService;
import io.github.iy88.project2.search.index.IndexExecutionStore;
import io.github.iy88.project2.search.index.IndexExecutor;
import io.github.iy88.project2.search.index.IndexGenerationStore;
import io.github.iy88.project2.search.index.IndexWorkScheduler;
import io.github.iy88.project2.search.index.IndexWorker;
import io.github.iy88.project2.search.index.ProjectionWriter;
import io.github.iy88.project2.search.index.SnapshotStore;
import io.github.iy88.project2.search.messaging.SearchMessaging;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.sql.Timestamp;
import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.UUID;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.concurrent.TimeUnit;
import java.util.function.BooleanSupplier;
import java.util.function.Supplier;
import java.util.regex.Pattern;
import javax.sql.DataSource;
import org.flywaydb.core.Flyway;
import org.junit.jupiter.api.AfterAll;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.TestInstance;
import org.postgresql.ds.PGSimpleDataSource;
import org.springframework.amqp.rabbit.connection.CachingConnectionFactory;
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.context.ApplicationEventPublisher;
import org.springframework.context.annotation.AnnotationConfigApplicationContext;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.context.event.EventListener;
import org.springframework.core.env.MapPropertySource;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.scheduling.annotation.EnableScheduling;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.TransactionDefinition;
import org.springframework.transaction.annotation.EnableTransactionManagement;
import org.springframework.transaction.annotation.Propagation;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.transaction.support.TransactionTemplate;

/**
 * Opt-in real RabbitMQ and PostgreSQL integration for automatic index wakes. Fallback reconciliation
 * is set to one hour and the test never calls the worker directly. Elasticsearch, Embedding and
 * frozen domain ports are in-memory doubles, so no remote service credentials are required.
 * <p>Enable with loopback system properties (or I02_SEARCH_RABBIT_WAKE_* environment variables):
 * {@code it.searchRabbitWakeDbUrl} (database name must match {@code issue81_wake_it*}),
 * {@code it.searchRabbitWakeDbUser}, {@code it.searchRabbitWakeDbPassword},
 * {@code it.searchRabbitWakeRabbitHost}, {@code it.searchRabbitWakeRabbitPort},
 * {@code it.searchRabbitWakeRabbitVhost} (matching {@code sk03-search-wake-it-*}),
 * {@code it.searchRabbitWakeRabbitUser}, {@code it.searchRabbitWakeRabbitPassword}.
 */
@TestInstance(TestInstance.Lifecycle.PER_CLASS)
class SearchRabbitWakeIT {
    private static final long RECONCILE_INTERVAL_MS = 3_600_000L;
    private static final String EXCHANGE = IndexMessageCodec.DESTINATION;
    private static final String COURSE_QUEUE = EXCHANGE + "." + IndexMessageCodec.COURSE_ROUTING_KEY;
    private static final String MATERIAL_QUEUE = EXCHANGE + "." + IndexMessageCodec.MATERIAL_ROUTING_KEY;
    private static final String CLEANUP_QUEUE = EXCHANGE + "." + IndexMessageCodec.CLEANUP_ROUTING_KEY;
    private static final List<String> ROUTES = List.of(IndexMessageCodec.COURSE_ROUTING_KEY,
            IndexMessageCodec.MATERIAL_ROUTING_KEY, IndexMessageCodec.CLEANUP_ROUTING_KEY);
    private static final MessageEnvelopeCodec ENVELOPES = new MessageEnvelopeCodec();
    private static final IndexMessageCodec MESSAGES = new IndexMessageCodec();
    private static final Pattern DATABASE_URL = Pattern.compile(
            "jdbc:postgresql://(127\\.0\\.0\\.1|localhost|\\[::1\\]):[0-9]+/issue81_wake_it[a-z0-9_]*");
    private static final Pattern VHOST = Pattern.compile("sk03-search-wake-it-[a-z0-9][a-z0-9-]*");

    private static PGSimpleDataSource dataSource;
    private static SearchIndexTestDoubles doubles;
    private static CachingConnectionFactory consumerConnectionFactory;
    private static CachingConnectionFactory publisherConnectionFactory;
    private static RabbitPublisher publisher;
    private static Connection topologyConnection;
    private static Channel topologyChannel;
    private static AnnotationConfigApplicationContext context;
    private static JdbcTemplate jdbc;
    private static IndexGenerationStore generations;
    private static ReceiptRecorder recorder;
    private static UUID recoveryEpoch;

    @BeforeAll
    void start() throws Exception {
        TestSettings settings = loadSettings();
        dataSource = new PGSimpleDataSource();
        dataSource.setURL(settings.databaseUrl());
        dataSource.setUser(settings.databaseUser());
        dataSource.setPassword(settings.databasePassword());
        Flyway.configure().dataSource(dataSource).load().migrate();
        jdbc = new JdbcTemplate(dataSource);
        doubles = new SearchIndexTestDoubles();
        prepareQueues(settings);
        publisherConnectionFactory = publisherConnection(settings);
        consumerConnectionFactory = consumerConnection(settings);
        publisher = new RabbitPublisher(publisherConnectionFactory);
        context = new AnnotationConfigApplicationContext();
        context.getEnvironment().getPropertySources().addFirst(new MapPropertySource("search-wake-it",
                Map.of("SEARCH_INDEX_SCAN_INTERVAL_MS", Long.toString(RECONCILE_INTERVAL_MS))));
        context.register(IndexingConfiguration.class);
        context.refresh();
        jdbc = context.getBean(JdbcTemplate.class);
        generations = context.getBean(IndexGenerationStore.class);
        recorder = context.getBean(ReceiptRecorder.class);
        context.getBean(SearchMessaging.class).start();
        await("all search queue consumers", Duration.ofSeconds(30),
                () -> hasConsumer(COURSE_QUEUE) && hasConsumer(MATERIAL_QUEUE) && hasConsumer(CLEANUP_QUEUE));
    }

    private static boolean hasConsumer(String queue) {
        try {
            return topologyChannel.queueDeclarePassive(queue).getConsumerCount() > 0;
        } catch (java.io.IOException unavailable) {
            return false;
        }
    }

    @AfterAll
    void stop() {
        if (context != null) {
            context.close();
        }
        if (doubles != null) {
            doubles.close();
        }
        if (publisherConnectionFactory != null) {
            publisherConnectionFactory.destroy();
        }
        if (consumerConnectionFactory != null) {
            consumerConnectionFactory.destroy();
        }
        try {
            if (topologyChannel != null) {
                topologyChannel.close();
            }
            if (topologyConnection != null) {
                topologyConnection.close();
            }
        } catch (Exception ignored) {
            // The broker may already be shutting down; no acceptance state is stored in it.
        }
    }

    @BeforeEach
    void reset() throws Exception {
        doubles.reset();
        recorder.clear();
        jdbc.execute("""
                TRUNCATE public.search_index_attempt, public.search_index_retry,
                         public.search_active_scope, public.search_index_cleanup,
                         public.search_scope_retirement, public.search_vector_snapshot,
                         public.search_embedding_generation
                """);
        jdbc.update("UPDATE public.search_index_revision SET revision = 0 WHERE singleton");
        recoveryEpoch = UUID.randomUUID();
        jdbc.update("""
                INSERT INTO public.async_runtime_state
                (singleton, gate_state, recovery_epoch, topology_version)
                VALUES (true, 'OPEN', ?, 'search-wake-it')
                ON CONFLICT (singleton) DO UPDATE
                SET gate_state = 'OPEN', recovery_epoch = EXCLUDED.recovery_epoch,
                    topology_version = EXCLUDED.topology_version
                """, recoveryEpoch);
        for (String route : ROUTES) {
            topologyChannel.queuePurge(EXCHANGE + "." + route);
        }
    }

    @Test
    void realRabbitDeliveryWakesWorkerForAllThreeRoutesWithoutManualScan() throws Exception {
        var course = doubles.registerCourse("course");
        publish(MESSAGES.encode(course.intent()), course.candidate().subjectId(), "course.publication");
        DatabaseAttempt courseAttempt = awaitVerified(course.candidate(), Duration.ofSeconds(15));
        assertThat(courseAttempt.attempt()).isEqualTo(1);
        assertThat(doubles.embedCalls()).isEqualTo(1);
        assertThat(scopeDocumentCount(courseAttempt)).isPositive();
        await("course receipt event", Duration.ofSeconds(5),
                () -> recorder.announced.contains(course.candidate()));

        var material = doubles.registerMaterial("material");
        publish(MESSAGES.encode(material.intent()), material.candidate().subjectId(),
                "material.publication");
        DatabaseAttempt materialAttempt = awaitVerified(material.candidate(), Duration.ofSeconds(15));
        assertThat(materialAttempt.attempt()).isEqualTo(1);
        assertThat(doubles.embedCalls()).isEqualTo(2);
        assertThat(scopeDocumentCount(materialAttempt)).isPositive();
        await("material receipt event", Duration.ofSeconds(5),
                () -> recorder.announced.contains(material.candidate()));
        String materialScope = materialAttempt.indexScope();

        publish(MESSAGES.encode(material.retired(materialScope)), material.candidate().subjectId(),
                "material.retirement");
        await("exact cleanup route", Duration.ofSeconds(15),
                () -> "DONE".equals(cleanupStatus(materialScope)));
        assertThat(scopeDocumentCount(materialAttempt)).isZero();
        assertThat(jdbc.queryForObject("""
                SELECT count(*) FROM public.search_scope_retirement WHERE index_scope = ?
                """, Integer.class, materialScope)).isOne();
        assertThat(recorder.announced).contains(course.candidate(), material.candidate());
        assertThat(recorder.replayed).isNotEmpty()
                .allMatch(receipt -> receipt.outcome() == PublicationPort.Outcome.VERIFIED);
    }

    @Test
    void duplicateDeliveryExecutesTheAttemptAndEmbeddingOnce() throws Exception {
        var duplicate = doubles.registerCourse("duplicate");
        MessageEnvelope original = publish(MESSAGES.encode(duplicate.intent()),
                duplicate.candidate().subjectId(), "course.publication");
        awaitVerified(duplicate.candidate(), Duration.ofSeconds(15));
        assertThat(doubles.embedCalls()).isEqualTo(1);

        publishEnvelope(original);
        var sentinel = doubles.registerCourse("sentinel");
        publish(MESSAGES.encode(sentinel.intent()), sentinel.candidate().subjectId(),
                "course.publication");
        awaitVerified(sentinel.candidate(), Duration.ofSeconds(15));
        Thread.sleep(200);

        assertThat(attemptCount(duplicate.candidate())).isEqualTo(1);
        assertThat(doubles.embedCalls()).isEqualTo(2);
    }

    @Test
    void rabbitConsumerDoesNotWaitForEmbeddingWhileTheWorkerRuns() throws Exception {
        var entered = doubles.blockNextEmbedding();
        var first = doubles.registerCourse("blocked");
        publish(MESSAGES.encode(first.intent()), first.candidate().subjectId(), "course.publication");
        assertThat(entered.await(15, TimeUnit.SECONDS)).isTrue();

        var second = doubles.registerCourse("while-blocked");
        publish(MESSAGES.encode(second.intent()), second.candidate().subjectId(), "course.publication");
        await("second delivery registered on consumer thread", Duration.ofSeconds(5),
                () -> attemptCount(second.candidate()) == 1);
        assertThat(attemptStatus(second.candidate())).isEqualTo("PENDING");

        doubles.releaseEmbedding();
        awaitVerified(first.candidate(), Duration.ofSeconds(15));
        awaitVerified(second.candidate(), Duration.ofSeconds(15));
        assertThat(doubles.embedCalls()).isEqualTo(2);
    }

    @Test
    void delayedRetryRunsAtItsDueDateWithoutScanOrEarlyExecution() throws Exception {
        doubles.failNextEmbedding();
        var course = doubles.registerCourse("retry");
        publish(MESSAGES.encode(course.intent()), course.candidate().subjectId(), "course.publication");
        DatabaseAttempt failed = await("retry wait attempt", Duration.ofSeconds(15),
                () -> latestAttempt(course.candidate()).filter(attempt ->
                        "RETRY_WAIT".equals(attempt.status())
                                && "RETRYABLE_FAILURE".equals(attempt.outcome())).orElse(null));
        assertThat(failed.attempt()).isEqualTo(1);
        Instant nextAttemptAt = failed.nextAttemptAt();
        assertThat(nextAttemptAt).isNotNull();
        assertThat(Duration.between(failed.finishedAt(), nextAttemptAt)).isBetween(
                Duration.ofMillis(4_500), Duration.ofSeconds(6));
        assertThat(attemptCount(course.candidate())).isEqualTo(1);
        Thread.sleep(1_000);
        assertThat(attemptCount(course.candidate())).isEqualTo(1);

        DatabaseAttempt retried = awaitVerified(course.candidate(), Duration.ofSeconds(12));
        assertThat(retried.attempt()).isEqualTo(2);
        assertThat(retried.createdAt()).isAfterOrEqualTo(nextAttemptAt);
        assertThat(doubles.embedCalls()).isEqualTo(2);
        await("retried receipt event", Duration.ofSeconds(5),
                () -> recorder.replayed.stream().anyMatch(receipt ->
                        receipt.execution().attempt() == 2
                                && receipt.outcome() == PublicationPort.Outcome.VERIFIED));
    }

    private static TestSettings loadSettings() {
        String dbUrl = setting("it.searchRabbitWakeDbUrl", "I02_SEARCH_RABBIT_WAKE_DB_URL");
        String dbUser = setting("it.searchRabbitWakeDbUser", "I02_SEARCH_RABBIT_WAKE_DB_USER");
        String dbPassword = setting("it.searchRabbitWakeDbPassword", "I02_SEARCH_RABBIT_WAKE_DB_PASSWORD");
        String rabbitHost = setting("it.searchRabbitWakeRabbitHost", "I02_SEARCH_RABBIT_WAKE_RABBIT_HOST");
        String rabbitPort = setting("it.searchRabbitWakeRabbitPort", "I02_SEARCH_RABBIT_WAKE_RABBIT_PORT");
        String rabbitVhost = setting("it.searchRabbitWakeRabbitVhost",
                "I02_SEARCH_RABBIT_WAKE_RABBIT_VHOST");
        String rabbitUser = setting("it.searchRabbitWakeRabbitUser", "I02_SEARCH_RABBIT_WAKE_RABBIT_USER");
        String rabbitPassword = setting("it.searchRabbitWakeRabbitPassword",
                "I02_SEARCH_RABBIT_WAKE_RABBIT_PASSWORD");
        assumeTrue(dbUrl != null && dbUser != null && rabbitHost != null && rabbitPort != null
                && rabbitVhost != null && rabbitUser != null && rabbitPassword != null,
                "Set the loopback PostgreSQL and RabbitMQ search-wake IT properties described in the test javadoc");
        if (!DATABASE_URL.matcher(dbUrl).matches()) {
            throw new IllegalArgumentException("Use a dedicated loopback issue81_wake_it PostgreSQL database");
        }
        if (!List.of("127.0.0.1", "localhost", "::1", "[::1]").contains(rabbitHost)) {
            throw new IllegalArgumentException("RabbitMQ search-wake IT requires a loopback host");
        }
        if (!VHOST.matcher(rabbitVhost).matches()) {
            throw new IllegalArgumentException("Use a dedicated sk03-search-wake-it RabbitMQ vhost");
        }
        int port;
        try {
            port = Integer.parseInt(rabbitPort);
        } catch (NumberFormatException invalid) {
            throw new IllegalArgumentException("RABBITMQ port must be an integer", invalid);
        }
        if (port < 1 || port > 65_535) {
            throw new IllegalArgumentException("RABBITMQ port is out of range");
        }
        return new TestSettings(dbUrl, dbUser, dbPassword == null ? "" : dbPassword, rabbitHost, port,
                rabbitVhost, rabbitUser, rabbitPassword);
    }

    private static String setting(String property, String environment) {
        String value = System.getProperty(property);
        if (value == null || value.isBlank()) {
            value = System.getenv(environment);
        }
        return value == null || value.isBlank() ? null : value.strip();
    }

    private static void prepareQueues(TestSettings settings) throws Exception {
        ConnectionFactory client = clientFactory(settings);
        topologyConnection = client.newConnection();
        topologyChannel = topologyConnection.createChannel();
        topologyChannel.exchangeDeclare(EXCHANGE, "direct", true);
        for (String route : ROUTES) {
            String queue = EXCHANGE + "." + route;
            topologyChannel.queueDeclare(queue, true, false, false, Map.of(
                    "x-queue-type", "quorum", "x-quorum-initial-group-size", 1));
            topologyChannel.queueBind(queue, EXCHANGE, route);
        }
    }

    private static ConnectionFactory clientFactory(TestSettings settings) {
        ConnectionFactory client = new ConnectionFactory();
        client.setHost(settings.rabbitHost());
        client.setPort(settings.rabbitPort());
        client.setVirtualHost(settings.rabbitVhost());
        client.setUsername(settings.rabbitUser());
        client.setPassword(settings.rabbitPassword());
        client.setAutomaticRecoveryEnabled(false);
        client.setConnectionTimeout(3_000);
        return client;
    }

    private static CachingConnectionFactory publisherConnection(TestSettings settings) {
        var connection = new CachingConnectionFactory(clientFactory(settings));
        connection.setPublisherConfirmType(CachingConnectionFactory.ConfirmType.CORRELATED);
        connection.setPublisherReturns(true);
        return connection;
    }

    private static CachingConnectionFactory consumerConnection(TestSettings settings) {
        return new CachingConnectionFactory(clientFactory(settings));
    }

    private static MessageEnvelope publish(IndexMessageCodec.RoutedPayload routed, UUID subjectId,
            String sourceType) throws Exception {
        UUID messageId = UUID.randomUUID();
        UUID eventId = UUID.randomUUID();
        MessageEnvelope envelope = new MessageEnvelope(messageId, recoveryEpoch, MessageKind.TASK,
                IndexMessageCodec.SCHEMA_VERSION, "search-wake-it", sourceType, subjectId, 1, eventId,
                IndexMessageCodec.DESTINATION, routed.routingKey(), 1, routed.payloadRef(), eventId, eventId);
        publishEnvelope(envelope);
        return envelope;
    }

    private static void publishEnvelope(MessageEnvelope envelope) throws Exception {
        assertThat(publisher.publish(EXCHANGE, envelope.routingKey(), envelope.messageId(),
                ENVELOPES.encode(envelope), Duration.ofSeconds(10)))
                .isEqualTo(RabbitPublisher.Outcome.CONFIRMED);
    }

    private static DatabaseAttempt awaitVerified(PublicationPort.Candidate candidate, Duration timeout) {
        return await("verified attempt for " + candidate.subjectId(), timeout,
                () -> latestAttempt(candidate).filter(attempt ->
                        "VERIFIED".equals(attempt.status())).orElse(null));
    }

    private static <T> T await(String description, Duration timeout, Supplier<T> probe) {
        long deadline = System.nanoTime() + timeout.toNanos();
        RuntimeException last = null;
        while (System.nanoTime() < deadline) {
            try {
                T value = probe.get();
                if (value != null) {
                    return value;
                }
            } catch (RuntimeException failure) {
                last = failure;
            }
            sleep(Duration.ofMillis(50));
        }
        throw new AssertionError("Timed out waiting for " + description, last);
    }

    private static void await(String description, Duration timeout, BooleanSupplier condition) {
        long deadline = System.nanoTime() + timeout.toNanos();
        while (System.nanoTime() < deadline) {
            if (condition.getAsBoolean()) {
                return;
            }
            sleep(Duration.ofMillis(50));
        }
        throw new AssertionError("Timed out waiting for " + description);
    }

    private static Optional<DatabaseAttempt> latestAttempt(PublicationPort.Candidate candidate) {
        return jdbc.query("""
                SELECT attempt, status, outcome, model_generation, index_scope,
                       next_attempt_at, created_at, finished_at
                FROM public.search_index_attempt
                WHERE kind = ? AND subject_id = ? AND candidate_id = ? AND publication_epoch = ?
                ORDER BY attempt DESC LIMIT 1
                """, (row, index) -> new DatabaseAttempt(row.getLong("attempt"), row.getString("status"),
                row.getString("outcome"), row.getString("model_generation"), row.getString("index_scope"),
                instant(row, "next_attempt_at"), instant(row, "created_at"), instant(row, "finished_at")),
                candidate.kind().name(), candidate.subjectId(), candidate.candidateId(),
                candidate.publicationEpoch()).stream().findFirst();
    }

    private static Instant instant(ResultSet row, String column) throws SQLException {
        Timestamp value = row.getTimestamp(column);
        return value == null ? null : value.toInstant();
    }

    private static int attemptCount(PublicationPort.Candidate candidate) {
        Integer value = jdbc.queryForObject("""
                SELECT count(*) FROM public.search_index_attempt
                WHERE kind = ? AND subject_id = ? AND candidate_id = ? AND publication_epoch = ?
                """, Integer.class, candidate.kind().name(), candidate.subjectId(), candidate.candidateId(),
                candidate.publicationEpoch());
        return value == null ? 0 : value;
    }

    private static String attemptStatus(PublicationPort.Candidate candidate) {
        return jdbc.queryForObject("""
                SELECT status FROM public.search_index_attempt
                WHERE kind = ? AND subject_id = ? AND candidate_id = ? AND publication_epoch = ?
                ORDER BY attempt DESC LIMIT 1
                """, String.class, candidate.kind().name(), candidate.subjectId(), candidate.candidateId(),
                candidate.publicationEpoch());
    }

    private static String cleanupStatus(String scope) {
        List<String> statuses = jdbc.query(
                "SELECT status FROM public.search_index_cleanup WHERE index_scope = ?",
                (row, index) -> row.getString(1), scope);
        return statuses.isEmpty() ? null : statuses.getFirst();
    }

    private static int scopeDocumentCount(DatabaseAttempt attempt) {
        String index = generations.indexName(attempt.modelGeneration()).orElseThrow();
        return doubles.projection().documentCount(index, attempt.indexScope());
    }

    private static void sleep(Duration duration) {
        try {
            Thread.sleep(duration);
        } catch (InterruptedException interrupted) {
            Thread.currentThread().interrupt();
            throw new IllegalStateException("Search-wake IT wait was interrupted", interrupted);
        }
    }

    private record TestSettings(String databaseUrl, String databaseUser, String databasePassword,
            String rabbitHost, int rabbitPort, String rabbitVhost, String rabbitUser, String rabbitPassword) { }

    private record DatabaseAttempt(long attempt, String status, String outcome, String modelGeneration,
            String indexScope, Instant nextAttemptAt, Instant createdAt, Instant finishedAt) { }

    public static final class ReceiptRecorder {
        private final IndexExecutionStore publications;
        private final TransactionTemplate transactions;
        private final List<PublicationPort.Candidate> announced = new CopyOnWriteArrayList<>();
        private final List<PublicationPort.Receipt> replayed = new CopyOnWriteArrayList<>();

        ReceiptRecorder(IndexExecutionStore publications, PlatformTransactionManager transactions) {
            this.publications = publications;
            this.transactions = new TransactionTemplate(transactions);
            this.transactions.setPropagationBehavior(TransactionDefinition.PROPAGATION_REQUIRES_NEW);
        }

        @EventListener
        public void on(PublicationPort.ReceiptAvailable event) {
            announced.add(event.candidate());
            transactions.executeWithoutResult(status ->
                    publications.lockLatestReceipt(event.candidate()).ifPresent(replayed::add));
        }

        void clear() {
            announced.clear();
            replayed.clear();
        }
    }

    static class JdbcRuntimeStateStore implements RuntimeStateStore {
        private final JdbcTemplate jdbc;

        JdbcRuntimeStateStore(JdbcTemplate jdbc) {
            this.jdbc = jdbc;
        }

        @Override
        public Optional<AsyncRuntimeState> current() {
            return jdbc.query("""
                    SELECT gate_state, recovery_epoch, topology_version
                    FROM public.async_runtime_state WHERE singleton
                    """, (row, index) -> new AsyncRuntimeState(
                    AsyncRuntimeState.GateState.valueOf(row.getString("gate_state")),
                    row.getObject("recovery_epoch", UUID.class), row.getString("topology_version")))
                    .stream().findFirst();
        }

        @Override
        @Transactional(propagation = Propagation.MANDATORY)
        public Optional<AsyncRuntimeState> lockCurrent() {
            return jdbc.query("""
                    SELECT gate_state, recovery_epoch, topology_version
                    FROM public.async_runtime_state WHERE singleton FOR UPDATE
                    """, (row, index) -> new AsyncRuntimeState(
                    AsyncRuntimeState.GateState.valueOf(row.getString("gate_state")),
                    row.getObject("recovery_epoch", UUID.class), row.getString("topology_version")))
                    .stream().findFirst();
        }
    }

    @Configuration(proxyBeanMethods = false)
    @EnableTransactionManagement(proxyTargetClass = true)
    @EnableScheduling
    static class IndexingConfiguration {
        @Bean
        DataSource dataSource() {
            return dataSource;
        }

        @Bean
        JdbcTemplate jdbcTemplate(DataSource source) {
            return new JdbcTemplate(source);
        }

        @Bean
        PlatformTransactionManager transactionManager(DataSource source) {
            return new org.springframework.jdbc.datasource.DataSourceTransactionManager(source);
        }

        @Bean
        Clock clock() {
            return Clock.systemUTC();
        }

        @Bean
        RuntimeStateStore runtimeStateStore(JdbcTemplate jdbc) {
            return new JdbcRuntimeStateStore(jdbc);
        }

        @Bean
        SearchProjection searchProjection() {
            return doubles.projection();
        }

        @Bean
        CoursePorts coursePorts() {
            return doubles.coursePorts();
        }

        @Bean
        MaterialPorts materialPorts() {
            return doubles.materialPorts();
        }

        @Bean
        EmbeddingService embeddingService() {
            return doubles.embedding();
        }

        @Bean
        IndexGenerationStore indexGenerationStore(JdbcTemplate jdbc) {
            return new IndexGenerationStore(jdbc);
        }

        @Bean
        SnapshotStore snapshotStore(JdbcTemplate jdbc) {
            return new SnapshotStore(jdbc);
        }

        @Bean
        ProjectionWriter projectionWriter(SearchProjection projection) {
            return new ProjectionWriter(projection);
        }

        @Bean
        IndexExecutionStore indexExecutionStore(JdbcTemplate jdbc, Clock clock, RuntimeStateStore runtime,
                IndexWorkScheduler scheduler, ApplicationEventPublisher events) {
            return new IndexExecutionStore(jdbc, clock, runtime, scheduler, events);
        }

        @Bean(destroyMethod = "close")
        IndexWorkScheduler indexWorkScheduler(Clock clock) {
            return new IndexWorkScheduler(clock);
        }

        @Bean
        IndexExecutor indexExecutor(ObjectProvider<CoursePorts> courses,
                ObjectProvider<MaterialPorts> materials, ObjectProvider<EmbeddingService> embeddings,
                IndexGenerationStore generations, SnapshotStore snapshots, ProjectionWriter writer,
                IndexExecutionStore store) {
            return new IndexExecutor(courses, materials, embeddings, generations, snapshots, writer, store);
        }

        @Bean
        IndexWorker indexWorker(IndexExecutionStore store, IndexExecutor executor,
                ObjectProvider<SearchProjection> projections, IndexGenerationStore generations,
                IndexWorkScheduler scheduler, Clock clock) {
            return new IndexWorker(store, executor, projections, generations, scheduler, clock);
        }

        @Bean
        ReceiptRecorder receiptRecorder(IndexExecutionStore publications,
                PlatformTransactionManager transactions) {
            return new ReceiptRecorder(publications, transactions);
        }

        @Bean(destroyMethod = "close")
        SearchMessaging searchMessaging(PublicationPort publications, RuntimeStateStore runtime,
                IndexWorker worker) {
            return new SearchMessaging(publications, runtime, consumerConnectionFactory, worker::wake);
        }
    }
}
