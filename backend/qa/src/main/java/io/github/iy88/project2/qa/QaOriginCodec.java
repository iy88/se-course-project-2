package io.github.iy88.project2.qa;

import com.fasterxml.jackson.core.JsonProcessingException;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.node.ObjectNode;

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
        putUuid(root, "sectionId", origin.sectionId());
        putUuid(root, "materialVersionId", origin.materialVersionId());
        ObjectNode titles = root.putObject("titleSnapshots");
        QaViews.TitleSnapshots snapshots = origin.titleSnapshots();
        if (snapshots != null) {
            putText(titles, "courseTitle", snapshots.courseTitle());
            putText(titles, "sectionTitle", snapshots.sectionTitle());
            putText(titles, "materialTitle", snapshots.materialTitle());
        }
        try {
            return MAPPER.writeValueAsString(root);
        } catch (JsonProcessingException failure) {
            throw new IllegalStateException("Unable to encode QA origin snapshot", failure);
        }
    }

    static QaViews.OriginView decode(QaSessionEntity session) {
        try {
            JsonNode root = MAPPER.readTree(session.originSnapshot == null ? "{}" : session.originSnapshot);
            String type = text(root, "type");
            if (type == null || type.isBlank()) {
                type = session.originType;
            }
            UUID courseId = uuid(root, "courseId");
            UUID sectionId = uuid(root, "sectionId");
            UUID materialVersionId = uuid(root, "materialVersionId");
            JsonNode titles = root.get("titleSnapshots");
            QaViews.TitleSnapshots titleSnapshots = titles == null || titles.isNull()
                    ? new QaViews.TitleSnapshots(null, null, null)
                    : new QaViews.TitleSnapshots(text(titles, "courseTitle"),
                            text(titles, "sectionTitle"), text(titles, "materialTitle"));
            return new QaViews.OriginView(type,
                    courseId == null ? session.courseId : courseId,
                    sectionId == null ? session.sectionId : sectionId,
                    materialVersionId == null ? session.materialVersionId : materialVersionId,
                    titleSnapshots);
        } catch (JsonProcessingException failure) {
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
        return value == null || value.isNull() ? null : value.asText();
    }

    private static UUID uuid(JsonNode node, String field) {
        String value = text(node, field);
        if (value == null || value.isBlank()) {
            return null;
        }
        return UUID.fromString(value);
    }
}
