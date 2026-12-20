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
import java.util.Optional;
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

    @Override
    public List<Evidence> restore(List<CandidateRef> refs) {
        if (refs == null) {
            throw new Unavailable("EVIDENCE_RESTORE_UNAVAILABLE",
                    "Evidence restoration requires candidate references");
        }
        if (refs.isEmpty()) {
            return List.of();
        }
        try {
            return restoreVerified(refs);
        } catch (Unavailable unavailable) {
            throw unavailable;
        } catch (RuntimeException failure) {
            throw new Unavailable("EVIDENCE_RESTORE_UNAVAILABLE", "Evidence restoration failed",
                    failure);
        }
    }

    private List<Evidence> restoreVerified(List<CandidateRef> refs) {
        Checked<IndexGeneration> generation = activeGeneration();
        if (generation.rejected()) {
            throw new Unavailable("EVIDENCE_RESTORE_UNAVAILABLE", generation.failure().reason());
        }
        List<Evidence> restored = new ArrayList<>(refs.size());
        for (CandidateRef ref : refs) {
            if (ref == null) {
                throw new Unavailable("EVIDENCE_SNAPSHOT_MISMATCH",
                        "A candidate reference is missing");
            }
            if (!generation.value().generation().equals(ref.modelGeneration())) {
                throw new Unavailable("EVIDENCE_SNAPSHOT_MISMATCH",
                        "Evidence snapshot model generation is no longer active");
            }
            Optional<EvidenceSnapshotStore.Row> found = snapshots.findMaterialSnapshot(
                    ref.materialId(), ref.materialVersionId(), ref.publicationEpoch(),
                    ref.modelGeneration(), ref.chunkKey());
            if (found == null || found.isEmpty()) {
                throw new Unavailable("EVIDENCE_SNAPSHOT_MISSING",
                        "A candidate reference has no PostgreSQL snapshot evidence");
            }
            EvidenceSnapshotStore.Row row = found.get();
            if (!matchesRestoredSnapshot(row, ref)) {
                throw new Unavailable("EVIDENCE_SNAPSHOT_MISMATCH",
                        "PostgreSQL snapshot identity does not match the candidate reference");
            }
            Locator locator = new Locator(row.locator().unitRef(), row.locator().start(),
                    row.locator().end());
            restored.add(new Evidence(ref.evidenceId(), row.materialId(), row.materialVersionId(),
                    row.materialFileId(), row.chunkKey(), ref.scopeKey(), ref.modelGeneration(),
                    ref.publicationEpoch(), row.sourceRevision(), locator, row.text(),
                    row.mediaRefs(), ref.rank(), row.title()));
        }
        return List.copyOf(restored);
    }

    private static boolean matchesRestoredSnapshot(EvidenceSnapshotStore.Row row,
            CandidateRef ref) {
        return row != null
                && Objects.equals(row.materialId(), ref.materialId())
                && Objects.equals(row.materialVersionId(), ref.materialVersionId())
                && Objects.equals(row.materialFileId(), ref.materialFileId())
                && Objects.equals(row.chunkKey(), ref.chunkKey())
                && row.sourceRevision() == ref.sourceRevision()
                && restoredMediaMatches(row.mediaRefs(), ref);
    }

    private static boolean restoredMediaMatches(List<MediaRef> mediaRefs, CandidateRef ref) {
        for (MediaRef media : mediaRefs) {
            if (media == null
                    || !Objects.equals(media.materialId(), ref.materialId())
                    || !Objects.equals(media.materialVersionId(), ref.materialVersionId())
                    || !Objects.equals(media.materialFileId(), ref.materialFileId())) {
                return false;
            }
        }
        return true;
    }

    private List<Evidence> searchVerified(Query query) {
        SearchSetup setup = setup(query);
        if (setup == null) {
            return List.of();
        }
        List<FusedHit> fused = fuse(projection.bm25(setup.generation().indexName(), setup.esQuery()),
                projection.knn(setup.generation().indexName(), setup.esQuery()));
        List<Evidence> evidence = new ArrayList<>();
        Set<String> identities = new HashSet<>();
        for (FusedHit candidate : fused) {
            if (evidence.size() >= query.limit()) {
                break;
            }
            Evidence resolved = resolveHit(candidate.hit(), setup, 0);
            if (!identities.add(resolved.evidenceId())) {
                continue;
            }
            evidence.add(withRank(resolved, evidence.size() + 1));
        }
        return List.copyOf(evidence);
    }

    @Override
    public ChannelResults searchByChannel(Query query) {
        Objects.requireNonNull(query, "query");
        try {
            SearchSetup setup = setup(query);
            if (setup == null) {
                return emptyChannels();
            }
            List<ChannelHit> keyword = resolveChannel(
                    projection.bm25(setup.generation().indexName(), setup.esQuery()), setup, query.limit());
            List<ChannelHit> semantic = resolveChannel(
                    projection.knn(setup.generation().indexName(), setup.esQuery()), setup, query.limit());
            return new ChannelResults(List.of(new RankedChannel(Channel.BM25, keyword),
                    new RankedChannel(Channel.KNN, semantic)));
        } catch (Unavailable unavailable) {
            throw unavailable;
        } catch (RuntimeException failure) {
            throw new Unavailable("EVIDENCE_SEARCH_UNAVAILABLE", "Evidence retrieval failed", failure);
        }
    }

    @Override
    public EmbeddingTarget activeEmbeddingTarget() {
        try {
            return generations.active()
                    .map(item -> new EmbeddingTarget(item.model(), item.dimensions(), item.generation()))
                    .orElse(null);
        } catch (RuntimeException failure) {
            return null;
        }
    }

    private static ChannelResults emptyChannels() {
        return new ChannelResults(List.of(new RankedChannel(Channel.BM25, List.of()),
                new RankedChannel(Channel.KNN, List.of())));
    }

    private SearchSetup setup(Query query) {
        IndexGeneration generation = generations.active().orElseThrow(() ->
                new Unavailable("EVIDENCE_SEARCH_UNAVAILABLE", "No active index generation"));
        List<MaterialScope> eligible = eligibleScopes(query.scope(), generation);
        if (eligible.isEmpty()) {
            return null;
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
        return new SearchSetup(generation, byMaterial, esQuery);
    }

    private List<ChannelHit> resolveChannel(List<SearchProjection.Hit> hits, SearchSetup setup,
            int limit) {
        if (hits == null) {
            throw new Unavailable("EVIDENCE_SEARCH_UNAVAILABLE",
                    "Evidence projection returned no result");
        }
        List<ChannelHit> resolved = new ArrayList<>();
        Set<String> seen = new HashSet<>();
        for (SearchProjection.Hit hit : hits) {
            if (resolved.size() >= limit) {
                break;
            }
            int rank = resolved.size() + 1;
            Evidence evidence = resolveHit(hit, setup, rank);
            if (seen.add(evidence.evidenceId())) {
                resolved.add(new ChannelHit(evidence, rank));
            }
        }
        return List.copyOf(resolved);
    }

    private Evidence resolveHit(SearchProjection.Hit hit, SearchSetup setup, int requestedRank) {
        if (hit == null) {
            throw new Unavailable("EVIDENCE_SCOPE_MISMATCH", "A projection hit is missing");
        }
        UUID materialId = uuid(hit.materialId(), "material ID");
        UUID materialVersionId = uuid(hit.materialVersionId(), "material version ID");
        MaterialScope scope = setup.byMaterial().get(materialId);
        if (scope == null || !scope.materialVersionId().equals(materialVersionId)) {
            throw new Unavailable("EVIDENCE_SCOPE_MISMATCH",
                    "A projection hit does not belong to the eligible active scope");
        }
        if (hit.chunkId() == null || hit.chunkId().isBlank()) {
            throw new Unavailable("EVIDENCE_SCOPE_MISMATCH", "A projection hit has no chunk key");
        }
        EvidenceSnapshotStore.Row row = snapshots.findMaterialSnapshot(scope.materialId(),
                scope.materialVersionId(), scope.publicationEpoch(), setup.generation().generation(),
                hit.chunkId()).orElseThrow(() -> new Unavailable("EVIDENCE_SNAPSHOT_MISSING",
                        "A verified projection hit has no PostgreSQL snapshot evidence"));
        if (!row.materialId().equals(materialId)
                || !row.materialVersionId().equals(materialVersionId)
                || !row.chunkKey().equals(hit.chunkId())) {
            throw new Unavailable("EVIDENCE_SNAPSHOT_MISMATCH",
                    "PostgreSQL snapshot identity does not match the verified projection hit");
        }
        String evidenceId = scope.scopeKey() + ":" + row.chunkKey();
        Locator locator = new Locator(row.locator().unitRef(), row.locator().start(), row.locator().end());
        return new Evidence(evidenceId, row.materialId(), row.materialVersionId(), row.materialFileId(),
                row.chunkKey(), scope.scopeKey(), setup.generation().generation(), scope.publicationEpoch(),
                row.sourceRevision(), locator, row.text(), row.mediaRefs(), Math.max(1, requestedRank),
                row.title());
    }

    private static Evidence withRank(Evidence evidence, int rank) {
        return new Evidence(evidence.evidenceId(), evidence.materialId(), evidence.materialVersionId(),
                evidence.materialFileId(), evidence.chunkKey(), evidence.scopeKey(),
                evidence.modelGeneration(), evidence.publicationEpoch(), evidence.sourceRevision(),
                evidence.locator(), evidence.text(), evidence.mediaRefs(), rank, evidence.title());
    }

    @Override
    public ValidationResult lockEvidenceInTx(Revalidation request) {
        Objects.requireNonNull(request, "request");
        List<Evidence> evidence = request.evidence();
        if (evidence.isEmpty()) {
            return ValidationResult.valid();
        }
        if (!(materials instanceof MaterialPorts.CourseActivation activation)) {
            return ValidationResult.unavailable("Evidence material locking is unavailable");
        }
        List<MaterialPorts.ActivationTarget> targets = lockTargets(evidence);
        if (targets.isEmpty()) {
            return ValidationResult.invalid("Evidence has no material identity");
        }
        return lockAndValidate(evidence, activation, targets);
    }

    private static List<MaterialPorts.ActivationTarget> lockTargets(List<Evidence> evidence) {
        return evidence.stream()
                .map(Evidence::materialId).filter(Objects::nonNull).distinct().sorted()
                .map(materialId -> new MaterialPorts.ActivationTarget(materialId, null, null))
                .toList();
    }

    private static ValidationResult lockAndValidate(List<Evidence> evidence,
            MaterialPorts.CourseActivation activation,
            List<MaterialPorts.ActivationTarget> targets) {
        Checked<List<MaterialPorts.ActivationEvidence>> locked = lockMaterials(activation, targets);
        if (locked.rejected()) {
            return locked.failure();
        }
        Checked<Map<UUID, MaterialPorts.ActivationEvidence>> byMaterial =
                collectLockedMaterials(locked.value());
        if (byMaterial.rejected()) {
            return byMaterial.failure();
        }
        return validateLockedEvidence(evidence, byMaterial.value());
    }

    private static Checked<List<MaterialPorts.ActivationEvidence>> lockMaterials(
            MaterialPorts.CourseActivation activation,
            List<MaterialPorts.ActivationTarget> targets) {
        Optional<List<MaterialPorts.ActivationEvidence>> locked;
        try {
            locked = activation.lockAndValidate(targets);
        } catch (RuntimeException failure) {
            return Checked.failed(ValidationResult.unavailable("Evidence material lock failed"));
        }
        if (locked == null) {
            return Checked.failed(ValidationResult.unavailable(
                    "Evidence material lock returned no result"));
        }
        if (locked.isEmpty()) {
            return Checked.failed(ValidationResult.invalid(
                    "Evidence material is no longer eligible"));
        }
        return Checked.ok(locked.get());
    }

    private static Checked<Map<UUID, MaterialPorts.ActivationEvidence>> collectLockedMaterials(
            List<MaterialPorts.ActivationEvidence> locked) {
        Map<UUID, MaterialPorts.ActivationEvidence> byMaterial = new HashMap<>();
        for (MaterialPorts.ActivationEvidence item : locked) {
            if (item == null || item.target() == null || item.material() == null
                    || item.fileId() == null || item.target().materialId() == null) {
                return Checked.failed(ValidationResult.unavailable(
                        "Evidence material lock is incomplete"));
            }
            if (byMaterial.put(item.target().materialId(), item) != null) {
                return Checked.failed(ValidationResult.unavailable(
                        "Evidence material lock is ambiguous"));
            }
        }
        return Checked.ok(byMaterial);
    }

    private static ValidationResult validateLockedEvidence(List<Evidence> evidence,
            Map<UUID, MaterialPorts.ActivationEvidence> byMaterial) {
        for (Evidence item : evidence) {
            if (!matchesLockedMaterial(item, byMaterial.get(item.materialId()))) {
                return ValidationResult.invalid("Evidence material version or file was replaced");
            }
            if (!mediaMatchesMaterial(item)) {
                return ValidationResult.invalid("Evidence media no longer matches its material file");
            }
        }
        return ValidationResult.valid();
    }

    private static boolean matchesLockedMaterial(Evidence item,
            MaterialPorts.ActivationEvidence current) {
        return current != null
                && item.materialVersionId().equals(current.material().materialVersionId())
                && Objects.equals(item.materialFileId(), current.fileId());
    }

    private static boolean mediaMatchesMaterial(Evidence item) {
        for (MediaRef media : item.mediaRefs()) {
            if (!item.materialId().equals(media.materialId())
                    || !item.materialVersionId().equals(media.materialVersionId())
                    || !Objects.equals(item.materialFileId(), media.materialFileId())) {
                return false;
            }
        }
        return true;
    }

    @Override
    public ValidationResult validateLockedEvidenceInTx(Revalidation request) {
        Objects.requireNonNull(request, "request");
        List<Evidence> evidence = request.evidence();
        if (evidence.isEmpty()) {
            return ValidationResult.valid();
        }
        Checked<IndexGeneration> generation = activeGeneration();
        if (generation.rejected()) {
            return generation.failure();
        }
        if (!allInGeneration(evidence, generation.value())) {
            return ValidationResult.invalid("Evidence belongs to a retired model generation");
        }
        Checked<Map<UUID, CoursePorts.BrowseCourse>> openCourses = openCourses();
        if (openCourses.rejected()) {
            return openCourses.failure();
        }
        Checked<List<CoursePorts.Binding>> bindings = eligibleBindings(request,
                openCourses.value());
        if (bindings.rejected()) {
            return bindings.failure();
        }
        Checked<Map<UUID, MaterialPorts.ActiveMaterial>> selected = eligibleMaterials(request,
                bindings.value());
        if (selected.rejected()) {
            return selected.failure();
        }
        Checked<Map<UUID, IndexExecutionStore.ActiveScope>> verified = resolveVerifiedScopes(
                selected.value(), generation.value());
        if (verified.rejected()) {
            return verified.failure();
        }
        return validateEvidenceSnapshots(evidence,
                new ScopeContext(generation.value(), selected.value(), verified.value()));
    }

    private Checked<IndexGeneration> activeGeneration() {
        try {
            Optional<IndexGeneration> active = generations.active();
            if (active == null || active.isEmpty()) {
                return Checked.failed(ValidationResult.unavailable("No active index generation"));
            }
            return Checked.ok(active.get());
        } catch (RuntimeException failure) {
            return Checked.failed(ValidationResult.unavailable(
                    "Active index generation is unavailable"));
        }
    }

    private static boolean allInGeneration(List<Evidence> evidence, IndexGeneration generation) {
        for (Evidence item : evidence) {
            if (!generation.generation().equals(item.modelGeneration())) {
                return false;
            }
        }
        return true;
    }

    private Checked<Map<UUID, CoursePorts.BrowseCourse>> openCourses() {
        Map<UUID, CoursePorts.BrowseCourse> openCourses;
        try {
            openCourses = eligibility.eligible(null, List.of());
        } catch (RuntimeException failure) {
            return Checked.failed(ValidationResult.unavailable(
                    "Evidence scope eligibility is unavailable"));
        }
        if (openCourses.isEmpty()) {
            return Checked.failed(ValidationResult.invalid(
                    "The evidence scope is no longer eligible"));
        }
        return Checked.ok(openCourses);
    }

    private Checked<List<CoursePorts.Binding>> eligibleBindings(Revalidation request,
            Map<UUID, CoursePorts.BrowseCourse> openCourses) {
        CoursePorts.ActiveProjection active;
        try {
            active = courses.activeProjection(List.copyOf(openCourses.keySet()), List.of());
        } catch (RuntimeException failure) {
            return Checked.failed(ValidationResult.unavailable(
                    "Evidence course bindings are unavailable"));
        }
        if (active == null) {
            return Checked.failed(ValidationResult.unavailable(
                    "Evidence course bindings returned no result"));
        }
        List<CoursePorts.Binding> bindings = new ArrayList<>();
        for (CoursePorts.Binding binding : active.sectionBindings()) {
            if (matchesOpenCourse(binding, openCourses)
                    && matchesRequestedSection(request.scope(), binding)) {
                bindings.add(binding);
            }
        }
        if (bindings.isEmpty()) {
            return Checked.failed(ValidationResult.invalid(
                    "Evidence course binding is no longer active"));
        }
        return Checked.ok(List.copyOf(bindings));
    }

    private Checked<Map<UUID, MaterialPorts.ActiveMaterial>> eligibleMaterials(
            Revalidation request, List<CoursePorts.Binding> bindings) {
        List<UUID> materialIds = bindings.stream().map(CoursePorts.Binding::materialId)
                .filter(Objects::nonNull).distinct().toList();
        Map<UUID, MaterialPorts.ActiveMaterial> current = new HashMap<>();
        try {
            List<MaterialPorts.ActiveMaterial> active = materials.activeProjection(materialIds);
            if (active == null) {
                return Checked.failed(ValidationResult.unavailable(
                        "Evidence material eligibility returned no result"));
            }
            for (MaterialPorts.ActiveMaterial material : active) {
                if (material != null) {
                    current.put(material.materialId(), material);
                }
            }
        } catch (RuntimeException failure) {
            return Checked.failed(ValidationResult.unavailable(
                    "Evidence material eligibility is unavailable"));
        }
        Map<UUID, MaterialPorts.ActiveMaterial> selected = new LinkedHashMap<>();
        for (CoursePorts.Binding binding : bindings) {
            selectMaterial(request.scope(), binding, current, selected);
        }
        if (selected.isEmpty()) {
            return Checked.failed(ValidationResult.invalid(
                    "Evidence material is no longer eligible"));
        }
        return Checked.ok(selected);
    }

    private Checked<Map<UUID, IndexExecutionStore.ActiveScope>> resolveVerifiedScopes(
            Map<UUID, MaterialPorts.ActiveMaterial> selected, IndexGeneration generation) {
        Map<UUID, ActiveScopeReader.ExpectedScope> expected = new LinkedHashMap<>();
        selected.forEach((materialId, material) -> expected.put(materialId,
                new ActiveScopeReader.ExpectedScope(material.materialVersionId(),
                        material.publicationEpoch())));
        Map<UUID, IndexExecutionStore.ActiveScope> verified;
        try {
            verified = scopes.verifiedScopes(PublicationPort.Kind.MATERIAL, expected);
        } catch (RuntimeException failure) {
            return Checked.failed(ValidationResult.unavailable(
                    "Evidence active scopes are unavailable"));
        }
        if (verified == null) {
            return Checked.failed(ValidationResult.unavailable(
                    "Evidence active scopes returned no result"));
        }
        for (Map.Entry<UUID, MaterialPorts.ActiveMaterial> entry : selected.entrySet()) {
            IndexExecutionStore.ActiveScope activeScope = verified.get(entry.getKey());
            if (!isVerifiedScope(activeScope, entry.getValue(), generation)) {
                return Checked.failed(ValidationResult.invalid(
                        "Evidence material has no verified active scope for the current generation"));
            }
        }
        return Checked.ok(verified);
    }

    private ValidationResult validateEvidenceSnapshots(List<Evidence> evidence,
            ScopeContext context) {
        for (Evidence item : evidence) {
            if (!matchesLockedScope(item, context.selected(), context.verified())) {
                return ValidationResult.invalid(
                        "Evidence material version, file or scope generation changed");
            }
            Checked<EvidenceSnapshotStore.Row> snapshot = snapshotFor(item, context.generation());
            if (snapshot.rejected()) {
                return snapshot.failure();
            }
            if (!matchesSnapshot(snapshot.value(), item)) {
                return ValidationResult.invalid("Evidence snapshot identity no longer matches");
            }
        }
        return ValidationResult.valid();
    }

    private static boolean matchesLockedScope(Evidence item,
            Map<UUID, MaterialPorts.ActiveMaterial> selected,
            Map<UUID, IndexExecutionStore.ActiveScope> verified) {
        MaterialPorts.ActiveMaterial material = selected.get(item.materialId());
        IndexExecutionStore.ActiveScope activeScope = verified.get(item.materialId());
        return material != null && activeScope != null
                && material.materialVersionId().equals(item.materialVersionId())
                && activeScope.indexScope().equals(item.scopeKey())
                && activeScope.publicationEpoch() == item.publicationEpoch();
    }

    private Checked<EvidenceSnapshotStore.Row> snapshotFor(Evidence item,
            IndexGeneration generation) {
        Optional<EvidenceSnapshotStore.Row> snapshot;
        try {
            snapshot = snapshots.findMaterialSnapshot(item.materialId(), item.materialVersionId(),
                    item.publicationEpoch(), generation.generation(), item.chunkKey());
        } catch (RuntimeException failure) {
            return Checked.failed(ValidationResult.unavailable("Evidence snapshot is unavailable"));
        }
        if (snapshot == null || snapshot.isEmpty()) {
            return Checked.failed(ValidationResult.invalid(
                    "Evidence snapshot is no longer active"));
        }
        return Checked.ok(snapshot.get());
    }

    private static boolean matchesSnapshot(EvidenceSnapshotStore.Row row, Evidence item) {
        return row.materialId().equals(item.materialId())
                && row.materialVersionId().equals(item.materialVersionId())
                && Objects.equals(row.materialFileId(), item.materialFileId())
                && row.sourceRevision() == item.sourceRevision()
                && row.chunkKey().equals(item.chunkKey())
                && row.locator().equals(item.locator())
                && Objects.equals(row.text(), item.text())
                && containsSentMedia(row.mediaRefs(), item.mediaRefs(), item);
    }

    private static boolean containsSentMedia(List<MediaRef> current, List<MediaRef> sent,
            Evidence item) {
        for (MediaRef ref : sent) {
            if (ref == null
                    || !item.materialId().equals(ref.materialId())
                    || !item.materialVersionId().equals(ref.materialVersionId())
                    || !Objects.equals(item.materialFileId(), ref.materialFileId())) {
                return false;
            }
            boolean found = false;
            for (MediaRef value : current) {
                if (value != null && value.mediaId().equals(ref.mediaId())
                        && Objects.equals(value.materialId(), ref.materialId())
                        && Objects.equals(value.materialVersionId(), ref.materialVersionId())
                        && Objects.equals(value.materialFileId(), ref.materialFileId())
                        && Objects.equals(value.mediaType(), ref.mediaType())) {
                    found = true;
                    break;
                }
            }
            if (!found) {
                return false;
            }
        }
        return true;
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

    private record SearchSetup(IndexGeneration generation, Map<UUID, MaterialScope> byMaterial,
            SearchProjection.Query esQuery) { }

    private record ScopeContext(IndexGeneration generation,
            Map<UUID, MaterialPorts.ActiveMaterial> selected,
            Map<UUID, IndexExecutionStore.ActiveScope> verified) { }

    private record Checked<T>(T value, ValidationResult failure) {
        private static <T> Checked<T> ok(T value) {
            return new Checked<>(value, null);
        }

        private static <T> Checked<T> failed(ValidationResult failure) {
            return new Checked<>(null, failure);
        }

        private boolean rejected() {
            return failure != null;
        }
    }
}
