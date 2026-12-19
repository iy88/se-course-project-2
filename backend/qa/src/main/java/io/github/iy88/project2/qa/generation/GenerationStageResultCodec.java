package io.github.iy88.project2.qa.generation;

import com.fasterxml.jackson.core.JsonProcessingException;
import com.fasterxml.jackson.databind.DeserializationFeature;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.json.JsonMapper;
import io.github.iy88.project2.contracts.course.EvidenceSearchPort.CandidateRef;
import java.util.List;
import java.util.Objects;

/** Encodes non-text stage results (query vectors and rerank scores) for PostgreSQL JSONB. */
public final class GenerationStageResultCodec {
    public record QueryEmbedding(String fingerprint, float[] vector) {
        public QueryEmbedding {
            Objects.requireNonNull(fingerprint, "fingerprint");
            if (vector == null) {
                throw new IllegalArgumentException("vector is required");
            }
            vector = vector.clone();
        }

        @Override
        public float[] vector() {
            return vector.clone();
        }
    }

    public record Score(String evidenceId, double score) { }

    public record Rerank(String fingerprint, String embeddingFingerprint,
            List<CandidateRef> candidates, List<Score> scores) {
        public Rerank {
            Objects.requireNonNull(fingerprint, "fingerprint");
            Objects.requireNonNull(embeddingFingerprint, "embeddingFingerprint");
            candidates = candidates == null ? List.of() : List.copyOf(candidates);
            scores = scores == null ? List.of() : List.copyOf(scores);
        }

        public Rerank(String fingerprint, String embeddingFingerprint, List<Score> scores) {
            this(fingerprint, embeddingFingerprint, List.of(), scores);
        }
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
