package io.github.iy88.project2.search.index;

import io.github.iy88.project2.contracts.course.PublicationPort;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.util.HexFormat;
import java.util.LinkedHashMap;
import java.util.Map;
import java.util.UUID;

public record IndexDocument(String chunkKey, String documentKind, UUID courseId, UUID contentId,
        UUID sectionId, UUID materialId, UUID materialVersionId, UUID fileId, String title, String body,
        String sectionTitle, String sourceKind, String sourceLocator, String embeddingText,
        Map<String, Object> locator) {

    public String documentId(String generation, String scope) {
        return digest(generation + "|" + scope + "|" + documentKind + "|" + chunkKey);
    }

    public String inputHash() {
        return digest(embeddingText());
    }

    public Map<String, Object> fields(IndexAttempt attempt, String generation, String scope, float[] vector) {
        Map<String, Object> fields = new LinkedHashMap<>();
        fields.put("document_kind", documentKind);
        fields.put("chunk_id", chunkKey);
        fields.put("scope_key", scope);
        fields.put("build_attempt", attempt.attempt());
        fields.put("model_generation", generation);
        fields.put("subject_id", attempt.subjectId().toString());
        fields.put("candidate_id", attempt.candidateId().toString());
        fields.put("publication_epoch", attempt.publicationEpoch());
        put(fields, "course_id", courseId);
        put(fields, "content_id", contentId);
        put(fields, "section_id", sectionId);
        put(fields, "material_id", materialId);
        put(fields, "material_version_id", materialVersionId);
        put(fields, "file_id", fileId);
        fields.put("title", title);
        fields.put("body", body);
        fields.put("section", sectionTitle == null ? "" : sectionTitle);
        fields.put("source_kind", sourceKind);
        fields.put("source_locator", sourceLocator);
        fields.put("document_digest", inputHash());
        fields.put("embedding", vector);
        return fields;
    }

    private static void put(Map<String, Object> fields, String name, UUID value) {
        if (value != null) {
            fields.put(name, value.toString());
        }
    }

    static String digest(String value) {
        try {
            return HexFormat.of().formatHex(MessageDigest.getInstance("SHA-256")
                    .digest(value.getBytes(StandardCharsets.UTF_8)));
        } catch (NoSuchAlgorithmException failure) {
            throw new IllegalStateException(failure);
        }
    }

    static String kind(PublicationPort.Kind kind, String projection) {
        return kind.name() + "_" + projection;
    }
}
