package io.github.iy88.project2.qa.generation;

import jakarta.persistence.LockModeType;
import java.util.Optional;
import java.util.UUID;
import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.Lock;
import org.springframework.data.jpa.repository.Query;
import org.springframework.data.repository.query.Param;

public interface QaGenerationModelStageRepository
        extends JpaRepository<QaGenerationModelStageEntity, UUID> {
    @Lock(LockModeType.PESSIMISTIC_WRITE)
    @Query("select s from QaGenerationModelStageEntity s where s.taskId = :taskId")
    Optional<QaGenerationModelStageEntity> findLockedByTaskId(@Param("taskId") UUID taskId);

    Optional<QaGenerationModelStageEntity>
            findFirstByGenerationIdAndStageAndTaskStateOrderByStageRevisionDesc(
                    UUID generationId, GenerationStage stage,
                    QaGenerationModelStageEntity.TaskState taskState);
}
