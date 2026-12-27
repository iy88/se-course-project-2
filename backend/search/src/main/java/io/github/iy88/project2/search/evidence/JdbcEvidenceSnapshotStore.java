package io.github.iy88.project2.search.evidence;

import io.github.iy88.project2.contracts.course.EvidenceSearchPort;
import java.util.ArrayList;
import java.util.Collections;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.UUID;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.transaction.annotation.Transactional;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.json.JsonMapper;

/**
 * Reads authoritative text and locators from search_vector_snapshot. The active scope and verified
 * attempt are joined in the same statement so a hit from a retired or pending scope cannot resolve.
 */
public class JdbcEvidenceSnapshotStore implements EvidenceSnapshotStore {
    private static final JsonMapper JSON = JsonMapper.builder().build();
    private static final int BATCH_SIZE = 256;
    private static final String QUERY = """
            SELECT s.subject_id, s.candidate_id, s.publication_epoch, s.model_generation, s.chunk_key,
                   s.title, s.text_content, s.locator::text AS locator_json,
                   s.projection_document::text AS document_json,
                   COALESCE(i.source_revision, 0) AS source_revision
            FROM search_vector_snapshot s
            JOIN search_active_scope a
              ON a.subject_kind = s.kind AND a.subject_id = s.subject_id
             AND a.candidate_id = s.candidate_id AND a.publication_epoch = s.publication_epoch
             AND a.model_generation = s.model_generation
            JOIN search_index_attempt i
              ON i.kind = s.kind AND i.subject_id = s.subject_id
             AND i.candidate_id = s.candidate_id AND i.publication_epoch = s.publication_epoch
             AND i.attempt = a.attempt
            WHERE s.kind = ? AND (s.subject_id, s.candidate_id, s.publication_epoch,
                  s.model_generation, s.chunk_key) IN (%s)
            """;
    private final JdbcTemplate jdbc;

    public JdbcEvidenceSnapshotStore(JdbcTemplate jdbc) {
        this.jdbc = jdbc;
    }

    @Override
    @Transactional(readOnly = true)
    public Optional<Row> findMaterialSnapshot(UUID materialId, UUID materialVersionId,
            long publicationEpoch, String modelGeneration, String chunkKey) {
        Key key = new Key(materialId, materialVersionId, publicationEpoch, modelGeneration, chunkKey);
        return Optional.ofNullable(materialSnapshots(List.of(key)).get(key));
    }

    @Override
    @Transactional(readOnly = true)
    public Map<Key, Row> materialSnapshots(List<Key> keys) {
        Map<Key, Row> result = new HashMap<>();
        raw("MATERIAL", keys).forEach((key, row) -> result.put(key, parseRow(row.title(), row.text(),
                row.locatorJson(), row.documentJson(), row.sourceRevision(), key.subjectId(),
                key.candidateId(), key.chunkKey())));
        return result;
    }

    @Override
    @Transactional(readOnly = true)
    public Optional<EvidenceSearchPort.SectionPassage> findSectionSnapshot(EvidenceSearchPort.SectionRef ref) {
        return Optional.ofNullable(sectionSnapshots(List.of(ref)).get(ref));
    }

    @Override
    @Transactional(readOnly = true)
    public Map<EvidenceSearchPort.SectionRef, EvidenceSearchPort.SectionPassage> sectionSnapshots(
            List<EvidenceSearchPort.SectionRef> refs) {
        var rows = raw("COURSE", refs.stream().map(Key::section).toList());
        Map<EvidenceSearchPort.SectionRef, EvidenceSearchPort.SectionPassage> result = new HashMap<>();
        for (var ref : refs) {
            RawRow row = rows.get(Key.section(ref));
            if (row != null) {
                result.put(ref, sectionPassage(ref, row.documentJson(), row.text()));
            }
        }
        return result;
    }

    static EvidenceSearchPort.SectionPassage sectionPassage(EvidenceSearchPort.SectionRef ref,
            String documentJson, String text) {
        var doc = JSON.readValue(documentJson, io.github.iy88.project2.search.index.IndexDocument.class);
        if (!ref.courseId().equals(doc.courseId()) || !ref.contentId().equals(doc.contentId())
                || !java.util.Objects.equals(ref.sectionId(), doc.sectionId())
                || !ref.chunkKey().equals(doc.chunkKey()) || !ref.kind().equals(doc.documentKind())
                || !text.equals(doc.embeddingText())) {
            throw new IllegalStateException("Course snapshot identity mismatch");
        }
        String title = "SECTION_BODY".equals(ref.kind()) ? doc.sectionTitle() + " · " + doc.title() : doc.title();
        return new EvidenceSearchPort.SectionPassage(ref, title, text);
    }

    private Map<Key, RawRow> raw(String kind, List<Key> requested) {
        List<Key> keys = requested.stream().distinct().toList();
        Map<Key, RawRow> rows = new HashMap<>();
        for (int start = 0; start < keys.size(); start += BATCH_SIZE) {
            List<Key> batch = keys.subList(start, Math.min(start + BATCH_SIZE, keys.size()));
            List<Object> args = new ArrayList<>();
            args.add(kind);
            for (Key key : batch) {
                Collections.addAll(args, key.subjectId(), key.candidateId(), key.publicationEpoch(),
                        key.modelGeneration(), key.chunkKey());
            }
            String tuples = String.join(",", Collections.nCopies(batch.size(), "(?,?,?,?,?)"));
            jdbc.query(QUERY.formatted(tuples), result -> {
                var key = new Key(result.getObject("subject_id", UUID.class), result.getObject("candidate_id", UUID.class),
                        result.getLong("publication_epoch"), result.getString("model_generation"),
                        result.getString("chunk_key"));
                var row = new RawRow(result.getString("title"), result.getString("text_content"),
                        result.getString("locator_json"), result.getString("document_json"),
                        result.getLong("source_revision"));
                if (rows.put(key, row) != null) {
                    throw new IllegalStateException("Snapshot identity is not unique in the active scope");
                }
            }, args.toArray());
        }
        return rows;
    }

    static Row parseRow(String title, String text, String locatorJson, String documentJson,
            long sourceRevision, UUID materialId, UUID materialVersionId, String chunkKey) {
        if (text == null) {
            throw new IllegalStateException("Snapshot text is missing");
        }
        JsonNode locator = parseObject(locatorJson, "locator");
        JsonNode document = parseObject(documentJson, "projection document");
        requireOptionalUuid(document, "material_id", materialId, "material ID");
        requireOptionalUuid(document, "material_version_id", materialVersionId, "material version ID");
        JsonNode documentChunk = document.get("chunk_id");
        if (documentChunk != null && documentChunk.isString()
                && !chunkKey.equals(documentChunk.asText())) {
            throw new IllegalStateException("Snapshot chunk does not match the verified projection");
        }
        UUID fileId = uuid(locator, document, "fileId", "file_id");
        EvidenceSearchPort.Locator rowLocator = new EvidenceSearchPort.Locator(
                textField(locator, "unitRef"), integerField(locator, "start"),
                integerField(locator, "end"));
        List<EvidenceSearchPort.MediaRef> mediaRefs = mediaRefs(locator, document, materialId,
                materialVersionId, fileId, rowLocator);
        return new Row(materialId, materialVersionId, fileId, sourceRevision, chunkKey,
                title == null ? "" : title, text, rowLocator, mediaRefs);
    }

    private static List<EvidenceSearchPort.MediaRef> mediaRefs(JsonNode locator, JsonNode document,
            UUID materialId, UUID materialVersionId, UUID fileId, EvidenceSearchPort.Locator rowLocator) {
        JsonNode array = mediaRefArray(locator, document);
        if (array == null) {
            return List.of();
        }
        List<EvidenceSearchPort.MediaRef> refs = new ArrayList<>();
        for (JsonNode item : array) {
            EvidenceSearchPort.MediaRef ref = mediaRef(item, materialId, materialVersionId, fileId,
                    rowLocator);
            if (ref != null) {
                refs.add(ref);
            }
        }
        return List.copyOf(refs);
    }

    private static JsonNode mediaRefArray(JsonNode locator, JsonNode document) {
        JsonNode array = array(locator, "mediaRefs");
        if (array != null) {
            return array;
        }
        JsonNode nested = document.get("locator");
        if (nested != null && nested.isObject()) {
            array = array(nested, "mediaRefs");
            if (array != null) {
                return array;
            }
        }
        return array(document, "mediaRefs");
    }

    private static EvidenceSearchPort.MediaRef mediaRef(JsonNode item, UUID materialId,
            UUID materialVersionId, UUID fileId, EvidenceSearchPort.Locator rowLocator) {
        if (!item.isObject()) {
            return null;
        }
        UUID mediaId = firstUuid(item, "mediaId", "imageId", "derivativeId");
        String mediaType = textField(item, "mediaType");
        if (mediaId == null || mediaType == null || mediaType.isBlank()) {
            return null;
        }
        UUID refFile = parseUuid(textField(item, "materialFileId"), fileId);
        EvidenceSearchPort.Locator refLocator = new EvidenceSearchPort.Locator(
                textField(item, "unitRef") == null ? rowLocator.unitRef() : textField(item, "unitRef"),
                integerField(item, "start") == null ? rowLocator.start() : integerField(item, "start"),
                integerField(item, "end") == null ? rowLocator.end() : integerField(item, "end"));
        return new EvidenceSearchPort.MediaRef(materialId, materialVersionId, refFile, mediaId,
                mediaType, refLocator);
    }

    private static UUID firstUuid(JsonNode node, String... fields) {
        for (String field : fields) {
            UUID parsed = parseUuid(textField(node, field), null);
            if (parsed != null) {
                return parsed;
            }
        }
        return null;
    }

    private static JsonNode array(JsonNode parent, String field) {
        JsonNode value = parent.get(field);
        return value != null && value.isArray() ? value : null;
    }

    private static JsonNode parseObject(String json, String label) {
        if (json == null || json.isBlank()) {
            throw new IllegalStateException("Snapshot " + label + " is missing");
        }
        JsonNode node = JSON.readTree(json);
        if (node == null || !node.isObject()) {
            throw new IllegalStateException("Snapshot " + label + " is not an object");
        }
        return node;
    }

    private static void requireOptionalUuid(JsonNode document, String field, UUID expected, String label) {
        String value = textField(document, field);
        if (value != null && !value.isBlank()) {
            UUID actual = parseUuid(value, null);
            if (!expected.equals(actual)) {
                throw new IllegalStateException("Snapshot " + label + " does not match the active scope");
            }
        }
    }

    private static UUID uuid(JsonNode locator, JsonNode document, String locatorField, String documentField) {
        String value = textField(locator, locatorField);
        if (value == null || value.isBlank()) {
            value = textField(document, documentField);
        }
        return parseUuid(value, null);
    }

    private static String textField(JsonNode node, String field) {
        JsonNode value = node.get(field);
        return value != null && value.isString() ? value.asText() : null;
    }

    private static Integer integerField(JsonNode node, String field) {
        JsonNode value = node.get(field);
        if (value == null || value.isNull()) {
            return null;
        }
        if (value.isNumber()) {
            return value.asInt();
        }
        if (value.isString() && !value.asText().isBlank()) {
            try {
                return Integer.parseInt(value.asText().trim());
            } catch (NumberFormatException invalid) {
                throw new IllegalStateException("Snapshot locator offset is invalid", invalid);
            }
        }
        return null;
    }

    private static UUID parseUuid(String value, UUID fallback) {
        if (value == null || value.isBlank()) {
            return fallback;
        }
        try {
            return UUID.fromString(value);
        } catch (IllegalArgumentException invalid) {
            return fallback;
        }
    }

    private record RawRow(String title, String text, String locatorJson, String documentJson,
            long sourceRevision) { }
}
