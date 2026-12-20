package io.github.iy88.project2.qa.generation;

import static org.assertj.core.api.Assertions.assertThat;

import io.github.iy88.project2.contracts.course.EvidenceSearchPort.CandidateRef;
import io.github.iy88.project2.qa.QaPorts;
import io.github.iy88.project2.qa.rag.RagPipeline;
import io.github.iy88.project2.qa.rag.RetrievalPlan;
import java.time.Instant;
import java.util.List;
import java.util.UUID;
import org.junit.jupiter.api.Test;

class GenerationStageModelTest {
    private static final Instant NOW = Instant.parse("2026-12-08T00:00:00Z");

    @Test
    void stageEntityDeduplicatesRunCompletionAndFailureTransitions() {
        UUID generationId = UUID.randomUUID();
        UUID taskId = UUID.randomUUID();
        QaGenerationModelStageEntity stage = QaGenerationModelStageEntity.queued(taskId, UUID.randomUUID(),
                generationId, 1, GenerationStage.QUERY_EMBEDDING,
                QaGenerationTopology.MODEL_QUERY_EMBEDDING, 1, NOW);

        assertThat(stage.beginRun(1, NOW.plusSeconds(1))).isTrue();
        assertThat(stage.beginRun(1, NOW.plusSeconds(1))).isFalse();
        assertThat(stage.succeed("fp", "ref", "{\"fingerprint\":\"fp\"}", NOW.plusSeconds(2)))
                .isTrue();
        assertThat(stage.succeed("fp", "ref", null, NOW.plusSeconds(3))).isFalse();
        assertThat(stage.markCompletionApplied(NOW.plusSeconds(4))).isTrue();
        assertThat(stage.markCompletionApplied(NOW.plusSeconds(5))).isFalse();
        assertThat(stage.taskState()).isEqualTo(QaGenerationModelStageEntity.TaskState.SUCCEEDED);
    }

    @Test
    void fingerprintsAreStableAndRerankBindsCandidatesWithoutStoringText() {
        UUID actor = UUID.randomUUID();
        UUID answer = UUID.randomUUID();
        String first = GenerationStageFingerprints.embedding("Explain X", actor, answer);
        String second = GenerationStageFingerprints.embedding("Explain X", actor, answer);
        String changed = GenerationStageFingerprints.embedding("Explain Y", actor, answer);
        assertThat(first).isEqualTo(second).hasSize(64).isNotEqualTo(changed);

        List<RagPipeline.RerankCandidate> candidates = List.of(
                new RagPipeline.RerankCandidate("e1", "Title", "Material body"));
        String rerank = GenerationStageFingerprints.rerank("Explain X", first, candidates);
        String altered = GenerationStageFingerprints.rerank("Explain X", first,
                List.of(new RagPipeline.RerankCandidate("e1", "Title", "Changed body")));
        assertThat(rerank).hasSize(64).isNotEqualTo(altered);
    }

    @Test
    void codecRoundTripsVectorAndRerankScoresOnly() {
        GenerationStageResultCodec codec = new GenerationStageResultCodec();
        GenerationStageResultCodec.QueryEmbedding embedding =
                new GenerationStageResultCodec.QueryEmbedding("fp", new float[] {0.5f, 0.25f});
        String encoded = codec.encodeEmbedding(embedding);
        assertThat(encoded).doesNotContain("Explain");
        assertThat(codec.decodeEmbedding(encoded).vector()).containsExactly(0.5f, 0.25f);

        CandidateRef candidate = new CandidateRef("e1", UUID.randomUUID(), UUID.randomUUID(),
                UUID.randomUUID(), "chunk-e1", "scope-m", "gen-1", 2L, 3L, 1);
        GenerationStageResultCodec.Rerank rerank = new GenerationStageResultCodec.Rerank("rfp", "fp",
                List.of(candidate), List.of(new GenerationStageResultCodec.Score("e1", 0.9)));
        String encodedRerank = codec.encodeRerank(rerank);
        assertThat(encodedRerank).contains("candidates", "chunk-e1", "scope-m", "gen-1")
                .doesNotContain("Title", "Material body");
        GenerationStageResultCodec.Rerank decoded = codec.decodeRerank(encodedRerank);
        assertThat(decoded.scores())
                .containsExactly(new GenerationStageResultCodec.Score("e1", 0.9));
        assertThat(decoded.candidates()).containsExactly(candidate);

        GenerationStageResultCodec.Rerank legacy = new GenerationStageResultCodec.Rerank("rfp", "fp",
                List.of(new GenerationStageResultCodec.Score("e1", 0.9)));
        assertThat(codec.decodeRerank(codec.encodeRerank(legacy)).candidates()).isEmpty();
    }

    @Test
    void planAndBoundEmbeddingFingerprintsBindSameGenerationAndRejectChanges() {
        UUID generation = UUID.randomUUID();
        UUID actor = UUID.randomUUID();
        UUID answer = UUID.randomUUID();
        List<QaPorts.MessageRef> refs = List.of(QaPorts.MessageRef.user(UUID.randomUUID()));
        String plan = GenerationStageFingerprints.plan(generation, "问题", 3L, refs, "model:4:2048:256:15000");
        assertThat(plan).isEqualTo(GenerationStageFingerprints.plan(generation, "问题", 3L, refs,
                "model:4:2048:256:15000")).hasSize(64);
        assertThat(plan).isNotEqualTo(GenerationStageFingerprints.plan(generation, "问题", 4L, refs,
                "model:4:2048:256:15000"));
        assertThat(plan).isNotEqualTo(GenerationStageFingerprints.plan(generation, "问题", 3L, refs,
                "model:4:2048:256:30000"));
        String bound = GenerationStageFingerprints.embedding("问题", actor, answer, plan,
                List.of("问题", "子问题"), "model:3:gen-1");
        assertThat(bound).isNotEqualTo(GenerationStageFingerprints.embedding("问题", actor, answer,
                plan, List.of("问题"), "model:3:gen-1"));
        assertThat(bound).isNotEqualTo(GenerationStageFingerprints.embedding("问题", actor, answer,
                plan, List.of("问题", "子问题"), "model:3:gen-2"));
        assertThat(GenerationStageFingerprints.embedding("问题", actor, answer))
                .isNotEqualTo(bound);
    }

    @Test
    void codecRoundTripsPlanAndDecodesLegacyV84PayloadsWithDefaults() {
        GenerationStageResultCodec codec = new GenerationStageResultCodec();
        RetrievalPlan plan = new RetrievalPlan("fp-plan", List.of(
                new RetrievalPlan.QueryPlan("问题", List.of("事实")),
                new RetrievalPlan.QueryPlan("子问题")), false, null);
        String encoded = codec.encodePlan(plan);
        assertThat(codec.decodePlan(encoded)).isEqualTo(plan);
        RetrievalPlan fallback = new RetrievalPlan("fp-fallback", List.of(
                new RetrievalPlan.QueryPlan("问题")), true, "PLAN_INPUT_LIMIT");
        assertThat(codec.decodePlan(codec.encodePlan(fallback))).isEqualTo(fallback);

        String legacyRerank = "{\"fingerprint\":\"rfp\",\"embeddingFingerprint\":\"efp\","
                + "\"candidates\":[],\"scores\":[{\"evidenceId\":\"e1\",\"score\":0.5}]}";
        GenerationStageResultCodec.Rerank decoded = codec.decodeRerank(legacyRerank);
        assertThat(decoded.sources()).isEmpty();
        assertThat(decoded.planFingerprint()).isNull();
        assertThat(decoded.scores()).containsExactly(new GenerationStageResultCodec.Score("e1", 0.5));
        String legacyEmbedding = "{\"fingerprint\":\"efp\",\"vector\":[0.5,0.25]}";
        GenerationStageResultCodec.QueryEmbedding decodedEmbedding =
                codec.decodeEmbedding(legacyEmbedding);
        assertThat(decodedEmbedding.vector()).containsExactly(0.5f, 0.25f);
        assertThat(decodedEmbedding.queries()).isEmpty();
        assertThat(decodedEmbedding.planFingerprint()).isNull();
        assertThat(decodedEmbedding.target()).isNull();
    }
}
