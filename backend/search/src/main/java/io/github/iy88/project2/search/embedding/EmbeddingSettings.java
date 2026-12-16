package io.github.iy88.project2.search.embedding;

import io.github.iy88.project2.search.ElasticsearchIndexNames;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.util.HexFormat;
import java.util.Objects;

public record EmbeddingSettings(String provider, String model, int dimensions, int callTimeoutMillis,
        String indexPrefix, String generation, String indexName) {
    public EmbeddingSettings {
        Objects.requireNonNull(provider);
        if (model == null || model.isBlank() || dimensions < 1 || callTimeoutMillis < 1
                || callTimeoutMillis > 60_000 || indexPrefix == null || generation == null || indexName == null) {
            throw new IllegalArgumentException("Embedding settings are invalid");
        }
        if (!ElasticsearchIndexNames.forGeneration(indexPrefix, generation).equals(indexName)) {
            throw new IllegalArgumentException("Embedding index name does not match the configured prefix");
        }
    }

    public static EmbeddingSettings derive(String model, int dimensions, int timeoutMillis, String indexPrefix) {
        String generation = "g" + digest(model + ":" + dimensions + ":v1").substring(0, 16);
        String indexName = ElasticsearchIndexNames.forGeneration(indexPrefix, generation);
        return new EmbeddingSettings(
                "dashscope", model, dimensions, timeoutMillis, indexPrefix, generation, indexName);
    }

    private static String digest(String value) {
        try {
            return HexFormat.of().formatHex(MessageDigest.getInstance("SHA-256")
                    .digest(value.getBytes(StandardCharsets.UTF_8)));
        } catch (NoSuchAlgorithmException failure) {
            throw new IllegalStateException(failure);
        }
    }
}
