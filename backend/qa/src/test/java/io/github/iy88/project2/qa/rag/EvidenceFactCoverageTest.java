package io.github.iy88.project2.qa.rag;

import static org.assertj.core.api.Assertions.assertThat;

import io.github.iy88.project2.contracts.course.EvidenceSearchPort;
import io.github.iy88.project2.contracts.course.EvidenceSearchPort.Channel;
import io.github.iy88.project2.contracts.course.EvidenceSearchPort.ChannelHit;
import io.github.iy88.project2.contracts.course.EvidenceSearchPort.ChannelResults;
import io.github.iy88.project2.contracts.course.EvidenceSearchPort.Evidence;
import io.github.iy88.project2.contracts.course.EvidenceSearchPort.MediaRef;
import io.github.iy88.project2.contracts.course.EvidenceSearchPort.RankedChannel;
import io.github.iy88.project2.qa.QaPorts;
import io.github.iy88.project2.qa.QaViews;
import java.time.Instant;
import java.util.ArrayList;
import java.util.List;
import java.util.Set;
import java.util.UUID;
import org.junit.jupiter.api.Test;

class EvidenceFactCoverageTest {
    private static final UUID OWNER = UUID.fromString("40000000-0000-4000-8000-000000000001");
    private static final UUID SESSION = UUID.fromString("40000000-0000-4000-8000-000000000002");
    private static final UUID MATERIAL = UUID.fromString("40000000-0000-4000-8000-000000000003");
    private static final UUID VERSION = UUID.fromString("40000000-0000-4000-8000-000000000004");
    private static final UUID FILE = UUID.fromString("40000000-0000-4000-8000-000000000005");
    private static final UUID MEDIA = UUID.fromString("40000000-0000-4000-8000-000000000006");
    private static final QaViews.TitleSnapshots TITLES = new QaViews.TitleSnapshots("课程", "节", "资料");
    private static final RagPipeline.ModelLimits LIMITS = new RagPipeline.ModelLimits(10_000, 9000, 1000);

    @Test
    void prefersEvidenceMatchingScopedFactOverSameTitleRecallChannel() {
        Evidence wrongTerm = evidence("e-wrong", "课程安排", "2025秋季学期 第一周停课", List.of());
        Evidence rightTerm = evidence("e-right", "课程安排", "2026秋季学期 第一周停课", List.of());
        RagPipeline pipeline = pipeline(List.of(wrongTerm, rightTerm));
        RetrievalPlan plan = new RetrievalPlan("plan-fp", List.of(
                new RetrievalPlan.QueryPlan("2026秋季 课程安排", List.of("2026秋季学期"))), false, null);
        RagPipeline.Outcome outcome = prepare(pipeline, path("2026秋季 课程安排"),
                request(new RagPipeline.Budget(1, 1000, 2, 100, 500)), plan,
                List.of(new RagPipeline.RerankScore("e-wrong", 0.99),
                        new RagPipeline.RerankScore("e-right", 0.9)));

        assertThat(outcome.evidence()).extracting(RagEvidence::evidenceId)
                .containsExactly("e-right");
        assertThat(outcome.uncoveredFacts()).isEmpty();
    }

    @Test
    void oneSelectedChunkCanCoverSeveralFactsOfACompositeQuestion() {
        Evidence first = evidence("e-first", "资料", "仅包含时长要求", List.of());
        Evidence second = evidence("e-second", "资料", "仅包含总评构成", List.of());
        Evidence combined = evidence("e-combined", "资料", "时长要求 与 总评构成", List.of());
        RagPipeline pipeline = pipeline(List.of(first, second, combined));
        RetrievalPlan plan = new RetrievalPlan("plan-fp", List.of(
                new RetrievalPlan.QueryPlan("复合题", List.of("时长要求", "总评构成"))), false, null);
        RagPipeline.Outcome outcome = prepare(pipeline, path("复合题"),
                request(new RagPipeline.Budget(4, 1000, 2, 100, 500)), plan,
                List.of(new RagPipeline.RerankScore("e-first", 0.99),
                        new RagPipeline.RerankScore("e-second", 0.95),
                        new RagPipeline.RerankScore("e-combined", 0.8)));

        assertThat(outcome.evidence()).isNotEmpty();
        assertThat(outcome.evidence().getFirst().evidenceId()).isEqualTo("e-combined");
        assertThat(outcome.uncoveredFacts()).isEmpty();
    }

    @Test
    void budgetSqueezedFactIsReportedInsteadOfFabricatedEvidence() {
        Evidence first = evidence("e-first", "资料", "事实甲", List.of());
        Evidence second = evidence("e-second", "资料", "事实乙", List.of());
        RagPipeline pipeline = pipeline(List.of(first, second));
        RetrievalPlan plan = new RetrievalPlan("plan-fp", List.of(
                new RetrievalPlan.QueryPlan("问题", List.of("事实甲", "事实乙"))), false, null);
        RagPipeline.Outcome outcome = prepare(pipeline, path("问题"),
                request(new RagPipeline.Budget(4, 3, 2, 100, 500)), plan,
                List.of(new RagPipeline.RerankScore("e-first", 0.99),
                        new RagPipeline.RerankScore("e-second", 0.9)));

        assertThat(outcome.evidence()).extracting(RagEvidence::evidenceId)
                .containsExactly("e-first");
        assertThat(outcome.uncoveredFacts()).containsExactly("事实乙");
        String context = outcome.messages().get(outcome.messages().size() - 2).text();
        assertThat(context).contains("<missing_facts>", "事实乙");
    }

    @Test
    void factWhoseOnlyImageWasDroppedByMediaBudgetBecomesMissing() {
        Evidence imageEvidence = evidence("e-image", "图文资料", "图片事实", List.of(
                new MediaRef(MATERIAL, VERSION, FILE, MEDIA, "image/png", new EvidenceSearchPort.Locator("p=1", 0, 2))));
        RagPipeline pipeline = new RagPipeline(search(List.of(imageEvidence)), new DroppingMedia(), new ExactCounter());
        RetrievalPlan plan = new RetrievalPlan("plan-fp", List.of(
                new RetrievalPlan.QueryPlan("图片问题", List.of("图片事实"))), false, null);
        RagPipeline.Outcome outcome = prepare(pipeline, path("图片问题"),
                request(new RagPipeline.Budget(4, 1000, 2, 100, 500)), plan,
                List.of(new RagPipeline.RerankScore("e-image", 0.99)));

        assertThat(outcome.evidence()).isEmpty();
        assertThat(outcome.uncoveredFacts()).containsExactly("图片事实");
        String context = outcome.messages().get(outcome.messages().size() - 2).text();
        assertThat(context).contains("<missing_facts>", "图片事实");
        assertThat(context).contains("<evidence_status>none</evidence_status>");
    }

    private static RagPipeline.Outcome prepare(RagPipeline pipeline, QaPorts.FrozenPath path,
            RagPipeline.Request request, RetrievalPlan plan, List<RagPipeline.RerankScore> scores) {
        return pipeline.prepare(path, request, query -> new float[] {1f, 0f, 0f},
                (query, candidates) -> scores, evidence -> { },
                new RetrievalContext(RetrievalOptions.defaults(), plan, List.of(), null));
    }

    private static RagPipeline pipeline(List<Evidence> evidence) {
        return new RagPipeline(search(evidence), new EmptyMedia(), new ExactCounter());
    }

    private static EvidenceSearchPort search(List<Evidence> evidence) {
        List<ChannelHit> hits = new ArrayList<>();
        int rank = 0;
        for (Evidence item : evidence) {
            hits.add(new ChannelHit(item, ++rank));
        }
        ChannelResults results = new ChannelResults(List.of(new RankedChannel(Channel.BM25, hits)));
        return new EvidenceSearchPort() {
            @Override
            public ChannelResults searchByChannel(Query query) {
                return results;
            }
        };
    }

    private static QaPorts.FrozenPath path(String question) {
        return new QaPorts.FrozenPath(OWNER, new QaPorts.OriginSnapshot(QaPorts.OriginType.DIRECT, null, null, null, TITLES), 1L, List.of(new QaPorts.FrozenMessage("USER", UUID.randomUUID(), question, List.of())), Set.of(), List.of(), false, false);
    }

    private static RagPipeline.Request request(RagPipeline.Budget budget) {
        return new RagPipeline.Request(SESSION, "系统", LIMITS, budget);
    }

    private static Evidence evidence(String id, String title, String text, List<MediaRef> media) {
        return new Evidence(id, MATERIAL, VERSION, FILE, "chunk-" + id, "scope-m", "gen-1", 2L, 3L, new EvidenceSearchPort.Locator("p=1", 0, text.length()), text, media, 1, title);
    }

    private static final class ExactCounter implements TokenCounter {
        @Override
        public Count countText(String text) {
            return new Count(text == null ? 0 : text.length(), QaPorts.CountKind.EXACT);
        }

        @Override
        public Count countImage(String mediaType, byte[] content, String locator) {
            return new Count(1, QaPorts.CountKind.EXACT);
        }
    }

    private static final class EmptyMedia implements QaMediaPort {
        @Override
        public PreparedMedia readForEvidence(UUID actorId, List<EvidenceLocator> locators,
                MediaBudget budget) {
            return PreparedMedia.empty();
        }

        @Override
        public PreparedMedia readForGeneration(UUID actorId, UUID sessionId,
                List<QaPorts.AttachmentRef> attachments, MediaBudget budget) {
            return PreparedMedia.empty();
        }
    }

    private static final class DroppingMedia implements QaMediaPort {
        @Override
        public PreparedMedia readForEvidence(UUID actorId, List<EvidenceLocator> locators,
                MediaBudget budget) {
            List<QaMediaPort.MissingMedia> missing = new ArrayList<>();
            for (EvidenceLocator locator : locators) {
                missing.add(new QaMediaPort.MissingMedia(null, locator.evidenceId(), MEDIA, "MEDIA_BUDGET_EXCEEDED"));
            }
            return new PreparedMedia(List.of(), List.of(), missing);
        }

        @Override
        public PreparedMedia readForGeneration(UUID actorId, UUID sessionId,
                List<QaPorts.AttachmentRef> attachments, MediaBudget budget) {
            return PreparedMedia.empty();
        }
    }
}
