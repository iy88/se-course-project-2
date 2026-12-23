package io.github.iy88.project2.qa.messaging;

import static org.assertj.core.api.Assertions.assertThat;
import static org.junit.jupiter.api.Assumptions.assumeTrue;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

import com.rabbitmq.client.Channel;
import com.rabbitmq.client.Connection;
import com.rabbitmq.client.ConnectionFactory;
import io.github.iy88.project2.contracts.course.MaterialSourcePorts;
import io.github.iy88.project2.account.enrollment.PendingAdminInvitations;
import io.github.iy88.project2.core.async.outbox.OutboxRecord;
import io.github.iy88.project2.core.async.outbox.OutboxRoute;
import io.github.iy88.project2.core.async.outbox.OutboxStore;
import io.github.iy88.project2.core.async.runtime.RuntimeStateStore;
import io.github.iy88.project2.core.security.session.SessionAccess;
import io.github.iy88.project2.postgresql.JpaOutboxStore;
import io.github.iy88.project2.postgresql.JpaRuntimeStateStore;
import io.github.iy88.project2.postgresql.PostgresOutboxNotification;
import io.github.iy88.project2.qa.QaGenerationOptions;
import io.github.iy88.project2.qa.QaPorts;
import io.github.iy88.project2.qa.QaViews;
import io.github.iy88.project2.qa.bridge.QaTitleWorker;
import io.github.iy88.project2.qa.generation.GenerationCompletionReceipt;
import io.github.iy88.project2.qa.generation.GenerationOutbox;
import io.github.iy88.project2.qa.generation.GenerationPayloads;
import io.github.iy88.project2.qa.generation.ModelStageHandler;
import io.github.iy88.project2.qa.generation.QaGenerationContextRepository;
import io.github.iy88.project2.qa.generation.QaGenerationModelStageRepository;
import io.github.iy88.project2.qa.generation.QaGenerationRepository;
import io.github.iy88.project2.qa.generation.QaGenerationTopology;
import io.github.iy88.project2.qa.stream.InMemoryStreamWakeHub;
import io.github.iy88.project2.qa.stream.SseFrame;
import io.github.iy88.project2.qa.stream.SseSession;
import io.github.iy88.project2.qa.stream.SseSubscriptionService;
import io.github.iy88.project2.qa.stream.SseTransport;
import io.github.iy88.project2.qa.stream.StreamEvent;
import io.github.iy88.project2.qa.stream.StreamEvents;
import io.github.iy88.project2.qa.stream.StreamItEntityManagers;
import io.github.iy88.project2.qa.stream.StreamPayloadCodec;
import io.github.iy88.project2.qa.stream.StreamReader;
import io.github.iy88.project2.runtime.outbox.SchedulerOutboxPublisher;
import io.github.iy88.project2.runtime.outbox.SchedulerOutboxRouteRegistry;
import io.github.iy88.project2.runtime.outbox.SchedulerOutboxSettings;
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
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.TimeoutException;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.AtomicLong;
import java.util.function.BooleanSupplier;
import javax.sql.DataSource;
import org.flywaydb.core.Flyway;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.condition.EnabledIfSystemProperty;
import org.junit.jupiter.api.parallel.ResourceLock;
import org.postgresql.ds.PGSimpleDataSource;
import org.springframework.context.annotation.AnnotationConfigApplicationContext;
import org.springframework.core.env.MapPropertySource;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.orm.jpa.JpaTransactionManager;
import org.springframework.orm.jpa.SharedEntityManagerCreator;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.support.TransactionTemplate;

/**
 * Real PostgreSQL, RabbitMQ and Redis role-assembly regression for the QA event chain.
 *
 * <p>The scheduler context is assembled through the production role configurations with periodic
 * recovery disabled, so committed QA model tasks reach the broker only through the commit
 * notification handled by its unified outbox publisher. Two worker-role contexts consume
 * those tasks through the production generation messaging wiring. Two API-role contexts open SSE
 * subscriptions through the production stream wiring; the second API resumes the same answer from
 * PostgreSQL after the first disconnects. The only test stand-ins are the session/attachment/model
 * collaborators and the stream read-port projection used to expose committed rows.</p>
 */
@ResourceLock("qa-generation-rabbit-queues")
@EnabledIfSystemProperty(named = "it.dbInitEnvFile", matches = ".+")
class GenerationEventChainIT {
    private static final Duration TIMEOUT = Duration.ofSeconds(20);
    private static final QaGenerationOptions.Frozen DEFAULT_FROZEN = QaGenerationOptions.resolve(
            QaGenerationOptions.Request.defaults(), QaGenerationOptions.Policy.dashScopeVerified()).frozen();

    @Test
    void productionSchedulerDeliversCommittedQaTasksToTwoWorkersAndSecondApiResumesAnswer()
            throws Exception {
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
        String database = "qa_role_chain_it_" + UUID.randomUUID().toString().replace("-", "");
        JdbcTemplate adminJdbc = new JdbcTemplate(admin.source(admin.database()));
        adminJdbc.execute("CREATE DATABASE " + database);
        try {
            PGSimpleDataSource source = admin.source(database);
            Flyway.configure().dataSource(source).defaultSchema("public").load().migrate();
            JdbcTemplate jdbc = new JdbcTemplate(source);
            ChainFixture fixture = seedFixture(jdbc);
            QaGenerationTopology topology = new QaGenerationTopology(1);
            String namespace = "qa-role-chain-" + UUID.randomUUID();
            try (EntityManagerFactory factory = entityManagerFactory(source);
                    Connection adminRabbit = rabbit.adminConnection();
                    Channel topologyChannel = adminRabbit.createChannel()) {
                declareTopology(topologyChannel, topology);
                try {
                    exerciseRoleChain(source, factory, jdbc, topology, rabbit, redisUrl, namespace,
                            fixture);
                } finally {
                    cleanupTopology(topologyChannel, topology);
                }
            }
        } finally {
            adminJdbc.execute("DROP DATABASE IF EXISTS " + database + " WITH (FORCE)");
        }
    }

    private static ChainFixture seedFixture(JdbcTemplate jdbc) {
        UUID epoch = UUID.randomUUID();
        UUID sessionId = UUID.randomUUID();
        UUID actorId = UUID.randomUUID();
        UUID questionId = UUID.randomUUID();
        UUID answerId = UUID.randomUUID();
        UUID generationId = UUID.randomUUID();
        Instant now = Instant.now();
        jdbc.update("""
                INSERT INTO public.async_runtime_state
                    (singleton, gate_state, recovery_epoch, topology_version)
                VALUES (true, 'OPEN', ?, 'qa-role-chain-it')
                """, epoch);
        jdbc.update("""
                INSERT INTO public.qa_session (id, owner_id, origin_type, origin_snapshot)
                VALUES (?, ?, 'DIRECT', '{"type":"DIRECT","titleSnapshots":{}}')
                """, sessionId, actorId);
        jdbc.update("""
                INSERT INTO public.qa_question_version (id, session_id, question_id, version_no, prompt_markdown)
                VALUES (?, ?, ?, 1, 'question')
                """, questionId, sessionId, questionId);
        jdbc.update("""
                INSERT INTO public.qa_answer_version (id, session_id, question_version_id, version_no, state, ended_at)
                VALUES (?, ?, ?, 1, 'COMPLETED', ?)
                """, answerId, sessionId, questionId, Timestamp.from(now));
        jdbc.update("""
                INSERT INTO public.qa_generation
                    (id, session_id, question_version_id, answer_version_id, actor_id,
                     access_level, request_id, payload_hash, state, stage, stage_revision,
                     generation_deadline, accepted_at, ended_at, dispatch_no, execution_epoch,
                     requested_query_rewrite_enabled, effective_query_rewrite_enabled,
                     effective_thinking_level, options_version, options_fingerprint)
                VALUES (?, ?, ?, ?, ?, 'STUDENT', ?, 'qa-role-chain', 'COMPLETED',
                     'TERMINAL', 0, ?, ?, ?, 1, 0,
                     false, false, 'MEDIUM', ?, ?)
                """, generationId, sessionId, questionId, answerId, actorId,
                UUID.randomUUID(), Timestamp.from(now.plusSeconds(120)),
                Timestamp.from(now), Timestamp.from(now),
                DEFAULT_FROZEN.version(), DEFAULT_FROZEN.fingerprint());
        return new ChainFixture(epoch, sessionId, actorId, answerId);
    }

    private void exerciseRoleChain(PGSimpleDataSource source, EntityManagerFactory factory,
            JdbcTemplate jdbc, QaGenerationTopology topology, RabbitSettings rabbit,
            String redisUrl, String namespace, ChainFixture fixture) throws Exception {
        try (SchedulerInstance scheduler = startScheduler(source, factory, topology, rabbit)) {
            int dueAfterBoot = scheduler.outbox().dueCalls();
            try (WorkerPair workers = startWorkers(factory, topology, rabbit, redisUrl, namespace,
                    fixture)) {
                await("worker subscriptions", workers::allSubscribed, TIMEOUT);
                ApiInstance apiOne = apiContext(factory, redisUrl, namespace, fixture.actorId(),
                        fixture.sessionId(), fixture.answerId());
                try {
                    firstApiSeesCommittedDeltas(apiOne, factory, jdbc, topology, fixture, workers);
                    assertThat(scheduler.outbox().dueCalls()).isGreaterThan(dueAfterBoot);
                    secondApiResumesSnapshot(factory, redisUrl, namespace, jdbc, fixture,
                            workers.delivered());
                } finally {
                    apiOne.close();
                }
            }
        }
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

    private WorkerPair startWorkers(EntityManagerFactory factory, QaGenerationTopology topology,
            RabbitSettings rabbit, String redisUrl, String namespace, ChainFixture fixture) {
        AtomicLong sequence = new AtomicLong();
        List<String> delivered = java.util.Collections.synchronizedList(new ArrayList<>());
        CountDownLatch handled = new CountDownLatch(2);
        RedisClient redisOne = RedisClient.create(redisUrl);
        RedisClient redisTwo = RedisClient.create(redisUrl);
        var connectionOne = redisOne.connect();
        var connectionTwo = redisTwo.connect();
        try {
            WorkerInstance one = workerContext(factory, topology, new StreamWritingHandler(
                    "worker-1", fixture.sessionId(), fixture.answerId(), handled, delivered),
                    sequence, connectionOne, rabbit, namespace);
            WorkerInstance two = workerContext(factory, topology, new StreamWritingHandler(
                    "worker-2", fixture.sessionId(), fixture.answerId(), handled, delivered),
                    sequence, connectionTwo, rabbit, namespace);
            return new WorkerPair(one, two, List.of(redisOne, redisTwo),
                    List.of(connectionOne, connectionTwo), handled, delivered);
        } catch (RuntimeException failure) {
            connectionOne.close();
            connectionTwo.close();
            redisOne.close();
            redisTwo.close();
            throw failure;
        }
    }

    private void firstApiSeesCommittedDeltas(ApiInstance apiOne, EntityManagerFactory factory,
            JdbcTemplate jdbc, QaGenerationTopology topology, ChainFixture fixture,
            WorkerPair workers) throws Exception {
        TestTransport transport = new TestTransport();
        CountDownLatch wake = new CountDownLatch(1);
        try (var ignored = apiOne.hub().subscribe(fixture.sessionId(),
                (ignoredSession, ignoredSeq) -> wake.countDown());
                SseSession first = apiOne.service().open(fixture.actorId(), fixture.actorId(),
                        fixture.sessionId(), transport, () -> true)) {
            first.drain();
            assertThat(transport.frames()).isNotEmpty();

            commitModelTasks(factory, topology);
            assertThat(workers.handled().await(TIMEOUT.toSeconds(), TimeUnit.SECONDS)).isTrue();
            assertThat(workers.delivered()).hasSize(2);
            assertThat(wake.await(TIMEOUT.toSeconds(), TimeUnit.SECONDS)).isTrue();
            await("worker delta visible to first API", () -> {
                first.pump();
                first.drain();
                return transport.frames().stream()
                        .filter(frame -> StreamEvents.DELTA.equals(frame.event()))
                        .count() >= 2;
            }, TIMEOUT);
            assertThat(transport.frames())
                    .filteredOn(frame -> StreamEvents.DELTA.equals(frame.event()))
                    .hasSize(2);
        }
        await("all committed task rows confirmed",
                () -> confirmedTaskCount(jdbc, fixture.epoch()) == 2, TIMEOUT);
    }

    private void secondApiResumesSnapshot(EntityManagerFactory factory, String redisUrl,
            String namespace, JdbcTemplate jdbc, ChainFixture fixture, List<String> delivered) {
        long generationCount = countGenerations(jdbc);
        long outboxCount = countAllOutboxRows(jdbc, fixture.epoch());
        assertThat(generationCount).isEqualTo(1L);
        assertThat(outboxCount).isEqualTo(2L);
        ApiInstance apiTwo = apiContext(factory, redisUrl, namespace, fixture.actorId(),
                fixture.sessionId(), fixture.answerId());
        try {
            TestTransport transport = new TestTransport();
            try (SseSession second = apiTwo.service().open(fixture.actorId(), fixture.actorId(),
                    fixture.sessionId(), transport, () -> true)) {
                second.drain();
                assertThat(transport.frames())
                        .filteredOn(frame -> StreamEvents.SNAPSHOT.equals(frame.event()))
                        .singleElement()
                        .satisfies(frame -> {
                            for (String text : delivered) {
                                assertThat(frame.data()).contains(text);
                            }
                        });
            }
        } finally {
            apiTwo.close();
        }
        assertThat(countGenerations(jdbc)).isEqualTo(generationCount);
        assertThat(countAllOutboxRows(jdbc, fixture.epoch())).isEqualTo(outboxCount);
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
        context.getEnvironment().getPropertySources().addFirst(new MapPropertySource("qa-role-it", properties));

        var transactions = new JpaTransactionManager(factory);
        var entities = SharedEntityManagerCreator.createSharedEntityManager(factory);
        context.registerBean(DataSource.class, () -> source);
        context.registerBean(EntityManagerFactory.class, () -> factory);
        context.registerBean(PlatformTransactionManager.class, () -> transactions);
        context.registerBean(EntityManager.class, () -> entities);
        context.registerBean(RuntimeStateStore.class, () -> new JpaRuntimeStateStore(entities));
        var observed = new java.util.concurrent.atomic.AtomicReference<ObservedOutboxStore>();
        context.registerBean(OutboxStore.class, () -> {
            // Mirrors AccountLifecycleConfiguration: the scheduler store uses the lock's ownership.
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
        context.registerBean(QaGenerationRepository.class, () -> mock(QaGenerationRepository.class));
        context.registerBean(QaGenerationContextRepository.class, () -> mock(QaGenerationContextRepository.class));
        context.registerBean(QaGenerationModelStageRepository.class, () -> mock(QaGenerationModelStageRepository.class));
        context.register(io.github.iy88.project2.generation.QaGenerationConfiguration.class);
        context.refresh();
        assertThat(context.getBean(QaGenerationTopology.class).shardCount()).isEqualTo(topology.shardCount());
        return new SchedulerInstance(context, observed.get(),
                context.getBean(SchedulerOutboxPublisher.class));
    }

    private WorkerInstance workerContext(EntityManagerFactory factory, QaGenerationTopology topology,
            StreamWritingHandler handler, AtomicLong sequence,
            StatefulRedisConnection<String, String> redisConnection, RabbitSettings rabbit,
            String namespace) {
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
        properties.put("REDIS_NAMESPACE", namespace);
        context.getEnvironment().getPropertySources().addFirst(new MapPropertySource("qa-role-it", properties));

        var transactions = new JpaTransactionManager(factory);
        var entities = SharedEntityManagerCreator.createSharedEntityManager(factory);
        var mutation = mock(QaPorts.QaMutationPort.class);
        when(mutation.nextStreamSeqInTx(any(UUID.class))).thenAnswer(ignored -> sequence.incrementAndGet());
        context.registerBean(EntityManager.class, () -> entities);
        context.registerBean(PlatformTransactionManager.class, () -> transactions);
        context.registerBean(RuntimeStateStore.class, () -> new JpaRuntimeStateStore(entities));
        context.registerBean(QaGenerationTopology.class, () -> topology);
        context.registerBean(QaGenerationRepository.class, () -> mock(QaGenerationRepository.class));
        context.registerBean(QaGenerationContextRepository.class,
                () -> mock(QaGenerationContextRepository.class));
        context.registerBean(QaGenerationModelStageRepository.class,
                () -> mock(QaGenerationModelStageRepository.class));
        context.registerBean(GenerationCompletionReceipt.Reader.class,
                () -> mock(GenerationCompletionReceipt.Reader.class));
        context.registerBean(QaPorts.QaMutationPort.class, () -> mutation);
        context.registerBean(StatefulRedisConnection.class, () -> redisConnection);
        context.registerBean(ModelStageHandler.class, () -> handler);
        context.registerBean(QaTitleWorker.class, () -> mock(QaTitleWorker.class));
        context.registerBean(io.github.iy88.project2.qa.generation.GenerationWorker.class,
                () -> mock(io.github.iy88.project2.qa.generation.GenerationWorker.class));
        context.registerBean(io.github.iy88.project2.qa.generation.GenerationTimeoutScanner.class,
                () -> mock(io.github.iy88.project2.qa.generation.GenerationTimeoutScanner.class));
        registerClass(context, "io.github.iy88.project2.runtime.RuntimeRoleConfiguration");
        context.registerBean(MaterialSourcePorts.class, () -> mock(MaterialSourcePorts.class));
        context.register(GenerationMessagingConfiguration.class, StreamConfiguration.class);
        context.refresh();
        handler.bind(context.getBean(QaPorts.QaEventPort.class), transactions);
        var messaging = context.getBean(GenerationMessaging.class);
        messaging.startConsumer();
        return new WorkerInstance(context, messaging);
    }

    private ApiInstance apiContext(EntityManagerFactory factory, String redisUrl, String namespace,
            UUID actorId, UUID sessionId, UUID answerId) {
        var context = new AnnotationConfigApplicationContext();
        Map<String, Object> properties = new java.util.LinkedHashMap<>();
        properties.put("APP_ROLE", "api");
        properties.put("REDIS_NAMESPACE", namespace);
        properties.put("QA_SSE_HEARTBEAT_SECONDS", "15");
        properties.put("QA_SSE_LEASE_SECONDS", "60");
        properties.put("QA_SSE_MAX_CONNECTIONS_PER_ACCOUNT", "4");
        properties.put("QA_SSE_MAX_PENDING_BYTES", "524288");
        properties.put("QA_SSE_CATCHUP_LIMIT", "100");
        context.getEnvironment().getPropertySources().addFirst(new MapPropertySource("qa-role-it", properties));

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
        when(reads.readConsistentSnapshot(eq(actorId), eq(sessionId), any()))
                .thenAnswer(ignored -> new QaPorts.ConsistentSnapshot(snapshot(context.getBean(StreamReader.class),
                        context.getBean(StreamPayloadCodec.class), sessionId, answerId),
                        new QaPorts.AccessStamp(actorId, 0, 1)));
        context.getBean(RedisStreamWakeSubscriber.class).ensureStarted();
        assertThat(context.getBean(QaStreamController.class)).isNotNull();
        return new ApiInstance(context, client, connection, context.getBean(SseSubscriptionService.class),
                context.getBean(InMemoryStreamWakeHub.class));
    }

    private static void commitModelTasks(EntityManagerFactory factory, QaGenerationTopology topology) {
        var transactions = new JpaTransactionManager(factory);
        var entities = SharedEntityManagerCreator.createSharedEntityManager(factory);
        var outbox = new GenerationOutbox(new JpaRuntimeStateStore(entities),
                new JpaOutboxStore(entities, new PostgresOutboxNotification(entities), transactions),
                topology);
        var taskOne = new GenerationPayloads.ModelTask(UUID.randomUUID(), UUID.randomUUID(), 1, DEFAULT_FROZEN);
        var taskTwo = new GenerationPayloads.ModelTask(UUID.randomUUID(), UUID.randomUUID(), 1, DEFAULT_FROZEN);
        new TransactionTemplate(transactions).executeWithoutResult(status -> {
            outbox.dispatchModelInTx(QaGenerationTopology.MODEL_QUERY_EMBEDDING, taskOne,
                    Instant.now().minusSeconds(1));
            outbox.dispatchModelInTx(QaGenerationTopology.MODEL_QUERY_EMBEDDING, taskTwo,
                    Instant.now().minusSeconds(1));
        });
    }

    private static void registerClass(AnnotationConfigApplicationContext context, String name) {
        try {
            context.register(Class.forName(name));
        } catch (ClassNotFoundException failure) {
            throw new IllegalStateException(failure);
        }
    }

    private static void declareTopology(Channel channel, QaGenerationTopology topology) throws IOException {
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
        return queues.stream().allMatch(queue -> Boolean.TRUE.equals(subscriptions.get(queue)));
    }

    private static QaViews.SessionSnapshot snapshot(StreamReader reader, StreamPayloadCodec codec,
            UUID sessionId, UUID answerId) {
        StreamReader.Result result = reader.readAfter(sessionId, 0, 100, 0);
        List<QaViews.MessageView> messages = new ArrayList<>();
        long through = 0;
        for (StreamEvent event : result.events()) {
            through = event.seq();
            String text = codec.readTree(event.data()).path("textAppend").asText();
            messages.add(new QaViews.UserMessageView(answerId, null, "USER", text, List.of(), null));
        }
        return new QaViews.SessionSnapshot(sessionId, null, "1", Long.toString(through), answerId,
                null, null, null, messages, List.of(), QaViews.ContextUsage.unavailable(), List.of(),
                null, null, null);
    }

    private static long countGenerations(JdbcTemplate jdbc) {
        return jdbc.queryForObject("SELECT count(*) FROM public.qa_generation", Long.class);
    }

    private static long countAllOutboxRows(JdbcTemplate jdbc, UUID epoch) {
        return jdbc.queryForObject("SELECT count(*) FROM public.async_outbox WHERE recovery_epoch = ?",
                Long.class, epoch);
    }

    private static long confirmedTaskCount(JdbcTemplate jdbc, UUID epoch) {
        return jdbc.queryForObject("SELECT count(*) FROM public.async_outbox"
                + " WHERE recovery_epoch = ? AND publish_state = 'CONFIRMED'", Long.class, epoch);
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

    private static EntityManagerFactory entityManagerFactory(PGSimpleDataSource source) {
        return StreamItEntityManagers.entityManagerFactory(source);
    }

    private record ChainFixture(UUID epoch, UUID sessionId, UUID actorId, UUID answerId) { }

    private record WorkerPair(WorkerInstance first, WorkerInstance second, List<RedisClient> clients,
            List<StatefulRedisConnection<String, String>> connections, CountDownLatch handled,
            List<String> delivered) implements AutoCloseable {
        boolean allSubscribed() {
            return subscriptionsReady(first.messaging()) && subscriptionsReady(second.messaging());
        }

        @Override
        public void close() {
            first.close();
            second.close();
            for (StatefulRedisConnection<String, String> connection : connections) {
                connection.close();
            }
            for (RedisClient client : clients) {
                client.close();
            }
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

    private static final class StreamWritingHandler implements ModelStageHandler {
        private final String workerId;
        private final UUID sessionId;
        private final UUID answerId;
        private final CountDownLatch handled;
        private final List<String> delivered;
        private volatile QaPorts.QaEventPort events;
        private volatile PlatformTransactionManager transactions;

        private StreamWritingHandler(String workerId, UUID sessionId, UUID answerId,
                CountDownLatch handled, List<String> delivered) {
            this.workerId = workerId;
            this.sessionId = sessionId;
            this.answerId = answerId;
            this.handled = handled;
            this.delivered = delivered;
        }

        void bind(QaPorts.QaEventPort events, PlatformTransactionManager transactions) {
            this.events = events;
            this.transactions = transactions;
        }

        @Override
        public void processModel(String route, GenerationPayloads.ModelTask task) {
            String text = workerId + ":" + task.taskId();
            new TransactionTemplate(transactions).executeWithoutResult(status ->
                    events.appendInTx(sessionId, answerId, StreamEvents.DELTA,
                            new StreamEvents.Delta(answerId, StreamEvents.CHANNEL_CONTENT, text)));
            delivered.add(text);
            handled.countDown();
        }

        @Override
        public void processCompleted(GenerationPayloads.ModelCompleted completed) {
            // Completion routing is covered by the unit and PostgreSQL outbox tests; this role test
            // verifies committed model tasks and cross-instance answer reads.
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
        public UUID persist(io.github.iy88.project2.core.async.message.MessageIntent intent) {
            return delegate.persist(intent);
        }

        @Override
        public List<OutboxRecord> due(UUID recoveryEpoch, int limit, Instant now) {
            dueCalls.incrementAndGet();
            return delegate.due(recoveryEpoch, limit, now);
        }

        @Override
        public List<OutboxRecord> due(UUID recoveryEpoch, OutboxRoute route, int limit, Instant now) {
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

    private static final class TestTransport implements SseTransport {
        private final List<SseFrame> frames = java.util.Collections.synchronizedList(new ArrayList<>());

        @Override
        public void send(SseFrame frame) {
            frames.add(frame);
        }

        @Override
        public void complete() { }

        @Override
        public void completeWithError(Throwable failure) {
            throw new AssertionError(failure);
        }

        List<SseFrame> frames() {
            synchronized (frames) {
                return List.copyOf(frames);
            }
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
