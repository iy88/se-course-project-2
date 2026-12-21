package io.github.iy88.project2.qa.attachment;

import java.util.List;
import java.util.UUID;
import org.springframework.data.jpa.repository.JpaRepository;

public interface QaAttachmentTextSegmentRepository extends JpaRepository<QaAttachmentTextSegmentEntity, UUID> {
    List<QaAttachmentTextSegmentEntity> findByExtractionIdOrderByOrdinalAsc(UUID extractionId);

    void deleteByExtractionId(UUID extractionId);
}
