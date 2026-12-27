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
import io.github.iy88.project2.qa.QaGenerationOptions;
import io.github.iy88.project2.qa.QaPorts;
import jakarta.persistence.EntityManager;
import java.time.Clock;
import java.time.Instant;
import java.time.ZoneOffset;
import java.util.List;
import java.util.Optional;
import java.util.OptionalLong;
import java.util.Set;
import java.util.UUID;
import org.junit.jupiter.api.Test;
import org.mockito.ArgumentCaptor;

class GenerationIntakeTest {
    private static final Instant NOW = Instant.parse("2026-12-08T00:00:00Z");
    private static final QaGenerationOptions.Resolved DEFAULT_OPTIONS = QaGenerationOptions.resolve(
            QaGenerationOptions.Request.defaults(), QaGenerationOptions.Policy.dashScopeVerified());
    private final EntityManager entities = mock(EntityManager.class);
    private final QaGenerationRepository generations = mock(QaGenerationRepository.class);
    private final QaGenerationContextRepository contexts = mock(QaGenerationContextRepository.class);
    private final RuntimeStateStore runtime = mock(RuntimeStateStore.class);
    private final OutboxStore outboxStore = mock(OutboxStore.class);
    private final QaGenerationTopology topology = new QaGenerationTopology(4);
    private final GenerationOutbox outbox = new GenerationOutbox(runtime, outboxStore, topology);
    private final GenerationIntake intake = optionIntake();

    GenerationIntakeTest() {
        when(runtime.current()).thenReturn(Optional.of(new AsyncRuntimeState(AsyncRuntimeState.GateState.OPEN, UUID.randomUUID(), "v1")));
        when(contexts.insertContext(any(), any(), any(), any()))
                .thenAnswer(invocation -> invocation.getArgument(2, UUID[].class).length);
    }

    @Test
    void createsQueuedGenerationContextAndBothOutboxIntents() {
        QaPorts.NewGeneration request = request(UUID.randomUUID(), UUID.randomUUID(), "hash-a");
        QaPorts.GenerationHandle handle = intake.createInTx(request);

        assertThat(handle.generationId()).isEqualTo(request.generationId());
        assertThat(handle.questionVersionId()).isEqualTo(request.questionVersionId());
        assertThat(handle.answerVersionId()).isEqualTo(request.answerVersionId());
        var writes = org.mockito.Mockito.inOrder(entities, contexts);
        writes.verify(entities).persist(any(QaGenerationEntity.class));
        writes.verify(entities).flush();
        writes.verify(contexts).insertContext(request.generationId(), request.sessionId(),
                new UUID[] {request.questionVersionId(), null},
                new UUID[] {null, request.orderedContext().get(1).versionId()});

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
        assertThat(handle.options()).isEqualTo(DEFAULT_OPTIONS);
        assertThat(decoded.options()).isEqualTo(DEFAULT_OPTIONS.frozen());
        MessageEnvelope deadline = envelopes.get(1);
        assertThat(deadline.routingKey()).isEqualTo("qa.deadline." + topology.shard(request.generationId()));
        assertThat(intents.getAllValues().get(1).availableAt()).isEqualTo(request.deadline());
    }

    @Test
    void incompleteBatchMustNotDispatchGeneration() {
        var request = request(UUID.randomUUID(), UUID.randomUUID(), "incomplete");
        org.mockito.Mockito.doReturn(1).when(contexts).insertContext(any(), any(), any(), any());
        assertThatThrownBy(() -> intake.createInTx(request))
                .isInstanceOf(IllegalStateException.class).hasMessageContaining("Incomplete generation context");
        verify(outboxStore, never()).persist(any());
    }

    @Test
    void sameRequestReplaysTheFrozenProfileWithoutNewOutbox() {
        QaPorts.NewGeneration request = request(UUID.randomUUID(), UUID.randomUUID(), "hash-a");
        var profile = new QaGenerationOptions.Policy(QaGenerationOptions.versionFor("fixture-model", 1, "profile"),
                true, QaGenerationOptions.Policy.dashScopeVerified().supportedThinkingLevels());
        QaGenerationOptions.Resolved frozen = QaGenerationOptions.resolve(request.requestedOptions(), profile);
        QaGenerationEntity existing = QaGenerationEntity.queued(request.generationId(), request.sessionId(),
                request.questionVersionId(), request.answerVersionId(), request.actorId(),
                request.accessLevel(), request.requestId(), request.payloadHash(), request.deadline(), NOW,
                frozen);
        when(generations.findBySessionIdAndRequestId(request.sessionId(), request.requestId()))
                .thenReturn(Optional.of(existing));
        when(contexts.findByIdGenerationIdOrderByIdOrdinalAsc(request.generationId()))
                .thenReturn(List.of(
                        new QaGenerationContextEntity(request.generationId(), request.sessionId(), 0, request.questionVersionId(), null),
                        new QaGenerationContextEntity(request.generationId(), request.sessionId(), 1, null, request.orderedContext().get(1).versionId())));

        QaPorts.GenerationHandle handle = intake.createInTx(request);

        assertThat(handle.generationId()).isEqualTo(request.generationId());
        assertThat(handle.options()).isEqualTo(frozen);
        assertThat(handle.options().effective().thinkingLevel()).isEqualTo("MEDIUM");
        verify(entities, never()).persist(any());
        verify(outboxStore, never()).persist(any());
    }

    @Test
    void replayedRequestWithDifferentFrozenContextIsRejected() {
        UUID generationId = UUID.randomUUID();
        UUID requestId = UUID.randomUUID();
        QaPorts.NewGeneration request = request(generationId, requestId, "hash-a");
        QaGenerationEntity existing = QaGenerationEntity.queued(generationId, request.sessionId(),
                request.questionVersionId(), request.answerVersionId(), request.actorId(),
                request.accessLevel(), request.requestId(), request.payloadHash(), request.deadline(), NOW,
                DEFAULT_OPTIONS);
        when(generations.findBySessionIdAndRequestId(request.sessionId(), requestId))
                .thenReturn(Optional.of(existing));
        when(contexts.findByIdGenerationIdOrderByIdOrdinalAsc(generationId)).thenReturn(List.of(
                new QaGenerationContextEntity(generationId, request.sessionId(), 0, request.questionVersionId(), null),
                new QaGenerationContextEntity(generationId, request.sessionId(), 1, null, UUID.randomUUID())));

        assertThatThrownBy(() -> intake.createInTx(request))
                .isInstanceOfSatisfying(QaGenerationOptions.RequestConflictException.class,
                        failure -> assertThat(failure.errorCode()).isEqualTo("REQUEST_ID_REUSED"));
        verify(entities, never()).persist(any());
        verify(outboxStore, never()).persist(any());
    }

    @Test
    void conflictingPayloadForExistingRequestIsRejected() {
        QaPorts.NewGeneration request = request(UUID.randomUUID(), UUID.randomUUID(), "hash-a");
        QaGenerationEntity existing = QaGenerationEntity.queued(request.generationId(), request.sessionId(),
                request.questionVersionId(), request.answerVersionId(), request.actorId(),
                request.accessLevel(), request.requestId(), "different-hash", request.deadline(), NOW,
                DEFAULT_OPTIONS);
        when(generations.findBySessionIdAndRequestId(request.sessionId(), request.requestId()))
                .thenReturn(Optional.of(existing));

        assertThatThrownBy(() -> intake.createInTx(request))
                .isInstanceOf(IllegalStateException.class)
                .hasMessageContaining("conflicts");
    }

    @Test
    void acceptsExplicitOptionsAndFreezesThemInTheSameTransactionAndTaskPayload() {
        GenerationIntake optionIntake = optionIntake();
        QaPorts.NewGeneration request = request(UUID.randomUUID(), UUID.randomUUID(), "hash-a",
                new QaGenerationOptions.Request(true, QaGenerationOptions.ThinkingLevel.OFF));

        QaPorts.GenerationHandle handle = optionIntake.createInTx(request);

        assertThat(handle.generationId()).isEqualTo(request.generationId());
        assertThat(handle.options().effective().queryRewriteEnabled()).isTrue();
        assertThat(handle.options().effective().thinkingLevel()).isEqualTo("OFF");
        ArgumentCaptor<QaGenerationEntity> saved = ArgumentCaptor.forClass(QaGenerationEntity.class);
        verify(entities).persist(saved.capture());
        QaGenerationOptions.Resolved frozen = saved.getValue().generationOptions();
        assertThat(frozen.requested().queryRewriteEnabled()).isTrue();
        assertThat(frozen.requested().thinkingLevel()).isEqualTo(QaGenerationOptions.ThinkingLevel.OFF);
        assertThat(frozen.effective().queryRewriteEnabled()).isTrue();
        assertThat(frozen.effective().thinkingLevel()).isEqualTo("OFF");
        assertThat(frozen.version()).isEqualTo("qa-generation-options-v2");
        assertThat(frozen.fingerprint()).hasSize(64).isNotEqualTo(DEFAULT_OPTIONS.fingerprint());

        ArgumentCaptor<MessageIntent> intents = ArgumentCaptor.forClass(MessageIntent.class);
        verify(outboxStore, times(2)).persist(intents.capture());
        GenerationPayloads.GenerationTask decoded = new GenerationPayloadCodec()
                .decodeTask(intents.getAllValues().get(0).envelope().payloadRef());
        assertThat(decoded.options()).isNotNull();
        assertThat(decoded.options()).isEqualTo(frozen.frozen());
    }

    @Test
    void sameRequestWithDifferentOptionsConflictsEvenWhenBasePayloadHashMatches() {
        GenerationIntake optionIntake = optionIntake();
        UUID generationId = UUID.randomUUID();
        UUID requestId = UUID.randomUUID();
        QaPorts.NewGeneration original = request(generationId, requestId, "hash-a",
                new QaGenerationOptions.Request(false, QaGenerationOptions.ThinkingLevel.OFF));
        QaGenerationOptions.Resolved storedOptions = QaGenerationOptions.resolve(
                original.requestedOptions(), QaGenerationOptions.Policy.dashScopeVerified());
        QaGenerationEntity existing = QaGenerationEntity.queued(original.generationId(),
                original.sessionId(), original.questionVersionId(), original.answerVersionId(),
                original.actorId(), original.accessLevel(), original.requestId(), original.payloadHash(),
                original.deadline(), NOW, storedOptions);
        when(generations.findBySessionIdAndRequestId(original.sessionId(), requestId))
                .thenReturn(Optional.of(existing));
        when(contexts.findByIdGenerationIdOrderByIdOrdinalAsc(generationId))
                .thenReturn(List.of(
                        new QaGenerationContextEntity(generationId, original.sessionId(), 0, original.questionVersionId(), null),
                        new QaGenerationContextEntity(generationId, original.sessionId(), 1, null, original.orderedContext().get(1).versionId())));

        assertThat(optionIntake.createInTx(original).generationId()).isEqualTo(generationId);
        QaPorts.NewGeneration rewriteChanged = withOptions(original,
                new QaGenerationOptions.Request(true, QaGenerationOptions.ThinkingLevel.OFF));
        assertThatThrownBy(() -> optionIntake.createInTx(rewriteChanged))
                .isInstanceOfSatisfying(QaGenerationOptions.RequestConflictException.class,
                        failure -> {
                            assertThat(failure.errorCode()).isEqualTo("REQUEST_ID_REUSED");
                            assertThat(failure.getMessage()).contains("conflicts");
                        });
        QaPorts.NewGeneration thinkingChanged = withOptions(original,
                new QaGenerationOptions.Request(false, null));
        assertThatThrownBy(() -> optionIntake.createInTx(thinkingChanged))
                .isInstanceOf(QaGenerationOptions.RequestConflictException.class);
        verify(entities, never()).persist(any());
        verify(outboxStore, never()).persist(any());
    }

    @Test
    void rejectsUnsupportedOptionsBeforeCreatingRowsOrOutbox() {
        GenerationIntake optionIntake = new GenerationIntake(entities, generations, contexts, outbox,
                Clock.fixed(NOW, ZoneOffset.UTC), QaGenerationOptions.Policy.unverifiedModel());
        QaPorts.NewGeneration request = request(UUID.randomUUID(), UUID.randomUUID(), "hash-a");

        assertThatThrownBy(() -> optionIntake.createInTx(request))
                .isInstanceOfSatisfying(QaGenerationOptions.UnsupportedOptionException.class, failure -> {
                    assertThat(failure.errorCode()).isEqualTo("QA_MODEL_OPTION_UNSUPPORTED");
                    assertThat(failure.field()).isEqualTo("options.thinkingLevel");
                });
        verify(entities, never()).persist(any());
        verify(outboxStore, never()).persist(any());
    }

    @Test
    void optionChangesOnlyAffectNewlyAcceptedGenerations() {
        GenerationIntake optionIntake = optionIntake();
        QaPorts.NewGeneration first = request(UUID.randomUUID(), UUID.randomUUID(), "hash-a",
                QaGenerationOptions.Request.defaults());
        QaPorts.NewGeneration second = request(UUID.randomUUID(), UUID.randomUUID(), "hash-b",
                new QaGenerationOptions.Request(true, QaGenerationOptions.ThinkingLevel.OFF));

        optionIntake.createInTx(first);
        optionIntake.createInTx(second);

        ArgumentCaptor<QaGenerationEntity> saved = ArgumentCaptor.forClass(QaGenerationEntity.class);
        verify(entities, times(2)).persist(saved.capture());
        assertThat(saved.getAllValues().get(0).generationOptions().fingerprint())
                .isEqualTo(DEFAULT_OPTIONS.fingerprint());
        assertThat(saved.getAllValues().get(0).generationOptions().effective().thinkingLevel())
                .isEqualTo("MEDIUM");
        assertThat(saved.getAllValues().get(1).generationOptions().effective().queryRewriteEnabled())
                .isTrue();
        assertThat(saved.getAllValues().get(1).generationOptions().effective().thinkingLevel())
                .isEqualTo("OFF");
    }

    @Test
    void admissionDistinguishesReplayFromAnUnrelatedActiveRequest() {
        var request = request(UUID.randomUUID(), UUID.randomUUID(), "hash-a");
        var active = QaGenerationEntity.queued(request.generationId(), request.sessionId(),
                request.questionVersionId(), request.answerVersionId(), request.actorId(),
                request.accessLevel(), request.requestId(), request.payloadHash(), request.deadline(), NOW,
                DEFAULT_OPTIONS);
        when(generations.admissionRows(any(), any(), any())).thenReturn(List.of(active));
        var replay = intake.admissionInTx(request.sessionId(), request.requestId());
        assertThat(replay.receipt().orElseThrow().generationId()).isEqualTo(request.generationId());
        var other = intake.admissionInTx(request.sessionId(), UUID.randomUUID());
        assertThat(other.receipt()).isEmpty();
        assertThat(other.active()).isTrue();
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
        return request(generationId, requestId, hash, QaGenerationOptions.Request.defaults());
    }

    private static QaPorts.NewGeneration request(UUID generationId, UUID requestId, String hash,
            QaGenerationOptions.Request options) {
        UUID session = UUID.randomUUID();
        UUID question = UUID.randomUUID();
        UUID answer = UUID.randomUUID();
        return new QaPorts.NewGeneration(generationId, session, UUID.randomUUID(), AccessLevel.STUDENT, question, answer, requestId, hash, List.of(QaPorts.MessageRef.user(question), QaPorts.MessageRef.assistant(answer)), new QaPorts.OriginSnapshot(QaPorts.OriginType.DIRECT, null, null, null, new io.github.iy88.project2.qa.QaViews.TitleSnapshots(null, null, null)), NOW.plusSeconds(120), options);
    }

    private GenerationIntake optionIntake() {
        return new GenerationIntake(entities, generations, contexts, outbox, Clock.fixed(NOW, ZoneOffset.UTC), QaGenerationOptions.Policy.dashScopeVerified());
    }

    private static QaPorts.NewGeneration withOptions(QaPorts.NewGeneration original,
            QaGenerationOptions.Request options) {
        return new QaPorts.NewGeneration(original.generationId(), original.sessionId(), original.actorId(), original.accessLevel(), original.questionVersionId(), original.answerVersionId(), original.requestId(), original.payloadHash(), original.orderedContext(), original.origin(), original.deadline(), options);
    }
}
