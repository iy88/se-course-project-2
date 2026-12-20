package io.github.iy88.project2.qa.generation;

import io.github.iy88.project2.qa.rag.RagPipeline;
import io.github.iy88.project2.qa.QaPorts;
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

    public static String embedding(String question, UUID actorId, UUID answerVersionId,
            String planFingerprint, List<String> queries, String targetProfile) {
        Objects.requireNonNull(actorId, "actorId");
        Objects.requireNonNull(answerVersionId, "answerVersionId");
        Objects.requireNonNull(planFingerprint, "planFingerprint");
        StringBuilder value = new StringBuilder("embedding-v2\n").append(lengthPrefixed(question))
                .append('\n').append(actorId).append('\n').append(answerVersionId).append('\n')
                .append(lengthPrefixed(planFingerprint)).append('\n')
                .append(lengthPrefixed(targetProfile));
        for (String query : queries == null ? List.<String>of() : queries) {
            value.append('\n').append(lengthPrefixed(query));
        }
        return digest(value.toString());
    }

    public static String plan(UUID generationId, String question, long historyRevision,
            List<QaPorts.MessageRef> orderedRefs, String profile) {
        Objects.requireNonNull(generationId, "generationId");
        StringBuilder value = new StringBuilder("plan\n").append(generationId).append('\n')
                .append(lengthPrefixed(question)).append('\n').append(historyRevision).append('\n')
                .append(lengthPrefixed(profile));
        for (QaPorts.MessageRef ref : orderedRefs == null ? List.<QaPorts.MessageRef>of() : orderedRefs) {
            value.append('\n').append(lengthPrefixed(ref.role())).append('\n')
                    .append(lengthPrefixed(ref.versionId() == null ? "" : ref.versionId().toString()));
        }
        return digest(value.toString());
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
