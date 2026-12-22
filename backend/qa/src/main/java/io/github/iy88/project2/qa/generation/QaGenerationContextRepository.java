package io.github.iy88.project2.qa.generation;

import java.util.List;
import java.util.UUID;
import org.springframework.data.jpa.repository.JpaRepository;

public interface QaGenerationContextRepository
        extends JpaRepository<QaGenerationContextEntity, GenerationContextKey> {
    List<QaGenerationContextEntity> findByIdGenerationIdOrderByIdOrdinalAsc(UUID generationId);
}
