package io.github.iy88.project2.qa.bridge;

import static org.assertj.core.api.Assertions.assertThat;

import io.github.iy88.project2.course.contracts.model.GenerationProvider;
import io.github.iy88.project2.qa.QaPorts;
import io.github.iy88.project2.qa.rag.RagEvidence;
import io.github.iy88.project2.qa.stream.StreamBatchCredentials;
import io.github.iy88.project2.qa.stream.StreamBatchPolicy;
import io.github.iy88.project2.qa.stream.StreamEvents;
import io.github.iy88.project2.qa.stream.StreamTerminalCredential;
import io.github.iy88.project2.qa.stream.StreamWriter;
import java.time.Clock;
import java.time.Instant;
import java.time.ZoneOffset;
import java.util.ArrayList;
import java.util.List;
import java.util.UUID;
import java.util.concurrent.atomic.AtomicLong;
import org.junit.jupiter.api.Test;

class QaGenerationStreamPublisherTest {
    private static final Instant NOW = Instant.parse("2026-12-08T00:00:00Z");
    private static final Clock CLOCK = Clock.fixed(NOW, ZoneOffset.UTC);

    @Test
    void firstDeltaFlushesImmediatelyThenBatchesByKindAndItemThreshold() {
        RecordingWriter writer = new RecordingWriter();
        QaGenerationStreamPublisher publisher = publisher(writer, new StreamBatchPolicy(1000, 10_000, 2));
        RagEvidence evidence = new RagEvidence("ev-1", UUID.randomUUID(), UUID.randomUUID(),
                UUID.randomUUID(), "chunk-1", "scope-1", "gen-1", 1L, 1L,
                new QaPorts.Locator("unit-1", 0, 5), "evidence text", List.of(), 1, "Title");

        publisher.publishSources(List.of(evidence));
        publisher.accept(new GenerationProvider.GenerationDelta(GenerationProvider.DeltaKind.TEXT, "A"));
        publisher.accept(new GenerationProvider.GenerationDelta(GenerationProvider.DeltaKind.TEXT, "B"));
        publisher.flush();
        publisher.accept(new GenerationProvider.GenerationDelta(GenerationProvider.DeltaKind.TEXT, "C"));
        publisher.accept(new GenerationProvider.GenerationDelta(GenerationProvider.DeltaKind.TEXT, "D"));
        publisher.flush();
        publisher.accept(new GenerationProvider.GenerationDelta(
                GenerationProvider.DeltaKind.REASONING_SUMMARY, "R"));
        publisher.flush();

        assertThat(writer.events).hasSize(5);
        assertThat(writer.events.get(0).eventType()).isEqualTo(StreamEvents.SOURCES);
        assertThat(writer.events.get(1).delta().markdownAppend()).isEqualTo("A");
        assertThat(writer.events.get(2).delta().markdownAppend()).isEqualTo("B");
        assertThat(writer.events.get(3).delta().markdownAppend()).isEqualTo("CD");
        assertThat(writer.events.get(3).delta().kind()).isEqualTo(QaPorts.PartKind.MATERIAL.name());
        assertThat(writer.events.get(4).delta().markdownAppend()).isEqualTo("R");
        assertThat(writer.events.get(4).delta().kind()).isEqualTo(QaPorts.PartKind.REASONING_SUMMARY.name());
        for (int index = 0; index < writer.events.size(); index++) {
            StreamBatchCredentials credentials = writer.events.get(index).credentials();
            assertThat(credentials.batchNo()).isEqualTo(index + 1L);
            assertThat(credentials.attemptId()).isEqualTo(writer.events.get(0).credentials().attemptId());
            assertThat(credentials.payloadHash()).isNotBlank();
        }
        assertThat(writer.events.get(1).delta().partId())
                .isEqualTo(writer.events.get(3).delta().partId());
    }

    @Test
    void samePayloadProducesSameHashForRetryAndEvidenceAbsentUsesGeneralPart() {
        RecordingWriter firstWriter = new RecordingWriter();
        RecordingWriter secondWriter = new RecordingWriter();
        UUID generation = UUID.randomUUID();
        UUID session = UUID.randomUUID();
        UUID answer = UUID.randomUUID();
        UUID attempt = UUID.randomUUID();
        StreamBatchPolicy policy = new StreamBatchPolicy(1000, 10_000, 10);
        QaGenerationStreamPublisher first = new QaGenerationStreamPublisher(firstWriter, generation, session,
                answer, attempt, 2L, 0L, NOW.plusSeconds(60), policy, CLOCK);
        QaGenerationStreamPublisher second = new QaGenerationStreamPublisher(secondWriter, generation, session,
                answer, attempt, 2L, 0L, NOW.plusSeconds(60), policy, CLOCK);

        for (QaGenerationStreamPublisher publisher : List.of(first, second)) {
            publisher.noteEvidenceBasis(false);
            publisher.accept(new GenerationProvider.GenerationDelta(GenerationProvider.DeltaKind.TEXT, "hello"));
            publisher.flush();
        }

        assertThat(firstWriter.events).hasSize(1);
        assertThat(firstWriter.events.getFirst().delta().kind()).isEqualTo(QaPorts.PartKind.GENERAL.name());
        assertThat(firstWriter.events.getFirst().credentials().payloadHash())
                .isEqualTo(secondWriter.events.getFirst().credentials().payloadHash());
        assertThat(firstWriter.events.getFirst().delta().partId())
                .isEqualTo(secondWriter.events.getFirst().delta().partId());
    }

    private static QaGenerationStreamPublisher publisher(RecordingWriter writer, StreamBatchPolicy policy) {
        return new QaGenerationStreamPublisher(writer, UUID.randomUUID(), UUID.randomUUID(), UUID.randomUUID(),
                UUID.randomUUID(), 1L, 0L, NOW.plusSeconds(60), policy, CLOCK);
    }

    private record Recorded(StreamBatchCredentials credentials, String eventType, StreamEvents.Sources sources,
            StreamEvents.Delta delta) { }

    private static final class RecordingWriter implements StreamWriter {
        private final List<Recorded> events = new ArrayList<>();
        private final AtomicLong seq = new AtomicLong();

        @Override
        public WriteResult sources(StreamBatchCredentials credentials, StreamEvents.Sources sources) {
            events.add(new Recorded(credentials, StreamEvents.SOURCES, sources, null));
            long value = seq.incrementAndGet();
            return new WriteResult(value, value, credentials.batchNo(), false);
        }

        @Override
        public WriteResult delta(StreamBatchCredentials credentials, StreamEvents.Delta delta) {
            events.add(new Recorded(credentials, StreamEvents.DELTA, null, delta));
            long value = seq.incrementAndGet();
            return new WriteResult(value, value, credentials.batchNo(), false);
        }

        @Override
        public WriteResult terminal(StreamBatchCredentials credentials, StreamEvents.Terminal terminal,
                StreamTerminalCredential finalCredential) {
            throw new UnsupportedOperationException();
        }
    }
}
