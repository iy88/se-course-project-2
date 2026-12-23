package io.github.iy88.project2.search.index;

import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.times;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.mockito.Mockito.when;

import io.github.iy88.project2.contracts.course.PublicationPort;
import io.github.iy88.project2.search.SearchProjection;
import java.util.Optional;
import java.util.UUID;
import org.junit.jupiter.api.Test;

class IndexWorkerTest {
    @Test
    void deletesAnExactScopeOnceWithoutUsingASecondDeleteAsVerification() {
        var store = mock(IndexExecutionStore.class);
        var executor = mock(IndexExecutor.class);
        var generations = mock(IndexGenerationStore.class);
        var projection = mock(SearchProjection.class);
        when(generations.indexName("gtest")).thenReturn(Optional.of("index"));
        when(projection.exists("index")).thenReturn(true);
        var cleanup = new IndexExecutionStore.Cleanup("gtest:candidate:1:1", PublicationPort.Kind.COURSE,
                UUID.randomUUID(), UUID.randomUUID(), 1, 2, UUID.randomUUID());
        when(store.claimDue()).thenReturn(Optional.empty());
        when(store.claimCleanup()).thenReturn(Optional.of(cleanup), Optional.empty());
        when(store.cleanupStillSafe(cleanup)).thenReturn(true);
        when(store.isCurrentRecovery(cleanup.recoveryEpoch())).thenReturn(true);
        when(store.renewCleanup(cleanup)).thenReturn(true);

        new IndexWorker(store, executor, projection, generations, mock(IndexWorkScheduler.class), java.time.Clock.systemUTC()).runDue();

        verify(projection, times(1)).deleteScope("index", cleanup.scope());
        verify(store).finishCleanup(cleanup, true, null);
    }

    @Test
    void aStillActiveScopeIsRetriedInsteadOfBeingMarkedDone() {
        var store = mock(IndexExecutionStore.class);
        var executor = mock(IndexExecutor.class);
        var generations = mock(IndexGenerationStore.class);
        var projection = mock(SearchProjection.class);
        var cleanup = new IndexExecutionStore.Cleanup("gtest:candidate:1:1", PublicationPort.Kind.COURSE,
                UUID.randomUUID(), UUID.randomUUID(), 1, 2, UUID.randomUUID());
        when(store.claimDue()).thenReturn(Optional.empty());
        when(store.claimCleanup()).thenReturn(Optional.of(cleanup), Optional.empty());
        when(store.cleanupStillSafe(cleanup)).thenReturn(false);

        new IndexWorker(store, executor, projection, generations, mock(IndexWorkScheduler.class), java.time.Clock.systemUTC()).runDue();

        verify(projection, never()).deleteScope(anyString(), anyString());
        verify(store).finishCleanup(cleanup, false, "SCOPE_STILL_ACTIVE");
        verify(store, never()).finishCleanup(any(), org.mockito.ArgumentMatchers.eq(true), any());
    }

    @Test
    void aScopeIsNotDeletedAfterTheRecoveryEpochOfItsCleanupClaimChanged() {
        var store = mock(IndexExecutionStore.class);
        var executor = mock(IndexExecutor.class);
        var generations = mock(IndexGenerationStore.class);
        var projection = mock(SearchProjection.class);
        var cleanup = new IndexExecutionStore.Cleanup("gtest:candidate:1:1", PublicationPort.Kind.COURSE,
                UUID.randomUUID(), UUID.randomUUID(), 1, 2, UUID.randomUUID());
        when(store.claimDue()).thenReturn(Optional.empty());
        when(store.claimCleanup()).thenReturn(Optional.of(cleanup), Optional.empty());
        when(store.cleanupStillSafe(cleanup)).thenReturn(true);
        when(store.isCurrentRecovery(cleanup.recoveryEpoch())).thenReturn(false);

        new IndexWorker(store, executor, projection, generations, mock(IndexWorkScheduler.class), java.time.Clock.systemUTC()).runDue();

        verify(projection, never()).deleteScope(anyString(), anyString());
        verifyNoInteractions(executor);
    }
}
