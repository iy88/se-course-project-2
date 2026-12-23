package io.github.iy88.project2.qa.attachment;

import jakarta.persistence.LockModeType;
import java.time.Instant;
import java.util.Collection;
import java.util.List;
import java.util.Optional;
import java.util.UUID;
import org.springframework.data.domain.Pageable;
import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.Lock;
import org.springframework.data.jpa.repository.Query;
import org.springframework.data.repository.query.Param;

public interface QaAttachmentRepository extends JpaRepository<QaAttachmentEntity, UUID> {
    Optional<QaAttachmentEntity> findByIdAndSessionId(UUID id, UUID sessionId);

    Optional<QaAttachmentEntity> findByObjectId(UUID objectId);

    boolean existsByObjectId(UUID objectId);

    @Lock(LockModeType.PESSIMISTIC_WRITE)
    @Query("select a from QaAttachmentEntity a where a.id = :id and a.sessionId = :sessionId")
    Optional<QaAttachmentEntity> findLocked(@Param("id") UUID id, @Param("sessionId") UUID sessionId);

    @Lock(LockModeType.PESSIMISTIC_WRITE)
    @Query("select a from QaAttachmentEntity a where a.sessionId = :sessionId and a.id in :ids order by a.id")
    List<QaAttachmentEntity> lockOwned(@Param("sessionId") UUID sessionId, @Param("ids") Collection<UUID> ids);

    @Query("select a from QaAttachmentEntity a where a.sessionId = :sessionId and a.id in :ids")
    List<QaAttachmentEntity> findOwned(@Param("sessionId") UUID sessionId, @Param("ids") Collection<UUID> ids);

    @Query("""
            select a from QaAttachmentEntity a
            where a.objectMissingAt is null and (a.revoked = true or
                (a.expiresAt <= :now and exists
                    (select e.id from QaAttachmentExtractionEntity e where e.attachmentId = a.id)))
            order by a.expiresAt, a.id
            """)
    List<QaAttachmentEntity> findExpired(@Param("now") Instant now, Pageable pageable);

    @Lock(LockModeType.PESSIMISTIC_WRITE)
    @Query("select a from QaAttachmentEntity a where a.sessionId = :sessionId order by a.id")
    List<QaAttachmentEntity> lockBySessionId(@Param("sessionId") UUID sessionId);
}
