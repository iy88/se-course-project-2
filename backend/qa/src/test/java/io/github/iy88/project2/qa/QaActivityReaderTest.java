package io.github.iy88.project2.qa;

import static org.assertj.core.api.Assertions.assertThat;

import java.time.Instant;
import java.util.ArrayList;
import java.util.Optional;
import java.util.UUID;

import org.junit.jupiter.api.Test;

class QaActivityReaderTest {
    @Test
    void mapsStoredActivityAndReturnsEmptyForMissingOrNullEvent() {
        UUID event = UUID.randomUUID();
        UUID actor = UUID.randomUUID();
        UUID session = UUID.randomUUID();
        UUID question = UUID.randomUUID();
        UUID version = UUID.randomUUID();
        var occurredAt = Instant.parse("2026-12-21T08:00:00Z");
        var entity = QaQuestionActivityEntity.create(event, actor, "STUDENT", true, session, question,
                version, null, null, null, occurredAt);
        var calls = new ArrayList<UUID>();
        var reader = new QaActivityReader(new QaRepository(null) {
            @Override
            Optional<QaQuestionActivityEntity> activityByEventId(UUID eventId) {
                calls.add(eventId);
                return eventId.equals(event) ? Optional.of(entity) : Optional.empty();
            }
        });

        assertThat(reader.readByEventId(event)).contains(new QaPorts.QuestionActivity(event, actor, "STUDENT", true, session, question, version, null, null, null, occurredAt));
        assertThat(reader.readByEventId(UUID.randomUUID())).isEmpty();
        assertThat(reader.readByEventId(null)).isEmpty();
        assertThat(calls).hasSize(2).doesNotContainNull();
    }
}
