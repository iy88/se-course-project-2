package io.github.iy88.project2;

import static org.assertj.core.api.Assertions.assertThat;

import io.github.iy88.project2.acceptance.AcceptanceCoursePorts;
import io.github.iy88.project2.acceptance.AcceptanceFixtureStore;
import io.github.iy88.project2.acceptance.AcceptanceMaterialPorts;
import io.github.iy88.project2.contracts.course.CoursePorts;
import io.github.iy88.project2.contracts.course.IndexMessageCodec;
import io.github.iy88.project2.contracts.course.MaterialPorts;
import io.github.iy88.project2.contracts.course.ModelUsagePort;
import io.github.iy88.project2.contracts.course.PublicationPort;
import io.github.iy88.project2.core.async.message.MessageEnvelope;
import io.github.iy88.project2.core.async.message.MessageEnvelopeCodec;
import io.github.iy88.project2.core.async.message.MessageIntent;
import io.github.iy88.project2.core.async.message.MessageKind;
import io.github.iy88.project2.core.async.outbox.OutboxPublisher;
import io.github.iy88.project2.core.async.outbox.OutboxRoute;
import io.github.iy88.project2.core.async.outbox.OutboxStore;
import io.github.iy88.project2.core.async.runtime.RuntimeStateStore;
import io.github.iy88.project2.rabbitmq.OutboxRabbitTransport;
import io.github.iy88.project2.rabbitmq.RabbitPublisher;
import io.github.iy88.project2.search.SearchProjection;
import io.github.iy88.project2.search.embedding.EmbeddingSettings;
import io.github.iy88.project2.search.index.IndexGenerationStore;
import io.github.iy88.project2.search.index.IndexWorker;
import java.io.IOException;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.sql.Timestamp;
import java.time.Duration;
import java.time.Instant;
import java.util.Base64;
import java.util.HexFormat;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.TimeUnit;
import java.util.function.BooleanSupplier;
import org.junit.jupiter.api.AfterAll;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.TestInstance;
import org.junit.jupiter.api.condition.EnabledIfSystemProperty;
import org.springframework.amqp.rabbit.connection.CachingConnectionFactory;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.context.ApplicationContextInitializer;
import org.springframework.context.ConfigurableApplicationContext;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.core.env.Environment;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.test.context.ContextConfiguration;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.support.TransactionTemplate;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.json.JsonMapper;

/**
 * Opt-in acceptance of the real PostgreSQL outbox, RabbitMQ publish/consume/ACK path and production
 * index executor. It uses the authorized development PostgreSQL, Redis, Elasticsearch and Embedding
 * services, with a fresh isolated database and a dedicated RabbitMQ vhost.
 */
@EnabledIfSystemProperty(named = "it.searchRabbitEnvFile", matches = ".+")
@TestInstance(TestInstance.Lifecycle.PER_CLASS)
@SpringBootTest(classes = {Project2Application.class, SearchRabbitDeliveryIT.SearchPortsConfiguration.class},
        webEnvironment = SpringBootTest.WebEnvironment.NONE, properties = {
        "APP_ROLE=worker", "SEMANTIC_ENABLED=false",
        "spring.main.web-application-type=none", "SEARCH_INDEX_SCAN_INTERVAL_MS=3600000",
        "logging.level.io.github.iy88.project2.search=INFO"
})
@ContextConfiguration(initializers = SearchRabbitDeliveryIT.EnvironmentInitializer.class)
class SearchRabbitDeliveryIT {
    private static final String NAMESPACE = "i0203-search-acceptance";
    private static final String EXCHANGE = IndexMessageCodec.DESTINATION;
    private static final String ROUTING_KEY = IndexMessageCodec.COURSE_ROUTING_KEY;
    private static final String QUEUE = "project2.task.course.search";
    private static final OutboxRoute ROUTE = new OutboxRoute(EXCHANGE, ROUTING_KEY);
    private static final JsonMapper JSON = JsonMapper.builder().build();
    private static final MessageEnvelopeCodec CODEC = new MessageEnvelopeCodec();
    private static final IndexMessageCodec INDEX_MESSAGES = new IndexMessageCodec();

    @Autowired
    private JdbcTemplate jdbc;
    @Autowired
    private AcceptanceFixtureStore fixtures;
    @Autowired
    private RuntimeStateStore runtime;
    @Autowired
    private OutboxStore outbox;
    @Autowired
    private IndexWorker worker;
    @Autowired
    private IndexGenerationStore generations;
    @Autowired
    private SearchProjection projection;
    @Autowired
    private EmbeddingSettings embedding;
    @Autowired
    private PlatformTransactionManager transactions;
    @Autowired
    private Environment environment;

    private RabbitPublisher publisher;
    private CachingConnectionFactory publisherConnection;
    private OutboxPublisher outboxPublisher;
    private RabbitAdmin rabbitAdmin;
    private UUID courseId;
    private UUID contentId;
    private UUID categoryId;
    private UUID chapterId;
    private UUID sectionId;
    private String inputDigest;
    private String payloadRef;
    private UUID recoveryEpoch;

    @BeforeAll
    void prepareDedicatedCandidate() throws Exception {
        Path fixtureDirectory = Path.of(requiredProperty("it.searchRabbitAcceptanceDir"));
        assertThat(jdbc.queryForObject("SELECT current_database()", String.class)).startsWith("issue81_rabbit_it");
        assertThat(count("SELECT count(*) FROM public.model_attempt")).isZero();
        fixtures.seed(fixtureDirectory);

        courseId = UUID.randomUUID();
        contentId = UUID.randomUUID();
        categoryId = UUID.randomUUID();
        chapterId = UUID.randomUUID();
        sectionId = UUID.randomUUID();
        String marker = "rabbit-acceptance-" + courseId;
        jdbc.update("""
                INSERT INTO i0203_acceptance_course
                (namespace, course_id, content_id, name, intro, category_id, category_name,
                 first_published_at, publication_epoch, published)
                VALUES (?, ?, ?, ?, ?, ?, ?, ?, 1, true)
                """, NAMESPACE, courseId, contentId, "RabbitMQ 索引验收 " + marker,
                "验证真实队列消费、ACK 与重复投递的合成课程。", categoryId, "索引验收",
                Timestamp.from(Instant.parse("2026-12-11T00:00:00Z")));
        jdbc.update("""
                INSERT INTO i0203_acceptance_section
                (namespace, content_id, section_id, chapter_id, chapter_title, section_title,
                 body_markdown, seq)
                VALUES (?, ?, ?, ?, ?, ?, ?, 1)
                """, NAMESPACE, contentId, sectionId, chapterId, "真实消息链路",
                "RabbitMQ 唯一短语 " + marker,
                "该正文只用于 #81 的真实 RabbitMQ 端到端验收，并应通过真实 Embedding 写入索引。");

        inputDigest = fixtures.courseDigest(fixtures.course(courseId));
        var courseCandidate = new PublicationPort.Candidate(PublicationPort.Kind.COURSE, courseId,
                contentId, 1, inputDigest);
        var courseMessage = INDEX_MESSAGES.encode(
                new PublicationPort.Intent(courseCandidate, null, null, null));
        assertThat(courseMessage.routingKey()).isEqualTo(ROUTING_KEY);
        payloadRef = courseMessage.payloadRef();
        recoveryEpoch = runtime.current()
                .orElseThrow(() -> new IllegalStateException("Async runtime state is unavailable"))
                .recoveryEpoch();

        publisherConnection = springConnection("PUBLISHER");
        publisher = new RabbitPublisher(publisherConnection);
        outboxPublisher = new OutboxPublisher(outbox,
                new OutboxRabbitTransport(publisher, Duration.ofSeconds(10)), CODEC);
        rabbitAdmin = RabbitAdmin.fromEnvironment();
        waitUntil("search queue consumer startup", Duration.ofSeconds(30),
                () -> rabbitAdmin.queue(QUEUE).consumers() > 0);
    }

    @Test
    void acceptsOutboxPublishAndReplaysWithoutASecondIndexOrEmbeddingCall() throws Exception {
        long initialAck = rabbitAdmin.queue(QUEUE).ack();
        MessageEnvelope first = envelope(UUID.randomUUID(), UUID.randomUUID());
        UUID persisted = new TransactionTemplate(transactions).execute(status ->
                outbox.persist(new MessageIntent(first, digest("intent:" + inputDigest), Instant.now())));
        assertThat(persisted).isEqualTo(first.messageId());
        assertThat(publish(first)).isEqualTo(1);
        assertThat(outboxState(first.messageId())).isEqualTo("CONFIRMED");

        waitUntil("first message registered", Duration.ofSeconds(30),
                () -> count("""
                        SELECT count(*) FROM public.search_index_attempt
                        WHERE kind = 'COURSE' AND subject_id = ? AND candidate_id = ?
                          AND publication_epoch = 1
                        """, courseId, contentId) == 1);
        awaitAckAndSettled(QUEUE, initialAck + 1);
        awaitVerified();

        StableState initial = stableState();
        assertThat(initial.attemptCount()).isEqualTo(1);
        assertThat(initial.snapshotCount()).isGreaterThan(0);
        assertThat(initial.modelCallCount()).isGreaterThan(0);
        assertThat(initial.elasticsearchDocumentCount()).isGreaterThan(1);

        long duplicateAck = rabbitAdmin.queue(QUEUE).ack();
        assertThat(publisher.publish(EXCHANGE, ROUTING_KEY, first.messageId(), CODEC.encode(first),
                Duration.ofSeconds(10))).isEqualTo(RabbitPublisher.Outcome.CONFIRMED);
        awaitAckAndSettled(QUEUE, duplicateAck + 1);
        runWorker();
        assertStable(initial);

        MessageEnvelope replay = envelope(UUID.randomUUID(), UUID.randomUUID());
        UUID replayPersisted = new TransactionTemplate(transactions).execute(status ->
                outbox.persist(new MessageIntent(replay, digest("intent:" + inputDigest), Instant.now())));
        assertThat(replayPersisted).isEqualTo(replay.messageId());
        long replayAck = rabbitAdmin.queue(QUEUE).ack();
        assertThat(publish(replay)).isEqualTo(1);
        awaitAckAndSettled(QUEUE, replayAck + 1);
        runWorker();
        assertStable(initial);

        verifyMaterialAndCleanup(initial);
        writeEvidence(initial, rabbitAdmin.queue(QUEUE), initialAck, duplicateAck, replayAck);
    }

    private final Map<String, Object> routeEvidence = new LinkedHashMap<>();

    private void verifyMaterialAndCleanup(StableState course) throws Exception {
        var material = fixtures.activeMaterials().stream().filter(item -> item.publicationEpoch() == 1)
                .findFirst().orElseThrow();
        var candidate = new PublicationPort.Candidate(PublicationPort.Kind.MATERIAL, material.materialId(),
                material.versionId(), material.publicationEpoch(), fixtures.materialHash(material.versionId()));
        var materialMessage = INDEX_MESSAGES.encode(new PublicationPort.Intent(candidate, null,
                material.sourceRevision(), material.fileSetFingerprint()));
        assertThat(materialMessage.routingKey()).isEqualTo(IndexMessageCodec.MATERIAL_ROUTING_KEY);
        String index = generations.active().orElseThrow().indexName();
        replayRoute(materialMessage, material.materialId(), () -> {
            String scope = materialScope(material.versionId());
            var manifest = projection.verify(index, scope);
            assertThat(manifest.documentCount()).isPositive();
            assertThat(count("SELECT count(*) FROM search_vector_snapshot WHERE candidate_id = ?",
                    material.versionId())).isEqualTo(manifest.documentCount());
            assertThat(count("SELECT count(*) FROM model_attempt WHERE purpose = 'MATERIAL_INDEX' "
                    + "AND outcome = 'SUCCEEDED' AND provider_request_id IS NOT NULL AND total_tokens > 0"))
                    .isEqualTo((manifest.documentCount() + 17) / 18);
            assertStable(course);
        });
        String scope = materialScope(material.versionId());
        var cleanup = INDEX_MESSAGES.encode(new PublicationPort.RetiredScope(candidate, scope));
        assertThat(cleanup.routingKey()).isEqualTo(IndexMessageCodec.CLEANUP_ROUTING_KEY);
        replayRoute(cleanup, material.materialId(), () -> {
            assertThat(count("SELECT count(*) FROM search_scope_retirement WHERE index_scope = ?", scope)).isOne();
            assertThat(count("SELECT count(*) FROM search_index_cleanup WHERE index_scope = ? AND status = 'DONE'",
                    scope)).isOne();
            assertThat(count("SELECT count(*) FROM search_active_scope WHERE index_scope = ?", scope)).isZero();
            assertScopeEmpty(index, scope);
            assertStable(course);
        });
    }

    private void assertScopeEmpty(String index, String scope) {
        try (var rest = new io.github.iy88.project2.search.ElasticsearchRest(
                URI.create(environment.getRequiredProperty("ELASTICSEARCH_URL")),
                environment.getRequiredProperty("ELASTICSEARCH_USERNAME"),
                environment.getRequiredProperty("ELASTICSEARCH_PASSWORD"), 10000)) {
            var count = new co.elastic.clients.transport.rest5_client.low_level.Request("POST", "/" + index + "/_count");
            count.setJsonEntity(JSON.writeValueAsString(Map.of("query", Map.of("term", Map.of("scope_key", scope)))));
            var result = rest.send(count);
            assertThat(result.path("_shards").path("failed").asInt(-1)).isZero();
            assertThat(result.path("count").asInt(-1)).isZero();
        } catch (IOException failure) {
            throw new IllegalStateException(failure);
        }
    }

    private String materialScope(UUID versionId) {
        return jdbc.queryForObject("""
                SELECT index_scope FROM search_index_attempt
                WHERE kind = 'MATERIAL' AND candidate_id = ? AND status = 'VERIFIED'
                """, String.class, versionId);
    }

    private void replayRoute(IndexMessageCodec.RoutedPayload routed, UUID subject, Runnable verify)
            throws Exception {
        String route = routed.routingKey();
        String queue = EXCHANGE + "." + route;
        waitUntil("route consumer", Duration.ofSeconds(30), () -> rabbitAdmin.queue(queue).consumers() > 0);
        long baseline = rabbitAdmin.queue(queue).ack();
        MessageEnvelope message = null;
        List<UUID> sent = List.of();
        for (int index = 0; index < 3; index++) {
            if (index == 1) {
                assertThat(publisher.publish(EXCHANGE, route, message.messageId(), CODEC.encode(message),
                        Duration.ofSeconds(10))).isEqualTo(RabbitPublisher.Outcome.CONFIRMED);
            } else {
                var event = UUID.randomUUID();
                var intent = new MessageEnvelope(UUID.randomUUID(), recoveryEpoch, MessageKind.TASK, "1",
                        "search-acceptance", "material.publication", subject, 1, event, EXCHANGE, route, 1,
                        routed.payloadRef(), event, event);
                message = intent;
                new TransactionTemplate(transactions).executeWithoutResult(status ->
                        outbox.persist(new MessageIntent(intent, digest(route + intent.payloadRef()), Instant.now())));
                assertThat(outboxPublisher.publishDue(recoveryEpoch, new OutboxRoute(EXCHANGE, route),
                        10, Instant.now()).published()).isOne();
                assertThat(outboxState(intent.messageId())).isEqualTo("CONFIRMED");
            }
            awaitAckAndSettled(queue, baseline + index + 1);
            runWorker();
            verify.run();
            assertThat(count("SELECT count(*) FROM search_index_attempt WHERE subject_id = ?", subject)).isOne();
            var calls = jdbc.queryForList("SELECT call_id FROM model_attempt ORDER BY call_id", UUID.class);
            if (index > 0) {
                assertThat(calls).isEqualTo(sent);
            }
            sent = calls;
        }
        var stats = rabbitAdmin.queue(queue);
        routeEvidence.put(route, Map.of("acks", stats.ack() - baseline, "ready", stats.ready(),
                "unacknowledged", stats.unacknowledged(), "attempts", 1, "totalModelCalls", sent.size()));
    }

    private int publish(MessageEnvelope envelope) throws Exception {
        return outboxPublisher.publishDue(recoveryEpoch, ROUTE, 10, Instant.now()).published();
    }

    private MessageEnvelope envelope(UUID messageId, UUID eventId) {
        return new MessageEnvelope(messageId, recoveryEpoch, MessageKind.TASK, "1", "i02-03-acceptance",
                "course.publication", courseId, 1, eventId, EXCHANGE, ROUTING_KEY, 1, payloadRef,
                eventId, eventId);
    }

    private void awaitVerified() {
        long deadline = System.nanoTime() + Duration.ofMinutes(3).toNanos();
        AttemptRow latest = latestAttempt();
        while (System.nanoTime() < deadline) {
            worker.runDue();
            latest = latestAttempt();
            if ("VERIFIED".equals(latest.status())) {
                return;
            }
            if ("FAILED".equals(latest.status()) || "SUPERSEDED".equals(latest.status())) {
                throw new IllegalStateException("Index attempt ended as " + latest.status()
                        + " (" + latest.failureCode() + ")");
            }
            sleep(Duration.ofMillis(500));
        }
        throw new IllegalStateException("Index attempt did not verify before timeout: " + latest);
    }

    private void runWorker() {
        for (int index = 0; index < 3; index++) {
            worker.runDue();
        }
    }

    private StableState stableState() {
        AttemptRow attempt = latestAttempt();
        assertThat(attempt.status()).isEqualTo("VERIFIED");
        assertThat(attempt.outcome()).isEqualTo("VERIFIED");
        assertThat(attempt.vectorDimensions()).isEqualTo(embedding.dimensions());
        assertThat(attempt.expectedDocumentCount()).isEqualTo(attempt.actualDocumentCount());
        String index = generations.indexName(attempt.modelGeneration())
                .orElseThrow(() -> new IllegalStateException("Index generation is unavailable"));
        SearchProjection.Manifest manifest = projection.verify(index, attempt.indexScope());
        assertThat(manifest.documentCount()).isEqualTo(attempt.actualDocumentCount());

        ModelCalls calls = modelCalls(attempt);
        assertThat(calls.count()).isGreaterThan(0);
        for (ModelCallRow call : calls.rows()) {
            assertThat(call.outcome()).isEqualTo(ModelUsagePort.Outcome.SUCCEEDED);
            assertThat(call.dimensions()).isEqualTo(embedding.dimensions());
            assertThat(call.providerRequestId()).isNotBlank();
            assertThat(call.totalTokens() == null ? -1 : call.totalTokens()).isPositive();
        }

        return new StableState(
                count("SELECT count(*) FROM public.search_index_attempt WHERE subject_id = ?", courseId),
                count("""
                        SELECT count(*) FROM public.search_vector_snapshot
                        WHERE kind = 'COURSE' AND subject_id = ? AND candidate_id = ?
                          AND publication_epoch = 1 AND model_generation = ? AND input_digest = ?
                        """, courseId, contentId, attempt.modelGeneration(), inputDigest),
                calls.count(),
                activeScope(attempt),
                manifest.documentCount());
    }

    private void assertStable(StableState expected) {
        StableState actual = stableState();
        assertThat(actual.attemptCount()).isEqualTo(expected.attemptCount());
        assertThat(actual.snapshotCount()).isEqualTo(expected.snapshotCount());
        assertThat(actual.modelCallCount()).isEqualTo(expected.modelCallCount());
        assertThat(actual.activeScope()).isEqualTo(expected.activeScope());
        assertThat(actual.elasticsearchDocumentCount()).isEqualTo(expected.elasticsearchDocumentCount());
    }

    private AttemptRow latestAttempt() {
        List<AttemptRow> rows = jdbc.query("""
                SELECT attempt, status, outcome, model_generation, vector_dimensions, index_scope,
                       expected_document_count, actual_document_count, failure_code
                FROM public.search_index_attempt
                WHERE kind = 'COURSE' AND subject_id = ? AND candidate_id = ? AND publication_epoch = 1
                ORDER BY attempt DESC LIMIT 1
                """, (row, index) -> new AttemptRow(
                row.getLong("attempt"), row.getString("status"), row.getString("outcome"),
                row.getString("model_generation"), row.getInt("vector_dimensions"),
                row.getString("index_scope"), row.getInt("expected_document_count"),
                row.getInt("actual_document_count"), row.getString("failure_code")),
                courseId, contentId);
        return rows.stream().findFirst()
                .orElseThrow(() -> new IllegalStateException("Index attempt has not been registered"));
    }

    private ModelCalls modelCalls(AttemptRow attempt) {
        List<ModelCallRow> rows = jdbc.query("""
                SELECT outcome, dimensions, total_tokens, provider_request_id
                FROM public.model_attempt WHERE purpose = 'COURSE_INDEX'
                """, (row, index) -> new ModelCallRow(
                ModelUsagePort.Outcome.valueOf(row.getString("outcome")),
                row.getInt("dimensions"), nullableLong(row, "total_tokens"),
                row.getString("provider_request_id")));
        assertThat(rows).hasSize((attempt.expectedDocumentCount() + 17) / 18);
        return new ModelCalls(List.copyOf(rows), rows.size());
    }

    private String activeScope(AttemptRow attempt) {
        return jdbc.queryForObject("""
                SELECT candidate_id, publication_epoch, attempt, model_generation, vector_dimensions, index_scope
                FROM public.search_active_scope
                WHERE subject_kind = 'COURSE' AND subject_id = ?
                """, (row, index) -> row.getObject("candidate_id", UUID.class) + "|"
                + row.getLong("publication_epoch") + "|" + row.getLong("attempt") + "|"
                + row.getString("model_generation") + "|" + row.getInt("vector_dimensions") + "|"
                + row.getString("index_scope"), courseId);
    }

    private String outboxState(UUID messageId) {
        return jdbc.queryForObject("SELECT publish_state FROM public.async_outbox WHERE message_id = ?",
                String.class, messageId);
    }

    private void awaitAckAndSettled(String queueName, long minimumAck) {
        waitUntil("RabbitMQ acknowledgement of " + queueName, Duration.ofSeconds(45), () -> {
            QueueStats stats = rabbitAdmin.queue(queueName);
            return stats.ack() >= minimumAck && stats.ready() == 0 && stats.unacknowledged() == 0;
        });
    }

    private void waitUntil(String description, Duration timeout, BooleanSupplier condition) {
        long deadline = System.nanoTime() + timeout.toNanos();
        while (System.nanoTime() < deadline) {
            if (condition.getAsBoolean()) {
                return;
            }
            sleep(Duration.ofMillis(250));
        }
        throw new IllegalStateException("Timed out waiting for " + description);
    }

    private int count(String sql, Object... arguments) {
        Integer value = jdbc.queryForObject(sql, Integer.class, arguments);
        return value == null ? 0 : value;
    }

    private void writeEvidence(StableState initial, QueueStats finalQueue, long initialAck,
            long duplicateAck, long replayAck) throws IOException {
        Path directory = Path.of(requiredProperty("it.searchRabbitAcceptanceDir"));
        Path evidence = directory.resolve("results/rabbitmq-e2e.json");
        Files.createDirectories(evidence.getParent());
        Map<String, Object> values = new LinkedHashMap<>();
        values.put("routes", routeEvidence);
        values.put("retiredScopeDocuments", 0);
        values.put("courseManifestPreserved", true);
        values.put("status", "PASS");
        values.put("environment", "dev");
        values.put("candidate", Map.of("courseId", courseId, "contentId", contentId,
                "publicationEpoch", 1));
        values.put("rabbitmq", Map.of(
                "vhost", requiredProperty("it.searchRabbitVhost"),
                "queue", QUEUE,
                "initialAckDelta", 1,
                "sameMessageIdAckDelta", duplicateAck - initialAck,
                "newMessageIdAckDelta", replayAck - duplicateAck,
                "finalAckCount", finalQueue.ack(),
                "finalReady", finalQueue.ready(),
                "finalUnacknowledged", finalQueue.unacknowledged()));
        values.put("index", Map.of(
                "attemptCount", initial.attemptCount(),
                "scope", initial.activeScope(),
                "snapshotRows", initial.snapshotCount(),
                "modelCalls", initial.modelCallCount(),
                "elasticsearchDocuments", initial.elasticsearchDocumentCount(),
                "duplicateSameMessageIdStable", true,
                "duplicateSameIntentNewMessageIdStable", true));
        Files.writeString(evidence, JSON.writerWithDefaultPrettyPrinter().writeValueAsString(values),
                StandardCharsets.UTF_8);
    }

    private CachingConnectionFactory springConnection(String role) {
        var client = new com.rabbitmq.client.ConnectionFactory();
        client.setHost(environment.getRequiredProperty("RABBITMQ_HOST"));
        client.setPort(environment.getRequiredProperty("RABBITMQ_PORT", Integer.class));
        client.setVirtualHost(environment.getRequiredProperty("RABBITMQ_VHOST"));
        client.setUsername(environment.getRequiredProperty("RABBITMQ_" + role + "_USERNAME"));
        client.setPassword(environment.getRequiredProperty("RABBITMQ_" + role + "_PASSWORD"));
        client.setAutomaticRecoveryEnabled(false);
        client.setConnectionTimeout(3000);
        var connection = new CachingConnectionFactory(client);
        connection.setPublisherConfirmType(CachingConnectionFactory.ConfirmType.CORRELATED);
        connection.setPublisherReturns(true);
        return connection;
    }

    private static Long nullableLong(ResultSet row, String column) throws SQLException {
        long value = row.getLong(column);
        return row.wasNull() ? null : value;
    }

    private static String requiredProperty(String name) {
        String value = System.getProperty(name);
        if (value == null || value.isBlank()) {
            throw new IllegalStateException(name + " is required");
        }
        return value;
    }

    private static String digest(String value) {
        try {
            return "sha256:" + HexFormat.of().formatHex(MessageDigest.getInstance("SHA-256")
                    .digest(value.getBytes(StandardCharsets.UTF_8)));
        } catch (NoSuchAlgorithmException failure) {
            throw new IllegalStateException(failure);
        }
    }

    private static void sleep(Duration duration) {
        try {
            Thread.sleep(duration);
        } catch (InterruptedException interrupted) {
            Thread.currentThread().interrupt();
            throw new IllegalStateException("Acceptance wait was interrupted", interrupted);
        }
    }

    @AfterAll
    void cleanDedicatedState() {
        if (courseId != null) {
            jdbc.update("DELETE FROM public.async_outbox WHERE source_id = ? AND destination = ?",
                    courseId, EXCHANGE);
            jdbc.update("""
                    DELETE FROM public.search_index_cleanup
                    WHERE kind = 'COURSE' AND subject_id = ?
                    """, courseId);
            jdbc.update("""
                    DELETE FROM public.search_scope_retirement
                    WHERE kind = 'COURSE' AND subject_id = ?
                    """, courseId);
            jdbc.update("DELETE FROM public.search_active_scope "
                    + "WHERE subject_kind = 'COURSE' AND subject_id = ?", courseId);
            jdbc.update("""
                    DELETE FROM public.search_vector_snapshot
                    WHERE kind = 'COURSE' AND subject_id = ?
                    """, courseId);
            jdbc.update("DELETE FROM public.search_index_retry WHERE kind = 'COURSE' AND subject_id = ?",
                    courseId);
            jdbc.update("DELETE FROM public.search_index_attempt WHERE kind = 'COURSE' AND subject_id = ?",
                    courseId);
            jdbc.update("DELETE FROM i0203_acceptance_section WHERE namespace = ? AND content_id = ?",
                    NAMESPACE, contentId);
            jdbc.update("DELETE FROM i0203_acceptance_course WHERE namespace = ? AND course_id = ?",
                    NAMESPACE, courseId);
        }
        if (publisherConnection != null) {
            publisherConnection.destroy();
        }
    }

    @Configuration(proxyBeanMethods = false)
    static class SearchPortsConfiguration {
        @Bean
        AcceptanceFixtureStore searchRabbitFixtureStore(JdbcTemplate jdbc) {
            return new AcceptanceFixtureStore(jdbc);
        }

        @Bean
        CoursePorts searchRabbitCoursePorts(AcceptanceFixtureStore store) {
            return new AcceptanceCoursePorts(store);
        }

        @Bean
        MaterialPorts searchRabbitMaterialPorts(AcceptanceFixtureStore store) {
            return AcceptanceMaterialPorts.create(store);
        }
    }

    static final class EnvironmentInitializer
            implements ApplicationContextInitializer<ConfigurableApplicationContext> {
        @Override
        public void initialize(ConfigurableApplicationContext context) {
            String path = requiredProperty("it.searchRabbitEnvFile");
            try {
                var file = ApplicationEnvFile.load(new String[]{"--env-file=" + path});
                if (!"dev".equals(file.mode())) {
                    throw new IllegalStateException("RabbitMQ acceptance requires APP_ENV=dev");
                }
                file.applyTo(context.getEnvironment());
                var configured = context.getEnvironment();
                configured.setActiveProfiles("dev");
                String vhost = requiredProperty("it.searchRabbitVhost");
                if (!vhost.matches("sk03-search-it-[a-z0-9][a-z0-9-]*")) {
                    throw new IllegalStateException("RabbitMQ acceptance requires an isolated sk03-search-it vhost");
                }
                if (!vhost.equals(configured.getRequiredProperty("RABBITMQ_VHOST"))) {
                    throw new IllegalStateException("RABBITMQ_VHOST must match it.searchRabbitVhost");
                }
                io.github.iy88.project2.search.ElasticsearchIndexNames.requirePrefix(
                        configured.getRequiredProperty("ELASTICSEARCH_INDEX_PREFIX"));
                requireLoopback(configured.getRequiredProperty("RABBITMQ_HOST"), "RabbitMQ");
                URI database = URI.create(configured.getRequiredProperty("DATABASE_URL")
                        .replaceFirst("^jdbc:", ""));
                requireLoopback(database.getHost(), "PostgreSQL");
                if (!database.getPath().matches("/issue81_rabbit_it[a-z0-9_]*")) {
                    throw new IllegalStateException("Use a fresh issue81_rabbit_it database");
                }
                requireLoopback(URI.create(configured.getRequiredProperty("REDIS_URL")).getHost(), "Redis");
                requireLoopback(URI.create(configured.getRequiredProperty("ELASTICSEARCH_URL")).getHost(),
                        "Elasticsearch");
            } catch (IOException failure) {
                throw new IllegalStateException("Could not load the authorized acceptance environment", failure);
            }
        }

        private static void requireLoopback(String host, String service) {
            if (host == null || !List.of("127.0.0.1", "::1", "[::1]").contains(host)) {
                throw new IllegalStateException(service + " acceptance requires a loopback endpoint");
            }
        }
    }

    private static final class RabbitAdmin {
        private final URI management;
        private final String authorization;
        private final HttpClient http;

        private RabbitAdmin(URI management, String authorization) {
            this.management = management;
            this.authorization = authorization;
            this.http = HttpClient.newBuilder().connectTimeout(Duration.ofSeconds(5)).build();
        }

        static RabbitAdmin fromEnvironment() {
            String username = requiredEnvironment("RABBITMQ_ACCEPTANCE_ADMIN_USERNAME");
            String password = requiredEnvironment("RABBITMQ_ACCEPTANCE_ADMIN_PASSWORD");
            URI management = URI.create(requiredEnvironment("RABBITMQ_ACCEPTANCE_MANAGEMENT_URL"));
            if (!List.of("127.0.0.1", "[::1]").contains(management.getHost())) {
                throw new IllegalStateException("RabbitMQ acceptance management URL must be loopback");
            }
            String authorization = "Basic " + Base64.getEncoder().encodeToString(
                    (username + ":" + password).getBytes(StandardCharsets.UTF_8));
            return new RabbitAdmin(management, authorization);
        }

        QueueStats queue(String name) {
            try {
                URI endpoint = URI.create(management.toString().replaceAll("/+$", "")
                        + "/api/queues/" + encode(requiredProperty("it.searchRabbitVhost"))
                        + "/" + encode(name));
                HttpRequest request = HttpRequest.newBuilder(endpoint)
                        .timeout(Duration.ofSeconds(5))
                        .header("Authorization", authorization)
                        .GET()
                        .build();
                HttpResponse<String> response = http.send(request, HttpResponse.BodyHandlers.ofString());
                if (response.statusCode() != 200) {
                    throw new IllegalStateException("RabbitMQ queue stats returned HTTP " + response.statusCode());
                }
                JsonNode body = JSON.readTree(response.body());
                return new QueueStats(
                        body.path("messages_ready").asLong(),
                        body.path("messages_unacknowledged").asLong(),
                        body.path("consumers").asInt(),
                        body.path("message_stats").path("ack").asLong(0));
            } catch (IOException | InterruptedException failure) {
                if (failure instanceof InterruptedException) {
                    Thread.currentThread().interrupt();
                }
                throw new IllegalStateException("Could not read RabbitMQ queue stats", failure);
            }
        }

        private static String requiredEnvironment(String name) {
            String value = System.getenv(name);
            if (value == null || value.isBlank()) {
                throw new IllegalStateException(name + " is required");
            }
            return value;
        }

        private static String encode(String value) {
            StringBuilder encoded = new StringBuilder();
            for (byte item : value.getBytes(StandardCharsets.UTF_8)) {
                int unsigned = Byte.toUnsignedInt(item);
                if (unsigned >= 'a' && unsigned <= 'z' || unsigned >= 'A' && unsigned <= 'Z'
                        || unsigned >= '0' && unsigned <= '9' || unsigned == '-' || unsigned == '.'
                        || unsigned == '_' || unsigned == '~') {
                    encoded.append((char) unsigned);
                } else {
                    encoded.append('%').append(String.format("%02X", unsigned));
                }
            }
            return encoded.toString();
        }
    }

    private record QueueStats(long ready, long unacknowledged, int consumers, long ack) { }

    private record AttemptRow(long attempt, String status, String outcome, String modelGeneration,
            int vectorDimensions, String indexScope, int expectedDocumentCount, int actualDocumentCount,
            String failureCode) { }

    private record ModelCallRow(ModelUsagePort.Outcome outcome, int dimensions, Long totalTokens,
            String providerRequestId) { }

    private record ModelCalls(List<ModelCallRow> rows, int count) { }

    private record StableState(int attemptCount, int snapshotCount, int modelCallCount,
            String activeScope, int elasticsearchDocumentCount) { }
}
