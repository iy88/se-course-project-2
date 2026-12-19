package io.github.iy88.project2.qa.generation;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyList;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.times;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

import io.github.iy88.project2.core.async.message.MessageEnvelope;
import io.github.iy88.project2.core.async.message.MessageIntent;
import io.github.iy88.project2.core.async.outbox.OutboxStore;
import io.github.iy88.project2.core.async.runtime.AsyncRuntimeState;
import io.github.iy88.project2.core.async.runtime.RuntimeStateStore;
import io.github.iy88.project2.core.security.access.AccessLevel;
import io.github.iy88.project2.qa.QaPorts;
import java.time.Clock;
import java.time.Instant;
import java.time.ZoneOffset;
import java.util.ArrayList;
import java.util.List;
import java.util.Optional;
import java.util.OptionalLong;
import java.util.Set;
import java.util.UUID;
import org.junit.jupiter.api.Test;
import org.mockito.ArgumentCaptor;

class GenerationIntakeTest {
    private static final Instant NOW = Instant.parse("2026-12-08T00:00:00Z");
    private final QaGenerationRepository generations = mock(QaGenerationRepository.class);
    private final QaGenerationContextRepository contexts = mock(QaGenerationContextRepository.class);
    private final RuntimeStateStore runtime = mock(RuntimeStateStore.class);
    private final OutboxStore outboxStore = mock(OutboxStore.class);
    private final QaGenerationTopology topology = new QaGenerationTopology(4);
    private final GenerationOutbox outbox = new GenerationOutbox(runtime, outboxStore, topology);
    private final GenerationIntake intake = new GenerationIntake(generations, contexts, outbox,
            Clock.fixed(NOW, ZoneOffset.UTC));

    GenerationIntakeTest() {
        when(runtime.current()).thenReturn(Optional.of(new AsyncRuntimeState(
                AsyncRuntimeState.GateState.OPEN, UUID.randomUUID(), "v1")));
        when(generations.saveAndFlush(any())).thenAnswer(invocation -> invocation.getArgument(0));
        when(contexts.saveAllAndFlush(anyList())).thenAnswer(invocation -> invocation.getArgument(0));
    }

    @Test
    void createsQueuedGenerationContextAndBothOutboxIntents() {
        QaPorts.NewGeneration request = request(UUID.randomUUID(), UUID.randomUUID(), "hash-a");
        QaPorts.GenerationHandle handle = intake.createInTx(request);

        assertThat(handle.generationId()).isEqualTo(request.generationId());
        assertThat(handle.questionVersionId()).isEqualTo(request.questionVersionId());
        assertThat(handle.answerVersionId()).isEqualTo(request.answerVersionId());
        verify(generations).saveAndFlush(any(QaGenerationEntity.class));
        ArgumentCaptor<List<QaGenerationContextEntity>> contextCaptor = ArgumentCaptor.forClass(List.class);
        verify(contexts).saveAllAndFlush(contextCaptor.capture());
        assertThat(contextCaptor.getValue()).hasSize(2);
        assertThat(contextCaptor.getValue().get(0).ordinal()).isZero();
        assertThat(contextCaptor.getValue().get(0).questionVersionId()).isEqualTo(request.questionVersionId());
        assertThat(contextCaptor.getValue().get(1).answerVersionId()).isNotNull();

        ArgumentCaptor<MessageIntent> intents = ArgumentCaptor.forClass(MessageIntent.class);
        verify(outboxStore, times(2)).persist(intents.capture());
        List<MessageEnvelope> envelopes = intents.getAllValues().stream()
                .map(MessageIntent::envelope).toList();
        MessageEnvelope task = envelopes.get(0);
        assertThat(task.destination()).isEqualTo(QaGenerationTopology.TASK_EXCHANGE);
        assertThat(task.routingKey()).isEqualTo("qa.generation." + topology.shard(request.generationId()));
        assertThat(task.dispatchNo()).isEqualTo(1);
        GenerationPayloads.GenerationTask decoded = new GenerationPayloadCodec().decodeTask(task.payloadRef());
        assertThat(decoded.generationId()).isEqualTo(request.generationId());
        assertThat(decoded.stageRevision()).isZero();
        MessageEnvelope deadline = envelopes.get(1);
        assertThat(deadline.routingKey()).isEqualTo("qa.deadline." + topology.shard(request.generationId()));
        assertThat(intents.getAllValues().get(1).availableAt()).isEqualTo(request.deadline());
    }

    @Test
    void sameRequestAndGenerationIsIdempotentWithoutNewOutbox() {
        QaPorts.NewGeneration request = request(UUID.randomUUID(), UUID.randomUUID(), "hash-a");
        QaGenerationEntity existing = QaGenerationEntity.queued(request.generationId(), request.sessionId(),
                request.questionVersionId(), request.answerVersionId(), request.actorId(),
                request.accessLevel(), request.requestId(), request.payloadHash(), request.deadline(), NOW);
        when(generations.findBySessionIdAndRequestId(request.sessionId(), request.requestId()))
                .thenReturn(Optional.of(existing));

        QaPorts.GenerationHandle handle = intake.createInTx(request);

        assertThat(handle.generationId()).isEqualTo(request.generationId());
        verify(generations, never()).saveAndFlush(any());
        verify(outboxStore, never()).persist(any());
    }

    @Test
    void conflictingPayloadForExistingRequestIsRejected() {
        QaPorts.NewGeneration request = request(UUID.randomUUID(), UUID.randomUUID(), "hash-a");
        QaGenerationEntity existing = QaGenerationEntity.queued(request.generationId(), request.sessionId(),
                request.questionVersionId(), request.answerVersionId(), request.actorId(),
                request.accessLevel(), request.requestId(), "different-hash", request.deadline(), NOW);
        when(generations.findBySessionIdAndRequestId(request.sessionId(), request.requestId()))
                .thenReturn(Optional.of(existing));

        assertThatThrownBy(() -> intake.createInTx(request))
                .isInstanceOf(IllegalStateException.class)
                .hasMessageContaining("conflicts");
    }

    @Test
    void activeChecksUsePartialSlotPredicateAndEmptyIntersectionIsFalse() {
        UUID session = UUID.randomUUID();
        when(generations.countBySessionIdAndStateIn(any(), anyList())).thenReturn(1L);
        when(generations.countIntersecting(any(), anyList(), any())).thenReturn(1L);

        assertThat(intake.hasActiveInTx(session)).isTrue();
        assertThat(intake.intersectsActiveInTx(session, Set.of())).isFalse();
        assertThat(intake.intersectsActiveInTx(session, Set.of(UUID.randomUUID()))).isTrue();
    }

    private static QaPorts.NewGeneration request(UUID generationId, UUID requestId, String hash) {
        UUID session = UUID.randomUUID();
        UUID question = UUID.randomUUID();
        UUID answer = UUID.randomUUID();
        return new QaPorts.NewGeneration(generationId, session, UUID.randomUUID(), AccessLevel.STUDENT,
                question, answer, requestId, hash,
                List.of(QaPorts.MessageRef.user(question), QaPorts.MessageRef.assistant(answer)),
                new QaPorts.OriginSnapshot(QaPorts.OriginType.DIRECT, null, null, null,
                        new io.github.iy88.project2.qa.QaViews.TitleSnapshots(null, null, null)),
                NOW.plusSeconds(120));
    }
}
