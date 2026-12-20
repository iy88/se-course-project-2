package io.github.iy88.project2.material.tasks;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.times;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

import io.github.iy88.project2.contracts.course.IndexMessageCodec;
import io.github.iy88.project2.contracts.course.PublicationPort;
import io.github.iy88.project2.core.async.message.MessageIntent;
import io.github.iy88.project2.core.async.outbox.OutboxStore;
import io.github.iy88.project2.core.async.runtime.AsyncRuntimeState;
import io.github.iy88.project2.core.async.runtime.RuntimeStateStore;

import java.time.Instant;
import java.util.List;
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

    @Test
    void extractionDispatchNumberStaysAboveExistingDispatchesForTheVersion() {
        UUID version = UUID.randomUUID();
        when(runtime.current()).thenReturn(Optional.of(
                new AsyncRuntimeState(AsyncRuntimeState.GateState.OPEN, EPOCH, "v1")));
        when(store.latestDispatch(EPOCH, MaterialTasks.EXTRACT_ROUTE, version)).thenReturn(Optional.of(
                new OutboxStore.Dispatch(4, version + ":0", "CONFIRMED", NOW)));

        tasks.extraction(version, 1, 2, NOW);

        ArgumentCaptor<MessageIntent> captor = ArgumentCaptor.forClass(MessageIntent.class);
        verify(store).persist(captor.capture());
        assertEquals(5, captor.getValue().envelope().dispatchNo());
        assertEquals(version + ":1", captor.getValue().envelope().payloadRef());
    }

    @Test
    void cleanupRedispatchUsesTheNextDispatchWithTheSameObjectReference() {
        UUID object = UUID.randomUUID();
        when(runtime.current()).thenReturn(Optional.of(
                new AsyncRuntimeState(AsyncRuntimeState.GateState.OPEN, EPOCH, "v1")));

        tasks.cleanup(object, "key", 3, NOW);

        ArgumentCaptor<MessageIntent> captor = ArgumentCaptor.forClass(MessageIntent.class);
        verify(store).persist(captor.capture());
        var envelope = captor.getValue().envelope();
        assertEquals(3, envelope.dispatchNo());
        assertEquals(object + ":key", envelope.payloadRef());
        assertEquals(MaterialTasks.CLEANUP_ROUTING_KEY, envelope.routingKey());
    }

    @Test
    void publishedRoutesIncludeMaterialIndexRoutesAndNeverCourseSearch() {
        assertEquals(MaterialTasks.PUBLISHED_ROUTES, List.of(MaterialTasks.EXTRACT_ROUTE,
                MaterialTasks.CLEANUP_ROUTE, MaterialTasks.INDEX_WRITE_ROUTE,
                MaterialTasks.INDEX_CLEANUP_ROUTE));
        assertEquals(IndexMessageCodec.DESTINATION, MaterialTasks.INDEX_WRITE_ROUTE.destination());
        assertEquals(IndexMessageCodec.MATERIAL_ROUTING_KEY, MaterialTasks.INDEX_WRITE_ROUTE.routingKey());
        assertEquals(IndexMessageCodec.CLEANUP_ROUTING_KEY, MaterialTasks.INDEX_CLEANUP_ROUTE.routingKey());
        assertTrue(MaterialTasks.PUBLISHED_ROUTES.stream()
                .noneMatch(route -> IndexMessageCodec.COURSE_ROUTING_KEY.equals(route.routingKey())));
    }

    @Test
    void indexWriteUsesTheCanonicalCodecAndFrozenCandidateIdentity() {
        UUID material = UUID.randomUUID();
        UUID version = UUID.randomUUID();
        when(runtime.current()).thenReturn(Optional.of(
                new AsyncRuntimeState(AsyncRuntimeState.GateState.OPEN, EPOCH, "v1")));
        var candidate = new PublicationPort.Candidate(PublicationPort.Kind.MATERIAL, material, version, 2,
                "fingerprint");
        var intent = new PublicationPort.Intent(candidate, null, 1L, "fingerprint");

        tasks.extraction(version, 1, 1, NOW);
        tasks.indexWrite(intent, NOW);
        tasks.indexWrite(intent, NOW);

        ArgumentCaptor<MessageIntent> captor = ArgumentCaptor.forClass(MessageIntent.class);
        verify(store, times(3)).persist(captor.capture());
        var envelope = captor.getValue().envelope();
        var messages = captor.getAllValues();
        assertNotEquals(messages.getFirst().envelope().eventOrTaskId(), envelope.eventOrTaskId());
        assertEquals(messages.get(1).envelope().eventOrTaskId(), envelope.eventOrTaskId());
        assertEquals(IndexMessageCodec.MATERIAL_ROUTING_KEY, envelope.routingKey());
        assertEquals(IndexMessageCodec.DESTINATION, envelope.destination());
        assertEquals(IndexMessageCodec.SCHEMA_VERSION, envelope.schemaVersion());
        assertEquals("material", envelope.producer());
        assertEquals(material, envelope.sourceId());
        assertNotEquals(version, envelope.eventOrTaskId());
        assertEquals(new IndexMessageCodec().encode(intent).payloadRef(), envelope.payloadRef());
        assertEquals(intent, new IndexMessageCodec().decodeIntent(envelope));
        assertEquals(NOW, captor.getValue().availableAt());
    }

    @Test
    void indexCleanupUsesTheCanonicalCodecAndStableTaskIdentity() {
        UUID material = UUID.randomUUID();
        UUID version = UUID.randomUUID();
        when(runtime.current()).thenReturn(Optional.of(
                new AsyncRuntimeState(AsyncRuntimeState.GateState.OPEN, EPOCH, "v1")));
        var candidate = new PublicationPort.Candidate(PublicationPort.Kind.MATERIAL, material, version, 2,
                "fingerprint");
        var retired = new PublicationPort.RetiredScope(candidate, "scope-a");

        tasks.indexCleanup(retired, NOW);
        tasks.indexCleanup(retired, NOW);

        ArgumentCaptor<MessageIntent> captor = ArgumentCaptor.forClass(MessageIntent.class);
        verify(store, times(2)).persist(captor.capture());
        var first = captor.getAllValues().get(0).envelope();
        var second = captor.getAllValues().get(1).envelope();
        assertEquals(IndexMessageCodec.CLEANUP_ROUTING_KEY, first.routingKey());
        assertEquals(IndexMessageCodec.DESTINATION, first.destination());
        assertEquals(material, first.sourceId());
        assertNotEquals(version, first.eventOrTaskId());
        assertEquals(first.eventOrTaskId(), second.eventOrTaskId());
        assertEquals(new IndexMessageCodec().encode(retired).payloadRef(), first.payloadRef());
        assertEquals(retired, new IndexMessageCodec().decodeRetiredScope(first));
    }
}
