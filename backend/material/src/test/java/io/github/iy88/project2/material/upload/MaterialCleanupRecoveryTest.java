package io.github.iy88.project2.material.upload;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyInt;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

import io.github.iy88.project2.core.async.outbox.OutboxStore;
import io.github.iy88.project2.material.extraction.MaterialExtractionRepository;
import io.github.iy88.project2.material.tasks.MaterialTasks;

import java.time.Instant;
import java.util.List;
import java.util.Optional;
import java.util.UUID;

import org.junit.jupiter.api.Test;

class MaterialCleanupRecoveryTest {
    private static final UUID OBJECT = UUID.fromString("00000000-0000-4000-8000-000000000004");
    private static final String KEY = "project2/dev/material/original/object";
    private static final String PAYLOAD = OBJECT + ":" + KEY;
    private static final Instant NOW = Instant.parse("2026-12-11T04:25:00Z");

    private final MaterialObjectRepository objects = mock(MaterialObjectRepository.class);
    private final MaterialTasks tasks = mock(MaterialTasks.class);
    private final MaterialCleanupRecovery recovery = new MaterialCleanupRecovery(objects, tasks, 30_000, 120_000);

    @Test
    void dispatchesPendingCleanupWhenNoTaskExists() {
        MaterialObjectEntity object = pending();
        when(objects.find(OBJECT, true)).thenReturn(Optional.of(object));
        when(tasks.latestDispatch(MaterialTasks.CLEANUP_ROUTE, OBJECT)).thenReturn(Optional.empty());

        assertTrue(recovery.recover(OBJECT, NOW));

        verify(tasks).cleanup(OBJECT, KEY, NOW);
    }

    @Test
    void doesNotCreateAnotherDispatchWhileCleanupIsPending() {
        MaterialObjectEntity object = pending();
        when(objects.find(OBJECT, true)).thenReturn(Optional.of(object));
        when(tasks.latestDispatch(MaterialTasks.CLEANUP_ROUTE, OBJECT)).thenReturn(Optional.of(
                new OutboxStore.Dispatch(1, PAYLOAD, "PENDING", null)));

        assertFalse(recovery.recover(OBJECT, NOW));

        verify(tasks, never()).cleanup(any(), any(), any());
        verify(tasks, never()).cleanup(any(), any(), anyInt(), any());
    }

    @Test
    void redispatchesConfirmedCleanupAfterTheDelay() {
        MaterialObjectEntity object = pending();
        when(objects.find(OBJECT, true)).thenReturn(Optional.of(object));
        when(tasks.latestDispatch(MaterialTasks.CLEANUP_ROUTE, OBJECT)).thenReturn(Optional.of(
                new OutboxStore.Dispatch(2, PAYLOAD, "CONFIRMED", NOW.minusSeconds(31))));

        assertTrue(recovery.recover(OBJECT, NOW));

        verify(tasks).cleanup(OBJECT, KEY, 3, NOW);
    }

    @Test
    void skipsRecentlyConfirmedCleanupUntilTheDelayElapses() {
        MaterialObjectEntity object = pending();
        when(objects.find(OBJECT, true)).thenReturn(Optional.of(object));
        when(tasks.latestDispatch(MaterialTasks.CLEANUP_ROUTE, OBJECT)).thenReturn(Optional.of(
                new OutboxStore.Dispatch(2, PAYLOAD, "CONFIRMED", NOW.minusSeconds(29))));

        assertFalse(recovery.recover(OBJECT, NOW));

        verify(tasks, never()).cleanup(any(), any(), any());
        verify(tasks, never()).cleanup(any(), any(), anyInt(), any());
    }

    @Test
    void ignoresObjectsThatAreNotCleanupPending() {
        MaterialObjectEntity object = new MaterialObjectEntity(OBJECT, KEY, "application/pdf", NOW);
        when(objects.find(OBJECT, true)).thenReturn(Optional.of(object));

        assertFalse(recovery.recover(OBJECT, NOW));

        verify(tasks, never()).cleanup(any(), any(), any());
        verify(tasks, never()).cleanup(any(), any(), anyInt(), any());
    }

    @Test
    void readsBoundedPendingObjectIds() {
        when(objects.cleanupPending(NOW, NOW.minusSeconds(120), 3)).thenReturn(List.of(pending()));

        assertEquals(List.of(OBJECT), recovery.candidates(NOW, 3));
    }

    @Test
    void cleanupDoesNotClaimStagingForALiveExtraction() {
        UUID writerId = UUID.randomUUID();
        var object = new MaterialObjectEntity(OBJECT, KEY, "image/png", NOW.minusSeconds(1_900));
        object.stage(writerId, UUID.randomUUID(), NOW);
        when(objects.find(OBJECT, true)).thenReturn(Optional.of(object));
        var extractions = mock(MaterialExtractionRepository.class);
        when(extractions.tryLockWriter(writerId, NOW.minusSeconds(120))).thenReturn(false);
        var cleanup = new MaterialCleanups(objects, extractions, mock(MaterialObjectStorage.class));

        assertTrue(cleanup.claim(OBJECT, KEY, NOW).orElseThrow().waitingForWriter());
        assertEquals("STAGED", object.objectStatus());
    }

    @Test
    void redispatchesOnlyDueDeletesWhenThePutResultIsUnknown() {
        UUID writerId = UUID.randomUUID();
        UUID epoch = UUID.randomUUID();
        var object = new MaterialObjectEntity(OBJECT, KEY, "image/png", NOW.minusSeconds(10));
        object.stage(writerId, epoch, NOW);
        object.startDerivedPut(writerId, epoch);
        when(objects.find(OBJECT, true)).thenReturn(Optional.of(object));
        when(tasks.latestDispatch(MaterialTasks.CLEANUP_ROUTE, OBJECT)).thenReturn(Optional.of(
                new OutboxStore.Dispatch(1, PAYLOAD, "CONFIRMED", NOW)));
        var extractions = mock(MaterialExtractionRepository.class);
        when(extractions.tryLockWriter(eq(writerId), any())).thenReturn(true);
        var cleanup = new MaterialCleanups(objects, extractions, mock(MaterialObjectStorage.class));

        var deletion = cleanup.claim(OBJECT, KEY, NOW).orElseThrow();
        assertTrue(deletion.derivedPutPending());
        assertTrue(cleanup.markDeleted(deletion, NOW));
        assertFalse(recovery.recover(OBJECT, NOW.plusSeconds(299)));
        assertTrue(recovery.recover(OBJECT, NOW.plusSeconds(300)));

        verify(tasks).cleanup(OBJECT, KEY, 2, NOW.plusSeconds(300));
    }

    @Test
    void anEarlierDeleteCannotFinishAfterTheWriterAcknowledgesItsPut() {
        UUID writerId = UUID.randomUUID();
        UUID epoch = UUID.randomUUID();
        var object = new MaterialObjectEntity(OBJECT, KEY, "image/png", NOW.minusSeconds(10));
        object.stage(writerId, epoch, NOW);
        object.startDerivedPut(writerId, epoch);
        when(objects.find(OBJECT, true)).thenReturn(Optional.of(object));
        var extractions = mock(MaterialExtractionRepository.class);
        when(extractions.tryLockWriter(eq(writerId), any())).thenReturn(true);
        var cleanup = new MaterialCleanups(objects, extractions, mock(MaterialObjectStorage.class));

        var first = cleanup.claim(OBJECT, KEY, NOW).orElseThrow();
        object.finishDerivedPut(writerId, epoch);
        assertFalse(cleanup.markDeleted(first, NOW));
        assertTrue(object.cleanupDue(NOW));

        var followUp = cleanup.claim(OBJECT, KEY, NOW).orElseThrow();
        assertTrue(cleanup.markDeleted(followUp, NOW));
        assertFalse(object.cleanupDue(NOW.plusSeconds(300)));
    }

    private static MaterialObjectEntity pending() {
        var object = new MaterialObjectEntity(OBJECT, KEY, "application/pdf", NOW);
        object.cleanupPending();
        return object;
    }
}
