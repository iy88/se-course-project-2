package io.github.iy88.project2.search.index;

import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

import io.github.iy88.project2.contracts.course.CoursePorts;
import io.github.iy88.project2.contracts.course.MaterialPorts;
import io.github.iy88.project2.contracts.course.PublicationPort;
import io.github.iy88.project2.search.SearchFailure;
import io.github.iy88.project2.search.embedding.EmbeddingService;
import io.github.iy88.project2.search.embedding.EmbeddingSettings;
import java.time.Duration;
import java.util.UUID;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.ObjectProvider;

class IndexExecutorRetryTest {
    @Test
    void retriesAfterFiveThirtyAndOneHundredTwentySecondsThenExhausts() {
        for (int attemptNumber = 1; attemptNumber <= 3; attemptNumber++) {
            var store = mock(IndexExecutionStore.class);
            var attempt = attempt(attemptNumber);
            var claim = new IndexExecutionStore.Claim(attempt, UUID.randomUUID());
            executor(store).execute(claim);
            verify(store).markRetryable(eq(claim), eq("INDEX_DEPENDENCY_UNAVAILABLE"),
                    eq(switch (attemptNumber) {
                        case 1 -> Duration.ofSeconds(5);
                        case 2 -> Duration.ofSeconds(30);
                        default -> Duration.ofSeconds(120);
                    }));
        }
        var store = mock(IndexExecutionStore.class);
        var attempt = attempt(4);
        var claim = new IndexExecutionStore.Claim(attempt, UUID.randomUUID());
        executor(store).execute(claim);
        verify(store).markExhausted(claim, "INDEX_DEPENDENCY_UNAVAILABLE");
    }

    @SuppressWarnings("unchecked")
    private static IndexExecutor executor(IndexExecutionStore store) {
        CoursePorts courses = mock(CoursePorts.class);
        when(courses.frozenForIndex(any())).thenThrow(new SearchFailure(
                SearchFailure.Kind.UNAVAILABLE, "synthetic"));
        ObjectProvider<CoursePorts> courseProvider = mock(ObjectProvider.class);
        when(courseProvider.getIfAvailable()).thenReturn(courses);
        ObjectProvider<MaterialPorts> materialProvider = mock(ObjectProvider.class);
        EmbeddingService embedding = mock(EmbeddingService.class);
        when(embedding.settings()).thenReturn(new EmbeddingSettings("dashscope", "model", 3, 1000,
                "rag-chunks-gtest-", "gtest", "rag-chunks-gtest-gtest"));
        when(embedding.forActiveGeneration(any())).thenReturn(embedding);
        ObjectProvider<EmbeddingService> embeddingProvider = mock(ObjectProvider.class);
        when(embeddingProvider.getIfAvailable()).thenReturn(embedding);
        IndexGenerationStore generations = mock(IndexGenerationStore.class);
        when(generations.ensure(any())).thenReturn(new IndexGeneration("gtest", "model", 3,
                "rag-chunks-gtest-gtest", "ACTIVE"));
        return new IndexExecutor(courseProvider, materialProvider, embeddingProvider, generations,
                mock(SnapshotStore.class), mock(ProjectionWriter.class), store);
    }

    private static IndexAttempt attempt(int attempt) {
        return new IndexAttempt(PublicationPort.Kind.COURSE, UUID.randomUUID(), UUID.randomUUID(), 1, attempt,
                "sha256:input", null, null, null, "RUNNING", null, null, null, null, null, null, null, null, null);
    }
}
