package io.github.iy88.project2.qa.call;

import io.github.iy88.project2.qa.QaPorts;
import io.github.iy88.project2.qa.rag.PromptHistory;
import jakarta.persistence.EntityManager;
import java.util.List;
import java.util.UUID;

/** Reads only sealed, successful generation calls for an authorized branch. */
public record RecordedPromptReader(EntityManager entities, QaLlmTrace trace,
        QaPorts.ContentReader content) implements PromptHistory.Reader {
    @Override
    public List<QaPorts.LlmMessage> inputs(UUID session, UUID answer) {
        List<?> ids = entities.createNativeQuery("""
                SELECT c.call_id FROM public.qa_llm_call c
                JOIN public.qa_generation g ON c.generation_id = g.id
                JOIN public.qa_answer_version a ON a.id = g.answer_version_id
                WHERE g.session_id = :session AND a.session_id = :session AND a.id = :answer
                  AND a.deleted_at IS NULL AND a.state = 'COMPLETED' AND g.state = 'COMPLETED'
                  AND c.stage = 'GENERATE' AND c.call_status = 'SUCCEEDED'
                  AND c.output_message_id = :answer AND c.output_status = 'COMPLETE'
                """).setParameter("session", session).setParameter("answer", answer).getResultList();
        return ids.size() == 1 ? trace.readMessages((UUID) ids.getFirst()) : List.of();
    }

    @Override
    public List<QaPorts.CitationRecord> sources(UUID answer) {
        return content.sentSources(answer);
    }
}
