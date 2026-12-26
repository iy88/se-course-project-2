package io.github.iy88.project2.search.index;

import io.github.iy88.project2.contracts.course.PublicationPort;
import io.github.iy88.project2.search.embedding.EmbeddingSettings;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.transaction.annotation.Transactional;
import tools.jackson.databind.json.JsonMapper;

/** PostgreSQL is the rebuildable vector snapshot; no ANN index is created here. */
public class SnapshotStore {
    private final JdbcTemplate jdbc;
    private final JsonMapper json = JsonMapper.builder().build();

    public SnapshotStore(JdbcTemplate jdbc) {
        this.jdbc = jdbc;
    }

    @Transactional(readOnly = true)
    public Optional<List<float[]>> find(IndexAttempt attempt, String generation, String inputDigest,
            List<SnapshotInput> expected) {
        List<Row> rows = jdbc.query("""
                SELECT chunk_key, text_content, embedding::text AS vector_text
                FROM search_vector_snapshot
                WHERE kind = ? AND subject_id = ? AND candidate_id = ? AND publication_epoch = ?
                  AND model_generation = ? AND input_digest = ?
                """, (row, index) -> new Row(row.getString("chunk_key"), row.getString("text_content"),
                parse(row.getString("vector_text"))),
                attempt.kind().name(), attempt.subjectId(), attempt.candidateId(), attempt.publicationEpoch(),
                generation, inputDigest);
        return matching(rows, expected);
    }

    /** An exercise-only revision changes the publication ID but keeps every embedding input. */
    @Transactional(readOnly = true)
    public Optional<List<float[]>> previousCourse(IndexAttempt next, EmbeddingSettings model,
            List<SnapshotInput> expected) {
        if (next.kind() != PublicationPort.Kind.COURSE || next.expectedPublishedContentId() == null) {
            return Optional.empty();
        }
        var rows = jdbc.query("""
                SELECT s.chunk_key, s.text_content, s.embedding::text AS vector_text
                FROM search_vector_snapshot s
                WHERE s.kind = 'COURSE' AND s.subject_id = ? AND s.candidate_id = ?
                  AND s.model_generation = ? AND s.model_id = ? AND s.vector_dimensions = ?
                  AND EXISTS (
                      SELECT 1 FROM search_index_attempt a
                      WHERE a.kind = s.kind AND a.subject_id = s.subject_id AND a.candidate_id = s.candidate_id
                        AND a.publication_epoch = s.publication_epoch AND a.input_digest = s.input_digest
                        AND a.status = 'VERIFIED' AND a.model_generation = s.model_generation
                        AND a.actual_document_count = ?)
                """, (row, index) -> new Row(row.getString(1), row.getString(2), parse(row.getString(3))),
                next.subjectId(), next.expectedPublishedContentId(), model.generation(), model.model(),
                model.dimensions(), expected.size());
        return matching(rows, expected);
    }

    private static Optional<List<float[]>> matching(List<Row> rows, List<SnapshotInput> expected) {
        if (rows.size() != expected.size()) {
            return Optional.empty();
        }
        Map<String, SnapshotInput> wanted = new LinkedHashMap<>();
        for (SnapshotInput input : expected) {
            wanted.put(input.chunkKey(), input);
        }
        Map<String, float[]> vectors = new LinkedHashMap<>();
        for (Row row : rows) {
            SnapshotInput input = wanted.remove(row.chunkKey());
            if (input == null || !input.text().equals(row.text())) {
                return Optional.empty();
            }
            vectors.put(row.chunkKey(), row.vector());
        }
        if (!wanted.isEmpty()) {
            return Optional.empty();
        }
        List<float[]> ordered = new ArrayList<>(expected.size());
        for (SnapshotInput input : expected) {
            ordered.add(vectors.get(input.chunkKey()));
        }
        return Optional.of(List.copyOf(ordered));
    }

    @Transactional(readOnly = true)
    public List<IndexDocument> documents(IndexAttempt attempt) {
        return jdbc.query("""
                SELECT projection_document FROM search_vector_snapshot
                WHERE kind = ? AND subject_id = ? AND candidate_id = ? AND publication_epoch = ?
                  AND model_generation = ? AND input_digest = ?
                ORDER BY chunk_key
                """, (row, index) -> json.readValue(row.getString(1), IndexDocument.class),
                attempt.kind().name(), attempt.subjectId(), attempt.candidateId(), attempt.publicationEpoch(),
                attempt.modelGeneration(), attempt.inputDigest());
    }

    @Transactional
    public void save(IndexAttempt attempt, String generation, String modelId, int dimensions,
            List<SnapshotInput> inputs, List<float[]> vectors) {
        if (inputs.size() != vectors.size()) {
            throw new IllegalArgumentException("Snapshot chunks and vectors differ");
        }
        for (int index = 0; index < inputs.size(); index++) {
            SnapshotInput input = inputs.get(index);
            float[] vector = vectors.get(index);
            if (vector.length != dimensions) {
                throw new IllegalArgumentException("Snapshot vector dimension differs from configuration");
            }
            jdbc.update("""
                    INSERT INTO search_vector_snapshot
                    (kind, subject_id, candidate_id, publication_epoch, model_generation, chunk_key,
                     input_digest, model_id, vector_dimensions, embedding, title, text_content, locator, projection_document)
                    VALUES (?, ?, ?, ?, ?, ?, ?, ?, ?, ?::vector, ?, ?, ?::jsonb, ?::jsonb)
                    ON CONFLICT (kind, subject_id, candidate_id, publication_epoch, model_generation, chunk_key)
                    DO NOTHING
                    """, attempt.kind().name(), attempt.subjectId(), attempt.candidateId(),
                    attempt.publicationEpoch(), generation, input.chunkKey(), attempt.inputDigest(), modelId,
                    dimensions, literal(vector), input.title(), input.text(),
                    json.writeValueAsString(input.locator()),
                    json.writeValueAsString(input.document()));
        }
    }

    private static String literal(float[] vector) {
        StringBuilder value = new StringBuilder("[");
        for (int index = 0; index < vector.length; index++) {
            if (index > 0) {
                value.append(',');
            }
            value.append(vector[index]);
        }
        return value.append(']').toString();
    }

    private static float[] parse(String literal) {
        String content = literal == null ? "" : literal.trim();
        if (content.startsWith("[") && content.endsWith("]")) {
            content = content.substring(1, content.length() - 1);
        }
        if (content.isBlank()) {
            return new float[0];
        }
        String[] parts = content.split(",");
        float[] vector = new float[parts.length];
        for (int index = 0; index < parts.length; index++) {
            vector[index] = Float.parseFloat(parts[index].trim());
        }
        return vector;
    }

    public record SnapshotInput(String chunkKey, String text, String title, Map<String, Object> locator,
            IndexDocument document) {
        public SnapshotInput {
            locator = Map.copyOf(locator);
            if (document == null) {
                throw new IllegalArgumentException("A projected document is required");
            }
        }
    }

    private record Row(String chunkKey, String text, float[] vector) { }
}
