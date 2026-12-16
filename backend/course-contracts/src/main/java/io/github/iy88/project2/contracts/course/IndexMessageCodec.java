package io.github.iy88.project2.contracts.course;

import io.github.iy88.project2.core.async.message.MessageEnvelope;
import io.github.iy88.project2.core.async.message.MessageKind;
import java.util.List;
import java.util.Set;
import java.util.UUID;
import tools.jackson.core.JacksonException;
import tools.jackson.core.StreamReadFeature;
import tools.jackson.databind.DeserializationFeature;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.json.JsonMapper;
import tools.jackson.databind.node.ObjectNode;

/**
 * Single codec for the three index task payloads and their existing task envelope.
 * The payload stays a flat JSON object in {@link MessageEnvelope#payloadRef()}; this codec does not
 * introduce a second envelope format.
 */
public final class IndexMessageCodec {
    public static final String DESTINATION = "project2.task";
    public static final String COURSE_ROUTING_KEY = "course.search";
    public static final String MATERIAL_ROUTING_KEY = "qa.index.write";
    public static final String CLEANUP_ROUTING_KEY = "qa.index.cleanup";
    public static final String SCHEMA_VERSION = "1";

    private static final String KIND = "kind";
    private static final String SUBJECT_ID = "subjectId";
    private static final String CANDIDATE_ID = "candidateId";
    private static final String PUBLICATION_EPOCH = "publicationEpoch";
    private static final String INPUT_DIGEST = "inputDigest";
    private static final String EXPECTED_PUBLISHED_CONTENT_ID = "expectedPublishedContentId";
    private static final String SOURCE_REVISION = "sourceRevision";
    private static final String FILE_SET_FINGERPRINT = "fileSetFingerprint";
    private static final String SCOPE = "scope";

    private static final Set<String> COURSE_FIELDS = Set.of(
            KIND, SUBJECT_ID, CANDIDATE_ID, PUBLICATION_EPOCH, INPUT_DIGEST,
            EXPECTED_PUBLISHED_CONTENT_ID);
    private static final Set<String> MATERIAL_FIELDS = Set.of(
            KIND, SUBJECT_ID, CANDIDATE_ID, PUBLICATION_EPOCH, INPUT_DIGEST,
            SOURCE_REVISION, FILE_SET_FINGERPRINT);
    private static final Set<String> CLEANUP_FIELDS = Set.of(
            KIND, SUBJECT_ID, CANDIDATE_ID, PUBLICATION_EPOCH, INPUT_DIGEST, SCOPE);

    private static final JsonMapper JSON = JsonMapper.builder()
            .enable(StreamReadFeature.STRICT_DUPLICATE_DETECTION)
            .enable(DeserializationFeature.FAIL_ON_TRAILING_TOKENS)
            .build();

    /** The route and flat payload a producer writes into an existing {@link MessageEnvelope}. */
    public record RoutedPayload(String routingKey, String payloadRef) {
        public RoutedPayload {
            requireText(routingKey, "routingKey");
            requireText(payloadRef, "payloadRef");
        }
    }

    public RoutedPayload encode(PublicationPort.Intent intent) {
        if (intent == null) {
            throw new IllegalArgumentException("Index intent is required");
        }
        PublicationPort.Candidate candidate = intent.candidate();
        if (candidate == null) {
            throw new IllegalArgumentException("Index intent candidate is required");
        }
        String routingKey;
        if (candidate.kind() == PublicationPort.Kind.COURSE) {
            if (intent.sourceRevision() != null || intent.fileSetFingerprint() != null) {
                throw new IllegalArgumentException("A course index intent carries no material source identity");
            }
            routingKey = COURSE_ROUTING_KEY;
        } else if (candidate.kind() == PublicationPort.Kind.MATERIAL) {
            if (intent.expectedPublishedContentId() != null) {
                throw new IllegalArgumentException("A material index intent carries no expected published content");
            }
            routingKey = MATERIAL_ROUTING_KEY;
        } else {
            throw new IllegalArgumentException("Index candidate kind is unknown");
        }

        ObjectNode payload = common(candidate);
        if (candidate.kind() == PublicationPort.Kind.COURSE) {
            if (intent.expectedPublishedContentId() != null) {
                payload.put(EXPECTED_PUBLISHED_CONTENT_ID, intent.expectedPublishedContentId().toString());
            }
        } else {
            if (intent.sourceRevision() == null || intent.fileSetFingerprint() == null) {
                throw new IllegalArgumentException("Material index intent lacks source identity");
            }
            payload.put(SOURCE_REVISION, requireNumber(intent.sourceRevision(), SOURCE_REVISION));
            payload.put(FILE_SET_FINGERPRINT, requireText(intent.fileSetFingerprint(), FILE_SET_FINGERPRINT));
        }
        return new RoutedPayload(routingKey, write(payload));
    }

    public RoutedPayload encode(PublicationPort.RetiredScope retiredScope) {
        if (retiredScope == null || retiredScope.candidate() == null) {
            throw new IllegalArgumentException("Index cleanup scope is required");
        }
        ObjectNode payload = common(retiredScope.candidate());
        payload.put(SCOPE, requireText(retiredScope.scope(), SCOPE));
        return new RoutedPayload(CLEANUP_ROUTING_KEY, write(payload));
    }

    /**
     * Decode a course or material index intent from an existing task envelope.
     * The envelope must carry the same subject as the payload and one of the two intent routes.
     */
    public PublicationPort.Intent decodeIntent(MessageEnvelope envelope) {
        JsonNode payload = payload(envelope, COURSE_ROUTING_KEY, MATERIAL_ROUTING_KEY);
        PublicationPort.Kind kind = kind(payload);
        if (COURSE_ROUTING_KEY.equals(envelope.routingKey()) && kind != PublicationPort.Kind.COURSE
                || MATERIAL_ROUTING_KEY.equals(envelope.routingKey()) && kind != PublicationPort.Kind.MATERIAL) {
            throw new IllegalArgumentException("Index route and candidate kind differ");
        }
        PublicationPort.Candidate candidate = candidate(kind, payload);
        UUID expected = null;
        Long sourceRevision = null;
        String fingerprint = null;
        if (kind == PublicationPort.Kind.COURSE) {
            if (payload.has(EXPECTED_PUBLISHED_CONTENT_ID)) {
                expected = uuid(payload, EXPECTED_PUBLISHED_CONTENT_ID);
            }
        } else {
            requireMaterialSource(payload);
            sourceRevision = number(payload, SOURCE_REVISION);
            fingerprint = text(payload, FILE_SET_FINGERPRINT);
        }
        requireOnly(payload, kind == PublicationPort.Kind.COURSE ? COURSE_FIELDS : MATERIAL_FIELDS);
        requireEnvelopeSubject(envelope, candidate);
        return new PublicationPort.Intent(candidate, expected, sourceRevision, fingerprint);
    }

    /** Decode an exact-scope cleanup for either candidate kind. */
    public PublicationPort.RetiredScope decodeRetiredScope(MessageEnvelope envelope) {
        JsonNode payload = payload(envelope, CLEANUP_ROUTING_KEY);
        PublicationPort.Candidate candidate = candidate(kind(payload), payload);
        String scope = text(payload, SCOPE);
        requireOnly(payload, CLEANUP_FIELDS);
        requireEnvelopeSubject(envelope, candidate);
        return new PublicationPort.RetiredScope(candidate, scope);
    }

    private static JsonNode payload(MessageEnvelope envelope, String... routingKeys) {
        if (envelope == null) {
            throw new IllegalArgumentException("Index envelope is required");
        }
        if (envelope.kind() != MessageKind.TASK) {
            throw new IllegalArgumentException("Index envelope kind is not TASK");
        }
        if (!SCHEMA_VERSION.equals(envelope.schemaVersion())) {
            throw new IllegalArgumentException("Index envelope schemaVersion is not " + SCHEMA_VERSION);
        }
        if (!DESTINATION.equals(envelope.destination())) {
            throw new IllegalArgumentException("Index envelope destination is not " + DESTINATION);
        }
        if (!List.of(routingKeys).contains(envelope.routingKey())) {
            throw new IllegalArgumentException("route " + envelope.routingKey() + " is not an index route");
        }
        JsonNode payload;
        try {
            payload = JSON.readTree(envelope.payloadRef());
        } catch (JacksonException invalid) {
            throw new IllegalArgumentException("the payload is not JSON", invalid);
        }
        if (!payload.isObject()) {
            throw new IllegalArgumentException("the payload is not a JSON object");
        }
        return payload;
    }

    private static PublicationPort.Candidate candidate(PublicationPort.Kind kind, JsonNode payload) {
        return new PublicationPort.Candidate(kind, uuid(payload, SUBJECT_ID), uuid(payload, CANDIDATE_ID),
                number(payload, PUBLICATION_EPOCH), text(payload, INPUT_DIGEST));
    }

    private static void requireMaterialSource(JsonNode payload) {
        if (!payload.hasNonNull(SOURCE_REVISION) || !payload.hasNonNull(FILE_SET_FINGERPRINT)) {
            throw new IllegalArgumentException("Material index intent lacks source identity");
        }
    }

    private static void requireEnvelopeSubject(MessageEnvelope envelope, PublicationPort.Candidate candidate) {
        if (!candidate.subjectId().equals(envelope.sourceId())) {
            throw new IllegalArgumentException("Index envelope sourceId differs from payload subjectId");
        }
    }

    private static void requireOnly(JsonNode payload, Set<String> allowed) {
        for (String field : payload.propertyNames()) {
            if (!allowed.contains(field)) {
                throw new IllegalArgumentException("Index payload field " + field + " is not allowed");
            }
        }
    }

    private static ObjectNode common(PublicationPort.Candidate candidate) {
        if (candidate.kind() == null) {
            throw new IllegalArgumentException("Index payload field kind is unknown");
        }
        ObjectNode payload = JSON.createObjectNode();
        payload.put(KIND, candidate.kind().name());
        payload.put(SUBJECT_ID, requireUuid(candidate.subjectId(), SUBJECT_ID).toString());
        payload.put(CANDIDATE_ID, requireUuid(candidate.candidateId(), CANDIDATE_ID).toString());
        payload.put(PUBLICATION_EPOCH, requireNumber(candidate.publicationEpoch(), PUBLICATION_EPOCH));
        payload.put(INPUT_DIGEST, requireText(candidate.inputDigest(), INPUT_DIGEST));
        return payload;
    }

    private static String write(JsonNode payload) {
        try {
            return JSON.writeValueAsString(payload);
        } catch (JacksonException failure) {
            throw new IllegalArgumentException("Index payload cannot be encoded", failure);
        }
    }

    private static PublicationPort.Kind kind(JsonNode payload) {
        String value = text(payload, KIND);
        try {
            return PublicationPort.Kind.valueOf(value);
        } catch (IllegalArgumentException invalid) {
            throw new IllegalArgumentException("Index payload field kind is unknown");
        }
    }

    private static String text(JsonNode payload, String field) {
        JsonNode value = payload.get(field);
        if (value == null || !value.isString() || value.stringValue().isBlank()) {
            throw new IllegalArgumentException("Index payload field " + field + " is missing or not text");
        }
        return value.stringValue();
    }

    private static UUID uuid(JsonNode payload, String field) {
        String value = text(payload, field);
        return parseUuid(value, field);
    }

    private static UUID requireUuid(UUID value, String field) {
        if (value == null) {
            throw new IllegalArgumentException("Index payload field " + field + " is required");
        }
        return value;
    }

    private static UUID parseUuid(String value, String field) {
        try {
            return UUID.fromString(value);
        } catch (IllegalArgumentException invalid) {
            // The rejected value is payload data and stays out of the log.
            throw new IllegalArgumentException("Index payload field " + field + " is not a UUID");
        }
    }

    private static long number(JsonNode payload, String field) {
        JsonNode value = payload.get(field);
        if (value == null || !value.isIntegralNumber() || !value.canConvertToLong() || value.asLong() < 0) {
            throw new IllegalArgumentException("Index payload number " + field + " is invalid");
        }
        return value.asLong();
    }

    private static long requireNumber(long value, String field) {
        if (value < 0) {
            throw new IllegalArgumentException("Index payload number " + field + " is invalid");
        }
        return value;
    }

    private static String requireText(String value, String field) {
        if (value == null || value.isBlank()) {
            throw new IllegalArgumentException("Index payload field " + field + " is missing or not text");
        }
        return value;
    }
}
