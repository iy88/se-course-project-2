package io.github.iy88.project2.acceptance;

import io.github.iy88.project2.contracts.course.CoursePorts;
import io.github.iy88.project2.contracts.course.PublicationPort;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.List;
import java.util.UUID;

// TODO(#78): Remove this temporary adapter when the course slice supplies its production
// CoursePorts implementation and can expose the same frozen candidate to integration tests.
/** Test-only CoursePorts backed by the unique acceptance fixture tables. */
public final class AcceptanceCoursePorts implements CoursePorts {
    private final AcceptanceFixtureStore store;

    public AcceptanceCoursePorts(AcceptanceFixtureStore store) {
        this.store = store;
    }

    @Override
    public FrozenCourse frozenForIndex(PublicationPort.ExecutionKey execution) {
        var candidate = execution.candidate();
        var course = store.course(candidate.subjectId());
        if (!course.contentId().equals(candidate.candidateId())
                || course.publicationEpoch() != candidate.publicationEpoch()
                || !course.published()) {
            throw new IllegalArgumentException("No frozen published course matches the attempt");
        }
        List<IndexSection> sections = store.sections(course.contentId()).stream()
                .map(section -> new IndexSection(section.chapterId(), section.chapterTitle(), section.sectionId(),
                        section.sectionTitle(), section.body())).toList();
        return new FrozenCourse(new ActiveCourseIdentity(course.courseId(), course.contentId(),
                course.publicationEpoch()), course.name(), course.intro(), 1, store.courseDigest(course), null,
                sections);
    }

    @Override
    public ActiveProjection activeProjection(List<UUID> courseIds, List<UUID> materialIds) {
        List<CoursePorts.ActiveCourse> courses = new ArrayList<>();
        List<CoursePorts.Binding> bindings = new ArrayList<>();
        List<CoursePorts.DirectoryEntry> categories = new ArrayList<>();
        List<CoursePorts.DirectoryEntry> tags = new ArrayList<>();
        for (var course : store.courses(true)) {
            if (!courseIds.isEmpty() && !courseIds.contains(course.courseId())) {
                continue;
            }
            var tagRows = store.tags(course.courseId());
            courses.add(new ActiveCourse(course.courseId(), course.contentId(), course.publicationEpoch(),
                    course.firstPublishedAt(), course.categoryId(), tagRows.stream().map(AcceptanceFixtureStore.TagRow::tagId).toList()));
            categories.add(new DirectoryEntry(course.categoryId(), course.categoryName()));
            for (var tag : tagRows) {
                tags.add(new DirectoryEntry(tag.tagId(), tag.tagName()));
            }
            for (var binding : store.bindings()) {
                if (!binding.courseId().equals(course.courseId())
                        || !binding.contentId().equals(course.contentId())
                        || (!materialIds.isEmpty() && !materialIds.contains(binding.materialId()))) {
                    continue;
                }
                bindings.add(new Binding(binding.bindingId(),
                        new SectionContext(binding.courseId(), binding.contentId(), binding.sectionId()),
                        binding.materialId()));
            }
        }
        return new ActiveProjection(courses, bindings, distinct(categories), distinct(tags));
    }

    @Override
    public BrowsePage browse(BrowseFilter filter) {
        var courses = store.courses(true).stream()
                .filter(course -> filter.categoryId() == null || filter.categoryId().equals(course.categoryId()))
                .filter(course -> filter.tagIds() == null || filter.tagIds().isEmpty()
                        || store.tags(course.courseId()).stream().anyMatch(tag -> filter.tagIds().contains(tag.tagId())))
                .sorted(Comparator.comparing(AcceptanceFixtureStore.CourseRow::firstPublishedAt).reversed()
                        .thenComparing(course -> course.courseId().toString()))
                .toList();
        int offset = filter.cursor() == null ? 0 : Integer.parseInt(filter.cursor());
        int end = Math.min(courses.size(), offset + filter.limit());
        List<BrowseCourse> items = courses.subList(offset, end).stream().map(course -> new BrowseCourse(
                new ActiveCourse(course.courseId(), course.contentId(), course.publicationEpoch(),
                        course.firstPublishedAt(), course.categoryId(),
                        store.tags(course.courseId()).stream().map(AcceptanceFixtureStore.TagRow::tagId).toList()),
                course.name(), course.intro(), null)).toList();
        return new BrowsePage(items, end < courses.size() ? Integer.toString(end) : null);
    }

    private static List<DirectoryEntry> distinct(List<DirectoryEntry> entries) {
        List<DirectoryEntry> result = new ArrayList<>();
        for (var entry : entries) {
            if (result.stream().noneMatch(value -> value.id().equals(entry.id()))) {
                result.add(entry);
            }
        }
        return result;
    }

    @Override
    public SectionReference resolveReference(Subject viewer, SectionContext section, UUID referenceId) {
        throw new UnsupportedOperationException("Acceptance fixture has no reference resolution");
    }

    @Override
    public void requireDraftAccess(Subject viewer, DraftAccessContext draft) {
        throw new UnsupportedOperationException("Acceptance fixture has no authoring draft");
    }

    @Override
    public SectionReference resolveDraftReference(Subject viewer, DraftAccessContext draft, UUID sectionId,
            UUID referenceId) {
        throw new UnsupportedOperationException("Acceptance fixture has no draft references");
    }

    @Override
    public TakedownImpact takedownImpact(UUID materialId, UUID materialVersionId) {
        throw new UnsupportedOperationException("Acceptance fixture has no takedown workflow");
    }

    @Override
    public TakedownImpact recheckAndApplyTakedown(UUID materialId, UUID materialVersionId,
            String expectedFingerprint) {
        throw new UnsupportedOperationException("Acceptance fixture has no takedown workflow");
    }

}
