package io.github.iy88.project2.qa.generation;

import jakarta.persistence.LockModeType;
import java.time.Instant;
import java.util.Optional;
import java.util.UUID;
import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.Lock;
import org.springframework.data.jpa.repository.Modifying;
import org.springframework.data.jpa.repository.Query;
import org.springframework.data.repository.query.Param;
import org.springframework.transaction.annotation.Transactional;

public interface QaGenerationModelStageRepository
        extends JpaRepository<QaGenerationModelStageEntity, UUID> {
    @Lock(LockModeType.PESSIMISTIC_WRITE)
    @Query("select s from QaGenerationModelStageEntity s where s.taskId = :taskId")
    Optional<QaGenerationModelStageEntity> findLockedByTaskId(@Param("taskId") UUID taskId);

    Optional<QaGenerationModelStageEntity>
            findFirstByGenerationIdAndStageAndTaskStateOrderByStageRevisionDesc(
                    UUID generationId, GenerationStage stage,
                    QaGenerationModelStageEntity.TaskState taskState);

    /** Clears only D5 working payloads after terminalization; metadata and references remain. */
    @Modifying(flushAutomatically = true)
    @Transactional
    @Query("update QaGenerationModelStageEntity s set s.resultPayload = null, "
            + "s.updatedAt = :clearedAt where s.generationId = :generationId "
            + "and s.resultPayload is not null")
    int clearResultPayloads(@Param("generationId") UUID generationId,
            @Param("clearedAt") Instant clearedAt);
}
