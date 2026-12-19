package io.github.iy88.project2.qa.generation;

import io.github.iy88.project2.qa.rag.RagPipeline;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.util.HexFormat;
import java.util.List;
import java.util.Objects;
import java.util.UUID;

/** Stable digests used to verify persisted stage results before they are reused. */
public final class GenerationStageFingerprints {
    private GenerationStageFingerprints() {
    }

    public static String embedding(String question, UUID actorId, UUID answerVersionId) {
        Objects.requireNonNull(actorId, "actorId");
        Objects.requireNonNull(answerVersionId, "answerVersionId");
        return digest("embedding\n" + lengthPrefixed(question) + "\n" + actorId + "\n" + answerVersionId);
    }

    public static String rerank(String question, String embeddingFingerprint,
            List<RagPipeline.RerankCandidate> candidates) {
        Objects.requireNonNull(embeddingFingerprint, "embeddingFingerprint");
        StringBuilder value = new StringBuilder("rerank\n").append(lengthPrefixed(question))
                .append('\n').append(embeddingFingerprint);
        for (RagPipeline.RerankCandidate candidate : candidates) {
            value.append('\n').append(lengthPrefixed(candidate.evidenceId()))
                    .append('\n').append(lengthPrefixed(candidate.title()))
                    .append('\n').append(lengthPrefixed(candidate.text()));
        }
        return digest(value.toString());
    }

    public static String generate(UUID generationId, long stageRevision, int executionEpoch,
            long finalBatchNo) {
        Objects.requireNonNull(generationId, "generationId");
        return digest("generate\n" + generationId + "\n" + stageRevision + "\n"
                + executionEpoch + "\n" + finalBatchNo);
    }

    public static String digest(String value) {
        try {
            return HexFormat.of().formatHex(
                    MessageDigest.getInstance("SHA-256").digest(value.getBytes(StandardCharsets.UTF_8)));
        } catch (NoSuchAlgorithmException missing) {
            throw new IllegalStateException("SHA-256 is unavailable", missing);
        }
    }

    private static String lengthPrefixed(String value) {
        String safe = value == null ? "" : value;
        return safe.length() + ":" + safe;
    }
}
