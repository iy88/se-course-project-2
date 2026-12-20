package io.github.iy88.project2.material.access;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.times;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.mockito.Mockito.when;

import io.github.iy88.project2.core.async.message.MessageEnvelope;
import io.github.iy88.project2.core.async.message.MessageIntent;
import io.github.iy88.project2.core.async.message.MessageKind;
import io.github.iy88.project2.core.async.outbox.OutboxStore;
import io.github.iy88.project2.core.async.runtime.AsyncRuntimeState;
import io.github.iy88.project2.core.async.runtime.RuntimeStateStore;
import io.github.iy88.project2.material.kernel.MaterialFailure;

import java.time.Instant;
import java.util.Optional;
import java.util.UUID;

import org.junit.jupiter.api.Test;
import org.mockito.ArgumentCaptor;

class MaterialOpenProjectionOutboxTest {
    private static final Instant NOW = Instant.parse("2026-12-11T04:25:00Z");
    private static final UUID EPOCH = UUID.fromString("00000000-0000-4000-8000-000000000001");
    private static final UUID FACT = UUID.fromString("00000000-0000-4000-8000-000000000002");

    private final RuntimeStateStore runtime = mock(RuntimeStateStore.class);
    private final OutboxStore outbox = mock(OutboxStore.class);
    private final MaterialOpenProjectionOutbox tasks = new MaterialOpenProjectionOutbox(runtime, outbox);

    @Test
    void recordsTaskV1ForTheFactInTheCurrentOpenEpoch() {
        when(runtime.current()).thenReturn(Optional.of(
                new AsyncRuntimeState(AsyncRuntimeState.GateState.OPEN, EPOCH, "v1")));

        tasks.record(FACT, NOW);
        tasks.record(FACT, NOW);

        ArgumentCaptor<MessageIntent> captured = ArgumentCaptor.forClass(MessageIntent.class);
        verify(outbox, times(2)).persist(captured.capture());
        MessageIntent first = captured.getAllValues().getFirst();
        MessageIntent second = captured.getAllValues().getLast();
        assertThat(first.availableAt()).isEqualTo(NOW);
        assertThat(first.dedupeDigest()).isEqualTo(second.dedupeDigest());
        MessageEnvelope envelope = first.envelope();
        assertThat(envelope.recoveryEpoch()).isEqualTo(EPOCH);
        assertThat(envelope.kind()).isEqualTo(MessageKind.TASK);
        assertThat(envelope.schemaVersion()).isEqualTo("1");
        assertThat(envelope.producer()).isEqualTo("material");
        assertThat(envelope.sourceType()).isEqualTo("statistics_material_open");
        assertThat(envelope.sourceId()).isEqualTo(FACT);
        assertThat(envelope.sourceVersion()).isEqualTo(1L);
        assertThat(envelope.eventOrTaskId()).isEqualTo(FACT);
        assertThat(envelope.destination()).isEqualTo("project2.task");
        assertThat(envelope.routingKey()).isEqualTo("statistics.material-open");
        assertThat(envelope.dispatchNo()).isEqualTo(1);
        assertThat(envelope.payloadRef()).isEqualTo(FACT.toString());
        assertThat(MaterialOpenProjectionOutbox.QUEUE)
                .isEqualTo("project2.task.statistics.material-open");
    }

    @Test
    void fencedOrMissingRuntimeRejectsTheTaskWithoutPersisting() {
        when(runtime.current()).thenReturn(Optional.empty());
        assertUnavailable();

        when(runtime.current()).thenReturn(Optional.of(
                new AsyncRuntimeState(AsyncRuntimeState.GateState.FENCED, EPOCH, "v1")));
        assertUnavailable();
        verifyNoInteractions(outbox);
    }

    @Test
    void rejectsInvalidIdentifiers() {
        assertThatThrownBy(() -> tasks.record(null, NOW)).isInstanceOf(IllegalArgumentException.class);
        assertThatThrownBy(() -> tasks.record(FACT, null)).isInstanceOf(IllegalArgumentException.class);
        verifyNoInteractions(outbox);
    }

    private void assertUnavailable() {
        assertThatThrownBy(() -> tasks.record(FACT, NOW))
                .isInstanceOfSatisfying(MaterialFailure.class, failure -> {
                    assertThat(failure.statusCode()).isEqualTo(503);
                    assertThat(failure.code()).isEqualTo("DEPENDENCY_UNAVAILABLE");
                });
    }
}
