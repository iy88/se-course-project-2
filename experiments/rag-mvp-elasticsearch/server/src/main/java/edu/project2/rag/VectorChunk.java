package edu.project2.rag;

import edu.project2.rag.model.ModelGateway;
import java.util.Arrays;
import java.util.List;
import java.util.Objects;
import org.springframework.jdbc.core.simple.JdbcClient;

record VectorChunk(String id, String title, String section, String body) {
    String material() {
        return RagPrompts.material(title, section, body);
    }

    static void insertAll(JdbcClient jdbc, ModelGateway models, String generation, String model,
            List<VectorChunk> chunks) {
        for (int start = 0; start < chunks.size(); start += ModelGateway.EMBEDDING_BATCH_SIZE) {
            int end = Math.min(chunks.size(), start + ModelGateway.EMBEDDING_BATCH_SIZE);
            var batch = chunks.subList(start, end);
            var vectors = models.embed(batch.stream()
                    .map(chunk -> Objects.requireNonNull(chunk).material()).toList(), false);
            for (int index = 0; index < batch.size(); index++) {
                var chunk = batch.get(index);
                jdbc.sql("""
                        INSERT INTO rag_mvp_chunks
                            (generation, chunk_id, source_title, section_title, body, embedding_model, embedding)
                        VALUES
                            (:generation, :id, :title, :section, :body, :model, :vector)
                        ON CONFLICT (generation, chunk_id) DO NOTHING
                        """)
                        .param("generation", generation).param("id", chunk.id())
                        .param("title", chunk.title()).param("section", chunk.section()).param("body", chunk.body())
                        .param("model", model).param("vector", asVector(vectors.get(index))).update();
            }
        }
    }

    private static String asVector(float[] vector) {
        validate(vector);
        return Arrays.toString(vector);
    }

    static void validate(float[] vector) {
        if (vector.length != ModelGateway.DIMENSIONS) {
            throw new IllegalStateException("Embedding 向量维度不匹配，期望 " + ModelGateway.DIMENSIONS);
        }
        boolean nonZero = false;
        for (float value : vector) {
            if (!Float.isFinite(value)) {
                throw new IllegalStateException("Embedding 包含无效数值。");
            }
            nonZero |= value != 0;
        }
        if (!nonZero) {
            throw new IllegalStateException("Embedding 返回了零向量。");
        }
    }
}
