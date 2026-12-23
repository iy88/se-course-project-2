package io.github.iy88.project2.qa.bridge;

import io.github.iy88.project2.contracts.course.ModelBudgetPort;
import io.github.iy88.project2.qa.generation.GenerationWorkFailure;
import io.github.iy88.project2.qa.rag.RagException;
import io.github.iy88.project2.qa.rag.RetrievalTarget;
import io.github.iy88.project2.search.embedding.EmbeddingService;
import io.github.iy88.project2.search.embedding.EmbeddingUnavailable;
import io.github.iy88.project2.search.embedding.ModelBudgetDeniedException;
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
        try {
            return embeddings.queryForQa(text, actorId, answerVersionId);
        } catch (EmbeddingUnavailable unavailable) {
            throw embeddingFailure(unavailable);
        } catch (ModelBudgetDeniedException denied) {
            throw budgetFailure(denied);
        }
    }

    private static GenerationWorkFailure embeddingFailure(EmbeddingUnavailable failure) {
        String code = failure.code();
        if ("EMBEDDING_VECTOR_INVALID".equals(code)) {
            return new GenerationWorkFailure(RagException.QUERY_VECTOR_INVALID, false, failure);
        }
        // The retry time comes from local admission before provider dispatch.
        return new GenerationWorkFailure(RagException.QUERY_EMBEDDING_UNAVAILABLE, failure.retryAt() != null,
                failure, failure.retryAt());
    }

    private static GenerationWorkFailure budgetFailure(ModelBudgetDeniedException failure) {
        if (!(failure.decision() instanceof ModelBudgetPort.Denied denied)) {
            return new GenerationWorkFailure(RagException.QUERY_EMBEDDING_UNAVAILABLE, false, failure);
        }
        return switch (denied.reason()) {
            case BUDGET_EXCEEDED -> new GenerationWorkFailure("MODEL_BUDGET_EXCEEDED", false, failure);
            case BUDGET_CONCURRENCY_LIMITED -> new GenerationWorkFailure("MODEL_BUDGET_CONCURRENCY_LIMITED",
                    true, failure, denied.retryAt());
        };
    }

    @Override
    public RetrievalTarget target() {
        var settings = embeddings.settings();
        return new RetrievalTarget(settings.model(), settings.dimensions(), settings.generation());
    }
}
