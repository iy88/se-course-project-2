package io.github.iy88.project2.qa.bridge;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import io.github.iy88.project2.contracts.course.MaterialSourcePorts.CitationSource;
import io.github.iy88.project2.course.contracts.model.GenerationProvider;
import io.github.iy88.project2.qa.QaPorts;
import io.github.iy88.project2.qa.QaViews;
import io.github.iy88.project2.qa.rag.RagEvidence;
import io.github.iy88.project2.qa.stream.QaBasisChange;
import io.github.iy88.project2.qa.stream.QaBasisEntry;
import io.github.iy88.project2.qa.stream.StreamBatchCredentials;
import io.github.iy88.project2.qa.stream.StreamBatchPolicy;
import io.github.iy88.project2.qa.stream.StreamEvents;
import io.github.iy88.project2.qa.stream.StreamException;
import io.github.iy88.project2.qa.stream.StreamTerminalCredential;
import io.github.iy88.project2.qa.stream.StreamWriter;
import java.nio.charset.StandardCharsets;
import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.time.ZoneId;
import java.time.ZoneOffset;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.atomic.AtomicLong;
import java.util.stream.Collectors;
import org.junit.jupiter.api.Test;

class QaGenerationStreamPublisherTest {
    private static final Instant NOW = Instant.parse("2026-12-08T00:00:00Z");
    private static final Clock CLOCK = Clock.fixed(NOW, ZoneOffset.UTC);
    private static final UUID GENERATION = UUID.randomUUID();
    private static final UUID SESSION = UUID.randomUUID();
    private static final UUID ANSWER = UUID.randomUUID();
    private static final UUID ATTEMPT = UUID.randomUUID();

    @Test
    void publishesSourcesOnceBeforeRawDeltasAndPreservesExactCharactersAcrossFrames() {
        RecordingWriter writer = new RecordingWriter();
        RagEvidence first = evidence(1, UUID.randomUUID(), UUID.randomUUID(),
                new QaPorts.Locator("p=1", 0, 4));
        RagEvidence second = evidence(2, UUID.randomUUID(), UUID.randomUUID(),
                new QaPorts.Locator("PAGE/p=3", null, null));
        QaGenerationStreamPublisher publisher = publisher(writer,
                new StreamBatchPolicy(1000, 10_000, 10));

        publishSources(publisher, List.of(first, second));
        publishSources(publisher, List.of(first));

        assertThat(writer.events).hasSize(1);
        Recorded sources = writer.events.getFirst();
        assertThat(sources.eventType()).isEqualTo(StreamEvents.SOURCES);
        assertThat(sources.credentials().batchNo()).isEqualTo(1);
        assertThat(sources.payload().addedVersionIds())
                .containsExactly(first.materialVersionId(), second.materialVersionId());
        assertThat(sources.payload().sourceSummaries())
                .extracting(QaViews.CitationView::citationId)
                .containsExactly(citationId(first), citationId(second));
        assertThat(sources.payload().sourceSummaries())
                .extracting(QaViews.CitationView::fileNameSnapshot).containsExactly("讲义-1.pdf", "讲义-2.pdf");
        assertThat(sources.payload().sourceSummaries().get(0).ordinal()).isEqualTo(1);
        assertThat(sources.payload().sourceSummaries().get(1).locators())
                .containsExactly(new QaViews.LocatorView("PAGE/p=3", null, null));

        String thinking = "先核对\r\n条件 e" + (char) 0x0301 + " 😀";
        publisher.accept(GenerationProvider.GenerationDelta.thinking(thinking));
        assertThat(writer.events).hasSize(2);
        Recorded immediate = writer.events.get(1);
        assertThat(immediate.delta().channel()).isEqualTo(StreamEvents.CHANNEL_THINKING);
        assertThat(immediate.delta().textAppend()).isEqualTo(thinking);

        List<String> contentChunks = List.of(
                "频谱分解见课程讲义。\n[ci",
                "te:3]\r\n\r\n```java\r\n[cite:1]\r\n```\n\n补充。😀");
        for (String chunk : contentChunks) {
            publisher.accept(GenerationProvider.GenerationDelta.content(chunk));
        }
        publisher.flush();

        List<Recorded> deltas = writer.events.subList(1, writer.events.size());
        assertThat(deltas).allSatisfy(recorded -> {
            assertThat(recorded.delta().channel()).isIn(StreamEvents.CHANNEL_THINKING,
                    StreamEvents.CHANNEL_CONTENT);
            assertThat(recorded.delta().textAppend()).isNotEmpty();
        });
        Recorded thinkingEvent = deltas.getFirst();
        assertThat(thinkingEvent.delta().channel()).isEqualTo(StreamEvents.CHANNEL_THINKING);
        assertThat(thinkingEvent.delta().textAppend()).isEqualTo(thinking);
        String content = deltas.stream()
                .filter(recorded -> StreamEvents.CHANNEL_CONTENT.equals(recorded.delta().channel()))
                .map(recorded -> recorded.delta().textAppend())
                .collect(Collectors.joining());
        assertThat(content).isEqualTo(String.join("", contentChunks));
        assertThat(content).contains("[cite:1]", "\r\n", "```java", "😀");
        for (int index = 0; index < writer.events.size(); index++) {
            assertThat(writer.events.get(index).credentials().batchNo()).isEqualTo(index + 1L);
            assertThat(writer.events.get(index).credentials().payloadHash()).isNotBlank();
        }
        assertThat(publisher.committedBatchNo()).isEqualTo(writer.events.size());
    }

    @Test
    void sameFrameDualChannelEmitsThinkingThenContentWithoutDroppingEither() {
        RecordingWriter writer = new RecordingWriter();
        QaGenerationStreamPublisher publisher = publisher(writer,
                new StreamBatchPolicy(1000, 10_000, 10));
        publishSources(publisher, List.of());
        publisher.accept(GenerationProvider.GenerationDelta.thinking("先思考"));
        publisher.accept(GenerationProvider.GenerationDelta.content("再作答"));
        publisher.flush();

        assertThat(writer.events).extracting(Recorded::eventType)
                .containsExactly(StreamEvents.SOURCES, StreamEvents.DELTA, StreamEvents.DELTA);
        assertThat(writer.events.get(1).delta().channel()).isEqualTo(StreamEvents.CHANNEL_THINKING);
        assertThat(writer.events.get(1).delta().textAppend()).isEqualTo("先思考");
        assertThat(writer.events.get(2).delta().channel()).isEqualTo(StreamEvents.CHANNEL_CONTENT);
        assertThat(writer.events.get(2).delta().textAppend()).isEqualTo("再作答");
    }

    @Test
    void providerKindsMapToFrozenChannelsAndUnknownMarkersStayLiteral() {
        RecordingWriter writer = new RecordingWriter();
        RagEvidence evidence = evidence(1, UUID.randomUUID(), UUID.randomUUID(),
                new QaPorts.Locator("p=1", 0, 2));
        QaGenerationStreamPublisher publisher = publisher(writer,
                new StreamBatchPolicy(1000, 10_000, 10));
        publishSources(publisher, List.of(evidence));
        publisher.accept(new GenerationProvider.GenerationDelta(
                GenerationProvider.DeltaKind.THINKING, "R1"));
        String raw = String.join("\n",
                "未知编号。",
                "[cite:0,99]",
                "混合编号。",
                "[cite:1,99,1]",
                "越界开头。",
                "[cite:01,2]",
                "行内 [cite:1]");
        publisher.accept(new GenerationProvider.GenerationDelta(
                GenerationProvider.DeltaKind.CONTENT, raw));
        publisher.flush();

        assertThat(writer.events).hasSize(3);
        assertThat(writer.events.get(1).delta().channel()).isEqualTo(StreamEvents.CHANNEL_THINKING);
        assertThat(writer.events.get(1).delta().textAppend()).isEqualTo("R1");
        assertThat(writer.events.get(2).delta().channel()).isEqualTo(StreamEvents.CHANNEL_CONTENT);
        assertThat(writer.events.get(2).delta().textAppend()).isEqualTo(raw);
    }

    @Test
    void flushesOnByteItemChannelAndTimeThresholdsAfterFirstVisibleDelta() {
        RecordingWriter writer = new RecordingWriter();
        MutableClock clock = new MutableClock(NOW);
        QaGenerationStreamPublisher publisher = new QaGenerationStreamPublisher(writer, GENERATION,
                SESSION, ANSWER, ATTEMPT, 1L, 0L, NOW.plusSeconds(60),
                new StreamBatchPolicy(1000, 100, 3), clock, List.of());
        publishSources(publisher, List.of());
        publisher.accept(GenerationProvider.GenerationDelta.content("首段"));
        assertThat(writer.events).hasSize(2);

        publisher.accept(GenerationProvider.GenerationDelta.content("a"));
        assertThat(writer.events).hasSize(2);
        publisher.accept(GenerationProvider.GenerationDelta.content("b"));
        assertThat(writer.events).hasSize(2);
        publisher.accept(GenerationProvider.GenerationDelta.content("c"));
        assertThat(writer.events).hasSize(3);
        assertThat(writer.events.get(2).delta().textAppend()).isEqualTo("abc");

        publisher.accept(GenerationProvider.GenerationDelta.content("时间"));
        assertThat(writer.events).hasSize(3);
        clock.advance(Duration.ofSeconds(2));
        publisher.accept(GenerationProvider.GenerationDelta.content("到"));
        assertThat(writer.events).hasSize(4);
        assertThat(writer.events.get(3).delta().textAppend()).isEqualTo("时间到");

        publisher.accept(GenerationProvider.GenerationDelta.content("切换前"));
        publisher.accept(GenerationProvider.GenerationDelta.thinking("切换后"));
        assertThat(writer.events).hasSize(5);
        assertThat(writer.events.get(4).delta().channel()).isEqualTo(StreamEvents.CHANNEL_CONTENT);
        assertThat(writer.events.get(4).delta().textAppend()).isEqualTo("切换前");
        publisher.flush();
        assertThat(writer.events).hasSize(6);
        assertThat(writer.events.get(5).delta().channel()).isEqualTo(StreamEvents.CHANNEL_THINKING);
        assertThat(writer.events.get(5).delta().textAppend()).isEqualTo("切换后");
    }

    @Test
    void rejectsDeltasBeforeSourcesCommit() {
        RecordingWriter writer = new RecordingWriter();
        QaGenerationStreamPublisher publisher = publisher(writer,
                new StreamBatchPolicy(1000, 10_000, 10));
        assertThatThrownBy(() -> publisher.accept(GenerationProvider.GenerationDelta.content("x")))
                .isInstanceOfSatisfying(StreamException.class,
                        failure -> assertThat(failure.code())
                                .isEqualTo(StreamException.Code.INVALID_REQUEST));
        assertThat(writer.events).isEmpty();
    }

    @Test
    void nonIncrementalFinalReceiptDoesNotDuplicateAlreadyStreamedContent() {
        RecordingWriter writer = new RecordingWriter();
        QaGenerationStreamPublisher publisher = publisher(writer,
                new StreamBatchPolicy(1000, 10_000, 10));
        publishSources(publisher, List.of());
        publisher.accept(GenerationProvider.GenerationDelta.content("已增量正文"));
        publisher.accept(new GenerationProvider.GenerationDelta(
                GenerationProvider.DeltaKind.CONTENT, "已增量正文"));
        publisher.flush();

        assertThat(writer.events).extracting(Recorded::eventType)
                .containsExactly(StreamEvents.SOURCES, StreamEvents.DELTA);
        assertThat(writer.events.get(1).delta().textAppend()).isEqualTo("已增量正文");
    }

    @Test
    void contentOnlyOrEmptyGenerationEmitsNoThinkingDelta() {
        RecordingWriter writer = new RecordingWriter();
        QaGenerationStreamPublisher publisher = publisher(writer,
                new StreamBatchPolicy(1000, 10_000, 10));
        publishSources(publisher, List.of());
        publisher.flush();
        assertThat(writer.events).hasSize(1);

        publisher.accept(GenerationProvider.GenerationDelta.content("无思考正文"));
        publisher.flush();
        assertThat(writer.events).extracting(Recorded::eventType)
                .containsExactly(StreamEvents.SOURCES, StreamEvents.DELTA);
        assertThat(writer.events).noneMatch(recorded -> recorded.delta() != null
                && StreamEvents.CHANNEL_THINKING.equals(recorded.delta().channel()));
        assertThat(writer.events.get(1).delta().textAppend()).isEqualTo("无思考正文");
    }

    @Test
    void basisChangeComputesAddedRemovedReplacedAndUnchanged() {
        UUID materialA = UUID.randomUUID();
        UUID materialB = UUID.randomUUID();
        UUID materialC = UUID.randomUUID();
        UUID materialD = UUID.randomUUID();
        UUID versionA = UUID.randomUUID();
        UUID versionB1 = UUID.randomUUID();
        UUID versionB2 = UUID.randomUUID();
        UUID versionC = UUID.randomUUID();
        UUID versionD = UUID.randomUUID();
        List<QaBasisEntry> previous = List.of(
                new QaBasisEntry(materialA, versionA),
                new QaBasisEntry(materialB, versionB1),
                new QaBasisEntry(materialC, versionC));
        List<RagEvidence> current = List.of(
                evidence(1, materialA, versionA, new QaPorts.Locator("p=1", null, null)),
                evidence(2, materialB, versionB2, new QaPorts.Locator("p=2", null, null)),
                evidence(3, materialD, versionD, new QaPorts.Locator("p=3", null, null)));
        RecordingWriter writer = new RecordingWriter();
        QaGenerationStreamPublisher publisher = publisher(writer, new StreamBatchPolicy(1000, 10_000, 5));
        publisher.notePreviousBasis(previous);
        publishSources(publisher, current);

        StreamEvents.Sources sources = writer.events.get(0).payload();
        assertThat(sources.basisChanged()).isTrue();
        assertThat(sources.addedVersionIds()).containsExactly(versionB2, versionD);
        assertThat(sources.removedVersionIds()).containsExactly(versionB1, versionC);
        assertThat(sources.replaced()).containsExactly(
                new QaViews.BasisReplacement(materialB, versionB1, versionB2));
        QaBasisChange change = publisher.basisChange();
        assertThat(change.unchangedVersionIds()).containsExactly(versionA);
        assertThat(change.replaced()).containsExactly(
                new QaBasisChange.ReplacedBasis(materialB, versionB1, versionB2));

        RecordingWriter sameWriter = new RecordingWriter();
        List<QaBasisEntry> currentPrevious = List.of(
                new QaBasisEntry(materialA, versionA),
                new QaBasisEntry(materialB, versionB2),
                new QaBasisEntry(materialD, versionD));
        QaGenerationStreamPublisher same = new QaGenerationStreamPublisher(sameWriter, GENERATION, SESSION,
                ANSWER, ATTEMPT, 1L, 0L, NOW.plusSeconds(60),
                new StreamBatchPolicy(1000, 10_000, 5), CLOCK, currentPrevious);
        publishSources(same, List.of(current.get(1), current.get(0), current.get(2)));
        assertThat(sameWriter.events.get(0).payload().basisChanged()).isFalse();
        assertThat(sameWriter.events.get(0).payload().addedVersionIds()).isEmpty();
        assertThat(sameWriter.events.get(0).payload().removedVersionIds()).isEmpty();
        assertThat(sameWriter.events.get(0).payload().replaced()).isEmpty();
        assertThat(same.basisChange().replaced()).isEmpty();
        assertThat(same.basisChange().unchangedVersionIds())
                .containsExactly(versionB2, versionA, versionD);

        RecordingWriter emptyWriter = new RecordingWriter();
        QaGenerationStreamPublisher firstTurn = publisher(emptyWriter, new StreamBatchPolicy(1000, 10_000, 5));
        publishSources(firstTurn, current);
        assertThat(emptyWriter.events.get(0).payload().basisChanged()).isTrue();
        assertThat(emptyWriter.events.get(0).payload().addedVersionIds())
                .containsExactly(versionA, versionB2, versionD);
        RecordingWriter removedWriter = new RecordingWriter();
        QaGenerationStreamPublisher removed = new QaGenerationStreamPublisher(removedWriter, GENERATION,
                SESSION, ANSWER, ATTEMPT, 1L, 0L, NOW.plusSeconds(60),
                new StreamBatchPolicy(1000, 10_000, 5), CLOCK, previous);
        publishSources(removed, List.of());
        assertThat(removedWriter.events.get(0).payload().basisChanged()).isTrue();
        assertThat(removedWriter.events.get(0).payload().removedVersionIds())
                .containsExactly(versionA, versionB1, versionC);
        RecordingWriter emptyBothWriter = new RecordingWriter();
        QaGenerationStreamPublisher emptyBoth = new QaGenerationStreamPublisher(emptyBothWriter,
                GENERATION, SESSION, ANSWER, ATTEMPT, 1L, 0L, NOW.plusSeconds(60),
                new StreamBatchPolicy(1000, 10_000, 5), CLOCK, List.of());
        publishSources(emptyBoth, List.of());
        assertThat(emptyBothWriter.events.get(0).payload().basisChanged()).isFalse();
    }

    @Test
    void sameRawPayloadProducesSameHashAndStableSourceMetadataAcrossPublishers() {
        RecordingWriter firstWriter = new RecordingWriter();
        RecordingWriter secondWriter = new RecordingWriter();
        RagEvidence evidence = evidence(1, UUID.randomUUID(), UUID.randomUUID(),
                new QaPorts.Locator("p=1", 0, 2));
        StreamBatchPolicy policy = new StreamBatchPolicy(1000, 10_000, 10);
        QaGenerationStreamPublisher first = publisher(firstWriter, policy);
        QaGenerationStreamPublisher second = publisher(secondWriter, policy);
        for (QaGenerationStreamPublisher publisher : List.of(first, second)) {
            publishSources(publisher, List.of(evidence));
            publisher.accept(GenerationProvider.GenerationDelta.content("段落。\n[cite:1]"));
            publisher.flush();
        }

        assertThat(firstWriter.events).hasSize(2);
        assertThat(firstWriter.events.get(1).delta().channel())
                .isEqualTo(StreamEvents.CHANNEL_CONTENT);
        assertThat(firstWriter.events.get(1).delta().textAppend())
                .isEqualTo(secondWriter.events.get(1).delta().textAppend())
                .isEqualTo("段落。\n[cite:1]");
        assertThat(firstWriter.events.get(1).credentials().payloadHash())
                .isEqualTo(secondWriter.events.get(1).credentials().payloadHash());
        assertThat(firstWriter.events.get(0).credentials().payloadHash())
                .isEqualTo(secondWriter.events.get(0).credentials().payloadHash());
    }

    @Test
    void resumedPublisherContinuesCommittedBatchesWithoutPublishingDuplicateSources() {
        RecordingWriter writer = new RecordingWriter();
        QaGenerationStreamPublisher resumed = new QaGenerationStreamPublisher(writer, GENERATION,
                SESSION, ANSWER, ATTEMPT, 1L, 2L, NOW.plusSeconds(60),
                new StreamBatchPolicy(1000, 10_000, 10), CLOCK, List.of());
        var duplicate = publishSources(resumed, List.of());
        assertThat(duplicate.duplicate()).isTrue();
        assertThat(writer.events).isEmpty();

        resumed.accept(GenerationProvider.GenerationDelta.thinking("续读"));
        resumed.flush();
        assertThat(writer.events).hasSize(1);
        assertThat(writer.events.getFirst().credentials().batchNo()).isEqualTo(3);
        assertThat(writer.events.getFirst().delta().channel())
                .isEqualTo(StreamEvents.CHANNEL_THINKING);
    }

    @Test
    void writerReceivesRawChannelDelta() {
        List<StreamEvents.Delta> deltas = new ArrayList<>();
        StreamWriter legacy = new StreamWriter() {
            @Override
            public WriteResult sources(StreamBatchCredentials credentials, StreamEvents.Sources sources) {
                return new WriteResult(1, 1, credentials.batchNo(), false);
            }

            @Override
            public WriteResult delta(StreamBatchCredentials credentials, StreamEvents.Delta delta) {
                deltas.add(delta);
                return new WriteResult(2, 2, credentials.batchNo(), false);
            }

            @Override
            public WriteResult terminal(StreamBatchCredentials credentials, StreamEvents.Terminal terminal,
                    StreamTerminalCredential finalCredential) {
                throw new UnsupportedOperationException();
            }
        };
        RagEvidence evidence = evidence(1, UUID.randomUUID(), UUID.randomUUID(),
                new QaPorts.Locator("p=1", 0, 2));
        QaGenerationStreamPublisher publisher = new QaGenerationStreamPublisher(legacy, GENERATION, SESSION,
                ANSWER, ATTEMPT, 1L, 0L, NOW.plusSeconds(60),
                new StreamBatchPolicy(1000, 10_000, 10), CLOCK, List.of());
        publishSources(publisher, List.of(evidence));
        publisher.accept(GenerationProvider.GenerationDelta.content("文本。\n[cite:1]"));
        publisher.flush();
        assertThat(deltas).singleElement().satisfies(delta -> {
            assertThat(delta.channel()).isEqualTo(StreamEvents.CHANNEL_CONTENT);
            assertThat(delta.textAppend()).isEqualTo("文本。\n[cite:1]");
        });
    }

    @Test
    void findsPreviousCompleteAssistantVersionBeforeCurrentQuestion() {
        UUID questionOne = UUID.randomUUID();
        UUID answerOne = UUID.randomUUID();
        UUID answerTwo = UUID.randomUUID();
        UUID questionTwo = UUID.randomUUID();
        QaPorts.FrozenPath firstTurn = new QaPorts.FrozenPath(UUID.randomUUID(), null, 1L,
                List.of(new QaPorts.FrozenMessage("USER", questionOne, "q1", List.of())),
                Set.of(), List.of(QaPorts.MessageRef.user(questionOne)), false, false);
        assertThat(QaGenerationStreamPublisher.previousCompleteAnswerVersion(firstTurn)).isNull();
        QaPorts.FrozenPath followUp = new QaPorts.FrozenPath(UUID.randomUUID(), null, 2L,
                List.of(new QaPorts.FrozenMessage("USER", questionOne, "q1", List.of()),
                        new QaPorts.FrozenMessage("ASSISTANT", answerOne, "a1", List.of()),
                        new QaPorts.FrozenMessage("USER", questionTwo, "q2", List.of()),
                        new QaPorts.FrozenMessage("ASSISTANT", answerTwo, "a2", List.of())),
                Set.of(), List.of(QaPorts.MessageRef.user(questionTwo)), false, false);
        assertThat(QaGenerationStreamPublisher.previousCompleteAnswerVersion(followUp))
                .isEqualTo(answerOne);
        assertThat(QaGenerationStreamPublisher.previousCompleteAnswerVersion(null)).isNull();
    }

    private static StreamWriter.WriteResult publishSources(QaGenerationStreamPublisher publisher,
            List<RagEvidence> evidence) {
        Map<CitationSource, String> names = evidence.stream().collect(Collectors.toMap(
                item -> new CitationSource(item.materialId(), item.materialVersionId(), item.materialFileId()),
                item -> "讲义-" + item.rank() + ".pdf"));
        return publisher.publishSources(evidence, names);
    }

    private static QaGenerationStreamPublisher publisher(RecordingWriter writer, StreamBatchPolicy policy) {
        return new QaGenerationStreamPublisher(writer, GENERATION, SESSION, ANSWER, ATTEMPT, 1L, 0L,
                NOW.plusSeconds(60), policy, CLOCK, List.of());
    }

    private static RagEvidence evidence(int index, UUID materialId, UUID materialVersionId,
            QaPorts.Locator locator) {
        return new RagEvidence("ev-" + index, materialId, materialVersionId, UUID.randomUUID(),
                "chunk-" + index, "scope-" + index, "gen-1", 1L, 1L, locator, "evidence text",
                List.of(), index, "Title " + index);
    }

    private static UUID citationId(RagEvidence evidence) {
        return UUID.nameUUIDFromBytes(("qa-citation:" + ANSWER + ":" + evidence.evidenceId())
                .getBytes(StandardCharsets.UTF_8));
    }

    private record Recorded(StreamBatchCredentials credentials, String eventType,
            StreamEvents.Sources payload, StreamEvents.Delta delta) { }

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

    private static final class MutableClock extends Clock {
        private Instant now;

        MutableClock(Instant now) {
            this.now = now;
        }

        void advance(Duration duration) {
            now = now.plus(duration);
        }

        @Override
        public ZoneId getZone() {
            return ZoneOffset.UTC;
        }

        @Override
        public Clock withZone(ZoneId zone) {
            return this;
        }

        @Override
        public Instant instant() {
            return now;
        }
    }
}
