package io.github.iy88.project2.acceptance;

import io.github.iy88.project2.contracts.course.ModelUsagePort;
import io.github.iy88.project2.contracts.course.PublicationPort;
import io.github.iy88.project2.http.ApiAccess;
import io.github.iy88.project2.http.ApiFailure;
import io.github.iy88.project2.llm.TextEmbeddingModel;
import io.github.iy88.project2.search.SearchProjection;
import io.github.iy88.project2.search.embedding.EmbeddingService;
import io.github.iy88.project2.search.index.ActiveScopeReader;
import io.github.iy88.project2.search.index.GenerationReader;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.context.annotation.Profile;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.http.HttpStatus;

// TODO(#78, #79): Remove this test-only evidence endpoint when production branch diagnostics can
// expose the same counts and verification facts without acceptance fixture assembly.
/** Opt-in local evidence endpoint. It is not registered unless the property is explicitly true. */
@RestController
@RequestMapping("/api/v1/acceptance")
@ApiAccess(ApiAccess.Mode.PUBLIC_READ)
@Profile("acceptance")
public class AcceptanceBranchController {
    private final AcceptanceFixtureStore store;
    private final ActiveScopeReader scopes;
    private final GenerationReader generations;
    private final ObjectProvider<SearchProjection> projections;
    private final ObjectProvider<EmbeddingService> embeddings;

    public AcceptanceBranchController(AcceptanceFixtureStore store, ActiveScopeReader scopes,
            GenerationReader generations, ObjectProvider<SearchProjection> projections,
            ObjectProvider<EmbeddingService> embeddings) {
        this.store = store;
        this.scopes = scopes;
        this.generations = generations;
        this.projections = projections;
        this.embeddings = embeddings;
    }

    @GetMapping("/branches")
    public Map<String, Object> branches(@RequestParam String keyword) {
        if (!Boolean.getBoolean("i0203.acceptance.branches")
                && !"true".equals(System.getenv("I0203_ACCEPTANCE_BRANCHES"))) {
            throw new ApiFailure(HttpStatus.NOT_FOUND, "NOT_FOUND", "Not found.");
        }
        SearchProjection projection = projections.getIfAvailable();
        EmbeddingService embedding = embeddings.getIfAvailable();
        var generation = generations.active().orElseThrow();
        if (projection == null || embedding == null) {
            return Map.of("error", "search projection or embedding is not configured");
        }
        var queryEmbedding = embedding.embed(UUID.randomUUID(), UUID.randomUUID(), null,
                ModelUsagePort.Purpose.SEARCH_QUERY, TextEmbeddingModel.TextType.QUERY, List.of(keyword));
        List<String> courseScopes = new ArrayList<>();
        var published = store.courses(true);
        for (var scope : scopes.activeScopeDetails(PublicationPort.Kind.COURSE,
                published.stream().map(AcceptanceFixtureStore.CourseRow::courseId).toList()).values()) {
            courseScopes.add(scope.indexScope());
        }
        List<String> materialScopes = new ArrayList<>();
        for (var scope : scopes.activeScopeDetails(PublicationPort.Kind.MATERIAL,
                store.activeMaterials().stream().map(AcceptanceFixtureStore.MaterialRow::materialId).toList())
                .values()) {
            materialScopes.add(scope.indexScope());
        }
        List<String> allScopes = new ArrayList<>(courseScopes);
        allScopes.addAll(materialScopes);
        if (allScopes.isEmpty()) {
            return Map.of("bm25", List.of(), "knn", List.of());
        }
        var query = new SearchProjection.Query(java.util.Set.of("COURSE_METADATA", "COURSE_OUTLINE", "SECTION_BODY",
                "MATERIAL"), allScopes, generation.generation(), keyword, queryEmbedding.vectors().getFirst(),
                50, 200);
        return Map.of(
                "bm25", projection.bm25(generation.indexName(), query).stream().map(this::safeHit).toList(),
                "knn", projection.knn(generation.indexName(), query).stream().map(this::safeHit).toList());
    }


    private Map<String, Object> safeHit(SearchProjection.Hit hit) {
        Map<String, Object> value = new LinkedHashMap<>();
        value.put("documentKind", hit.documentKind());
        value.put("chunkId", hit.chunkId());
        value.put("courseId", hit.courseId());
        value.put("materialId", hit.materialId());
        value.put("title", hit.title());
        value.put("sourceLocator", hit.sourceLocator());
        value.put("score", hit.score());
        return value;
    }
}
