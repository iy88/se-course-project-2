package io.github.iy88.project2.search.index;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyInt;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.mockito.Mockito.when;

import io.github.iy88.project2.contracts.course.CoursePorts;
import io.github.iy88.project2.contracts.course.MaterialPorts;
import io.github.iy88.project2.contracts.course.PublicationPort;
import io.github.iy88.project2.core.async.runtime.GuardedWork;
import io.github.iy88.project2.search.SearchProjection;
import io.github.iy88.project2.search.embedding.EmbeddingService;
import io.github.iy88.project2.search.embedding.EmbeddingSettings;
import java.time.Duration;
import java.util.List;
import java.util.Optional;
import java.util.UUID;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;
import org.junit.jupiter.api.Test;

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

    @Test
    void aProjectionReturningAfterGuardTimeoutCanOnlyQueueCleanupForItsOwnScope() throws Exception {
        var store = mock(IndexExecutionStore.class);
        var attempt = new IndexAttempt(PublicationPort.Kind.COURSE, UUID.randomUUID(), UUID.randomUUID(), 1, 1,
                "sha256:late", null, null, null, "RUNNING", null, null, null, null, null, null, null, null, null);
        var claim = new IndexExecutionStore.Claim(attempt, RECOVERY);
        var embedding = mock(EmbeddingService.class);
        var snapshots = mock(SnapshotStore.class);
        var writer = mock(ProjectionWriter.class);
        var executor = executor(attempt, store, embedding, writer, snapshots);
        var scope = IndexDocumentBuilder.scope(attempt, "gtest");
        var release = new CountDownLatch(1);
        var interrupted = new CountDownLatch(1);
        var finished = new CountDownLatch(1);
        when(store.isCurrentRecovery(RECOVERY)).thenReturn(true);
        when(store.beginProjection(claim, scope)).thenReturn(true);
        when(snapshots.find(any(), anyString(), anyString(), any())).thenReturn(Optional.of(List.of(new float[3])));
        when(writer.write(any(), anyString(), anyString(), anyInt(), anyString(), any(), any(), any()))
                .thenAnswer(invocation -> {
                    IndexWorkerSchedulingTest.stallUntilReleased(release, interrupted);
                    return new SearchProjection.Manifest(1, "sha256:late", 1);
                });
        var guard = new GuardedWork(2, Duration.ofMillis(350));
        try {
            assertThatThrownBy(() -> guard.run(() -> {
                try {
                    executor.execute(claim);
                    return null;
                } finally {
                    finished.countDown();
                }
            })).isInstanceOf(GuardedWork.Unavailable.class);
            assertThat(interrupted.await(5, TimeUnit.SECONDS)).isTrue();
        } finally {
            release.countDown();
        }
        assertThat(finished.await(5, TimeUnit.SECONDS)).isTrue();
        verify(store).cleanUpLateProjection(claim, scope);
        verify(store, never()).markVerified(any(), any(), anyInt());
        verify(store, never()).markRetryable(any(), any(), any());
        verify(store, never()).markExhausted(any(), any());
    }

    @SuppressWarnings("unchecked")
    private static IndexExecutor executor(IndexAttempt attempt, IndexExecutionStore store,
            EmbeddingService embedding, ProjectionWriter writer, SnapshotStore snapshots) {
        CoursePorts courses = mock(CoursePorts.class);
        when(courses.frozenForIndex(any())).thenReturn(new CoursePorts.FrozenCourse(
                new CoursePorts.ActiveCourseIdentity(attempt.subjectId(), attempt.candidateId(), 1), "课程", "简介",
                1, attempt.inputDigest(), null, List.of()));
        var settings = new EmbeddingSettings("dashscope", "model", 3, 1000, "rag-chunks-gtest-", "gtest",
                "rag-chunks-gtest-gtest");
        when(embedding.settings()).thenReturn(settings);
        when(embedding.forActiveGeneration(any())).thenReturn(embedding);
        IndexGenerationStore generations = mock(IndexGenerationStore.class);
        when(generations.ensure(any())).thenReturn(new IndexGeneration("gtest", "model", 3,
                "rag-chunks-gtest-gtest", "ACTIVE"));
        return new IndexExecutor(courses, mock(MaterialPorts.class), embedding, generations,
                snapshots, writer, store);
    }
}
