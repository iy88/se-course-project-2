package io.github.iy88.project2.material.upload;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyInt;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

import io.github.iy88.project2.core.async.outbox.OutboxStore;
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
    private final MaterialCleanupRecovery recovery = new MaterialCleanupRecovery(objects, tasks, 30_000);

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
        when(objects.cleanupPending(NOW, 3)).thenReturn(List.of(pending()));

        assertEquals(List.of(OBJECT), recovery.candidates(NOW, 3));
    }

    private static MaterialObjectEntity pending() {
        var object = new MaterialObjectEntity(OBJECT, KEY, "application/pdf", NOW);
        object.cleanupPending();
        return object;
    }
}
