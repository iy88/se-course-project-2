package io.github.iy88.project2.statistics;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyCollection;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.mockito.Mockito.when;

import io.github.iy88.project2.contracts.course.LearningPorts;

import java.time.Instant;
import java.util.List;
import java.util.UUID;

import org.junit.jupiter.api.Test;
import org.mockito.ArgumentCaptor;
import org.springframework.beans.factory.ObjectProvider;

class MaterialOpenProjectorTest {
    private final LearningRepository repository = mock(LearningRepository.class);
    private final MaterialOpenCheckpointEntity checkpoint = mock(MaterialOpenCheckpointEntity.class);
    private final LearningPorts.MaterialOpenFacts facts = mock(LearningPorts.MaterialOpenFacts.class);

    @Test
    void missingOptionalProviderIsANoOp() {
        var projector = new MaterialOpenProjector(repository, provider(null));

        assertThat(projector.projectNextBatch()).isEqualTo(new MaterialOpenProjector.BatchResult(false, 0));
        verifyNoInteractions(repository);
    }

    @Test
    void emptyPagePreservesThePersistedCursor() {
        when(repository.lockMaterialOpenCheckpoint()).thenReturn(checkpoint);
        when(checkpoint.materialOpenFeedCursor()).thenReturn("c1");
        when(facts.readCommitted("c1", 200)).thenReturn(new LearningPorts.MaterialOpenPage(List.of(), null));

        assertThat(projector().projectNextBatch()).isEqualTo(new MaterialOpenProjector.BatchResult(false, 0));
        verify(checkpoint, never()).advanceCursor(any(), any());
        verify(repository, never()).insertMaterialOpen(any());
    }

    @Test
    void nonemptyPageWithoutCursorIsRejectedWithoutProjecting() {
        when(repository.lockMaterialOpenCheckpoint()).thenReturn(checkpoint);
        when(checkpoint.materialOpenFeedCursor()).thenReturn("c1");
        when(facts.readCommitted("c1", 200)).thenReturn(new LearningPorts.MaterialOpenPage(
                List.of(materialOpen()), null));

        assertThatThrownBy(() -> projector().projectNextBatch()).isInstanceOf(IllegalStateException.class)
                .hasMessageContaining("without a cursor");
        verify(repository, never()).insertMaterialOpen(any());
        verify(checkpoint, never()).advanceCursor(any(), any());
    }

    @Test
    void nonprogressingNonemptyPageIsRejectedWithoutProjecting() {
        when(repository.lockMaterialOpenCheckpoint()).thenReturn(checkpoint);
        when(checkpoint.materialOpenFeedCursor()).thenReturn("c1");
        when(facts.readCommitted("c1", 200)).thenReturn(new LearningPorts.MaterialOpenPage(
                List.of(materialOpen()), "c1"));

        assertThatThrownBy(() -> projector().projectNextBatch()).isInstanceOf(IllegalStateException.class)
                .hasMessageContaining("without advancing the cursor");
        verify(repository, never()).insertMaterialOpen(any());
        verify(checkpoint, never()).advanceCursor(any(), any());
    }

    @Test
    void projectsOnlyNewEventIdsAndAdvancesTheCheckpoint() {
        var existing = materialOpen();
        var fresh = materialOpen();
        when(repository.lockMaterialOpenCheckpoint()).thenReturn(checkpoint);
        when(checkpoint.materialOpenFeedCursor()).thenReturn("c1");
        when(facts.readCommitted("c1", 200)).thenReturn(new LearningPorts.MaterialOpenPage(
                List.of(existing, fresh, existing), "c2"));
        when(repository.materialOpenEventIds(anyCollection())).thenReturn(List.of(existing.eventId()));

        assertThat(projector().projectNextBatch()).isEqualTo(new MaterialOpenProjector.BatchResult(true, 1));

        ArgumentCaptor<MaterialOpenEntity> inserted = ArgumentCaptor.forClass(MaterialOpenEntity.class);
        verify(repository).insertMaterialOpen(inserted.capture());
        assertThat(inserted.getValue().eventId()).isEqualTo(fresh.eventId());
        verify(checkpoint).advanceCursor(eq("c2"), any(Instant.class));
    }

    private MaterialOpenProjector projector() {
        return new MaterialOpenProjector(repository, provider(facts));
    }

    private static LearningPorts.MaterialOpen materialOpen() {
        return new LearningPorts.MaterialOpen(UUID.randomUUID(), UUID.randomUUID(), UUID.randomUUID(),
                LearningPorts.ActorRole.STUDENT, true, Instant.now(), UUID.randomUUID(), UUID.randomUUID(),
                UUID.randomUUID(), LearningPorts.MaterialSource.DIRECT_LINK, null, null, null);
    }

    @SuppressWarnings("unchecked")
    private static <T> ObjectProvider<T> provider(T value) {
        ObjectProvider<T> provider = mock(ObjectProvider.class);
        when(provider.getIfAvailable()).thenReturn(value);
        return provider;
    }
}
