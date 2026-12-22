package io.github.iy88.project2.qa.attachment;

import jakarta.persistence.LockModeType;
import java.util.Optional;
import java.util.UUID;
import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.Lock;
import org.springframework.data.jpa.repository.Query;
import org.springframework.data.repository.query.Param;

public interface QaAttachmentObjectRepository extends JpaRepository<QaAttachmentObjectEntity, UUID> {
    @Lock(LockModeType.PESSIMISTIC_WRITE)
    @Query("select o from QaAttachmentObjectEntity o where o.id = :id")
    Optional<QaAttachmentObjectEntity> findLocked(@Param("id") UUID id);
}
