package io.github.iy88.project2.account.profile;

import io.github.iy88.project2.account.kernel.AccountLifecycleFailure;
import io.github.iy88.project2.core.async.consumer.DeliveryDisposition;
import io.github.iy88.project2.core.async.message.MessageEnvelope;
import io.github.iy88.project2.core.async.message.MessageIntent;
import io.github.iy88.project2.core.async.message.MessageKind;
import io.github.iy88.project2.core.async.outbox.OutboxRoute;
import io.github.iy88.project2.core.async.outbox.OutboxStore;
import io.github.iy88.project2.core.async.runtime.AsyncRuntimeState;
import io.github.iy88.project2.core.async.runtime.RuntimeStateStore;

import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.time.Instant;
import java.util.HexFormat;
import java.util.Optional;
import java.util.UUID;

import org.springframework.stereotype.Component;

/** Outbox tasks owned by the account profile capability. */
@Component
public class AccountAvatarCleanupTasks {
    public static final String EXCHANGE = "project2.task";
    public static final String ROUTING_KEY = "account.avatar-cleanup";
    public static final String QUEUE = "project2.task.account.avatar-cleanup";
    public static final String TASK_TYPE = "account_avatar_cleanup";
    public static final String PRODUCER = "account";
    public static final OutboxRoute ROUTE = new OutboxRoute(EXCHANGE, ROUTING_KEY);

    private static final String SCHEMA_VERSION = "1";

    private final RuntimeStateStore runtime;
    private final OutboxStore store;

    public AccountAvatarCleanupTasks(RuntimeStateStore runtime, OutboxStore store) {
        this.runtime = runtime;
        this.store = store;
    }

    public Optional<UUID> openEpoch() {
        return runtime.current().filter(state -> state.gateState() == AsyncRuntimeState.GateState.OPEN)
                .map(AsyncRuntimeState::recoveryEpoch);
    }

    public OutboxStore store() {
        return store;
    }

    public void schedule(UUID cleanupId, String objectKey, int dispatchNo, Instant availableAt) {
        if (cleanupId == null || !AvatarObjectKeys.valid(objectKey) || dispatchNo < 1 || availableAt == null) {
            throw new IllegalArgumentException("Avatar cleanup task is invalid");
        }
        UUID epoch = openEpoch().orElseThrow(AccountLifecycleFailure::unavailable);
        var envelope = new MessageEnvelope(UUID.randomUUID(), epoch, MessageKind.TASK, SCHEMA_VERSION, PRODUCER,
                TASK_TYPE, cleanupId, 1, cleanupId, EXCHANGE, ROUTING_KEY, dispatchNo, objectKey, null, null);
        store.persist(new MessageIntent(envelope,
                digest(cleanupId + ":" + objectKey + ":" + dispatchNo), availableAt));
    }

    void recover(AccountAvatarCleanupEntity row, UUID epoch, Instant now) {
        var latest = store.latestDispatch(epoch, ROUTE, row.id());
        if (latest.isPresent()) {
            var dispatch = latest.get();
            if ("PENDING".equals(dispatch.publishState()) || (dispatch.confirmedAt() != null
                    && dispatch.confirmedAt().isAfter(now.minusSeconds(30)))) {
                return;
            }
        }
        int next = latest.map(dispatch -> dispatch.dispatchNo() + 1).orElse(row.attempts() + 1);
        schedule(row.id(), row.objectKey(), next, row.availableAt());
    }

    void retry(AccountAvatarCleanupEntity row, UUID epoch) {
        int next = store.latestDispatch(epoch, ROUTE, row.id())
                .map(dispatch -> dispatch.dispatchNo() + 1).orElse(row.attempts() + 1);
        schedule(row.id(), row.objectKey(), next, row.availableAt());
    }

    public Optional<DeliveryDisposition> deliveryFence(MessageEnvelope envelope) {
        if (!isCleanupTask(envelope)) {
            return Optional.of(DeliveryDisposition.STALE);
        }
        var state = runtime.current();
        if (state.isEmpty()) {
            return Optional.of(DeliveryDisposition.DEFERRED);
        }
        if (!state.get().recoveryEpoch().equals(envelope.recoveryEpoch())) {
            return Optional.of(DeliveryDisposition.STALE);
        }
        return state.get().gateState() == AsyncRuntimeState.GateState.OPEN
                ? Optional.empty() : Optional.of(DeliveryDisposition.DEFERRED);
    }

    private static boolean isCleanupTask(MessageEnvelope envelope) {
        return envelope.kind() == MessageKind.TASK && SCHEMA_VERSION.equals(envelope.schemaVersion())
                && PRODUCER.equals(envelope.producer()) && TASK_TYPE.equals(envelope.sourceType())
                && EXCHANGE.equals(envelope.destination()) && ROUTING_KEY.equals(envelope.routingKey())
                && envelope.sourceVersion() == 1
                && envelope.eventOrTaskId().equals(envelope.sourceId())
                && AvatarObjectKeys.valid(envelope.payloadRef());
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
