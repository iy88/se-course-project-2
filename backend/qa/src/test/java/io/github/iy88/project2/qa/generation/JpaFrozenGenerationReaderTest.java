package io.github.iy88.project2.qa.generation;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

import io.github.iy88.project2.core.security.access.AccessLevel;
import io.github.iy88.project2.qa.QaGenerationOptions;
import io.github.iy88.project2.qa.QaPorts;
import java.time.Instant;
import java.util.List;
import java.util.Optional;
import java.util.UUID;
import org.junit.jupiter.api.Test;

class JpaFrozenGenerationReaderTest {
    private static final Instant NOW = Instant.parse("2026-12-20T00:00:00Z");
    private final QaGenerationRepository generations = mock(QaGenerationRepository.class);
    private final QaGenerationContextRepository contexts = mock(QaGenerationContextRepository.class);
    private final JpaFrozenGenerationReader reader =
            new JpaFrozenGenerationReader(generations, contexts);

    @Test
    void readsGenerationAndOrderedFrozenRefsWithEffectiveRewriteFlag() {
        UUID generationId = UUID.randomUUID();
        UUID sessionId = UUID.randomUUID();
        UUID actorId = UUID.randomUUID();
        UUID questionId = UUID.randomUUID();
        UUID answerId = UUID.randomUUID();
        UUID previousQuestion = UUID.randomUUID();
        UUID previousAnswer = UUID.randomUUID();
        QaGenerationOptions.Resolved options = QaGenerationOptions.resolve(
                new QaGenerationOptions.Request(true, QaGenerationOptions.ThinkingLevel.OFF),
                QaGenerationOptions.Policy.dashScopeVerified());
        QaGenerationEntity generation = QaGenerationEntity.queued(generationId, sessionId, questionId,
                answerId, actorId, AccessLevel.STUDENT, UUID.randomUUID(), "hash", NOW.plusSeconds(60),
                NOW, options);
        when(generations.findById(generationId)).thenReturn(Optional.of(generation));
        when(contexts.findByIdGenerationIdOrderByIdOrdinalAsc(generationId)).thenReturn(List.of(
                new QaGenerationContextEntity(generationId, sessionId, 0, previousQuestion, null),
                new QaGenerationContextEntity(generationId, sessionId, 1, null, previousAnswer),
                new QaGenerationContextEntity(generationId, sessionId, 2, questionId, null)));

        QaPorts.GenerationSnapshot snapshot = reader.findFrozenGeneration(generationId).orElseThrow();

        assertThat(snapshot.generationId()).isEqualTo(generationId);
        assertThat(snapshot.sessionId()).isEqualTo(sessionId);
        assertThat(snapshot.actorId()).isEqualTo(actorId);
        assertThat(snapshot.questionVersionId()).isEqualTo(questionId);
        assertThat(snapshot.answerVersionId()).isEqualTo(answerId);
        assertThat(snapshot.requestedQueryRewriteEnabled()).isTrue();
        assertThat(snapshot.effectiveQueryRewriteEnabled()).isTrue();
        assertThat(snapshot.orderedRefs()).containsExactly(
                QaPorts.MessageRef.user(previousQuestion),
                QaPorts.MessageRef.assistant(previousAnswer),
                QaPorts.MessageRef.user(questionId));
    }

    @Test
    void returnsEmptyForMissingGenerationOrInvalidIdentity() {
        UUID generationId = UUID.randomUUID();
        assertThat(reader.findFrozenGeneration(null)).isEmpty();
        assertThat(reader.findFrozenGeneration(generationId)).isEmpty();

        QaGenerationEntity broken = mock(QaGenerationEntity.class);
        when(broken.id()).thenReturn(generationId);
        when(broken.sessionId()).thenReturn(null);
        when(generations.findById(generationId)).thenReturn(Optional.of(broken));
        assertThat(reader.findFrozenGeneration(generationId)).isEmpty();
    }

    @Test
    void returnsEmptyForNonContiguousOrderOrMismatchedSession() {
        UUID generationId = UUID.randomUUID();
        UUID sessionId = UUID.randomUUID();
        UUID questionId = UUID.randomUUID();
        QaGenerationEntity generation = QaGenerationEntity.queued(generationId, sessionId, questionId,
                UUID.randomUUID(), UUID.randomUUID(), AccessLevel.STUDENT, UUID.randomUUID(), "hash",
                NOW.plusSeconds(60), NOW,
                QaGenerationOptions.resolve(QaGenerationOptions.Request.defaults(),
                        QaGenerationOptions.Policy.providerDefaultOnly()));
        when(generations.findById(generationId)).thenReturn(Optional.of(generation));

        when(contexts.findByIdGenerationIdOrderByIdOrdinalAsc(generationId)).thenReturn(List.of(
                new QaGenerationContextEntity(generationId, sessionId, 0, questionId, null),
                new QaGenerationContextEntity(generationId, sessionId, 2, UUID.randomUUID(), null)));
        assertThat(reader.findFrozenGeneration(generationId)).isEmpty();

        when(contexts.findByIdGenerationIdOrderByIdOrdinalAsc(generationId)).thenReturn(List.of(
                new QaGenerationContextEntity(generationId, UUID.randomUUID(), 0, questionId, null)));
        assertThat(reader.findFrozenGeneration(generationId)).isEmpty();
    }

    @Test
    void returnsEmptyForAmbiguousOrDuplicateContextRows() {
        UUID generationId = UUID.randomUUID();
        UUID sessionId = UUID.randomUUID();
        UUID questionId = UUID.randomUUID();
        UUID answerId = UUID.randomUUID();
        QaGenerationEntity generation = QaGenerationEntity.queued(generationId, sessionId, questionId,
                answerId, UUID.randomUUID(), AccessLevel.STUDENT, UUID.randomUUID(), "hash",
                NOW.plusSeconds(60), NOW,
                QaGenerationOptions.resolve(QaGenerationOptions.Request.defaults(),
                        QaGenerationOptions.Policy.providerDefaultOnly()));
        when(generations.findById(generationId)).thenReturn(Optional.of(generation));

        QaGenerationContextEntity duplicate = mock(QaGenerationContextEntity.class);
        when(duplicate.generationId()).thenReturn(generationId);
        when(duplicate.sessionId()).thenReturn(sessionId);
        when(duplicate.ordinal()).thenReturn(0);
        when(duplicate.questionVersionId()).thenReturn(questionId);
        when(duplicate.answerVersionId()).thenReturn(answerId);
        when(contexts.findByIdGenerationIdOrderByIdOrdinalAsc(generationId))
                .thenReturn(List.of(duplicate));
        assertThat(reader.findFrozenGeneration(generationId)).isEmpty();

        QaGenerationContextEntity second = new QaGenerationContextEntity(generationId, sessionId, 1, questionId, null);
        when(contexts.findByIdGenerationIdOrderByIdOrdinalAsc(generationId))
                .thenReturn(List.of(new QaGenerationContextEntity(generationId, sessionId, 0, questionId, null),
                        second));
        assertThat(reader.findFrozenGeneration(generationId)).isEmpty();
    }
}
