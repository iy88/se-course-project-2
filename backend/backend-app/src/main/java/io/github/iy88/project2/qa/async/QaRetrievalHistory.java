package io.github.iy88.project2.qa.async;

import io.github.iy88.project2.contracts.course.EvidenceSearchPort;
import io.github.iy88.project2.qa.QaPorts;
import io.github.iy88.project2.qa.bridge.QaQueryEmbedding;
import io.github.iy88.project2.qa.generation.GenerationWorkFailure;
import io.github.iy88.project2.qa.rag.HistoryVector;
import io.github.iy88.project2.qa.rag.RagException;
import io.github.iy88.project2.qa.rag.RetrievalTarget;
import java.time.Instant;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;

/** Resolves embedding/index bindings and bounded same-branch history query vectors. */
final class QaRetrievalHistory {
    private static final int MAX_HISTORY_TURNS = 2;

    private QaRetrievalHistory() {
    }

    static RetrievalTarget resolveTarget(EvidenceSearchPort search, QaQueryEmbedding queryEmbedding) {
        RetrievalTarget active = RetrievalTarget.from(search.activeEmbeddingTarget());
        RetrievalTarget query = queryEmbedding == null ? null : queryEmbedding.target();
        if (active != null && query != null && !active.equals(query)) {
            return null;
        }
        return active != null ? active : query;
    }

    static RetrievalTarget embeddingTarget(EvidenceSearchPort search, QaQueryEmbedding queryEmbedding) {
        RetrievalTarget active = RetrievalTarget.from(search.activeEmbeddingTarget());
        RetrievalTarget query = queryEmbedding == null ? null : queryEmbedding.target();
        if (active != null && query != null && !active.equals(query)) {
            throw new GenerationWorkFailure(RagException.QUERY_VECTOR_INVALID, false);
        }
        return active != null ? active : query;
    }

    static String targetProfile(RetrievalTarget target) {
        return target == null ? "" : target.model() + ":" + target.dimensions() + ":"
                + target.indexGeneration();
    }

    static List<HistoryVector> historyVectors(QaStageClaim claim, QaPorts.FrozenPath path,
            String question, RetrievalTarget target, QaQueryEmbedding queryEmbedding,
            Instant deadline, QaStageGuard guard) {
        if (target == null || queryEmbedding == null) {
            return List.of();
        }
        List<String> texts = historyUserTexts(path, question);
        List<HistoryVector> vectors = new ArrayList<>(texts.size());
        QaPorts.DependencySet dependencies = QaStageSupport.dependencies(claim, path);
        for (String text : texts) {
            guard.checkDeadline(deadline);
            guard.refreshAndValidate(claim, dependencies, null);
            guard.checkDeadline(deadline);
            float[] vector;
            try {
                vector = queryEmbedding.embed(text, claim.actorId(), claim.answerVersionId());
            } catch (GenerationWorkFailure failure) {
                throw failure;
            } catch (RuntimeException failure) {
                throw new GenerationWorkFailure(RagException.QUERY_VECTOR_INVALID, false, failure);
            }
            try {
                vectors.add(new HistoryVector(text, vector, target));
            } catch (IllegalArgumentException invalid) {
                throw new GenerationWorkFailure(RagException.QUERY_VECTOR_INVALID, false, invalid);
            }
        }
        return List.copyOf(vectors);
    }

    private static List<String> historyUserTexts(QaPorts.FrozenPath path, String question) {
        List<QaPorts.FrozenMessage> ordered = path.orderedMessages() == null
                ? List.of() : path.orderedMessages();
        int current = -1;
        for (int index = ordered.size() - 1; index >= 0; index--) {
            QaPorts.FrozenMessage message = ordered.get(index);
            if (message != null && "USER".equalsIgnoreCase(message.role())) {
                current = index;
                break;
            }
        }
        if (current < 0) {
            return List.of();
        }
        List<String> texts = new ArrayList<>();
        for (int index = current - 1; index >= 0 && texts.size() < MAX_HISTORY_TURNS; index--) {
            QaPorts.FrozenMessage message = ordered.get(index);
            if (message == null || message.text() == null || message.text().isBlank()) {
                continue;
            }
            String role = message.role() == null ? "" : message.role().toLowerCase(Locale.ROOT);
            if ("user".equals(role)) {
                texts.add(message.text());
            }
        }
        java.util.Collections.reverse(texts);
        return List.copyOf(texts);
    }
}
