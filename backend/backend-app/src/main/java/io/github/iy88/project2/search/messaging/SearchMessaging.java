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
import java.util.Objects;
import java.util.UUID;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.amqp.rabbit.connection.CachingConnectionFactory;
import org.springframework.amqp.rabbit.listener.SimpleMessageListenerContainer;
import tools.jackson.core.JacksonException;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.json.JsonMapper;

/**
 * Existing task envelope consumer for course and material index intents and exact-scope cleanup.
 * The payload of an index envelope is one JSON object whose fields are kind, subjectId, candidateId,
 * publicationEpoch and inputDigest; a material index intent adds sourceRevision and
 * fileSetFingerprint, and a cleanup adds scope.
 */
public final class SearchMessaging implements AutoCloseable {
    public static final String COURSE_QUEUE = "project2.task.course.search";
    public static final String MATERIAL_QUEUE = "project2.task.qa.index.write";
    public static final String CLEANUP_QUEUE = "project2.task.qa.index.cleanup";
    static final String EXCHANGE = "project2.task";
    static final String COURSE_ROUTING = "course.search";
    static final String MATERIAL_ROUTING = "qa.index.write";
    static final String CLEANUP_ROUTING = "qa.index.cleanup";
    private static final Logger LOG = LoggerFactory.getLogger(SearchMessaging.class);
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
        JsonNode payload;
        try {
            payload = JSON.readTree(envelope.payloadRef());
        } catch (JacksonException invalid) {
            return Settlement.malformed("the payload is not JSON");
        }
        if (!payload.isObject()) {
            return Settlement.malformed("the payload is not a JSON object");
        }
        try {
            if (CLEANUP_ROUTING.equals(envelope.routingKey())) {
                publications.retire(retired(payload));
            } else {
                publications.register(intent(envelope.routingKey(), payload));
            }
            return Settlement.PROCESSED;
        } catch (IllegalArgumentException invalid) {
            return Settlement.malformed(
                    Objects.requireNonNullElse(invalid.getMessage(), "Index payload is invalid"));
        } catch (RuntimeException failure) {
            LOG.warn("Index intent delivery will retry ({})", failure.getClass().getSimpleName());
            return Settlement.DEFERRED;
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
        PublicationPort.Kind kind = kind(payload);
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
                ? uuid(payload, "expectedPublishedContentId") : null;
        return new PublicationPort.Intent(candidate, expected, sourceRevision, fingerprint);
    }

    private static PublicationPort.RetiredScope retired(JsonNode payload) {
        var candidate = new PublicationPort.Candidate(kind(payload), uuid(payload, "subjectId"),
                uuid(payload, "candidateId"),
                number(payload, "publicationEpoch"), text(payload, "inputDigest"));
        return new PublicationPort.RetiredScope(candidate, text(payload, "scope"));
    }

    private static String text(JsonNode payload, String field) {
        JsonNode value = payload.path(field);
        if (!value.isString() || value.asText().isBlank()) {
            throw new IllegalArgumentException("Index payload field " + field + " is missing or not text");
        }
        return value.asText();
    }

    private static UUID uuid(JsonNode payload, String field) {
        String value = text(payload, field);
        try {
            return UUID.fromString(value);
        } catch (IllegalArgumentException invalid) {
            // The rejected value is payload data and stays out of the log.
            throw new IllegalArgumentException("Index payload field " + field + " is not a UUID");
        }
    }

    private static PublicationPort.Kind kind(JsonNode payload) {
        String value = text(payload, "kind");
        try {
            return PublicationPort.Kind.valueOf(value);
        } catch (IllegalArgumentException invalid) {
            throw new IllegalArgumentException("Index payload field kind is unknown");
        }
    }

    private static long number(JsonNode payload, String field) {
        JsonNode value = payload.path(field);
        if (!value.isIntegralNumber() || !value.canConvertToLong() || value.asLong() < 0) {
            throw new IllegalArgumentException("Index payload number " + field + " is invalid");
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
