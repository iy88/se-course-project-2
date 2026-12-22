package io.github.iy88.project2.qa.generation;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

import io.github.iy88.project2.core.security.access.AccessLevel;
import io.github.iy88.project2.qa.QaGenerationOptions;
import io.github.iy88.project2.qa.QaViews;
import java.time.Instant;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.UUID;
import org.junit.jupiter.api.Test;

class JpaGenerationOptionsReaderTest {
    private static final Instant NOW = Instant.parse("2026-12-08T00:00:00Z");

    @Test
    void readsFrozenOptionsByGenerationAndAnswerAndProjectsCapabilities() {
        QaGenerationRepository repository = mock(QaGenerationRepository.class);
        QaGenerationOptions.Policy policy = QaGenerationOptions.Policy.dashScopeVerified();
        JpaGenerationOptionsReader reader = new JpaGenerationOptionsReader(repository, policy);
        QaGenerationOptions.Resolved resolved = QaGenerationOptions.resolve(
                new QaGenerationOptions.Request(true, QaGenerationOptions.ThinkingLevel.OFF), policy);
        UUID generationId = UUID.randomUUID();
        UUID answerId = UUID.randomUUID();
        QaGenerationEntity entity = QaGenerationEntity.queued(generationId, UUID.randomUUID(),
                UUID.randomUUID(), answerId, UUID.randomUUID(), AccessLevel.STUDENT, UUID.randomUUID(),
                "hash", NOW.plusSeconds(60), NOW, resolved);
        when(repository.findById(generationId)).thenReturn(Optional.of(entity));
        when(repository.findByAnswerVersionId(answerId)).thenReturn(Optional.of(entity));
        when(repository.findByAnswerVersionIdIn(List.of(answerId))).thenReturn(List.of(entity));

        assertThat(reader.findResolvedByGeneration(generationId)).contains(resolved);
        QaViews.GenerationOptionsView view = reader.readByAnswer(answerId).orElseThrow();
        assertThat(view.requested().queryRewriteEnabled()).isTrue();
        assertThat(view.requested().thinkingLevel()).isEqualTo("OFF");
        assertThat(view.effective().thinkingLevel()).isEqualTo("OFF");
        assertThat(reader.readByAnswers(List.of(answerId))).isEqualTo(Map.of(answerId, view));
        assertThat(reader.capabilities().supportedThinkingLevels()).containsExactly("OFF", "LOW", "MEDIUM", "HIGH");
        assertThat(reader.resolve(new QaGenerationOptions.Request(false, QaGenerationOptions.ThinkingLevel.OFF))
                .effective().thinkingLevel()).isEqualTo("OFF");
        assertThat(reader.findResolvedByGeneration(null)).isEmpty();
        assertThat(reader.readByAnswer(null)).isEmpty();
        assertThat(reader.readByAnswers(List.of())).isEmpty();
    }

    @Test
    void legacyEntityFactoryUsesDefaultFrozenConfiguration() {
        QaGenerationEntity entity = QaGenerationEntity.queued(UUID.randomUUID(), UUID.randomUUID(),
                UUID.randomUUID(), UUID.randomUUID(), UUID.randomUUID(), AccessLevel.STUDENT,
                UUID.randomUUID(), "hash", NOW.plusSeconds(60), NOW);

        assertThat(entity.generationOptions().defaultFreeze()).isTrue();
        assertThat(entity.generationOptions().effective().thinkingLevel())
                .isEqualTo(QaGenerationOptions.PROVIDER_DEFAULT);
    }
}
