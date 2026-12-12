package io.github.iy88.project2.acceptance;

import io.github.iy88.project2.http.ApiAccess;
import io.github.iy88.project2.search.index.ActiveScopeReader;
import io.github.iy88.project2.search.index.GenerationReader;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.context.annotation.Profile;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;
import org.springframework.web.bind.annotation.RequestParam;

// TODO(#78, #79): Remove this controller when production APIs and diagnostics expose the required
// acceptance evidence without a separate test-only surface.
/** Test-only acceptance surface. It never returns document bodies, credentials or signed URLs. */
@RestController
@RequestMapping("/api/v1/acceptance")
@ApiAccess(ApiAccess.Mode.PUBLIC_READ)
@Profile("acceptance")
public class AcceptanceController {
    private final AcceptanceFixtureStore store;
    private final AcceptanceState state;
    private final JdbcTemplate jdbc;
    private final ActiveScopeReader scopes;
    private final GenerationReader generations;

    public AcceptanceController(AcceptanceFixtureStore store, AcceptanceState state, JdbcTemplate jdbc,
            ActiveScopeReader scopes, GenerationReader generations) {
        this.store = store;
        this.state = state;
        this.jdbc = jdbc;
        this.scopes = scopes;
        this.generations = generations;
    }

    @GetMapping("/status")
    public Map<String, Object> status() {
        Map<String, Object> result = new LinkedHashMap<>();
        result.put("phase", state.phase());
        result.put("lastErrorClass", state.lastError());
        result.put("courses", store.allCourses().stream().map(course -> Map.of(
                "courseId", course.courseId().toString(), "name", course.name(),
                "published", course.published(), "category", course.categoryName(),
                "tags", store.tags(course.courseId()).stream().map(tag -> tag.tagName()).toList(),
                "firstPublishedAt", course.firstPublishedAt().toString())).toList());
        List<UUID> courseIds = store.courseIds();
        List<UUID> materialIds = store.materialIds();
        result.put("activeScopes", jdbc.query("""
                SELECT subject_kind, subject_id, candidate_id, attempt, model_generation, vector_dimensions, index_scope
                FROM search_active_scope
                WHERE (subject_kind = 'COURSE' AND subject_id IN (%s))
                   OR (subject_kind = 'MATERIAL' AND subject_id IN (%s))
                ORDER BY subject_kind, subject_id
                """.formatted(placeholders(courseIds), placeholders(materialIds)),
                (row, index) -> Map.of("kind", row.getString("subject_kind"),
                        "subjectId", row.getString("subject_id"), "candidateId", row.getString("candidate_id"),
                        "attempt", row.getLong("attempt"), "modelGeneration", row.getString("model_generation"),
                        "dimensions", row.getInt("vector_dimensions"), "indexScope", row.getString("index_scope")),
                arguments(courseIds, materialIds).toArray()));
        result.put("attempts", jdbc.query("""
                SELECT kind, subject_id, candidate_id, publication_epoch, attempt, status, outcome, index_scope
                FROM search_index_attempt
                WHERE (kind = 'COURSE' AND subject_id IN (%s))
                   OR (kind = 'MATERIAL' AND subject_id IN (%s))
                ORDER BY created_at, attempt
                """.formatted(placeholders(courseIds), placeholders(materialIds)),
                (row, index) -> Map.of("kind", row.getString("kind"),
                        "subjectId", row.getString("subject_id"), "candidateId", row.getString("candidate_id"),
                        "epoch", row.getLong("publication_epoch"), "attempt", row.getLong("attempt"),
                        "status", row.getString("status"), "outcome", String.valueOf(row.getString("outcome")),
                        "scope", String.valueOf(row.getString("index_scope"))),
                arguments(courseIds, materialIds).toArray()));
        generations.active().ifPresent(generation -> result.put("generation",
                Map.of("generation", generation.generation(), "dimensions", generation.dimensions(),
                        "indexName", generation.indexName())));
        return result;
    }

    private static String placeholders(List<UUID> ids) {
        return ids.isEmpty() ? "NULL" : String.join(",", java.util.Collections.nCopies(ids.size(), "?"));
    }

    private static List<Object> arguments(List<UUID> courseIds, List<UUID> materialIds) {
        List<Object> values = new ArrayList<>(courseIds);
        values.addAll(materialIds);
        return values;
    }
}
