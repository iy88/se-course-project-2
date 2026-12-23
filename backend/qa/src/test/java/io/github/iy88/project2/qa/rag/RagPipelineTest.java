package io.github.iy88.project2.qa.rag;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import io.github.iy88.project2.contracts.course.EvidenceSearchPort;
import io.github.iy88.project2.qa.QaPorts;
import io.github.iy88.project2.qa.QaViews;
import java.time.Instant;
import java.util.ArrayList;
import java.util.List;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.atomic.AtomicBoolean;
import org.junit.jupiter.api.Test;

class RagPipelineTest {
    private static final UUID OWNER = UUID.fromString("30000000-0000-4000-8000-000000000001");
    private static final UUID SESSION = UUID.fromString("30000000-0000-4000-8000-000000000002");
    private static final UUID ATTACHMENT = UUID.fromString("30000000-0000-4000-8000-000000000003");
    private static final UUID MATERIAL = UUID.fromString("30000000-0000-4000-8000-000000000004");
    private static final UUID VERSION = UUID.fromString("30000000-0000-4000-8000-000000000005");
    private static final UUID FILE = UUID.fromString("30000000-0000-4000-8000-000000000006");
    private static final UUID IMAGE_ONE = UUID.fromString("30000000-0000-4000-8000-000000000007");
    private static final UUID IMAGE_TWO = UUID.fromString("30000000-0000-4000-8000-000000000008");
    private static final UUID IMAGE_ATTACHMENT = UUID.fromString("30000000-0000-4000-8000-000000000009");
    private static final Instant NOW = Instant.parse("2099-12-19T00:00:00Z");
    private static final QaViews.TitleSnapshots TITLES = new QaViews.TitleSnapshots("课程", "节", "资料");
    private static final RagPipeline.ModelLimits LIMITS = new RagPipeline.ModelLimits(10000, 9000, 1000);

    @Test
    void preparesGroundedMultimodalMessagesWithHistoryAndInlineMedia() {
        List<EvidenceSearchPort.Query> searched = new ArrayList<>();
        List<RagPipeline.RerankCandidate> rerankedCandidates = new ArrayList<>();
        FakeMedia media = new FakeMedia();
        media.evidence = new QaMediaPort.PreparedMedia(List.of(new QaMediaPort.InlineMedia(IMAGE_ONE, null, null, MATERIAL, VERSION, FILE, "image/png", "p=1", new byte[] {1, 2, 3})), List.of(), List.of());
        media.attachments = new QaMediaPort.PreparedMedia(List.of(new QaMediaPort.InlineMedia(IMAGE_ATTACHMENT, null, ATTACHMENT, null, null, null, "image/jpeg", "attachment", new byte[] {4, 5})), List.of(new QaMediaPort.TextSegment(ATTACHMENT, null, "notes.txt", "附件正文")), List.of());
        EvidenceSearchPort search = query -> {
            searched.add(query);
            return results(List.of(evidence("e1", "PG 证据 e1", "p=1", List.of()),
                    evidence("e2", "PG 证据 e2", "p=1", List.of(new EvidenceSearchPort.MediaRef(MATERIAL, VERSION, FILE, IMAGE_ONE, "image/png", new EvidenceSearchPort.Locator("p=1", 0, 1)))),
                    evidence("e3", "PG 证据 e3", "p=2", List.of()),
                    evidence("e4", "PG 证据 e4", "p=3", List.of()),
                    evidence("e5", "PG 证据 e5", "p=4", List.of()),
                    evidence("e6", "PG 证据 e6", "p=5", List.of())));
        };
        RagPipeline pipeline = new RagPipeline(search, media, new ExactCounter());
        RagPipeline.Request request = new RagPipeline.Request(SESSION, "系统提示", LIMITS, new RagPipeline.Budget(4, 1000, 4, 100, 500));
        QaPorts.FrozenPath path = path(true, List.of(
                new QaPorts.FrozenMessage("USER", UUID.randomUUID(), "历史问题", List.of()),
                new QaPorts.FrozenMessage("ASSISTANT", UUID.randomUUID(), "历史回答", List.of()),
                currentMessage("当前问题")));
        RagPipeline.Outcome outcome = pipeline.prepare(path, request, query -> new float[] {1f, 0f},
                (question, candidates) -> {
                    assertThat(question).isEqualTo("当前问题");
                    rerankedCandidates.addAll(candidates);
                    return List.of(new RagPipeline.RerankScore("e1", 0.1),
                            new RagPipeline.RerankScore("e2", 0.9),
                            new RagPipeline.RerankScore("e3", 0.8),
                            new RagPipeline.RerankScore("e4", 0.7),
                            new RagPipeline.RerankScore("e5", 0.6),
                            new RagPipeline.RerankScore("e6", 0.5));
                });

        assertThat(searched).hasSize(1);
        assertThat(searched.getFirst().scope()).isEqualTo(EvidenceSearchPort.Scope.all());
        assertThat(searched.getFirst().text()).isEqualTo("当前问题");
        assertThat(rerankedCandidates).extracting(RagPipeline.RerankCandidate::evidenceId)
                .containsExactly("e1", "e2", "e3", "e4", "e5", "e6");
        assertThat(outcome.evidence()).extracting(RagEvidence::evidenceId)
                .containsExactly("e2", "e3", "e4", "e5");
        assertThat(outcome.generalKnowledgeOnly()).isFalse();
        assertThat(outcome.images()).hasSize(2);
        assertThat(outcome.missingMedia()).isEmpty();
        assertThat(outcome.messages()).extracting(RagMessage::role)
                .containsExactly("system", "user", "user", "assistant", "user", "user", "user");
        assertThat(outcome.messages().get(1).text()).contains("<context version=\"2\">",
                "<origin_context version=\"1\">");
        assertThat(outcome.messages().get(2).text()).isEqualTo("历史问题");
        assertThat(outcome.messages().get(3).text()).isEqualTo("历史回答");
        RagMessage attachment = outcome.messages().get(4);
        RagMessage context = outcome.messages().get(5);
        RagMessage current = outcome.messages().getLast();
        assertThat(current.text()).isEqualTo("当前问题");
        assertThat(current.images()).isEmpty();
        assertThat(attachment.text()).contains("附件正文", "<attachment_context version=\"1\">");
        assertThat(context.text()).contains("PG 证据 e2", "PG 证据 e5", "<rag_context version=\"1\">")
                .doesNotContain("PG 证据 e1", "附件正文");
        assertThat(outcome.messages()).allSatisfy(message -> assertThat(message.text())
                .doesNotContain("http://", "https://", "oss/", "objectKey"));
        assertThat(attachment.images()).hasSize(1);
        assertThat(attachment.images().getFirst().imageId()).isEqualTo(IMAGE_ATTACHMENT);
        assertThat(attachment.images().getFirst().content()).containsExactly((byte) 4, (byte) 5);
        assertThat(context.images()).hasSize(1);
        assertThat(context.images().getFirst().imageId()).isEqualTo(IMAGE_ONE);
        assertThat(context.images().getFirst().content()).containsExactly((byte) 1, (byte) 2,
                (byte) 3);
        assertThat(outcome.evidence().stream().filter(item -> item.evidenceId().equals("e2"))
                .findFirst().orElseThrow().mediaRefs())
                .extracting(EvidenceSearchPort.MediaRef::mediaId).containsExactly(IMAGE_ONE);
        assertThat(outcome.contextUsage().countKind()).isEqualTo("EXACT");
        assertThat(outcome.contextUsage().contextLimitTokens()).isEqualTo(10_000L);
        assertThat(outcome.contextUsage().effectiveInputLimitTokens()).isEqualTo(9_000L);
        assertThat(outcome.contextUsage().maxOutputTokens()).isEqualTo(1_000L);
        assertThat(outcome.contextUsage().usedInputTokens()).isPositive();
        assertThat(outcome.contextUsage().remainingInputTokens())
                .isEqualTo(9_000L - outcome.contextUsage().usedInputTokens());
        assertThat(media.evidenceCalls).isEqualTo(1);
        assertThat(media.attachmentCalls).isEqualTo(1);
        assertThat(media.evidenceLocators).extracting(QaMediaPort.EvidenceLocator::evidenceId)
                .containsExactly("e2", "e3", "e4", "e5");
    }

    @Test
    void mergesMultipleRetrievalQueriesAndDeduplicatesEvidence() {
        List<EvidenceSearchPort.Query> searched = new ArrayList<>();
        List<String> rerankQuestions = new ArrayList<>();
        List<RagPipeline.RerankCandidate> reranked = new ArrayList<>();
        EvidenceSearchPort search = query -> {
            searched.add(query);
            if (query.text().equals("子查询一")) {
                return results(List.of(evidence("e1", "一", "p=1", List.of()),
                        evidence("e2", "二", "p=2", List.of())));
            }
            return results(List.of(evidence("e2", "二", "p=2", List.of()),
                    evidence("e3", "三", "p=3", List.of())));
        };
        RagPipeline pipeline = new RagPipeline(search, new FakeMedia(), new ExactCounter());
        RagPipeline.Request request = new RagPipeline.Request(SESSION, "系统", LIMITS, List.of("子查询一", "子查询二"));
        RagPipeline.Outcome outcome = pipeline.prepare(path(false, List.of(currentMessage("原问题"))),
                request, query -> new float[] {0f, 1f}, (question, candidates) -> {
                    rerankQuestions.add(question);
                    reranked.addAll(candidates);
                    return List.of(new RagPipeline.RerankScore("e3", 0.9),
                            new RagPipeline.RerankScore("e1", 0.5),
                            new RagPipeline.RerankScore("e2", 0.1));
                });
        assertThat(searched).hasSize(2);
        assertThat(searched).extracting(EvidenceSearchPort.Query::text)
                .containsExactly("子查询一", "子查询二");
        assertThat(reranked).extracting(RagPipeline.RerankCandidate::evidenceId)
                .containsExactlyInAnyOrder("e1", "e2", "e3");
        assertThat(rerankQuestions).containsExactly("原问题");
        assertThat(outcome.evidence()).extracting(RagEvidence::evidenceId)
                .containsExactly("e3", "e1", "e2");
    }

    @Test
    void noEvidenceUsesGeneralKnowledgeWithoutCallingReranker() {
        RagPipeline pipeline = new RagPipeline(query -> results(List.of()), new FakeMedia(), new ExactCounter());
        RagPipeline.Outcome outcome = pipeline.prepare(path(false, List.of(currentMessage("当前问题"))),
                new RagPipeline.Request(SESSION, "系统", LIMITS),
                query -> new float[] {1f}, (question, candidates) -> {
                    throw new AssertionError("Reranker must not run without candidates");
                });
        assertThat(outcome.evidence()).isEmpty();
        assertThat(outcome.generalKnowledgeOnly()).isTrue();
        assertThat(outcome.messages().getLast().text()).isEqualTo("当前问题");
        assertThat(outcome.messages().getFirst().text())
                .contains("general knowledge", "no eligible course material evidence");
        assertThat(outcome.messages().getLast().images()).isEmpty();
    }

    @Test
    void searchFailureIsNotConvertedToEmptyEvidence() {
        EvidenceSearchPort search = query -> {
            throw new EvidenceSearchPort.Unavailable("EVIDENCE_SNAPSHOT_MISSING", "missing snapshot");
        };
        RagPipeline pipeline = new RagPipeline(search, new FakeMedia(), new ExactCounter());
        assertThatThrownBy(() -> pipeline.prepare(path(false, List.of(currentMessage("问题"))),
                new RagPipeline.Request(SESSION, "系统", LIMITS), query -> new float[] {1f},
                (question, candidates) -> List.of()))
                .isInstanceOfSatisfying(RagException.class, failure ->
                        assertThat(failure.code()).isEqualTo(RagException.SEARCH_UNAVAILABLE));
    }

    @Test
    void emptyOrUnknownRerankResultFailsInsteadOfUsingRecallOrder() {
        EvidenceSearchPort search = query -> results(List.of(evidence("e1", "正文", "p=1", List.of())));
        RagPipeline pipeline = new RagPipeline(search, new FakeMedia(), new ExactCounter());
        QaPorts.FrozenPath path = path(false, List.of(currentMessage("问题")));
        RagPipeline.Request request = new RagPipeline.Request(SESSION, "系统", LIMITS);
        assertThatThrownBy(() -> pipeline.prepare(path, request, query -> new float[] {1f},
                (question, candidates) -> List.of()))
                .isInstanceOfSatisfying(RagException.class, failure ->
                        assertThat(failure.code()).isEqualTo(RagException.RERANK_INVALID));
        assertThatThrownBy(() -> pipeline.prepare(path, request, query -> new float[] {1f},
                (question, candidates) -> List.of(new RagPipeline.RerankScore("unknown", 0.5))))
                .isInstanceOfSatisfying(RagException.class, failure ->
                        assertThat(failure.code()).isEqualTo(RagException.RERANK_INVALID));
        assertThatThrownBy(() -> pipeline.prepare(path, request, query -> new float[] {1f},
                (question, candidates) -> {
                    throw new IllegalStateException("reranker down");
                }))
                .isInstanceOfSatisfying(RagException.class, failure ->
                        assertThat(failure.code()).isEqualTo(RagException.RERANK_UNAVAILABLE));
    }

    @Test
    void enforcesContextLimitAndFailsClosedWhenCountingIsUnavailable() {
        RagPipeline pipeline = new RagPipeline(query -> results(List.of()), new FakeMedia(), new ExactCounter());
        QaPorts.FrozenPath path = path(false, List.of(currentMessage("问题")));
        RagPipeline.ModelLimits small = new RagPipeline.ModelLimits(30, 25, 5);
        assertThatThrownBy(() -> pipeline.prepare(path,
                new RagPipeline.Request(SESSION, "系统", small, new RagPipeline.Budget(1, 100, 0, 0, 0)),
                query -> new float[] {1f}, (question, candidates) -> List.of()))
                .isInstanceOfSatisfying(RagException.class, failure ->
                        assertThat(failure.code()).isEqualTo(RagException.CONTEXT_LIMIT_EXCEEDED));

        ExactCounter failing = new ExactCounter();
        failing.failText = true;
        RagPipeline unavailable = new RagPipeline(query -> results(List.of()), new FakeMedia(), failing);
        assertThatThrownBy(() -> unavailable.prepare(path,
                new RagPipeline.Request(SESSION, "系统", LIMITS), query -> new float[] {1f},
                (question, candidates) -> List.of()))
                .isInstanceOfSatisfying(RagException.class, failure ->
                        assertThat(failure.code()).isEqualTo(RagException.CONTEXT_COUNT_UNAVAILABLE));
    }

    @Test
    void mediaBudgetAppliesAcrossEvidenceAndAttachmentsAndRecordsMissingMedia() {
        FakeMedia media = new FakeMedia();
        media.evidence = new QaMediaPort.PreparedMedia(List.of(
                new QaMediaPort.InlineMedia(IMAGE_ONE, null, null, MATERIAL, VERSION, FILE, "image/png", "p=1", new byte[10]),
                new QaMediaPort.InlineMedia(IMAGE_TWO, null, null, MATERIAL, VERSION, FILE, "image/png", "p=2", new byte[60])), List.of(), List.of());
        media.attachments = new QaMediaPort.PreparedMedia(List.of(), List.of(new QaMediaPort.TextSegment(ATTACHMENT, null, "notes.txt", "不应发送")), List.of());
        EvidenceSearchPort search = query -> results(List.of(evidence("e1", "证据", "p=1", List.of(
                new EvidenceSearchPort.MediaRef(MATERIAL, VERSION, FILE, IMAGE_ONE, "image/png", new EvidenceSearchPort.Locator("p=1", 0, 1)),
                new EvidenceSearchPort.MediaRef(MATERIAL, VERSION, FILE, IMAGE_TWO, "image/png", new EvidenceSearchPort.Locator("p=2", 0, 1))))));
        RagPipeline pipeline = new RagPipeline(search, media, new ExactCounter());
        RagPipeline.Request request = new RagPipeline.Request(SESSION, "系统", LIMITS, new RagPipeline.Budget(1, 1000, 1, 50, 100));
        RagPipeline.Outcome outcome = pipeline.prepare(path(true, List.of(currentMessage("问题"))),
                request, query -> new float[] {1f}, (question, candidates) ->
                        List.of(new RagPipeline.RerankScore("e1", 1.0)));
        assertThat(outcome.images()).extracting(QaMediaPort.InlineMedia::imageId)
                .containsExactly(IMAGE_ONE);
        assertThat(outcome.missingMedia()).extracting(QaMediaPort.MissingMedia::reason)
                .containsExactly("MEDIA_ITEM_TOO_LARGE");
        assertThat(media.attachmentCalls).isEqualTo(1);
        assertThat(outcome.evidence().getFirst().mediaRefs())
                .extracting(EvidenceSearchPort.MediaRef::mediaId).containsExactly(IMAGE_ONE);
        assertThat(outcome.messages().get(outcome.messages().size() - 2).text())
                .contains("MEDIA_ITEM_TOO_LARGE");
        assertThat(outcome.messages().get(2).text()).contains("attachment_context", "不应发送");
    }

    @Test
    void currentPathUsageIncludesSystemAndHistoryAndReportsUnavailableWhenCountingFails() {
        RagPipeline pipeline = new RagPipeline(query -> results(List.of()), new FakeMedia(), new ExactCounter());
        QaPorts.FrozenPath path = path(false, List.of(
                new QaPorts.FrozenMessage("USER", UUID.randomUUID(), "历史问题", List.of()),
                new QaPorts.FrozenMessage("ASSISTANT", UUID.randomUUID(), "历史回答", List.of())));
        QaViews.ContextUsage usage = pipeline.currentPathUsage(path, "系统", LIMITS);
        assertThat(usage.countKind()).isEqualTo("EXACT");
        assertThat(usage.usedInputTokens()).isPositive();
        assertThat(usage.remainingInputTokens()).isEqualTo(9000L - usage.usedInputTokens());

        ExactCounter failing = new ExactCounter();
        failing.failText = true;
        RagPipeline unavailable = new RagPipeline(query -> results(List.of()), new FakeMedia(), failing);
        QaViews.ContextUsage projected = unavailable.currentPathUsage(path, "系统", LIMITS);
        assertThat(projected.countKind()).isEqualTo("UNAVAILABLE");
        assertThat(projected.usedInputTokens()).isNull();
        assertThat(projected.effectiveInputLimitTokens()).isNull();
        assertThat(projected.remainingInputTokens()).isNull();
    }

    @Test
    void revalidatesRerankCandidatesAndSentGenerationEvidenceWithFilesAndScope() {
        List<EvidenceSearchPort.Revalidation> rerankChecks = new ArrayList<>();
        FakeMedia media = new FakeMedia();
        media.evidence = new QaMediaPort.PreparedMedia(List.of(new QaMediaPort.InlineMedia(IMAGE_ONE, null, null, MATERIAL, VERSION, FILE, "image/png", "p=1", new byte[] {1, 2, 3})), List.of(), List.of());
        EvidenceSearchPort search = query -> results(List.of(evidence("e1", "证据", "p=1",
                List.of(new EvidenceSearchPort.MediaRef(MATERIAL, VERSION, FILE, IMAGE_ONE, "image/png", new EvidenceSearchPort.Locator("p=1", 0, 1))))));
        RagPipeline pipeline = new RagPipeline(search, media, new ExactCounter());
        QaPorts.FrozenPath path = path(false, List.of(currentMessage("问题")));
        RagPipeline.Outcome outcome = pipeline.prepare(path,
                new RagPipeline.Request(SESSION, "系统", LIMITS), query -> new float[] {1f},
                (question, candidates) -> List.of(new RagPipeline.RerankScore("e1", 1.0)),
                check -> {
                    rerankChecks.add(check);
                    assertThat(check.scope()).isEqualTo(EvidenceSearchPort.Scope.all());
                    assertThat(check.evidence()).hasSize(1);
                    EvidenceSearchPort.Evidence evidence = check.evidence().getFirst();
                    assertThat(evidence.materialVersionId()).isEqualTo(VERSION);
                    assertThat(evidence.materialFileId()).isEqualTo(FILE);
                    assertThat(evidence.modelGeneration()).isEqualTo("gen-1");
                    assertThat(evidence.mediaRefs()).isEmpty();
                });

        assertThat(rerankChecks).hasSize(1);
        EvidenceSearchPort.Revalidation generation = pipeline.generationRevalidation(path,
                outcome.evidence());
        assertThat(generation.scope()).isEqualTo(EvidenceSearchPort.Scope.all());
        assertThat(generation.evidence()).hasSize(1);
        EvidenceSearchPort.Evidence sent = generation.evidence().getFirst();
        assertThat(sent.materialVersionId()).isEqualTo(VERSION);
        assertThat(sent.materialFileId()).isEqualTo(FILE);
        assertThat(sent.scopeKey()).isEqualTo("scope-m");
        assertThat(sent.mediaRefs()).extracting(EvidenceSearchPort.MediaRef::materialFileId)
                .containsExactly(FILE);
    }

    @Test
    void rerankEvidenceGateFailurePreventsRerankProviderCall() {
        RagPipeline pipeline = new RagPipeline(query -> results(List.of(evidence("e1", "证据", "p=1", List.of()))), new FakeMedia(), new ExactCounter());
        assertThatThrownBy(() -> pipeline.prepare(path(false, List.of(currentMessage("问题"))),
                new RagPipeline.Request(SESSION, "系统", LIMITS), query -> new float[] {1f},
                (question, candidates) -> {
                    throw new AssertionError("reranker must not run when evidence is invalid");
                }, check -> {
                    throw new IllegalStateException("material replaced");
                })).isInstanceOf(IllegalStateException.class)
                .hasMessageContaining("material replaced");
    }

    @Test
    void preparesRestoredCandidatesWithoutRecallAndPreservesMedia() {
        List<EvidenceSearchPort.Query> searched = new ArrayList<>();
        FakeMedia media = new FakeMedia();
        media.evidence = new QaMediaPort.PreparedMedia(List.of(new QaMediaPort.InlineMedia(IMAGE_ONE, null, null, MATERIAL, VERSION, FILE, "image/png", "p=1", new byte[] {1, 2, 3})), List.of(), List.of());
        EvidenceSearchPort.Evidence original = evidence("e1", "PG 证据 e1", "p=1", List.of(
                new EvidenceSearchPort.MediaRef(MATERIAL, VERSION, FILE, IMAGE_ONE, "image/png", new EvidenceSearchPort.Locator("p=1", 0, 1))));
        RagPipeline pipeline = new RagPipeline(query -> {
            searched.add(query);
            return results(List.of());
        }, media, new ExactCounter());
        RagPipeline.Outcome outcome = pipeline.prepareFromCandidates(
                path(false, List.of(currentMessage("当前问题"))),
                new RagPipeline.Request(SESSION, "系统", LIMITS), List.of(original),
                (question, candidates) -> List.of(new RagPipeline.RerankScore("e1", 1.0)));

        assertThat(searched).isEmpty();
        assertThat(outcome.evidence()).extracting(RagEvidence::evidenceId).containsExactly("e1");
        assertThat(outcome.evidence().getFirst().mediaRefs())
                .extracting(EvidenceSearchPort.MediaRef::mediaId).containsExactly(IMAGE_ONE);
        assertThat(outcome.images()).extracting(QaMediaPort.InlineMedia::imageId)
                .containsExactly(IMAGE_ONE);
        assertThat(outcome.messages().get(outcome.messages().size() - 2).text())
                .contains("PG 证据 e1");
        assertThat(outcome.messages().getLast().text()).isEqualTo("当前问题");
        assertThat(media.evidenceCalls).isEqualTo(1);
    }

    private static QaPorts.FrozenPath path(boolean attachment, List<QaPorts.FrozenMessage> messages) {
        return new QaPorts.FrozenPath(OWNER, new QaPorts.OriginSnapshot(QaPorts.OriginType.DIRECT, null, null, null, TITLES), 3L, messages, attachment ? Set.of(ATTACHMENT) : Set.of(), List.of(), false, false);
    }

    private static QaPorts.FrozenMessage currentMessage(String text) {
        return new QaPorts.FrozenMessage("USER", UUID.randomUUID(), text, List.of(
                new QaPorts.AttachmentRef(ATTACHMENT, "notes.txt", "text/plain", 10L, NOW.plusSeconds(3600), true, UUID.randomUUID())));
    }

    private static EvidenceSearchPort.Evidence evidence(String id, String text, String unitRef,
            List<EvidenceSearchPort.MediaRef> mediaRefs) {
        return new EvidenceSearchPort.Evidence(id, MATERIAL, VERSION, FILE, "chunk-" + id, "scope-m", "gen-1", 2L, 3L, new EvidenceSearchPort.Locator(unitRef, 0, text.length()), text, mediaRefs, 1, "标题-" + id);
    }

    private static EvidenceSearchPort.ChannelResults results(
            List<EvidenceSearchPort.Evidence> evidence) {
        List<EvidenceSearchPort.ChannelHit> hits = new ArrayList<>();
        int rank = 0;
        for (EvidenceSearchPort.Evidence item : evidence) {
            hits.add(new EvidenceSearchPort.ChannelHit(item, ++rank));
        }
        return new EvidenceSearchPort.ChannelResults(List.of(
                new EvidenceSearchPort.RankedChannel(
                        EvidenceSearchPort.Channel.BM25, hits)));
    }

    private static final class ExactCounter implements TokenCounter {
        private boolean failText;

        @Override
        public Count countText(String text) {
            if (failText) {
                throw new IllegalStateException("tokenizer unavailable");
            }
            return new Count(text.codePoints().count(), QaPorts.CountKind.EXACT);
        }

        @Override
        public Count countImage(String mediaType, byte[] contentBytes, String locator) {
            return new Count(50, QaPorts.CountKind.EXACT);
        }
    }

    private static final class FakeMedia implements QaMediaPort {
        private PreparedMedia evidence = PreparedMedia.empty();
        private PreparedMedia attachments = PreparedMedia.empty();
        private int evidenceCalls;
        private int attachmentCalls;
        private MediaBudget evidenceBudget;
        private MediaBudget attachmentBudget;
        private List<EvidenceLocator> evidenceLocators = List.of();

        @Override
        public PreparedMedia readForEvidence(UUID actorId, List<EvidenceLocator> locators,
                MediaBudget budget) {
            evidenceCalls++;
            evidenceBudget = budget;
            evidenceLocators = List.copyOf(locators);
            return evidence;
        }

        @Override
        public PreparedMedia readForGeneration(UUID actorId, UUID sessionId,
                List<QaPorts.AttachmentRef> attachments, MediaBudget budget) {
            attachmentCalls++;
            attachmentBudget = budget;
            return this.attachments;
        }
    }
}
