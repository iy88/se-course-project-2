package io.github.iy88.project2.material.access;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

import io.github.iy88.project2.contracts.course.LearningPorts;

import java.time.Instant;
import java.util.List;
import java.util.Optional;
import java.util.UUID;

import org.junit.jupiter.api.Test;

/** The statistics slice consumes only committed facts through the cursor reader. */
class MaterialOpenFactsAdapterTest {
    private static final Instant NOW = Instant.parse("2026-12-11T04:25:00Z");
    private final MaterialOpenFactRepository facts = mock(MaterialOpenFactRepository.class);
    private final MaterialOpenFactsAdapter adapter = new MaterialOpenFactsAdapter(facts);

    @Test
    void readsStrictlyAfterTheCursorAndReturnsTheLastCommittedSequence() {
        UUID course = UUID.randomUUID();
        UUID content = UUID.randomUUID();
        MaterialOpenFactEntity first = fact(4, "TEACHER", "SECTION_PAGE", course, content, UUID.randomUUID());
        MaterialOpenFactEntity second = fact(9, "STUDENT", "DIRECT_LINK", null, null, null);
        when(facts.readCommitted(0, 2)).thenReturn(List.of(first, second));

        LearningPorts.MaterialOpenPage page = adapter.readCommitted(null, 2);

        assertEquals(2, page.items().size());
        assertEquals(LearningPorts.ActorRole.TEACHER, page.items().get(0).actorRoleSnapshot());
        assertEquals(LearningPorts.MaterialSource.SECTION_PAGE, page.items().get(0).source());
        assertEquals(course, page.items().get(0).courseId());
        assertEquals(LearningPorts.MaterialSource.DIRECT_LINK, page.items().get(1).source());
        assertNull(page.items().get(1).courseId());
        assertEquals("9", page.nextCursor());
        verify(facts).readCommitted(0, 2);
    }

    @Test
    void anEmptyPageDoesNotAdvanceTheCursor() {
        when(facts.readCommitted(9, 5)).thenReturn(List.of());

        LearningPorts.MaterialOpenPage page = adapter.readCommitted("9", 5);

        assertEquals(0, page.items().size());
        assertNull(page.nextCursor());
    }

    @Test
    void findsACommittedFactByEventIdAndOmitsUnknownEvents() {
        UUID course = UUID.randomUUID();
        UUID content = UUID.randomUUID();
        UUID section = UUID.randomUUID();
        MaterialOpenFactEntity fact = fact(4, "TEACHER", "SECTION_PAGE", course, content, section);
        UUID unknown = UUID.randomUUID();
        when(facts.byEventId(fact.eventId())).thenReturn(Optional.of(fact));
        when(facts.byEventId(unknown)).thenReturn(Optional.empty());

        LearningPorts.MaterialOpen found = adapter.findCommitted(fact.eventId()).orElseThrow();

        assertEquals(fact.eventId(), found.eventId());
        assertEquals(fact.visitId(), found.visitId());
        assertEquals(fact.actorId(), found.actorId());
        assertEquals(LearningPorts.ActorRole.TEACHER, found.actorRoleSnapshot());
        assertEquals(LearningPorts.MaterialSource.SECTION_PAGE, found.source());
        assertEquals(course, found.courseId());
        assertEquals(content, found.contentId());
        assertEquals(section, found.sectionId());
        assertTrue(adapter.findCommitted(unknown).isEmpty());
        verify(facts).byEventId(fact.eventId());
        verify(facts).byEventId(unknown);
    }

    @Test
    void rejectsInvalidCursorsAndLimitsWithoutReading() {
        assertThrows(IllegalArgumentException.class, () -> adapter.readCommitted("not-a-number", 5));
        assertThrows(IllegalArgumentException.class, () -> adapter.readCommitted("-1", 5));
        assertThrows(IllegalArgumentException.class, () -> adapter.readCommitted(null, 0));
        verify(facts, never()).readCommitted(org.mockito.ArgumentMatchers.anyLong(),
                org.mockito.ArgumentMatchers.anyInt());
    }

    private static MaterialOpenFactEntity fact(long seq, String role, String source, UUID courseId, UUID contentId,
            UUID sectionId) {
        return new MaterialOpenFactEntity(UUID.randomUUID(), UUID.randomUUID(), UUID.randomUUID(), role,
                "STUDENT".equals(role), NOW, UUID.randomUUID(), UUID.randomUUID(), UUID.randomUUID(), source,
                courseId, contentId, sectionId, seq, "digest-" + seq);
    }
}
