package io.github.iy88.project2.qa.attachment;

import jakarta.persistence.LockModeType;
import java.time.Instant;
import java.util.List;
import java.util.Optional;
import java.util.UUID;
import org.springframework.data.domain.Pageable;
import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.Lock;
import org.springframework.data.jpa.repository.Query;
import org.springframework.data.repository.query.Param;

public interface QaAttachmentUploadRepository extends JpaRepository<QaAttachmentUploadEntity, UUID> {
    @Lock(LockModeType.PESSIMISTIC_WRITE)
    @Query("""
            select u from QaAttachmentUploadEntity u
            where u.issuerId = :issuerId and u.sessionId = :sessionId and u.requestId = :requestId
            """)
    Optional<QaAttachmentUploadEntity> findLockedByRequest(@Param("issuerId") UUID issuerId,
            @Param("sessionId") UUID sessionId, @Param("requestId") UUID requestId);

    Optional<QaAttachmentUploadEntity> findByIdAndSessionId(UUID id, UUID sessionId);

    @Lock(LockModeType.PESSIMISTIC_WRITE)
    @Query("select u from QaAttachmentUploadEntity u where u.id = :id and u.sessionId = :sessionId")
    Optional<QaAttachmentUploadEntity> findLocked(@Param("id") UUID id, @Param("sessionId") UUID sessionId);

    @Lock(LockModeType.PESSIMISTIC_WRITE)
    @Query("select u from QaAttachmentUploadEntity u where u.id = :id")
    Optional<QaAttachmentUploadEntity> findLockedById(@Param("id") UUID id);

    @Lock(LockModeType.PESSIMISTIC_WRITE)
    @Query("select u from QaAttachmentUploadEntity u where u.sessionId = :sessionId order by u.id")
    List<QaAttachmentUploadEntity> lockBySessionId(@Param("sessionId") UUID sessionId);

    @Query("""
            select u from QaAttachmentUploadEntity u
            where u.confirmedAttachmentId is null and u.latestSignatureExpiry < :cutoff
              and exists (select o.id from QaAttachmentObjectEntity o
                          where o.id = u.objectId and o.objectState <> :deleted)
            order by u.latestSignatureExpiry, u.id
            """)
    List<QaAttachmentUploadEntity> findUnconfirmedExpired(@Param("cutoff") Instant cutoff,
            @Param("deleted") QaAttachmentObjectState deleted, Pageable pageable);

    boolean existsByObjectId(UUID objectId);
}
