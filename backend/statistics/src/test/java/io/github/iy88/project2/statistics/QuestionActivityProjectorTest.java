package io.github.iy88.project2.statistics;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.times;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.mockito.Mockito.when;

import java.time.Instant;
import java.util.List;
import java.util.UUID;

import jakarta.persistence.EntityManager;
import jakarta.persistence.Query;
import org.junit.jupiter.api.Test;

class QuestionActivityProjectorTest {
    private final EntityManager em = mock(EntityManager.class);
    private final Query query = mock(Query.class);
    private final QuestionActivityProjector projector = new QuestionActivityProjector(em);

    @Test
    void filtersRolesAndFlagsBeforeTouchingTheDatabase() {
        List<QuestionActivityPort.QuestionActivity> ineligible = List.of(
                ask("STUDENT", false),
                ask("TEACHER", true),
                ask("TEACHER", false),
                ask("ADMIN", true),
                ask("PENDING_TEACHER", true),
                ask(null, true));

        for (var fact : ineligible) {
            assertThat(projector.consume(fact)).isFalse();
        }
        verifyNoInteractions(em);
    }

    @Test
    void insertsEligibleStudentFactOnceAndTreatsConflictAsDuplicate() {
        when(em.createNativeQuery(anyString())).thenReturn(query);
        when(query.setParameter(anyString(), any())).thenReturn(query);
        when(query.executeUpdate()).thenReturn(1, 0);
        var fact = ask("STUDENT", true);

        assertThat(projector.consume(fact)).isTrue();
        assertThat(projector.consume(fact)).isFalse();

        verify(em, times(2)).createNativeQuery(anyString());
        verify(query, times(2)).setParameter("event", fact.eventId());
        verify(query, times(2)).setParameter("session", fact.sessionId());
        verify(query, times(2)).setParameter("question", fact.questionId());
        verify(query, times(2)).setParameter("actor", fact.actorId());
        verify(query, times(2)).setParameter("at", fact.occurredAt());
        verify(query, times(2)).executeUpdate();
    }

    private static QuestionActivityPort.QuestionActivity ask(String role, boolean countsAsStudent) {
        return new QuestionActivityPort.QuestionActivity(UUID.randomUUID(), UUID.randomUUID(), role,
                countsAsStudent, UUID.randomUUID(), UUID.randomUUID(), UUID.randomUUID(), null, null, null,
                Instant.parse("2026-12-01T16:00:00Z"));
    }
}
