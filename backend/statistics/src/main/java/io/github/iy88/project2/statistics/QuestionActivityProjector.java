package io.github.iy88.project2.statistics;

import io.github.iy88.project2.statistics.QuestionActivityPort.QuestionActivity;

import jakarta.persistence.EntityManager;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

/** Only the first accepted ASK produces an activity; edits and retries have no activity of their own. */
@Service
public class QuestionActivityProjector {
    private final EntityManager em;

    public QuestionActivityProjector(EntityManager em) {
        this.em = em;
    }

    @Transactional
    public boolean consume(QuestionActivity fact) {
        if (!fact.countsAsStudent() || !"STUDENT".equals(fact.actorRoleSnapshot())) {
            return false;
        }
        // PostgreSQL checks both replay keys atomically without aborting the consuming transaction.
        return em.createNativeQuery("""
                INSERT INTO public.student_question_projection
                    (event_id, session_id, question_id, account_id, occurred_at)
                VALUES (:event, :session, :question, :actor, :at)
                ON CONFLICT DO NOTHING
                """).setParameter("event", fact.eventId()).setParameter("session", fact.sessionId())
                .setParameter("question", fact.questionId()).setParameter("actor", fact.actorId())
                .setParameter("at", fact.occurredAt()).executeUpdate() == 1;
    }
}
