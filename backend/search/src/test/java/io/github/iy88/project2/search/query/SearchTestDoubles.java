package io.github.iy88.project2.search.query;

import io.github.iy88.project2.contracts.course.CoursePorts;
import io.github.iy88.project2.contracts.course.EmbeddingAdmissionPort;
import io.github.iy88.project2.contracts.course.MaterialPorts;
import io.github.iy88.project2.contracts.course.ModelUsagePort;
import io.github.iy88.project2.contracts.course.PublicationPort;
import io.github.iy88.project2.llm.TextEmbeddingModel;
import io.github.iy88.project2.search.SearchFailure;
import io.github.iy88.project2.search.SearchProjection;
import io.github.iy88.project2.search.embedding.ModelCall;
import io.github.iy88.project2.search.embedding.ModelCallRepository;
import io.github.iy88.project2.search.index.ActiveScopeReader;
import io.github.iy88.project2.search.index.IndexExecutionStore;
import java.time.Instant;
import java.util.Collection;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.BrokenBarrierException;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.CyclicBarrier;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.TimeoutException;
import java.util.function.Function;
import java.util.function.IntConsumer;

/** Test doubles shared by the search query service tests. */
final class SearchTestDoubles {
    private SearchTestDoubles() {
    }

    /** Identifiers the doubles need to build projections that match the test fixtures. */
    record TestIds(UUID courseA, UUID contentA, UUID sectionA, UUID courseB, UUID contentB, UUID sectionB,
            UUID material, UUID materialVersion, UUID category) {
    }

    /** A verified candidate; its scope is formed when it is read, in the generation read at that time. */
    record ScopedCandidate(UUID candidateId, long publicationEpoch,
            Function<String, IndexExecutionStore.ActiveScope> scope) {
    }

    static ScopedCandidate scope(UUID candidateId, long epoch, long attempt, String indexScope) {
        return new ScopedCandidate(candidateId, epoch,
                generation -> new IndexExecutionStore.ActiveScope(candidateId, epoch, attempt, generation, 3,
                        indexScope));
    }

    static SearchProjection.Hit hit(String kind, UUID course, UUID content, UUID section, double score,
            String documentId) {
        return new SearchProjection.Hit(documentId, "chunk-" + documentId, kind, course.toString(),
                content == null ? null : content.toString(), section == null ? null : section.toString(), null, null,
                "标题", "正文", "", "SOURCE", "locator", score);
    }

    static class FakeCourses implements CoursePorts {
        private final List<ActiveCourse> active;
        private final TestIds ids;
        final CountDownLatch materialProjectionEntered = new CountDownLatch(1);
        final CountDownLatch releaseMaterialProjection = new CountDownLatch(1);
        final Set<UUID> offlineCourses = new HashSet<>();
        volatile IntConsumer onProjection = calls -> { };
        volatile Runnable onOffline = () -> { };
        boolean changeCurrentVersion;
        boolean blockMaterialProjection;
        int projectionCalls;
        int offlineAt = Integer.MAX_VALUE;
        int browseCalls;
        volatile boolean offline;

        FakeCourses(List<ActiveCourse> active, TestIds ids) {
            this.active = active;
            this.ids = ids;
        }

        void takeOffline(UUID courseId) {
            offlineCourses.add(courseId);
        }

        void blockMaterialProjection() {
            blockMaterialProjection = true;
        }

        void releaseMaterialProjection() {
            releaseMaterialProjection.countDown();
        }

        @Override
        public ActiveProjection activeProjection(List<UUID> courseIds, List<UUID> materialIds) {
            projectionCalls++;
            onProjection.accept(projectionCalls);
            if (projectionCalls >= offlineAt && !offline) {
                offline = true;
                onOffline.run();
            }
            if (blockMaterialProjection && projectionCalls == 2) {
                materialProjectionEntered.countDown();
                try {
                    if (!releaseMaterialProjection.await(5, TimeUnit.SECONDS)) {
                        throw new AssertionError("material projection was not released");
                    }
                } catch (InterruptedException interrupted) {
                    Thread.currentThread().interrupt();
                    throw new AssertionError("interrupted while waiting for material projection", interrupted);
                }
            }
            List<ActiveCourse> selected = active.stream()
                    .filter(course -> !offlineCourses.contains(course.courseId()))
                    .filter(course -> !offline || !course.courseId().equals(ids.courseA()))
                    .filter(course -> courseIds.isEmpty() || courseIds.contains(course.courseId()))
                    .map(course -> changeCurrentVersion && projectionCalls >= 2
                            && course.courseId().equals(ids.courseA())
                            ? new ActiveCourse(course.courseId(), UUID.randomUUID(), course.publicationEpoch() + 1,
                                    course.firstPublishedAt(), course.categoryId(), course.tagIds())
                            : course)
                    .toList();
            var bindings = selected.stream().map(course -> new Binding(UUID.randomUUID(),
                    new SectionContext(course.courseId(), course.contentId(),
                            course.courseId().equals(ids.courseA()) ? ids.sectionA() : ids.sectionB()),
                    ids.material())).toList();
            return new ActiveProjection(selected, bindings,
                    List.of(new DirectoryEntry(ids.category(), "计算机")), List.of());
        }

        @Override
        public BrowsePage browse(BrowseFilter filter) {
            browseCalls++;
            List<BrowseCourse> items = active.stream()
                    .filter(course -> !offlineCourses.contains(course.courseId()))
                    .filter(course -> !offline || !course.courseId().equals(ids.courseA()))
                    .filter(course -> filter.categoryId() == null || filter.categoryId().equals(course.categoryId()))
                    .filter(course -> filter.tagIds() == null || filter.tagIds().isEmpty()
                            || !java.util.Collections.disjoint(filter.tagIds(), course.tagIds()))
                    .map(this::browseCourse).toList();
            int offset = filter.cursor() == null ? 0 : Integer.parseInt(filter.cursor());
            int end = Math.min(items.size(), offset + filter.limit());
            return new BrowsePage(items.subList(offset, end), end < items.size() ? Integer.toString(end) : null);
        }

        private BrowseCourse browseCourse(ActiveCourse course) {
            return new BrowseCourse(course, course.courseId().equals(ids.courseA()) ? "课程 A" : "课程 B",
                    "简介", null);
        }

        @Override
        public FrozenCourse frozenForIndex(PublicationPort.ExecutionKey execution) {
            throw new UnsupportedOperationException();
        }

        @Override
        public SectionReference resolveReference(Subject viewer, SectionContext section, UUID referenceId) {
            throw new UnsupportedOperationException();
        }

        @Override
        public void requireDraftAccess(Subject viewer, DraftAccessContext draft) {
            throw new UnsupportedOperationException();
        }

        @Override
        public SectionReference resolveDraftReference(Subject viewer, DraftAccessContext draft, UUID sectionId,
                UUID referenceId) {
            throw new UnsupportedOperationException();
        }

        @Override
        public TakedownImpact takedownImpact(UUID materialId, UUID materialVersionId) {
            throw new UnsupportedOperationException();
        }

        @Override
        public TakedownImpact recheckAndApplyTakedown(UUID materialId, UUID materialVersionId,
                String expectedFingerprint) {
            throw new UnsupportedOperationException();
        }
    }

    static final class FakeMaterials implements MaterialPorts {
        private final List<ActiveMaterial> active;
        int calls;
        List<ActiveMaterial> afterRecall;

        FakeMaterials(List<ActiveMaterial> active) {
            this.active = active;
        }

        @Override
        public List<ActiveMaterial> activeProjection(List<UUID> materialIds) {
            calls++;
            var versions = calls > 1 && afterRecall != null ? afterRecall : active;
            return versions.stream().filter(material -> materialIds.contains(material.materialId())).toList();
        }

        @Override
        public LogicalFile resolveForDraft(CoursePorts.Subject editor, DraftContext draft, UUID logicalFileId) {
            throw new UnsupportedOperationException();
        }

        @Override
        public ConfirmedOriginal resolvePublished(CoursePorts.Subject viewer, CoursePorts.SectionReference reference) {
            throw new UnsupportedOperationException();
        }

        @Override
        public FrozenMaterial frozenForIndex(PublicationPort.ExecutionKey execution) {
            throw new UnsupportedOperationException();
        }
    }

    static final class FakeProjection implements SearchProjection {
        private final TestIds ids;
        final List<Query> queries = new CopyOnWriteArrayList<>();
        final Map<String, Function<Integer, List<Hit>>> legs = new HashMap<>();
        CountDownLatch legsStarted;
        boolean materialOnly;
        boolean bodyOnly;
        boolean failKnn;
        private CyclicBarrier legBarrier;
        private boolean metadataOnlyOne;

        FakeProjection(TestIds ids) {
            this.ids = ids;
        }

        @Override
        public void ensureIndex(String index, int dimensions) {
        }

        @Override
        public boolean exists(String index) {
            return true;
        }

        @Override
        public void write(String index, List<io.github.iy88.project2.search.SearchIndex.Document> documents) {
        }

        @Override
        public void refresh(String index) {
        }

        void expectConcurrentLegs(int count) {
            legBarrier = new CyclicBarrier(count);
        }

        void expectLegsStarted(int count) {
            legsStarted = new CountDownLatch(count);
        }

        @Override
        public List<Hit> bm25(String index, Query query) {
            legStarted(query);
            String key = query.documentKinds().iterator().next() + " bm25";
            if (legs.containsKey(key)) {
                return legs.get(key).apply(query.limit());
            }
            if (materialOnly) {
                return query.documentKinds().contains("MATERIAL") ? List.of(materialHit()) : List.of();
            }
            if (bodyOnly) {
                return query.documentKinds().contains("SECTION_BODY")
                        ? List.of(hit("SECTION_BODY", ids.courseA(), ids.contentA(), ids.sectionA(), null, null,
                                "节", "正文"))
                        : List.of();
            }
            if (metadataOnlyOne) {
                return query.documentKinds().contains("COURSE_METADATA")
                        ? List.of(hit("COURSE_METADATA", ids.courseA(), ids.contentA(), null, null, null,
                                "课程 A", "图"))
                        : List.of();
            }
            if (query.documentKinds().contains("COURSE_METADATA")) {
                return List.of(hit("COURSE_METADATA", ids.courseA(), ids.contentA(), null, null, null,
                        "课程 A", "图"));
            }
            if (query.documentKinds().contains("COURSE_OUTLINE")) {
                return List.of(hit("COURSE_OUTLINE", ids.courseB(), ids.contentB(), ids.sectionB(), null, null,
                        "章", "图"));
            }
            return List.of();
        }

        @Override
        public List<Hit> knn(String index, Query query) {
            legStarted(query);
            if (failKnn) {
                throw new SearchFailure(SearchFailure.Kind.UNAVAILABLE, "synthetic");
            }
            String key = query.documentKinds().iterator().next() + " knn";
            if (legs.containsKey(key)) {
                return legs.get(key).apply(query.limit());
            }
            if (materialOnly || bodyOnly || metadataOnlyOne) {
                return List.of();
            }
            if (query.documentKinds().contains("COURSE_METADATA")) {
                return List.of(hit("COURSE_METADATA", ids.courseB(), ids.contentB(), null, null, null,
                        "课程 B", "图"));
            }
            return List.of();
        }

        @Override
        public Manifest verify(String index, String scope) {
            throw new UnsupportedOperationException();
        }

        @Override
        public int deleteScope(String index, String scope) {
            return 0;
        }

        private void legStarted(Query query) {
            queries.add(query);
            if (legsStarted != null) {
                legsStarted.countDown();
            }
            if (legBarrier == null) {
                return;
            }
            try {
                legBarrier.await(5, TimeUnit.SECONDS);
            } catch (InterruptedException interrupted) {
                Thread.currentThread().interrupt();
                throw new AssertionError("interrupted while waiting for concurrent legs", interrupted);
            } catch (BrokenBarrierException | TimeoutException failure) {
                throw new AssertionError("not all expected query legs started concurrently", failure);
            }
        }

        private Hit materialHit() {
            return hit("MATERIAL", ids.courseA(), null, ids.sectionA(), ids.material(), ids.materialVersion(),
                    "讲义", "资料");
        }

        private Hit hit(String kind, UUID course, UUID content, UUID section, UUID hitMaterial, UUID version,
                String title, String body) {
            return new Hit(UUID.randomUUID().toString(), UUID.randomUUID().toString(), kind, course.toString(),
                    content == null ? null : content.toString(), section == null ? null : section.toString(),
                    hitMaterial == null ? null : hitMaterial.toString(),
                    version == null ? null : version.toString(), title, body, "", "SOURCE", "locator", 1.0);
        }
    }

    static final class FakeScopes implements ActiveScopeReader {
        private final Map<UUID, List<ScopedCandidate>> scopes;
        private final java.util.function.Supplier<String> generation;

        FakeScopes(Map<UUID, List<ScopedCandidate>> scopes,
                java.util.function.Supplier<String> generation) {
            this.scopes = scopes;
            this.generation = generation;
        }

        @Override
        public Map<UUID, IndexExecutionStore.ActiveScope> activeScopeDetails(PublicationPort.Kind kind,
                Collection<UUID> subjectIds) {
            Map<UUID, IndexExecutionStore.ActiveScope> result = new HashMap<>();
            for (UUID id : subjectIds) {
                List<ScopedCandidate> candidates = scopes.get(id);
                if (candidates != null && !candidates.isEmpty()) {
                    result.put(id, candidates.getLast().scope().apply(generation.get()));
                }
            }
            return result;
        }

        @Override
        public Map<UUID, IndexExecutionStore.ActiveScope> verifiedScopes(PublicationPort.Kind kind,
                Map<UUID, ExpectedScope> expected) {
            Map<UUID, IndexExecutionStore.ActiveScope> result = new HashMap<>();
            for (Map.Entry<UUID, ExpectedScope> entry : expected.entrySet()) {
                List<ScopedCandidate> candidates = scopes.get(entry.getKey());
                if (candidates == null) {
                    continue;
                }
                candidates.stream()
                        .filter(candidate -> candidate.candidateId()
                                .equals(entry.getValue().candidateId())
                                && candidate.publicationEpoch() == entry.getValue().publicationEpoch())
                        .findFirst()
                        .ifPresent(candidate -> result.put(entry.getKey(), candidate.scope().apply(generation.get())));
            }
            return result;
        }
    }

    static final class FakeAdmission implements EmbeddingAdmissionPort {
        private final Instant now;

        FakeAdmission(Instant now) {
            this.now = now;
        }

        @Override
        public Admission acquire(UUID attemptId, long inputUnits) {
            return new Allocated(attemptId, now, now.plusSeconds(1), now.plusSeconds(2));
        }

        @Override
        public void release(UUID permitId) {
        }
    }

    static final class FakeModel implements TextEmbeddingModel {
        int calls;
        Request lastRequest;

        @Override
        public Result embed(Request request) {
            calls++;
            lastRequest = request;
            float[] vector = new float[request.dimensions()];
            vector[0] = 1;
            return new Result("request", 1L, 1L, List.of(new Item(0, vector)));
        }
    }

    static final class FakeRepository implements ModelCallRepository {
        private final Instant now;

        FakeRepository(Instant now) {
            this.now = now;
        }

        @Override
        public void prepare(ModelCall call) {
        }

        @Override
        public void finish(UUID callId, ModelUsagePort.Outcome outcome, Instant finishedAt, Long latencyMs,
                Integer dimensions, Long tokensIn, Long tokensOut, Long totalTokens, String providerRequestId,
                String errorCode) {
        }

        @Override
        public void notSent(UUID callId, Long latencyMs, String errorCode) {
        }

        @Override
        public List<ModelCall> find(ModelUsagePort.Filter filter, int offset, int limit) {
            return List.of();
        }

        @Override
        public ModelUsagePort.UsageTotals totals(ModelUsagePort.Filter filter) {
            return new ModelUsagePort.UsageTotals(0, 0, 0, 0, 0, 0, 0, 0, 0, 0);
        }

        @Override
        public List<ModelUsagePort.ModelTotals> byModel(ModelUsagePort.Filter filter) {
            return List.of();
        }

        @Override
        public List<ModelUsagePort.DailyBucket> daily(ModelUsagePort.Filter filter) {
            return List.of();
        }

        @Override
        public long count(ModelUsagePort.Filter filter) {
            return 0;
        }

        @Override
        public Optional<ModelCall> lastSentCall(String requestKey) {
            return Optional.empty();
        }

        @Override
        public Instant asOf() {
            return now;
        }
    }
}
