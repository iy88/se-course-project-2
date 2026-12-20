package io.github.iy88.project2.runtime.recovery;

import io.github.iy88.project2.core.async.message.MessageEnvelope;
import io.github.iy88.project2.core.async.message.MessageIntent;
import io.github.iy88.project2.core.async.message.MessageKind;
import io.github.iy88.project2.core.async.outbox.OutboxStore;
import io.github.iy88.project2.core.async.runtime.AsyncRuntimeState;
import io.github.iy88.project2.core.async.runtime.RuntimeStateStore;

import java.nio.charset.StandardCharsets;
import java.time.Clock;
import java.time.Instant;
import java.util.UUID;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Component;
import org.springframework.transaction.annotation.Transactional;

@Component
@ConditionalOnProperty(name = "APP_ROLE", havingValue = "scheduler")
class RecoveryTrigger {
    static final String ROUTE = "runtime.recover";
    private final RuntimeStateStore runtime;
    private final OutboxStore outbox;
    private final Clock clock;
    private final long interval;

    RecoveryTrigger(RuntimeStateStore runtime, OutboxStore outbox, Clock clock,
            @Value("${RUNTIME_RECOVERY_INTERVAL_MS:30000}") long interval) {
        if (interval <= 0) {
            throw new IllegalArgumentException("RUNTIME_RECOVERY_INTERVAL_MS must be positive");
        }
        this.runtime = runtime;
        this.outbox = outbox;
        this.clock = clock;
        this.interval = interval;
    }

    @Scheduled(fixedDelayString = "${RUNTIME_RECOVERY_INTERVAL_MS:30000}")
    @Transactional
    public void trigger() {
        runtime.current().filter(state -> state.gateState() == AsyncRuntimeState.GateState.OPEN)
                .ifPresent(state -> outbox.persist(intent(state.recoveryEpoch(), clock.instant(), interval)));
    }

    static MessageIntent intent(UUID epoch, Instant now, long interval) {
        String window = ROUTE + ":" + epoch + ":" + interval + ":" + now.toEpochMilli() / interval;
        UUID id = UUID.nameUUIDFromBytes(window.getBytes(StandardCharsets.UTF_8));
        var envelope = new MessageEnvelope(UUID.randomUUID(), epoch, MessageKind.TASK, "1", "runtime",
                "runtime_recovery", id, 1, id, "project2.task", ROUTE, 1, id.toString(), null, null);
        return new MessageIntent(envelope, id.toString(), now);
    }
}
