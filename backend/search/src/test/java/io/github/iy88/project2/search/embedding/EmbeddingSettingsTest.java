package io.github.iy88.project2.search.embedding;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import org.junit.jupiter.api.Test;

class EmbeddingSettingsTest {
    @Test
    void derivesTheGenerationIndexFromTheDeploymentPrefix() {
        var settings = EmbeddingSettings.derive("model-a", 1024, 10_000, "rag-chunks-gdev-");

        assertThat(settings.indexName()).isEqualTo("rag-chunks-gdev-" + settings.generation());
        assertThat(settings.indexName()).matches("rag-chunks-gdev-g[a-f0-9]{16}");
    }

    @Test
    void keepsTheSameGenerationAndNameForTheSameModelAndDimensions() {
        var first = EmbeddingSettings.derive("model-a", 1024, 10_000, "rag-chunks-gdev-");
        var second = EmbeddingSettings.derive("model-a", 1024, 5_000, "rag-chunks-gdev-");
        var changedDimensions = EmbeddingSettings.derive("model-a", 768, 10_000, "rag-chunks-gdev-");

        assertThat(second.generation()).isEqualTo(first.generation());
        assertThat(second.indexName()).isEqualTo(first.indexName());
        assertThat(changedDimensions.generation()).isNotEqualTo(first.generation());
        assertThat(changedDimensions.indexName()).isNotEqualTo(first.indexName());
    }

    @Test
    void rejectsAnInvalidDeploymentPrefix() {
        assertThatThrownBy(() -> EmbeddingSettings.derive(
                "model-a", 1024, 10_000, "rag-chunks-*"))
                .isInstanceOf(IllegalArgumentException.class)
                .hasMessageContaining("ELASTICSEARCH_INDEX_PREFIX");
    }

    @Test
    void rejectsAnIndexNameOutsideTheConfiguredPrefix() {
        assertThatThrownBy(() -> new EmbeddingSettings(
                "dashscope", "model-a", 1024, 10_000, "rag-chunks-gdev-", "gtest",
                "rag-chunks-gprod-gtest"))
                .isInstanceOf(IllegalArgumentException.class)
                .hasMessageContaining("does not match");
    }
}
