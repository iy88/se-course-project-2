package io.github.iy88.project2.search.query;

import io.github.iy88.project2.contracts.course.CoursePorts;
import io.github.iy88.project2.contracts.course.MaterialPorts;
import io.github.iy88.project2.contracts.course.PublicationPort;
import io.github.iy88.project2.search.SearchProjection;
import io.github.iy88.project2.search.domain.ReciprocalRankFusion;
import io.github.iy88.project2.search.index.ActiveScopeReader;
import io.github.iy88.project2.search.index.IndexExecutionStore;
import io.github.iy88.project2.search.index.IndexGeneration;
import io.github.iy88.project2.search.query.SearchDtos.CourseCategory;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.HashMap;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.CompletionException;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.function.BiFunction;
import java.util.function.Function;

/**
 * Recalls courses from the active projection in three paths, each reading a keyword and a vector leg.
 * A leg is read again with a larger step until it ranks enough distinct courses, so a course with many
 * chunks cannot hide the courses behind it. Every online course, and every bound material, must be
 * covered by a verified scope of the active generation; otherwise the recall is incomplete and the
 * caller decides whether to read eligibility again or to fail.
 */
final class CourseRecall {
    /** Stable retrieval window: distinct courses kept from one leg, the same for every page of a query. */
    static final int RECALL_COURSES = 100;
    /** Documents of the first read of a leg and the most it reads before it must prove exhaustion. */
    private static final int RECALL_STEP = 200;
    private static final int RECALL_SCAN_LIMIT = 800;
    /** Default Elasticsearch terms query limit. Larger active scope sets are read in cohorts. */
    static final int MAX_SCOPE_TERMS = 65_536;
    // Cosine similarity is not a calibrated probability; a small relative window removes weak
    // kNN neighbors while preserving a genuinely semantic paraphrase.
    private static final double ANONYMOUS_VECTOR_FLOOR = 0.68;
    private static final double LOGGED_VECTOR_FLOOR = 0.65;
    private static final double VECTOR_RELATIVE_WINDOW = 0.06;
    private static final ExecutorService SEARCH_IO = Executors.newVirtualThreadPerTaskExecutor();
    /** Equal scores keep one order for every read, so a page never depends on how the index lists ties. */
    private static final Comparator<SearchProjection.Hit> HIT_ORDER = Comparator
            .comparingDouble(SearchProjection.Hit::score).reversed()
            .thenComparing(SearchProjection.Hit::documentId);
    private static final Comparator<PathCandidate> TIE = Comparator
            .comparing((PathCandidate candidate) -> candidate.firstPublishedAt(),
                    Comparator.nullsLast(Comparator.reverseOrder()))
            .thenComparing(candidate -> candidate.courseId().toString());
    private final CoursePorts courses;
    private final MaterialPorts materials;
    private final ActiveScopeReader scopes;
    private final CourseEligibility eligibility;

    /** Filters and audience of one keyword search. */
    record Query(UUID categoryId, List<UUID> tags, String keyword, boolean authenticated) { }

    /** Ranked candidates of one attempt; incomplete when an online object lacks a verified scope. */
    record Recall(List<SearchCandidate> items, boolean incomplete) { }

    /** Candidates of one path in path rank order; one course appears once with its best hit. */
    private record PathRecall(List<PathCandidate> candidates, boolean incomplete) {
        private static final PathRecall EMPTY = new PathRecall(List.of(), false);
        private static final PathRecall INCOMPLETE = new PathRecall(List.of(), true);
    }

    /** One bounded read of a leg; exhausted means every scope cohort returned a short page. */
    record LegRead(List<SearchProjection.Hit> hits, boolean exhausted) { }

    CourseRecall(CoursePorts courses, MaterialPorts materials, ActiveScopeReader scopes,
            CourseEligibility eligibility) {
        this.courses = courses;
        this.materials = materials;
        this.scopes = scopes;
        this.eligibility = eligibility;
    }

    Recall recall(SearchProjection index, IndexGeneration generation, float[] vector, Query query) {
        Map<UUID, CoursePorts.BrowseCourse> eligible = eligibility.eligible(query.categoryId(), query.tags());
        if (eligible.isEmpty()) {
            return new Recall(List.of(), false);
        }
        Optional<List<String>> courseScopes = courseScopes(eligible, generation);
        if (courseScopes.isEmpty()) {
            return new Recall(List.of(), true);
        }
        Map<UUID, String> categoryNames = eligibility.categoryNames(new ArrayList<>(eligible.values()));
        boolean authenticated = query.authenticated();
        Set<String> chapterKinds = authenticated
                ? Set.of("COURSE_OUTLINE", "SECTION_BODY") : Set.of("COURSE_OUTLINE");
        // Material eligibility is read inside its own path, so the public paths do not wait for it.
        var material = authenticated ? CompletableFuture.supplyAsync(
                () -> materialPath(index, generation, vector, query, eligible), SEARCH_IO) : null;
        var metadata = CompletableFuture.supplyAsync(() -> path(index, generation, vector, query,
                Set.of("COURSE_METADATA"), courseScopes.get(), eligible), SEARCH_IO);
        var chapter = CompletableFuture.supplyAsync(() -> path(index, generation, vector, query, chapterKinds,
                courseScopes.get(), eligible), SEARCH_IO);
        List<CompletableFuture<PathRecall>> tasks = new ArrayList<>();
        if (material != null) {
            tasks.add(material);
        }
        tasks.add(metadata);
        tasks.add(chapter);
        awaitPaths(tasks);
        List<PathRecall> paths = new ArrayList<>();
        paths.add(metadata.join());
        paths.add(chapter.join());
        if (material != null) {
            paths.add(material.join());
        }
        return new Recall(rank(paths, eligible, categoryNames, authenticated),
                paths.stream().anyMatch(PathRecall::incomplete));
    }

    /** Scope keys of every eligible course, or empty when one of them has no verified scope of this generation. */
    private Optional<List<String>> courseScopes(Map<UUID, CoursePorts.BrowseCourse> eligible,
            IndexGeneration generation) {
        Map<UUID, ActiveScopeReader.ExpectedScope> expected = new LinkedHashMap<>();
        for (CoursePorts.BrowseCourse course : eligible.values()) {
            expected.put(course.active().courseId(),
                    new ActiveScopeReader.ExpectedScope(course.active().contentId(),
                            course.active().publicationEpoch()));
        }
        Map<UUID, IndexExecutionStore.ActiveScope> verified = scopes.verifiedScopes(PublicationPort.Kind.COURSE,
                expected);
        List<String> keys = new ArrayList<>();
        for (var entry : eligible.entrySet()) {
            CoursePorts.ActiveCourse course = entry.getValue().active();
            if (!covers(verified.get(entry.getKey()), course.contentId(), course.publicationEpoch(), generation)) {
                return Optional.empty();
            }
            keys.add(verified.get(entry.getKey()).indexScope());
        }
        return Optional.of(keys);
    }

    private static boolean covers(IndexExecutionStore.ActiveScope scope, UUID candidateId, long epoch,
            IndexGeneration generation) {
        return scope != null && scope.candidateId().equals(candidateId) && scope.publicationEpoch() == epoch
                && scope.modelGeneration().equals(generation.generation())
                && scope.vectorDimensions() == generation.dimensions();
    }

    private PathRecall path(SearchProjection index, IndexGeneration generation, float[] vector, Query query,
            Set<String> kinds, List<String> scopeKeys, Map<UUID, CoursePorts.BrowseCourse> eligible) {
        if (scopeKeys.isEmpty()) {
            return PathRecall.EMPTY;
        }
        List<List<String>> cohorts = scopeCohorts(scopeKeys);
        boolean anonymous = !query.authenticated();
        var keyword = CompletableFuture.supplyAsync(() -> leg(cohorts,
                (step, cohort) -> index.bm25(generation.indexName(),
                        searchQuery(kinds, cohort, generation, vector, query, step)),
                hits -> distinct(courseCandidates(hits, eligible))), SEARCH_IO);
        var semantic = CompletableFuture.supplyAsync(() -> leg(cohorts,
                (step, cohort) -> index.knn(generation.indexName(),
                        searchQuery(kinds, cohort, generation, vector, query, step)),
                hits -> distinct(courseCandidates(relevanceWindow(hits, anonymous), eligible))), SEARCH_IO);
        try {
            return fuse(keyword.join(), semantic.join());
        } catch (CompletionException failure) {
            throw new SearchExceptions.SearchUnavailable(failure);
        }
    }

    private PathRecall materialPath(SearchProjection index, IndexGeneration generation, float[] vector,
            Query query, Map<UUID, CoursePorts.BrowseCourse> eligible) {
        if (materials == null) {
            throw new SearchExceptions.SearchUnavailable();
        }
        CoursePorts.ActiveProjection active;
        try {
            active = courses.activeProjection(List.copyOf(eligible.keySet()), List.of());
        } catch (RuntimeException failure) {
            throw new SearchExceptions.SearchUnavailable(failure);
        }
        List<CoursePorts.Binding> bindings = active.sectionBindings().stream()
                .filter(binding -> eligible.containsKey(binding.section().courseId()))
                .filter(binding -> binding.section().contentId()
                        .equals(eligible.get(binding.section().courseId()).active().contentId()))
                .toList();
        if (bindings.isEmpty()) {
            return PathRecall.EMPTY;
        }
        Map<UUID, MaterialPorts.ActiveMaterial> versions = eligibility.currentMaterials(
                bindings.stream().map(CoursePorts.Binding::materialId).distinct().toList());
        // A binding whose material is not available is not searched; it is a business state, not an index gap.
        if (versions.isEmpty()) {
            return PathRecall.EMPTY;
        }
        Optional<List<String>> materialScopes = materialScopes(versions, generation);
        if (materialScopes.isEmpty()) {
            return PathRecall.INCOMPLETE;
        }
        Map<UUID, List<CoursePorts.Binding>> byMaterial = new HashMap<>();
        for (CoursePorts.Binding binding : bindings) {
            byMaterial.computeIfAbsent(binding.materialId(), ignored -> new ArrayList<>()).add(binding);
        }
        List<List<String>> cohorts = scopeCohorts(materialScopes.get());
        var keyword = CompletableFuture.supplyAsync(() -> leg(cohorts,
                (step, cohort) -> index.bm25(generation.indexName(),
                        searchQuery(Set.of("MATERIAL"), cohort, generation, vector, query, step)),
                hits -> distinct(materialCandidates(hits, eligible, versions, byMaterial))), SEARCH_IO);
        var semantic = CompletableFuture.supplyAsync(() -> leg(cohorts,
                (step, cohort) -> index.knn(generation.indexName(),
                        searchQuery(Set.of("MATERIAL"), cohort, generation, vector, query, step)),
                hits -> distinct(materialCandidates(relevanceWindow(hits, false), eligible, versions,
                        byMaterial))), SEARCH_IO);
        try {
            return fuse(keyword.join(), semantic.join());
        } catch (CompletionException failure) {
            throw new SearchExceptions.SearchUnavailable(failure);
        }
    }

    /** Scope keys of the available bound materials, or empty when one of them has no verified scope. */
    private Optional<List<String>> materialScopes(Map<UUID, MaterialPorts.ActiveMaterial> versions,
            IndexGeneration generation) {
        Map<UUID, ActiveScopeReader.ExpectedScope> expected = new LinkedHashMap<>();
        versions.forEach((materialId, material) -> expected.put(materialId,
                new ActiveScopeReader.ExpectedScope(material.materialVersionId(), material.publicationEpoch())));
        Map<UUID, IndexExecutionStore.ActiveScope> verified = scopes.verifiedScopes(PublicationPort.Kind.MATERIAL,
                expected);
        List<String> keys = new ArrayList<>();
        for (var entry : versions.entrySet()) {
            MaterialPorts.ActiveMaterial material = entry.getValue();
            if (!covers(verified.get(entry.getKey()), material.materialVersionId(), material.publicationEpoch(),
                    generation)) {
                return Optional.empty();
            }
            keys.add(verified.get(entry.getKey()).indexScope());
        }
        return Optional.of(keys);
    }

    private static SearchProjection.Query searchQuery(Set<String> kinds, List<String> scopeKeys,
            IndexGeneration generation, float[] vector, Query query, int step) {
        return new SearchProjection.Query(kinds, scopeKeys, generation.generation(), query.keyword(), vector,
                step, step * 2);
    }

    /**
     * Splits a large scope set into deterministic cohorts below the Elasticsearch terms limit. The
     * stable hash and key order make the partition independent of the order the scopes were read.
     */
    static List<List<String>> scopeCohorts(List<String> scopeKeys) {
        if (scopeKeys.size() <= MAX_SCOPE_TERMS) {
            return List.of(List.copyOf(scopeKeys));
        }
        List<String> ordered = new ArrayList<>(scopeKeys);
        ordered.sort(Comparator.comparingInt(String::hashCode).thenComparing(Comparator.naturalOrder()));
        List<List<String>> cohorts = new ArrayList<>();
        for (int start = 0; start < ordered.size(); start += MAX_SCOPE_TERMS) {
            cohorts.add(List.copyOf(ordered.subList(start,
                    Math.min(ordered.size(), start + MAX_SCOPE_TERMS))));
        }
        return List.copyOf(cohorts);
    }

    /**
     * Reads every cohort at the same step and merges the results by {@link #HIT_ORDER} before they are
     * projected. A short page from every cohort proves exhaustion; otherwise only the global top step
     * is kept so one read stays bounded.
     */
    static LegRead readCohorts(List<List<String>> cohorts, int step,
            BiFunction<Integer, List<String>, List<SearchProjection.Hit>> read) {
        List<SearchProjection.Hit> merged = new ArrayList<>();
        boolean exhausted = true;
        for (List<String> cohort : cohorts) {
            List<SearchProjection.Hit> hits = read.apply(step, cohort);
            merged.addAll(hits);
            exhausted &= hits.size() < step;
        }
        merged.sort(HIT_ORDER);
        if (merged.size() > step) {
            exhausted = false;
            merged = new ArrayList<>(merged.subList(0, step));
        }
        return new LegRead(List.copyOf(merged), exhausted);
    }

    /**
     * Reads one leg in growing steps until it ranks enough distinct courses or the scan limit is
     * reached. Every read starts from the top of the leg, so the courses of a smaller step keep their
     * ranks. A full scan window that still lacks the target cannot prove exhaustion and fails closed.
     */
    static List<PathCandidate> leg(List<List<String>> cohorts,
            BiFunction<Integer, List<String>, List<SearchProjection.Hit>> read,
            Function<List<SearchProjection.Hit>, List<PathCandidate>> project) {
        for (int step = RECALL_STEP; ; step = Math.min(RECALL_SCAN_LIMIT, step * 2)) {
            LegRead page = readCohorts(cohorts, step, read);
            List<PathCandidate> ranked = project.apply(page.hits());
            if (ranked.size() >= RECALL_COURSES) {
                return ranked.stream().limit(RECALL_COURSES).toList();
            }
            if (page.exhausted()) {
                return ranked;
            }
            if (step >= RECALL_SCAN_LIMIT) {
                throw new SearchExceptions.SearchUnavailable();
            }
        }
    }

    private static PathRecall fuse(List<PathCandidate> keyword, List<PathCandidate> semantic) {
        return new PathRecall(ReciprocalRankFusion.fuse(List.of(keyword, semantic),
                candidate -> candidate.courseId().toString(), TIE, ReciprocalRankFusion.DEFAULT_K).stream()
                .map(fused -> scored(fused.item(), fused.score())).toList(), false);
    }

    private static List<SearchCandidate> rank(List<PathRecall> paths,
            Map<UUID, CoursePorts.BrowseCourse> eligible, Map<UUID, String> categoryNames, boolean authenticated) {
        Map<UUID, PathCandidate> evidence = new LinkedHashMap<>();
        for (PathRecall path : paths) {
            for (PathCandidate candidate : path.candidates()) {
                PathCandidate current = evidence.get(candidate.courseId());
                if (current == null || candidate.pathScore() > current.pathScore()) {
                    evidence.put(candidate.courseId(), candidate);
                }
            }
        }
        List<SearchCandidate> results = new ArrayList<>();
        for (var item : ReciprocalRankFusion.fuse(paths.stream().map(PathRecall::candidates).toList(),
                candidate -> candidate.courseId().toString(), TIE, ReciprocalRankFusion.DEFAULT_K)) {
            CoursePorts.BrowseCourse course = eligible.get(item.item().courseId());
            if (course != null) {
                results.add(new SearchCandidate(course, category(course.active().categoryId(), categoryNames), evidence.get(item.item().courseId()), authenticated));
            }
        }
        return results;
    }

    private static List<PathCandidate> courseCandidates(List<SearchProjection.Hit> hits,
            Map<UUID, CoursePorts.BrowseCourse> eligible) {
        List<PathCandidate> candidates = new ArrayList<>();
        Set<String> seen = new HashSet<>();
        for (SearchProjection.Hit hit : hits) {
            UUID courseId = uuid(hit.courseId());
            CoursePorts.BrowseCourse course = courseId == null ? null : eligible.get(courseId);
            if (course == null || !seen.add(hit.documentId())
                    || hit.contentId() != null && !hit.contentId().equals(course.active().contentId().toString())) {
                continue;
            }
            candidates.add(new PathCandidate(courseId, uuid(hit.contentId()), uuid(hit.sectionId()), null, null, 0,
                    hit.documentKind(), hit.title(), hit.body(), course.active().firstPublishedAt(), 0));
        }
        return candidates;
    }

    /** A material hit belongs to every eligible course that currently binds the material. */
    private static List<PathCandidate> materialCandidates(List<SearchProjection.Hit> hits,
            Map<UUID, CoursePorts.BrowseCourse> eligible, Map<UUID, MaterialPorts.ActiveMaterial> versions,
            Map<UUID, List<CoursePorts.Binding>> byMaterial) {
        List<PathCandidate> candidates = new ArrayList<>();
        Set<String> seen = new HashSet<>();
        for (SearchProjection.Hit hit : hits) {
            UUID materialId = uuid(hit.materialId());
            UUID versionId = uuid(hit.materialVersionId());
            MaterialPorts.ActiveMaterial version = materialId == null ? null : versions.get(materialId);
            if (version == null || !version.materialVersionId().equals(versionId) || !seen.add(hit.documentId())) {
                continue;
            }
            for (CoursePorts.Binding binding : byMaterial.getOrDefault(materialId, List.of())) {
                CoursePorts.BrowseCourse course = eligible.get(binding.section().courseId());
                if (course != null) {
                    candidates.add(new PathCandidate(course.active().courseId(), null, binding.section().sectionId(),
                            materialId, versionId, version.publicationEpoch(), "MATERIAL", hit.title(), hit.body(),
                            course.active().firstPublishedAt(), 0));
                }
            }
        }
        return candidates;
    }

    private static void awaitPaths(List<CompletableFuture<PathRecall>> tasks) {
        try {
            CompletableFuture.allOf(tasks.toArray(CompletableFuture[]::new)).join();
        } catch (CompletionException failure) {
            Throwable cause = failure.getCause();
            if (cause instanceof SearchExceptions.SearchUnavailable unavailable) {
                throw unavailable;
            }
            throw new SearchExceptions.SearchUnavailable(cause);
        }
    }

    private static List<SearchProjection.Hit> relevanceWindow(List<SearchProjection.Hit> hits, boolean anonymous) {
        if (hits.isEmpty()) {
            return hits;
        }
        double best = hits.stream().mapToDouble(SearchProjection.Hit::score).max().orElse(0);
        double cutoff = Math.max(anonymous ? ANONYMOUS_VECTOR_FLOOR : LOGGED_VECTOR_FLOOR,
                best - VECTOR_RELATIVE_WINDOW);
        return hits.stream().filter(hit -> hit.score() >= cutoff).toList();
    }

    /** Keeps the first hit of each course; the hits are ordered, so it is the best one. */
    private static List<PathCandidate> distinct(List<PathCandidate> candidates) {
        Map<UUID, PathCandidate> first = new LinkedHashMap<>();
        for (PathCandidate candidate : candidates) {
            first.putIfAbsent(candidate.courseId(), candidate);
        }
        return List.copyOf(first.values());
    }

    private static PathCandidate scored(PathCandidate candidate, double score) {
        return new PathCandidate(candidate.courseId(), candidate.contentId(), candidate.sectionId(),
                candidate.materialId(), candidate.materialVersionId(), candidate.materialEpoch(),
                candidate.documentKind(), candidate.title(), candidate.body(), candidate.firstPublishedAt(), score);
    }

    private static UUID uuid(String value) {
        if (value == null || value.isBlank()) {
            return null;
        }
        try {
            return UUID.fromString(value);
        } catch (IllegalArgumentException invalid) {
            return null;
        }
    }

    /** Category names are read with the eligibility; a course without a named category has none. */
    static CourseCategory category(UUID categoryId, Map<UUID, String> names) {
        String name = categoryId == null ? null : names.get(categoryId);
        return name == null ? null : new CourseCategory(categoryId, name);
    }
}
