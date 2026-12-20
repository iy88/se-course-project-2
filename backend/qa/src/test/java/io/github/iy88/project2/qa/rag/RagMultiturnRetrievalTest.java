package io.github.iy88.project2.qa.rag;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import io.github.iy88.project2.contracts.course.EvidenceSearchPort;
import io.github.iy88.project2.contracts.course.EvidenceSearchPort.Channel;
import io.github.iy88.project2.contracts.course.EvidenceSearchPort.ChannelHit;
import io.github.iy88.project2.contracts.course.EvidenceSearchPort.ChannelResults;
import io.github.iy88.project2.contracts.course.EvidenceSearchPort.Evidence;
import io.github.iy88.project2.contracts.course.EvidenceSearchPort.RankedChannel;
import io.github.iy88.project2.qa.QaPorts;
import io.github.iy88.project2.qa.QaViews;
import java.time.Instant;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.UUID;
import org.junit.jupiter.api.Test;

class RagMultiturnRetrievalTest {
    private static final UUID OWNER = UUID.fromString("30000000-0000-4000-8000-000000000101");
    private static final UUID SESSION = UUID.fromString("30000000-0000-4000-8000-000000000102");
    private static final UUID MATERIAL = UUID.fromString("30000000-0000-4000-8000-000000000103");
    private static final UUID VERSION = UUID.fromString("30000000-0000-4000-8000-000000000104");
    private static final UUID FILE = UUID.fromString("30000000-0000-4000-8000-000000000105");
    private static final QaViews.TitleSnapshots TITLES = new QaViews.TitleSnapshots("课程", "节", "资料");
    private static final RagPipeline.ModelLimits LIMITS = new RagPipeline.ModelLimits(10_000, 9000, 1000);
    private static final RetrievalTarget TARGET = new RetrievalTarget("embed-model", 3, "gen-1");
    private static final EvidenceSearchPort.EmbeddingTarget ACTIVE_TARGET =
            new EvidenceSearchPort.EmbeddingTarget("embed-model", 3, "gen-1");

    @Test
    void retrievesBm25AndKnnPerQueryWithProvenanceAndFactCoverage() {
        RecordingSearch search = new RecordingSearch();
        search.channels.put("当前问题", new ChannelResults(List.of(
                new RankedChannel(Channel.BM25, List.of(hit(evidence("e1", "正文一"), 1),
                        hit(evidence("e2", "正文二"), 2))),
                new RankedChannel(Channel.KNN, List.of(hit(evidence("e2", "正文二"), 1),
                        hit(evidence("e3", "正文三"), 2))))));
        search.channels.put("子问题", new ChannelResults(List.of(
                new RankedChannel(Channel.BM25, List.of(hit(evidence("e4", "正文四"), 1))),
                new RankedChannel(Channel.KNN, List.of(hit(evidence("e5", "正文五"), 1))))));
        RagPipeline pipeline = new RagPipeline(search, new EmptyMedia(), new Utf8UpperBoundTokenCounter(10));
        RetrievalPlan plan = new RetrievalPlan("plan-fp", List.of(
                new RetrievalPlan.QueryPlan("子问题", List.of("事实二")),
                new RetrievalPlan.QueryPlan("当前问题", List.of("事实一"))), false, null);
        RetrievalContext context = new RetrievalContext(RetrievalOptions.legacy(), plan, List.of(), null);
        List<String> embedded = new ArrayList<>();
        RagPipeline.Outcome outcome = pipeline.prepare(path(true, true, "当前问题"), request(), query -> {
            embedded.add(query);
            return new float[] {1f, 0f, 0f};
        }, (query, candidates) -> {
            assertThat(query).isEqualTo("当前问题");
            assertThat(candidates).extracting(RagPipeline.RerankCandidate::evidenceId)
                    .contains("e1", "e2", "e3", "e4", "e5");
            return List.of(new RagPipeline.RerankScore("e2", 0.99),
                    new RagPipeline.RerankScore("e5", 0.8),
                    new RagPipeline.RerankScore("e1", 0.7),
                    new RagPipeline.RerankScore("e4", 0.6),
                    new RagPipeline.RerankScore("e3", 0.5));
        }, evidence -> { }, context);

        assertThat(embedded).containsExactly("当前问题", "子问题");
        assertThat(search.queries).containsExactly("当前问题", "子问题");
        assertThat(outcome.evidenceStatus()).isEqualTo(RagPipeline.EvidenceStatus.STRONG);
        assertThat(outcome.evidence()).hasSize(4);
        List<String> selected = outcome.evidence().stream().map(RagEvidence::evidenceId).toList();
        assertThat(selected).containsExactly("e2", "e5", "e1", "e4");
        RagEvidence second = outcome.evidence().stream().filter(item -> item.evidenceId().equals("e2"))
                .findFirst().orElseThrow();
        assertThat(second.sources()).extracting(EvidenceSource::query, EvidenceSource::channel)
                .contains(org.assertj.core.groups.Tuple.tuple("当前问题", "BM25"),
                        org.assertj.core.groups.Tuple.tuple("当前问题", "KNN"));
        assertThat(second.rank()).isEqualTo(1);
        assertThat(outcome.evidence().stream().filter(item -> item.evidenceId().equals("e5"))
                .findFirst().orElseThrow().sources()).extracting(EvidenceSource::query)
                .containsOnly("子问题");
    }

    @Test
    void disabledRewriteIgnoresPlanAndIssuesOnlyOriginalQuestion() {
        RecordingSearch search = new RecordingSearch();
        search.channels.put("当前问题", new ChannelResults(List.of(
                new RankedChannel(Channel.BM25, List.of(hit(evidence("e1", "正文"), 1))))));
        RagPipeline pipeline = new RagPipeline(search, new EmptyMedia(), new Utf8UpperBoundTokenCounter(10));
        RetrievalPlan plan = new RetrievalPlan("plan-fp", List.of(
                new RetrievalPlan.QueryPlan("子问题")), false, null);
        RagPipeline.Outcome outcome = pipeline.prepare(path(false, false, "当前问题"), request(),
                query -> new float[] {1f, 0f, 0f},
                (query, candidates) -> List.of(new RagPipeline.RerankScore("e1", 0.9)),
                evidence -> { }, new RetrievalContext(RetrievalOptions.legacy(), plan, List.of(), null));
        assertThat(search.queries).containsExactly("当前问题");
        assertThat(outcome.evidence()).extracting(RagEvidence::evidenceId).containsExactly("e1");
        assertThat(outcome.evidenceStatus()).isEqualTo(RagPipeline.EvidenceStatus.STRONG);
    }

    @Test
    void weakRelevanceEmptyAndDependencyFailureStayDistinct() {
        RecordingSearch weakSearch = new RecordingSearch();
        weakSearch.channels.put("问题", new ChannelResults(List.of(
                new RankedChannel(Channel.BM25, List.of(hit(evidence("e1", "弱"), 1))))));
        RagPipeline weakPipeline = new RagPipeline(weakSearch, new EmptyMedia(),
                new Utf8UpperBoundTokenCounter(10));
        RetrievalOptions threshold = new RetrievalOptions(0.8, false, 0.0);
        RagPipeline.Outcome weak = weakPipeline.prepare(path(false, false, "问题"), request(),
                query -> new float[] {1f, 0f, 0f},
                (query, candidates) -> List.of(new RagPipeline.RerankScore("e1", 0.2)),
                evidence -> { }, RetrievalContext.of(threshold));
        assertThat(weak.evidence()).isEmpty();
        assertThat(weak.generalKnowledgeOnly()).isTrue();
        assertThat(weak.evidenceStatus()).isEqualTo(RagPipeline.EvidenceStatus.WEAK_RELEVANCE);
        assertThat(weak.messages().get(weak.messages().size() - 2).text()).contains("weakly relevant", "general knowledge");

        RecordingSearch emptySearch = new RecordingSearch();
        RagPipeline emptyPipeline = new RagPipeline(emptySearch, new EmptyMedia(),
                new Utf8UpperBoundTokenCounter(10));
        RagPipeline.Outcome empty = emptyPipeline.prepare(path(false, false, "问题"), request(),
                query -> new float[] {1f, 0f, 0f},
                (query, candidates) -> {
                    throw new AssertionError("reranker must not run without candidates");
                }, evidence -> { }, RetrievalContext.of(threshold));
        assertThat(empty.evidenceStatus()).isEqualTo(RagPipeline.EvidenceStatus.EMPTY);
        assertThat(empty.messages().get(empty.messages().size() - 2).text()).contains("No eligible course material");

        EvidenceSearchPort unavailable = query -> {
            throw new EvidenceSearchPort.Unavailable("EVIDENCE_DOWN", "search unavailable");
        };
        RagPipeline failing = new RagPipeline(unavailable, new EmptyMedia(),
                new Utf8UpperBoundTokenCounter(10));
        assertThatThrownBy(() -> failing.prepare(path(false, false, "问题"), request(),
                query -> new float[] {1f, 0f, 0f}, (query, candidates) -> List.of()))
                .isInstanceOfSatisfying(RagException.class, failure ->
                        assertThat(failure.code()).isEqualTo(RagException.SEARCH_UNAVAILABLE));
    }

    @Test
    void historyVectorEnhancementRequiresMatchingTargetAndKeepsCurrentQuestionFirst() {
        RecordingSearch search = new RecordingSearch();
        search.target = ACTIVE_TARGET;
        search.channels.put("当前问题", new ChannelResults(List.of(
                new RankedChannel(Channel.BM25, List.of(hit(evidence("e1", "当前"), 1))),
                new RankedChannel(Channel.KNN, List.of(hit(evidence("e1", "当前"), 1))))));
        search.channels.put("历史问题", new ChannelResults(List.of(
                new RankedChannel(Channel.BM25, List.of(hit(evidence("bm25-only", "旧词"), 1))),
                new RankedChannel(Channel.KNN, List.of(hit(evidence("e-old", "旧向量"), 1))))));
        RagPipeline pipeline = new RagPipeline(search, new EmptyMedia(), new Utf8UpperBoundTokenCounter(10));
        List<HistoryVector> history = List.of(
                new HistoryVector("历史问题", new float[] {0f, 1f, 0f}, TARGET),
                new HistoryVector("异代历史", new float[] {0f, 1f, 0f},
                        new RetrievalTarget("embed-model", 3, "gen-2")),
                new HistoryVector("维度不符", new float[] {0f, 1f}, TARGET));
        RetrievalOptions options = new RetrievalOptions(null, true, 1.0);
        RetrievalContext context = new RetrievalContext(options, null, history, TARGET);
        List<String> rerankedCandidates = new ArrayList<>();
        RagPipeline.Outcome outcome = pipeline.prepare(path(false, false, "当前问题"), request(),
                query -> new float[] {1f, 0f, 0f},
                (query, candidates) -> {
                    rerankedCandidates.addAll(candidates.stream()
                            .map(RagPipeline.RerankCandidate::evidenceId).toList());
                    return List.of(new RagPipeline.RerankScore("e1", 0.95),
                            new RagPipeline.RerankScore("e-old", 0.9));
                }, evidence -> { }, context);
        assertThat(search.queries).containsExactly("当前问题", "历史问题");
        assertThat(rerankedCandidates).containsExactly("e1", "e-old");
        assertThat(outcome.evidence()).extracting(RagEvidence::evidenceId)
                .containsExactly("e1", "e-old");
        RagEvidence old = outcome.evidence().stream().filter(item -> item.evidenceId().equals("e-old"))
                .findFirst().orElseThrow();
        assertThat(old.sources()).extracting(EvidenceSource::channel, EvidenceSource::historical)
                .containsExactly(org.assertj.core.groups.Tuple.tuple("KNN", true));
        assertThat(outcome.evidence().getFirst().evidenceId()).isEqualTo("e1");
    }

    @Test
    void restoredCandidatesUsePersistedSourcesAndThresholdWithoutRequestingSearchAgain() {
        RecordingSearch search = new RecordingSearch();
        search.failOnSearch = true;
        RagPipeline pipeline = new RagPipeline(search, new EmptyMedia(), new Utf8UpperBoundTokenCounter(10));
        RetrievalPlan plan = new RetrievalPlan("plan-fp", List.of(
                new RetrievalPlan.QueryPlan("当前问题"),
                new RetrievalPlan.QueryPlan("子问题")), false, null);
        Map<String, List<EvidenceSource>> sources = new HashMap<>();
        sources.put("e1", List.of(new EvidenceSource("当前问题", "BM25", 1, 0.01, false)));
        sources.put("e2", List.of(new EvidenceSource("子问题", "KNN", 1, 0.02, false)));
        sources.put("e3", List.of(new EvidenceSource("当前问题", "KNN", 2, 0.01, false)));
        RetrievalContext context = new RetrievalContext(
                new RetrievalOptions(0.75, false, 0.0), plan, List.of(), null);
        RagPipeline.Outcome outcome = pipeline.prepareFromCandidates(path(true, true, "当前问题"),
                request(), List.of(evidence("e1", "一"), evidence("e2", "二"), evidence("e3", "三")),
                (query, candidates) -> List.of(new RagPipeline.RerankScore("e1", 0.95),
                        new RagPipeline.RerankScore("e2", 0.9),
                        new RagPipeline.RerankScore("e3", 0.6)), evidence -> { }, context, sources);
        assertThat(outcome.evidence()).extracting(RagEvidence::evidenceId)
                .containsExactly("e1", "e2");
        assertThat(outcome.evidenceStatus()).isEqualTo(RagPipeline.EvidenceStatus.STRONG);
        assertThat(search.queries).isEmpty();
    }

    private static QaPorts.FrozenPath path(boolean requestedRewrite, boolean effectiveRewrite,
            String question) {
        return new QaPorts.FrozenPath(OWNER,
                new QaPorts.OriginSnapshot(QaPorts.OriginType.DIRECT, null, null, null, TITLES), 1L,
                List.of(new QaPorts.FrozenMessage("USER", UUID.randomUUID(), question, List.of())),
                Set.of(), List.of(), requestedRewrite, effectiveRewrite);
    }

    private static RagPipeline.Request request() {
        return new RagPipeline.Request(SESSION, "系统", LIMITS,
                new RagPipeline.Budget(4, 1000, 2, 100, 500));
    }

    private static ChannelHit hit(Evidence evidence, int rank) {
        return new ChannelHit(evidence, rank);
    }

    private static Evidence evidence(String id, String text) {
        return new Evidence(id, MATERIAL, VERSION, FILE, "chunk-" + id, "scope-m", "gen-1", 2L, 3L,
                new EvidenceSearchPort.Locator("p=1", 0, text.length()), text, List.of(), 1, "标题-" + id);
    }

    private static final class RecordingSearch implements EvidenceSearchPort {
        private final Map<String, ChannelResults> channels = new HashMap<>();
        private final List<String> queries = new ArrayList<>();
        private EmbeddingTarget target;
        private boolean failOnSearch;

        @Override
        public List<Evidence> search(Query query) {
            throw new AssertionError("Channel-aware extraction must use searchByChannel");
        }

        @Override
        public ChannelResults searchByChannel(Query query) {
            if (failOnSearch) {
                throw new AssertionError("restored generation must not search");
            }
            queries.add(query.text());
            return channels.getOrDefault(query.text(),
                    new ChannelResults(List.of(new RankedChannel(Channel.BM25, List.of()),
                            new RankedChannel(Channel.KNN, List.of()))));
        }

        @Override
        public EmbeddingTarget activeEmbeddingTarget() {
            return target;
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
}
