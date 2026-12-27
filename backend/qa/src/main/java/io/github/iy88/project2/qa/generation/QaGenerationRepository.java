package io.github.iy88.project2.qa.generation;

import java.time.Instant;
import java.util.Collection;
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

    @Query("""
            SELECT g FROM QaGenerationEntity g
            WHERE g.sessionId = :session AND (g.requestId = :request OR g.state IN :active)
            """)
    List<QaGenerationEntity> admissionRows(@Param("session") UUID session, @Param("request") UUID request,
            @Param("active") Collection<GenerationState> active);

    Optional<QaGenerationEntity> findByAnswerVersionId(UUID answerVersionId);

    List<QaGenerationEntity> findByAnswerVersionIdIn(Collection<UUID> answerVersionIds);

    String RECORDED_OUTPUT = """
            SELECT EXISTS (
                SELECT 1 FROM public.qa_llm_call_trace c
                JOIN public.qa_llm_message m ON m.message_id = c.output_message_id
                JOIN public.model_attempt a ON a.call_id = c.call_id AND a.outcome = 'SUCCEEDED'
                JOIN public.model_task t ON t.id = a.task_id AND t.state = 'SUCCEEDED'
                    AND t.result_ref = CAST(a.call_id AS text) AND t.execution_epoch = a.execution_epoch
                JOIN public.model_task_item item ON item.id = a.item_id AND item.task_id = t.id
                    AND item.state = 'SUCCEEDED' AND item.result_ref = t.result_ref
                WHERE c.generation_id = :generationId AND c.task_id = :taskId
                  AND c.answer_version_id = :answerId AND c.output_message_id = :answerId
                  AND c.purpose = 'QA_GENERATION' AND c.stage = 'GENERATE'
                  AND c.status = 'SUCCEEDED' AND c.sent_at IS NOT NULL AND c.ended_at IS NOT NULL
                  AND m.answer_version_id = :answerId AND m.role = 'ASSISTANT'
                  AND m.source = 'ASSISTANT_OUTPUT' AND m.content ~ '[^[:space:]]'
                  AND a.input_count > 0 AND a.input_count = (
                      SELECT count(*) FROM public.qa_llm_call_input i WHERE i.call_id = c.call_id)
                  AND EXISTS (SELECT 1 FROM public.qa_generation_model_stage s
                      WHERE s.task_id = c.task_id AND s.item_id = c.item_id AND s.stage = 'GENERATE'
                        AND s.generation_id = c.generation_id AND s.execution_epoch = a.execution_epoch
                        AND s.task_state IN ('RUNNING', 'SUCCEEDED'))
                  AND ((NOT :sealed AND c.output_status = 'PARTIAL'
                         AND m.message_status = 'STREAMING' AND m.sealed_at IS NULL)
                    OR (:sealed AND c.output_status = 'COMPLETE'
                         AND m.message_status = 'COMPLETED' AND m.sealed_at IS NOT NULL)))
            """;

    @Query(value = RECORDED_OUTPUT, nativeQuery = true)
    boolean hasRecordedOutput(@Param("generationId") UUID generationId, @Param("taskId") UUID taskId,
            @Param("answerId") UUID answerId, @Param("sealed") boolean sealed);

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
