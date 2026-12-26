package io.github.iy88.project2.qa;

import com.fasterxml.jackson.core.JsonProcessingException;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.node.ObjectNode;

import java.util.Objects;
import java.util.UUID;

/** Serializes the frozen origin snapshot stored on qa_session. */
final class QaOriginCodec {
    private static final ObjectMapper MAPPER = new ObjectMapper();

    private QaOriginCodec() {
    }

    static String encode(QaPorts.OriginSnapshot origin) {
        ObjectNode root = MAPPER.createObjectNode();
        root.put("type", origin.type().name());
        putUuid(root, "courseId", origin.courseId());
        // The indexed section column is reserved for SECTION. Material origins retain their
        // verified source section inside the immutable JSON snapshot.
        putUuid(root, origin.type() == QaPorts.OriginType.MATERIAL ? "sourceSectionId" : "sectionId",
                origin.sectionId());
        putUuid(root, "materialVersionId", origin.materialVersionId());
        ObjectNode titles = root.putObject("titleSnapshots");
        QaViews.TitleSnapshots snapshots = origin.titleSnapshots();
        putText(titles, "courseTitle", snapshots.courseTitle());
        putText(titles, "sectionTitle", snapshots.sectionTitle());
        putText(titles, "materialTitle", snapshots.materialTitle());
        try {
            return MAPPER.writeValueAsString(root);
        } catch (JsonProcessingException failure) {
            throw new IllegalStateException("Unable to encode QA origin snapshot", failure);
        }
    }

    static QaViews.OriginView decode(QaSessionEntity session) {
        try {
            JsonNode root = MAPPER.readTree(session.originSnapshot);
            if (root == null || !root.isObject() || !root.path("titleSnapshots").isObject()) {
                throw new IllegalArgumentException("Incomplete QA origin snapshot");
            }
            String type = text(root, "type");
            UUID courseId = uuid(root, "courseId");
            UUID sectionId = uuid(root, "sectionId");
            UUID materialVersionId = uuid(root, "materialVersionId");
            if (type == null || !type.equals(session.originType)
                    || !Objects.equals(courseId, session.courseId)
                    || !Objects.equals(sectionId, session.sectionId)
                    || !Objects.equals(materialVersionId, session.materialVersionId)) {
                throw new IllegalArgumentException("QA origin snapshot does not match the session origin");
            }
            UUID sourceSection = uuid(root, "sourceSectionId");
            if (sourceSection != null) {
                if (!"MATERIAL".equals(type) || courseId == null || materialVersionId == null) {
                    throw new IllegalArgumentException("Invalid material source section");
                }
                sectionId = sourceSection;
            }
            JsonNode titles = root.get("titleSnapshots");
            QaViews.TitleSnapshots titleSnapshots = new QaViews.TitleSnapshots(
                    text(titles, "courseTitle"), text(titles, "sectionTitle"),
                    text(titles, "materialTitle"));
            return new QaViews.OriginView(type, courseId, sectionId, materialVersionId, titleSnapshots);
        } catch (JsonProcessingException | IllegalArgumentException failure) {
            throw new IllegalStateException("Unable to decode QA origin snapshot", failure);
        }
    }

    static QaPorts.OriginSnapshot snapshot(QaViews.OriginView view) {
        return new QaPorts.OriginSnapshot(QaPorts.OriginType.valueOf(view.type()), view.courseId(),
                view.sectionId(), view.materialVersionId(), view.titleSnapshots());
    }

    private static void putUuid(ObjectNode root, String field, UUID value) {
        if (value != null) {
            root.put(field, value.toString());
        }
    }

    private static void putText(ObjectNode root, String field, String value) {
        if (value != null) {
            root.put(field, value);
        }
    }

    private static String text(JsonNode node, String field) {
        JsonNode value = node.get(field);
        if (value == null || value.isNull()) {
            return null;
        }
        if (!value.isTextual()) {
            throw new IllegalArgumentException("Invalid QA origin snapshot field: " + field);
        }
        return value.textValue();
    }

    private static UUID uuid(JsonNode node, String field) {
        String value = text(node, field);
        return value == null ? null : UUID.fromString(value);
    }
}
