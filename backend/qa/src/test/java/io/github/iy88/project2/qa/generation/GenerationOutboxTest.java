package io.github.iy88.project2.qa.generation;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

import io.github.iy88.project2.core.async.message.MessageEnvelope;
import io.github.iy88.project2.core.async.message.MessageIntent;
import io.github.iy88.project2.core.async.message.MessageKind;
import io.github.iy88.project2.core.async.outbox.OutboxStore;
import io.github.iy88.project2.core.async.runtime.AsyncRuntimeState;
import io.github.iy88.project2.core.async.runtime.RuntimeStateStore;
import io.github.iy88.project2.qa.QaGenerationOptions;
import java.time.Instant;
import java.util.ArrayList;
import java.util.List;
import java.util.Optional;
import java.util.UUID;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

class GenerationOutboxTest {
    private static final Instant NOW = Instant.parse("2026-12-08T00:00:00Z");
    private static final UUID EPOCH = UUID.fromString("00000000-0000-4000-8000-000000000119");
    private static final QaGenerationOptions.Frozen FROZEN = QaGenerationOptions.resolve(
            QaGenerationOptions.Request.defaults(), QaGenerationOptions.Policy.dashScopeVerified()).frozen();

    private final OutboxStore store = mock(OutboxStore.class);
    private final RuntimeStateStore runtime = mock(RuntimeStateStore.class);
    private final QaGenerationTopology topology = new QaGenerationTopology(3);
    private final GenerationPayloadCodec codec = new GenerationPayloadCodec();
    private final List<MessageIntent> persisted = new ArrayList<>();
    private final GenerationOutbox outbox = new GenerationOutbox(runtime, store, topology);

    @BeforeEach
    void setUp() {
        when(runtime.current()).thenReturn(Optional.of(
                new AsyncRuntimeState(AsyncRuntimeState.GateState.OPEN, EPOCH, "v1")));
        when(store.persist(any(MessageIntent.class))).thenAnswer(invocation -> {
            persisted.add(invocation.getArgument(0));
            return UUID.randomUUID();
        });
    }

    @Test
    void dispatchesAllThreeModelRoutesByTaskIdWithFrozenPayload() {
        for (String route : QaGenerationTopology.MODEL_TASK_ROUTES) {
            GenerationPayloads.ModelTask task = new GenerationPayloads.ModelTask(UUID.randomUUID(), UUID.randomUUID(), 2, FROZEN);

            outbox.dispatchModelInTx(route, task, NOW);

            MessageIntent intent = persisted.getLast();
            MessageEnvelope envelope = intent.envelope();
            assertThat(envelope.recoveryEpoch()).isEqualTo(EPOCH);
            assertThat(envelope.kind()).isEqualTo(MessageKind.TASK);
            assertThat(envelope.schemaVersion()).isEqualTo(QaGenerationTopology.SCHEMA_VERSION);
            assertThat(envelope.producer()).isEqualTo(QaGenerationTopology.PRODUCER);
            assertThat(envelope.sourceType()).isEqualTo(QaGenerationTopology.MODEL_TASK_TYPE);
            assertThat(envelope.sourceId()).isEqualTo(task.taskId());
            assertThat(envelope.sourceVersion()).isEqualTo(task.dispatchNo());
            assertThat(envelope.eventOrTaskId()).isEqualTo(task.taskId());
            assertThat(envelope.destination()).isEqualTo(QaGenerationTopology.TASK_EXCHANGE);
            assertThat(envelope.routingKey()).isEqualTo(topology.taskRoutingKey(route, task.taskId()));
            assertThat(envelope.dispatchNo()).isEqualTo(task.dispatchNo());
            assertThat(codec.decodeModelTask(envelope.payloadRef())).isEqualTo(task);
            assertThat(intent.availableAt()).isEqualTo(NOW);
            assertThat(intent.dedupeDigest()).isEqualTo(GenerationOutbox.digest(
                    route + ":" + task.dispatchNo() + ":" + envelope.payloadRef()));
        }
        assertThat(persisted).hasSize(3);
    }

    @Test
    void dispatchesOnlyTitleTaskIdentityOnTheTitleRoute() {
        UUID taskId = UUID.randomUUID();

        outbox.dispatchTitleInTx(taskId, 1, NOW);
        outbox.dispatchTitleInTx(taskId, 1, NOW);
        outbox.dispatchTitleInTx(taskId, 2, NOW.plusSeconds(1));

        MessageIntent first = persisted.getFirst();
        MessageEnvelope envelope = first.envelope();
        assertThat(envelope.kind()).isEqualTo(MessageKind.TASK);
        assertThat(envelope.sourceType()).isEqualTo(QaGenerationTopology.QA_TITLE_TYPE);
        assertThat(envelope.destination()).isEqualTo(QaGenerationTopology.TASK_EXCHANGE);
        assertThat(envelope.routingKey()).isEqualTo(
                topology.taskRoutingKey(QaGenerationTopology.QA_TITLE, taskId));
        assertThat(envelope.sourceId()).isEqualTo(taskId);
        assertThat(envelope.eventOrTaskId()).isEqualTo(taskId);
        assertThat(envelope.sourceVersion()).isEqualTo(1);
        assertThat(envelope.dispatchNo()).isEqualTo(1);
        assertThat(envelope.payloadRef()).isEqualTo(taskId.toString());
        assertThat(persisted.get(1).dedupeDigest()).isEqualTo(first.dedupeDigest());
        MessageIntent replacement = persisted.getLast();
        assertThat(replacement.envelope().dispatchNo()).isEqualTo(2);
        assertThat(replacement.dedupeDigest()).isNotEqualTo(first.dedupeDigest());
        assertThat(replacement.availableAt()).isEqualTo(NOW.plusSeconds(1));
    }

    @Test
    void aCurrentTitleDispatchTakesPrecedenceOverTheLegacySharedRoute() {
        UUID taskId = UUID.randomUUID();
        var current = topology.taskRoute(QaGenerationTopology.QA_TITLE, taskId);
        var legacy = topology.taskRoute(QaGenerationTopology.MODEL_GENERATE, taskId);
        var old = new OutboxStore.Dispatch(1, taskId.toString(), "CONFIRMED", NOW);
        var active = new OutboxStore.Dispatch(2, taskId.toString(), "PENDING", null);
        when(store.latestDispatch(EPOCH, legacy, taskId)).thenReturn(Optional.of(old));
        assertThat(outbox.titleDispatch(EPOCH, taskId, 1)).contains(old);
        when(store.latestDispatch(EPOCH, current, taskId)).thenReturn(Optional.of(active));
        assertThat(outbox.titleDispatch(EPOCH, taskId, 1)).isEmpty();
        assertThat(outbox.titleDispatch(EPOCH, taskId, 2)).contains(active);
        when(store.latestDispatch(EPOCH, current, taskId)).thenReturn(Optional.of(
                new OutboxStore.Dispatch(1, taskId.toString(), "SUPERSEDED", null)));
        assertThat(outbox.titleDispatch(EPOCH, taskId, 1)).isEmpty();
    }

    @Test
    void rejectsUnknownModelTaskRoutesAndInvalidArguments() {
        GenerationPayloads.ModelTask task = new GenerationPayloads.ModelTask(UUID.randomUUID(), UUID.randomUUID(), 1, FROZEN);

        for (String route : new String[] {null, "", QaGenerationTopology.QA_GENERATION, QaGenerationTopology.QA_TITLE,
                QaGenerationTopology.MODEL_COMPLETED_QA, "model.other"}) {
            assertThatThrownBy(() -> outbox.dispatchModelInTx(route, task, NOW))
                    .isInstanceOf(IllegalArgumentException.class);
        }
        assertThatThrownBy(() -> outbox.dispatchModelInTx(QaGenerationTopology.MODEL_RERANK, null, NOW))
                .isInstanceOf(NullPointerException.class);
        assertThatThrownBy(() -> outbox.dispatchModelInTx(QaGenerationTopology.MODEL_RERANK, task, null))
                .isInstanceOf(NullPointerException.class);
        assertThatThrownBy(() -> outbox.completeModelInTx(null, NOW))
                .isInstanceOf(NullPointerException.class);
        GenerationPayloads.ModelCompleted completed = new GenerationPayloads.ModelCompleted(UUID.randomUUID(), UUID.randomUUID(), "SUCCEEDED", "result-1");
        assertThatThrownBy(() -> outbox.completeModelInTx(completed, null))
                .isInstanceOf(NullPointerException.class);
        assertThat(persisted).isEmpty();
    }

    @Test
    void completesByBusinessRefAndDeduplicatesRepeatedReceiptsByTask() {
        UUID businessRef = UUID.randomUUID();
        UUID firstTask = UUID.randomUUID();
        GenerationPayloads.ModelCompleted completed = new GenerationPayloads.ModelCompleted(firstTask, businessRef, "SUCCEEDED", "result-1");

        outbox.completeModelInTx(completed, NOW);
        outbox.completeModelInTx(completed, NOW);

        MessageIntent first = persisted.get(0);
        MessageIntent duplicate = persisted.get(1);
        MessageEnvelope envelope = first.envelope();
        assertThat(envelope.sourceType()).isEqualTo(QaGenerationTopology.MODEL_COMPLETED_TYPE);
        assertThat(envelope.sourceId()).isEqualTo(businessRef);
        assertThat(envelope.sourceVersion()).isEqualTo(1);
        assertThat(envelope.eventOrTaskId()).isEqualTo(GenerationOutbox.completionId(firstTask));
        assertThat(envelope.destination()).isEqualTo(QaGenerationTopology.TASK_EXCHANGE);
        assertThat(envelope.routingKey()).isEqualTo(
                topology.taskRoutingKey(QaGenerationTopology.MODEL_COMPLETED_QA, businessRef));
        assertThat(envelope.dispatchNo()).isEqualTo(1);
        assertThat(codec.decodeModelCompleted(envelope.payloadRef())).isEqualTo(completed);
        assertThat(first.availableAt()).isEqualTo(NOW);
        assertThat(duplicate.dedupeDigest()).isEqualTo(first.dedupeDigest());
        assertThat(duplicate.envelope().eventOrTaskId()).isEqualTo(envelope.eventOrTaskId());
        assertThat(duplicate.envelope().routingKey()).isEqualTo(envelope.routingKey());
        assertThat(duplicate.envelope().dispatchNo()).isEqualTo(envelope.dispatchNo());

        UUID secondTask = UUID.randomUUID();
        GenerationPayloads.ModelCompleted next = new GenerationPayloads.ModelCompleted(secondTask, businessRef, "FAILED", null);
        outbox.completeModelInTx(next, NOW);
        MessageIntent second = persisted.getLast();
        assertThat(second.envelope().eventOrTaskId()).isEqualTo(GenerationOutbox.completionId(secondTask));
        assertThat(second.envelope().routingKey()).isEqualTo(envelope.routingKey());
        assertThat(second.dedupeDigest()).isNotEqualTo(first.dedupeDigest());
        assertThat(second.availableAt()).isEqualTo(NOW);
    }

    @Test
    void rejectsWritesWhenRuntimeGateIsNotOpen() {
        GenerationPayloads.ModelTask task = new GenerationPayloads.ModelTask(UUID.randomUUID(), UUID.randomUUID(), 1, FROZEN);
        when(runtime.current()).thenReturn(Optional.of(
                new AsyncRuntimeState(AsyncRuntimeState.GateState.FENCED, EPOCH, "v1")));

        assertThatThrownBy(() -> outbox.dispatchModelInTx(
                QaGenerationTopology.MODEL_QUERY_EMBEDDING, task, NOW))
                .isInstanceOf(IllegalStateException.class);
        when(runtime.current()).thenReturn(Optional.empty());
        assertThatThrownBy(() -> outbox.completeModelInTx(new GenerationPayloads.ModelCompleted(task.taskId(), UUID.randomUUID(), "SUCCEEDED", "result-1"), NOW))
                .isInstanceOf(IllegalStateException.class);
        assertThat(persisted).isEmpty();
    }
}
