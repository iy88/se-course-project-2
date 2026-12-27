package io.github.iy88.project2.search.query;

import io.github.iy88.project2.contracts.course.CoursePorts;
import io.github.iy88.project2.contracts.course.EvidenceSearchPort;
import io.github.iy88.project2.contracts.course.EvidenceSearchPort.SectionPassage;
import io.github.iy88.project2.contracts.course.EvidenceSearchPort.SectionRef;
import io.github.iy88.project2.contracts.course.PublicationPort;
import io.github.iy88.project2.search.SearchProjection;
import io.github.iy88.project2.search.evidence.EvidenceSnapshotStore;
import io.github.iy88.project2.search.index.ActiveScopeReader;
import io.github.iy88.project2.search.index.IndexGeneration;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Set;
import java.util.UUID;

/** Course document hits share the QA ranking budget but have no material file identity. */
record CoursePassageSearch(CoursePorts courses, SearchProjection projection,
        ActiveScopeReader scopes, EvidenceSnapshotStore snapshots) {
    private static final Set<String> COURSE = Set.of("COURSE_METADATA", "COURSE_OUTLINE", "SECTION_BODY");
    private static final Set<String> SECTION = Set.of("SECTION_BODY");

    private record Target(EvidenceSearchPort.Scope scope, CoursePorts.ActiveCourse active,
            String generation, String key) {
        Set<String> kinds() {
            return scope.sectionId() == null ? COURSE : SECTION;
        }

        SectionRef ref(UUID section, String kind, String chunk) {
            if (!kinds().contains(kind) || scope.sectionId() != null && !scope.sectionId().equals(section)
                    || "COURSE_METADATA".equals(kind) != (section == null)) {
                throw mismatch();
            }
            return new SectionRef(active.courseId(), active.contentId(), section, kind,
                    active.publicationEpoch(), generation, key, chunk);
        }

        boolean matches(SectionRef ref) {
            return ref.equals(ref(ref.sectionId(), ref.kind(), ref.chunkKey()));
        }
    }

    private Target target(EvidenceSearchPort.Scope scope, IndexGeneration generation) {
        UUID course = scope.courseId();
        if (course == null || scope.materialVersionId() != null && scope.sectionId() == null) {
            return null;
        }
        var active = courses.activeProjection(List.of(course), List.of()).courses().stream()
                .filter(item -> course.equals(item.courseId())).findFirst().orElse(null);
        if (active == null) {
            return null;
        }
        var expected = new ActiveScopeReader.ExpectedScope(active.contentId(), active.publicationEpoch());
        var index = scopes.verifiedScopes(PublicationPort.Kind.COURSE, Map.of(course, expected)).get(course);
        if (index == null || !active.contentId().equals(index.candidateId())
                || active.publicationEpoch() != index.publicationEpoch()
                || !generation.generation().equals(index.modelGeneration())
                || generation.dimensions() != index.vectorDimensions()) {
            throw mismatch();
        }
        return new Target(scope, active, generation.generation(), index.indexScope());
    }

    List<EvidenceSearchPort.SectionChannel> search(EvidenceSearchPort.Query query, IndexGeneration generation) {
        Target target = target(query.scope(), generation);
        if (target == null) {
            return List.of();
        }
        var filter = new SearchProjection.Query(target.kinds(), List.of(target.key()), target.generation(),
                query.text(), query.queryVector(), query.limit(), Math.max(40, query.limit() * 2),
                Objects.toString(query.scope().sectionId(), null));
        Map<SectionRef, SectionPassage> resolved = new HashMap<>();
        return List.of(channel(target, EvidenceSearchPort.Channel.BM25,
                projection.bm25(generation.indexName(), filter), resolved),
                channel(target, EvidenceSearchPort.Channel.KNN,
                        projection.knn(generation.indexName(), filter), resolved));
    }

    private EvidenceSearchPort.SectionChannel channel(Target target, EvidenceSearchPort.Channel channel,
            List<SearchProjection.Hit> hits, Map<SectionRef, SectionPassage> resolved) {
        var refs = hits.stream().map(hit -> {
            if (!target.active().courseId().toString().equals(hit.courseId())
                    || !target.active().contentId().toString().equals(hit.contentId())) {
                throw mismatch();
            }
            UUID section = hit.sectionId() == null ? null : UUID.fromString(hit.sectionId());
            return target.ref(section, hit.documentKind(), hit.chunkId());
        }).distinct().toList();
        var missing = refs.stream().filter(ref -> !resolved.containsKey(ref)).toList();
        resolved.putAll(snapshots.sectionSnapshots(missing));
        return new EvidenceSearchPort.SectionChannel(channel, ordered(refs, resolved));
    }

    List<SectionPassage> restore(EvidenceSearchPort.Scope scope, List<SectionRef> refs, IndexGeneration generation) {
        if (!current(scope, refs, generation)) {
            throw mismatch();
        }
        return ordered(refs, snapshots.sectionSnapshots(refs));
    }

    boolean current(EvidenceSearchPort.Scope scope, List<SectionRef> refs, IndexGeneration generation) {
        Target target = target(scope, generation);
        return target != null && refs.stream().allMatch(target::matches);
    }

    private static List<SectionPassage> ordered(List<SectionRef> refs, Map<SectionRef, SectionPassage> rows) {
        return refs.stream().map(ref -> {
            var row = rows.get(ref);
            if (row == null || !ref.equals(row.ref())) {
                throw mismatch();
            }
            return row;
        }).toList();
    }

    private static EvidenceSearchPort.Unavailable mismatch() {
        return new EvidenceSearchPort.Unavailable("EVIDENCE_SNAPSHOT_MISMATCH",
                "Course passage does not match the published scope");
    }
}
