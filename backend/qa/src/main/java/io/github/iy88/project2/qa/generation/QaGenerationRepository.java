package io.github.iy88.project2.qa.generation;

import java.time.Instant;
import java.util.List;
import java.util.Optional;
import java.util.Set;
import java.util.UUID;
import org.springframework.data.domain.Pageable;
import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.Lock;
import org.springframework.data.jpa.repository.Query;
import org.springframework.data.repository.query.Param;
import jakarta.persistence.LockModeType;

public interface QaGenerationRepository extends JpaRepository<QaGenerationEntity, UUID> {
    Optional<QaGenerationEntity> findBySessionIdAndRequestId(UUID sessionId, UUID requestId);

    Optional<QaGenerationEntity> findByAnswerVersionId(UUID answerVersionId);

    @Lock(LockModeType.PESSIMISTIC_WRITE)
    @Query("select g from QaGenerationEntity g where g.id = :id and g.sessionId = :sessionId")
    Optional<QaGenerationEntity> findLocked(@Param("id") UUID id, @Param("sessionId") UUID sessionId);

    @Query("select count(g) from QaGenerationEntity g where g.sessionId = :sessionId "
            + "and g.state in :states")
    long countBySessionIdAndStateIn(@Param("sessionId") UUID sessionId,
            @Param("states") List<GenerationState> states);

    @Query("select g from QaGenerationEntity g where g.sessionId = :sessionId and g.state in :states")
    List<QaGenerationEntity> findActive(@Param("sessionId") UUID sessionId,
            @Param("states") List<GenerationState> states);

    @Lock(LockModeType.PESSIMISTIC_WRITE)
    @Query("select g from QaGenerationEntity g where g.id = :id")
    Optional<QaGenerationEntity> findLockedById(@Param("id") UUID id);

    @Lock(LockModeType.PESSIMISTIC_WRITE)
    @Query("select g from QaGenerationEntity g where g.answerVersionId = :answerVersionId")
    Optional<QaGenerationEntity> findLockedByAnswerVersionId(@Param("answerVersionId") UUID answerVersionId);

    @Query("select count(g) from QaGenerationEntity g where g.sessionId = :sessionId "
            + "and g.state in :states and (g.answerVersionId in :versionIds "
            + "or exists (select c from QaGenerationContextEntity c where c.id.generationId = g.id "
            + "and (c.questionVersionId in :versionIds or c.answerVersionId in :versionIds)))")
    long countIntersecting(@Param("sessionId") UUID sessionId, @Param("states") List<GenerationState> states,
            @Param("versionIds") Set<UUID> versionIds);

    @Query("select g from QaGenerationEntity g where g.state in :states "
            + "and g.generationDeadline <= :now order by g.generationDeadline, g.id")
    List<QaGenerationEntity> findOverdue(@Param("states") List<GenerationState> states,
            @Param("now") Instant now, Pageable pageable);

    @Query(value = """
            SELECT generation_id, task_id, attempt_id, producer_execution_epoch, final_batch_no
            FROM public.model_completion_receipt WHERE task_id = :taskId
            """, nativeQuery = true)
    List<Object[]> findCompletionReceiptRowsByTaskId(@Param("taskId") UUID taskId);

    default Optional<GenerationCompletionReceipt> findCompletionReceiptByTaskId(UUID taskId) {
        if (taskId == null) {
            return Optional.empty();
        }
        List<Object[]> rows = findCompletionReceiptRowsByTaskId(taskId);
        return rows == null || rows.isEmpty() ? Optional.empty()
                : Optional.of(toCompletionReceipt(rows.getFirst()));
    }

    @Query(value = """
            SELECT generation_id, task_id, attempt_id, producer_execution_epoch, final_batch_no
            FROM public.model_completion_receipt WHERE generation_id = :generationId
            ORDER BY created_at DESC, task_id DESC LIMIT 1
            """, nativeQuery = true)
    List<Object[]> findLatestCompletionReceiptRows(@Param("generationId") UUID generationId);

    default Optional<GenerationCompletionReceipt> findLatestCompletionReceipt(UUID generationId) {
        if (generationId == null) {
            return Optional.empty();
        }
        List<Object[]> rows = findLatestCompletionReceiptRows(generationId);
        return rows == null || rows.isEmpty() ? Optional.empty()
                : Optional.of(toCompletionReceipt(rows.getFirst()));
    }

    @Query(value = """
            SELECT event_type, payload->>'code', created_at
            FROM public.qa_stream_event
            WHERE session_id = :sessionId AND answer_version_id = :answerVersionId
              AND event_type IN ('completed', 'failed')
            ORDER BY seq DESC LIMIT 1
            """, nativeQuery = true)
    List<Object[]> findTerminalStreamEventRows(@Param("sessionId") UUID sessionId,
            @Param("answerVersionId") UUID answerVersionId);

    default Optional<CommittedStreamTerminal> findTerminalStreamEvent(UUID sessionId, UUID answerVersionId) {
        if (sessionId == null || answerVersionId == null) {
            return Optional.empty();
        }
        List<Object[]> rows = findTerminalStreamEventRows(sessionId, answerVersionId);
        if (rows == null || rows.isEmpty()) {
            return Optional.empty();
        }
        Object[] row = rows.getFirst();
        String state = "completed".equals(row[0]) ? "COMPLETED" : "FAILED";
        String failureCode = row[1] == null ? null : row[1].toString();
        Instant endedAt = toInstant(row[2]);
        if (endedAt == null) {
            return Optional.empty();
        }
        return Optional.of(new CommittedStreamTerminal(state, failureCode, endedAt));
    }

    private static GenerationCompletionReceipt toCompletionReceipt(Object[] row) {
        return new GenerationCompletionReceipt((UUID) row[0], (UUID) row[1], (UUID) row[2],
                ((Number) row[3]).longValue(), ((Number) row[4]).longValue());
    }

    private static Instant toInstant(Object value) {
        if (value instanceof Instant instant) {
            return instant;
        }
        if (value instanceof java.sql.Timestamp timestamp) {
            return timestamp.toInstant();
        }
        if (value instanceof java.time.OffsetDateTime offsetDateTime) {
            return offsetDateTime.toInstant();
        }
        return null;
    }

    record CommittedStreamTerminal(String terminalState, String failureCode, Instant endedAt) { }
}
