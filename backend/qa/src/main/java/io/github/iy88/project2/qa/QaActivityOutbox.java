package io.github.iy88.project2.qa;

import io.github.iy88.project2.core.async.message.MessageEnvelope;
import io.github.iy88.project2.core.async.message.MessageIntent;
import io.github.iy88.project2.core.async.message.MessageKind;
import io.github.iy88.project2.core.async.outbox.OutboxStore;
import io.github.iy88.project2.core.async.runtime.AsyncRuntimeState;
import io.github.iy88.project2.core.async.runtime.RuntimeStateStore;
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.stereotype.Service;

import java.util.UUID;

/** Writes the question-accepted statistics event into the shared transactional outbox. */
@Service
public class QaActivityOutbox implements QaPorts.ActivityPublisher {
    static final String DESTINATION = "qa.question-accepted.statistics";
    static final String ROUTING_KEY = "qa.question-accepted.statistics.0";
    private static final String SCHEMA_VERSION = "1";
    private static final String PRODUCER = "qa";
    private static final String SOURCE_TYPE = "qa.question-activity";

    private final OutboxStore outbox;
    private final RuntimeStateStore runtime;

    @Autowired
    public QaActivityOutbox(ObjectProvider<OutboxStore> outbox,
            ObjectProvider<RuntimeStateStore> runtime) {
        this(outbox.getIfAvailable(), runtime.getIfAvailable());
    }

    QaActivityOutbox(OutboxStore outbox, RuntimeStateStore runtime) {
        this.outbox = outbox;
        this.runtime = runtime;
    }

    @Override
    public void publish(QaPorts.QuestionActivity activity) {
        if (outbox == null || runtime == null) {
            return;
        }
        UUID recoveryEpoch = runtime.current()
                .filter(state -> state.gateState() == AsyncRuntimeState.GateState.OPEN)
                .map(AsyncRuntimeState::recoveryEpoch)
                .orElseThrow(QaFailure::unavailable);
        MessageEnvelope envelope = new MessageEnvelope(UUID.randomUUID(), recoveryEpoch,
                MessageKind.EVENT, SCHEMA_VERSION, PRODUCER, SOURCE_TYPE, activity.sessionId(), 1,
                activity.eventId(), DESTINATION, ROUTING_KEY, 1, activity.eventId().toString(), null,
                null);
        outbox.persist(new MessageIntent(envelope, "qa-question-activity:" + activity.eventId(),
                activity.occurredAt()));
    }
}
