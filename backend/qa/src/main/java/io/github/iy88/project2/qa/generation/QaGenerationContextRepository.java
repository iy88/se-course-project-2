package io.github.iy88.project2.qa.generation;

import java.util.List;
import java.util.UUID;
import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.Modifying;
import org.springframework.data.jpa.repository.Query;
import org.springframework.data.repository.query.Param;

public interface QaGenerationContextRepository
        extends JpaRepository<QaGenerationContextEntity, GenerationContextKey> {
    // The generation has just been inserted. UNNEST preserves both roles and their order in one
    // statement without Spring Data merge/select for each assigned composite key.
    @Modifying
    @Query(value = """
            INSERT INTO public.qa_generation_context
                (generation_id, session_id, ordinal, question_version_id, answer_version_id)
            SELECT :generation, :session, x.position_no - 1, x.question_id, x.answer_id
            FROM unnest(CAST(:questions AS uuid[]), CAST(:answers AS uuid[]))
                WITH ORDINALITY AS x(question_id, answer_id, position_no)
            """, nativeQuery = true)
    int insertContext(@Param("generation") UUID generationId, @Param("session") UUID sessionId,
            @Param("questions") UUID[] questions, @Param("answers") UUID[] answers);

    List<QaGenerationContextEntity> findByIdGenerationIdOrderByIdOrdinalAsc(UUID generationId);
}
