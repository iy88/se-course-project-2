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
import io.github.iy88.project2.search.query.SearchDtos.SessionPage;
import io.github.iy88.project2.llm.TextEmbeddingModel;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Set;
import java.util.UUID;

/**
 * Keyword search over the course projection, with directory browsing for an empty keyword. Reading
 * eligibility, recalling, merging and rechecking the result form one attempt: a result that changed,
 * or that cannot be proven complete, is attempted once more on fresh eligibility and then fails
 * instead of returning a part of the answer.
 */
public final class CourseSearchService {
    private static final int SEARCH_ATTEMPTS = 2;
    private final CoursePorts courses;
    private final EmbeddingService embeddings;
    private final SearchProjection projection;
    private final CourseEligibility eligibility;
    private final CourseRecall recall;
    private final GenerationReader generations;

    public CourseSearchService(CoursePorts courses, MaterialPorts materials, EmbeddingService embeddings,
            SearchProjection projection, ActiveScopeReader scopes, GenerationReader generations) {
        this.courses = courses;
        this.embeddings = embeddings;
        this.projection = projection;
        this.eligibility = new CourseEligibility(courses, materials);
        this.recall = new CourseRecall(courses, materials, scopes, eligibility);
        this.generations = generations;
    }

    public PublicPage publicSearch(UUID categoryId, List<UUID> tagIds, String keyword, String cursor, int limit) {
        List<UUID> tags = CourseEligibility.normalizeTags(tagIds);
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
        List<UUID> tags = CourseEligibility.normalizeTags(tagIds);
        int offset = Math.multiplyExact(page - 1, size);
        if (isBlank(keyword)) {
            List<CoursePorts.BrowseCourse> all = eligibility.browseAll(categoryId, tags);
            Map<UUID, String> categories = eligibility.categoryNames(all);
            List<CourseSearchResult> items = new ArrayList<>();
            for (int index = offset; index < Math.min(all.size(), offset + size); index++) {
                CoursePorts.BrowseCourse course = all.get(index);
                items.add(sessionCourse(course, CourseRecall.category(course.active().categoryId(), categories),
                        null));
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

    private List<SearchCandidate> search(UUID categoryId, List<UUID> tags, String keyword,
            boolean authenticated) {
        if (courses == null || embeddings == null || projection == null) {
            throw new SearchExceptions.SearchUnavailable();
        }
        CourseRecall.Query query = new CourseRecall.Query(categoryId, tags, keyword, authenticated);
        IndexGeneration generation = generations.active().orElseThrow(SearchExceptions.SearchUnavailable::new);
        EmbeddingService.Result embedded = embed(generation, keyword);
        for (int attempt = 1; attempt <= SEARCH_ATTEMPTS; attempt++) {
            IndexGeneration current = generations.active().orElseThrow(SearchExceptions.SearchUnavailable::new);
            if (!current.generation().equals(generation.generation())) {
                // A generation rolled over between the attempts; vectors of the previous one are not comparable.
                generation = current;
                embedded = embed(current, keyword);
            }
            CourseRecall.Recall recalled = recall.recall(projection, current, embedded.vectors().getFirst(), query);
            Verified verified = verify(recalled.items(), categoryId, tags, authenticated);
            if (!recalled.incomplete() && verified.dropped() == 0) {
                return verified.items();
            }
        }
        throw new SearchExceptions.SearchUnavailable();
    }

    private EmbeddingService.Result embed(IndexGeneration generation, String keyword) {
        try {
            return embeddings.forActiveGeneration(generation).embed(UUID.randomUUID(), UUID.randomUUID(), null,
                    ModelUsagePort.Purpose.SEARCH_QUERY, TextEmbeddingModel.TextType.QUERY, List.of(keyword));
        } catch (EmbeddingUnavailable | IllegalArgumentException unavailable) {
            throw new SearchExceptions.SearchUnavailable(unavailable);
        }
    }

    /** Rechecks the recalled courses, their evidence and the filters against the current projection. */
    private Verified verify(List<SearchCandidate> candidates, UUID categoryId, List<UUID> tags,
            boolean authenticated) {
        List<UUID> courseIds = candidates.stream().map(candidate -> candidate.course().active().courseId()).toList();
        List<UUID> materialIds = candidates.stream().map(candidate -> candidate.evidence().materialId())
                .filter(Objects::nonNull).distinct().toList();
        CoursePorts.ActiveProjection current;
        try {
            current = courses.activeProjection(courseIds, materialIds);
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
        var currentVersions = eligibility.currentMaterials(materialIds);
        List<SearchCandidate> verified = new ArrayList<>();
        int dropped = 0;
        for (SearchCandidate candidate : candidates) {
            CoursePorts.ActiveCourse actual = active.get(candidate.course().active().courseId());
            if (actual == null || !actual.contentId().equals(candidate.course().active().contentId())
                    || actual.publicationEpoch() != candidate.course().active().publicationEpoch()
                    || !CourseEligibility.matches(actual, categoryId, tags)
                    || !verifyEvidence(candidate, bindings, currentVersions, authenticated)) {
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

    private static boolean isBlank(String value) {
        return value == null || value.isBlank();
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

    private record Verified(List<SearchCandidate> items, int dropped) { }

    private record MaterialBinding(UUID courseId, UUID contentId, UUID sectionId, UUID materialId) { }
}
