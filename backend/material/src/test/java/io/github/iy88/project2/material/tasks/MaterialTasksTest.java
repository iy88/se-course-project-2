package io.github.iy88.project2.material.tasks;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.times;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

import io.github.iy88.project2.core.async.message.MessageIntent;
import io.github.iy88.project2.core.async.outbox.OutboxStore;
import io.github.iy88.project2.core.async.runtime.AsyncRuntimeState;
import io.github.iy88.project2.core.async.runtime.RuntimeStateStore;

import java.time.Instant;
import java.util.Optional;
import java.util.UUID;

import org.junit.jupiter.api.Test;
import org.mockito.ArgumentCaptor;

/** Task envelopes must satisfy the shared envelope rules and use a distinct dispatch per attempt. */
class MaterialTasksTest {
    private static final Instant NOW = Instant.parse("2026-12-11T04:25:00Z");
    private static final UUID EPOCH = UUID.fromString("00000000-0000-4000-8000-000000000001");
    private final RuntimeStateStore runtime = mock(RuntimeStateStore.class);
    private final OutboxStore store = mock(OutboxStore.class);
    private final MaterialTasks tasks = new MaterialTasks(runtime, store);

    @Test
    void extractTasksUsePositiveDispatchNumbersAndKeepTheAttemptInTheReference() {
        UUID version = UUID.randomUUID();
        when(runtime.current()).thenReturn(Optional.of(
                new AsyncRuntimeState(AsyncRuntimeState.GateState.OPEN, EPOCH, "v1")));

        tasks.extraction(version, 0, 1, NOW);
        tasks.extraction(version, 1, 2, NOW.plusSeconds(5));

        ArgumentCaptor<MessageIntent> captor = ArgumentCaptor.forClass(MessageIntent.class);
        verify(store, times(2)).persist(captor.capture());
        var first = captor.getAllValues().get(0).envelope();
        var second = captor.getAllValues().get(1).envelope();
        assertEquals(1, first.dispatchNo());
        assertEquals(2, second.dispatchNo());
        assertEquals(version + ":0", first.payloadRef());
        assertEquals(version + ":1", second.payloadRef());
        assertNotEquals(first.messageId(), second.messageId());
    }

    @Test
    void cleanupTasksUseTheCleanupRouteAndPositiveDispatch() {
        UUID object = UUID.randomUUID();
        when(runtime.current()).thenReturn(Optional.of(
                new AsyncRuntimeState(AsyncRuntimeState.GateState.OPEN, EPOCH, "v1")));

        tasks.cleanup(object, "key", NOW);

        ArgumentCaptor<MessageIntent> captor = ArgumentCaptor.forClass(MessageIntent.class);
        verify(store).persist(captor.capture());
        var envelope = captor.getValue().envelope();
        assertEquals(MaterialTasks.CLEANUP_ROUTING_KEY, envelope.routingKey());
        assertEquals(1, envelope.dispatchNo());
        assertTrue(envelope.payloadRef().startsWith(object.toString()));
        assertTrue(captor.getValue().availableAt().isBefore(NOW.plusSeconds(1)));
    }
}
