package io.github.iy88.project2.qa.call;

import io.github.iy88.project2.qa.QaPorts;
import jakarta.persistence.EntityManager;
import java.time.Instant;
import java.time.OffsetDateTime;
import java.util.List;
import java.util.Objects;
import java.util.Optional;
import java.util.UUID;
import org.springframework.transaction.annotation.Transactional;

/**
 * Reads attempt metadata needed by the frozen QaPorts.LlmCall shape. V10 qa_llm_call stores only
 * the QA relation while model_attempt owns provider/model/timestamps/outcome; a public model read
 * port by callId is a reported contract gap until K/Q provides one.
 */
public class JpaLlmCallMetadataSource implements LlmCallMetadataSource {
    private final EntityManager entities;

    public JpaLlmCallMetadataSource(EntityManager entities) {
        this.entities = Objects.requireNonNull(entities, "entities");
    }

    @Override
    @Transactional(readOnly = true)
    public Optional<CallMetadata> read(UUID callId) {
        Objects.requireNonNull(callId, "callId");
        List<?> rows = entities.createNativeQuery("""
                SELECT answer_version_id, task_id, item_id, purpose, provider, model, pricing_version,
                       started_at, sent_at, ended_at, error_code, outcome, outbound_state
                FROM public.model_attempt WHERE call_id = :callId
                """).setParameter("callId", callId).getResultList();
        if (rows.isEmpty()) {
            return Optional.empty();
        }
        Object[] row = (Object[]) rows.getFirst();
        String outcome = text(row[11]);
        String outboundState = text(row[12]);
        QaPorts.CallStatus status;
        if ("SUCCEEDED".equals(outcome)) {
            status = QaPorts.CallStatus.SUCCEEDED;
        } else if ("UNKNOWN".equals(outcome)) {
            status = QaPorts.CallStatus.UNKNOWN;
        } else if ("FAILED".equals(outcome)) {
            status = QaPorts.CallStatus.FAILED;
        } else if ("SENT".equals(outboundState)) {
            status = QaPorts.CallStatus.SENT;
        } else if ("AUTHORIZED".equals(outboundState)) {
            status = QaPorts.CallStatus.OUTBOUND_AUTHORIZED;
        } else {
            status = QaPorts.CallStatus.PREPARED;
        }
        return Optional.of(new CallMetadata(uuid(row[0]), uuid(row[1]), uuid(row[2]),
                text(row[3]), text(row[4]), text(row[5]), text(row[6]), status,
                instant(row[7]), instant(row[8]), instant(row[9]), text(row[10])));
    }

    private static UUID uuid(Object value) {
        if (value == null) {
            return null;
        }
        if (value instanceof UUID id) {
            return id;
        }
        return UUID.fromString(value.toString());
    }

    private static String text(Object value) {
        return value == null ? null : value.toString();
    }

    private static Instant instant(Object value) {
        if (value == null) {
            return null;
        }
        if (value instanceof Instant instant) {
            return instant;
        }
        if (value instanceof java.sql.Timestamp timestamp) {
            return timestamp.toInstant();
        }
        if (value instanceof OffsetDateTime offset) {
            return offset.toInstant();
        }
        throw new IllegalStateException("Unexpected timestamp value");
    }
}
