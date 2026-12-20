package io.github.iy88.project2.material.access;

import io.github.iy88.project2.contracts.course.LearningPorts;
import org.springframework.stereotype.Component;
import org.springframework.transaction.annotation.Transactional;

import java.util.ArrayList;
import java.util.List;
import java.util.Optional;
import java.util.UUID;

/**
 * Read-only committed feed for the statistics slice. The cursor is the opaque last committed
 * sequence number; an empty page leaves it unchanged, so a caller never skips late commits.
 */
@Component
public class MaterialOpenFactsAdapter implements LearningPorts.MaterialOpenFacts {
    private final MaterialOpenFactRepository facts;

    public MaterialOpenFactsAdapter(MaterialOpenFactRepository facts) {
        this.facts = facts;
    }

    @Override
    @Transactional(readOnly = true)
    public Optional<LearningPorts.MaterialOpen> findCommitted(UUID eventId) {
        return facts.byEventId(eventId).map(MaterialOpenFactsAdapter::toFact);
    }

    @Override
    @Transactional(readOnly = true)
    public LearningPorts.MaterialOpenPage readCommitted(String cursor, int limit) {
        if (limit < 1) {
            throw new IllegalArgumentException("limit must be positive");
        }
        long afterSeq = parseCursor(cursor);
        List<LearningPorts.MaterialOpen> items = new ArrayList<>();
        long lastSeq = afterSeq;
        for (MaterialOpenFactEntity fact : facts.readCommitted(afterSeq, limit)) {
            items.add(toFact(fact));
            lastSeq = fact.feedSeq();
        }
        return new LearningPorts.MaterialOpenPage(items, items.isEmpty() ? null : Long.toString(lastSeq));
    }

    private static LearningPorts.MaterialOpen toFact(MaterialOpenFactEntity fact) {
        return new LearningPorts.MaterialOpen(fact.eventId(), fact.visitId(), fact.actorId(),
                LearningPorts.ActorRole.valueOf(fact.actorRoleSnapshot()), fact.countsAsStudent(),
                fact.occurredAt(), fact.materialId(), fact.materialVersionId(), fact.fileId(),
                LearningPorts.MaterialSource.valueOf(fact.source()), fact.courseId(), fact.contentId(),
                fact.sectionId());
    }

    private static long parseCursor(String cursor) {
        if (cursor == null || cursor.isBlank()) {
            return 0;
        }
        try {
            long parsed = Long.parseLong(cursor);
            if (parsed < 0) {
                throw new IllegalArgumentException("cursor must not be negative");
            }
            return parsed;
        } catch (NumberFormatException invalid) {
            throw new IllegalArgumentException("cursor is not a committed sequence number", invalid);
        }
    }
}
