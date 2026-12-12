package io.github.iy88.project2.search.query;

import io.github.iy88.project2.contracts.course.CoursePorts;
import io.github.iy88.project2.contracts.course.LearningPorts;
import io.github.iy88.project2.contracts.course.MaterialPorts;
import io.github.iy88.project2.contracts.course.ModelUsagePort;
import io.github.iy88.project2.contracts.course.PublicationPort;
import io.github.iy88.project2.search.SearchProjection;
import io.github.iy88.project2.search.domain.ReciprocalRankFusion;
import io.github.iy88.project2.search.embedding.EmbeddingService;
import io.github.iy88.project2.search.embedding.EmbeddingUnavailable;
import io.github.iy88.project2.search.index.ActiveScopeReader;
import io.github.iy88.project2.search.index.GenerationReader;
import io.github.iy88.project2.search.index.IndexExecutionStore;
import io.github.iy88.project2.search.index.IndexGeneration;
import io.github.iy88.project2.search.index.IndexGenerationStore;
import io.github.iy88.project2.llm.TextEmbeddingModel;
import io.github.iy88.project2.search.query.SearchDtos.CourseCategory;
import io.github.iy88.project2.search.query.SearchDtos.CourseSearchResult;
import io.github.iy88.project2.search.query.SearchDtos.Match;
import io.github.iy88.project2.search.query.SearchDtos.PublicCourse;
import io.github.iy88.project2.search.query.SearchDtos.PublicPage;
import io.github.iy88.project2.search.query.SearchDtos.SessionPage;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.time.Instant;
import java.util.ArrayList;
import java.util.Collection;
import java.util.Collections;
import java.util.Comparator;
import java.util.HashMap;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.CompletionException;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.function.Function;

public final class CourseSearchService {
    private static final int ELIGIBLE_SCAN_LIMIT = 10_000;
    private static final int QUERY_LIMIT = 200;
    private static final int QUERY_CANDIDATES = 400;
    // Cosine similarity is not a calibrated probability; a small relative window removes weak
    // kNN neighbors while preserving a genuinely semantic paraphrase.
    private static final double ANONYMOUS_VECTOR_FLOOR = 0.68;
    private static final double LOGGED_VECTOR_FLOOR = 0.65;
    private static final double VECTOR_RELATIVE_WINDOW = 0.06;
    private static final ExecutorService SEARCH_IO = Executors.newVirtualThreadPerTaskExecutor();
    private final CoursePorts courses;
    private final MaterialPorts materials;
    private final EmbeddingService embeddings;
    private final SearchProjection projection;
    private final ActiveScopeReader scopes;
    private final GenerationReader generations;

    public CourseSearchService(CoursePorts courses, MaterialPorts materials, EmbeddingService embeddings,
            SearchProjection projection, ActiveScopeReader scopes, GenerationReader generations) {
        this.courses = courses;
        this.materials = materials;
        this.embeddings = embeddings;
        this.projection = projection;
        this.scopes = scopes;
        this.generations = generations;
    }

    public PublicPage publicSearch(UUID categoryId, List<UUID> tagIds, String keyword, String cursor, int limit) {
        List<UUID> tags = normalizeTags(tagIds);
        if (isBlank(keyword)) {
            return publicBrowse(categoryId, tags, cursor, limit);
        }
        SearchCursor searchCursor = new SearchCursor(filterHash(categoryId, tags, keyword, false));
        int offset = searchCursor.decode(cursor);
        List<SearchCandidate> results = search(categoryId, tags, keyword, false);
        List<PublicCourse> items = new ArrayList<>();
        for (int index = offset; index < Math.min(results.size(), offset + limit); index++) {
            items.add(publicCourse(results.get(index), false));
        }
        String next = offset + limit < results.size() ? searchCursor.encode(offset + limit) : null;
        return new PublicPage(items, next);
    }

    public SessionPage sessionSearch(UUID categoryId, List<UUID> tagIds, String keyword, int page, int size) {
        List<UUID> tags = normalizeTags(tagIds);
        int offset = Math.multiplyExact(page - 1, size);
        if (isBlank(keyword)) {
            List<CoursePorts.BrowseCourse> all = browseAllEligible(categoryId, tags);
            Map<UUID, String> categories = categoryNames(all);
            List<CourseSearchResult> items = new ArrayList<>();
            for (int index = offset; index < Math.min(all.size(), offset + size); index++) {
                CoursePorts.BrowseCourse course = all.get(index);
                items.add(sessionCourse(course, category(course.active().categoryId(), categories), null));
            }
            return new SessionPage(items, page, size, all.size(), offset + size < all.size());
        }
        List<SearchCandidate> results = search(categoryId, tags, keyword, true);
        List<CourseSearchResult> items = new ArrayList<>();
        for (int index = offset; index < Math.min(results.size(), offset + size); index++) {
            SearchCandidate candidate = results.get(index);
            items.add(sessionCourse(candidate, candidate.category(), match(candidate.evidence(), true)));
        }
        return new SessionPage(items, page, size, results.size(), offset + size < results.size());
    }

    private PublicPage publicBrowse(UUID categoryId, List<UUID> tags, String cursor, int limit) {
        CoursePorts port = requireCourses();
        CoursePorts.BrowsePage page;
        try {
            page = port.browse(new CoursePorts.BrowseFilter(categoryId, tags, cursor, limit));
        } catch (RuntimeException failure) {
            throw new SearchExceptions.DiscoveryUnavailable(failure);
        }
        Map<UUID, String> names = categoryNames(page.items());
        List<PublicCourse> items = page.items().stream().map(course -> new PublicCourse(course.active().courseId(),
                course.name(), course.intro(), category(course.active().categoryId(), names), course.active().tagIds(),
                course.cover(), null)).toList();
        return new PublicPage(items, page.nextCursor());
    }

    private List<SearchCandidate> search(UUID categoryId, List<UUID> tags, String keyword, boolean authenticated) {
        CoursePorts port = requireCourses();
        EmbeddingService embedding = requireEmbeddings();
        SearchProjection index = requireProjection();
        IndexGeneration generation = generations.active().orElseThrow(SearchExceptions.SearchUnavailable::new);
        UUID queryAttempt = UUID.randomUUID();
        io.github.iy88.project2.search.embedding.EmbeddingService.Result queryEmbedding;
        try {
            queryEmbedding = embedding.forActiveGeneration(generation).embed(queryAttempt, UUID.randomUUID(), null,
                    ModelUsagePort.Purpose.SEARCH_QUERY, TextEmbeddingModel.TextType.QUERY, List.of(keyword));
        } catch (EmbeddingUnavailable | IllegalArgumentException unavailable) {
            throw new SearchExceptions.SearchUnavailable(unavailable);
        }
        float[] vector = queryEmbedding.vectors().getFirst();
        List<CoursePorts.BrowseCourse> eligibleCourses = browseAllEligible(categoryId, tags);
        Map<UUID, CoursePorts.BrowseCourse> eligible = new LinkedHashMap<>();
        for (CoursePorts.BrowseCourse course : eligibleCourses) {
            if (matches(course.active(), categoryId, tags)) {
                eligible.put(course.active().courseId(), course);
            }
        }
        if (eligible.isEmpty()) {
            return List.of();
        }
        Map<UUID, IndexExecutionStore.ActiveScope> courseScopes = scopes.verifiedScopes(
                PublicationPort.Kind.COURSE, expectedCourses(eligible));
        List<String> courseScopeKeys = eligibleScopeKeys(eligible, courseScopes);
        Map<UUID, String> categoryNames = categoryNames(eligibleCourses);
        Set<String> chapterKinds = authenticated
                ? Set.of("COURSE_OUTLINE", "SECTION_BODY") : Set.of("COURSE_OUTLINE");
        CompletableFuture<List<PathCandidate>> materialTask = authenticated
                ? CompletableFuture.supplyAsync(() -> materialPath(index, generation, generation.generation(),
                        vector, keyword, eligible, false), SEARCH_IO)
                : null;
        var metadataTask = CompletableFuture.supplyAsync(() -> path(index, generation.indexName(),
                generation.generation(), vector, keyword, Set.of("COURSE_METADATA"), courseScopeKeys, eligible,
                anonymous(authenticated)), SEARCH_IO);
        var chapterTask = CompletableFuture.supplyAsync(() -> path(index, generation.indexName(),
                generation.generation(), vector, keyword, chapterKinds, courseScopeKeys, eligible,
                anonymous(authenticated)), SEARCH_IO);
        List<CompletableFuture<List<PathCandidate>>> pathTasks = new ArrayList<>();
        if (materialTask != null) {
            pathTasks.add(materialTask);
        }
        pathTasks.add(metadataTask);
        pathTasks.add(chapterTask);
        awaitPaths(pathTasks);
        List<List<PathCandidate>> paths = new ArrayList<>();
        paths.add(metadataTask.join());
        paths.add(chapterTask.join());
        if (materialTask != null) {
            paths.add(materialTask.join());
        }
        var results = rank(paths, eligible, categoryNames, authenticated);
        Verified first = verify(port, results, categoryId, tags, authenticated);
        if (first.dropped() == 0) {
            return first.items();
        }
        // Refresh current eligibility once. If the same candidates are still invalid, fail closed
        // instead of silently returning a shorter, unverifiable result.
        Verified second = verify(port, results, categoryId, tags, authenticated);
        if (second.dropped() > 0) {
            throw new SearchExceptions.SearchUnavailable();
        }
        return second.items();
    }

    private static Map<UUID, ActiveScopeReader.ExpectedScope> expectedCourses(
            Map<UUID, CoursePorts.BrowseCourse> eligible) {
        Map<UUID, ActiveScopeReader.ExpectedScope> expected = new LinkedHashMap<>();
        for (Map.Entry<UUID, CoursePorts.BrowseCourse> entry : eligible.entrySet()) {
            CoursePorts.ActiveCourse active = entry.getValue().active();
            expected.put(entry.getKey(),
                    new ActiveScopeReader.ExpectedScope(active.contentId(), active.publicationEpoch()));
        }
        return expected;
    }

    private static List<String> eligibleScopeKeys(Map<UUID, CoursePorts.BrowseCourse> eligible,
            Map<UUID, IndexExecutionStore.ActiveScope> courseScopes) {
        List<String> courseScopeKeys = new ArrayList<>();
        for (var entry : eligible.entrySet()) {
            IndexExecutionStore.ActiveScope scope = courseScopes.get(entry.getKey());
            if (scope != null && scope.candidateId().equals(entry.getValue().active().contentId())
                    && scope.publicationEpoch() == entry.getValue().active().publicationEpoch()) {
                courseScopeKeys.add(scope.indexScope());
            }
        }
        return courseScopeKeys;
    }

    private List<SearchCandidate> rank(List<List<PathCandidate>> paths,
            Map<UUID, CoursePorts.BrowseCourse> eligible, Map<UUID, String> categoryNames, boolean authenticated) {
        Comparator<PathCandidate> tie = Comparator
                .comparing((PathCandidate candidate) -> candidate.firstPublishedAt(),
                        Comparator.nullsLast(Comparator.reverseOrder()))
                .thenComparing(candidate -> candidate.courseId().toString());
        Map<UUID, PathCandidate> evidence = new LinkedHashMap<>();
        for (List<PathCandidate> path : paths) {
            for (PathCandidate candidate : path) {
                PathCandidate current = evidence.get(candidate.courseId());
                if (current == null || candidate.pathScore() > current.pathScore()) {
                    evidence.put(candidate.courseId(), candidate);
                }
            }
        }
        List<ReciprocalRankFusion.Fused<PathCandidate>> fused = ReciprocalRankFusion.fuse(paths,
                candidate -> candidate.courseId().toString(), tie, ReciprocalRankFusion.DEFAULT_K);
        List<SearchCandidate> results = new ArrayList<>();
        for (var item : fused) {
            PathCandidate candidate = item.item();
            CoursePorts.BrowseCourse course = eligible.get(candidate.courseId());
            if (course == null) {
                continue;
            }
            PathCandidate best = evidence.getOrDefault(candidate.courseId(), candidate);
            results.add(new SearchCandidate(course, category(course.active().categoryId(), categoryNames), best,
                    authenticated));
        }
        return results;
    }

    private Map<UUID, MaterialPorts.ActiveMaterial> currentMaterials(List<UUID> materialIds) {
        if (materialIds.isEmpty()) {
            return Map.of();
        }
        List<MaterialPorts.ActiveMaterial> activeMaterials;
        try {
            activeMaterials = materials.activeProjection(materialIds);
        } catch (RuntimeException failure) {
            throw new SearchExceptions.SearchUnavailable(failure);
        }
        Map<UUID, MaterialPorts.ActiveMaterial> materialMap = new HashMap<>();
        for (MaterialPorts.ActiveMaterial material : activeMaterials) {
            materialMap.put(material.materialId(), material);
        }
        return materialMap;
    }

    private Verified verify(CoursePorts port, List<SearchCandidate> candidates, UUID categoryId,
            List<UUID> tags, boolean authenticated) {
        List<UUID> courseIds = candidates.stream().map(candidate -> candidate.course().active().courseId()).toList();
        List<UUID> materialIds = candidates.stream().map(candidate -> candidate.evidence().materialId())
                .filter(Objects::nonNull).distinct().toList();
        CoursePorts.ActiveProjection current;
        try {
            current = port.activeProjection(courseIds, materialIds);
        } catch (RuntimeException failure) {
            throw new SearchExceptions.SearchUnavailable(failure);
        }
        Map<UUID, CoursePorts.ActiveCourse> active = new HashMap<>();
        for (CoursePorts.ActiveCourse course : current.courses()) {
            active.put(course.courseId(), course);
        }
        Set<MaterialBinding> bindings = new HashSet<>();
        for (CoursePorts.Binding binding : current.sectionBindings()) {
            bindings.add(new MaterialBinding(binding.section().courseId(), binding.section().contentId(),
                    binding.section().sectionId(), binding.materialId()));
        }
        var currentVersions = currentMaterials(materialIds);
        List<SearchCandidate> verified = new ArrayList<>();
        int dropped = 0;
        for (SearchCandidate candidate : candidates) {
            CoursePorts.ActiveCourse actual = active.get(candidate.course().active().courseId());
            if (actual == null || !actual.contentId().equals(candidate.course().active().contentId())
                    || actual.publicationEpoch() != candidate.course().active().publicationEpoch()
                    || !matches(actual, categoryId, tags)) {
                dropped++;
                continue;
            }
            if (!verifyEvidence(candidate, bindings, currentVersions, authenticated)) {
                dropped++;
                continue;
            }
            verified.add(new SearchCandidate(candidate.course(), candidate.category(), candidate.evidence(),
                    authenticated));
        }
        return new Verified(verified, dropped);
    }

    private static boolean verifyEvidence(SearchCandidate candidate, Set<MaterialBinding> bindings,
            Map<UUID, MaterialPorts.ActiveMaterial> currentVersions, boolean authenticated) {
        PathCandidate evidence = candidate.evidence();
        if ("MATERIAL".equals(evidence.documentKind())) {
            if (!authenticated || evidence.materialId() == null) {
                return false;
            }
            var current = currentVersions.get(evidence.materialId());
            return current != null && current.materialVersionId().equals(evidence.materialVersionId())
                    && current.publicationEpoch() == evidence.materialEpoch()
                    && evidence.sectionId() != null
                    && bindings.contains(new MaterialBinding(candidate.course().active().courseId(),
                            candidate.course().active().contentId(), evidence.sectionId(),
                            evidence.materialId()));
        }
        if (evidence.sectionId() != null) {
            return evidence.contentId() != null
                    && evidence.contentId().equals(candidate.course().active().contentId());
        }
        return true;
    }

    private List<PathCandidate> materialPath(SearchProjection index, IndexGeneration generation,
            String modelGeneration, float[] vector, String keyword,
            Map<UUID, CoursePorts.BrowseCourse> eligible, boolean anonymous) {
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
            return List.of();
        }
        List<UUID> materialIds = bindings.stream().map(CoursePorts.Binding::materialId).distinct().toList();
        var materialMap = currentMaterials(materialIds);
        Map<UUID, ActiveScopeReader.ExpectedScope> expectedMaterials = new LinkedHashMap<>();
        for (MaterialPorts.ActiveMaterial material : materialMap.values()) {
            expectedMaterials.put(material.materialId(),
                    new ActiveScopeReader.ExpectedScope(material.materialVersionId(),
                            material.publicationEpoch()));
        }
        Map<UUID, String> materialScopes = new HashMap<>();
        for (var entry : scopes.verifiedScopes(PublicationPort.Kind.MATERIAL, expectedMaterials).entrySet()) {
            MaterialPorts.ActiveMaterial material = materialMap.get(entry.getKey());
            if (material != null && entry.getValue().candidateId().equals(material.materialVersionId())
                    && entry.getValue().publicationEpoch() == material.publicationEpoch()) {
                materialScopes.put(entry.getKey(), entry.getValue().indexScope());
            }
        }
        if (materialScopes.isEmpty()) {
            return List.of();
        }
        Map<UUID, List<CoursePorts.Binding>> byMaterial = new HashMap<>();
        for (CoursePorts.Binding binding : bindings) {
            byMaterial.computeIfAbsent(binding.materialId(), ignored -> new ArrayList<>()).add(binding);
        }
        Legs legs = runQuery(index, generation.indexName(), modelGeneration, vector, keyword,
                Set.of("MATERIAL"), new ArrayList<>(materialScopes.values()), anonymous);
        List<PathCandidate> bm25 = materialCandidates(legs.bm25(), eligible, materialMap, byMaterial);
        List<PathCandidate> knn = materialCandidates(legs.knn(), eligible, materialMap, byMaterial);
        Comparator<PathCandidate> tie = Comparator
                .comparing((PathCandidate candidate) -> candidate.firstPublishedAt(),
                        Comparator.nullsLast(Comparator.reverseOrder()))
                .thenComparing(candidate -> candidate.courseId().toString());
        return ReciprocalRankFusion.fuse(List.of(bm25, knn),
                candidate -> candidate.courseId().toString(), tie, ReciprocalRankFusion.DEFAULT_K).stream()
                .map(fused -> scored(fused.item(), fused.score())).toList();
    }

    private List<PathCandidate> path(SearchProjection index, String indexName, String modelGeneration,
            float[] vector, String keyword, Set<String> kinds, List<String> scopeKeys,
            Map<UUID, CoursePorts.BrowseCourse> eligible, boolean anonymous) {
        if (scopeKeys.isEmpty()) {
            return List.of();
        }
        Legs legs = runQuery(index, indexName, modelGeneration, vector, keyword, kinds, scopeKeys, anonymous);
        List<PathCandidate> bm25 = courseCandidates(legs.bm25(), eligible);
        List<PathCandidate> knn = courseCandidates(legs.knn(), eligible);
        if (bm25.isEmpty() && knn.isEmpty()) {
            return List.of();
        }
        Comparator<PathCandidate> tie = Comparator
                .comparing((PathCandidate candidate) -> candidate.firstPublishedAt(),
                        Comparator.nullsLast(Comparator.reverseOrder()))
                .thenComparing(candidate -> candidate.courseId().toString());
        return ReciprocalRankFusion.fuse(List.of(bm25, knn),
                candidate -> candidate.courseId().toString(), tie, ReciprocalRankFusion.DEFAULT_K).stream()
                .map(fused -> scored(fused.item(), fused.score())).toList();
    }

    private static List<PathCandidate> courseCandidates(List<SearchProjection.Hit> hits,
            Map<UUID, CoursePorts.BrowseCourse> eligible) {
        List<PathCandidate> candidates = new ArrayList<>();
        Set<String> seen = new HashSet<>();
        for (SearchProjection.Hit hit : hits) {
            UUID courseId = uuid(hit.courseId());
            if (courseId == null || !seen.add(hit.documentId())) {
                continue;
            }
            CoursePorts.BrowseCourse course = eligible.get(courseId);
            if (course == null || (hit.contentId() != null
                    && !hit.contentId().equals(course.active().contentId().toString()))) {
                continue;
            }
            candidates.add(new PathCandidate(courseId, uuid(hit.contentId()), uuid(hit.sectionId()), null, null, 0,
                    hit.documentKind(), hit.title(), hit.body(), course.active().firstPublishedAt(), 0));
        }
        return candidates;
    }

    private List<PathCandidate> materialCandidates(List<SearchProjection.Hit> hits,
            Map<UUID, CoursePorts.BrowseCourse> eligible, Map<UUID, MaterialPorts.ActiveMaterial> materialMap,
            Map<UUID, List<CoursePorts.Binding>> byMaterial) {
        List<PathCandidate> candidates = new ArrayList<>();
        Set<String> seen = new HashSet<>();
        for (SearchProjection.Hit hit : hits) {
            if (!seen.add(hit.documentId())) {
                continue;
            }
            UUID materialId = uuid(hit.materialId());
            UUID versionId = uuid(hit.materialVersionId());
            if (materialId == null || versionId == null || !materialMap.containsKey(materialId)
                    || !materialMap.get(materialId).materialVersionId().equals(versionId)) {
                continue;
            }
            for (CoursePorts.Binding binding : byMaterial.getOrDefault(materialId, List.of())) {
                CoursePorts.BrowseCourse course = eligible.get(binding.section().courseId());
                if (course == null) {
                    continue;
                }
                candidates.add(new PathCandidate(course.active().courseId(), null, binding.section().sectionId(),
                        materialId, versionId, materialMap.get(materialId).publicationEpoch(),
                        "MATERIAL", hit.title(), hit.body(),
                        course.active().firstPublishedAt(), 0));
            }
        }
        return candidates;
    }

    private static void awaitPaths(List<CompletableFuture<List<PathCandidate>>> tasks) {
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

    private Legs runQuery(SearchProjection index, String indexName, String modelGeneration,
            float[] vector, String keyword, Set<String> kinds, List<String> scopes, boolean anonymous) {
        if (scopes.isEmpty()) {
            return new Legs(List.of(), List.of());
        }
        var query = new SearchProjection.Query(kinds, scopes, modelGeneration, keyword, vector,
                QUERY_LIMIT, QUERY_CANDIDATES);
        var bm25 = CompletableFuture.supplyAsync(() -> index.bm25(indexName, query), SEARCH_IO);
        var knn = CompletableFuture.supplyAsync(() -> index.knn(indexName, query), SEARCH_IO);
        try {
            return new Legs(bm25.join(), relevanceWindow(knn.join(), anonymous));
        } catch (CompletionException failure) {
            throw new SearchExceptions.SearchUnavailable(failure);
        }
    }

    private static List<SearchProjection.Hit> relevanceWindow(List<SearchProjection.Hit> hits,
            boolean anonymous) {
        if (hits.isEmpty()) {
            return hits;
        }
        double best = hits.stream().mapToDouble(SearchProjection.Hit::score).max().orElse(0);
        double floor = anonymous ? ANONYMOUS_VECTOR_FLOOR : LOGGED_VECTOR_FLOOR;
        double cutoff = Math.max(floor, best - VECTOR_RELATIVE_WINDOW);
        return hits.stream().filter(hit -> hit.score() >= cutoff).toList();
    }

    private List<CoursePorts.BrowseCourse> browseAllEligible(UUID categoryId, List<UUID> tags) {
        CoursePorts port = requireCourses();
        List<CoursePorts.BrowseCourse> items = new ArrayList<>();
        Set<String> seen = new HashSet<>();
        String cursor = null;
        while (true) {
            CoursePorts.BrowsePage result;
            try {
                result = port.browse(new CoursePorts.BrowseFilter(categoryId, tags, cursor, 100));
            } catch (RuntimeException failure) {
                throw new SearchExceptions.SearchUnavailable(failure);
            }
            items.addAll(result.items());
            if (items.size() > ELIGIBLE_SCAN_LIMIT) {
                throw new SearchExceptions.SearchUnavailable();
            }
            cursor = result.nextCursor();
            if (cursor == null) {
                break;
            }
            if (!seen.add(cursor)) {
                throw new SearchExceptions.SearchUnavailable();
            }
        }
        return items;
    }

    private static boolean anonymous(boolean authenticated) {
        return !authenticated;
    }

    private static PathCandidate scored(PathCandidate candidate, double score) {
        return new PathCandidate(candidate.courseId(), candidate.contentId(), candidate.sectionId(),
                candidate.materialId(), candidate.materialVersionId(), candidate.materialEpoch(),
                candidate.documentKind(), candidate.title(),
                candidate.body(), candidate.firstPublishedAt(), score);
    }

    private Map<UUID, String> categoryNames(List<CoursePorts.BrowseCourse> courses) {
        if (courses.isEmpty()) {
            return Map.of();
        }
        try {
            CoursePorts.ActiveProjection projection = requireCourses().activeProjection(
                    courses.stream().map(course -> course.active().courseId()).toList(), List.of());
            Map<UUID, String> names = new HashMap<>();
            for (CoursePorts.DirectoryEntry category : projection.categories()) {
                names.put(category.id(), category.name());
            }
            return names;
        } catch (RuntimeException failure) {
            throw new SearchExceptions.SearchUnavailable(failure);
        }
    }

    private static CourseCategory category(UUID categoryId, Map<UUID, String> names) {
        if (categoryId == null) {
            return null;
        }
        String name = names.get(categoryId);
        return name == null ? null : new CourseCategory(categoryId, name);
    }

    private static Match match(PathCandidate evidence, boolean authenticated) {
        if (evidence == null) {
            return null;
        }
        return new Match(matchKind(evidence.documentKind()), excerpt(evidence.body()),
                authenticated && !"COURSE_METADATA".equals(evidence.documentKind()) ? evidence.sectionId() : null,
                authenticated && "MATERIAL".equals(evidence.documentKind()) ? evidence.materialId() : null);
    }

    private static PublicCourse publicCourse(SearchCandidate candidate, boolean authenticated) {
        Match match = match(candidate.evidence(), authenticated);
        return new PublicCourse(candidate.course().active().courseId(), candidate.course().name(),
                candidate.course().intro(), candidate.category(), candidate.course().active().tagIds(),
                candidate.course().cover(), match);
    }

    private static CourseSearchResult sessionCourse(SearchCandidate candidate, CourseCategory category, Match match) {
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

    private static boolean matches(CoursePorts.ActiveCourse course, UUID categoryId, List<UUID> tags) {
        if (categoryId != null && !categoryId.equals(course.categoryId())) {
            return false;
        }
        return tags.isEmpty() || !Collections.disjoint(tags, course.tagIds());
    }

    private static List<UUID> normalizeTags(List<UUID> tags) {
        if (tags == null) {
            return List.of();
        }
        return tags.stream().filter(Objects::nonNull).distinct().toList();
    }

    private static boolean isBlank(String value) {
        return value == null || value.isBlank();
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

    private CoursePorts requireCourses() {
        if (courses == null) {
            throw new SearchExceptions.SearchUnavailable();
        }
        return courses;
    }

    private EmbeddingService requireEmbeddings() {
        if (embeddings == null) {
            throw new SearchExceptions.SearchUnavailable();
        }
        return embeddings;
    }

    private SearchProjection requireProjection() {
        if (projection == null) {
            throw new SearchExceptions.SearchUnavailable();
        }
        return projection;
    }

    private static String filterHash(UUID categoryId, List<UUID> tags, String keyword, boolean authenticated) {
        String source = (categoryId == null ? "" : categoryId) + "|" + tags.stream().sorted().toList()
                + "|" + keyword.strip() + "|" + authenticated;
        try {
            return java.util.HexFormat.of().formatHex(MessageDigest.getInstance("SHA-256")
                    .digest(source.getBytes(StandardCharsets.UTF_8)));
        } catch (NoSuchAlgorithmException failure) {
            throw new IllegalStateException(failure);
        }
    }

    private record PathCandidate(UUID courseId, UUID contentId, UUID sectionId, UUID materialId,
            UUID materialVersionId, long materialEpoch, String documentKind, String title, String body,
            Instant firstPublishedAt, double pathScore) { }

    private record SearchCandidate(CoursePorts.BrowseCourse course, CourseCategory category,
            PathCandidate evidence, boolean authenticated) { }

    private record Verified(List<SearchCandidate> items, int dropped) { }

    private record MaterialBinding(UUID courseId, UUID contentId, UUID sectionId, UUID materialId) { }

    private record Legs(List<SearchProjection.Hit> bm25, List<SearchProjection.Hit> knn) { }
}
