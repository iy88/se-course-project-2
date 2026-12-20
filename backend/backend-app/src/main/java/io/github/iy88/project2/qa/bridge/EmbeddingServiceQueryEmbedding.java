package io.github.iy88.project2.qa.bridge;

import io.github.iy88.project2.search.embedding.EmbeddingService;
import io.github.iy88.project2.qa.rag.RetrievalTarget;
import java.util.Objects;
import java.util.UUID;

/** Production adapter that routes QA query vectors through the shared embedding service. */
public final class EmbeddingServiceQueryEmbedding implements QaQueryEmbedding {
    private final EmbeddingService embeddings;

    public EmbeddingServiceQueryEmbedding(EmbeddingService embeddings) {
        this.embeddings = Objects.requireNonNull(embeddings, "embeddings");
    }

    @Override
    public float[] embed(String text, UUID actorId, UUID answerVersionId) {
        return embeddings.queryForQa(text, actorId, answerVersionId);
    }

    @Override
    public RetrievalTarget target() {
        var settings = embeddings.settings();
        return new RetrievalTarget(settings.model(), settings.dimensions(), settings.generation());
    }
}
