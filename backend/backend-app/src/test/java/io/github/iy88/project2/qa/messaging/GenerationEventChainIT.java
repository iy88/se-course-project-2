package io.github.iy88.project2.qa.messaging;

import static io.github.iy88.project2.qa.messaging.GenerationOutboxPostgresIT.entityManagerFactory;
import static io.github.iy88.project2.qa.messaging.GenerationOutboxPostgresIT.isolatedDataSource;
import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.ArgumentMatchers.isNull;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.times;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

import com.rabbitmq.client.Channel;
import com.rabbitmq.client.Connection;
import io.github.iy88.project2.core.async.message.MessageEnvelope;
import io.github.iy88.project2.core.async.message.MessageEnvelopeCodec;
import io.github.iy88.project2.core.async.message.MessageIntent;
import io.github.iy88.project2.core.async.message.MessageKind;
import io.github.iy88.project2.core.async.outbox.OutboxPublishLauncher;
import io.github.iy88.project2.core.async.outbox.OutboxPublisher;
import io.github.iy88.project2.core.async.outbox.OutboxRecord;
import io.github.iy88.project2.core.async.outbox.OutboxRoute;
import io.github.iy88.project2.core.async.outbox.OutboxStore;
import io.github.iy88.project2.core.async.runtime.AsyncRuntimeState;
import io.github.iy88.project2.core.async.runtime.RuntimeStateStore;
import io.github.iy88.project2.postgresql.JpaOutboxStore;
import io.github.iy88.project2.postgresql.PostgresNotificationChannels;
import io.github.iy88.project2.postgresql.PostgresNotificationListener;
import io.github.iy88.project2.postgresql.PostgresOutboxNotification;
import io.github.iy88.project2.postgresql.SpringTransactionRunner;
import io.github.iy88.project2.qa.async.QaModelStageWorker;
import io.github.iy88.project2.qa.async.QaModelStageWorkerTest;
import io.github.iy88.project2.qa.generation.GenerationOutbox;
import io.github.iy88.project2.qa.generation.GenerationPayloadCodec;
import io.github.iy88.project2.qa.generation.GenerationPayloads;
import io.github.iy88.project2.qa.generation.GenerationStage;
import io.github.iy88.project2.qa.generation.GenerationState;
import io.github.iy88.project2.qa.generation.ModelStageHandler;
import io.github.iy88.project2.qa.generation.QaGenerationModelStageEntity;
import io.github.iy88.project2.qa.generation.QaGenerationTopology;
import io.github.iy88.project2.rabbitmq.OutboxRabbitTransport;
import io.github.iy88.project2.rabbitmq.RabbitPublisher;
import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.time.ZoneOffset;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.UUID;
import java.util.concurrent.BlockingQueue;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.LinkedBlockingQueue;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.function.BooleanSupplier;
import org.flywaydb.core.Flyway;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.condition.EnabledIfSystemProperty;
import org.postgresql.ds.PGSimpleDataSource;
import org.springframework.amqp.rabbit.connection.CachingConnectionFactory;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.orm.jpa.JpaTransactionManager;
import org.springframework.orm.jpa.SharedEntityManagerCreator;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.support.TransactionTemplate;

/**
 * Opt-in real PostgreSQL outbox/NOTIFY, RabbitMQ and QA model-stage chain. Delivery is driven by
 * committed notifications only; no recovery scan or scheduled poll is invoked by the test.
 */
@EnabledIfSystemProperty(named = "it.testRabbitPort", matches = "[0-9]+")
class GenerationEventChainIT {
    private static final Clock CLOCK = Clock.fixed(QaModelStageWorkerTest.fixtureNow(), ZoneOffset.UTC);

    @Test
    void threeStageGenerationCompletesThroughPostgresNotifyRabbitAndDuplicateReceiptsDoNotOutboxAgain()
            throws Exception {
        PGSimpleDataSource source = isolatedDataSource();
        Flyway.configure().dataSource(source).defaultSchema("public").load().migrate();
        int port = Integer.getInteger("it.testRabbitPort");
        QaGenerationTopology topology = new QaGenerationTopology(1);
        UUID epoch = UUID.randomUUID();
        QaModelStageWorkerTest fixture = new QaModelStageWorkerTest();
        fixture.setUp();
        JdbcTemplate jdbc = new JdbcTemplate(source);
        try (Connection topologyConnection = GenerationRabbitDeliveryIT.connection(port).newConnection();
                Channel channel = topologyConnection.createChannel();
                var factory = entityManagerFactory(source)) {
            GenerationRabbitDeliveryIT.declareTaskTopology(channel, topology);
            var manager = new JpaTransactionManager(factory);
            var entities = SharedEntityManagerCreator.createSharedEntityManager(factory);
            var store = new JpaOutboxStore(entities, new PostgresOutboxNotification(entities), manager);
            RuntimeStateStore runtime = mock(RuntimeStateStore.class);
            when(runtime.current()).thenReturn(Optional.of(new AsyncRuntimeState(
                    AsyncRuntimeState.GateState.OPEN, epoch, "qa-event-chain-it")));
            GenerationOutbox outbox = new GenerationOutbox(runtime, store, topology);
            SpringTransactionRunner transactions = new SpringTransactionRunner(manager);
            QaModelStageWorker worker = fixture.workerFor(outbox, transactions);
            ObservedOutboxStore observed = new ObservedOutboxStore(store, manager,
                    topology.ownedTaskRoutes().size() + topology.ownedEventRoutes().size());
            BlockingQueue<UUID> completionDeliveries = new LinkedBlockingQueue<>();
            CountDownLatch rerankGate = new CountDownLatch(1);
            ModelStageHandler handler = observe(worker, completionDeliveries, rerankGate);
            CachingConnectionFactory publishConnection = GenerationRabbitDeliveryIT.connectionFactory(port, true);
            CachingConnectionFactory consumeConnection = GenerationRabbitDeliveryIT.connectionFactory(port, false);
            GenerationMessaging messaging = new GenerationMessaging(runtime, topology, consumeConnection,
                    new GenerationMessaging.Limits(1, 1), null, handler);
            MessageEnvelopeCodec schedulerEnvelopes = new MessageEnvelopeCodec();
            OutboxPublisher schedulerPublisher = new OutboxPublisher(observed,
                    new OutboxRabbitTransport(new RabbitPublisher(publishConnection), Duration.ofSeconds(5)),
                    schedulerEnvelopes);
            List<OutboxRoute> schedulerRoutes = new ArrayList<>(topology.ownedTaskRoutes());
            schedulerRoutes.addAll(topology.ownedEventRoutes());
            OutboxPublishLauncher launcher = new OutboxPublishLauncher(observed, schedulerPublisher, runtime,
                    CLOCK, schedulerRoutes, 20);
            PostgresNotificationListener listener = new PostgresNotificationListener(source,
                    Map.of(PostgresNotificationChannels.OUTBOX, launcher::signalChanged),
                    launcher::signalChanged);
            try {
                messaging.startConsumer();
                listener.start();
                assertThat(listener.awaitReady(Duration.ofSeconds(5))).isTrue();
                launcher.start();
                assertThat(observed.awaitBootScan(Duration.ofSeconds(5))).isTrue();
                GenerationRabbitDeliveryIT.awaitConsumers(channel, topology);

                GenerationPayloads.ModelTask embeddingTask = new GenerationPayloads.ModelTask(
                        fixture.initialStage().taskId(), fixture.initialStage().itemId(),
                        fixture.initialStage().dispatchNo());
                transactions.inTransaction(() -> {
                    outbox.dispatchModelInTx(QaGenerationTopology.MODEL_QUERY_EMBEDDING, embeddingTask,
                            CLOCK.instant());
                    return null;
                });
                awaitDeliveries(completionDeliveries, 1, Duration.ofSeconds(15));
                assertThat(fixture.generation().stage()).isEqualTo(GenerationStage.RERANK);
                assertThat(fixture.generation().stageRevision()).isEqualTo(2);
                RabbitPublisher publisher = new RabbitPublisher(publishConnection);
                GenerationPayloadCodec payloads = new GenerationPayloadCodec();
                MessageEnvelopeCodec envelopes = new MessageEnvelopeCodec();
                publishCompletion(publisher, topology, epoch, fixture.generation().id(),
                        fixture.initialStage(), payloads, envelopes);
                awaitDeliveries(completionDeliveries, 1, Duration.ofSeconds(10));
                assertThat(outboxCount(jdbc, epoch)).isEqualTo(3L);
                assertThat(outboxCount(jdbc, epoch, QaGenerationTopology.MODEL_TASK_TYPE)).isEqualTo(2L);
                assertThat(outboxCount(jdbc, epoch, QaGenerationTopology.MODEL_COMPLETED_TYPE))
                        .isEqualTo(1L);

                rerankGate.countDown();
                awaitDeliveries(completionDeliveries, 2, Duration.ofSeconds(15));
                awaitCondition(() -> outboxCount(jdbc, epoch) == 6L && confirmedCount(jdbc, epoch) == 6L,
                        Duration.ofSeconds(10));
                assertThat(fixture.generation().state()).isEqualTo(GenerationState.COMPLETED);
                assertThat(fixture.generation().stage()).isEqualTo(GenerationStage.TERMINAL);
                assertThat(fixture.stages()).hasSize(3);
                verify(fixture.mutations(), times(1)).completeInTx(fixture.generation().id(),
                        fixture.answerId(), "COMPLETED", null, QaModelStageWorkerTest.fixtureNow());
                verify(fixture.stream(), times(1)).appendTerminalInTx(eq(fixture.sessionId()),
                        eq(fixture.answerId()), eq("COMPLETED"), isNull(),
                        eq(QaModelStageWorkerTest.fixtureNow()));

                verifyReplay(fixture, publisher, topology, epoch, completionDeliveries, jdbc);
            } finally {
                listener.close();
                launcher.close();
                messaging.close();
                publishConnection.destroy();
            }
        } finally {
            jdbc.update("DELETE FROM public.async_outbox WHERE recovery_epoch = ?", epoch);
        }
    }

    private static ModelStageHandler observe(QaModelStageWorker worker, BlockingQueue<UUID> completionDeliveries,
            CountDownLatch rerankGate) {
        return new ModelStageHandler() {
            @Override
            public void processModel(String route, GenerationPayloads.ModelTask task) {
                if (QaGenerationTopology.MODEL_RERANK.equals(route)) {
                    awaitGate(rerankGate);
                }
                worker.processModel(route, task);
            }
            @Override
            public void processCompleted(GenerationPayloads.ModelCompleted completed) {
                worker.processCompleted(completed);
                completionDeliveries.add(completed.taskId());
            }
        };
    }

    private static void verifyReplay(QaModelStageWorkerTest fixture, RabbitPublisher publisher,
            QaGenerationTopology topology, UUID epoch, BlockingQueue<UUID> completionDeliveries,
            JdbcTemplate jdbc) throws Exception {
        GenerationPayloadCodec payloads = new GenerationPayloadCodec();
        MessageEnvelopeCodec envelopes = new MessageEnvelopeCodec();
        for (QaGenerationModelStageEntity stage : fixture.stages()) {
            publishCompletion(publisher, topology, epoch, fixture.generation().id(), stage,
                    payloads, envelopes);
        }
        awaitDeliveries(completionDeliveries, 3, Duration.ofSeconds(10));
        assertThat(outboxCount(jdbc, epoch)).isEqualTo(6L);
        assertThat(confirmedCount(jdbc, epoch)).isEqualTo(6L);
        assertThat(outboxCount(jdbc, epoch, QaGenerationTopology.MODEL_TASK_TYPE)).isEqualTo(3L);
        assertThat(outboxCount(jdbc, epoch, QaGenerationTopology.MODEL_COMPLETED_TYPE))
                .isEqualTo(3L);
        verify(fixture.mutations(), times(1)).completeInTx(fixture.generation().id(),
                fixture.answerId(), "COMPLETED", null, QaModelStageWorkerTest.fixtureNow());
        verify(fixture.stream(), times(1)).appendTerminalInTx(eq(fixture.sessionId()),
                eq(fixture.answerId()), eq("COMPLETED"), isNull(),
                eq(QaModelStageWorkerTest.fixtureNow()));
        verify(fixture.streams(), times(1)).sources(any(), any());
        verify(fixture.streams(), times(1)).delta(any(), any());
        assertThat(fixture.generation().state()).isEqualTo(GenerationState.COMPLETED);
        assertThat(fixture.generation().stage()).isEqualTo(GenerationStage.TERMINAL);
    }

    private static void publishCompletion(RabbitPublisher publisher, QaGenerationTopology topology, UUID epoch,
            UUID generationId, QaGenerationModelStageEntity stage, GenerationPayloadCodec payloads,
            MessageEnvelopeCodec envelopes) throws InterruptedException {
        GenerationPayloads.ModelCompleted completed = new GenerationPayloads.ModelCompleted(
                stage.taskId(), generationId, "SUCCEEDED", stage.resultRef());
        MessageEnvelope envelope = new MessageEnvelope(UUID.randomUUID(), epoch, MessageKind.TASK,
                QaGenerationTopology.SCHEMA_VERSION, QaGenerationTopology.PRODUCER,
                QaGenerationTopology.MODEL_COMPLETED_TYPE, completed.businessRef(), 1,
                GenerationOutbox.completionId(completed.taskId()), QaGenerationTopology.TASK_EXCHANGE,
                topology.taskRoutingKey(QaGenerationTopology.MODEL_COMPLETED_QA, completed.businessRef()),
                1, payloads.encodeModelCompleted(completed), null, null);
        assertThat(publisher.publish(envelope.destination(), envelope.routingKey(), envelope.messageId(),
                envelopes.encode(envelope), Duration.ofSeconds(5)))
                .isEqualTo(RabbitPublisher.Outcome.CONFIRMED);
    }

    private static long outboxCount(JdbcTemplate jdbc, UUID epoch) {
        return jdbc.queryForObject(
                "SELECT count(*) FROM public.async_outbox WHERE recovery_epoch = ?",
                Long.class, epoch);
    }

    private static long outboxCount(JdbcTemplate jdbc, UUID epoch, String sourceType) {
        return jdbc.queryForObject("SELECT count(*) FROM public.async_outbox"
                + " WHERE recovery_epoch = ? AND source_type = ?", Long.class, epoch, sourceType);
    }

    private static long confirmedCount(JdbcTemplate jdbc, UUID epoch) {
        return jdbc.queryForObject("SELECT count(*) FROM public.async_outbox"
                + " WHERE recovery_epoch = ? AND publish_state = 'CONFIRMED'", Long.class, epoch);
    }

    private static void awaitDeliveries(BlockingQueue<UUID> deliveries, int expected, Duration timeout)
            throws InterruptedException {
        long deadline = System.nanoTime() + timeout.toNanos();
        for (int index = 0; index < expected; index++) {
            long remaining = deadline - System.nanoTime();
            if (remaining <= 0) {
                throw new AssertionError("missing completion delivery " + index);
            }
            assertThat(deliveries.poll(remaining, TimeUnit.NANOSECONDS))
                    .as("completion delivery " + index).isNotNull();
        }
    }

    private static void awaitCondition(BooleanSupplier condition, Duration timeout) throws InterruptedException {
        Instant deadline = Instant.now().plus(timeout);
        while (!condition.getAsBoolean()) {
            if (Instant.now().isAfter(deadline)) {
                throw new AssertionError("event chain did not reach the expected state");
            }
            Thread.sleep(25);
        }
    }

    private static void awaitGate(CountDownLatch gate) {
        try {
            if (!gate.await(15, TimeUnit.SECONDS)) {
                throw new IllegalStateException("timed out waiting for the rerank stage gate");
            }
        } catch (InterruptedException interrupted) {
            Thread.currentThread().interrupt();
            throw new IllegalStateException("interrupted while waiting for the rerank stage gate", interrupted);
        }
    }

    private static final class ObservedOutboxStore implements OutboxStore {
        private final OutboxStore delegate;
        private final TransactionTemplate reads;
        private final int routes;
        private final AtomicInteger emptyChecks = new AtomicInteger();
        private final CountDownLatch bootScanned = new CountDownLatch(1);

        ObservedOutboxStore(OutboxStore delegate, PlatformTransactionManager manager, int routes) {
            this.delegate = delegate;
            this.reads = new TransactionTemplate(manager);
            this.routes = routes;
        }

        @Override
        public UUID persist(MessageIntent intent) {
            return delegate.persist(intent);
        }

        @Override
        public List<OutboxRecord> due(UUID recoveryEpoch, int limit, Instant now) {
            return reads.execute(status -> delegate.due(recoveryEpoch, limit, now));
        }

        @Override
        public List<OutboxRecord> due(UUID recoveryEpoch, OutboxRoute route, int limit, Instant now) {
            return reads.execute(status -> delegate.due(recoveryEpoch, route, limit, now));
        }

        @Override
        public Optional<Instant> nextPendingAt(UUID recoveryEpoch, OutboxRoute route) {
            Optional<Instant> next = reads.execute(status -> delegate.nextPendingAt(recoveryEpoch, route));
            if (next != null && next.isEmpty() && emptyChecks.incrementAndGet() >= routes * 2) {
                bootScanned.countDown();
            }
            return next == null ? Optional.empty() : next;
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

        boolean awaitBootScan(Duration timeout) throws InterruptedException {
            return bootScanned.await(timeout.toMillis(), TimeUnit.MILLISECONDS);
        }
    }
}
