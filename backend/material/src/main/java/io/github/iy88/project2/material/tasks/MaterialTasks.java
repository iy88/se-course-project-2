package io.github.iy88.project2.material.tasks;

import io.github.iy88.project2.contracts.course.IndexMessageCodec;
import io.github.iy88.project2.contracts.course.PublicationPort;
import io.github.iy88.project2.core.async.message.MessageEnvelope;
import io.github.iy88.project2.core.async.message.MessageIntent;
import io.github.iy88.project2.core.async.message.MessageKind;
import io.github.iy88.project2.core.async.outbox.OutboxRoute;
import io.github.iy88.project2.core.async.outbox.OutboxStore;
import io.github.iy88.project2.core.async.runtime.AsyncRuntimeState;
import io.github.iy88.project2.core.async.runtime.RuntimeStateStore;
import io.github.iy88.project2.material.kernel.MaterialFailure;

import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.time.Instant;
import java.util.HexFormat;
import java.util.List;
import java.util.Optional;
import java.util.UUID;
import org.springframework.stereotype.Component;

/** Outbox tasks owned by the material slice. Tasks only carry identifiers, never file content. */
@Component
public class MaterialTasks {
    public static final String EXCHANGE = "project2.task";
    public static final String EXTRACT_ROUTING_KEY = "material.extract";
    public static final String EXTRACT_QUEUE = "project2.task.material.extract";
    public static final String CLEANUP_ROUTING_KEY = "material.cleanup";
    public static final String CLEANUP_QUEUE = "project2.task.material.cleanup";
    public static final String PRODUCER = "material";
    public static final String EXTRACTION_TYPE = "material_extraction";
    public static final String CLEANUP_TYPE = "material_cleanup";
    public static final String INDEX_WRITE_TYPE = "material_index_write";
    public static final String INDEX_CLEANUP_TYPE = "material_index_cleanup";
    public static final OutboxRoute EXTRACT_ROUTE = new OutboxRoute(EXCHANGE, EXTRACT_ROUTING_KEY);
    public static final OutboxRoute CLEANUP_ROUTE = new OutboxRoute(EXCHANGE, CLEANUP_ROUTING_KEY);
    public static final OutboxRoute INDEX_WRITE_ROUTE = new OutboxRoute(
            IndexMessageCodec.DESTINATION, IndexMessageCodec.MATERIAL_ROUTING_KEY);
    public static final OutboxRoute INDEX_CLEANUP_ROUTE = new OutboxRoute(
            IndexMessageCodec.DESTINATION, IndexMessageCodec.CLEANUP_ROUTING_KEY);
    /** Routes published by the material publisher; course.search stays with the course publisher. */
    public static final List<OutboxRoute> PUBLISHED_ROUTES = List.of(
            EXTRACT_ROUTE, CLEANUP_ROUTE, INDEX_WRITE_ROUTE, INDEX_CLEANUP_ROUTE);

    private static final IndexMessageCodec INDEX_CODEC = new IndexMessageCodec();
    private final RuntimeStateStore runtime;
    private final OutboxStore store;

    public MaterialTasks(RuntimeStateStore runtime, OutboxStore store) {
        this.runtime = runtime;
        this.store = store;
    }

    public Optional<UUID> openEpoch() {
        return runtime.current().filter(state -> state.gateState() == AsyncRuntimeState.GateState.OPEN)
                .map(AsyncRuntimeState::recoveryEpoch);
    }

    public void extraction(UUID versionId, int attempt, int dispatchNo, Instant when) {
        UUID epoch = openEpoch().orElseThrow(() -> MaterialFailure.unavailable(
                "Material extraction is temporarily unavailable."));
        String payloadRef = versionId + ":" + attempt;
        int actualDispatchNo = nextDispatchNo(epoch, EXTRACT_ROUTE, versionId, dispatchNo);
        var envelope = new MessageEnvelope(UUID.randomUUID(), epoch, MessageKind.TASK, "1", PRODUCER,
                EXTRACTION_TYPE, versionId, 1, versionId, EXCHANGE, EXTRACT_ROUTING_KEY, actualDispatchNo,
                payloadRef, null, null);
        store.persist(new MessageIntent(envelope, digest(payloadRef + ":" + actualDispatchNo), when));
    }

    public void cleanup(UUID objectId, String objectKey, Instant when) {
        cleanup(objectId, objectKey, 1, when);
    }

    public void cleanup(UUID objectId, String objectKey, int dispatchNo, Instant when) {
        UUID epoch = openEpoch().orElseThrow(() -> MaterialFailure.unavailable(
                "Object cleanup is temporarily unavailable."));
        String payloadRef = objectId + ":" + objectKey;
        int actualDispatchNo = nextDispatchNo(epoch, CLEANUP_ROUTE, objectId, dispatchNo);
        var envelope = new MessageEnvelope(UUID.randomUUID(), epoch, MessageKind.TASK, "1", PRODUCER,
                CLEANUP_TYPE, objectId, 1, objectId, EXCHANGE, CLEANUP_ROUTING_KEY, actualDispatchNo, payloadRef, null,
                null);
        store.persist(new MessageIntent(envelope, digest(payloadRef), when));
    }

    public Optional<OutboxStore.Dispatch> latestDispatch(OutboxRoute route, UUID eventOrTaskId) {
        return openEpoch().flatMap(epoch -> {
            var latest = store.latestDispatch(epoch, route, eventOrTaskId);
            return latest == null ? Optional.empty() : latest;
        });
    }

    private int nextDispatchNo(UUID epoch, OutboxRoute route, UUID eventOrTaskId, int proposed) {
        var latest = store.latestDispatch(epoch, route, eventOrTaskId);
        return latest == null ? proposed
                : latest.map(dispatch -> Math.max(proposed, dispatch.dispatchNo() + 1)).orElse(proposed);
    }

    public void indexWrite(PublicationPort.Intent intent, Instant when) {
        UUID epoch = openEpoch().orElseThrow(() -> MaterialFailure.unavailable(
                "Index publication is temporarily unavailable."));
        IndexMessageCodec.RoutedPayload routed = INDEX_CODEC.encode(intent);
        PublicationPort.Candidate candidate = intent.candidate();
        // Extraction already uses the version ID on the same exchange and dispatch number.
        UUID taskId = UUID.nameUUIDFromBytes((INDEX_WRITE_TYPE + ":" + candidate.candidateId())
                .getBytes(StandardCharsets.UTF_8));
        var envelope = new MessageEnvelope(UUID.randomUUID(), epoch, MessageKind.TASK,
                IndexMessageCodec.SCHEMA_VERSION, PRODUCER, INDEX_WRITE_TYPE, candidate.subjectId(),
                candidate.publicationEpoch(), taskId, IndexMessageCodec.DESTINATION,
                routed.routingKey(), 1, routed.payloadRef(), null, null);
        store.persist(new MessageIntent(envelope,
                digest(routed.routingKey() + ":" + routed.payloadRef()), when));
    }

    public void indexCleanup(PublicationPort.RetiredScope retired, Instant when) {
        UUID epoch = openEpoch().orElseThrow(() -> MaterialFailure.unavailable(
                "Index cleanup is temporarily unavailable."));
        IndexMessageCodec.RoutedPayload routed = INDEX_CODEC.encode(retired);
        PublicationPort.Candidate candidate = retired.candidate();
        UUID taskId = UUID.nameUUIDFromBytes((routed.routingKey() + ":" + candidate.kind() + ":"
                + candidate.subjectId() + ":" + candidate.candidateId() + ":" + candidate.publicationEpoch()
                + ":" + candidate.inputDigest() + ":" + retired.scope()).getBytes(StandardCharsets.UTF_8));
        var envelope = new MessageEnvelope(UUID.randomUUID(), epoch, MessageKind.TASK,
                IndexMessageCodec.SCHEMA_VERSION, PRODUCER, INDEX_CLEANUP_TYPE, candidate.subjectId(),
                candidate.publicationEpoch(), taskId, IndexMessageCodec.DESTINATION,
                routed.routingKey(), 1, routed.payloadRef(), null, null);
        store.persist(new MessageIntent(envelope,
                digest(routed.routingKey() + ":" + routed.payloadRef()), when));
    }

    private static String digest(String value) {
        try {
            byte[] bytes = MessageDigest.getInstance("SHA-256").digest(value.getBytes(StandardCharsets.UTF_8));
            return HexFormat.of().formatHex(bytes);
        } catch (NoSuchAlgorithmException missing) {
            throw new IllegalStateException("SHA-256 is unavailable.", missing);
        }
    }
}
