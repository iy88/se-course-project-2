package io.github.iy88.project2.qa.messaging;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.verifyNoMoreInteractions;
import static org.mockito.Mockito.when;

import com.rabbitmq.client.Channel;
import com.rabbitmq.client.Connection;
import io.github.iy88.project2.core.async.consumer.DeliveryDisposition;
import io.github.iy88.project2.core.async.message.MessageEnvelope;
import io.github.iy88.project2.core.async.message.MessageEnvelopeCodec;
import io.github.iy88.project2.core.async.message.MessageIntent;
import io.github.iy88.project2.core.async.outbox.OutboxStore;
import io.github.iy88.project2.core.async.runtime.AsyncRuntimeState;
import io.github.iy88.project2.core.async.runtime.RuntimeStateStore;
import io.github.iy88.project2.qa.QaGenerationOptions;
import io.github.iy88.project2.qa.bridge.QaTitleWorker;
import io.github.iy88.project2.qa.generation.GenerationOutbox;
import io.github.iy88.project2.qa.generation.GenerationPayloads;
import io.github.iy88.project2.qa.generation.ModelStageHandler;
import io.github.iy88.project2.qa.generation.QaGenerationTopology;
import io.github.iy88.project2.rabbitmq.RabbitPublisher;
import java.io.IOException;
import java.nio.file.Path;
import java.time.Duration;
import java.time.Instant;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.UUID;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.LinkedBlockingQueue;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicInteger;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.condition.EnabledIfSystemProperty;
import org.junit.jupiter.api.parallel.ResourceLock;
import org.springframework.amqp.rabbit.connection.CachingConnectionFactory;

/**
 * Real delivery with dedicated loopback test queues and separate admin, publishing and consuming identities.
 */
@ResourceLock("qa-generation-rabbit-queues")
@EnabledIfSystemProperty(named = "it.envFile", matches = ".+")
class GenerationRabbitDeliveryIT {
    private static final Instant NOW = Instant.parse("2026-12-08T00:00:00Z");
    private static final QaGenerationOptions.Frozen FROZEN = QaGenerationOptions.resolve(
            QaGenerationOptions.Request.defaults(), QaGenerationOptions.Policy.dashScopeVerified()).frozen();

    @Test
    void publishesAndConsumesModelTasksTitleTasksAndDuplicateCompletionReceipts() throws Exception {
        var rabbit = QaRabbitSettings.load(Path.of(System.getProperty("it.envFile")));
        QaGenerationTopology topology = new QaGenerationTopology(1);
        try (Connection topologyConnection = rabbit.adminConnection();
                Channel channel = topologyConnection.createChannel()) {
            declareTaskTopology(channel, topology);
            UUID epoch = UUID.randomUUID();
            RuntimeStateStore runtime = openRuntime(epoch);
            List<MessageIntent> intents = new ArrayList<>();
            OutboxStore outboxStore = recordingOutbox(intents);
            GenerationOutbox outbox = new GenerationOutbox(runtime, outboxStore, topology);
            LinkedBlockingQueue<ModelDelivery> modelDeliveries = new LinkedBlockingQueue<>();
            LinkedBlockingQueue<GenerationPayloads.ModelCompleted> completions = new LinkedBlockingQueue<>();
            LinkedBlockingQueue<UUID> titleEpochs = new LinkedBlockingQueue<>();
            UUID titleTaskId = UUID.randomUUID();
            QaTitleWorker titleWorker = mock(QaTitleWorker.class);
            when(titleWorker.process(eq(titleTaskId), eq(2), any(UUID.class))).thenAnswer(invocation -> {
                titleEpochs.add(invocation.getArgument(2, UUID.class));
                return DeliveryDisposition.PROCESSED;
            });
            Map<UUID, AtomicInteger> attempts = new ConcurrentHashMap<>();
            UUID flakyTaskId = UUID.randomUUID();
            var handler = recordingHandler(attempts, flakyTaskId, modelDeliveries, completions);
            CachingConnectionFactory publishConnection = rabbit.publisherConnection();
            CachingConnectionFactory consumeConnection = rabbit.consumerConnection();
            GenerationMessaging messaging = new GenerationMessaging(runtime, topology, consumeConnection,
                    new GenerationMessaging.Limits(1, 1, 2), null, handler, titleWorker);
            try {
                messaging.startConsumer();
                awaitConsumers(channel, topology);
                assertThat(channel.consumerCount(topology.taskQueue(QaGenerationTopology.QA_TITLE, 0))).isOne();
                assertThat(channel.consumerCount(topology.taskQueue(QaGenerationTopology.MODEL_GENERATE, 0)))
                        .isEqualTo(2);
                assertThat(channel.consumerCount(topology.taskQueue(QaGenerationTopology.MODEL_RERANK, 0))).isOne();

                List<GenerationPayloads.ModelTask> tasks = new ArrayList<>();
                for (String route : QaGenerationTopology.MODEL_TASK_ROUTES) {
                    GenerationPayloads.ModelTask task = new GenerationPayloads.ModelTask(
                            UUID.randomUUID(), UUID.randomUUID(), 1, FROZEN);
                    tasks.add(task);
                    outbox.dispatchModelInTx(route, task, NOW);
                }
                GenerationPayloads.ModelTask retryTask = new GenerationPayloads.ModelTask(
                        flakyTaskId, UUID.randomUUID(), 1, FROZEN);
                tasks.add(retryTask);
                outbox.dispatchModelInTx(QaGenerationTopology.MODEL_RERANK, retryTask, NOW);
                new GenerationOutbox(openRuntime(UUID.randomUUID()), outboxStore, topology)
                        .dispatchTitleInTx(titleTaskId, 2, NOW);
                outbox.dispatchTitleInTx(titleTaskId, 2, NOW);

                UUID businessRef = UUID.randomUUID();
                UUID completedTaskId = UUID.randomUUID();
                GenerationPayloads.ModelCompleted completed = new GenerationPayloads.ModelCompleted(
                        completedTaskId, businessRef, "SUCCEEDED", "result-1");
                outbox.completeModelInTx(completed, NOW);
                outbox.completeModelInTx(completed, NOW);

                RabbitPublisher publisher = new RabbitPublisher(publishConnection);
                MessageEnvelopeCodec envelopeCodec = new MessageEnvelopeCodec();
                for (MessageIntent intent : intents) {
                    MessageEnvelope envelope = intent.envelope();
                    assertThat(publisher.publish(envelope.destination(), envelope.routingKey(),
                            envelope.messageId(), envelopeCodec.encode(envelope), Duration.ofSeconds(5)))
                            .isEqualTo(RabbitPublisher.Outcome.CONFIRMED);
                }

                List<ModelDelivery> received = new ArrayList<>();
                for (int index = 0; index < tasks.size(); index++) {
                    ModelDelivery delivery = modelDeliveries.poll(10, TimeUnit.SECONDS);
                    assertThat(delivery).as("model delivery " + index).isNotNull();
                    received.add(delivery);
                }
                assertThat(received).extracting(ModelDelivery::route).containsExactlyInAnyOrder(
                        QaGenerationTopology.MODEL_QUERY_EMBEDDING,
                        QaGenerationTopology.MODEL_RERANK,
                        QaGenerationTopology.MODEL_GENERATE,
                        QaGenerationTopology.MODEL_RERANK);
                assertThat(received).extracting(ModelDelivery::task).containsExactlyInAnyOrderElementsOf(tasks);
                assertThat(attempts.get(flakyTaskId).get()).isEqualTo(2);
                assertThat(titleEpochs.poll(10, TimeUnit.SECONDS)).isEqualTo(epoch);
                verify(titleWorker).process(titleTaskId, 2, epoch);
                verifyNoMoreInteractions(titleWorker);
                assertThat(completions.poll(10, TimeUnit.SECONDS)).isEqualTo(completed);
                assertThat(completions.poll(10, TimeUnit.SECONDS)).isEqualTo(completed);
            } finally {
                messaging.close();
                consumeConnection.destroy();
                publishConnection.destroy();
                for (var binding : topology.taskBindings()) {
                    channel.queueDelete(binding.queue());
                }
            }
        }
    }

    private static ModelStageHandler recordingHandler(Map<UUID, AtomicInteger> attempts, UUID flakyTaskId,
            LinkedBlockingQueue<ModelDelivery> modelDeliveries,
            LinkedBlockingQueue<GenerationPayloads.ModelCompleted> completions) {
        return new ModelStageHandler() {
            @Override
            public void processModel(String route, GenerationPayloads.ModelTask task) {
                int attempt = attempts.computeIfAbsent(task.taskId(),
                        ignored -> new AtomicInteger()).incrementAndGet();
                if (task.taskId().equals(flakyTaskId) && attempt == 1) {
                    throw new IllegalStateException("synthetic transient failure");
                }
                modelDeliveries.add(new ModelDelivery(route, task));
            }

            @Override
            public void processCompleted(GenerationPayloads.ModelCompleted completed) {
                completions.add(completed);
            }
        };
    }

    private static RuntimeStateStore openRuntime(UUID epoch) {
        RuntimeStateStore runtime = mock(RuntimeStateStore.class);
        when(runtime.current()).thenReturn(Optional.of(
                new AsyncRuntimeState(AsyncRuntimeState.GateState.OPEN, epoch, "qa-rabbit-it")));
        return runtime;
    }

    private static OutboxStore recordingOutbox(List<MessageIntent> intents) {
        OutboxStore store = mock(OutboxStore.class);
        when(store.persist(any(MessageIntent.class))).thenAnswer(invocation -> {
            intents.add(invocation.getArgument(0));
            return UUID.randomUUID();
        });
        return store;
    }

    static void declareTaskTopology(Channel channel, QaGenerationTopology topology) throws IOException {
        channel.exchangeDeclare(QaGenerationTopology.TASK_EXCHANGE, "direct", true);
        for (QaGenerationTopology.Binding binding : topology.taskBindings()) {
            channel.queueDeclare(binding.queue(), true, false, false, null);
            channel.queueBind(binding.queue(), binding.exchange(), binding.routingKey());
        }
    }

    static void awaitConsumers(Channel channel, QaGenerationTopology topology) throws Exception {
        List<String> queues = new ArrayList<>(QaGenerationTopology.MODEL_TASK_ROUTES);
        queues.add(QaGenerationTopology.MODEL_COMPLETED_QA);
        queues.add(QaGenerationTopology.QA_TITLE);
        Instant deadline = Instant.now().plusSeconds(15);
        while (Instant.now().isBefore(deadline)) {
            boolean ready = true;
            for (String route : queues) {
                try {
                    int expected = QaGenerationTopology.MODEL_GENERATE.equals(route) ? 2 : 1;
                    if (channel.queueDeclarePassive(topology.taskQueue(route, 0)).getConsumerCount() < expected) {
                        ready = false;
                        break;
                    }
                } catch (IOException missing) {
                    ready = false;
                    break;
                }
            }
            if (ready) {
                return;
            }
            Thread.sleep(50);
        }
        throw new AssertionError("QA model consumers did not start");
    }

    private record ModelDelivery(String route, GenerationPayloads.ModelTask task) {
    }
}
