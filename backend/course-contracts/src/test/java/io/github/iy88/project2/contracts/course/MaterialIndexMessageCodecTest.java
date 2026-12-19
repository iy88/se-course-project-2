package io.github.iy88.project2.contracts.course;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import io.github.iy88.project2.core.async.message.MessageEnvelope;
import io.github.iy88.project2.core.async.message.MessageKind;

import java.util.UUID;
import org.junit.jupiter.api.Test;

class MaterialIndexMessageCodecTest {
    private static final UUID SUBJECT = UUID.fromString("00000000-0000-4000-8000-000000000003");
    private static final UUID CANDIDATE = UUID.fromString("00000000-0000-4000-8000-000000000004");
    private static final UUID EPOCH = UUID.fromString("00000000-0000-0000-0000-000000000001");
    private final IndexMessageCodec codec = new IndexMessageCodec();

    @Test
    void encodesTheCanonicalMaterialPayloadAndEnvelope() {
        var intent = new PublicationPort.Intent(
                new PublicationPort.Candidate(PublicationPort.Kind.MATERIAL, SUBJECT, CANDIDATE, 2, "digest-b"),
                null, 3L, "files-b");

        var routed = codec.encode(intent);
        MessageEnvelope envelope = envelope("qa.index.write", SUBJECT, routed.payloadRef());

        assertThat(routed.payloadRef()).isEqualTo(
                "{\"kind\":\"MATERIAL\",\"subjectId\":\"00000000-0000-4000-8000-000000000003\","
                        + "\"candidateId\":\"00000000-0000-4000-8000-000000000004\","
                        + "\"publicationEpoch\":2,\"inputDigest\":\"digest-b\",\"sourceRevision\":3,"
                        + "\"fileSetFingerprint\":\"files-b\"}");
        assertThat(codec.decodeIntent(envelope)).isEqualTo(intent);
    }

    @Test
    void encodesAndDecodesExactCleanupScope() {
        var retired = new PublicationPort.RetiredScope(
                new PublicationPort.Candidate(PublicationPort.Kind.COURSE,
                        UUID.fromString("00000000-0000-4000-8000-000000000001"),
                        UUID.fromString("00000000-0000-4000-8000-000000000002"), 1, "digest-a"),
                "retired-a");

        var routed = codec.encode(retired);
        MessageEnvelope envelope = envelope("qa.index.cleanup", retired.candidate().subjectId(),
                routed.payloadRef());

        assertThat(routed.payloadRef()).isEqualTo(
                "{\"kind\":\"COURSE\",\"subjectId\":\"00000000-0000-4000-8000-000000000001\","
                        + "\"candidateId\":\"00000000-0000-4000-8000-000000000002\","
                        + "\"publicationEpoch\":1,\"inputDigest\":\"digest-a\",\"scope\":\"retired-a\"}");
        assertThat(codec.decodeRetiredScope(envelope)).isEqualTo(retired);
    }

    @Test
    void rejectsExtraFieldsWrongRouteAndEnvelopeSubjectMismatch() {
        MessageEnvelope routed = envelope("qa.index.write", SUBJECT,
                "{\"kind\":\"MATERIAL\",\"subjectId\":\"" + SUBJECT + "\",\"candidateId\":\""
                        + CANDIDATE + "\",\"publicationEpoch\":2,\"inputDigest\":\"digest-b\","
                        + "\"sourceRevision\":3,\"fileSetFingerprint\":\"files-b\",\"extra\":1}");
        assertThatThrownBy(() -> codec.decodeIntent(routed)).isInstanceOf(IllegalArgumentException.class);

        MessageEnvelope wrongRoute = envelope("qa.index.cleanup", SUBJECT,
                "{\"kind\":\"MATERIAL\",\"subjectId\":\"" + SUBJECT + "\",\"candidateId\":\""
                        + CANDIDATE + "\",\"publicationEpoch\":2,\"inputDigest\":\"digest-b\","
                        + "\"sourceRevision\":3,\"fileSetFingerprint\":\"files-b\"}");
        assertThatThrownBy(() -> codec.decodeIntent(wrongRoute)).isInstanceOf(IllegalArgumentException.class);

        MessageEnvelope wrongSubject = envelope("qa.index.write", UUID.randomUUID(),
                "{\"kind\":\"MATERIAL\",\"subjectId\":\"" + SUBJECT + "\",\"candidateId\":\""
                        + CANDIDATE + "\",\"publicationEpoch\":2,\"inputDigest\":\"digest-b\","
                        + "\"sourceRevision\":3,\"fileSetFingerprint\":\"files-b\"}");
        assertThatThrownBy(() -> codec.decodeIntent(wrongSubject)).isInstanceOf(IllegalArgumentException.class);
    }

    private static MessageEnvelope envelope(String routingKey, UUID subject, String payloadRef) {
        return new MessageEnvelope(UUID.randomUUID(), EPOCH, MessageKind.TASK,
                IndexMessageCodec.SCHEMA_VERSION, "material", "material_index_write", subject, 2,
                CANDIDATE, IndexMessageCodec.DESTINATION, routingKey, 1, payloadRef, null, null);
    }
}
