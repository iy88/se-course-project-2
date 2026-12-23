package io.github.iy88.project2.qa.stream;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

import java.time.Instant;
import java.util.List;
import java.util.UUID;
import org.junit.jupiter.api.Test;

class JpaStreamReaderTest {
    private static final Instant NOW = Instant.parse("2026-12-19T00:00:00Z");

    @Test
    void readsBoundedContinuousRawEventsAndRejectsGapsOrInvalidDeltas() {
        UUID session = UUID.randomUUID();
        UUID answer = UUID.randomUUID();
        StreamRepository repository = mock(StreamRepository.class);
        JpaStreamReader reader = new JpaStreamReader(repository, 2);
        StreamEventEntity first = new StreamEventEntity(session, 1, StreamEvents.DELTA, answer,
                "{\"answerVersionId\":\"" + answer + "\",\"channel\":\"CONTENT\","
                        + "\"textAppend\":\"a\"}", NOW);
        StreamEventEntity second = new StreamEventEntity(session, 2, StreamEvents.DELTA, answer,
                "{\"answerVersionId\":\"" + answer + "\",\"channel\":\"THINKING\","
                        + "\"textAppend\":\"b\"}", NOW);
        when(repository.readAfterEntities(session, 0, 2)).thenReturn(List.of(first, second));

        StreamReader.Result result = reader.readAfter(session, 0, 50, 0);
        assertThat(result.gap()).isFalse();
        assertThat(result.events()).extracting(StreamEvent::seq).containsExactly(1L, 2L);
        verify(repository).readAfterEntities(session, 0, 2);

        StreamEventEntity invalidChannel = new StreamEventEntity(session, 3, StreamEvents.DELTA,
                answer, "{\"answerVersionId\":\"" + answer + "\",\"channel\":\"OTHER\","
                        + "\"textAppend\":\"x\"}", NOW);
        when(repository.readAfterEntities(session, 2, 2)).thenReturn(List.of(invalidChannel));
        assertThat(reader.readAfter(session, 2, 2, 0).gap()).isTrue();

        StreamEventEntity missingChannel = new StreamEventEntity(session, 11, StreamEvents.DELTA,
                answer, "{\"answerVersionId\":\"" + answer
                        + "\",\"textAppend\":\"x\"}", NOW);
        when(repository.readAfterEntities(session, 10, 2)).thenReturn(List.of(missingChannel));
        assertThat(reader.readAfter(session, 10, 2, 0).gap()).isTrue();

        StreamEventEntity wrongAnswer = new StreamEventEntity(session, 21, StreamEvents.DELTA,
                answer, "{\"answerVersionId\":\"" + UUID.randomUUID()
                        + "\",\"channel\":\"CONTENT\",\"textAppend\":\"x\"}", NOW);
        when(repository.readAfterEntities(session, 20, 2)).thenReturn(List.of(wrongAnswer));
        assertThat(reader.readAfter(session, 20, 2, 0).gap()).isTrue();

        StreamEventEntity skipped = new StreamEventEntity(session, 5, StreamEvents.DELTA, answer,
                "{\"answerVersionId\":\"" + answer + "\",\"channel\":\"CONTENT\","
                        + "\"textAppend\":\"c\"}", NOW);
        when(repository.readAfterEntities(session, 3, 2)).thenReturn(List.of(skipped));
        assertThat(reader.readAfter(session, 3, 2, 0).gap()).isTrue();

        assertThatThrownBy(() -> reader.readAfter(null, 0, 1, 0))
                .isInstanceOfSatisfying(StreamException.class,
                        failure -> assertThat(failure.code())
                                .isEqualTo(StreamException.Code.INVALID_REQUEST));
        assertThatThrownBy(() -> reader.readAfter(session, -1, 1, 0))
                .isInstanceOfSatisfying(StreamException.class,
                        failure -> assertThat(failure.code())
                                .isEqualTo(StreamException.Code.INVALID_REQUEST));
        assertThatThrownBy(() -> reader.readAfter(session, 0, 1, -1))
                .isInstanceOfSatisfying(StreamException.class,
                        failure -> assertThat(failure.code())
                                .isEqualTo(StreamException.Code.INVALID_REQUEST));
        assertThatThrownBy(() -> reader.readAfter(session, 0, 0, 0))
                .isInstanceOfSatisfying(StreamException.class,
                        failure -> assertThat(failure.code())
                                .isEqualTo(StreamException.Code.INVALID_REQUEST));
    }
}
