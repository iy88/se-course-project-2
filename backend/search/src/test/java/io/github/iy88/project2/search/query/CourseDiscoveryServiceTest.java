package io.github.iy88.project2.search.query;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import io.github.iy88.project2.contracts.course.CoursePorts;
import io.github.iy88.project2.contracts.course.LearningPorts;
import java.nio.charset.StandardCharsets;
import java.time.Instant;
import java.util.List;
import java.util.UUID;
import org.junit.jupiter.api.Test;

class CourseDiscoveryServiceTest {
    private static final Instant BASE = Instant.parse("2026-12-01T00:00:00Z");
    private static final UUID CATEGORY = UUID.randomUUID();

    @Test
    void listsOnlyCategoriesThatHaveAnActiveCourse() {
        var courses = new FakeCourses(List.of(entry("A", BASE, CATEGORY), entry("B", BASE.plusSeconds(1), null)));
        var categories = new CourseDiscoveryService(courses, emptyCounts()).categories();
        assertThat(categories.items()).extracting(SearchDtos.CourseCategory::categoryId).containsExactly(CATEGORY);
        assertThat(categories.items().getFirst().name()).isEqualTo("计算机");
    }

    @Test
    void sortsByFirstPublicationAndStableCourseIdAndKeepsTheLimit() {
        var late = entry("late", BASE.plusSeconds(5), CATEGORY);
        var earlyA = entry("early-a", BASE, CATEGORY);
        var earlyB = entry("early-b", BASE, CATEGORY);
        var page = new CourseDiscoveryService(new FakeCourses(List.of(late, earlyB, earlyA)), emptyCounts())
                .discover(CATEGORY, 2);
        assertThat(page.items()).extracting(SearchDtos.CourseDiscoveryItem::name)
                .containsExactly("late", "early-a");
    }

    @Test
    void keepsAnAuthoritativeZeroAndOmitsAnUnknownCount() {
        var zero = entry("zero", BASE, CATEGORY);
        var unknown = entry("unknown", BASE.plusSeconds(1), CATEGORY);
        LearningPorts.CourseCounts counts = ids -> new LearningPorts.Counts(Instant.now(),
                List.of(new LearningPorts.Count(zero.active().courseId(), 0)));
        var page = new CourseDiscoveryService(new FakeCourses(List.of(zero, unknown)), counts)
                .discover(CATEGORY, 5);
        assertThat(page.items()).filteredOn(item -> item.name().equals("zero"))
                .singleElement().satisfies(item -> assertThat(item.accessSummary().studentCount()).isZero());
        assertThat(page.items()).filteredOn(item -> item.name().equals("unknown"))
                .singleElement().satisfies(item -> assertThat(item.accessSummary()).isNull());
    }

    @Test
    void failsWhenStatisticsAreUnavailable() {
        var course = entry("A", BASE, CATEGORY);
        LearningPorts.CourseCounts counts = ids -> {
            throw new IllegalStateException("statistics unavailable");
        };
        assertThatThrownBy(() -> new CourseDiscoveryService(new FakeCourses(List.of(course)), counts)
                .discover(CATEGORY, 5)).isInstanceOf(SearchExceptions.DiscoveryUnavailable.class);
    }

    @Test
    void browseFailureIsReportedRatherThanAnEmptyResult() {
        var courses = new FakeCourses(List.of()) {
            @Override
            public BrowsePage browse(BrowseFilter filter) {
                throw new IllegalStateException("database unavailable");
            }
        };
        assertThatThrownBy(() -> new CourseDiscoveryService(courses, emptyCounts()).discover(CATEGORY, 4))
                .isInstanceOf(SearchExceptions.DiscoveryUnavailable.class);
    }

    private static LearningPorts.CourseCounts emptyCounts() {
        return ids -> new LearningPorts.Counts(Instant.now(), List.of());
    }

    private static Entry entry(String name, Instant firstPublishedAt, UUID categoryId) {
        UUID courseId = UUID.nameUUIDFromBytes(name.getBytes(StandardCharsets.UTF_8));
        return new Entry(name, new CoursePorts.ActiveCourse(courseId, UUID.randomUUID(), 1, firstPublishedAt,
                categoryId, List.of()));
    }

    private record Entry(String name, CoursePorts.ActiveCourse active) { }

    private static class FakeCourses implements CoursePorts {
        private final List<Entry> courses;

        private FakeCourses(List<Entry> courses) {
            this.courses = courses;
        }

        @Override
        public BrowsePage browse(BrowseFilter filter) {
            List<BrowseCourse> items = courses.stream()
                    .filter(course -> filter.categoryId() == null
                            || filter.categoryId().equals(course.active().categoryId()))
                    .map(course -> new BrowseCourse(course.active(), course.name(), "简介", null))
                    .toList();
            return new BrowsePage(items, null);
        }

        @Override
        public ActiveProjection activeProjection(List<UUID> courseIds, List<UUID> materialIds) {
            List<ActiveCourse> selected = courses.stream().map(Entry::active)
                    .filter(course -> courseIds.isEmpty() || courseIds.contains(course.courseId())).toList();
            return new ActiveProjection(selected, List.of(),
                    List.of(new DirectoryEntry(CATEGORY, "计算机")), List.of());
        }

        @Override
        public FrozenCourse frozenForIndex(
                io.github.iy88.project2.contracts.course.PublicationPort.ExecutionKey execution) {
            throw new UnsupportedOperationException();
        }

        @Override
        public SectionReference resolveReference(Subject viewer, SectionContext section, UUID referenceId) {
            throw new UnsupportedOperationException();
        }

        @Override
        public void requireDraftAccess(Subject viewer, DraftAccessContext draft) {
            throw new UnsupportedOperationException();
        }

        @Override
        public SectionReference resolveDraftReference(Subject viewer, DraftAccessContext draft, UUID sectionId,
                UUID referenceId) {
            throw new UnsupportedOperationException();
        }

        @Override
        public TakedownImpact takedownImpact(UUID materialId, UUID materialVersionId) {
            throw new UnsupportedOperationException();
        }

        @Override
        public TakedownImpact recheckAndApplyTakedown(UUID materialId, UUID materialVersionId,
                String expectedFingerprint) {
            throw new UnsupportedOperationException();
        }
    }
}
