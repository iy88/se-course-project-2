package io.github.iy88.project2.qa.generation;

import io.github.iy88.project2.core.async.message.MessageEnvelope;
import io.github.iy88.project2.core.async.message.MessageIntent;
import io.github.iy88.project2.core.async.message.MessageKind;
import io.github.iy88.project2.core.async.outbox.OutboxStore;
import io.github.iy88.project2.core.async.runtime.AsyncRuntimeState;
import io.github.iy88.project2.core.async.runtime.RuntimeStateStore;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.time.Instant;
import java.util.HexFormat;
import java.util.List;
import java.util.Objects;
import java.util.UUID;

/**
 * Persists generation-owned outbox intents inside the caller transaction. Only identifiers and
 * coordinates are written; media, prompts and provider payloads stay in their owning stores.
 */
public final class GenerationOutbox {
    private static final List<String> MODEL_ROUTES = List.of(
            QaGenerationTopology.MODEL_QUERY_EMBEDDING,
            QaGenerationTopology.MODEL_RERANK,
            QaGenerationTopology.MODEL_GENERATE);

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
            Instant availableAt) {
        Objects.requireNonNull(generationId, "generationId");
        Objects.requireNonNull(availableAt, "availableAt");
        String payloadRef = codec.encodeTask(new GenerationPayloads.GenerationTask(
                generationId, stageRevision, dispatchNo));
        persist(QaGenerationTopology.QA_GENERATION_TYPE, QaGenerationTopology.QA_GENERATION,
                generationId, stageRevision, generationId, dispatchNo, payloadRef, availableAt);
    }

    public void scheduleDeadlineInTx(UUID generationId, Instant deadline) {
        Objects.requireNonNull(generationId, "generationId");
        Objects.requireNonNull(deadline, "deadline");
        String payloadRef = codec.encodeDeadline(new GenerationPayloads.Deadline(
                generationId, deadline.toEpochMilli()));
        persist(QaGenerationTopology.QA_DEADLINE_TYPE, QaGenerationTopology.QA_DEADLINE,
                generationId, 1, generationId, 1, payloadRef, deadline);
    }

    public void dispatchModelTaskInTx(String logicalRoute, UUID taskId, UUID itemId, UUID sourceId,
            long sourceVersion, int dispatchNo, Instant availableAt) {
        if (!MODEL_ROUTES.contains(logicalRoute)) {
            throw new IllegalArgumentException("unknown model task route " + logicalRoute);
        }
        String payloadRef = codec.encodeModelTask(new GenerationPayloads.ModelTask(taskId, itemId, dispatchNo));
        persist(QaGenerationTopology.MODEL_TASK_TYPE, logicalRoute, sourceId, sourceVersion,
                taskId, dispatchNo, payloadRef, availableAt);
    }

    public void completeModelTaskInTx(UUID taskId, UUID businessRef, String state, String resultRef,
            Instant availableAt) {
        String payloadRef = codec.encodeModelCompleted(
                new GenerationPayloads.ModelCompleted(taskId, businessRef, state, resultRef));
        persist(QaGenerationTopology.MODEL_COMPLETED_TYPE, QaGenerationTopology.MODEL_COMPLETED_QA,
                taskId, 1, businessRef, 1, payloadRef, availableAt);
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
