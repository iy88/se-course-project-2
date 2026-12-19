package io.github.iy88.project2.search.query;

import io.github.iy88.project2.contracts.course.CoursePorts;
import io.github.iy88.project2.contracts.course.EvidenceSearchPort;
import io.github.iy88.project2.contracts.course.MaterialPorts;
import io.github.iy88.project2.contracts.course.PublicationPort;
import io.github.iy88.project2.search.SearchProjection;
import io.github.iy88.project2.search.evidence.EvidenceSnapshotStore;
import io.github.iy88.project2.search.index.ActiveScopeReader;
import io.github.iy88.project2.search.index.GenerationReader;
import io.github.iy88.project2.search.index.IndexExecutionStore;
import io.github.iy88.project2.search.index.IndexGeneration;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.HashMap;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Set;
import java.util.UUID;

/**
 * Reuses the I02 BM25 and kNN projections for fine-grained QA evidence. Elasticsearch is queried only
 * for hit identity and score; text, locator and media relations come from the PostgreSQL snapshot
 * under the same active scope and generation.
 */
public final class EvidenceSearchService implements EvidenceSearchPort {
    private static final int RRF_K = 60;
    private static final Set<String> MATERIAL_DOCUMENT_KINDS = Set.of("MATERIAL");
    private final CoursePorts courses;
    private final MaterialPorts materials;
    private final SearchProjection projection;
    private final GenerationReader generations;
    private final ActiveScopeReader scopes;
    private final EvidenceSnapshotStore snapshots;
    private final CourseEligibility eligibility;

    public EvidenceSearchService(CoursePorts courses, MaterialPorts materials, SearchProjection projection,
            GenerationReader generations, ActiveScopeReader scopes, EvidenceSnapshotStore snapshots) {
        this.courses = Objects.requireNonNull(courses, "courses");
        this.materials = Objects.requireNonNull(materials, "materials");
        this.projection = Objects.requireNonNull(projection, "projection");
        this.generations = Objects.requireNonNull(generations, "generations");
        this.scopes = Objects.requireNonNull(scopes, "scopes");
        this.snapshots = Objects.requireNonNull(snapshots, "snapshots");
        this.eligibility = new CourseEligibility(courses, materials);
    }

    @Override
    public List<Evidence> search(Query query) {
        Objects.requireNonNull(query, "query");
        try {
            return searchVerified(query);
        } catch (Unavailable unavailable) {
            throw unavailable;
        } catch (RuntimeException failure) {
            throw new Unavailable("EVIDENCE_SEARCH_UNAVAILABLE", "Evidence retrieval failed", failure);
        }
    }

    private List<Evidence> searchVerified(Query query) {
        IndexGeneration generation = generations.active().orElseThrow(() ->
                new Unavailable("EVIDENCE_SEARCH_UNAVAILABLE", "No active index generation"));
        List<MaterialScope> eligible = eligibleScopes(query.scope(), generation);
        if (eligible.isEmpty()) {
            return List.of();
        }
        Map<UUID, MaterialScope> byMaterial = new LinkedHashMap<>();
        for (MaterialScope scope : eligible) {
            byMaterial.put(scope.materialId(), scope);
        }
        List<String> scopeKeys = eligible.stream().map(MaterialScope::scopeKey).distinct().toList();
        int projectionLimit = Math.max(query.limit() * 4, 20);
        int candidates = Math.max(projectionLimit * 2, 40);
        SearchProjection.Query esQuery = new SearchProjection.Query(MATERIAL_DOCUMENT_KINDS, scopeKeys,
                generation.generation(), query.text(), query.queryVector(), projectionLimit, candidates);
        List<SearchProjection.Hit> keyword = projection.bm25(generation.indexName(), esQuery);
        List<SearchProjection.Hit> semantic = projection.knn(generation.indexName(), esQuery);
        List<FusedHit> fused = fuse(keyword, semantic);
        List<Evidence> evidence = new ArrayList<>();
        Set<String> identities = new HashSet<>();
        for (FusedHit candidate : fused) {
            if (evidence.size() >= query.limit()) {
                break;
            }
            SearchProjection.Hit hit = candidate.hit();
            UUID materialId = uuid(hit.materialId(), "material ID");
            UUID materialVersionId = uuid(hit.materialVersionId(), "material version ID");
            MaterialScope scope = byMaterial.get(materialId);
            if (scope == null || !scope.materialVersionId().equals(materialVersionId)) {
                throw new Unavailable("EVIDENCE_SCOPE_MISMATCH",
                        "A projection hit does not belong to the eligible active scope");
            }
            if (hit.chunkId() == null || hit.chunkId().isBlank()) {
                throw new Unavailable("EVIDENCE_SCOPE_MISMATCH", "A projection hit has no chunk key");
            }
            EvidenceSnapshotStore.Row row = snapshots.findMaterialSnapshot(scope.materialId(),
                    scope.materialVersionId(), scope.publicationEpoch(), generation.generation(),
                    hit.chunkId()).orElseThrow(() -> new Unavailable("EVIDENCE_SNAPSHOT_MISSING",
                            "A verified projection hit has no PostgreSQL snapshot evidence"));
            if (!row.materialId().equals(materialId)
                    || !row.materialVersionId().equals(materialVersionId)
                    || !row.chunkKey().equals(hit.chunkId())) {
                throw new Unavailable("EVIDENCE_SNAPSHOT_MISMATCH",
                        "PostgreSQL snapshot identity does not match the verified projection hit");
            }
            String evidenceId = scope.scopeKey() + ":" + row.chunkKey();
            if (!identities.add(evidenceId)) {
                continue;
            }
            Locator locator = new Locator(row.locator().unitRef(), row.locator().start(), row.locator().end());
            evidence.add(new Evidence(evidenceId, row.materialId(), row.materialVersionId(),
                    row.materialFileId(), row.chunkKey(), scope.scopeKey(), generation.generation(),
                    scope.publicationEpoch(), row.sourceRevision(), locator, row.text(), row.mediaRefs(),
                    evidence.size() + 1, row.title()));
        }
        return List.copyOf(evidence);
    }

    private List<MaterialScope> eligibleScopes(Scope requested, IndexGeneration generation) {
        Map<UUID, CoursePorts.BrowseCourse> openCourses = eligibility.eligible(null, List.of());
        if (openCourses.isEmpty()) {
            return emptyOrReject(requested);
        }
        List<CoursePorts.Binding> bindings = activeBindings(requested, openCourses);
        if (bindings.isEmpty()) {
            return emptyOrReject(requested);
        }
        Map<UUID, MaterialPorts.ActiveMaterial> selected = selectedMaterials(requested, bindings);
        if (selected.isEmpty()) {
            return emptyOrReject(requested);
        }
        return verifiedScopes(selected, generation);
    }

    private static List<MaterialScope> emptyOrReject(Scope requested) {
        if (requested.materialVersionId() != null) {
            throw new Unavailable("EVIDENCE_SCOPE_EMPTY", "The requested material is not eligible");
        }
        return List.of();
    }

    private List<CoursePorts.Binding> activeBindings(Scope requested,
            Map<UUID, CoursePorts.BrowseCourse> openCourses) {
        CoursePorts.ActiveProjection active = courses.activeProjection(List.copyOf(openCourses.keySet()),
                List.of());
        List<CoursePorts.Binding> bindings = new ArrayList<>();
        for (CoursePorts.Binding binding : active.sectionBindings()) {
            if (matchesOpenCourse(binding, openCourses) && matchesRequestedSection(requested, binding)) {
                bindings.add(binding);
            }
        }
        return List.copyOf(bindings);
    }

    private static boolean matchesOpenCourse(CoursePorts.Binding binding,
            Map<UUID, CoursePorts.BrowseCourse> openCourses) {
        CoursePorts.BrowseCourse course = openCourses.get(binding.section().courseId());
        return course != null
                && course.active().contentId().equals(binding.section().contentId());
    }

    private static boolean matchesRequestedSection(Scope requested, CoursePorts.Binding binding) {
        return (requested.courseId() == null || requested.courseId().equals(binding.section().courseId()))
                && (requested.sectionId() == null
                        || requested.sectionId().equals(binding.section().sectionId()));
    }

    private Map<UUID, MaterialPorts.ActiveMaterial> selectedMaterials(Scope requested,
            List<CoursePorts.Binding> bindings) {
        List<UUID> materialIds = bindings.stream().map(CoursePorts.Binding::materialId).distinct().toList();
        Map<UUID, MaterialPorts.ActiveMaterial> current = new HashMap<>();
        for (MaterialPorts.ActiveMaterial material : materials.activeProjection(materialIds)) {
            current.put(material.materialId(), material);
        }
        Map<UUID, MaterialPorts.ActiveMaterial> selected = new LinkedHashMap<>();
        for (CoursePorts.Binding binding : bindings) {
            selectMaterial(requested, binding, current, selected);
        }
        return selected;
    }

    private static void selectMaterial(Scope requested, CoursePorts.Binding binding,
            Map<UUID, MaterialPorts.ActiveMaterial> current,
            Map<UUID, MaterialPorts.ActiveMaterial> selected) {
        MaterialPorts.ActiveMaterial material = current.get(binding.materialId());
        if (material == null) {
            return;
        }
        if (requested.materialVersionId() != null
                && !requested.materialVersionId().equals(material.materialVersionId())) {
            return;
        }
        selected.putIfAbsent(material.materialId(), material);
    }

    private List<MaterialScope> verifiedScopes(
            Map<UUID, MaterialPorts.ActiveMaterial> selected, IndexGeneration generation) {
        Map<UUID, ActiveScopeReader.ExpectedScope> expected = new LinkedHashMap<>();
        selected.forEach((materialId, material) -> expected.put(materialId,
                new ActiveScopeReader.ExpectedScope(material.materialVersionId(),
                        material.publicationEpoch())));
        Map<UUID, IndexExecutionStore.ActiveScope> verified = scopes.verifiedScopes(
                PublicationPort.Kind.MATERIAL, expected);
        List<MaterialScope> result = new ArrayList<>();
        for (Map.Entry<UUID, MaterialPorts.ActiveMaterial> entry : selected.entrySet()) {
            MaterialPorts.ActiveMaterial material = entry.getValue();
            IndexExecutionStore.ActiveScope activeScope = verified.get(entry.getKey());
            if (!isVerifiedScope(activeScope, material, generation)) {
                throw new Unavailable("EVIDENCE_SCOPE_INCOMPLETE",
                        "An eligible material has no verified active scope for the current generation");
            }
            result.add(new MaterialScope(material.materialId(), material.materialVersionId(),
                    material.publicationEpoch(), activeScope.indexScope()));
        }
        return List.copyOf(result);
    }

    private static boolean isVerifiedScope(IndexExecutionStore.ActiveScope activeScope,
            MaterialPorts.ActiveMaterial material, IndexGeneration generation) {
        return activeScope != null
                && activeScope.candidateId().equals(material.materialVersionId())
                && activeScope.publicationEpoch() == material.publicationEpoch()
                && activeScope.modelGeneration().equals(generation.generation())
                && activeScope.vectorDimensions() == generation.dimensions();
    }

    private static List<FusedHit> fuse(List<SearchProjection.Hit> keyword,
            List<SearchProjection.Hit> semantic) {
        Map<String, SearchProjection.Hit> hits = new LinkedHashMap<>();
        Map<String, Double> scores = new HashMap<>();
        addLeg(keyword, hits, scores);
        addLeg(semantic, hits, scores);
        return scores.entrySet().stream()
                .sorted(Comparator.comparingDouble((Map.Entry<String, Double> entry) ->
                        entry.getValue()).reversed().thenComparing(Map.Entry::getKey))
                .map(entry -> new FusedHit(hits.get(entry.getKey()), entry.getValue()))
                .toList();
    }

    private static void addLeg(List<SearchProjection.Hit> leg, Map<String, SearchProjection.Hit> hits,
            Map<String, Double> scores) {
        Set<String> seen = new HashSet<>();
        int rank = 0;
        for (SearchProjection.Hit hit : leg) {
            String key = hitKey(hit);
            if (key == null || !seen.add(key)) {
                continue;
            }
            rank++;
            hits.putIfAbsent(key, hit);
            scores.merge(key, 1.0 / (RRF_K + rank), Double::sum);
        }
    }

    private static String hitKey(SearchProjection.Hit hit) {
        if (hit == null) {
            return null;
        }
        if (hit.documentId() != null && !hit.documentId().isBlank()) {
            return hit.documentId();
        }
        if (hit.chunkId() == null || hit.chunkId().isBlank()) {
            return null;
        }
        return String.valueOf(hit.materialId()) + ":" + String.valueOf(hit.materialVersionId()) + ":"
                + hit.chunkId();
    }

    private static UUID uuid(String value, String label) {
        UUID parsed = optionalUuid(value);
        if (parsed == null) {
            throw new Unavailable("EVIDENCE_SCOPE_MISMATCH", "A projection hit has no valid " + label);
        }
        return parsed;
    }

    private static UUID optionalUuid(String value) {
        if (value == null || value.isBlank()) {
            return null;
        }
        try {
            return UUID.fromString(value);
        } catch (IllegalArgumentException invalid) {
            return null;
        }
    }

    private record MaterialScope(UUID materialId, UUID materialVersionId, long publicationEpoch,
            String scopeKey) { }

    private record FusedHit(SearchProjection.Hit hit, double score) { }
}
