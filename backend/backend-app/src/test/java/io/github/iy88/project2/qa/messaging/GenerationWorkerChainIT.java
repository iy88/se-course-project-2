package io.github.iy88.project2.qa.messaging;

import static org.assertj.core.api.Assertions.assertThat;
import static org.junit.jupiter.api.Assumptions.assumeTrue;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.ArgumentMatchers.isNull;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.times;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

import com.rabbitmq.client.Channel;
import com.rabbitmq.client.Connection;
import com.rabbitmq.client.ConnectionFactory;
import io.github.iy88.project2.contracts.course.MaterialSourcePorts;
import io.github.iy88.project2.account.enrollment.PendingAdminInvitations;
import io.github.iy88.project2.contracts.course.EvidenceSearchPort;
import io.github.iy88.project2.core.async.message.MessageEnvelope;
import io.github.iy88.project2.core.async.message.MessageEnvelopeCodec;
import io.github.iy88.project2.core.async.message.MessageIntent;
import io.github.iy88.project2.core.async.message.MessageKind;
import io.github.iy88.project2.core.async.outbox.OutboxRecord;
import io.github.iy88.project2.core.async.outbox.OutboxRoute;
import io.github.iy88.project2.core.async.outbox.OutboxStore;
import io.github.iy88.project2.core.async.runtime.RuntimeStateStore;
import io.github.iy88.project2.core.async.transaction.TransactionRunner;
import io.github.iy88.project2.core.security.session.SessionAccess;
import io.github.iy88.project2.course.contracts.model.GenerationProvider;
import io.github.iy88.project2.generation.QaGenerationConfiguration;
import io.github.iy88.project2.model.QaModelCalls;
import io.github.iy88.project2.postgresql.JpaOutboxStore;
import io.github.iy88.project2.postgresql.JpaRuntimeStateStore;
import io.github.iy88.project2.postgresql.PostgresOutboxNotification;
import io.github.iy88.project2.postgresql.SpringTransactionRunner;
import io.github.iy88.project2.qa.QaGenerationOptions;
import io.github.iy88.project2.qa.QaPorts;
import io.github.iy88.project2.qa.QaViews;
import io.github.iy88.project2.qa.async.QaModelStageWorker;
import io.github.iy88.project2.qa.async.QaStageConfiguration;
import io.github.iy88.project2.qa.bridge.QaTitleWorker;
import io.github.iy88.project2.qa.call.QaCallConfiguration;
import io.github.iy88.project2.qa.call.QaLlmTrace;
import io.github.iy88.project2.qa.generation.GenerationCompletionReceipt;
import io.github.iy88.project2.qa.generation.GenerationOutbox;
import io.github.iy88.project2.qa.generation.GenerationPayloadCodec;
import io.github.iy88.project2.qa.generation.GenerationPayloads;
import io.github.iy88.project2.qa.generation.GenerationStage;
import io.github.iy88.project2.qa.generation.GenerationState;
import io.github.iy88.project2.qa.generation.ModelStageHandler;
import io.github.iy88.project2.qa.generation.QaGenerationContextRepository;
import io.github.iy88.project2.qa.generation.QaGenerationModelStageEntity;
import io.github.iy88.project2.qa.generation.QaGenerationModelStageRepository;
import io.github.iy88.project2.qa.generation.QaGenerationRepository;
import io.github.iy88.project2.qa.generation.QaGenerationTopology;
import io.github.iy88.project2.qa.rag.RagPipeline;
import io.github.iy88.project2.qa.stream.InMemoryStreamWakeHub;
import io.github.iy88.project2.qa.stream.SseFrame;
import io.github.iy88.project2.qa.stream.SseSession;
import io.github.iy88.project2.qa.stream.SseSubscriptionService;
import io.github.iy88.project2.qa.stream.StreamEvent;
import io.github.iy88.project2.qa.stream.StreamEvents;
import io.github.iy88.project2.qa.stream.StreamItEntityManagers;
import io.github.iy88.project2.qa.stream.StreamPayloadCodec;
import io.github.iy88.project2.qa.stream.StreamReader;
import io.github.iy88.project2.rabbitmq.RabbitPublisher;
import io.github.iy88.project2.runtime.outbox.SchedulerOutboxPublisher;
import io.github.iy88.project2.runtime.outbox.SchedulerOutboxRouteRegistry;
import io.github.iy88.project2.runtime.outbox.SchedulerOutboxSettings;
import io.github.iy88.project2.search.embedding.EmbeddingService;
import io.github.iy88.project2.stream.QaStreamController;
import io.github.iy88.project2.stream.RedisStreamWakeSubscriber;
import io.github.iy88.project2.stream.StreamConfiguration;
import io.lettuce.core.RedisClient;
import io.lettuce.core.api.StatefulRedisConnection;
import jakarta.persistence.EntityManager;
import jakarta.persistence.EntityManagerFactory;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.sql.Timestamp;
import java.time.Duration;
import java.time.Instant;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.Properties;
import java.util.UUID;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.TimeoutException;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.function.BooleanSupplier;
import javax.sql.DataSource;
import org.flywaydb.core.Flyway;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.condition.EnabledIfSystemProperty;
import org.junit.jupiter.api.parallel.ResourceLock;
import org.postgresql.ds.PGSimpleDataSource;
import org.springframework.amqp.rabbit.connection.CachingConnectionFactory;
import org.springframework.context.annotation.AnnotationConfigApplicationContext;
import org.springframework.core.env.MapPropertySource;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.orm.jpa.JpaTransactionManager;
import org.springframework.orm.jpa.SharedEntityManagerCreator;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.support.TransactionTemplate;

/**
 * Restores the real three-stage QA worker chain through the current scheduler/worker/API role
 * routing. The production worker advances stages and finalizes the stream through Rabbit task and
 * completion delivery; only the provider, embedding and business ports are test doubles. A latch
 * holds the in-progress generate stream after its first committed token so two API instances can
 * verify cross-instance resume while the answer is still running; duplicate completion receipts
 * are then redelivered and must not create more outbox work.
 */
@ResourceLock("qa-generation-rabbit-queues")
@EnabledIfSystemProperty(named = "it.dbInitEnvFile", matches = ".+")
class GenerationWorkerChainIT {
    private static final Duration TIMEOUT = Duration.ofSeconds(20);
    private static final StreamPayloadCodec STREAM_CODEC = new StreamPayloadCodec();
    private static final String THINKING_TEXT = "Reasoning before answer.";
    private static final String FIRST_CONTENT = GenerationWorkerChainFixture.PREFIX + "\n\n"
            + GenerationWorkerChainFixture.SUFFIX.substring(0,
                    GenerationWorkerChainFixture.SUFFIX.indexOf('\n')) + "\n";
    private static final String SECOND_CONTENT = GenerationWorkerChainFixture.SUFFIX.substring(
            GenerationWorkerChainFixture.SUFFIX.indexOf('\n') + 1) + "\n";
    private static final String FULL_CONTENT = FIRST_CONTENT + SECOND_CONTENT;
    private static final QaGenerationOptions.Frozen DEFAULT_FROZEN = QaGenerationOptions.resolve(
            QaGenerationOptions.Request.defaults(), QaGenerationOptions.Policy.dashScopeVerified()).frozen();

    @Test
    void threeStageGenerationFailsOverAcrossApisWhileGeneratingAndDuplicateReceiptsDoNotOutboxAgain()
            throws Exception {
        runWithRoleCluster(false);
    }

    @Test
    void rollingDeadlineExpiresViaRabbitWithoutAScan() throws Exception {
        runWithRoleCluster(true);
    }

    private void runWithRoleCluster(boolean verifyDeadline) throws Exception {
        String adminFile = System.getProperty("it.dbInitEnvFile");
        String runtimeFile = System.getProperty("it.envFile");
        String redisUrl = System.getenv("I02_REDIS_TEST_URL");
        assumeTrue(adminFile != null && !adminFile.isBlank(),
                "Set -Dit.dbInitEnvFile to the isolated PostgreSQL admin environment");
        assumeTrue(runtimeFile != null && !runtimeFile.isBlank(),
                "Set -Dit.envFile to the isolated role runtime environment");
        assumeTrue(redisUrl != null && redisUrl.matches("redis://127[.]0[.]0[.]1:[0-9]+/[0-9]+"),
                "Set I02_REDIS_TEST_URL to an isolated Redis database");

        AdminSettings admin = AdminSettings.load(Path.of(adminFile));
        RabbitSettings rabbit = RabbitSettings.load(Path.of(runtimeFile));
        String database = "qa_worker_chain_it_" + UUID.randomUUID().toString().replace("-", "");
        JdbcTemplate adminJdbc = new JdbcTemplate(admin.source(admin.database()));
        adminJdbc.execute("CREATE DATABASE " + database);
        try {
            PGSimpleDataSource source = admin.source(database);
            Flyway.configure().dataSource(source).defaultSchema("public").load().migrate();
            JdbcTemplate jdbc = new JdbcTemplate(source);
            UUID epoch = UUID.randomUUID();
            seedRuntimeState(jdbc, epoch);
            QaGenerationTopology topology = new QaGenerationTopology(1);
            String namespace = "qa-worker-chain-" + UUID.randomUUID();
            try (EntityManagerFactory factory = verifyDeadline ? GenerationWorkerDeadlineFixture.factory(source)
                    : StreamItEntityManagers.entityManagerFactory(source);
                    Connection adminRabbit = rabbit.adminConnection();
                    Channel topologyChannel = adminRabbit.createChannel()) {
                declareTopology(topologyChannel, topology);
                try {
                    exerciseWorkerChain(source, factory, jdbc, topology, rabbit,
                            redisUrl, namespace, epoch, verifyDeadline);
                } finally {
                    cleanupTopology(topologyChannel, topology);
                }
            }
        } finally {
            adminJdbc.execute("DROP DATABASE IF EXISTS " + database + " WITH (FORCE)");
        }
    }

    private static void seedRuntimeState(JdbcTemplate jdbc, UUID epoch) {
        jdbc.update("""
                INSERT INTO public.async_runtime_state
                    (singleton, gate_state, recovery_epoch, topology_version)
                VALUES (true, 'OPEN', ?, 'qa-worker-chain-it')
                """, epoch);
    }

    private void exerciseWorkerChain(PGSimpleDataSource source,
            EntityManagerFactory factory, JdbcTemplate jdbc, QaGenerationTopology topology,
            RabbitSettings rabbit, String redisUrl, String namespace, UUID epoch, boolean verifyDeadline)
            throws Exception {
        GenerationWorkerChainFixture fixture = new GenerationWorkerChainFixture(verifyDeadline ? jdbc : null);
        seedGenerationRows(jdbc, fixture);
        RedisClient workerRedis = RedisClient.create(redisUrl);
        StatefulRedisConnection<String, String> workerConnection = workerRedis.connect();
        try (SchedulerInstance scheduler = startScheduler(source, factory, topology, rabbit);
                WorkerInstance worker = productionWorkerContext(factory, topology, rabbit,
                        workerConnection, namespace, fixture, jdbc)) {
            try {
                int dueBeforeDispatch = scheduler.outbox().dueCalls();
                await("production worker subscriptions",
                        () -> subscriptionsReady(worker.messaging()), TIMEOUT);
                if (verifyDeadline) {
                    GenerationWorkerDeadlineFixture.exercise(jdbc, fixture, worker.context(), topology,
                            publisherConnection(rabbit), epoch);
                    return;
                }
                String cursor = firstApiCapturesCursorAndDisconnects(factory, topology, redisUrl,
                        namespace, fixture);
                assertThat(scheduler.outbox().dueCalls()).isGreaterThan(dueBeforeDispatch);
                resumeSecondApiWhileStillGenerating(factory, redisUrl, namespace, fixture, cursor, jdbc);
                await("generation terminal",
                        () -> fixture.generation().state() == GenerationState.COMPLETED
                                && fixture.generation().stage() == GenerationStage.TERMINAL,
                        TIMEOUT);
                await("all generation outbox rows confirmed",
                        () -> outboxCount(jdbc, epoch) == 6L
                                && confirmedCount(jdbc, epoch) == 6L, TIMEOUT);
                assertChainCompleted(fixture, epoch, jdbc, worker);
                assertDuplicateReceiptsDoNotOutboxAgain(fixture, topology, rabbit, epoch, jdbc);
            } finally {
                fixture.releaseGeneration().countDown();
            }
        } finally {
            workerConnection.close();
            workerRedis.close();
        }
    }

    private static void seedGenerationRows(JdbcTemplate jdbc,
            GenerationWorkerChainFixture fixture) {
        var generation = fixture.generation();
        Timestamp accepted = Timestamp.from(generation.acceptedAt());
        jdbc.update("INSERT INTO public.qa_session (id, owner_id, origin_type, origin_snapshot)"
                + " VALUES (?, ?, 'DIRECT', jsonb_build_object('type','DIRECT','titleSnapshots','{}'::jsonb))",
                generation.sessionId(), generation.actorId());
        jdbc.update("INSERT INTO public.qa_question_version"
                + " (id, session_id, question_id, version_no, prompt_markdown)"
                + " VALUES (?, ?, ?, 1, 'Explain X')",
                generation.questionVersionId(), generation.sessionId(),
                generation.questionVersionId());
        jdbc.update("INSERT INTO public.qa_answer_version"
                + " (id, session_id, question_version_id, version_no, state)"
                + " VALUES (?, ?, ?, 1, 'QUEUED')",
                generation.answerVersionId(), generation.sessionId(),
                generation.questionVersionId());
        jdbc.update("""
                INSERT INTO public.qa_generation
                    (id, session_id, question_version_id, answer_version_id, actor_id,
                     access_level, request_id, payload_hash, state, stage, stage_revision,
                     active_model_task_id, stream_attempt_id, stream_producer_execution_epoch,
                     committed_batch_no, generation_deadline, accepted_at, dispatch_no,
                     execution_epoch, execution_deadline,
                     requested_query_rewrite_enabled, effective_query_rewrite_enabled,
                     effective_thinking_level, options_version, options_fingerprint)
                VALUES (?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?,
                     false, false, 'MEDIUM', ?, ?)
                """, generation.id(), generation.sessionId(), generation.questionVersionId(),
                generation.answerVersionId(), generation.actorId(), generation.accessLevel().name(),
                generation.requestId(), generation.payloadHash(), generation.state().name(),
                generation.stage().name(), generation.stageRevision(),
                fixture.initialStage().taskId(), generation.streamAttemptId(),
                generation.streamProducerExecutionEpoch(), generation.committedBatchNo(),
                Timestamp.from(generation.generationDeadline()), accepted,
                generation.dispatchNo(), generation.executionEpoch(),
                generation.executionDeadline() == null ? null
                        : Timestamp.from(generation.executionDeadline()),
                DEFAULT_FROZEN.version(), DEFAULT_FROZEN.fingerprint());
    }

    private String firstApiCapturesCursorAndDisconnects(EntityManagerFactory factory,
            QaGenerationTopology topology, String redisUrl, String namespace,
            GenerationWorkerChainFixture fixture) throws Exception {
        ApiInstance apiOne = liveApiContext(factory, redisUrl, namespace, fixture.actorId(),
                fixture.sessionId(), fixture.answerId());
        try {
            RecordingSseTransport transport = new RecordingSseTransport();
            try (SseSession first = apiOne.service().open(fixture.actorId(), fixture.actorId(),
                    fixture.sessionId(), transport, () -> true)) {
                first.drain();
                assertThat(transport.frames()).extracting(SseFrame::event)
                        .containsExactly(StreamEvents.SNAPSHOT);
                dispatchInitialModelTask(factory, topology, fixture.initialStage());
                assertThat(fixture.prefixEmitted().await(TIMEOUT.toSeconds(), TimeUnit.SECONDS))
                        .as("generate stage emitted the prefix before the completion gate")
                        .isTrue();
                await("api A sees committed prefix delta", () -> {
                    first.pump();
                    first.drain();
                    return transport.frames().stream().anyMatch(frame ->
                            StreamEvents.DELTA.equals(frame.event())
                                    && "CONTENT".equals(deltaChannel(frame))
                                    && FIRST_CONTENT.equals(deltaText(frame)));
                }, TIMEOUT);
                List<SseFrame> frames = transport.frames();
                assertThat(frames).filteredOn(frame -> StreamEvents.DELTA.equals(frame.event()))
                        .extracting(frame -> deltaChannel(frame) + ":" + deltaText(frame))
                        .containsExactly("THINKING:" + THINKING_TEXT,
                                "CONTENT:" + FIRST_CONTENT);
                assertThat(frames).extracting(SseFrame::event)
                        .doesNotContain(StreamEvents.COMPLETED);
                SseFrame prefix = frames.stream()
                        .filter(frame -> StreamEvents.DELTA.equals(frame.event()))
                        .filter(frame -> "CONTENT".equals(deltaChannel(frame)))
                        .findFirst()
                        .orElseThrow();
                assertThat(STREAM_CODEC.readTree(prefix.data()).path("answerVersionId").asText())
                        .isEqualTo(fixture.answerId().toString());
                assertThat(fixture.generation().state()).isEqualTo(GenerationState.RUNNING);
                assertThat(fixture.generation().stage()).isEqualTo(GenerationStage.GENERATE);
                assertThat(fixture.activeStage().taskState())
                        .isEqualTo(QaGenerationModelStageEntity.TaskState.RUNNING);
                assertThat(fixture.latestReceipt()).isNull();
                return prefix.id();
            }
        } finally {
            apiOne.close();
        }
    }

    private void resumeSecondApiWhileStillGenerating(EntityManagerFactory factory, String redisUrl,
            String namespace, GenerationWorkerChainFixture fixture, String cursor, JdbcTemplate jdbc)
            throws Exception {
        ApiInstance apiTwo = liveApiContext(factory, redisUrl, namespace, fixture.actorId(),
                fixture.sessionId(), fixture.answerId());
        try {
            RecordingSseTransport transport = new RecordingSseTransport();
            try (SseSession second = apiTwo.service().open(fixture.actorId(), fixture.actorId(),
                    fixture.sessionId(), transport, () -> true)) {
                second.drain();
                List<SseFrame> initial = transport.frames();
                assertThat(initial).extracting(SseFrame::event)
                        .containsExactly(StreamEvents.SNAPSHOT);
                SseFrame snapshot = initial.getFirst();
                assertThat(snapshot.id()).isEqualTo(cursor);
                var snapshotJson = STREAM_CODEC.readTree(snapshot.data());
                assertThat(snapshotJson.path("tailAnswerVersionId").asText())
                        .isEqualTo(fixture.answerId().toString());
                assertThat(snapshotJson.path("activeGeneration").path("answerVersionId").asText())
                        .isEqualTo(fixture.answerId().toString());
                assertThat(snapshotJson.path("activeGeneration").path("state").asText())
                        .isEqualTo("RUNNING");
                assertThat(snapshotJson.path("messages").get(0).path("messageId").asText())
                        .isEqualTo(fixture.answerId().toString());
                assertThat(snapshotJson.toString()).contains(GenerationWorkerChainFixture.PREFIX);
                assertThat(fixture.generation().state()).isEqualTo(GenerationState.RUNNING);
                assertThat(fixture.generation().stage()).isEqualTo(GenerationStage.GENERATE);

                fixture.releaseGeneration().countDown();
                try {
                    await("api B receives suffix delta and terminal event", () -> {
                        second.pump();
                        second.drain();
                        List<SseFrame> frames = transport.frames();
                        return frames.stream().anyMatch(frame ->
                                StreamEvents.DELTA.equals(frame.event())
                                        && "CONTENT".equals(deltaChannel(frame))
                                        && SECOND_CONTENT.equals(deltaText(frame)))
                                && frames.stream().anyMatch(frame ->
                                StreamEvents.COMPLETED.equals(frame.event()));
                    }, TIMEOUT);
                } catch (AssertionError failure) {
                    throw new AssertionError("api B suffix/terminal timed out; frames="
                            + transport.frames().stream()
                                    .map(frame -> frame.event() + ":" + frame.id() + ":" + frame.data()).toList()
                            + ", generation=" + fixture.generation().state() + "/"
                            + fixture.generation().stage() + ", streamEvents="
                            + streamEventCount(jdbc, fixture.sessionId()) + ", completedEvents="
                            + completedStreamEventCount(jdbc, fixture.sessionId()), failure);
                }
                List<SseFrame> frames = transport.frames();
                assertThat(frames).filteredOn(frame -> StreamEvents.DELTA.equals(frame.event()))
                        .extracting(GenerationWorkerChainIT::deltaText)
                        .containsExactly(SECOND_CONTENT);
                SseFrame suffix = frames.stream()
                        .filter(frame -> StreamEvents.DELTA.equals(frame.event()))
                        .findFirst()
                        .orElseThrow();
                assertThat(STREAM_CODEC.readTree(suffix.data()).path("answerVersionId").asText())
                        .isEqualTo(fixture.answerId().toString());
                assertThat(Long.parseLong(suffix.id())).isGreaterThan(Long.parseLong(cursor));
                SseFrame terminal = frames.stream()
                        .filter(frame -> StreamEvents.COMPLETED.equals(frame.event()))
                        .findFirst()
                        .orElseThrow();
                assertThat(Long.parseLong(terminal.id()))
                        .isGreaterThan(Long.parseLong(suffix.id()));
                var terminalJson = STREAM_CODEC.readTree(terminal.data());
                assertThat(terminalJson.path("answerVersionId").asText())
                        .isEqualTo(fixture.answerId().toString());
                assertThat(terminalJson.path("state").asText()).isEqualTo("COMPLETED");
            }
        } finally {
            apiTwo.close();
        }
    }

    private static void assertChainCompleted(GenerationWorkerChainFixture fixture, UUID epoch,
            JdbcTemplate jdbc, WorkerInstance worker) throws Exception {
        assertThat(fixture.generation().state()).isEqualTo(GenerationState.COMPLETED);
        assertThat(fixture.generation().stage()).isEqualTo(GenerationStage.TERMINAL);
        assertThat(fixture.stages()).hasSize(3);
        assertThat(fixture.embeddingCalls()).isEqualTo(1);
        assertThat(fixture.rerankCalls()).isEqualTo(1);
        assertThat(fixture.streamCalls()).isEqualTo(1);
        assertThat(fixture.modelCallCount()).isEqualTo(2);
        GenerationCompletionReceipt receipt = fixture.latestReceipt();
        assertThat(receipt).isNotNull();
        QaGenerationModelStageEntity generateStage = fixture.stageFor(GenerationStage.GENERATE);
        assertThat(receipt.generationId()).isEqualTo(fixture.generation().id());
        assertThat(receipt.taskId()).isEqualTo(generateStage.taskId());
        assertThat(receipt.attemptId()).isEqualTo(fixture.generation().streamAttemptId());
        assertThat(receipt.producerExecutionEpoch())
                .isEqualTo(fixture.generation().streamProducerExecutionEpoch().longValue());
        assertThat(receipt.finalBatchNo()).isEqualTo(4L);
        assertThat(outboxCount(jdbc, epoch)).isEqualTo(6L);
        assertThat(confirmedCount(jdbc, epoch)).isEqualTo(6L);
        assertThat(outboxSourceTypeCount(jdbc, epoch, QaGenerationTopology.MODEL_TASK_TYPE))
                .isEqualTo(3L);
        assertThat(outboxSourceTypeCount(jdbc, epoch, QaGenerationTopology.MODEL_COMPLETED_TYPE))
                .isEqualTo(3L);
        assertThat(streamEventCount(jdbc, fixture.sessionId())).isEqualTo(5L);
        assertThat(completedStreamEventCount(jdbc, fixture.sessionId())).isEqualTo(1L);
        verify(fixture.mutations(), times(1)).completeInTx(eq(fixture.generation().id()),
                eq(fixture.answerId()), eq("COMPLETED"), isNull(), any(Instant.class));
        assertTraceReadback(worker.context(), fixture, jdbc);
    }

    private static void assertTraceReadback(AnnotationConfigApplicationContext workerContext,
            GenerationWorkerChainFixture fixture, JdbcTemplate jdbc) {
        assertThat(jdbc.queryForObject("SELECT count(*) FROM public.qa_llm_call", Long.class))
                .isEqualTo(2L);
        assertThat(jdbc.queryForObject("SELECT count(*) FROM public.qa_llm_call"
                + " WHERE stage = 'RERANK'", Long.class)).isEqualTo(1L);
        UUID generateCallId = jdbc.queryForObject(
                "SELECT call_id FROM public.qa_llm_call WHERE stage = 'GENERATE'", UUID.class);
        QaLlmTrace trace = workerContext.getBean(QaLlmTrace.class);
        TransactionTemplate transactions = new TransactionTemplate(
                workerContext.getBean(PlatformTransactionManager.class));
        QaPorts.LlmCall call = transactions.execute(
                status -> trace.readCall(generateCallId).orElseThrow());
        assertThat(call.stage()).isEqualTo("GENERATE");
        assertThat(call.status()).isEqualTo(QaPorts.CallStatus.SUCCEEDED);
        assertThat(call.outputMessageId()).isEqualTo(fixture.answerId());
        assertThat(call.outputStatus()).isEqualTo(QaPorts.OutputStatus.COMPLETE);
        List<QaPorts.LlmCallInput> inputs = transactions.execute(
                status -> trace.readInputs(generateCallId));
        assertThat(inputs).isNotEmpty();
        List<QaPorts.LlmMessage> messages = transactions.execute(
                status -> trace.readMessages(generateCallId));
        assertThat(messages).isNotEmpty();
        QaPorts.LlmMessage output = transactions.execute(
                status -> trace.readOutputMessage(generateCallId).orElseThrow());
        assertThat(output.messageId()).isEqualTo(fixture.answerId());
        assertThat(output.content()).isEqualTo(FULL_CONTENT);
        assertThat(output.thinking()).isEqualTo(THINKING_TEXT);
        assertThat(jdbc.queryForObject("SELECT content FROM public.qa_llm_message"
                + " WHERE message_id = ?", String.class, fixture.answerId()))
                .isEqualTo(FULL_CONTENT);
        assertThat(jdbc.queryForObject("SELECT thinking FROM public.qa_llm_message"
                + " WHERE message_id = ?", String.class, fixture.answerId()))
                .isEqualTo(THINKING_TEXT);
    }

    private static void assertDuplicateReceiptsDoNotOutboxAgain(
            GenerationWorkerChainFixture fixture, QaGenerationTopology topology,
            RabbitSettings rabbit, UUID epoch, JdbcTemplate jdbc) throws Exception {
        long outboxBefore = outboxCount(jdbc, epoch);
        long confirmedBefore = confirmedCount(jdbc, epoch);
        long eventsBefore = streamEventCount(jdbc, fixture.sessionId());
        long locksBefore = fixture.lockCalls();
        CachingConnectionFactory connection = publisherConnection(rabbit);
        try {
            RabbitPublisher publisher = new RabbitPublisher(connection);
            GenerationPayloadCodec payloads = new GenerationPayloadCodec();
            MessageEnvelopeCodec envelopes = new MessageEnvelopeCodec();
            for (QaGenerationModelStageEntity stage : fixture.stages()) {
                publishCompletion(publisher, topology, epoch, fixture.generation().id(), stage,
                        payloads, envelopes);
            }
            int duplicates = fixture.stages().size();
            await("duplicate completions consumed",
                    () -> fixture.lockCalls() >= locksBefore + duplicates, TIMEOUT);
        } finally {
            connection.destroy();
        }
        assertThat(outboxCount(jdbc, epoch)).isEqualTo(outboxBefore).isEqualTo(6L);
        assertThat(confirmedCount(jdbc, epoch)).isEqualTo(confirmedBefore).isEqualTo(6L);
        assertThat(streamEventCount(jdbc, fixture.sessionId())).isEqualTo(eventsBefore).isEqualTo(5L);
        assertThat(fixture.streamCalls()).isEqualTo(1);
        assertThat(fixture.rerankCalls()).isEqualTo(1);
        assertThat(fixture.embeddingCalls()).isEqualTo(1);
        assertThat(fixture.generation().state()).isEqualTo(GenerationState.COMPLETED);
        verify(fixture.mutations(), times(1)).completeInTx(eq(fixture.generation().id()),
                eq(fixture.answerId()), eq("COMPLETED"), isNull(), any(Instant.class));
    }

    private static void dispatchInitialModelTask(EntityManagerFactory factory,
            QaGenerationTopology topology, QaGenerationModelStageEntity stage) {
        var transactions = new JpaTransactionManager(factory);
        var entities = SharedEntityManagerCreator.createSharedEntityManager(factory);
        var outbox = new GenerationOutbox(new JpaRuntimeStateStore(entities),
                new JpaOutboxStore(entities, new PostgresOutboxNotification(entities), transactions),
                topology);
        var task = new GenerationPayloads.ModelTask(stage.taskId(), stage.itemId(), stage.dispatchNo(),
                DEFAULT_FROZEN);
        new TransactionTemplate(transactions).executeWithoutResult(status ->
                outbox.dispatchModelInTx(QaGenerationTopology.MODEL_QUERY_EMBEDDING, task,
                        Instant.now().minusSeconds(1)));
    }

    private static CachingConnectionFactory publisherConnection(RabbitSettings rabbit) {
        var client = new ConnectionFactory();
        client.setHost(rabbit.host());
        client.setPort(Integer.parseInt(rabbit.port()));
        client.setVirtualHost(rabbit.vhost());
        client.setUsername(rabbit.publisherUsername());
        client.setPassword(rabbit.publisherPassword());
        client.setAutomaticRecoveryEnabled(false);
        var connection = new CachingConnectionFactory(client);
        connection.setPublisherConfirmType(CachingConnectionFactory.ConfirmType.CORRELATED);
        connection.setPublisherReturns(true);
        return connection;
    }

    private static void publishCompletion(RabbitPublisher publisher, QaGenerationTopology topology,
            UUID epoch, UUID generationId, QaGenerationModelStageEntity stage,
            GenerationPayloadCodec payloads, MessageEnvelopeCodec envelopes)
            throws InterruptedException {
        GenerationPayloads.ModelCompleted completed = new GenerationPayloads.ModelCompleted(
                stage.taskId(), generationId, "SUCCEEDED", stage.resultRef());
        MessageEnvelope envelope = new MessageEnvelope(UUID.randomUUID(), epoch, MessageKind.TASK,
                QaGenerationTopology.SCHEMA_VERSION, QaGenerationTopology.PRODUCER,
                QaGenerationTopology.MODEL_COMPLETED_TYPE, completed.businessRef(), 1,
                GenerationOutbox.completionId(completed.taskId()),
                QaGenerationTopology.TASK_EXCHANGE,
                topology.taskRoutingKey(QaGenerationTopology.MODEL_COMPLETED_QA,
                        completed.businessRef()), 1, payloads.encodeModelCompleted(completed),
                null, null);
        assertThat(publisher.publish(envelope.destination(), envelope.routingKey(),
                envelope.messageId(), envelopes.encode(envelope), Duration.ofSeconds(5)))
                .isEqualTo(RabbitPublisher.Outcome.CONFIRMED);
    }

    private static String deltaText(SseFrame frame) {
        return STREAM_CODEC.readTree(frame.data()).path("textAppend").asText();
    }

    private static String deltaChannel(SseFrame frame) {
        return STREAM_CODEC.readTree(frame.data()).path("channel").asText();
    }

    private SchedulerInstance startScheduler(PGSimpleDataSource source, EntityManagerFactory factory,
            QaGenerationTopology topology, RabbitSettings rabbit) throws InterruptedException {
        SchedulerInstance scheduler = schedulerContext(source, factory, topology, rabbit);
        SchedulerOutboxSettings settings = scheduler.context().getBean(SchedulerOutboxSettings.class);
        assertThat(settings.periodicRecoveryEnabled()).isFalse();
        assertThat(scheduler.context().getBean(SchedulerOutboxRouteRegistry.class).routes())
                .contains(new OutboxRoute("project2.task", "qa.generation.0"),
                        new OutboxRoute("project2.task", "qa.deadline.0"),
                        new OutboxRoute("project2.task", "model.query-embedding.0"),
                        new OutboxRoute("project2.task", "model.rerank.0"),
                        new OutboxRoute("project2.task", "model.generate.0"),
                        new OutboxRoute("project2.task", "model.completed.qa.0"));
        scheduler.publisher().start();
        await("scheduler role ready", scheduler.publisher()::ready, TIMEOUT);
        int dueAfterBoot = scheduler.outbox().dueCalls();
        Thread.sleep(250);
        assertThat(scheduler.outbox().dueCalls())
                .as("periodic recovery is disabled, so an idle scheduler must not scan")
                .isEqualTo(dueAfterBoot);
        return scheduler;
    }

    private SchedulerInstance schedulerContext(PGSimpleDataSource source,
            EntityManagerFactory factory, QaGenerationTopology topology, RabbitSettings rabbit) {
        var context = new AnnotationConfigApplicationContext();
        Map<String, Object> properties = new java.util.LinkedHashMap<>();
        properties.put("APP_ROLE", "scheduler");
        properties.put("RABBITMQ_HOST", rabbit.host());
        properties.put("RABBITMQ_PORT", rabbit.port());
        properties.put("RABBITMQ_VHOST", rabbit.vhost());
        properties.put("RABBITMQ_PUBLISHER_USERNAME", rabbit.publisherUsername());
        properties.put("RABBITMQ_PUBLISHER_PASSWORD", rabbit.publisherPassword());
        properties.put("OUTBOX_PUBLISH_BATCH_SIZE", "20");
        properties.put("OUTBOX_PUBLISH_CONFIRM_TIMEOUT_MS", "3000");
        properties.put("OUTBOX_RECOVERY_INTERVAL_MS", "0");
        properties.put("SCHEDULER_LOCK_CHECK_INTERVAL_MS", "3600000");
        context.getEnvironment().getPropertySources()
                .addFirst(new MapPropertySource("qa-worker-chain-scheduler", properties));

        var transactions = new JpaTransactionManager(factory);
        var entities = SharedEntityManagerCreator.createSharedEntityManager(factory);
        context.registerBean(DataSource.class, () -> source);
        context.registerBean(EntityManagerFactory.class, () -> factory);
        context.registerBean(PlatformTransactionManager.class, () -> transactions);
        context.registerBean(EntityManager.class, () -> entities);
        context.registerBean(RuntimeStateStore.class, () -> new JpaRuntimeStateStore(entities));
        var observed = new java.util.concurrent.atomic.AtomicReference<ObservedOutboxStore>();
        context.registerBean(OutboxStore.class, () -> {
            var store = new ObservedOutboxStore(new JpaOutboxStore(entities,
                    new PostgresOutboxNotification(entities), transactions,
                    context.getBean(io.github.iy88.project2.core.async.outbox.OutboxOwnership.class)));
            observed.set(store);
            return store;
        });
        context.registerBean(PendingAdminInvitations.class, () -> mock(PendingAdminInvitations.class));
        registerClass(context, "io.github.iy88.project2.runtime.RuntimeRoleConfiguration");
        registerClass(context, "io.github.iy88.project2.runtime.SchedulerRoleConfiguration");
        registerClass(context, "io.github.iy88.project2.runtime.outbox.SchedulerOutboxConfiguration");
        context.registerBean(QaGenerationRepository.class,
                () -> mock(QaGenerationRepository.class));
        context.registerBean(QaGenerationContextRepository.class,
                () -> mock(QaGenerationContextRepository.class));
        context.registerBean(QaGenerationModelStageRepository.class,
                () -> mock(QaGenerationModelStageRepository.class));
        context.register(QaGenerationConfiguration.class);
        context.refresh();
        assertThat(context.getBean(QaGenerationTopology.class).shardCount()).isEqualTo(topology.shardCount());
        return new SchedulerInstance(context, observed.get(),
                context.getBean(SchedulerOutboxPublisher.class));
    }

    private WorkerInstance productionWorkerContext(EntityManagerFactory factory,
            QaGenerationTopology topology, RabbitSettings rabbit,
            StatefulRedisConnection<String, String> redisConnection, String namespace,
            GenerationWorkerChainFixture fixture, JdbcTemplate jdbc) {
        var context = new AnnotationConfigApplicationContext();
        Map<String, Object> properties = new java.util.LinkedHashMap<>();
        properties.put("APP_ROLE", "worker");
        properties.put("RABBITMQ_HOST", rabbit.host());
        properties.put("RABBITMQ_PORT", rabbit.port());
        properties.put("RABBITMQ_VHOST", rabbit.vhost());
        properties.put("RABBITMQ_CONSUMER_USERNAME", rabbit.consumerUsername());
        properties.put("RABBITMQ_CONSUMER_PASSWORD", rabbit.consumerPassword());
        properties.put("QA_GENERATION_MQ_CONSUMER_CONCURRENCY", "1");
        properties.put("QA_GENERATION_MQ_CONSUMER_PREFETCH", "1");
        properties.put("QA_GENERATION_MQ_CONNECTION_TIMEOUT_MS", "3000");
        properties.put("QA_MQ_SHARD_COUNT", Integer.toString(topology.shardCount()));
        properties.put("QA_STREAM_BATCH_MAX_ITEMS", "1");
        properties.put("DASHSCOPE_GENERAL_MODEL", "general-model");
        properties.put("DASHSCOPE_RERANKER_MODEL", "rerank-model");
        properties.put("LLM_CONTEXT_LIMIT_TOKENS", "10000");
        properties.put("LLM_INPUT_LIMIT_TOKENS", "8000");
        properties.put("LLM_MAX_OUTPUT_TOKENS", "200");
        properties.put("APP_LLM_QUOTA_PRICING_VERSION", "price-test");
        properties.put("REDIS_NAMESPACE", namespace);
        context.getEnvironment().getPropertySources()
                .addFirst(new MapPropertySource("qa-worker-chain-worker", properties));

        var transactions = new JpaTransactionManager(factory);
        var entities = SharedEntityManagerCreator.createSharedEntityManager(factory);
        context.registerBean(EntityManager.class, () -> entities);
        context.registerBean(PlatformTransactionManager.class, () -> transactions);
        context.registerBean(RuntimeStateStore.class, () -> new JpaRuntimeStateStore(entities));
        context.registerBean(TransactionRunner.class, () -> new SpringTransactionRunner(transactions));
        context.registerBean(OutboxStore.class, () -> new JpaOutboxStore(entities,
                new PostgresOutboxNotification(entities), transactions));
        context.registerBean(StatefulRedisConnection.class, () -> redisConnection);
        context.registerBean(QaGenerationRepository.class, () -> fixture.generations(entities));
        context.registerBean(QaGenerationContextRepository.class, fixture::contexts);
        context.registerBean(QaGenerationModelStageRepository.class, fixture::stageStore);
        context.registerBean(GenerationCompletionReceipt.Reader.class, fixture::receipts);
        context.registerBean(QaPorts.QaMutationPort.class, fixture::mutations);
        context.registerBean(QaPorts.QaReadPort.class, fixture::reads);
        context.registerBean(QaPorts.DependencyAccess.class, fixture::dependencies);
        context.registerBean(EvidenceSearchPort.class, fixture::search);
        context.registerBean(RagPipeline.class, fixture::ragPipeline);
        context.registerBean(QaModelCalls.class, () -> tracedCalls(jdbc, fixture.modelCalls()));
        context.registerBean(QaTitleWorker.class, () -> mock(QaTitleWorker.class));
        context.registerBean(GenerationProvider.class, () -> tracedProvider(fixture.provider()));
        context.registerBean(EmbeddingService.class, fixture::embedding);
        context.register(io.github.iy88.project2.qa.projection.QaProjectionConfiguration.class);
        registerClass(context, "io.github.iy88.project2.runtime.RuntimeRoleConfiguration");
        context.registerBean(MaterialSourcePorts.class, fixture::materialSources);
        context.register(QaGenerationConfiguration.class, QaStageConfiguration.class,
                StreamConfiguration.class, GenerationMessagingConfiguration.class,
                QaCallConfiguration.class);
        context.refresh();
        assertThat(context.getBean(QaGenerationTopology.class).shardCount()).isEqualTo(topology.shardCount());
        assertThat(context.getBean(ModelStageHandler.class)).isInstanceOf(QaModelStageWorker.class);
        assertThat(context.getBean(QaLlmTrace.class)).isNotNull();
        var messaging = context.getBean(GenerationMessaging.class);
        messaging.startConsumer();
        return new WorkerInstance(context, messaging);
    }

    /** Records the real attempt fact expected by JpaQaLlmTrace before the gateway traces a call. */
    private static QaModelCalls tracedCalls(JdbcTemplate jdbc, QaModelCalls delegate) {
        return new QaModelCalls() {
            @Override
            public CallResult call(QaCall call, ProviderCallback callback) {
                Timestamp startedAt = Timestamp.from(Instant.now());
                jdbc.update("""
                        INSERT INTO public.model_attempt
                            (call_id, provider, model, operation, purpose, started_at, outcome,
                             outbound_state, sent_at, answer_version_id, execution_epoch,
                             input_count, retry_of_call_id, request_key, pricing_version)
                        VALUES (?, ?, ?, ?, ?, ?, 'PREPARED', 'SENT', ?, ?, ?, ?, ?, ?, ?)
                        """, call.callId(), call.provider(), call.model(), call.operation().name(),
                        call.purpose().name(), startedAt, startedAt, call.answerVersionId(),
                        call.executionEpoch(), call.inputCount(), call.retryOfCallId(),
                        call.requestKey(), call.pricingVersion());
                CallResult result = delegate.call(call, callback);
                String outcome = result.succeeded() ? "SUCCEEDED"
                        : result.state() == CallState.UNKNOWN ? "UNKNOWN" : "FAILED";
                jdbc.update("UPDATE public.model_attempt SET outcome = ?, error_code = ?,"
                        + " ended_at = ? WHERE call_id = ?", outcome, result.errorCode(),
                        Timestamp.from(Instant.now()), call.callId());
                return result;
            }

            @Override
            public CallResult callStreamingTask(QaCall call, ProviderCallback callback) {
                return call(call, callback);
            }

            @Override
            public int recoverExpired() {
                return delegate.recoverExpired();
            }
        };
    }

    /** Streams the fixture provider deltas as CONTENT plus one thinking frame and aggregates them. */
    private static GenerationProvider tracedProvider(GenerationProvider delegate) {
        return new GenerationProvider() {
            @Override
            public String provider() {
                return delegate.provider();
            }

            @Override
            public ProviderCapabilities capabilities() {
                return delegate.capabilities();
            }

            @Override
            public GenerationResult stream(GenerationRequest request,
                    java.util.function.Consumer<GenerationDelta> onDelta) {
                StringBuilder content = new StringBuilder();
                StringBuilder thinking = new StringBuilder();
                AtomicBoolean thinkingSent = new AtomicBoolean();
                GenerationResult reply = delegate.stream(request, delta -> {
                    if (thinkingSent.compareAndSet(false, true)) {
                        GenerationDelta thought = GenerationDelta.thinking(THINKING_TEXT);
                        thinking.append(thought.text());
                        onDelta.accept(thought);
                    }
                    GenerationDelta forwarded = delta.kind().isContent()
                            ? new GenerationDelta(GenerationProvider.DeltaKind.CONTENT, delta.text())
                            : delta;
                    if (forwarded.isThinking()) {
                        thinking.append(forwarded.text());
                    } else {
                        content.append(forwarded.text());
                    }
                    onDelta.accept(forwarded);
                });
                return new GenerationResult(reply.providerRequestId(), reply.finishReason(),
                        reply.usage(), content.toString(), thinking.toString());
            }

            @Override
            public RerankResult rerank(RerankRequest request) {
                return delegate.rerank(request);
            }
        };
    }

    private ApiInstance liveApiContext(EntityManagerFactory factory, String redisUrl,
            String namespace, UUID actorId, UUID sessionId, UUID answerId) {
        var context = new AnnotationConfigApplicationContext();
        Map<String, Object> properties = new java.util.LinkedHashMap<>();
        properties.put("APP_ROLE", "api");
        properties.put("REDIS_NAMESPACE", namespace);
        properties.put("QA_SSE_HEARTBEAT_SECONDS", "15");
        properties.put("QA_SSE_LEASE_SECONDS", "60");
        properties.put("QA_SSE_MAX_CONNECTIONS_PER_ACCOUNT", "4");
        properties.put("QA_SSE_MAX_PENDING_BYTES", "524288");
        properties.put("QA_SSE_CATCHUP_LIMIT", "100");
        context.getEnvironment().getPropertySources()
                .addFirst(new MapPropertySource("qa-worker-chain-api", properties));

        var entities = SharedEntityManagerCreator.createSharedEntityManager(factory);
        QaPorts.QaReadPort reads = mock(QaPorts.QaReadPort.class);
        var client = RedisClient.create(redisUrl);
        var connection = client.connect();
        context.registerBean(EntityManager.class, () -> entities);
        context.registerBean(QaPorts.QaReadPort.class, () -> reads);
        context.registerBean(SessionAccess.class, () -> mock(SessionAccess.class));
        context.registerBean(RedisClient.class, () -> client);
        context.registerBean(StatefulRedisConnection.class, () -> connection);
        registerClass(context, "io.github.iy88.project2.runtime.RuntimeRoleConfiguration");
        context.registerBean(MaterialSourcePorts.class, () -> mock(MaterialSourcePorts.class));
        context.register(StreamConfiguration.class, QaStreamController.class);
        context.refresh();
        when(reads.authorizeSubscription(eq(actorId), eq(sessionId), any()))
                .thenReturn(new QaPorts.AccessStamp(actorId, 0, 1));
        when(reads.readConsistentSnapshot(eq(actorId), eq(sessionId), isNull()))
                .thenAnswer(ignored -> new QaPorts.ConsistentSnapshot(
                        liveSnapshot(context.getBean(StreamReader.class),
                                context.getBean(StreamPayloadCodec.class), sessionId, answerId),
                        new QaPorts.AccessStamp(actorId, 0, 1)));
        when(reads.readOwnedSnapshot(eq(actorId), eq(sessionId), any()))
                .thenAnswer(ignored -> liveSnapshot(context.getBean(StreamReader.class),
                        context.getBean(StreamPayloadCodec.class), sessionId, answerId));
        context.getBean(RedisStreamWakeSubscriber.class).ensureStarted();
        assertThat(context.getBean(QaStreamController.class)).isNotNull();
        return new ApiInstance(context, client, connection,
                context.getBean(SseSubscriptionService.class),
                context.getBean(InMemoryStreamWakeHub.class));
    }

    private static QaViews.SessionSnapshot liveSnapshot(StreamReader reader,
            StreamPayloadCodec codec, UUID sessionId, UUID answerId) {
        StreamReader.Result result = reader.readAfter(sessionId, 0, 100, 0);
        StringBuilder text = new StringBuilder();
        long through = 0;
        String terminalState = null;
        for (StreamEvent event : result.events()) {
            through = event.seq();
            if (StreamEvents.DELTA.equals(event.eventType())) {
                var payload = codec.readTree(event.data());
                if (!"THINKING".equals(payload.path("channel").asText())) {
                    text.append(payload.path("textAppend").asText());
                }
            } else if (StreamEvents.COMPLETED.equals(event.eventType())) {
                terminalState = "COMPLETED";
            } else if (StreamEvents.FAILED.equals(event.eventType())) {
                terminalState = "FAILED";
            }
        }
        List<QaViews.MessageView> messages = text.isEmpty() ? List.of()
                : List.of(new QaViews.UserMessageView(answerId, null, "ASSISTANT",
                        text.toString(), List.of(), null));
        String state = terminalState == null ? "RUNNING" : terminalState;
        return new QaViews.SessionSnapshot(sessionId, null, "1", Long.toString(through), answerId,
                new QaViews.ActiveGenerationView(answerId, state), null, null, messages, List.of(),
                QaViews.ContextUsage.unavailable(), List.of(), null, null, null);
    }

    private static void registerClass(AnnotationConfigApplicationContext context, String name) {
        try {
            context.register(Class.forName(name));
        } catch (ClassNotFoundException failure) {
            throw new IllegalStateException(failure);
        }
    }

    private static void declareTopology(Channel channel, QaGenerationTopology topology)
            throws IOException {
        channel.exchangeDeclare(QaGenerationTopology.TASK_EXCHANGE, "direct", true);
        for (QaGenerationTopology.Binding binding : topology.taskBindings()) {
            channel.queueDeclare(binding.queue(), true, false, false, null);
            channel.queueBind(binding.queue(), binding.exchange(), binding.routingKey());
        }
    }

    private static void cleanupTopology(Channel channel, QaGenerationTopology topology) {
        for (QaGenerationTopology.Binding binding : topology.taskBindings()) {
            try {
                channel.queueDelete(binding.queue());
            } catch (IOException ignored) {
                // Best-effort cleanup for an isolated test vhost.
            }
        }
    }

    private static boolean subscriptionsReady(GenerationMessaging messaging) {
        Map<String, Boolean> subscriptions = messaging.queueSubscriptions();
        List<String> queues = new ArrayList<>();
        for (String route : QaGenerationTopology.MODEL_TASK_ROUTES) {
            queues.add("project2.task." + route + ".0");
        }
        queues.add("project2.task.model.completed.qa.0");
        queues.add("project2.task.qa.deadline.0");
        return queues.stream().allMatch(queue -> Boolean.TRUE.equals(subscriptions.get(queue)));
    }

    private static long outboxCount(JdbcTemplate jdbc, UUID epoch) {
        return jdbc.queryForObject("SELECT count(*) FROM public.async_outbox WHERE recovery_epoch = ?",
                Long.class, epoch);
    }

    private static long confirmedCount(JdbcTemplate jdbc, UUID epoch) {
        return jdbc.queryForObject("SELECT count(*) FROM public.async_outbox"
                + " WHERE recovery_epoch = ? AND publish_state = 'CONFIRMED'", Long.class, epoch);
    }

    private static long outboxSourceTypeCount(JdbcTemplate jdbc, UUID epoch, String sourceType) {
        return jdbc.queryForObject("SELECT count(*) FROM public.async_outbox"
                + " WHERE recovery_epoch = ? AND source_type = ?", Long.class, epoch, sourceType);
    }

    private static long streamEventCount(JdbcTemplate jdbc, UUID sessionId) {
        return jdbc.queryForObject(
                "SELECT count(*) FROM public.qa_stream_event WHERE session_id = ?",
                Long.class, sessionId);
    }

    private static long completedStreamEventCount(JdbcTemplate jdbc, UUID sessionId) {
        return jdbc.queryForObject("SELECT count(*) FROM public.qa_stream_event"
                + " WHERE session_id = ? AND event_type = ?", Long.class, sessionId,
                StreamEvents.COMPLETED);
    }

    private static void await(String description, BooleanSupplier condition, Duration timeout)
            throws InterruptedException {
        Instant deadline = Instant.now().plus(timeout);
        while (!condition.getAsBoolean()) {
            if (Instant.now().isAfter(deadline)) {
                throw new AssertionError("timed out waiting for " + description);
            }
            Thread.sleep(25);
        }
    }

    private record SchedulerInstance(AnnotationConfigApplicationContext context,
            ObservedOutboxStore outbox, SchedulerOutboxPublisher publisher) implements AutoCloseable {
        @Override
        public void close() {
            context.close();
        }
    }

    private record WorkerInstance(AnnotationConfigApplicationContext context, GenerationMessaging messaging)
            implements AutoCloseable {
        @Override
        public void close() {
            context.close();
        }
    }

    private record ApiInstance(AnnotationConfigApplicationContext context, RedisClient client,
            StatefulRedisConnection<String, String> connection, SseSubscriptionService service,
            InMemoryStreamWakeHub hub) implements AutoCloseable {
        @Override
        public void close() {
            context.close();
            connection.close();
            client.close();
        }
    }

    private static final class ObservedOutboxStore implements OutboxStore {
        private final OutboxStore delegate;
        private final AtomicInteger dueCalls = new AtomicInteger();

        private ObservedOutboxStore(OutboxStore delegate) {
            this.delegate = delegate;
        }

        int dueCalls() {
            return dueCalls.get();
        }

        @Override
        public UUID persist(MessageIntent intent) {
            return delegate.persist(intent);
        }

        @Override
        public List<OutboxRecord> due(UUID recoveryEpoch, int limit, Instant now) {
            dueCalls.incrementAndGet();
            return delegate.due(recoveryEpoch, limit, now);
        }

        @Override
        public List<OutboxRecord> due(UUID recoveryEpoch, OutboxRoute route, int limit,
                Instant now) {
            dueCalls.incrementAndGet();
            return delegate.due(recoveryEpoch, route, limit, now);
        }

        @Override
        public java.util.Optional<Instant> nextPendingAt(UUID recoveryEpoch, OutboxRoute route) {
            return delegate.nextPendingAt(recoveryEpoch, route);
        }

        @Override
        public boolean recordConfirmed(UUID messageId, UUID recoveryEpoch, Instant confirmedAt) {
            return delegate.recordConfirmed(messageId, recoveryEpoch, confirmedAt);
        }

        @Override
        public boolean recordFailure(UUID messageId, UUID recoveryEpoch, String errorCode,
                Instant nextPublishAt) {
            return delegate.recordFailure(messageId, recoveryEpoch, errorCode, nextPublishAt);
        }
    }

    private record RabbitSettings(String host, String port, String vhost,
            String adminUsername, String adminPassword,
            String publisherUsername, String publisherPassword,
            String consumerUsername, String consumerPassword) {
        static RabbitSettings load(Path file) throws IOException {
            var properties = new Properties();
            try (var reader = Files.newBufferedReader(file, StandardCharsets.UTF_8)) {
                properties.load(reader);
            }
            return new RabbitSettings(
                    required(properties, "RABBITMQ_HOST"),
                    required(properties, "RABBITMQ_PORT"),
                    required(properties, "RABBITMQ_VHOST"),
                    required(properties, "RABBITMQ_ADMIN_USERNAME"),
                    required(properties, "RABBITMQ_ADMIN_PASSWORD"),
                    required(properties, "RABBITMQ_PUBLISHER_USERNAME"),
                    required(properties, "RABBITMQ_PUBLISHER_PASSWORD"),
                    required(properties, "RABBITMQ_CONSUMER_USERNAME"),
                    required(properties, "RABBITMQ_CONSUMER_PASSWORD"));
        }

        Connection adminConnection() throws IOException, TimeoutException {
            ConnectionFactory factory = new ConnectionFactory();
            factory.setHost(host);
            factory.setPort(Integer.parseInt(port));
            factory.setVirtualHost(vhost);
            factory.setUsername(adminUsername);
            factory.setPassword(adminPassword);
            factory.setAutomaticRecoveryEnabled(false);
            return factory.newConnection();
        }

        private static String required(Properties properties, String key) {
            String value = properties.getProperty(key);
            if (value == null || value.isBlank()) {
                throw new IllegalArgumentException(key + " is required");
            }
            return value;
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
