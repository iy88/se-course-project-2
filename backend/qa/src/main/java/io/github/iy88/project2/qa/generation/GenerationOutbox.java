package io.github.iy88.project2.qa.generation;

import io.github.iy88.project2.core.async.message.MessageEnvelope;
import io.github.iy88.project2.core.async.message.MessageIntent;
import io.github.iy88.project2.core.async.message.MessageKind;
import io.github.iy88.project2.core.async.outbox.OutboxRoute;
import io.github.iy88.project2.core.async.outbox.OutboxStore;
import io.github.iy88.project2.core.async.runtime.AsyncRuntimeState;
import io.github.iy88.project2.core.async.runtime.RuntimeStateStore;
import io.github.iy88.project2.qa.QaGenerationOptions;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.time.Instant;
import java.util.HexFormat;
import java.util.Objects;
import java.util.Optional;
import java.util.UUID;

/**
 * Persists generation-owned outbox intents inside the caller transaction. Only identifiers and
 * coordinates are written; media, prompts and provider payloads stay in their owning stores.
 */
public final class GenerationOutbox {
    private final RuntimeStateStore runtime;
    private final OutboxStore store;
    private final QaGenerationTopology topology;
    private final GenerationPayloadCodec codec = new GenerationPayloadCodec();

    public GenerationOutbox(RuntimeStateStore runtime, OutboxStore store, QaGenerationTopology topology) {
        this.runtime = Objects.requireNonNull(runtime);
        this.store = Objects.requireNonNull(store);
        this.topology = Objects.requireNonNull(topology);
    }

    public QaGenerationTopology topology() {
        return topology;
    }

    public void dispatchGenerationInTx(UUID generationId, long stageRevision, int dispatchNo,
            Instant availableAt, QaGenerationOptions.Frozen options) {
        Objects.requireNonNull(generationId, "generationId");
        Objects.requireNonNull(availableAt, "availableAt");
        Objects.requireNonNull(options, "options");
        String payloadRef = codec.encodeTask(new GenerationPayloads.GenerationTask(
                generationId, stageRevision, dispatchNo, options));
        persist(QaGenerationTopology.QA_GENERATION_TYPE, QaGenerationTopology.QA_GENERATION,
                generationId, stageRevision, generationId, dispatchNo, payloadRef, availableAt);
    }

    public void scheduleDeadlineInTx(UUID generationId, Instant deadline) {
        Objects.requireNonNull(generationId, "generationId");
        Objects.requireNonNull(deadline, "deadline");
        String payloadRef = codec.encodeDeadline(new GenerationPayloads.Deadline(
                generationId, deadline.toEpochMilli()));
        persist(QaGenerationTopology.QA_DEADLINE_TYPE, QaGenerationTopology.QA_DEADLINE,
                generationId, 1, deadlineId(generationId, deadline.toEpochMilli()), 1, payloadRef, deadline);
    }

    public Optional<UUID> lockOpenEpoch() {
        return runtime.lockCurrent()
                .filter(state -> state.gateState() == AsyncRuntimeState.GateState.OPEN)
                .map(AsyncRuntimeState::recoveryEpoch);
    }

    public Optional<OutboxStore.Dispatch> titleDispatch(UUID epoch, UUID taskId, int dispatchNo) {
        var route = new OutboxRoute(QaGenerationTopology.TASK_EXCHANGE,
                topology.taskRoutingKey(QaGenerationTopology.MODEL_GENERATE, taskId));
        return store.latestDispatch(epoch, route, taskId)
                .filter(dispatch -> dispatch.dispatchNo() == dispatchNo)
                .filter(dispatch -> !"SUPERSEDED".equals(dispatch.publishState()));
    }

    public void dispatchTitleInTx(UUID taskId, int dispatchNo, Instant availableAt) {
        Objects.requireNonNull(taskId, "taskId");
        Objects.requireNonNull(availableAt, "availableAt");
        // Titles share generation capacity and carry only a reference to their own task row.
        persist(QaGenerationTopology.QA_TITLE_TYPE, QaGenerationTopology.MODEL_GENERATE, taskId, dispatchNo,
                taskId, dispatchNo, taskId.toString(), availableAt);
    }

    public void dispatchModelInTx(String route, GenerationPayloads.ModelTask task, Instant availableAt) {
        Objects.requireNonNull(task, "task");
        Objects.requireNonNull(availableAt, "availableAt");
        if (route == null || !QaGenerationTopology.MODEL_TASK_ROUTES.contains(route)) {
            throw new IllegalArgumentException("unknown model task route " + route);
        }
        String payloadRef = codec.encodeModelTask(task);
        persist(QaGenerationTopology.MODEL_TASK_TYPE, route, task.taskId(), task.dispatchNo(),
                task.taskId(), task.dispatchNo(), payloadRef, availableAt);
    }

    public void completeModelInTx(GenerationPayloads.ModelCompleted completed, Instant availableAt) {
        Objects.requireNonNull(completed, "completed");
        Objects.requireNonNull(availableAt, "availableAt");
        String payloadRef = codec.encodeModelCompleted(completed);
        persist(QaGenerationTopology.MODEL_COMPLETED_TYPE, QaGenerationTopology.MODEL_COMPLETED_QA,
                completed.businessRef(), 1, completionId(completed.taskId()), 1, payloadRef, availableAt);
    }

    // Each task and its follow-up share an exchange and dispatch number. The outbox
    // unique key excludes routingKey, so their identifiers must be distinct and stable.
    public static UUID deadlineId(UUID generationId, long deadlineEpochMs) {
        String identity = "qa.deadline:" + generationId + ":" + deadlineEpochMs;
        return UUID.nameUUIDFromBytes(identity.getBytes(StandardCharsets.UTF_8));
    }

    public static UUID completionId(UUID taskId) {
        return UUID.nameUUIDFromBytes(("model.completed.qa:" + taskId).getBytes(StandardCharsets.UTF_8));
    }

    private void persist(String sourceType, String logicalRoute, UUID sourceId, long sourceVersion,
            UUID eventOrTaskId, int dispatchNo, String payloadRef, Instant availableAt) {
        UUID epoch = openEpoch();
        String routingKey = topology.taskRoutingKey(logicalRoute, sourceId);
        var envelope = new MessageEnvelope(UUID.randomUUID(), epoch, MessageKind.TASK,
                QaGenerationTopology.SCHEMA_VERSION, QaGenerationTopology.PRODUCER, sourceType,
                sourceId, sourceVersion, eventOrTaskId, QaGenerationTopology.TASK_EXCHANGE,
                routingKey, dispatchNo, payloadRef, null, null);
        String dedupe = digest(logicalRoute + ":" + dispatchNo + ":" + payloadRef);
        store.persist(new MessageIntent(envelope, dedupe, availableAt));
    }

    private UUID openEpoch() {
        return runtime.current()
                .filter(state -> state.gateState() == AsyncRuntimeState.GateState.OPEN)
                .map(AsyncRuntimeState::recoveryEpoch)
                .orElseThrow(() -> new IllegalStateException("Async runtime is not open for generation outbox"));
    }

    public static String digest(String value) {
        try {
            return HexFormat.of().formatHex(
                    MessageDigest.getInstance("SHA-256").digest(value.getBytes(StandardCharsets.UTF_8)));
        } catch (NoSuchAlgorithmException missing) {
            throw new IllegalStateException("SHA-256 is unavailable", missing);
        }
    }
}
