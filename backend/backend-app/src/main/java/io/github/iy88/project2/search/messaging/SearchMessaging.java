package io.github.iy88.project2.search.messaging;

import io.github.iy88.project2.contracts.course.IndexMessageCodec;
import io.github.iy88.project2.contracts.course.PublicationPort;
import io.github.iy88.project2.core.async.consumer.DeliveryDisposition;
import io.github.iy88.project2.core.async.message.MessageEnvelope;
import io.github.iy88.project2.core.async.message.MessageEnvelopeCodec;
import io.github.iy88.project2.core.async.runtime.AsyncRuntimeState;
import io.github.iy88.project2.core.async.runtime.RuntimeStateStore;
import io.github.iy88.project2.rabbitmq.RabbitPushConsumer;
import io.github.iy88.project2.rabbitmq.ReceivedMessage;
import io.github.iy88.project2.rabbitmq.QueueSubscriptionSource;
import org.springframework.boot.context.event.ApplicationReadyEvent;
import org.springframework.context.event.EventListener;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.amqp.rabbit.connection.CachingConnectionFactory;
import org.springframework.amqp.rabbit.listener.SimpleMessageListenerContainer;

/**
 * Task envelope consumer for course and material index intents and exact-scope cleanup.
 * The payload is decoded by the shared {@link IndexMessageCodec}; this consumer owns delivery
 * guards, registration, retirement, and retry rather than payload parsing.
 */
public final class SearchMessaging implements QueueSubscriptionSource, AutoCloseable {
    public static final String COURSE_QUEUE = "project2.task.course.search";
    public static final String MATERIAL_QUEUE = "project2.task.qa.index.write";
    public static final String CLEANUP_QUEUE = "project2.task.qa.index.cleanup";
    static final String EXCHANGE = IndexMessageCodec.DESTINATION;
    private static final Logger LOG = LoggerFactory.getLogger(SearchMessaging.class);
    private final PublicationPort publications;
    private final RuntimeStateStore runtime;
    private final MessageEnvelopeCodec codec = new MessageEnvelopeCodec();
    private final IndexMessageCodec indexCodec = new IndexMessageCodec();
    private final RabbitPushConsumer consumer;
    private final Runnable wake;
    private final List<SimpleMessageListenerContainer> containers = new java.util.ArrayList<>(3);
    private final CachingConnectionFactory connection;
    private final int concurrency;
    private final int prefetch;

    public SearchMessaging(PublicationPort publications, RuntimeStateStore runtime,
            CachingConnectionFactory connection, Runnable wake) {
        this(publications, runtime, connection, wake, 1, 8);
    }

    SearchMessaging(PublicationPort publications, RuntimeStateStore runtime,
            CachingConnectionFactory connection, Runnable wake, int concurrency, int prefetch) {
        this.connection = connection;
        this.concurrency = concurrency;
        this.prefetch = prefetch;
        this.publications = publications;
        this.runtime = runtime;
        this.wake = Objects.requireNonNull(wake);
        consumer = new RabbitPushConsumer(connection);
    }

    @EventListener(ApplicationReadyEvent.class)
    public synchronized void start() {
        if (!containers.isEmpty()) {
            return;
        }
        containers.add(consumer.start(COURSE_QUEUE, concurrency, prefetch, this::process));
        containers.add(consumer.start(MATERIAL_QUEUE, concurrency, prefetch, this::process));
        containers.add(consumer.start(CLEANUP_QUEUE, concurrency, prefetch, this::process));
    }

    DeliveryDisposition process(ReceivedMessage received) {
        Settlement settlement = settle(received);
        if (settlement.problem() != null) {
            // A malformed delivery is acknowledged because a redelivery cannot repair it. The queue
            // then counts it as consumed, so this warning is what tells that nothing was registered.
            LOG.warn("Index delivery {} is malformed and is acknowledged without registering: {}",
                    received.messageId(), settlement.problem());
        }
        return settlement.disposition();
    }

    /** How a delivery was settled; `problem` is set only when the delivery was malformed. */
    record Settlement(DeliveryDisposition disposition, String problem) {
        static final Settlement PROCESSED = new Settlement(DeliveryDisposition.PROCESSED, null);
        static final Settlement EXPIRED = new Settlement(DeliveryDisposition.STALE, null);
        static final Settlement DEFERRED = new Settlement(DeliveryDisposition.DEFERRED, null);

        static Settlement malformed(String problem) {
            return new Settlement(DeliveryDisposition.STALE, problem);
        }
    }

    Settlement settle(ReceivedMessage received) {
        MessageEnvelope envelope;
        try {
            envelope = codec.decode(received.body());
        } catch (IllegalArgumentException invalid) {
            return Settlement.malformed("the task envelope cannot be decoded");
        }
        if (!envelope.messageId().equals(received.messageId())) {
            return Settlement.malformed("the envelope messageId differs from the delivery");
        }
        if (!isIndexEnvelope(envelope)) {
            return Settlement.malformed("route " + envelope.routingKey() + " to " + envelope.destination()
                    + " is not an index route");
        }
        var state = runtime.current();
        if (state.isEmpty()) {
            return Settlement.DEFERRED;
        }
        // Every runtime recovery leaves deliveries of the earlier recovery epoch behind.
        if (!state.get().recoveryEpoch().equals(envelope.recoveryEpoch())) {
            return Settlement.EXPIRED;
        }
        if (state.get().gateState() != AsyncRuntimeState.GateState.OPEN) {
            return Settlement.DEFERRED;
        }
        try {
            if (IndexMessageCodec.CLEANUP_ROUTING_KEY.equals(envelope.routingKey())) {
                publications.retire(indexCodec.decodeRetiredScope(envelope));
            } else {
                publications.register(indexCodec.decodeIntent(envelope));
            }
            wakeAfterCommit();
            return Settlement.PROCESSED;
        } catch (IllegalArgumentException invalid) {
            return Settlement.malformed(
                    Objects.requireNonNullElse(invalid.getMessage(), "Index payload is invalid"));
        } catch (RuntimeException failure) {
            LOG.warn("Index intent delivery will retry ({})", failure.getClass().getSimpleName());
            return Settlement.DEFERRED;
        }
    }

    private void wakeAfterCommit() {
        try {
            // The publication transaction has already committed; waking only signals the worker
            // scheduler so this consumer thread never waits for Embedding or Elasticsearch.
            wake.run();
        } catch (RuntimeException failure) {
            LOG.warn("Index worker wake failed ({})", failure.getClass().getSimpleName());
        }
    }

    private static boolean isIndexEnvelope(MessageEnvelope envelope) {
        if (!EXCHANGE.equals(envelope.destination())) {
            return false;
        }
        return IndexMessageCodec.COURSE_ROUTING_KEY.equals(envelope.routingKey())
                || IndexMessageCodec.MATERIAL_ROUTING_KEY.equals(envelope.routingKey())
                || IndexMessageCodec.CLEANUP_ROUTING_KEY.equals(envelope.routingKey());
    }

    @Override
    public Map<String, Boolean> queueSubscriptions() {
        return consumer.queueSubscriptions();
    }

    @Override
    public synchronized void close() {
        for (SimpleMessageListenerContainer container : containers) {
            container.stop();
            container.destroy();
        }
        containers.clear();
        connection.destroy();
    }
}
