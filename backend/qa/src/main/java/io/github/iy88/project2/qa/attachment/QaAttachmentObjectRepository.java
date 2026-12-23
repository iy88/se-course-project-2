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

public interface QaAttachmentObjectRepository extends JpaRepository<QaAttachmentObjectEntity, UUID> {
    @Lock(LockModeType.PESSIMISTIC_WRITE)
    @Query("select o from QaAttachmentObjectEntity o where o.id = :id")
    Optional<QaAttachmentObjectEntity> findLocked(@Param("id") UUID id);

    @Lock(LockModeType.PESSIMISTIC_WRITE)
    @Query("select o from QaAttachmentObjectEntity o where o.id in :ids order by o.id")
    List<QaAttachmentObjectEntity> lockByIds(@Param("ids") Collection<UUID> ids);

    @Query("""
            select o.id from QaAttachmentObjectEntity o
            where ((o.objectState in (
                      io.github.iy88.project2.qa.attachment.QaAttachmentObjectState.STAGED,
                      io.github.iy88.project2.qa.attachment.QaAttachmentObjectState.CLEANUP_PENDING)
                    and o.createdAt <= :cutoff)
                or o.objectState = io.github.iy88.project2.qa.attachment.QaAttachmentObjectState.CLEANUP_CLAIMED
                or (o.objectState = io.github.iy88.project2.qa.attachment.QaAttachmentObjectState.DELETED
                    and o.derivedPutPending = true))
              and (o.deleteRetryAt is null or o.deleteRetryAt <= :now)
              and not exists (select a.id from QaAttachmentEntity a where a.objectId = o.id)
              and not exists (select u.id from QaAttachmentUploadEntity u where u.objectId = o.id)
              and not exists (select i.id from QaAttachmentImageEntity i where i.objectId = o.id)
              and not exists (select e.id from QaAttachmentExtractionEntity e
                  where o.objectState = io.github.iy88.project2.qa.attachment.QaAttachmentObjectState.STAGED
                    and e.executionEpoch = o.derivedExecutionEpoch
                    and e.extractionStatus =
                        io.github.iy88.project2.qa.attachment.QaAttachmentExtractionState.EXTRACTING
                    and coalesce(e.leaseHeartbeatAt, e.startedAt) > :staleBefore)
            order by coalesce(o.deleteRetryAt, o.createdAt), o.id
            """)
    List<UUID> findStaleUnreferencedCleanupIds(@Param("cutoff") Instant cutoff, @Param("now") Instant now,
            @Param("staleBefore") Instant staleBefore, Pageable pageable);
}
