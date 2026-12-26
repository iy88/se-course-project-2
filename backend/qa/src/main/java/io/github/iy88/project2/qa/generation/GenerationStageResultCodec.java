package io.github.iy88.project2.qa.generation;

import com.fasterxml.jackson.core.JsonProcessingException;
import com.fasterxml.jackson.annotation.JsonInclude;
import com.fasterxml.jackson.databind.DeserializationFeature;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.json.JsonMapper;
import io.github.iy88.project2.contracts.course.EvidenceSearchPort.CandidateRef;
import io.github.iy88.project2.contracts.course.EvidenceSearchPort.SectionRef;
import io.github.iy88.project2.qa.rag.EvidenceSource;
import io.github.iy88.project2.qa.rag.RagPipeline;
import io.github.iy88.project2.qa.rag.RetrievalPlan;
import io.github.iy88.project2.qa.rag.RetrievalTarget;
import java.util.List;
import java.util.Map;
import java.util.Objects;

/** Encodes non-text stage results (query vectors and rerank scores) for PostgreSQL JSONB. */
public final class GenerationStageResultCodec {
    @JsonInclude(JsonInclude.Include.NON_NULL)
    public record QueryEmbedding(String fingerprint, float[] vector,
            List<RagPipeline.QueryVector> queries, String planFingerprint, RetrievalTarget target) {
        public QueryEmbedding {
            Objects.requireNonNull(fingerprint, "fingerprint");
            if (vector == null) {
                throw new IllegalArgumentException("vector is required");
            }
            if (queries == null) {
                throw new IllegalArgumentException("queries are required");
            }
            if (queries.stream().anyMatch(Objects::isNull)) {
                throw new IllegalArgumentException("queries must not contain null entries");
            }
            queries = List.copyOf(queries);
            if (planFingerprint != null && planFingerprint.isBlank()) {
                throw new IllegalArgumentException("planFingerprint must not be blank");
            }
            vector = vector.clone();
        }

        @Override
        public float[] vector() {
            return vector.clone();
        }
    }

    public record Score(String evidenceId, double score) { }

    @JsonInclude(JsonInclude.Include.NON_NULL)
    public record Rerank(String fingerprint, String embeddingFingerprint,
            List<CandidateRef> candidates, List<Score> scores, Map<String, List<EvidenceSource>> sources,
            String planFingerprint, boolean contextualQuery, List<SectionRef> sections) {
        public Rerank(String fingerprint, String embeddingFingerprint, List<CandidateRef> candidates,
                List<Score> scores, Map<String, List<EvidenceSource>> sources,
                String planFingerprint, boolean contextualQuery) {
            this(fingerprint, embeddingFingerprint, candidates, scores, sources, planFingerprint,
                    contextualQuery, List.of());
        }

        public Rerank {
            sections = sections == null ? List.of() : List.copyOf(sections);
            Objects.requireNonNull(fingerprint, "fingerprint");
            Objects.requireNonNull(embeddingFingerprint, "embeddingFingerprint");
            if (candidates == null || scores == null || sources == null) {
                throw new IllegalArgumentException("rerank result is incomplete");
            }
            candidates = List.copyOf(candidates);
            scores = List.copyOf(scores);
            sources = compactSources(sources);
            if (planFingerprint != null && planFingerprint.isBlank()) {
                throw new IllegalArgumentException("planFingerprint must not be blank");
            }
        }

    }

    private static Map<String, List<EvidenceSource>> compactSources(
            Map<String, List<EvidenceSource>> sources) {
        if (sources.isEmpty()) {
            return Map.of();
        }
        java.util.LinkedHashMap<String, List<EvidenceSource>> copy = new java.util.LinkedHashMap<>();
        sources.forEach((key, value) -> {
            if (key == null || key.isBlank()) {
                throw new IllegalArgumentException("A source key must not be blank");
            }
            copy.put(key, value == null ? List.of() : List.copyOf(value));
        });
        return java.util.Collections.unmodifiableMap(copy);
    }

    private final ObjectMapper mapper;

    public GenerationStageResultCodec() {
        this(JsonMapper.builder().enable(DeserializationFeature.FAIL_ON_TRAILING_TOKENS).build());
    }

    public GenerationStageResultCodec(ObjectMapper mapper) {
        this.mapper = Objects.requireNonNull(mapper);
    }

    public String encodeEmbedding(QueryEmbedding result) {
        return write(result);
    }

    public QueryEmbedding decodeEmbedding(String payload) {
        return read(payload, QueryEmbedding.class);
    }

    public String encodeRerank(Rerank result) {
        return write(result);
    }

    public Rerank decodeRerank(String payload) {
        return read(payload, Rerank.class);
    }

    public String encodePlan(RetrievalPlan result) {
        return write(result);
    }

    public RetrievalPlan decodePlan(String payload) {
        return read(payload, RetrievalPlan.class);
    }

    private String write(Object value) {
        try {
            return mapper.writeValueAsString(value);
        } catch (JsonProcessingException failure) {
            throw new IllegalArgumentException("Stage result cannot be encoded", failure);
        }
    }

    private <T> T read(String payload, Class<T> type) {
        if (payload == null || payload.isBlank()) {
            throw new IllegalArgumentException("Stage result is missing");
        }
        try {
            return mapper.readValue(payload, type);
        } catch (JsonProcessingException failure) {
            throw new IllegalArgumentException("Stage result is invalid", failure);
        }
    }
}
