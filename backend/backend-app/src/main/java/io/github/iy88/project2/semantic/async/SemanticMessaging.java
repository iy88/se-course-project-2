package io.github.iy88.project2.semantic.async;

import io.github.iy88.project2.contracts.semantic.SemanticTopology;
import io.github.iy88.project2.core.async.consumer.DeliveryDisposition;
import io.github.iy88.project2.core.async.message.MessageEnvelope;
import io.github.iy88.project2.core.async.message.MessageEnvelopeCodec;
import io.github.iy88.project2.core.async.message.MessageKind;
import io.github.iy88.project2.core.async.runtime.GuardedWork;
import io.github.iy88.project2.core.async.runtime.RecoveryRequested;
import io.github.iy88.project2.rabbitmq.QueueSubscriptionSource;
import io.github.iy88.project2.rabbitmq.RabbitPushConsumer;
import io.github.iy88.project2.rabbitmq.RabbitPushConsumer.DeliveryControl;
import io.github.iy88.project2.rabbitmq.ReceivedMessage;

import java.time.Duration;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.concurrent.Semaphore;
import org.springframework.amqp.rabbit.connection.CachingConnectionFactory;
import org.springframework.amqp.rabbit.listener.SimpleMessageListenerContainer;
import org.springframework.boot.context.event.ApplicationReadyEvent;
import org.springframework.context.event.EventListener;

final class SemanticMessaging implements QueueSubscriptionSource, AutoCloseable {
    private final CachingConnectionFactory connection;
    private final RabbitPushConsumer consumer;
    private final SemanticWorker worker;
    private final SemanticEvents events;
    private final Semaphore computeSlots;
    private final GuardedWork execution;
    private final List<SimpleMessageListenerContainer> containers = new ArrayList<>();
    private final MessageEnvelopeCodec codec = new MessageEnvelopeCodec();

    SemanticMessaging(CachingConnectionFactory connection, int concurrency, Duration attemptTimeout,
            SemanticWorker worker, SemanticEvents events) {
        this.connection = connection;
        this.consumer = new RabbitPushConsumer(connection);
        this.computeSlots = new Semaphore(concurrency, true);
        this.execution = new GuardedWork(concurrency * 2, attemptTimeout);
        this.worker = worker;
        this.events = events;
    }

    @EventListener(ApplicationReadyEvent.class)
    public synchronized void start() {
        if (!containers.isEmpty()) {
            return;
        }
        events.bootstrap();
        try {
            containers.add(consumer.start(SemanticTopology.EVENT_QUEUE, 1, 1, this::event));
            for (int shard = 0; shard < SemanticTopology.SHARDS; shard++) {
                final int queueShard = shard;
                containers.add(consumer.startControlled(SemanticTopology.taskQueue(shard), 1,
                        (message, control) -> task(message, control, queueShard)));
            }
        } catch (RuntimeException failure) {
            close();
            throw failure;
        }
    }

    @EventListener(RecoveryRequested.class)
    public void recoveryRequested(RecoveryRequested event) {
        events.recover(event.recoveryEpoch());
    }

    private DeliveryDisposition event(ReceivedMessage message) {
        MessageEnvelope envelope = decode(message);
        return envelope == null ? DeliveryDisposition.STALE : events.consume(envelope);
    }

    private DeliveryDisposition task(ReceivedMessage message, DeliveryControl control, int shard) {
        MessageEnvelope envelope = decode(message);
        if (envelope == null || !isTaskOnShard(envelope, shard)) {
            return DeliveryDisposition.STALE;
        }
        try {
            computeSlots.acquire();
        } catch (InterruptedException interrupted) {
            Thread.currentThread().interrupt();
            return DeliveryDisposition.DEFERRED;
        }
        try {
            if (!control.isOpen()) {
                return DeliveryDisposition.DEFERRED;
            }
            // Abandoned operations release the listener slot but still occupy their execution slot.
            return switch (execution.run(() -> worker.execute(envelope, message.redelivered(), control))) {
                case ACK -> DeliveryDisposition.PROCESSED;
                case DEFER -> DeliveryDisposition.DEFERRED;
                case CLOSE -> {
                    control.closeChannel();
                    yield DeliveryDisposition.DEFERRED;
                }
            };
        } finally {
            computeSlots.release();
        }
    }

    private static boolean isTaskOnShard(MessageEnvelope envelope, int shard) {
        return envelope.kind() == MessageKind.TASK && SemanticTopology.TASK_EXCHANGE.equals(envelope.destination())
                && "semantic".equals(envelope.producer()) && "1".equals(envelope.schemaVersion())
                && envelope.sourceVersion() == 1 && SemanticTopology.TASKS.stream()
                        .anyMatch(route -> SemanticTopology.taskKey(route, shard).equals(envelope.routingKey()));
    }

    private MessageEnvelope decode(ReceivedMessage message) {
        try {
            MessageEnvelope envelope = codec.decode(message.body());
            return message.messageId().equals(envelope.messageId()) ? envelope : null;
        } catch (IllegalArgumentException invalid) {
            return null;
        }
    }

    @Override
    public Map<String, Boolean> queueSubscriptions() {
        var status = new LinkedHashMap<String, Boolean>();
        status.put(SemanticTopology.EVENT_QUEUE, false);
        for (int shard = 0; shard < SemanticTopology.SHARDS; shard++) {
            status.put(SemanticTopology.taskQueue(shard), false);
        }
        status.putAll(consumer.queueSubscriptions());
        return Map.copyOf(status);
    }

    @Override
    public synchronized void close() {
        try {
            containers.forEach(SimpleMessageListenerContainer::destroy);
        } finally {
            containers.clear();
            connection.destroy();
        }
    }
}
