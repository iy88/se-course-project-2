package io.github.iy88.project2.qa.bridge;

import static org.assertj.core.api.Assertions.assertThat;

import io.github.iy88.project2.course.contracts.model.GenerationProvider;
import io.github.iy88.project2.qa.QaPorts;
import io.github.iy88.project2.qa.QaViews;
import io.github.iy88.project2.qa.rag.RagEvidence;
import io.github.iy88.project2.qa.stream.QaBasisChange;
import io.github.iy88.project2.qa.stream.QaBasisEntry;
import io.github.iy88.project2.qa.stream.StreamBatchCredentials;
import io.github.iy88.project2.qa.stream.StreamBatchPolicy;
import io.github.iy88.project2.qa.stream.StreamEvents;
import io.github.iy88.project2.qa.stream.StreamTerminalCredential;
import io.github.iy88.project2.qa.stream.StreamWriter;
import java.nio.charset.StandardCharsets;
import java.time.Clock;
import java.time.Instant;
import java.time.ZoneOffset;
import java.util.ArrayList;
import java.util.List;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.atomic.AtomicLong;
import org.junit.jupiter.api.Test;

class QaGenerationStreamPublisherTest {
    private static final Instant NOW = Instant.parse("2026-12-08T00:00:00Z");
    private static final Clock CLOCK = Clock.fixed(NOW, ZoneOffset.UTC);
    private static final UUID GENERATION = UUID.randomUUID();
    private static final UUID SESSION = UUID.randomUUID();
    private static final UUID ANSWER = UUID.randomUUID();
    private static final UUID ATTEMPT = UUID.randomUUID();

    @Test
    void publishesSourcesBeforeSegmentedParagraphsWithOrderedCitations() {
        RecordingWriter writer = new RecordingWriter();
        UUID materialOne = UUID.randomUUID();
        UUID materialTwo = UUID.randomUUID();
        UUID versionOne = UUID.randomUUID();
        UUID versionTwo = UUID.randomUUID();
        RagEvidence first = evidence(1, materialOne, versionOne,
                new QaPorts.Locator("p=1", 0, 4));
        RagEvidence second = evidence(2, materialTwo, versionTwo,
                new QaPorts.Locator("PAGE/p=3", null, null));
        QaGenerationStreamPublisher publisher = publisher(writer, new StreamBatchPolicy(1000, 10_000, 2));

        publisher.publishSources(List.of(first, second));
        publisher.accept(delta("第一段。"));
        publisher.accept(delta("\n[ci"));
        publisher.accept(delta("te:1,2]\r\n\r\n第二段。\r\n[cite:2]\n\n第三段。"));
        publisher.flush();

        UUID firstCitation = citationId(first);
        UUID secondCitation = citationId(second);
        assertThat(writer.events).hasSize(4);
        Recorded sources = writer.events.get(0);
        assertThat(sources.eventType()).isEqualTo(StreamEvents.SOURCES);
        assertThat(sources.credentials().batchNo()).isEqualTo(1);
        assertThat(sources.payload().basisChanged()).isTrue();
        assertThat(sources.payload().addedVersionIds()).containsExactly(versionOne, versionTwo);
        assertThat(sources.payload().removedVersionIds()).isEmpty();
        assertThat(sources.payload().sourceSummaries()).extracting(QaViews.CitationView::citationId)
                .containsExactly(firstCitation, secondCitation);
        assertThat(sources.payload().sourceSummaries().get(0).locators())
                .containsExactly(new QaViews.LocatorView("p=1", 0, 4));
        assertThat(sources.payload().sourceSummaries().get(1).locators())
                .containsExactly(new QaViews.LocatorView("PAGE/p=3", null, null));

        Recorded firstParagraph = writer.events.get(1);
        assertThat(firstParagraph.delta().markdownAppend()).isEqualTo("第一段。");
        assertThat(firstParagraph.delta().kind()).isEqualTo(QaPorts.PartKind.MATERIAL.name());
        assertThat(firstParagraph.delta().citationIds()).containsExactly(firstCitation, secondCitation);
        assertThat(firstParagraph.citations()).extracting(QaViews.CitationView::citationId)
                .containsExactly(firstCitation, secondCitation);
        Recorded secondParagraph = writer.events.get(2);
        assertThat(secondParagraph.delta().markdownAppend()).isEqualTo("第二段。");
        assertThat(secondParagraph.delta().kind()).isEqualTo(QaPorts.PartKind.MATERIAL.name());
        assertThat(secondParagraph.delta().citationIds()).containsExactly(secondCitation);
        assertThat(secondParagraph.citations()).extracting(QaViews.CitationView::citationId)
                .containsExactly(secondCitation);
        Recorded thirdParagraph = writer.events.get(3);
        assertThat(thirdParagraph.delta().markdownAppend()).isEqualTo("第三段。");
        assertThat(thirdParagraph.delta().kind()).isEqualTo(QaPorts.PartKind.GENERAL.name());
        assertThat(thirdParagraph.delta().citationIds()).isEmpty();
        assertThat(thirdParagraph.citations()).isEmpty();
        assertThat(firstParagraph.delta().partId()).isNotEqualTo(secondParagraph.delta().partId());
        assertThat(secondParagraph.delta().partId()).isNotEqualTo(thirdParagraph.delta().partId());
        for (int index = 0; index < writer.events.size(); index++) {
            assertThat(writer.events.get(index).credentials().batchNo()).isEqualTo(index + 1L);
            assertThat(writer.events.get(index).credentials().payloadHash()).isNotBlank();
        }
        assertThat(publisher.committedBatchNo()).isEqualTo(4);
    }

    @Test
    void unknownNumbersAreIgnoredAndMixedValidMarkerKeepsOnlyValidOrderedCitations() {
        RecordingWriter writer = new RecordingWriter();
        RagEvidence evidence = evidence(1, UUID.randomUUID(), UUID.randomUUID(),
                new QaPorts.Locator("p=1", 0, 2));
        QaGenerationStreamPublisher publisher = publisher(writer, new StreamBatchPolicy(1000, 10_000, 5));
        publisher.publishSources(List.of(evidence));

        publisher.accept(delta("未知编号。\n[cite:0,99]\n\n混合编号。\n[cite:1,99,1]\n\n越界开头。\n[cite:01,2]"));
        publisher.flush();

        assertThat(writer.events).hasSize(4);
        Recorded unknown = writer.events.get(1);
        assertThat(unknown.delta().markdownAppend()).isEqualTo("未知编号。");
        assertThat(unknown.delta().kind()).isEqualTo(QaPorts.PartKind.GENERAL.name());
        assertThat(unknown.delta().citationIds()).isEmpty();
        Recorded mixed = writer.events.get(2);
        assertThat(mixed.delta().markdownAppend()).isEqualTo("混合编号。");
        assertThat(mixed.delta().kind()).isEqualTo(QaPorts.PartKind.MATERIAL.name());
        assertThat(mixed.delta().citationIds()).containsExactly(citationId(evidence));
        assertThat(mixed.citations()).hasSize(1);
        Recorded leadingZero = writer.events.get(3);
        assertThat(leadingZero.delta().markdownAppend()).isEqualTo("越界开头。");
        assertThat(leadingZero.delta().kind()).isEqualTo(QaPorts.PartKind.GENERAL.name());
        assertThat(leadingZero.citations()).isEmpty();
    }

    @Test
    void forgedMarkerVariantsStayLiteralTextWithoutCitations() {
        RecordingWriter writer = new RecordingWriter();
        RagEvidence evidence = evidence(1, UUID.randomUUID(), UUID.randomUUID(),
                new QaPorts.Locator("p=1", 0, 2));
        QaGenerationStreamPublisher publisher = publisher(writer, new StreamBatchPolicy(1000, 10_000, 5));
        publisher.publishSources(List.of(evidence));
        String forged = String.join("\n",
                "伪造 [cite:1] 行内",
                "[cite:1] 带后缀",
                "[cite:1][cite:2]",
                "[cite:1, 2]",
                "[cite:a]",
                "[cite:1,]");
        publisher.accept(delta(forged));
        publisher.flush();

        assertThat(writer.events).hasSize(2);
        Recorded paragraph = writer.events.get(1);
        assertThat(paragraph.delta().markdownAppend()).isEqualTo(forged);
        assertThat(paragraph.delta().kind()).isEqualTo(QaPorts.PartKind.GENERAL.name());
        assertThat(paragraph.delta().citationIds()).isEmpty();
        assertThat(paragraph.citations()).isEmpty();
    }

    @Test
    void orphanMarkerIsDroppedAndCodeFenceContentIsPreserved() {
        RecordingWriter writer = new RecordingWriter();
        RagEvidence evidence = evidence(1, UUID.randomUUID(), UUID.randomUUID(),
                new QaPorts.Locator("p=1", 0, 2));
        QaGenerationStreamPublisher publisher = publisher(writer, new StreamBatchPolicy(1000, 10_000, 5));
        publisher.publishSources(List.of(evidence));
        publisher.accept(delta("[cite:1]\n\n```java\n[cite:1]\n```\n\n正文。"));
        publisher.flush();

        assertThat(writer.events).hasSize(3);
        Recorded code = writer.events.get(1);
        assertThat(code.delta().markdownAppend()).isEqualTo("```java\n[cite:1]\n```");
        assertThat(code.delta().kind()).isEqualTo(QaPorts.PartKind.GENERAL.name());
        assertThat(code.citations()).isEmpty();
        Recorded body = writer.events.get(2);
        assertThat(body.delta().markdownAppend()).isEqualTo("正文。");
        assertThat(body.delta().kind()).isEqualTo(QaPorts.PartKind.GENERAL.name());
    }

    @Test
    void onlyActualCitedEvidenceAndValidLocatorsArePassedToWriter() {
        RecordingWriter writer = new RecordingWriter();
        RagEvidence uncited = evidence(1, UUID.randomUUID(), UUID.randomUUID(),
                new QaPorts.Locator("p=1", 0, 2));
        RagEvidence invalid = evidence(2, UUID.randomUUID(), UUID.randomUUID(),
                new QaPorts.Locator(" ", 0, 2));
        RagEvidence valid = evidence(3, UUID.randomUUID(), UUID.randomUUID(),
                new QaPorts.Locator("p=3", 2, 5));
        QaGenerationStreamPublisher publisher = publisher(writer, new StreamBatchPolicy(1000, 10_000, 5));
        publisher.publishSources(List.of(uncited, invalid, valid));
        publisher.accept(delta("只引用二和三。\n[cite:2,3]"));
        publisher.flush();

        assertThat(writer.events).hasSize(2);
        assertThat(writer.events.get(0).payload().sourceSummaries()).hasSize(3);
        Recorded delta = writer.events.get(1);
        assertThat(delta.delta().citationIds()).containsExactly(citationId(invalid),
                citationId(valid));
        assertThat(delta.citations()).hasSize(2);
        assertThat(delta.citations().get(0).locators()).isEmpty();
        assertThat(delta.citations().get(1).locators()).containsExactly(
                new QaViews.LocatorView("p=3", 2, 5));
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
        publisher.publishSources(current);

        StreamEvents.Sources sources = writer.events.get(0).payload();
        assertThat(sources.basisChanged()).isTrue();
        assertThat(sources.addedVersionIds()).containsExactly(versionB2, versionD);
        assertThat(sources.removedVersionIds()).containsExactly(versionB1, versionC);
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
        same.publishSources(List.of(current.get(1), current.get(0), current.get(2)));
        assertThat(sameWriter.events.get(0).payload().basisChanged()).isFalse();
        assertThat(sameWriter.events.get(0).payload().addedVersionIds()).isEmpty();
        assertThat(sameWriter.events.get(0).payload().removedVersionIds()).isEmpty();
        assertThat(same.basisChange().replaced()).isEmpty();
        assertThat(same.basisChange().unchangedVersionIds())
                .containsExactly(versionB2, versionA, versionD);

        RecordingWriter emptyWriter = new RecordingWriter();
        QaGenerationStreamPublisher firstTurn = publisher(emptyWriter, new StreamBatchPolicy(1000, 10_000, 5));
        firstTurn.publishSources(current);
        assertThat(emptyWriter.events.get(0).payload().basisChanged()).isTrue();
        assertThat(emptyWriter.events.get(0).payload().addedVersionIds())
                .containsExactly(versionA, versionB2, versionD);
        RecordingWriter removedWriter = new RecordingWriter();
        QaGenerationStreamPublisher removed = new QaGenerationStreamPublisher(removedWriter, GENERATION,
                SESSION, ANSWER, ATTEMPT, 1L, 0L, NOW.plusSeconds(60),
                new StreamBatchPolicy(1000, 10_000, 5), CLOCK, previous);
        removed.publishSources(List.of());
        assertThat(removedWriter.events.get(0).payload().basisChanged()).isTrue();
        assertThat(removedWriter.events.get(0).payload().removedVersionIds())
                .containsExactly(versionA, versionB1, versionC);
        RecordingWriter emptyBothWriter = new RecordingWriter();
        QaGenerationStreamPublisher emptyBoth = new QaGenerationStreamPublisher(emptyBothWriter,
                GENERATION, SESSION, ANSWER, ATTEMPT, 1L, 0L, NOW.plusSeconds(60),
                new StreamBatchPolicy(1000, 10_000, 5), CLOCK, List.of());
        emptyBoth.publishSources(List.of());
        assertThat(emptyBothWriter.events.get(0).payload().basisChanged()).isFalse();
    }

    @Test
    void samePayloadProducesSamePartAndCitationIdentityAcrossPublishers() {
        RecordingWriter firstWriter = new RecordingWriter();
        RecordingWriter secondWriter = new RecordingWriter();
        RagEvidence evidence = evidence(1, UUID.randomUUID(), UUID.randomUUID(),
                new QaPorts.Locator("p=1", 0, 2));
        StreamBatchPolicy policy = new StreamBatchPolicy(1000, 10_000, 10);
        QaGenerationStreamPublisher first = publisher(firstWriter, policy);
        QaGenerationStreamPublisher second = publisher(secondWriter, policy);
        for (QaGenerationStreamPublisher publisher : List.of(first, second)) {
            publisher.publishSources(List.of(evidence));
            publisher.accept(delta("段落。\n[cite:1]"));
            publisher.flush();
        }

        assertThat(firstWriter.events).hasSize(2);
        assertThat(firstWriter.events.get(1).delta().partId())
                .isEqualTo(secondWriter.events.get(1).delta().partId());
        assertThat(firstWriter.events.get(1).delta().citationIds())
                .containsExactly(citationId(evidence));
        assertThat(firstWriter.events.get(1).credentials().payloadHash())
                .isEqualTo(secondWriter.events.get(1).credentials().payloadHash());
        assertThat(firstWriter.events.get(0).credentials().payloadHash())
                .isEqualTo(secondWriter.events.get(0).credentials().payloadHash());
    }

    @Test
    void reasoningSummaryBatchesAndNoticeKeepsControlledTextWithoutCitationParsing() {
        RecordingWriter writer = new RecordingWriter();
        RagEvidence evidence = evidence(1, UUID.randomUUID(), UUID.randomUUID(),
                new QaPorts.Locator("p=1", 0, 2));
        QaGenerationStreamPublisher publisher = publisher(writer, new StreamBatchPolicy(1000, 10_000, 10));
        publisher.publishSources(List.of(evidence));
        publisher.accept(new GenerationProvider.GenerationDelta(
                GenerationProvider.DeltaKind.REASONING_SUMMARY, "R1"));
        publisher.accept(new GenerationProvider.GenerationDelta(
                GenerationProvider.DeltaKind.REASONING_SUMMARY, "R2"));
        publisher.accept(delta("正文。\n[cite:1]"));
        publisher.acceptNotice("受控系统提示 [cite:1]");
        publisher.flush();

        assertThat(writer.events).hasSize(5);
        Recorded reasoningOne = writer.events.get(1);
        assertThat(reasoningOne.delta().kind()).isEqualTo(QaPorts.PartKind.REASONING_SUMMARY.name());
        assertThat(reasoningOne.delta().markdownAppend()).isEqualTo("R1");
        Recorded reasoningTwo = writer.events.get(2);
        assertThat(reasoningTwo.delta().kind()).isEqualTo(QaPorts.PartKind.REASONING_SUMMARY.name());
        assertThat(reasoningTwo.delta().markdownAppend()).isEqualTo("R2");
        assertThat(reasoningTwo.delta().partId()).isEqualTo(reasoningOne.delta().partId());
        Recorded body = writer.events.get(3);
        assertThat(body.delta().kind()).isEqualTo(QaPorts.PartKind.MATERIAL.name());
        Recorded notice = writer.events.get(4);
        assertThat(notice.delta().kind()).isEqualTo(QaPorts.PartKind.NOTICE.name());
        assertThat(notice.delta().markdownAppend()).isEqualTo("受控系统提示 [cite:1]");
        assertThat(notice.delta().citationIds()).isEmpty();
        assertThat(notice.citations()).isEmpty();
    }

    @Test
    void markerSplitAcrossEveryDeltaBoundaryAndMissingFinalNewlineIsParsed() {
        RecordingWriter writer = new RecordingWriter();
        RagEvidence first = evidence(1, UUID.randomUUID(), UUID.randomUUID(),
                new QaPorts.Locator("p=1", 0, 2));
        RagEvidence second = evidence(2, UUID.randomUUID(), UUID.randomUUID(),
                new QaPorts.Locator("p=2", 0, 2));
        QaGenerationStreamPublisher publisher = publisher(writer, new StreamBatchPolicy(1000, 10_000, 10));
        publisher.publishSources(List.of(first, second));
        for (String chunk : List.of("段", "落\r", "\n[ci", "te:", "2,", "1]", "\r", "\n末段。\n[ci", "te:1]")) {
            publisher.accept(delta(chunk));
        }
        publisher.flush();

        assertThat(writer.events).hasSize(3);
        Recorded firstParagraph = writer.events.get(1);
        assertThat(firstParagraph.delta().markdownAppend()).isEqualTo("段落");
        assertThat(firstParagraph.delta().citationIds())
                .containsExactly(citationId(second), citationId(first));
        Recorded finalParagraph = writer.events.get(2);
        assertThat(finalParagraph.delta().markdownAppend()).isEqualTo("末段。");
        assertThat(finalParagraph.delta().kind()).isEqualTo(QaPorts.PartKind.MATERIAL.name());
        assertThat(finalParagraph.delta().citationIds()).containsExactly(citationId(first));
    }

    @Test
    void writerImplementingOnlyLegacyDeltaReceivesStructuredDelta() {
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
                new StreamBatchPolicy(1000, 10_000, 10), CLOCK);
        publisher.publishSources(List.of(evidence));
        publisher.accept(delta("文本。\n[cite:1]"));
        publisher.flush();
        assertThat(deltas).singleElement().satisfies(delta -> {
            assertThat(delta.markdownAppend()).isEqualTo("文本。");
            assertThat(delta.kind()).isEqualTo(QaPorts.PartKind.MATERIAL.name());
            assertThat(delta.citationIds()).containsExactly(citationId(evidence));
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
                Set.of(), List.of(QaPorts.MessageRef.user(questionOne)));
        assertThat(QaGenerationStreamPublisher.previousCompleteAnswerVersion(firstTurn)).isNull();
        QaPorts.FrozenPath followUp = new QaPorts.FrozenPath(UUID.randomUUID(), null, 2L,
                List.of(new QaPorts.FrozenMessage("USER", questionOne, "q1", List.of()),
                        new QaPorts.FrozenMessage("ASSISTANT", answerOne, "a1", List.of()),
                        new QaPorts.FrozenMessage("USER", questionTwo, "q2", List.of()),
                        new QaPorts.FrozenMessage("ASSISTANT", answerTwo, "a2", List.of())),
                Set.of(), List.of(QaPorts.MessageRef.user(questionTwo)));
        assertThat(QaGenerationStreamPublisher.previousCompleteAnswerVersion(followUp))
                .isEqualTo(answerOne);
        assertThat(QaGenerationStreamPublisher.previousCompleteAnswerVersion(null)).isNull();
    }

    private static GenerationProvider.GenerationDelta delta(String text) {
        return new GenerationProvider.GenerationDelta(GenerationProvider.DeltaKind.TEXT, text);
    }

    private static QaGenerationStreamPublisher publisher(RecordingWriter writer, StreamBatchPolicy policy) {
        return new QaGenerationStreamPublisher(writer, GENERATION, SESSION, ANSWER, ATTEMPT, 1L, 0L,
                NOW.plusSeconds(60), policy, CLOCK);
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
            StreamEvents.Sources payload, StreamEvents.Delta delta,
            List<QaViews.CitationView> citations) { }

    private static final class RecordingWriter implements StreamWriter {
        private final List<Recorded> events = new ArrayList<>();
        private final AtomicLong seq = new AtomicLong();

        @Override
        public WriteResult sources(StreamBatchCredentials credentials, StreamEvents.Sources sources) {
            events.add(new Recorded(credentials, StreamEvents.SOURCES, sources, null, List.of()));
            long value = seq.incrementAndGet();
            return new WriteResult(value, value, credentials.batchNo(), false);
        }

        @Override
        public WriteResult delta(StreamBatchCredentials credentials, StreamEvents.Delta delta) {
            return delta(credentials, delta, List.of());
        }

        @Override
        public WriteResult delta(StreamBatchCredentials credentials, StreamEvents.Delta delta,
                List<QaViews.CitationView> citations) {
            events.add(new Recorded(credentials, StreamEvents.DELTA, null, delta, List.copyOf(citations)));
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
