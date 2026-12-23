package io.github.iy88.project2.search.query;

import io.github.iy88.project2.contracts.course.CourseDirectoryRequestException;
import io.github.iy88.project2.contracts.course.CoursePorts;
import io.github.iy88.project2.contracts.course.MaterialPorts;
import io.github.iy88.project2.contracts.course.ModelBudgetPort;
import io.github.iy88.project2.contracts.course.ModelUsagePort;
import io.github.iy88.project2.search.SearchProjection;
import io.github.iy88.project2.search.embedding.EmbeddingService;
import io.github.iy88.project2.search.embedding.EmbeddingUnavailable;
import io.github.iy88.project2.search.embedding.ModelBudgetDeniedException;
import io.github.iy88.project2.search.index.ActiveScopeReader;
import io.github.iy88.project2.search.index.GenerationReader;
import io.github.iy88.project2.search.index.IndexGeneration;
import io.github.iy88.project2.search.query.SearchDtos.CourseCategory;
import io.github.iy88.project2.search.query.SearchDtos.CourseSearchResult;
import io.github.iy88.project2.search.query.SearchDtos.Match;
import io.github.iy88.project2.search.query.SearchDtos.PageResetReason;
import io.github.iy88.project2.search.query.SearchDtos.PublicCourse;
import io.github.iy88.project2.search.query.SearchDtos.PublicPage;
import io.github.iy88.project2.search.query.SearchDtos.PublicSearchPage;
import io.github.iy88.project2.search.query.SearchDtos.SessionPage;
import io.github.iy88.project2.search.query.SearchSnapshotStore.BuildLease;
import io.github.iy88.project2.search.query.SearchSnapshotStore.Snapshot;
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
import java.util.concurrent.ExecutionException;
import java.util.concurrent.FutureTask;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.TimeoutException;
import java.util.function.LongSupplier;

/** Builds a verified keyword ranking per audience and query. Directory browsing is independent. */
public final class CourseSearchService {
    private static final int SEARCH_ATTEMPTS = 2;
    private static final long SEARCH_RECALL_ALLOWANCE_MILLIS = 10_000L;
    private static final long MAX_SEARCH_MILLIS = 24_000L;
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
        this.courses = Objects.requireNonNull(courses, "courses");
        this.embeddings = Objects.requireNonNull(embeddings, "embeddings");
        this.projection = Objects.requireNonNull(projection, "projection");
        this.eligibility = new CourseEligibility(courses, materials);
        this.recall = new CourseRecall(courses, materials, scopes, eligibility);
        this.generations = generations;
        this.snapshots = snapshots;
        this.indexRevisions = Objects.requireNonNull(indexRevisions, "indexRevisions");
    }

    /** Empty-keyword public directory: cursor pagination, never a snapshot. */
    public PublicPage publicBrowse(UUID categoryId, List<UUID> tagIds, String cursor, int limit) {
        List<UUID> tags = SearchFingerprint.normalizeTags(tagIds);
        CoursePorts.BrowsePage page;
        try {
            page = courses.browse(new CoursePorts.BrowseFilter(categoryId, tags, cursor, limit));
        } catch (CourseDirectoryRequestException invalid) {
            throw new SearchExceptions.InvalidSearchRequest(invalid.getMessage());
        } catch (RuntimeException failure) {
            throw new SearchExceptions.DiscoveryUnavailable(failure);
        }
        Map<UUID, String> names = eligibility.categoryNames(page.items());
        List<PublicCourse> items = page.items().stream().map(course -> new PublicCourse(course.active().courseId(),
                course.name(), course.intro(), CourseRecall.category(course.active().categoryId(), names),
                course.active().tagIds(), course.cover(), null)).toList();
        return new PublicPage(items, page.nextCursor());
    }

    public PublicSearchPage publicSearch(UUID categoryId, List<UUID> tagIds, String keyword, int page, int size) {
        return publicSearch(categoryId, tagIds, keyword, page, size, null);
    }

    public PublicSearchPage publicSearch(UUID categoryId, List<UUID> tagIds, String keyword, int page, int size,
            String requestedIndexVersion) {
        SearchRequest query = request(categoryId, tagIds, keyword, false, page, size);
        PageData data = page(query, requestedIndexVersion, page, size, ModelBudgetPort.Actor.anonymous());
        List<PublicCourse> items = data.window().slice(data.snapshot().items()).stream()
                .map(CourseSearchService::publicCourse).toList();
        return new PublicSearchPage(items, data.window().page(), size, data.window().total(), data.window().hasNext(),
                indexVersion(data.snapshot()), data.resetReason());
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
        return new SessionPage(items, page, size, all.size(), offset + size < all.size(), null, null);
    }

    /** Keyword search for signed-in callers; the audience is part of the snapshot scope. */
    public SessionPage sessionSearch(UUID categoryId, List<UUID> tagIds, String keyword, int page, int size) {
        return sessionSearch(categoryId, tagIds, keyword, page, size, null);
    }

    /** Keyword search for signed-in callers; the audience is part of the snapshot scope. */
    public SessionPage sessionSearch(UUID categoryId, List<UUID> tagIds, String keyword, int page, int size,
            String requestedIndexVersion) {
        return sessionSearch(categoryId, tagIds, keyword, page, size, requestedIndexVersion,
                SearchActorContext.currentOrDefault());
    }

    public SessionPage sessionSearch(UUID categoryId, List<UUID> tagIds, String keyword, int page, int size,
            String requestedIndexVersion, ModelBudgetPort.Actor actor) {
        SearchRequest query = request(categoryId, tagIds, keyword, true, page, size);
        PageData data = page(query, requestedIndexVersion, page, size, actor);
        List<CourseSearchResult> items = data.window().slice(data.snapshot().items()).stream()
                .map(candidate -> sessionCourse(candidate, candidate.category(),
                        match(candidate.evidence(), candidate.authenticated()))).toList();
        return new SessionPage(items, data.window().page(), size, data.window().total(), data.window().hasNext(),
                indexVersion(data.snapshot()), data.resetReason());
    }

    private static SearchRequest request(UUID categoryId, List<UUID> tagIds, String keyword,
            boolean authenticated, int page, int size) {
        validatePage(page, size);
        return new SearchRequest(categoryId, SearchFingerprint.normalizeTags(tagIds), requireKeyword(keyword),
                authenticated);
    }

    private PageData page(SearchRequest query, String requestedIndexVersion, int page, int size,
            ModelBudgetPort.Actor actor) {
        long timeoutMillis = Math.min(MAX_SEARCH_MILLIS,
                (long) SEARCH_ATTEMPTS * embeddings.settings().callTimeoutMillis() + SEARCH_RECALL_ALLOWANCE_MILLIS);
        long searchDeadline = System.nanoTime() + TimeUnit.MILLISECONDS.toNanos(timeoutMillis);
        var ranking = new FutureTask<>(() -> pageBeforeDeadline(query, requestedIndexVersion, page, size, actor,
                searchDeadline));
        Thread.startVirtualThread(ranking);
        try {
            return ranking.get(searchDeadline - System.nanoTime(), TimeUnit.NANOSECONDS);
        } catch (TimeoutException timedOut) {
            throw new SearchExceptions.RankingBuildTimeout();
        } catch (InterruptedException interrupted) {
            Thread.currentThread().interrupt();
            throw new SearchExceptions.SearchUnavailable(interrupted);
        } catch (ExecutionException failed) {
            if (failed.getCause() instanceof RuntimeException failure) {
                throw failure;
            }
            if (failed.getCause() instanceof Error error) {
                throw error;
            }
            throw new SearchExceptions.SearchUnavailable(failed.getCause());
        } finally {
            ranking.cancel(true);
        }
    }

    private PageData pageBeforeDeadline(SearchRequest query, String requestedIndexVersion, int page, int size,
            ModelBudgetPort.Actor actor, long searchDeadline) {
        String fingerprint = SearchFingerprint.of(query.categoryId(), query.tags(), query.keyword(),
                query.authenticated());
        for (int attempt = 0; attempt < SEARCH_ATTEMPTS; attempt++) {
            requireSearchTime(searchDeadline);
            Version current = version();
            Snapshot snapshot = snapshots.findAndRefresh(fingerprint, current.revision(),
                    current.generation().generation()).orElse(null);
            if (snapshot == null) {
                snapshot = coalescedBuild(query, fingerprint, current, actor, searchDeadline);
                if (snapshot == null) {
                    continue;
                }
            }
            // Detect a concurrent publication before applying page bounds, even on a warm hit.
            if (matches(snapshot, version())) {
                PageResetReason reason = resetReason(requestedIndexVersion, snapshot);
                SnapshotWindow window = SnapshotWindow.of(reason == null ? page : 1, size, snapshot.items().size());
                return new PageData(snapshot, window, reason);
            }
        }
        throw new SearchExceptions.SearchUnavailable();
    }

    /**
     * Serializes builds for the same fingerprint through the snapshot store. A follower waits for the
     * owner's publication and never falls back to its own build on timeout.
     */
    private Snapshot coalescedBuild(SearchRequest query, String fingerprint, Version current,
            ModelBudgetPort.Actor actor, long searchDeadline) {
        for (int attempt = 0; attempt < SEARCH_ATTEMPTS; attempt++) {
            requireSearchTime(searchDeadline);
            Optional<BuildLease> lease = snapshots.tryAcquireBuild(fingerprint, current.revision(),
                    current.generation().generation());
            if (lease.isPresent()) {
                return buildWithLease(query, fingerprint, current, actor, searchDeadline, lease.get());
            }
            Optional<Snapshot> published = snapshots.awaitBuild(fingerprint, current.revision(),
                    current.generation().generation(), searchDeadline);
            if (published.isPresent()) {
                return published.get();
            }
            if (!sameVersion(version(), current)) {
                return null;
            }
        }
        throw new SearchExceptions.SearchUnavailable();
    }

    private Snapshot buildWithLease(SearchRequest query, String fingerprint, Version current,
            ModelBudgetPort.Actor actor, long searchDeadline, BuildLease lease) {
        try {
            // Publication can win just before this request acquires the lease.
            Optional<Snapshot> published = snapshots.findAndRefresh(fingerprint, current.revision(),
                    current.generation().generation());
            return published.isPresent() ? published.get() : build(query, fingerprint, current, actor, searchDeadline);
        } catch (SearchExceptions.SearchUnavailable failure) {
            if (!knownPreSendFailure(failure)) {
                try {
                    snapshots.failBuild(lease);
                } catch (RuntimeException ignored) {
                    // Preserve the original failure; the Redis lease owns its expiry.
                }
            }
            throw failure;
        } finally {
            releaseBuild(lease);
        }
    }

    private static boolean knownPreSendFailure(SearchExceptions.SearchUnavailable failure) {
        return failure.getCause() instanceof EmbeddingUnavailable unavailable
                && (unavailable.code().startsWith("EMBEDDING_ADMISSION_")
                        || "EMBEDDING_SEND_WINDOW_EXPIRED".equals(unavailable.code())
                        || "EMBEDDING_TRANSPORT_REJECTED".equals(unavailable.code()));
    }

    private static void requireSearchTime(long deadline) {
        if (deadline - System.nanoTime() <= 0) {
            throw new SearchExceptions.RankingBuildTimeout();
        }
    }

    private void releaseBuild(BuildLease lease) {
        try {
            snapshots.releaseBuild(lease);
        } catch (RuntimeException ignored) {
            // The lease expires by TTL; a release failure must not mask the build result or failure.
        }
    }

    private static PageResetReason resetReason(String requestedIndexVersion, Snapshot snapshot) {
        if (requestedIndexVersion == null || requestedIndexVersion.isBlank()) {
            return PageResetReason.MISSING_INDEX_VERSION;
        }
        return requestedIndexVersion.equals(indexVersion(snapshot)) ? null : PageResetReason.INDEX_VERSION_CHANGED;
    }

    private Snapshot build(SearchRequest query, String fingerprint, Version initial,
            ModelBudgetPort.Actor actor, long searchDeadline) {
        IndexGeneration generation = initial.generation();
        EmbeddingService.Result embedded = embed(generation, query.keyword(), actor);
        for (int attempt = 1; attempt <= SEARCH_ATTEMPTS; attempt++) {
            requireSearchTime(searchDeadline);
            Version current = version();
            if (!current.generation().generation().equals(generation.generation())) {
                // Vectors and scopes of the previous generation are not comparable.
                generation = current.generation();
                embedded = embed(generation, query.keyword(), actor);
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
            requireSearchTime(searchDeadline);
            return publish(fingerprint, checked, verified.items());
        }
        throw new SearchExceptions.SearchUnavailable();
    }

    private Snapshot publish(String fingerprint, Version version, List<SearchCandidate> verified) {
        List<SearchCandidate> items = verified.stream().limit(SearchSnapshotStore.MAX_ITEMS)
                .map(CourseSearchService::compact).toList();
        return snapshots.publish(fingerprint, new Snapshot(items, version.revision(),
                version.generation().generation()));
    }

    private EmbeddingService.Result embed(IndexGeneration generation, String keyword,
            ModelBudgetPort.Actor actor) {
        try {
            return embeddings.forActiveGeneration(generation).embed(UUID.randomUUID(), UUID.randomUUID(), null,
                    ModelUsagePort.Purpose.SEARCH_QUERY, TextEmbeddingModel.TextType.QUERY, List.of(keyword), actor);
        } catch (ModelBudgetDeniedException denied) {
            if (denied.decision() instanceof ModelBudgetPort.Denied rejected
                    && rejected.reason() == ModelBudgetPort.DenialReason.BUDGET_EXCEEDED) {
                throw new SearchExceptions.ModelBudgetExceeded(rejected.retryAt(), rejected.retryAfterSeconds());
            }
            if (denied.decision() instanceof ModelBudgetPort.Denied rejected
                    && rejected.reason() == ModelBudgetPort.DenialReason.BUDGET_CONCURRENCY_LIMITED) {
                throw new SearchExceptions.ModelBudgetConcurrencyLimited();
            }
            throw new SearchExceptions.SearchUnavailable(denied);
        } catch (EmbeddingUnavailable | IllegalArgumentException unavailable) {
            throw new SearchExceptions.SearchUnavailable(unavailable);
        }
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
        // Filtering by material would also discard courses matched only by title or outline.
        CoursePorts.ActiveProjection current = activeProjection(courseIds, List.of());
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

    private Version version() {
        try {
            IndexGeneration generation = generations.active().orElseThrow(SearchExceptions.SearchUnavailable::new);
            return new Version(generation, indexRevisions.getAsLong());
        } catch (RuntimeException failure) {
            throw new SearchExceptions.SearchUnavailable(failure);
        }
    }

    private static boolean matches(Snapshot snapshot, Version version) {
        return snapshot.revision() == version.revision()
                && snapshot.generation().equals(version.generation().generation());
    }

    private static String indexVersion(Snapshot snapshot) {
        return snapshot.generation() + ":" + snapshot.revision();
    }

    private static boolean sameVersion(Version left, Version right) {
        return left.revision() == right.revision()
                && left.generation().generation().equals(right.generation().generation());
    }

    private record SearchRequest(UUID categoryId, List<UUID> tags, String keyword, boolean authenticated) { }

    private record Version(IndexGeneration generation, long revision) { }

    private record PageData(Snapshot snapshot, SnapshotWindow window, PageResetReason resetReason) { }

    private record Verified(List<SearchCandidate> items, int dropped) { }

    private record MaterialBinding(UUID courseId, UUID contentId, UUID sectionId, UUID materialId) { }
}
