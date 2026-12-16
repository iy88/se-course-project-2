package io.github.iy88.project2.search.index;

import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyInt;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.mockito.Mockito.when;

import io.github.iy88.project2.contracts.course.CoursePorts;
import io.github.iy88.project2.contracts.course.MaterialPorts;
import io.github.iy88.project2.contracts.course.PublicationPort;
import io.github.iy88.project2.search.embedding.EmbeddingService;
import io.github.iy88.project2.search.embedding.EmbeddingSettings;
import java.util.List;
import java.util.UUID;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.ObjectProvider;

class IndexExecutorRecoveryTest {
    private static final UUID RECOVERY = UUID.randomUUID();

    @Test
    void anExecutionThatOutlivedItsRecoveryEpochCallsNoModelAndWritesNothing() {
        IndexExecutionStore store = mock(IndexExecutionStore.class);
        var attempt = new IndexAttempt(PublicationPort.Kind.COURSE, UUID.randomUUID(), UUID.randomUUID(), 1, 1,
                "sha256:recovery", null, null, null, "RUNNING", null, null, null, null, null, null, null, null, null);
        EmbeddingService embedding = mock(EmbeddingService.class);
        ProjectionWriter writer = mock(ProjectionWriter.class);
        SnapshotStore snapshots = mock(SnapshotStore.class);
        when(store.isCurrentRecovery(RECOVERY)).thenReturn(false);

        executor(attempt, store, embedding, writer, snapshots)
                .execute(new IndexExecutionStore.Claim(attempt, RECOVERY));

        verify(store).isCurrentRecovery(RECOVERY);
        verify(embedding, never()).embed(any(), any(), any(), any(), any(), any());
        verifyNoInteractions(writer, snapshots);
        verify(store, never()).markVerified(any(), any(), anyInt());
        verify(store, never()).markRetryable(any(), any(), any());
        verify(store, never()).markExhausted(any(), any());
        verify(store, never()).markSuperseded(any(), any());
        verify(store, never()).enqueueCleanup(any(), any());
    }

    @SuppressWarnings("unchecked")
    private static IndexExecutor executor(IndexAttempt attempt, IndexExecutionStore store,
            EmbeddingService embedding, ProjectionWriter writer, SnapshotStore snapshots) {
        CoursePorts courses = mock(CoursePorts.class);
        when(courses.frozenForIndex(any())).thenReturn(new CoursePorts.FrozenCourse(
                new CoursePorts.ActiveCourseIdentity(attempt.subjectId(), attempt.candidateId(), 1), "课程", "简介",
                1, attempt.inputDigest(), null, List.of()));
        ObjectProvider<CoursePorts> courseProvider = mock(ObjectProvider.class);
        when(courseProvider.getIfAvailable()).thenReturn(courses);
        var settings = new EmbeddingSettings("dashscope", "model", 3, 1000, "rag-chunks-gtest-", "gtest",
                "rag-chunks-gtest-gtest");
        when(embedding.settings()).thenReturn(settings);
        when(embedding.forActiveGeneration(any())).thenReturn(embedding);
        ObjectProvider<EmbeddingService> embeddingProvider = mock(ObjectProvider.class);
        when(embeddingProvider.getIfAvailable()).thenReturn(embedding);
        IndexGenerationStore generations = mock(IndexGenerationStore.class);
        when(generations.ensure(any())).thenReturn(new IndexGeneration("gtest", "model", 3,
                "rag-chunks-gtest-gtest", "ACTIVE"));
        return new IndexExecutor(courseProvider, mock(ObjectProvider.class), embeddingProvider, generations,
                snapshots, writer, store);
    }
}
