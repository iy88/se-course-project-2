package io.github.iy88.project2.qa.call;

import jakarta.persistence.EntityManager;
import java.util.List;
import java.util.UUID;

/** Reads the original visible channel, including the pre-seal terminal transaction. */
public record RetainedAnswer(String text, String thinkingLevel) {
    public static RetainedAnswer read(EntityManager entities, UUID callId, UUID answerId) {
        List<?> rows = entities.createNativeQuery("""
                SELECT m.content, g.effective_thinking_level
                FROM public.qa_generation g
                JOIN public.qa_llm_call c ON c.generation_id = g.id
                JOIN public.qa_llm_message m ON m.message_id = c.output_message_id
                WHERE c.call_id = :call AND g.answer_version_id = :answer
                  AND m.answer_version_id = :answer AND m.source = 'ASSISTANT_OUTPUT'
                  AND c.stage = 'GENERATE' AND c.call_status = 'SUCCEEDED'
                  AND m.message_status IN ('STREAMING', 'COMPLETED')
                """).setParameter("call", callId).setParameter("answer", answerId).getResultList();
        if (rows.size() != 1) {
            return null;
        }
        Object[] row = (Object[]) rows.getFirst();
        return new RetainedAnswer((String) row[0], (String) row[1]);
    }
}
