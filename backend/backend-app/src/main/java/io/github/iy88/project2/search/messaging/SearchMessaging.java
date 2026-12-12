package io.github.iy88.project2.search.messaging;

import io.github.iy88.project2.contracts.course.PublicationPort;
import io.github.iy88.project2.core.async.consumer.DeliveryDisposition;
import io.github.iy88.project2.core.async.message.MessageEnvelope;
import io.github.iy88.project2.core.async.message.MessageEnvelopeCodec;
import io.github.iy88.project2.core.async.runtime.AsyncRuntimeState;
import io.github.iy88.project2.core.async.runtime.RuntimeStateStore;
import io.github.iy88.project2.rabbitmq.RabbitPushConsumer;
import io.github.iy88.project2.rabbitmq.ReceivedMessage;
import jakarta.annotation.PostConstruct;
import java.util.List;
import java.util.UUID;
import org.slf4j.LoggerFactory;
import org.springframework.amqp.rabbit.connection.CachingConnectionFactory;
import org.springframework.amqp.rabbit.listener.SimpleMessageListenerContainer;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.json.JsonMapper;

/** Existing task envelope consumer for course and material index intents and exact-scope cleanup. */
public final class SearchMessaging implements AutoCloseable {
    public static final String COURSE_QUEUE = "project2.task.course.search";
    public static final String MATERIAL_QUEUE = "project2.task.qa.index.write";
    public static final String CLEANUP_QUEUE = "project2.task.qa.index.cleanup";
    static final String EXCHANGE = "project2.task";
    static final String COURSE_ROUTING = "course.search";
    static final String MATERIAL_ROUTING = "qa.index.write";
    static final String CLEANUP_ROUTING = "qa.index.cleanup";
    private static final JsonMapper JSON = JsonMapper.builder().build();
    private final PublicationPort publications;
    private final RuntimeStateStore runtime;
    private final MessageEnvelopeCodec codec = new MessageEnvelopeCodec();
    private final RabbitPushConsumer consumer;
    private final List<SimpleMessageListenerContainer> containers = new java.util.ArrayList<>(3);
    private boolean started;

    public SearchMessaging(PublicationPort publications, RuntimeStateStore runtime,
            CachingConnectionFactory connection) {
        this.publications = publications;
        this.runtime = runtime;
        consumer = new RabbitPushConsumer(connection);
    }

    @PostConstruct
    public synchronized void start() {
        if (started) {
            return;
        }
        started = true;
        // A missing queue must not stall application startup; the consumer keeps its bounded
        // broker retry while HTTP and indexing remain available.
        Thread.ofVirtual().name("search-index-consumers").start(this::startConsumers);
    }

    private synchronized void startConsumers() {
        if (!containers.isEmpty()) {
            return;
        }
        containers.add(consumer.start(COURSE_QUEUE, 1, 8, this::process));
        containers.add(consumer.start(MATERIAL_QUEUE, 1, 8, this::process));
        containers.add(consumer.start(CLEANUP_QUEUE, 1, 8, this::process));
    }

    DeliveryDisposition process(ReceivedMessage received) {
        MessageEnvelope envelope;
        try {
            envelope = codec.decode(received.body());
        } catch (IllegalArgumentException invalid) {
            return DeliveryDisposition.STALE;
        }
        if (!envelope.messageId().equals(received.messageId()) || !isIndexEnvelope(envelope)) {
            return DeliveryDisposition.STALE;
        }
        var state = runtime.current();
        if (state.isEmpty()) {
            return DeliveryDisposition.DEFERRED;
        }
        if (!state.get().recoveryEpoch().equals(envelope.recoveryEpoch())) {
            return DeliveryDisposition.STALE;
        }
        if (state.get().gateState() != AsyncRuntimeState.GateState.OPEN) {
            return DeliveryDisposition.DEFERRED;
        }
        try {
            JsonNode payload = JSON.readTree(envelope.payloadRef());
            if (CLEANUP_ROUTING.equals(envelope.routingKey())) {
                publications.retire(retired(payload));
            } else {
                publications.register(intent(envelope.routingKey(), payload));
            }
            return DeliveryDisposition.PROCESSED;
        } catch (IllegalArgumentException invalid) {
            LoggerFactory.getLogger(SearchMessaging.class).warn("Index delivery is not valid ({})",
                    invalid.getClass().getSimpleName());
            return DeliveryDisposition.STALE;
        } catch (RuntimeException failure) {
            LoggerFactory.getLogger(SearchMessaging.class).warn("Index intent delivery will retry ({})",
                    failure.getClass().getSimpleName());
            return DeliveryDisposition.DEFERRED;
        }
    }

    private static boolean isIndexEnvelope(MessageEnvelope envelope) {
        if (!EXCHANGE.equals(envelope.destination())) {
            return false;
        }
        return COURSE_ROUTING.equals(envelope.routingKey()) || MATERIAL_ROUTING.equals(envelope.routingKey())
                || CLEANUP_ROUTING.equals(envelope.routingKey());
    }

    private static PublicationPort.Intent intent(String routingKey, JsonNode payload) {
        PublicationPort.Kind kind = PublicationPort.Kind.valueOf(text(payload, "kind"));
        if (routingKey.equals(COURSE_ROUTING) && kind != PublicationPort.Kind.COURSE
                || routingKey.equals(MATERIAL_ROUTING) && kind != PublicationPort.Kind.MATERIAL) {
            throw new IllegalArgumentException("Index route and candidate kind differ");
        }
        var candidate = new PublicationPort.Candidate(kind, uuid(payload, "subjectId"),
                uuid(payload, "candidateId"), number(payload, "publicationEpoch"),
                text(payload, "inputDigest"));
        Long sourceRevision = payload.hasNonNull("sourceRevision") ? number(payload, "sourceRevision") : null;
        String fingerprint = payload.hasNonNull("fileSetFingerprint")
                ? text(payload, "fileSetFingerprint") : null;
        if (kind == PublicationPort.Kind.MATERIAL && (sourceRevision == null || fingerprint == null)) {
            throw new IllegalArgumentException("Material index intent lacks source identity");
        }
        UUID expected = payload.hasNonNull("expectedPublishedContentId")
                ? UUID.fromString(text(payload, "expectedPublishedContentId")) : null;
        return new PublicationPort.Intent(candidate, expected, sourceRevision, fingerprint);
    }

    private static PublicationPort.RetiredScope retired(JsonNode payload) {
        var candidate = new PublicationPort.Candidate(PublicationPort.Kind.valueOf(text(payload, "kind")),
                uuid(payload, "subjectId"), uuid(payload, "candidateId"),
                number(payload, "publicationEpoch"), text(payload, "inputDigest"));
        return new PublicationPort.RetiredScope(candidate, text(payload, "scope"));
    }

    private static String text(JsonNode payload, String field) {
        JsonNode value = payload.path(field);
        if (!value.isString() || value.asText().isBlank()) {
            throw new IllegalArgumentException("Index payload field is missing");
        }
        return value.asText();
    }

    private static UUID uuid(JsonNode payload, String field) {
        return UUID.fromString(text(payload, field));
    }

    private static long number(JsonNode payload, String field) {
        JsonNode value = payload.path(field);
        if (!value.isIntegralNumber() || value.asLong() < 0) {
            throw new IllegalArgumentException("Index payload number is invalid");
        }
        return value.asLong();
    }

    @Override
    public synchronized void close() {
        for (SimpleMessageListenerContainer container : containers) {
            container.stop();
            container.destroy();
        }
        containers.clear();
    }
}
