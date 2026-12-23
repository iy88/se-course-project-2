package io.github.iy88.project2.qa.call;

import io.github.iy88.project2.qa.QaPorts;
import jakarta.persistence.EntityManager;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.UUID;

/** Persists and reads ordered QA call input object references using V93 columns. */
final class JpaQaLlmTraceObjects {
    private static final Map<String, String> SQL_DOMAINS = Map.of(
            QaPorts.ObjectDomain.TEMP_ATTACHMENT_ORIGINAL.name(), "QA_ATTACHMENT_ORIGINAL",
            QaPorts.ObjectDomain.TEMP_ATTACHMENT_IMAGE.name(), "QA_ATTACHMENT_IMAGE",
            QaPorts.ObjectDomain.MATERIAL_FILE.name(), "MATERIAL_FILE",
            QaPorts.ObjectDomain.MATERIAL_DERIVED_IMAGE.name(), "MATERIAL_IMAGE");
    private static final Map<String, QaPorts.ObjectDomain> PORT_DOMAINS = Map.of(
            "QA_ATTACHMENT_ORIGINAL", QaPorts.ObjectDomain.TEMP_ATTACHMENT_ORIGINAL,
            "QA_ATTACHMENT_IMAGE", QaPorts.ObjectDomain.TEMP_ATTACHMENT_IMAGE,
            "MATERIAL_FILE", QaPorts.ObjectDomain.MATERIAL_FILE,
            "MATERIAL_IMAGE", QaPorts.ObjectDomain.MATERIAL_DERIVED_IMAGE);

    private final EntityManager entities;

    JpaQaLlmTraceObjects(EntityManager entities) {
        this.entities = Objects.requireNonNull(entities, "entities");
    }

    void upsertReferences(UUID callId, int inputOrdinal, QaPorts.LlmMessage message,
            String content) {
        List<QaPorts.ObjectReference> references = message.objectReferences();
        for (int objectOrdinal = 0; objectOrdinal < references.size(); objectOrdinal++) {
            QaPorts.ObjectReference ref = Objects.requireNonNull(references.get(objectOrdinal),
                    "objectReference");
            ReferenceFields fields = fields(message, inputOrdinal, content, ref);
            insertReference(callId, inputOrdinal, objectOrdinal, message.messageId(), fields);
            verifyReference(callId, inputOrdinal, objectOrdinal, message.messageId(), fields);
        }
    }

    private static ReferenceFields fields(QaPorts.LlmMessage message, int inputOrdinal,
            String content, QaPorts.ObjectReference ref) {
        validateReferencePosition(message, inputOrdinal, content, ref);
        String domain = SQL_DOMAINS.get(ref.domain().name());
        if (domain == null) {
            throw new IllegalArgumentException("Unknown object reference domain");
        }
        String channel = ref.channel() == null ? "CONTENT" : ref.channel();
        if (!"CONTENT".equals(channel) && !"THINKING".equals(channel)) {
            throw new IllegalArgumentException("Unknown object reference channel");
        }
        if (isAttachment(ref.domain())) {
            return attachmentFields(ref, domain, channel);
        }
        return materialFields(ref, domain, channel);
    }

    private static void validateReferencePosition(QaPorts.LlmMessage message, int inputOrdinal,
            String content, QaPorts.ObjectReference ref) {
        if (ref.messageId() != null && !message.messageId().equals(ref.messageId())) {
            throw new IllegalArgumentException(
                    "Object reference message does not match its input message");
        }
        if (ref.messageOrdinal() != inputOrdinal) {
            throw new IllegalArgumentException(
                    "Object reference ordinal does not match its input message");
        }
        if (ref.contentPosition() > content.codePointCount(0, content.length())) {
            throw new IllegalArgumentException(
                    "Object reference offset is outside the message content");
        }
    }

    private static boolean isAttachment(QaPorts.ObjectDomain domain) {
        return domain == QaPorts.ObjectDomain.TEMP_ATTACHMENT_ORIGINAL
                || domain == QaPorts.ObjectDomain.TEMP_ATTACHMENT_IMAGE;
    }

    private static ReferenceFields attachmentFields(QaPorts.ObjectReference ref, String domain,
            String channel) {
        UUID attachmentId = ref.attachmentId();
        if (attachmentId == null) {
            throw new IllegalArgumentException(
                    "Attachment object reference requires attachmentId");
        }
        if (ref.materialId() != null || ref.materialVersionId() != null
                || ref.materialFileId() != null) {
            throw new IllegalArgumentException(
                    "Attachment object reference must not carry material fields");
        }
        return new ReferenceFields(ref, domain, channel, ref.objectId(), attachmentId, null, null,
                null, null);
    }

    private static ReferenceFields materialFields(QaPorts.ObjectReference ref, String domain,
            String channel) {
        if (ref.materialId() == null || ref.materialVersionId() == null
                || ref.materialFileId() == null) {
            throw new IllegalArgumentException(
                    "Material object reference requires material, version and file");
        }
        if (ref.attachmentId() != null) {
            throw new IllegalArgumentException(
                    "Material object reference must not carry attachmentId");
        }
        return new ReferenceFields(ref, domain, channel, null, null, ref.materialId(),
                ref.objectId(), ref.materialVersionId(), ref.materialFileId());
    }

    private void insertReference(UUID callId, int inputOrdinal, int objectOrdinal, UUID messageId,
            ReferenceFields fields) {
        entities.createNativeQuery("""
                INSERT INTO public.qa_llm_call_input_object
                    (call_id, input_ordinal, message_id, object_ordinal, content_offset,
                     channel, object_domain, object_id, qa_attachment_object_id,
                     attachment_id, material_id, material_object_id, material_version_id,
                     material_file_id)
                VALUES (:callId, :inputOrdinal, :messageId, :objectOrdinal, :contentOffset,
                        :channel, :domain, :objectId, :attachmentObjectId, :attachmentId,
                        :materialId, :materialObjectId, :materialVersionId,
                        :materialFileId)
                ON CONFLICT (call_id, input_ordinal, object_ordinal) DO NOTHING
                """)
                .setParameter("callId", callId)
                .setParameter("inputOrdinal", inputOrdinal)
                .setParameter("messageId", messageId)
                .setParameter("objectOrdinal", objectOrdinal)
                .setParameter("contentOffset", fields.ref().contentPosition())
                .setParameter("channel", fields.channel())
                .setParameter("domain", fields.domain())
                .setParameter("objectId", fields.ref().objectId())
                .setParameter("attachmentObjectId", fields.attachmentObjectId())
                .setParameter("attachmentId", fields.attachmentId())
                .setParameter("materialId", fields.materialId())
                .setParameter("materialObjectId", fields.materialObjectId())
                .setParameter("materialVersionId", fields.materialVersionId())
                .setParameter("materialFileId", fields.materialFileId())
                .executeUpdate();
    }

    private void verifyReference(UUID callId, int inputOrdinal, int objectOrdinal, UUID messageId,
            ReferenceFields fields) {
        List<?> rows = entities.createNativeQuery("""
                SELECT message_id, content_offset, channel, object_domain, object_id,
                       qa_attachment_object_id, attachment_id, material_id,
                       material_object_id, material_version_id, material_file_id
                FROM public.qa_llm_call_input_object
                WHERE call_id = :callId AND input_ordinal = :inputOrdinal
                  AND object_ordinal = :objectOrdinal
                """)
                .setParameter("callId", callId)
                .setParameter("inputOrdinal", inputOrdinal)
                .setParameter("objectOrdinal", objectOrdinal)
                .getResultList();
        if (rows.isEmpty()) {
            throw new IllegalStateException("OBJECT_REFERENCE_CONFLICT");
        }
        Object[] row = (Object[]) rows.getFirst();
        if (!messageId.equals(uuid(row[0]))
                || ((Number) row[1]).intValue() != fields.ref().contentPosition()
                || !fields.channel().equals(text(row[2]))
                || !fields.domain().equals(text(row[3]))
                || !fields.ref().objectId().equals(uuid(row[4]))
                || !Objects.equals(fields.attachmentObjectId(), uuid(row[5]))
                || !Objects.equals(fields.attachmentId(), uuid(row[6]))
                || !Objects.equals(fields.materialId(), uuid(row[7]))
                || !Objects.equals(fields.materialObjectId(), uuid(row[8]))
                || !Objects.equals(fields.materialVersionId(), uuid(row[9]))
                || !Objects.equals(fields.materialFileId(), uuid(row[10]))) {
            throw new IllegalStateException("OBJECT_REFERENCE_CONFLICT");
        }
    }

    List<QaPorts.ObjectReference> readByCall(UUID callId, int ordinal) {
        List<?> rows = entities.createNativeQuery("""
                SELECT o.object_domain, o.object_id, o.attachment_id, o.material_id,
                       o.material_version_id, o.material_file_id, o.message_id,
                       o.content_offset, o.channel
                FROM public.qa_llm_call_input_object o
                WHERE o.call_id = :callId AND o.input_ordinal = :inputOrdinal
                ORDER BY o.object_ordinal
                """).setParameter("callId", callId).setParameter("inputOrdinal", ordinal)
                .getResultList();
        List<QaPorts.ObjectReference> refs = new ArrayList<>(rows.size());
        for (Object item : rows) {
            Object[] row = (Object[]) item;
            refs.add(toReference(text(row[0]), uuid(row[1]), uuid(row[2]), uuid(row[3]),
                    uuid(row[4]), uuid(row[5]), uuid(row[6]), ordinal,
                    ((Number) row[7]).intValue(), text(row[8])));
        }
        return List.copyOf(refs);
    }

    List<QaPorts.ObjectReference> readByAnswerVersion(UUID answerVersionId) {
        List<?> rows = entities.createNativeQuery("""
                SELECT o.object_domain, o.object_id, o.attachment_id, o.material_id,
                       o.material_version_id, o.material_file_id, o.message_id,
                       o.input_ordinal, o.content_offset, o.channel
                FROM public.qa_llm_call c
                JOIN public.qa_generation g ON g.id = c.generation_id
                JOIN public.qa_llm_call_input_object o ON o.call_id = c.call_id
                WHERE g.answer_version_id = :answerVersionId
                ORDER BY c.created_at, c.call_id, o.input_ordinal, o.object_ordinal
                """).setParameter("answerVersionId", answerVersionId).getResultList();
        List<QaPorts.ObjectReference> refs = new ArrayList<>(rows.size());
        for (Object item : rows) {
            Object[] row = (Object[]) item;
            refs.add(toReference(text(row[0]), uuid(row[1]), uuid(row[2]), uuid(row[3]),
                    uuid(row[4]), uuid(row[5]), uuid(row[6]), ((Number) row[7]).intValue(),
                    ((Number) row[8]).intValue(), text(row[9])));
        }
        return List.copyOf(refs);
    }

    List<QaPorts.ObjectReference> readByMessage(UUID messageId) {
        List<?> rows = entities.createNativeQuery("""
                SELECT o.object_domain, o.object_id, o.attachment_id, o.material_id,
                       o.material_version_id, o.material_file_id, o.message_id,
                       o.input_ordinal, o.content_offset, o.channel
                FROM public.qa_llm_call_input_object o
                WHERE o.message_id = :messageId AND o.call_id = (
                    SELECT call_id FROM public.qa_llm_call_input
                    WHERE message_id = :messageId ORDER BY call_id LIMIT 1)
                ORDER BY o.input_ordinal, o.object_ordinal
                """).setParameter("messageId", messageId).getResultList();
        List<QaPorts.ObjectReference> refs = new ArrayList<>(rows.size());
        for (Object item : rows) {
            Object[] row = (Object[]) item;
            refs.add(toReference(text(row[0]), uuid(row[1]), uuid(row[2]), uuid(row[3]),
                    uuid(row[4]), uuid(row[5]), uuid(row[6]), ((Number) row[7]).intValue(),
                    ((Number) row[8]).intValue(), text(row[9])));
        }
        return List.copyOf(refs);
    }

    private static QaPorts.ObjectReference toReference(String domain, UUID objectId,
            UUID attachmentId, UUID materialId, UUID materialVersionId, UUID materialFileId,
            UUID messageId, int messageOrdinal, int contentPosition, String channel) {
        QaPorts.ObjectDomain objectDomain = PORT_DOMAINS.get(domain);
        if (objectDomain == null) {
            throw new IllegalStateException("Unknown persisted object domain");
        }
        return new QaPorts.ObjectReference(objectId, objectDomain, attachmentId, materialId,
                materialVersionId, materialFileId, messageId, messageOrdinal, contentPosition,
                channel == null ? "CONTENT" : channel);
    }

    private static UUID uuid(Object value) {
        if (value == null) {
            return null;
        }
        if (value instanceof UUID id) {
            return id;
        }
        return UUID.fromString(value.toString());
    }

    private static String text(Object value) {
        return value == null ? null : value.toString();
    }

    private record ReferenceFields(QaPorts.ObjectReference ref, String domain, String channel,
            UUID attachmentObjectId, UUID attachmentId, UUID materialId, UUID materialObjectId,
            UUID materialVersionId, UUID materialFileId) { }
}
