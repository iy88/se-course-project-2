package io.github.iy88.project2.qa.stream;

import io.github.iy88.project2.qa.QaPorts;

import jakarta.persistence.EntityManager;

import java.util.List;
import java.util.Locale;
import java.util.Objects;
import java.util.UUID;

/**
 * Persists the single raw generation output message bound to an answer version. The message ID
 * is the answer version ID; only actual output opens the row. Call trace binding belongs to the
 * trace slice; this store owns the append-only raw message guarded by database triggers.
 */
public final class JpaOutputMessageStore implements QaPorts.OutputMessageStore {
    private static final String ROLE_ASSISTANT = "ASSISTANT";
    private static final String SOURCE_ASSISTANT_OUTPUT = "ASSISTANT_OUTPUT";
    private final EntityManager em;

    public JpaOutputMessageStore(EntityManager em) {
        this.em = Objects.requireNonNull(em, "em is required");
    }

    @Override
    public UUID openOutputMessageInTx(UUID answerVersionId) {
        if (answerVersionId == null) {
            throw new StreamException(StreamException.Code.INVALID_REQUEST,
                    "answerVersionId is required");
        }
        em.createNativeQuery("""
                INSERT INTO public.qa_llm_message
                    (message_id, role, message_status, content, thinking, source, answer_version_id)
                VALUES (?, 'ASSISTANT', 'PREPARING', '', NULL, 'ASSISTANT_OUTPUT', ?)
                ON CONFLICT DO NOTHING
                """).setParameter(1, answerVersionId).setParameter(2, answerVersionId)
                .executeUpdate();
        List<?> rows = em.createNativeQuery("""
                SELECT message_id, role, source, answer_version_id
                FROM public.qa_llm_message
                WHERE message_id = ? OR answer_version_id = ?
                """).setParameter(1, answerVersionId).setParameter(2, answerVersionId)
                .getResultList();
        if (rows.size() != 1) {
            throw new StreamException(StreamException.Code.TERMINAL_CONFLICT,
                    "answer output message identity conflicts with the answer version");
        }
        Object[] row = (Object[]) rows.getFirst();
        UUID messageId = uuid(row[0]);
        if (!answerVersionId.equals(messageId)
                || !ROLE_ASSISTANT.equals(text(row[1]))
                || !SOURCE_ASSISTANT_OUTPUT.equals(text(row[2]))
                || !answerVersionId.equals(uuid(row[3]))) {
            throw new StreamException(StreamException.Code.TERMINAL_CONFLICT,
                    "answer output message identity conflicts with the answer version");
        }
        return messageId;
    }

    @Override
    public void appendChannelInTx(UUID messageId, String channel, String textAppend) {
        if (messageId == null) {
            throw new StreamException(StreamException.Code.INVALID_REQUEST, "messageId is required");
        }
        if (channel == null) {
            throw new StreamException(StreamException.Code.INVALID_REQUEST, "channel is required");
        }
        if (textAppend == null || textAppend.isEmpty()) {
            throw new StreamException(StreamException.Code.INVALID_REQUEST,
                    "textAppend must not be empty");
        }
        String normalized = channel.toUpperCase(Locale.ROOT);
        int updated;
        if (StreamEvents.CHANNEL_CONTENT.equals(normalized)) {
            updated = em.createNativeQuery("""
                    UPDATE public.qa_llm_message
                    SET content = content || ?,
                        message_status = CASE WHEN message_status = 'PREPARING' THEN 'STREAMING'
                          ELSE message_status END,
                        updated_at = GREATEST(clock_timestamp(), updated_at)
                    WHERE message_id = ? AND sealed_at IS NULL
                      AND message_status IN ('PREPARING', 'STREAMING')
                      AND role = 'ASSISTANT' AND source = 'ASSISTANT_OUTPUT'
                      AND answer_version_id IS NOT NULL
                    """).setParameter(1, textAppend).setParameter(2, messageId).executeUpdate();
        } else if (StreamEvents.CHANNEL_THINKING.equals(normalized)) {
            updated = em.createNativeQuery("""
                    UPDATE public.qa_llm_message
                    SET thinking = COALESCE(thinking, '') || ?,
                        message_status = CASE WHEN message_status = 'PREPARING' THEN 'STREAMING'
                          ELSE message_status END,
                        updated_at = GREATEST(clock_timestamp(), updated_at)
                    WHERE message_id = ? AND sealed_at IS NULL
                      AND message_status IN ('PREPARING', 'STREAMING')
                      AND role = 'ASSISTANT' AND source = 'ASSISTANT_OUTPUT'
                      AND answer_version_id IS NOT NULL
                    """).setParameter(1, textAppend).setParameter(2, messageId).executeUpdate();
        } else {
            throw new StreamException(StreamException.Code.INVALID_REQUEST,
                    "unsupported message channel");
        }
        if (updated != 1) {
            throw new StreamException(StreamException.Code.STALE_GENERATION,
                    "output message is missing or already sealed");
        }
    }

    @Override
    public void sealOutputMessageInTx(UUID messageId, String terminalState) {
        if (messageId == null) {
            throw new StreamException(StreamException.Code.INVALID_REQUEST, "messageId is required");
        }
        String status = switch (terminalState == null ? "" : terminalState) {
            case "COMPLETED", "FAILED" -> terminalState;
            default -> throw new StreamException(StreamException.Code.INVALID_REQUEST,
                    "output message terminal state must be COMPLETED or FAILED");
        };
        int updated = em.createNativeQuery("""
                UPDATE public.qa_llm_message
                SET message_status = ?, sealed_at = clock_timestamp(),
                    updated_at = GREATEST(clock_timestamp(), updated_at)
                WHERE message_id = ? AND sealed_at IS NULL
                  AND message_status IN ('PREPARING', 'STREAMING')
                  AND role = 'ASSISTANT' AND source = 'ASSISTANT_OUTPUT'
                  AND answer_version_id = message_id
                  AND (? <> 'COMPLETED' OR content ~ '[^[:space:]]')
                """).setParameter(1, status).setParameter(2, messageId).setParameter(3, status)
                .executeUpdate();
        if (updated == 1) {
            return;
        }
        List<?> rows = em.createNativeQuery("""
                SELECT message_status, role, source, answer_version_id, content, sealed_at
                FROM public.qa_llm_message WHERE message_id = ?
                """).setParameter(1, messageId).getResultList();
        if (rows.isEmpty()) {
            if ("FAILED".equals(status)) {
                return;
            }
            throw new StreamException(StreamException.Code.TERMINAL_CONFLICT, "missing answer output");
        }
        Object[] row = (Object[]) rows.getFirst();
        if (!status.equals(text(row[0]))
                || !ROLE_ASSISTANT.equals(text(row[1]))
                || !SOURCE_ASSISTANT_OUTPUT.equals(text(row[2]))
                || !messageId.equals(uuid(row[3])) || row[5] == null
                || ("COMPLETED".equals(status) && (row[4] == null || text(row[4]).isBlank()))) {
            throw new StreamException(StreamException.Code.TERMINAL_CONFLICT,
                    "output message already sealed with a different terminal state");
        }
    }

    private static UUID uuid(Object value) {
        if (value == null) {
            return null;
        }
        return value instanceof UUID id ? id : UUID.fromString(value.toString());
    }

    private static String text(Object value) {
        return value == null ? null : value.toString();
    }
}
