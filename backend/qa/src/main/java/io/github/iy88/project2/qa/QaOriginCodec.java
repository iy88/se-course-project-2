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
        // Section and practice origins use the indexed section column. Material origins retain their
        // verified source section inside the immutable JSON snapshot.
        putUuid(root, origin.type() == QaPorts.OriginType.MATERIAL ? "sourceSectionId" : "sectionId",
                origin.sectionId());
        putUuid(root, "materialVersionId", origin.materialVersionId());
        if (origin.practice() != null) {
            root.set("practice", MAPPER.valueToTree(origin.practice()));
        }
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
        var origin = frozen(session);
        var data = origin.practice();
        return new QaViews.OriginView(origin.type().name(), origin.courseId(), origin.sectionId(),
                origin.materialVersionId(), origin.titleSnapshots(), data == null ? null : data.versionId(),
                data == null ? null : data.questionIndex());
    }

    static QaPorts.OriginSnapshot frozen(QaSessionEntity session) {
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
            var practice = practice(root, type, courseId);
            return new QaPorts.OriginSnapshot(QaPorts.OriginType.valueOf(type), courseId, sectionId,
                    materialVersionId, titleSnapshots, practice);
        } catch (JsonProcessingException | IllegalArgumentException failure) {
            throw new IllegalStateException("Unable to decode QA origin snapshot", failure);
        }
    }

    private static QaPorts.PracticeSnapshot practice(JsonNode root, String type, UUID courseId) {
        if (!"PRACTICE".equals(type)) {
            return null;
        }
        var data = MAPPER.convertValue(root.required("practice"), QaPorts.PracticeSnapshot.class);
        if (data == null || data.publication() == null || !Objects.equals(courseId, data.publication().courseId())
                || data.versionId() == null || data.text() == null || data.text().isBlank()) {
            throw new IllegalArgumentException("Invalid practice origin");
        }
        return data;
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
