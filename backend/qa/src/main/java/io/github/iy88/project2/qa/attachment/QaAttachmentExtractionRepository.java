package io.github.iy88.project2.qa.attachment;

import jakarta.persistence.LockModeType;
import java.time.Instant;
import java.util.List;
import java.util.Optional;
import java.util.UUID;
import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.Lock;
import org.springframework.data.jpa.repository.Query;
import org.springframework.data.repository.query.Param;

public interface QaAttachmentExtractionRepository extends JpaRepository<QaAttachmentExtractionEntity, UUID> {
    Optional<QaAttachmentExtractionEntity> findByAttachmentIdAndOriginalChecksumAndExtractorVersion(
            UUID attachmentId, String originalChecksum, String extractorVersion);

    @Lock(LockModeType.PESSIMISTIC_WRITE)
    @Query("""
            select e from QaAttachmentExtractionEntity e
            where e.attachmentId = :attachmentId and e.originalChecksum = :checksum
              and e.extractorVersion = :version
            """)
    Optional<QaAttachmentExtractionEntity> findLocked(@Param("attachmentId") UUID attachmentId,
            @Param("checksum") String checksum, @Param("version") String version);

    @Lock(LockModeType.PESSIMISTIC_WRITE)
    @Query("select e from QaAttachmentExtractionEntity e where e.id = :id")
    Optional<QaAttachmentExtractionEntity> findLockedById(@Param("id") UUID id);

    @Query("""
            select count(e) > 0 from QaAttachmentExtractionEntity e
            where e.executionEpoch = :epoch
              and e.extractionStatus = io.github.iy88.project2.qa.attachment.QaAttachmentExtractionState.EXTRACTING
              and coalesce(e.leaseHeartbeatAt, e.startedAt) > :staleBefore
            """)
    boolean executionLive(@Param("epoch") UUID epoch, @Param("staleBefore") Instant staleBefore);

    List<QaAttachmentExtractionEntity> findByAttachmentId(UUID attachmentId);
}
