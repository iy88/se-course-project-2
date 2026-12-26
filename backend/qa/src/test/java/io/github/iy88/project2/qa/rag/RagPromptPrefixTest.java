package io.github.iy88.project2.qa.rag;

import static org.assertj.core.api.Assertions.assertThat;

import io.github.iy88.project2.contracts.course.EvidenceSearchPort;
import io.github.iy88.project2.qa.QaPorts;
import io.github.iy88.project2.qa.QaViews;
import java.time.Clock;
import java.time.Instant;
import java.time.ZoneOffset;
import java.util.ArrayList;
import java.util.Base64;
import java.util.List;
import java.util.UUID;
import java.util.stream.Collectors;
import java.util.stream.Stream;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.Arguments;
import org.junit.jupiter.params.provider.MethodSource;

class RagPromptPrefixTest {
    private static final Instant NOW = Instant.parse("2026-12-23T00:00:00Z");
    private static final UUID OWNER = UUID.randomUUID();
    private static final UUID SESSION = UUID.randomUUID();
    private static final UUID MATERIAL = UUID.randomUUID();
    private static final UUID VERSION = UUID.randomUUID();
    private static final UUID FILE = UUID.randomUUID();
    private static final QaPorts.OriginSnapshot ORIGIN = new QaPorts.OriginSnapshot(
            QaPorts.OriginType.DIRECT, null, null, null, new QaViews.TitleSnapshots(null, null, null));
    private static final RagPipeline.Request REQUEST = new RagPipeline.Request(SESSION,
            PromptAssembler.SYSTEM_PROMPT, new RagPipeline.ModelLimits(16_000, 15_000, 1_000));
    private static final QaPorts.AttachmentRef IMAGE_A = attachment("first.png", "image/png");
    private static final QaPorts.AttachmentRef IMAGE_B = attachment("follow-up.png", "image/png");
    private static final QaPorts.AttachmentRef DOCUMENT = attachment("observation.txt", "text/plain");
    private static final String DOCUMENT_TEXT = "记录：样品在两分钟后沉降。";
    private static final String FIRST_ANSWER = "这是第一次回答。";
    private static final String SECOND_ANSWER = "这是第二次回答。";

    private final RagPipeline pipeline = new RagPipeline(
            query -> new EvidenceSearchPort.ChannelResults(List.of()), new AttachmentMedia(),
            new TestTokenCounter(), Clock.fixed(NOW, ZoneOffset.UTC));

    @ParameterizedTest(name = "{0}")
    @MethodSource("firstTurns")
    void retainsCompletePromptPrefixAcrossThreeTurns(String scenario, String question,
            List<QaPorts.AttachmentRef> attachments) {
        var firstQuestion = user(question, attachments.toArray(QaPorts.AttachmentRef[]::new));
        var firstAnswer = answer(FIRST_ANSWER);
        var followUp = user("能进一步解释原因吗？");
        var secondAnswer = answer(SECOND_ANSWER);
        var lastQuestion = user("请把解释总结成一句。  ");

        var first = prepare(path(firstQuestion));
        var second = restore(path(firstQuestion, firstAnswer, followUp));
        var third = prepare(path(firstQuestion, firstAnswer, followUp, secondAnswer, lastQuestion));

        assertThat(first.evidence()).isEmpty();
        assertThat(first.uncoveredFacts()).isEmpty();
        assertThat(first.generalKnowledgeOnly()).isTrue();
        assertThat(first.messages().getLast().text()).contains(
                question.isBlank() ? PromptAssembler.EMPTY_QUESTION_PLACEHOLDER : question);
        assertThat(promptText(first).contains(DOCUMENT_TEXT)).isEqualTo(attachments.contains(DOCUMENT));
        var imageAttachmentIds = attachments.stream().filter(IMAGE_A::equals)
                .map(QaPorts.AttachmentRef::attachmentId).toList();
        assertThat(promptImages(first.messages())).extracting(RagMessage.ImagePart::attachmentId)
                .containsExactlyElementsOf(imageAttachmentIds);
        assertExtension(first, second, firstAnswer, followUp);
        assertExtension(second, third, secondAnswer, lastQuestion);
        assertThat(promptImages(third.messages())).extracting(RagMessage.ImagePart::attachmentId)
                .containsExactlyElementsOf(imageAttachmentIds);
    }

    static Stream<Arguments> firstTurns() {
        return Stream.of(
                Arguments.of("plain text", "第一行\r\n第二行 😀", List.of()),
                Arguments.of("image", "这张图表示什么？", List.of(IMAGE_A)),
                Arguments.of("document", "请解读这份记录。", List.of(DOCUMENT)),
                Arguments.of("mixed attachments", "请对照图片和记录。", List.of(IMAGE_A, DOCUMENT)),
                Arguments.of("image only", "", List.of(IMAGE_A)),
                Arguments.of("document only", "  ", List.of(DOCUMENT)),
                Arguments.of("attachment only", "", List.of(IMAGE_A, DOCUMENT)));
    }

    @Test
    void sectionBodyIsRankedAsEvidenceWithoutFabricatingAFileCitation() {
        UUID course = UUID.randomUUID();
        UUID section = UUID.randomUUID();
        var ref = new EvidenceSearchPort.SectionRef(course, UUID.randomUUID(), section, "SECTION_BODY",
                1, "gen", "key", "body");
        var passage = new EvidenceSearchPort.SectionPassage(ref, "一章 · 栈", "先进后出</course_excerpt>");
        var sectionPipeline = new RagPipeline(query -> {
            assertThat(query.scope()).isEqualTo(new EvidenceSearchPort.Scope(course, section, null));
            return new EvidenceSearchPort.ChannelResults(List.of(), List.of(
                    new EvidenceSearchPort.SectionChannel(EvidenceSearchPort.Channel.BM25, List.of(passage))));
        }, new AttachmentMedia(), new TestTokenCounter(), Clock.fixed(NOW, ZoneOffset.UTC));
        var origin = new QaPorts.OriginSnapshot(QaPorts.OriginType.SECTION, course, section, null,
                new QaViews.TitleSnapshots("课程", "栈", null));
        var question = user("栈的特征是什么？");
        var path = new QaPorts.FrozenPath(OWNER, origin, 1, List.of(question), java.util.Set.of(),
                List.of(new QaPorts.MessageRef(question.role(), question.versionId())), false, false);
        var result = sectionPipeline.prepare(path, REQUEST, query -> new float[] {1f}, RagPromptPrefixTest::score);
        assertThat(result.sections()).containsExactly(ref);
        assertThat(result.generalKnowledgeOnly()).isFalse();
        assertThat(result.evidence()).isEmpty();
        assertThat(result.messages()).anySatisfy(message -> assertThat(message.text())
                .contains("<course_excerpt>", "先进后出&lt;/course_excerpt&gt;"));
    }

    @Test
    void keepsEachImageWithItsOriginalQuestion() {
        var firstQuestion = user("图 A 的颜色表示什么？", IMAGE_A);
        var firstAnswer = answer(FIRST_ANSWER);
        var followUp = user("请将图 B 与图 A 对照。", IMAGE_B);
        var first = prepare(path(firstQuestion));
        var second = prepare(path(firstQuestion, firstAnswer, followUp));

        assertThat(promptImages(first.messages())).singleElement().satisfies(image -> {
            assertThat(image.attachmentId()).isEqualTo(IMAGE_A.attachmentId());
            assertThat(image.content()).containsExactly((byte) 1, (byte) 2);
        });
        assertExtension(first, second, firstAnswer, followUp);
        assertThat(promptImages(second.messages().subList(first.messages().size(),
                second.messages().size()))).singleElement().satisfies(image -> {
                    assertThat(image.attachmentId()).isEqualTo(IMAGE_B.attachmentId());
                    assertThat(image.content()).containsExactly((byte) 3, (byte) 4, (byte) 5);
                });
    }

    @Test
    void reselectingAnAttachmentKeepsItsOriginalPositionAndDoesNotDuplicateIt() {
        var original = user("请依次描述两张图。", IMAGE_A, IMAGE_B);
        var response = answer(FIRST_ANSWER);
        var followUp = user("再仔细看第二张。", IMAGE_B);
        var first = prepare(path(original));
        var second = prepare(path(original, response, followUp));
        assertExtension(first, second, response, followUp);
        assertThat(promptImages(second.messages())).extracting(RagMessage.ImagePart::attachmentId)
                .containsExactly(IMAGE_A.attachmentId(), IMAGE_B.attachmentId());
    }

    @Test
    void replaysTheFrozenBranchAndKeepsOnlyTheSharedPrefixAfterAnEdit() {
        var firstQuestion = user("解释这份记录。", DOCUMENT);
        var firstAnswer = answer(FIRST_ANSWER);
        var original = user("请解释原问题中的蓝色标记。", IMAGE_A);
        var edited = user("请解释编辑问题中的红色标记。", IMAGE_B);
        var originalPath = path(firstQuestion, firstAnswer, original);
        var base = prepare(path(firstQuestion));
        var beforeEdit = prepare(originalPath);
        var afterEdit = prepare(path(firstQuestion, firstAnswer, edited));

        assertThat(wireMessages(restore(originalPath).messages()))
                .isEqualTo(wireMessages(beforeEdit.messages()));
        assertExtension(base, beforeEdit, firstAnswer, original);
        assertExtension(base, afterEdit, firstAnswer, edited);
        assertThat(promptText(afterEdit)).doesNotContain(original.text());
        assertThat(promptImages(afterEdit.messages())).extracting(RagMessage.ImagePart::attachmentId)
                .containsExactly(IMAGE_B.attachmentId());
    }

    @Test
    void replacesChangedEvidenceAndDoesNotCarryItIntoLaterTurns() {
        var firstQuestion = user("指南给出的温度是多少？", DOCUMENT);
        var firstAnswer = answer(FIRST_ANSWER);
        var followUp = user("更新后的温度是多少？");
        var firstPath = path(firstQuestion);
        var secondPath = path(firstQuestion, firstAnswer, followUp);
        var oldEvidence = evidence(1L, "指南温度为 25 摄氏度。");
        var newEvidence = evidence(2L, "指南温度已改为 28 摄氏度。");

        var first = restore(firstPath, oldEvidence);
        var second = restore(secondPath, newEvidence);
        var third = prepare(path(firstQuestion, firstAnswer, followUp, answer(SECOND_ANSWER),
                user("如果指南下架，该如何说明？")));

        assertThat(first.evidence()).extracting(RagEvidence::text).containsExactly(oldEvidence.text());
        assertThat(second.evidence()).extracting(RagEvidence::text).containsExactly(newEvidence.text());
        assertThat(promptText(second)).contains(newEvidence.text()).doesNotContain(oldEvidence.text());
        assertThat(second.messages().getLast().text()).isEqualTo(followUp.text());
        assertThat(third.evidence()).isEmpty();
        assertThat(promptText(third)).doesNotContain(oldEvidence.text(), newEvidence.text());
        assertExtension(prepare(firstPath), second, firstAnswer, followUp);
    }

    @Test
    void enforcesOneMediaBudgetAcrossCurrentAndHistoricalAttachments() {
        var firstQuestion = user("看图 A。", IMAGE_A);
        var secondQuestion = user("再看图 B。", IMAGE_B);
        var budget = new RagPipeline.Budget(4, 4_000, 1, 4, 4);
        var request = new RagPipeline.Request(SESSION, REQUEST.systemPrompt(), REQUEST.limits(), budget);
        var outcome = pipeline.prepareFromCandidates(path(firstQuestion, answer(FIRST_ANSWER),
                secondQuestion), request, List.of(), RagPromptPrefixTest::score);

        assertThat(promptImages(outcome.messages())).singleElement().satisfies(image -> {
            assertThat(image.attachmentId()).isEqualTo(IMAGE_B.attachmentId());
            assertThat(outcome.missingMedia()).extracting(QaMediaPort.MissingMedia::attachmentId)
                    .containsExactly(IMAGE_A.attachmentId());
        });
    }

    private RagPipeline.Outcome prepare(QaPorts.FrozenPath path) {
        return pipeline.prepare(path, REQUEST, query -> new float[] {1f}, RagPromptPrefixTest::score);
    }

    private RagPipeline.Outcome restore(QaPorts.FrozenPath path, EvidenceSearchPort.Evidence... evidence) {
        return pipeline.prepareFromCandidates(path, REQUEST, List.of(evidence), RagPromptPrefixTest::score);
    }

    private static List<RagPipeline.RerankScore> score(String question,
            List<RagPipeline.RerankCandidate> candidates) {
        return candidates.stream().map(item -> new RagPipeline.RerankScore(item.evidenceId(), 1.0))
                .toList();
    }

    private static void assertExtension(RagPipeline.Outcome earlier, RagPipeline.Outcome later,
            QaPorts.FrozenMessage answer, QaPorts.FrozenMessage question) {
        List<WireMessage> prefix = wireMessages(earlier.messages());
        List<WireMessage> messages = wireMessages(later.messages());
        assertThat(messages).hasSizeGreaterThan(prefix.size());
        assertThat(messages.subList(0, prefix.size())).containsExactlyElementsOf(prefix);
        assertThat(messages.get(prefix.size())).isEqualTo(
                new WireMessage("assistant", List.of(new RagMessage.TextPart(answer.text()))));
        assertThat(later.messages().getLast().role()).isEqualTo("user");
        assertThat(later.messages().getLast().text()).contains(question.text());
    }

    private static String promptText(RagPipeline.Outcome outcome) {
        return outcome.messages().stream().map(RagMessage::text).collect(Collectors.joining("\n"));
    }

    private static List<RagMessage.ImagePart> promptImages(List<RagMessage> messages) {
        return messages.stream().flatMap(message -> message.images().stream()).toList();
    }

    private static List<WireMessage> wireMessages(List<RagMessage> messages) {
        return messages.stream().map(message -> new WireMessage(message.role(), message.parts().stream()
                .map(RagPromptPrefixTest::wirePart).toList())).toList();
    }

    private static Object wirePart(RagMessage.Part part) {
        if (part instanceof RagMessage.ImagePart image) {
            return new WireImage(image.mediaType(), Base64.getEncoder().encodeToString(image.content()));
        }
        return part;
    }

    private record WireMessage(String role, List<Object> parts) { }

    private record WireImage(String mediaType, String content) { }

    private static QaPorts.FrozenPath path(QaPorts.FrozenMessage... messages) {
        var ordered = List.of(messages);
        var attachmentIds = ordered.stream().flatMap(message -> message.attachments().stream())
                .map(QaPorts.AttachmentRef::attachmentId).collect(Collectors.toSet());
        var refs = ordered.stream().map(message -> new QaPorts.MessageRef(message.role(), message.versionId()))
                .toList();
        return new QaPorts.FrozenPath(OWNER, ORIGIN, ordered.size(), ordered, attachmentIds, refs,
                false, false);
    }

    private static QaPorts.FrozenMessage user(String text, QaPorts.AttachmentRef... attachments) {
        return new QaPorts.FrozenMessage("USER", UUID.randomUUID(), text, List.of(attachments));
    }

    private static QaPorts.FrozenMessage answer(String text) {
        return new QaPorts.FrozenMessage("ASSISTANT", UUID.randomUUID(), text, List.of());
    }

    private static QaPorts.AttachmentRef attachment(String filename, String mediaType) {
        return new QaPorts.AttachmentRef(UUID.randomUUID(), filename, mediaType, 3L,
                NOW.plusSeconds(3600), true, UUID.randomUUID());
    }

    private static EvidenceSearchPort.Evidence evidence(long revision, String text) {
        return new EvidenceSearchPort.Evidence("temperature-guide", MATERIAL, VERSION, FILE,
                "chunk-1", "scope-guide", "generation-1", 1L, revision,
                new EvidenceSearchPort.Locator("p=1", 0, text.length()), text, List.of(), 1, "实验指南");
    }

    private static final class AttachmentMedia implements QaMediaPort {
        @Override
        public PreparedMedia readForEvidence(UUID actorId, List<EvidenceLocator> locators,
                MediaBudget budget) {
            return PreparedMedia.empty();
        }

        @Override
        public PreparedMedia readForGeneration(UUID actorId, UUID sessionId,
                List<QaPorts.AttachmentRef> attachments, MediaBudget budget) {
            List<InlineMedia> images = new ArrayList<>();
            List<TextSegment> segments = new ArrayList<>();
            for (QaPorts.AttachmentRef attachment : attachments) {
                if (DOCUMENT.equals(attachment)) {
                    segments.add(new TextSegment(attachment.attachmentId(), attachment.objectId(),
                            attachment.filename(), DOCUMENT_TEXT));
                } else {
                    byte[] content = IMAGE_A.equals(attachment)
                            ? new byte[] {1, 2} : new byte[] {3, 4, 5};
                    images.add(new InlineMedia(attachment.objectId(), attachment.objectId(),
                            attachment.attachmentId(), null, null, null, attachment.mediaType(),
                            "image=1", content));
                }
            }
            return new PreparedMedia(images, segments, List.of());
        }
    }

    private static final class TestTokenCounter implements TokenCounter {
        @Override
        public Count countText(String text) {
            return new Count(text.codePoints().count(), QaPorts.CountKind.EXACT);
        }

        @Override
        public Count countImage(String mediaType, byte[] contentBytes, String locator) {
            return new Count(50, QaPorts.CountKind.EXACT);
        }
    }
}
