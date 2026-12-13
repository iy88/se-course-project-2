package io.github.iy88.project2.search.query;

import io.github.iy88.project2.contracts.course.CoursePorts;
import io.github.iy88.project2.contracts.course.MaterialPorts;
import io.github.iy88.project2.contracts.course.ModelUsagePort;
import io.github.iy88.project2.search.SearchProjection;
import io.github.iy88.project2.search.embedding.EmbeddingService;
import io.github.iy88.project2.search.embedding.EmbeddingUnavailable;
import io.github.iy88.project2.search.index.ActiveScopeReader;
import io.github.iy88.project2.search.index.GenerationReader;
import io.github.iy88.project2.search.index.IndexGeneration;
import io.github.iy88.project2.search.query.SearchDtos.CourseCategory;
import io.github.iy88.project2.search.query.SearchDtos.CourseSearchResult;
import io.github.iy88.project2.search.query.SearchDtos.Match;
import io.github.iy88.project2.search.query.SearchDtos.PublicCourse;
import io.github.iy88.project2.search.query.SearchDtos.PublicPage;
import io.github.iy88.project2.search.query.SearchDtos.PublicSearchPage;
import io.github.iy88.project2.search.query.SearchDtos.SessionPage;
import io.github.iy88.project2.llm.TextEmbeddingModel;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Optional;
import java.util.Set;
import java.util.UUID;
import java.util.function.LongSupplier;

/**
 * Keyword search over the course projection. The first request of a scope builds one bounded
 * ranking snapshot for the whole search scope; later pages read that snapshot and only recheck the
 * courses of the requested page. The snapshot records the index generation and revision it was
 * built from, so an index update makes the scope a cache miss instead of serving a ranking over the
 * previous index. Expired or evicted snapshots, and snapshots from an older index version, are
 * rebuilt transparently. A page whose recheck drops a course invalidates exactly the snapshot it
 * read and searches again, so callers never have to retry by hand. The directory path for an empty
 * keyword keeps its own pagination.
 */
public final class CourseSearchService {
    private static final int SEARCH_ATTEMPTS = 2;
    private static final int SNAPSHOT_LIMIT = 100;
    private final CoursePorts courses;
    private final EmbeddingService embeddings;
    private final SearchProjection projection;
    private final CourseEligibility eligibility;
    private final CourseRecall recall;
    private final GenerationReader generations;
    private final SearchSnapshotStore snapshots;
    private final LongSupplier indexRevisions;

    public CourseSearchService(CoursePorts courses, MaterialPorts materials, EmbeddingService embeddings,
            SearchProjection projection, ActiveScopeReader scopes, GenerationReader generations,
            SearchSnapshotStore snapshots, LongSupplier indexRevisions) {
        this.courses = courses;
        this.embeddings = embeddings;
        this.projection = projection;
        this.eligibility = new CourseEligibility(courses, materials);
        this.recall = new CourseRecall(courses, materials, scopes, eligibility);
        this.generations = generations;
        this.snapshots = snapshots;
        this.indexRevisions = Objects.requireNonNull(indexRevisions, "indexRevisions");
    }

    /** Empty-keyword public directory: cursor pagination, never a snapshot. */
    public PublicPage publicBrowse(UUID categoryId, List<UUID> tagIds, String cursor, int limit) {
        List<UUID> tags = SearchFingerprint.normalizeTags(tagIds);
        if (courses == null) {
            throw new SearchExceptions.SearchUnavailable();
        }
        CoursePorts.BrowsePage page;
        try {
            page = courses.browse(new CoursePorts.BrowseFilter(categoryId, tags, cursor, limit));
        } catch (RuntimeException failure) {
            throw new SearchExceptions.DiscoveryUnavailable(failure);
        }
        Map<UUID, String> names = eligibility.categoryNames(page.items());
        List<PublicCourse> items = page.items().stream().map(course -> new PublicCourse(course.active().courseId(),
                course.name(), course.intro(), CourseRecall.category(course.active().categoryId(), names),
                course.active().tagIds(), course.cover(), null)).toList();
        return new PublicPage(items, page.nextCursor());
    }

    /**
     * Keyword search for anonymous callers. The first request of a scope builds or reuses the
     * snapshot and every page rechecks only its own courses. An expired, evicted or older-index
     * snapshot is transparently rebuilt and published under the same scope.
     */
    public PublicSearchPage publicSearch(UUID categoryId, List<UUID> tagIds, String keyword, int page, int size) {
        return publicSearch(categoryId, tagIds, keyword, page, size, null);
    }

    /**
     * Keyword search for anonymous callers. The first request of a scope builds or reuses the
     * snapshot and every page rechecks only its own courses. An expired, evicted or older-index
     * snapshot is transparently rebuilt and published under the same scope. A caller that carries
     * the index version of its previous page is moved to page one when the index moved.
     */
    public PublicSearchPage publicSearch(UUID categoryId, List<UUID> tagIds, String keyword, int page, int size,
            String requestedIndexVersion) {
        SearchRequest query = request(categoryId, tagIds, keyword, false, page, size);
        PageData data = page(query, requestedIndexVersion, page, size);
        List<PublicCourse> items = data.window().slice(data.resolved().snapshot().items()).stream()
                .map(CourseSearchService::publicCourse).toList();
        return new PublicSearchPage(items, data.window().page(), size, data.total(), data.window().hasNext(),
                indexVersion(data.resolved().snapshot()));
    }

    /** Empty-keyword logged-in directory: page/size pagination, never a snapshot. */
    public SessionPage sessionBrowse(UUID categoryId, List<UUID> tagIds, int page, int size) {
        List<UUID> tags = SearchFingerprint.normalizeTags(tagIds);
        long offset = offset(page, size);
        List<CoursePorts.BrowseCourse> all = eligibility.browseAll(categoryId, tags);
        Map<UUID, String> categories = eligibility.categoryNames(all);
        List<CourseSearchResult> items = new ArrayList<>();
        long end = Math.min(all.size(), offset + size);
        for (long index = offset; index < end; index++) {
            CoursePorts.BrowseCourse course = all.get((int) index);
            items.add(sessionCourse(course, CourseRecall.category(course.active().categoryId(), categories), null));
        }
        return new SessionPage(items, page, size, all.size(), offset + size < all.size(), null);
    }

    /** Keyword search for signed-in callers; the audience is part of the snapshot scope. */
    public SessionPage sessionSearch(UUID categoryId, List<UUID> tagIds, String keyword, int page, int size) {
        return sessionSearch(categoryId, tagIds, keyword, page, size, null);
    }

    /** Keyword search for signed-in callers; the audience is part of the snapshot scope. */
    public SessionPage sessionSearch(UUID categoryId, List<UUID> tagIds, String keyword, int page, int size,
            String requestedIndexVersion) {
        SearchRequest query = request(categoryId, tagIds, keyword, true, page, size);
        PageData data = page(query, requestedIndexVersion, page, size);
        List<CourseSearchResult> items = data.window().slice(data.resolved().snapshot().items()).stream()
                .map(candidate -> sessionCourse(candidate, candidate.category(),
                        match(candidate.evidence(), candidate.authenticated()))).toList();
        return new SessionPage(items, data.window().page(), size, data.total(), data.window().hasNext(),
                indexVersion(data.resolved().snapshot()));
    }

    private static SearchRequest request(UUID categoryId, List<UUID> tagIds, String keyword,
            boolean authenticated, int page, int size) {
        validatePage(page, size);
        return new SearchRequest(categoryId, SearchFingerprint.normalizeTags(tagIds), requireKeyword(keyword),
                authenticated);
    }

    /**
     * Resolves and checks one requested page. The index version is read before and after both a build
     * and a page recheck; one change is retried once with a fresh snapshot, while a scope that keeps
     * moving fails closed instead of returning a page from a different index version. A page that no
     * longer matches at the same version invalidates exactly the snapshot it was read from and is
     * rebuilt once.
     */
    private PageData page(SearchRequest query, String requestedIndexVersion, int page, int size) {
        Resolved resolved = resolve(query);
        for (int attempt = 0; attempt < SEARCH_ATTEMPTS; attempt++) {
            PageAttempt outcome = attemptPage(query, requestedIndexVersion, resolved, page, size,
                    attempt + 1 < SEARCH_ATTEMPTS);
            if (outcome.data() != null) {
                return outcome.data();
            }
            if (!outcome.retryable()) {
                break;
            }
            resolved = outcome.resolved();
        }
        throw new SearchExceptions.SearchUnavailable();
    }

    /** Runs one page attempt against the resolved scope. */
    private PageAttempt attemptPage(SearchRequest query, String requestedIndexVersion, Resolved resolved,
            int page, int size, boolean canRetry) {
        Version before = version();
        if (!resolved.matches(before)) {
            // The version moved since resolve. The retry resolves the scope from its current
            // publication instead of requiring the resolved record to still be current.
            return retry(query, canRetry);
        }
        int effectivePage = requestedVersionMatches(requestedIndexVersion, before) ? page : 1;
        SnapshotWindow window;
        try {
            window = SnapshotWindow.of(effectivePage, size, resolved.snapshot().items().size());
        } catch (SearchExceptions.InvalidSearchRequest outside) {
            // A page jump is only invalid once the version that produced the ranking is stable. If
            // the index moved, retry against the latest version before deciding the page is out of
            // range, so an old version can still restart at page one.
            if (!sameVersion(before, version())) {
                return retry(query, canRetry);
            }
            throw outside;
        }
        if (!resolved.verified() && !verifyPage(resolved.snapshot(), window, query)) {
            return failedRecheck(query, resolved, before, canRetry);
        }
        Version after = version();
        if (sameVersion(before, after) && resolved.matches(after)) {
            return PageAttempt.success(new PageData(resolved, window));
        }
        return retry(query, canRetry);
    }

    /**
     * Handles a page recheck that dropped a course. A moved index version is retried against the
     * current index; a same-version source takedown or material change invalidates exactly the
     * snapshot it was read from and rebuilds once.
     */
    private PageAttempt failedRecheck(SearchRequest query, Resolved resolved, Version before,
            boolean canRetry) {
        if (!sameVersion(before, version())) {
            return retry(query, canRetry);
        }
        snapshots.invalidate(resolved.fingerprint(), resolved.snapshot());
        return retry(query, canRetry);
    }

    private PageAttempt retry(SearchRequest query, boolean canRetry) {
        return canRetry ? PageAttempt.retry(resolve(query)) : PageAttempt.stop();
    }

    /**
     * Finds the current snapshot of a scope. The published record is reused only while it still
     * matches the current index version; every other case is a normal cache miss that rebuilds.
     */
    private Resolved resolve(SearchRequest query) {
        String fingerprint = SearchFingerprint.of(query.categoryId(), query.tags(), query.keyword(),
                query.authenticated());
        Version version = version();
        Optional<SearchSnapshotStore.Snapshot> current = snapshots.find(fingerprint);
        if (current.isPresent() && matches(current.get(), version)) {
            return new Resolved(current.get(), fingerprint, false);
        }
        return resolved(build(query, fingerprint));
    }

    private Built build(SearchRequest query, String fingerprint) {
        if (courses == null || embeddings == null || projection == null) {
            throw new SearchExceptions.SearchUnavailable();
        }
        IndexGeneration generation = activeGeneration();
        EmbeddingService.Result embedded = embed(generation, query.keyword());
        for (int attempt = 1; attempt <= SEARCH_ATTEMPTS; attempt++) {
            Version current = version();
            if (!current.generation().generation().equals(generation.generation())) {
                // Vectors and scopes of the previous generation are not comparable.
                generation = current.generation();
                embedded = embed(generation, query.keyword());
            }
            CourseRecall.Query recallQuery = new CourseRecall.Query(query.categoryId(), query.tags(),
                    query.keyword(), query.authenticated());
            CourseRecall.Recall recalled = recall.recall(projection, generation, embedded.vectors().getFirst(),
                    recallQuery);
            Verified verified = verify(recalled.items(), query);
            if (recalled.incomplete() || verified.dropped() > 0) {
                continue;
            }
            Version checked = version();
            if (!sameVersion(checked, current)) {
                continue;
            }
            Built built = publish(fingerprint, checked, verified.items());
            Version after = version();
            if (sameVersion(after, checked) && built.snapshot().revision() == checked.revision()
                    && built.snapshot().generation().equals(checked.generation().generation())) {
                return built;
            }
        }
        throw new SearchExceptions.SearchUnavailable();
    }

    private Built publish(String fingerprint, Version version, List<SearchCandidate> verified) {
        List<SearchCandidate> items = verified.stream().limit(SNAPSHOT_LIMIT).map(CourseSearchService::compact)
                .toList();
        SearchSnapshotStore.Snapshot candidate = new SearchSnapshotStore.Snapshot(items, version.revision(),
                version.generation().generation());
        SearchSnapshotStore.Snapshot published = snapshots.publish(fingerprint, candidate);
        return new Built(published, fingerprint, candidate.equals(published));
    }

    private EmbeddingService.Result embed(IndexGeneration generation, String keyword) {
        try {
            return embeddings.forActiveGeneration(generation).embed(UUID.randomUUID(), UUID.randomUUID(), null,
                    ModelUsagePort.Purpose.SEARCH_QUERY, TextEmbeddingModel.TextType.QUERY, List.of(keyword));
        } catch (EmbeddingUnavailable | IllegalArgumentException unavailable) {
            throw new SearchExceptions.SearchUnavailable(unavailable);
        }
    }

    private boolean verifyPage(SearchSnapshotStore.Snapshot snapshot, SnapshotWindow window,
            SearchRequest query) {
        List<SearchCandidate> page = window.slice(snapshot.items());
        if (page.isEmpty()) {
            return true;
        }
        return verify(page, query).dropped() == 0;
    }

    /**
     * Rechecks one batch of courses, their evidence and the filters against the current projection. A
     * dependency failure is not an invalidation: it becomes search unavailable instead of a partial page.
     */
    private Verified verify(List<SearchCandidate> candidates, SearchRequest query) {
        List<UUID> courseIds = candidates.stream().map(candidate -> candidate.course().active().courseId()).toList();
        List<UUID> materialIds = candidates.stream().map(SearchCandidate::evidence)
                .filter(Objects::nonNull).map(PathCandidate::materialId).filter(Objects::nonNull).distinct()
                .toList();
        CoursePorts.ActiveProjection current = activeProjection(courseIds, materialIds);
        Map<UUID, CoursePorts.ActiveCourse> active = new HashMap<>();
        for (CoursePorts.ActiveCourse course : current.courses()) {
            active.put(course.courseId(), course);
        }
        Set<MaterialBinding> bindings = bindings(current);
        var currentVersions = eligibility.currentMaterials(materialIds);
        List<SearchCandidate> verified = new ArrayList<>();
        int dropped = 0;
        for (SearchCandidate candidate : candidates) {
            if (isCurrent(candidate, active.get(candidate.course().active().courseId()), query.categoryId(),
                    query.tags(), bindings, currentVersions, query.authenticated())) {
                verified.add(new SearchCandidate(candidate.course(), candidate.category(), candidate.evidence(),
                        query.authenticated()));
            } else {
                dropped++;
            }
        }
        return new Verified(verified, dropped);
    }

    private CoursePorts.ActiveProjection activeProjection(List<UUID> courseIds, List<UUID> materialIds) {
        try {
            return courses.activeProjection(courseIds, materialIds);
        } catch (RuntimeException failure) {
            throw new SearchExceptions.SearchUnavailable(failure);
        }
    }

    private static Set<MaterialBinding> bindings(CoursePorts.ActiveProjection current) {
        Set<MaterialBinding> bindings = new HashSet<>();
        for (CoursePorts.Binding binding : current.sectionBindings()) {
            bindings.add(new MaterialBinding(binding.section().courseId(), binding.section().contentId(),
                    binding.section().sectionId(), binding.materialId()));
        }
        return bindings;
    }

    private static boolean isCurrent(SearchCandidate candidate, CoursePorts.ActiveCourse actual, UUID categoryId,
            List<UUID> tags, Set<MaterialBinding> bindings,
            Map<UUID, MaterialPorts.ActiveMaterial> currentVersions, boolean authenticated) {
        if (actual == null) {
            return false;
        }
        CoursePorts.ActiveCourse stored = candidate.course().active();
        return actual.contentId().equals(stored.contentId())
                && actual.publicationEpoch() == stored.publicationEpoch()
                && CourseEligibility.matches(actual, categoryId, tags)
                && verifyEvidence(candidate, bindings, currentVersions, authenticated);
    }

    private static boolean verifyEvidence(SearchCandidate candidate, Set<MaterialBinding> bindings,
            Map<UUID, MaterialPorts.ActiveMaterial> currentVersions, boolean authenticated) {
        PathCandidate evidence = candidate.evidence();
        if (evidence == null) {
            return true;
        }
        if ("MATERIAL".equals(evidence.documentKind())) {
            return materialEvidence(candidate, evidence, bindings, currentVersions, authenticated);
        }
        return sectionEvidence(candidate, evidence);
    }

    private static boolean materialEvidence(SearchCandidate candidate, PathCandidate evidence,
            Set<MaterialBinding> bindings, Map<UUID, MaterialPorts.ActiveMaterial> currentVersions,
            boolean authenticated) {
        if (!authenticated || evidence.materialId() == null) {
            return false;
        }
        var current = currentVersions.get(evidence.materialId());
        return current != null && current.materialVersionId().equals(evidence.materialVersionId())
                && current.publicationEpoch() == evidence.materialEpoch()
                && evidence.sectionId() != null
                && bindings.contains(new MaterialBinding(candidate.course().active().courseId(),
                        candidate.course().active().contentId(), evidence.sectionId(), evidence.materialId()));
    }

    private static boolean sectionEvidence(SearchCandidate candidate, PathCandidate evidence) {
        if (evidence.sectionId() == null) {
            return true;
        }
        return evidence.contentId() != null
                && evidence.contentId().equals(candidate.course().active().contentId());
    }

    /** Keeps only the card data and the trimmed evidence ids and versions needed by a later page. */
    private static SearchCandidate compact(SearchCandidate candidate) {
        PathCandidate evidence = candidate.evidence();
        if (evidence == null) {
            return candidate;
        }
        PathCandidate trimmed = new PathCandidate(evidence.courseId(), evidence.contentId(), evidence.sectionId(),
                evidence.materialId(), evidence.materialVersionId(), evidence.materialEpoch(),
                evidence.documentKind(), null, excerpt(evidence.body()), null, 0);
        return new SearchCandidate(candidate.course(), candidate.category(), trimmed, candidate.authenticated());
    }

    private static Match match(PathCandidate evidence, boolean authenticated) {
        if (evidence == null) {
            return null;
        }
        return new Match(matchKind(evidence.documentKind()), excerpt(evidence.body()),
                authenticated && !"COURSE_METADATA".equals(evidence.documentKind()) ? evidence.sectionId() : null,
                authenticated && "MATERIAL".equals(evidence.documentKind()) ? evidence.materialId() : null);
    }

    private static PublicCourse publicCourse(SearchCandidate candidate) {
        return new PublicCourse(candidate.course().active().courseId(), candidate.course().name(),
                candidate.course().intro(), candidate.category(), candidate.course().active().tagIds(),
                candidate.course().cover(), match(candidate.evidence(), candidate.authenticated()));
    }

    private static CourseSearchResult sessionCourse(SearchCandidate candidate, CourseCategory category,
            Match match) {
        return new CourseSearchResult(candidate.course().active().courseId(), candidate.course().name(),
                candidate.course().intro(), category, candidate.course().active().tagIds(),
                candidate.course().cover(), match);
    }

    private static CourseSearchResult sessionCourse(CoursePorts.BrowseCourse course, CourseCategory category,
            Match match) {
        return new CourseSearchResult(course.active().courseId(), course.name(), course.intro(), category,
                course.active().tagIds(), course.cover(), match);
    }

    private static String matchKind(String documentKind) {
        return switch (documentKind) {
            case "COURSE_METADATA" -> "COURSE_METADATA";
            case "COURSE_OUTLINE" -> "OUTLINE_TITLE";
            case "SECTION_BODY" -> "SECTION_CONTENT";
            case "MATERIAL" -> "MATERIAL";
            default -> throw new IllegalArgumentException("Unknown projection kind");
        };
    }

    private static String excerpt(String text) {
        if (text == null) {
            return "";
        }
        String plain = text.replaceAll("\\s+", " ").trim();
        int[] points = plain.codePoints().toArray();
        if (points.length <= 100) {
            return points.length == 0 ? "" : new String(points, 0, points.length);
        }
        return new String(points, 0, 100) + "…";
    }

    private static String requireKeyword(String keyword) {
        String normalized = SearchFingerprint.normalizeKeyword(keyword);
        if (normalized.isEmpty()) {
            throw new SearchExceptions.InvalidSearchRequest("Keyword search requires a keyword.");
        }
        return normalized;
    }

    private static void validatePage(int page, int size) {
        if (page < 1 || size < 1) {
            throw new SearchExceptions.InvalidSearchRequest("Invalid search page or size.");
        }
    }

    private static long offset(int page, int size) {
        validatePage(page, size);
        return (page - 1L) * size;
    }

    private IndexGeneration activeGeneration() {
        return generations.active().orElseThrow(SearchExceptions.SearchUnavailable::new);
    }

    /** Current generation and revision of the searchable index, read as one version pair. */
    private Version version() {
        IndexGeneration generation = activeGeneration();
        long revision;
        try {
            revision = indexRevisions.getAsLong();
        } catch (RuntimeException failure) {
            throw new SearchExceptions.SearchUnavailable(failure);
        }
        return new Version(generation, revision);
    }

    private static boolean matches(SearchSnapshotStore.Snapshot snapshot, Version version) {
        return snapshot.revision() == version.revision()
                && snapshot.generation().equals(version.generation().generation());
    }

    private static boolean requestedVersionMatches(String requestedIndexVersion, Version version) {
        return requestedIndexVersion == null || requestedIndexVersion.equals(indexVersion(version));
    }

    private static String indexVersion(SearchSnapshotStore.Snapshot snapshot) {
        return indexVersion(snapshot.generation(), snapshot.revision());
    }

    private static String indexVersion(Version version) {
        return indexVersion(version.generation().generation(), version.revision());
    }

    private static String indexVersion(String generation, long revision) {
        return generation + ":" + revision;
    }

    private static boolean sameVersion(Version left, Version right) {
        return left.revision() == right.revision()
                && left.generation().generation().equals(right.generation().generation());
    }

    private static Resolved resolved(Built built) {
        return new Resolved(built.snapshot(), built.fingerprint(), built.own());
    }

    private record SearchRequest(UUID categoryId, List<UUID> tags, String keyword, boolean authenticated) { }

    private record Version(IndexGeneration generation, long revision) { }

    private record Resolved(SearchSnapshotStore.Snapshot snapshot, String fingerprint, boolean verified) {
        private boolean matches(Version version) {
            return CourseSearchService.matches(snapshot, version);
        }
    }

    private record PageData(Resolved resolved, SnapshotWindow window) {
        private long total() {
            return resolved.snapshot().items().size();
        }
    }

    /** One page attempt's outcome: the checked page, the next resolved scope, or a terminal stop. */
    private record PageAttempt(PageData data, Resolved resolved) {
        private static PageAttempt success(PageData data) {
            return new PageAttempt(data, null);
        }

        private static PageAttempt retry(Resolved resolved) {
            return new PageAttempt(null, resolved);
        }

        private static PageAttempt stop() {
            return new PageAttempt(null, null);
        }

        private boolean retryable() {
            return resolved != null;
        }
    }

    private record Built(SearchSnapshotStore.Snapshot snapshot, String fingerprint, boolean own) { }

    private record Verified(List<SearchCandidate> items, int dropped) { }

    private record MaterialBinding(UUID courseId, UUID contentId, UUID sectionId, UUID materialId) { }
}
