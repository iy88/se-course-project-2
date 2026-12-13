package io.github.iy88.project2.contracts.course;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import io.github.iy88.project2.contracts.course.PublicationPort.Candidate;
import io.github.iy88.project2.contracts.course.PublicationPort.Intent;
import io.github.iy88.project2.contracts.course.PublicationPort.Kind;
import io.github.iy88.project2.contracts.course.PublicationPort.RetiredScope;
import io.github.iy88.project2.core.async.message.MessageEnvelope;
import io.github.iy88.project2.core.async.message.MessageKind;
import java.util.LinkedHashMap;
import java.util.Map;
import java.util.UUID;
import org.junit.jupiter.api.Test;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.json.JsonMapper;
import tools.jackson.databind.node.ObjectNode;

class IndexMessageCodecTest {
    private static final JsonMapper JSON = JsonMapper.builder().build();

    private final IndexMessageCodec codec = new IndexMessageCodec();
    private final UUID subject = UUID.randomUUID();
    private final UUID candidateId = UUID.randomUUID();
    private final UUID recoveryEpoch = UUID.randomUUID();

    @Test
    void encodesTheFlatCoursePayloadAndOmitsTheOptionalExpectedContentId() {
        var intent = courseIntent(null);
        var encoded = codec.encode(intent);

        assertThat(encoded.routingKey()).isEqualTo(IndexMessageCodec.COURSE_ROUTING_KEY);
        JsonNode payload = JSON.readTree(encoded.payloadRef());
        assertThat(payload.propertyNames()).containsExactlyInAnyOrder(
                "kind", "subjectId", "candidateId", "publicationEpoch", "inputDigest");
        assertThat(payload.path("kind").stringValue()).isEqualTo("COURSE");
        assertThat(payload.path("subjectId").stringValue()).isEqualTo(subject.toString());
        assertThat(payload.path("candidateId").stringValue()).isEqualTo(candidateId.toString());
        assertThat(payload.path("publicationEpoch").asLong()).isEqualTo(7);
        assertThat(payload.path("inputDigest").stringValue()).isEqualTo("course-digest");
        assertThat(payload.has("expectedPublishedContentId")).isFalse();
        assertThat(codec.decodeIntent(envelope(encoded, subject))).isEqualTo(intent);
    }

    @Test
    void encodesTheOptionalExpectedContentIdAndRoundTripsIt() {
        UUID published = UUID.randomUUID();
        var intent = courseIntent(published);
        var encoded = codec.encode(intent);

        JsonNode payload = JSON.readTree(encoded.payloadRef());
        assertThat(payload.path("expectedPublishedContentId").stringValue()).isEqualTo(published.toString());
        assertThat(codec.decodeIntent(envelope(encoded, subject))).isEqualTo(intent);
    }

    @Test
    void encodesAndDecodesTheMaterialPayloadWithItsSourceIdentity() {
        var intent = materialIntent("files-v3");
        var encoded = codec.encode(intent);

        assertThat(encoded.routingKey()).isEqualTo(IndexMessageCodec.MATERIAL_ROUTING_KEY);
        JsonNode payload = JSON.readTree(encoded.payloadRef());
        assertThat(payload.propertyNames()).containsExactlyInAnyOrder(
                "kind", "subjectId", "candidateId", "publicationEpoch", "inputDigest",
                "sourceRevision", "fileSetFingerprint");
        assertThat(payload.path("kind").stringValue()).isEqualTo("MATERIAL");
        assertThat(payload.path("sourceRevision").asLong()).isEqualTo(4);
        assertThat(payload.path("fileSetFingerprint").stringValue()).isEqualTo("files-v3");
        assertThat(codec.decodeIntent(envelope(encoded, subject))).isEqualTo(intent);
    }

    @Test
    void encodesAndDecodesExactScopeCleanupForBothKinds() {
        for (Kind kind : Kind.values()) {
            String scope = "scope-" + kind.name().toLowerCase();
            var retired = new RetiredScope(candidate(kind), scope);
            var encoded = codec.encode(retired);

            assertThat(encoded.routingKey()).isEqualTo(IndexMessageCodec.CLEANUP_ROUTING_KEY);
            JsonNode payload = JSON.readTree(encoded.payloadRef());
            assertThat(payload.propertyNames()).containsExactlyInAnyOrder(
                    "kind", "subjectId", "candidateId", "publicationEpoch", "inputDigest", "scope");
            assertThat(payload.path("scope").stringValue()).isEqualTo(scope);
            assertThat(codec.decodeRetiredScope(envelope(encoded, subject))).isEqualTo(retired);
        }
    }

    @Test
    void rejectsAnEnvelopeThatIsNotATaskWithTheFixedSchemaAndDestination() {
        var encoded = codec.encode(courseIntent(null));

        assertThatThrownBy(() -> codec.decodeIntent(envelope(encoded, subject,
                MessageKind.EVENT, "1", IndexMessageCodec.DESTINATION)))
                .isInstanceOf(IllegalArgumentException.class)
                .hasMessage("Index envelope kind is not TASK");
        assertThatThrownBy(() -> codec.decodeIntent(envelope(encoded, subject,
                MessageKind.TASK, "2", IndexMessageCodec.DESTINATION)))
                .isInstanceOf(IllegalArgumentException.class)
                .hasMessage("Index envelope schemaVersion is not 1");
        assertThatThrownBy(() -> codec.decodeIntent(envelope(encoded, subject,
                MessageKind.TASK, "1", "another.destination")))
                .isInstanceOf(IllegalArgumentException.class)
                .hasMessage("Index envelope destination is not project2.task");
    }

    @Test
    void rejectsTheWrongRouteAndASourceIdThatDiffersFromThePayloadSubject() {
        var course = codec.encode(courseIntent(null));
        var cleanup = codec.encode(new RetiredScope(candidate(Kind.COURSE), "scope-1"));

        assertThatThrownBy(() -> codec.decodeIntent(envelope(cleanup, subject)))
                .isInstanceOf(IllegalArgumentException.class)
                .hasMessage("route qa.index.cleanup is not an index route");
        assertThatThrownBy(() -> codec.decodeRetiredScope(envelope(course, subject)))
                .isInstanceOf(IllegalArgumentException.class)
                .hasMessage("route course.search is not an index route");
        assertThatThrownBy(() -> codec.decodeIntent(envelope(course, UUID.randomUUID())))
                .isInstanceOf(IllegalArgumentException.class)
                .hasMessage("Index envelope sourceId differs from payload subjectId");
    }

    @Test
    void rejectsDuplicateKeysTrailingJsonAndNestedPayloadsWithoutDoubleReading() {
        String course = codec.encode(courseIntent(null)).payloadRef();

        assertThatThrownBy(() -> codec.decodeIntent(raw(IndexMessageCodec.COURSE_ROUTING_KEY,
                "{\"kind\":\"COURSE\",\"kind\":\"COURSE\"}")))
                .isInstanceOf(IllegalArgumentException.class)
                .hasMessage("the payload is not JSON");
        assertThatThrownBy(() -> codec.decodeIntent(raw(IndexMessageCodec.COURSE_ROUTING_KEY, course + "{}")))
                .isInstanceOf(IllegalArgumentException.class)
                .hasMessage("the payload is not JSON");
        assertThatThrownBy(() -> codec.decodeIntent(raw(IndexMessageCodec.COURSE_ROUTING_KEY,
                "{\"candidate\":{\"kind\":\"COURSE\",\"subjectId\":\"" + subject + "\"}}")))
                .isInstanceOf(IllegalArgumentException.class)
                .hasMessage("Index payload field kind is missing or not text");
    }

    @Test
    void rejectsEveryFieldThatTheRouteDoesNotAllow() {
        var course = codec.encode(courseIntent(null));
        var material = codec.encode(materialIntent("files-v3"));
        var cleanup = codec.encode(new RetiredScope(candidate(Kind.COURSE), "scope-1"));

        assertViolation(IndexMessageCodec.COURSE_ROUTING_KEY, withField(course.payloadRef(), "scope", "scope-1"),
                "Index payload field scope is not allowed");
        assertViolation(IndexMessageCodec.MATERIAL_ROUTING_KEY,
                withField(material.payloadRef(), "expectedPublishedContentId", UUID.randomUUID().toString()),
                "Index payload field expectedPublishedContentId is not allowed");
        assertViolation(IndexMessageCodec.CLEANUP_ROUTING_KEY,
                withField(cleanup.payloadRef(), "sourceRevision", 4),
                "Index payload field sourceRevision is not allowed");
        assertViolation(IndexMessageCodec.COURSE_ROUTING_KEY,
                withField(course.payloadRef(), "kind", "MATERIAL"),
                "Index route and candidate kind differ");
    }

    @Test
    void rejectsInvalidRequiredFieldsWithTheExistingReasons() {
        assertViolation(IndexMessageCodec.COURSE_ROUTING_KEY,
                payload(Map.of("kind", "LECTURE")),
                "Index payload field kind is unknown");
        assertViolation(IndexMessageCodec.COURSE_ROUTING_KEY,
                payload(Map.of("kind", "COURSE", "subjectId", "not-a-uuid")),
                "Index payload field subjectId is not a UUID");
        assertViolation(IndexMessageCodec.COURSE_ROUTING_KEY,
                payload(courseFields(-1, "input")),
                "Index payload number publicationEpoch is invalid");
        assertViolation(IndexMessageCodec.COURSE_ROUTING_KEY,
                payload(courseFields(1, " ")),
                "Index payload field inputDigest is missing or not text");
        assertViolation(IndexMessageCodec.COURSE_ROUTING_KEY,
                withField(payload(courseFields(1, "input")), "expectedPublishedContentId", "not-a-uuid"),
                "Index payload field expectedPublishedContentId is not a UUID");
        assertViolation(IndexMessageCodec.MATERIAL_ROUTING_KEY,
                payload(courseFields(1, "input")),
                "Index route and candidate kind differ");
        assertViolation(IndexMessageCodec.MATERIAL_ROUTING_KEY,
                payload(materialFields(null, null)),
                "Material index intent lacks source identity");
        assertViolation(IndexMessageCodec.MATERIAL_ROUTING_KEY,
                payload(materialFields(-1L, "files")),
                "Index payload number sourceRevision is invalid");
        assertViolation(IndexMessageCodec.MATERIAL_ROUTING_KEY,
                payload(materialFields(4L, " ")),
                "Index payload field fileSetFingerprint is missing or not text");
        assertViolation(IndexMessageCodec.CLEANUP_ROUTING_KEY,
                payload(courseFields(1, "input")),
                "Index payload field scope is missing or not text");
        assertViolation(IndexMessageCodec.CLEANUP_ROUTING_KEY,
                withField(payload(courseFields(1, "input")), "scope", " "),
                "Index payload field scope is missing or not text");
    }

    @Test
    void refusesToEncodeAnIntentThatDoesNotMatchItsRouteContract() {
        assertThatThrownBy(() -> codec.encode(new Intent(candidate(Kind.COURSE), null, 4L, null)))
                .isInstanceOf(IllegalArgumentException.class)
                .hasMessage("A course index intent carries no material source identity");
        assertThatThrownBy(() -> codec.encode(new Intent(candidate(Kind.MATERIAL), UUID.randomUUID(), 4L, "files")))
                .isInstanceOf(IllegalArgumentException.class)
                .hasMessage("A material index intent carries no expected published content");
        assertThatThrownBy(() -> codec.encode(new Intent(candidate(Kind.MATERIAL), null, null, "files")))
                .isInstanceOf(IllegalArgumentException.class)
                .hasMessage("Material index intent lacks source identity");
        assertThatThrownBy(() -> codec.encode(new Intent(
                new Candidate(Kind.COURSE, subject, candidateId, -1, "input"), null, null, null)))
                .isInstanceOf(IllegalArgumentException.class)
                .hasMessage("Index payload number publicationEpoch is invalid");
        assertThatThrownBy(() -> codec.encode(new Intent(
                new Candidate(Kind.COURSE, subject, candidateId, 1, " "), null, null, null)))
                .isInstanceOf(IllegalArgumentException.class)
                .hasMessage("Index payload field inputDigest is missing or not text");
        assertThatThrownBy(() -> codec.encode(new Intent(candidate(Kind.MATERIAL), null, -1L, "files")))
                .isInstanceOf(IllegalArgumentException.class)
                .hasMessage("Index payload number sourceRevision is invalid");
        assertThatThrownBy(() -> codec.encode(new Intent(candidate(Kind.MATERIAL), null, 4L, " ")))
                .isInstanceOf(IllegalArgumentException.class)
                .hasMessage("Index payload field fileSetFingerprint is missing or not text");
        assertThatThrownBy(() -> codec.encode(new RetiredScope(candidate(Kind.COURSE), " ")))
                .isInstanceOf(IllegalArgumentException.class)
                .hasMessage("Index payload field scope is missing or not text");
    }

    private Intent courseIntent(UUID expected) {
        return new Intent(candidate(Kind.COURSE), expected, null, null);
    }

    private Intent materialIntent(String fingerprint) {
        return new Intent(candidate(Kind.MATERIAL), null, 4L, fingerprint);
    }

    private Candidate candidate(Kind kind) {
        return new Candidate(kind, subject, candidateId, 7, kind == Kind.COURSE ? "course-digest" : "material-hash");
    }

    private MessageEnvelope envelope(IndexMessageCodec.RoutedPayload encoded, UUID sourceId) {
        return envelope(encoded, sourceId, MessageKind.TASK, "1", IndexMessageCodec.DESTINATION);
    }

    private MessageEnvelope envelope(IndexMessageCodec.RoutedPayload encoded, UUID sourceId, MessageKind kind,
            String schemaVersion, String destination) {
        UUID id = UUID.randomUUID();
        return new MessageEnvelope(id, recoveryEpoch, kind, schemaVersion, "contract-test",
                "course.publication", sourceId, 1, UUID.randomUUID(), destination, encoded.routingKey(), 1,
                encoded.payloadRef(), null, null);
    }

    private MessageEnvelope raw(String routingKey, String payloadRef) {
        UUID id = UUID.randomUUID();
        return new MessageEnvelope(id, recoveryEpoch, MessageKind.TASK, "1", "contract-test",
                "course.publication", subject, 1, UUID.randomUUID(), IndexMessageCodec.DESTINATION,
                routingKey, 1, payloadRef, null, null);
    }

    private void assertViolation(String routingKey, String payloadRef, String reason) {
        var envelope = raw(routingKey, payloadRef);
        if (IndexMessageCodec.CLEANUP_ROUTING_KEY.equals(routingKey)) {
            assertThatThrownBy(() -> codec.decodeRetiredScope(envelope))
                    .isInstanceOf(IllegalArgumentException.class)
                    .hasMessage(reason);
            return;
        }
        assertThatThrownBy(() -> codec.decodeIntent(envelope))
                .isInstanceOf(IllegalArgumentException.class)
                .hasMessage(reason);
    }

    private Map<String, Object> courseFields(long publicationEpoch, String inputDigest) {
        Map<String, Object> fields = new LinkedHashMap<>();
        fields.put("kind", "COURSE");
        fields.put("subjectId", subject.toString());
        fields.put("candidateId", candidateId.toString());
        fields.put("publicationEpoch", publicationEpoch);
        fields.put("inputDigest", inputDigest);
        return fields;
    }

    private Map<String, Object> materialFields(Long sourceRevision, String fingerprint) {
        Map<String, Object> fields = courseFields(1, "input");
        fields.put("kind", "MATERIAL");
        if (sourceRevision != null) {
            fields.put("sourceRevision", sourceRevision);
        }
        if (fingerprint != null) {
            fields.put("fileSetFingerprint", fingerprint);
        }
        return fields;
    }

    private String payload(Map<String, Object> fields) {
        return JSON.writeValueAsString(fields);
    }

    private String withField(String payloadRef, String field, Object value) {
        ObjectNode payload = (ObjectNode) JSON.readTree(payloadRef);
        payload.putPOJO(field, value);
        return JSON.writeValueAsString(payload);
    }
}
