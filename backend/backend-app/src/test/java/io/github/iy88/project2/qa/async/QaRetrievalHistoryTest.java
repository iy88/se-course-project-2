package io.github.iy88.project2.qa.async;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.Mockito.mock;

import io.github.iy88.project2.contracts.course.EvidenceSearchPort;
import io.github.iy88.project2.core.security.access.AccessLevel;
import io.github.iy88.project2.qa.QaGenerationOptions;
import io.github.iy88.project2.qa.QaPorts;
import io.github.iy88.project2.qa.bridge.QaQueryEmbedding;
import io.github.iy88.project2.qa.generation.GenerationStage;
import io.github.iy88.project2.qa.generation.GenerationWorkFailure;
import io.github.iy88.project2.qa.rag.HistoryVector;
import io.github.iy88.project2.qa.rag.RagException;
import io.github.iy88.project2.qa.rag.RetrievalTarget;
import java.time.Instant;
import java.util.ArrayList;
import java.util.List;
import java.util.Set;
import java.util.UUID;
import org.junit.jupiter.api.Test;

class QaRetrievalHistoryTest {
    private static final Instant NOW = Instant.parse("2026-12-08T00:00:00Z");
    private static final RetrievalTarget TARGET = new RetrievalTarget("embed", 3, "gen-1");

    @Test
    void resolvesOnlyMatchingEmbeddingAndIndexTargets() {
        EvidenceSearchPort search = mock(EvidenceSearchPort.class);
        QaQueryEmbedding embedding = new QaQueryEmbedding() {
            @Override
            public float[] embed(String text, UUID actorId, UUID answerVersionId) {
                return new float[] {1f, 0f, 0f};
            }

            @Override
            public RetrievalTarget target() {
                return TARGET;
            }
        };
        whenActive(search, new EvidenceSearchPort.EmbeddingTarget("embed", 3, "gen-1"));
        assertThat(QaRetrievalHistory.resolveTarget(search, embedding)).isEqualTo(TARGET);
        whenActive(search, new EvidenceSearchPort.EmbeddingTarget("embed", 3, "gen-2"));
        assertThat(QaRetrievalHistory.resolveTarget(search, embedding)).isNull();
        assertThatThrownBy(() -> QaRetrievalHistory.embeddingTarget(search, embedding))
                .isInstanceOfSatisfying(GenerationWorkFailure.class, failure ->
                        assertThat(failure.failureCode()).isEqualTo(RagException.QUERY_VECTOR_INVALID));
        verifyUnbound(search, embedding);
    }

    private static void verifyUnbound(EvidenceSearchPort search, QaQueryEmbedding embedding) {
        whenActive(search, null);
        QaQueryEmbedding unbound = new QaQueryEmbedding() {
            @Override
            public float[] embed(String text, UUID actorId, UUID answerVersionId) {
                return embedding.embed(text, actorId, answerVersionId);
            }
        };
        assertThat(QaRetrievalHistory.resolveTarget(search, unbound)).isNull();
        assertThat(QaRetrievalHistory.embeddingTarget(search, unbound)).isNull();
    }

    private static void whenActive(EvidenceSearchPort search, EvidenceSearchPort.EmbeddingTarget target) {
        org.mockito.Mockito.when(search.activeEmbeddingTarget()).thenReturn(target);
    }

    @Test
    void historyVectorsUseBoundedSameBranchUserTextsAndRequireTarget() {
        List<String> embedded = new ArrayList<>();
        QaQueryEmbedding embedding = new QaQueryEmbedding() {
            @Override
            public float[] embed(String text, UUID actorId, UUID answerVersionId) {
                embedded.add(text);
                return new float[] {0.5f, 0.5f, 0f};
            }
        };
        QaPorts.FrozenPath path = new QaPorts.FrozenPath(UUID.randomUUID(), null, 1L, List.of(
                new QaPorts.FrozenMessage("USER", UUID.randomUUID(), "最早问题", List.of()),
                new QaPorts.FrozenMessage("ASSISTANT", UUID.randomUUID(), "回答", List.of()),
                new QaPorts.FrozenMessage("USER", UUID.randomUUID(), "最近历史", List.of()),
                new QaPorts.FrozenMessage("USER", UUID.randomUUID(), "当前问题", List.of())),
                Set.of(), List.of(), false, false);
        QaStageClaim claim = new QaStageClaim(UUID.randomUUID(), UUID.randomUUID(), UUID.randomUUID(),
                UUID.randomUUID(), UUID.randomUUID(), AccessLevel.STUDENT, UUID.randomUUID(),
                UUID.randomUUID(), UUID.randomUUID(), List.of(), GenerationStage.RERANK, 1L, 1, 1,
                UUID.randomUUID(), 1L, 0L, NOW, NOW.plusSeconds(60), NOW.plusSeconds(30),
                QaGenerationOptions.resolve(QaGenerationOptions.Request.defaults(),
                        QaGenerationOptions.Policy.providerDefaultOnly()));
        QaStageGuard guard = mock(QaStageGuard.class);

        assertThat(QaRetrievalHistory.historyVectors(claim, path, "当前问题", null, embedding, NOW, guard))
                .isEmpty();
        assertThat(embedded).isEmpty();

        List<HistoryVector> vectors = QaRetrievalHistory.historyVectors(claim, path, "当前问题", TARGET,
                embedding, NOW, guard);
        assertThat(embedded).containsExactly("最早问题", "最近历史");
        assertThat(vectors).extracting(HistoryVector::queryText)
                .containsExactly("最早问题", "最近历史");
        assertThat(vectors).allSatisfy(vector -> assertThat(vector.target()).isEqualTo(TARGET));
    }
}
