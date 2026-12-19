package io.github.iy88.project2.statistics;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyCollection;
import static org.mockito.ArgumentMatchers.anyInt;
import static org.mockito.ArgumentMatchers.anyList;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.ArgumentMatchers.isNull;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

import io.github.iy88.project2.contracts.course.LearningPorts;

import java.time.Instant;
import java.time.LocalDate;
import java.util.ArrayList;
import java.util.Collection;
import java.util.Comparator;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;

import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

class RecentBrowsingTest {
    private static final UUID ACCOUNT = UUID.randomUUID();
    private static final Instant NOW = Instant.parse("2026-12-17T04:00:00Z");
    private static final LocalDate TODAY = LocalDate.parse("2026-12-17");

    private final LearningRepository repository = mock(LearningRepository.class);
    private final LearningPorts.CourseRecordTitles courseTitles = mock(LearningPorts.CourseRecordTitles.class);
    private final LearningPorts.MaterialRecordTitles materialTitles = mock(LearningPorts.MaterialRecordTitles.class);
    private final RecentBrowsing recentBrowsing = new RecentBrowsing(repository, courseTitles, materialTitles);
    private final Map<LocalDate, List<LearningRepository.RecentBrowsingCandidate>> candidates = new HashMap<>();
    private final Map<UUID, String> courseNames = new LinkedHashMap<>();
    private final Map<LearningPorts.SectionKey, String> sectionNames = new LinkedHashMap<>();
    private final Map<UUID, String> covers = new HashMap<>();
    private final Map<UUID, String> materialNames = new LinkedHashMap<>();
    private final List<Object[]> learningRows = new ArrayList<>();
    private final List<Object[]> courseMaterialRows = new ArrayList<>();

    @BeforeEach
    void setUp() {
        when(repository.recentBrowsingCandidates(eq(ACCOUNT), any(), any(), any(), any(), any(), anyInt()))
                .thenAnswer(invocation -> {
                    Instant dayFrom = invocation.getArgument(1);
                    Instant dayTo = invocation.getArgument(2);
                    Instant asOf = invocation.getArgument(3);
                    Instant afterAt = invocation.getArgument(4);
                    UUID afterId = invocation.getArgument(5);
                    int limit = invocation.getArgument(6);
                    LocalDate day = DayBuckets.localDate(dayFrom);
                    return candidates.getOrDefault(day, List.of()).stream()
                            .filter(candidate -> !candidate.lastAt().isBefore(dayFrom)
                                    && candidate.lastAt().isBefore(dayTo)
                                    && !candidate.lastAt().isAfter(asOf))
                            .filter(candidate -> afterAt == null || isAfter(candidate, afterAt, afterId))
                            .sorted(candidateOrder()).limit(limit).toList();
                });
        when(repository.recentLearningFacts(eq(ACCOUNT), anyCollection(), any(), any(), any()))
                .thenAnswer(invocation -> {
                    Collection<UUID> ids = invocation.getArgument(1);
                    return learningRows.stream().filter(row -> ids.contains((UUID) row[0])).toList();
                });
        when(repository.recentBrowsingCourseMaterialFacts(eq(ACCOUNT), anyCollection(), any(), any(), any()))
                .thenAnswer(invocation -> {
                    Collection<UUID> ids = invocation.getArgument(1);
                    return courseMaterialRows.stream().filter(row -> ids.contains((UUID) row[0])).toList();
                });
        when(courseTitles.readCurrentTitles(eq(ACCOUNT), anyList(), anyList())).thenAnswer(invocation -> {
            List<UUID> requestedCourses = invocation.getArgument(1);
            List<LearningPorts.SectionKey> requestedSections = invocation.getArgument(2);
            Map<UUID, String> foundCourses = new LinkedHashMap<>();
            Map<UUID, String> foundCovers = new LinkedHashMap<>();
            for (UUID courseId : requestedCourses) {
                if (courseNames.containsKey(courseId)) {
                    foundCourses.put(courseId, courseNames.get(courseId));
                    if (covers.containsKey(courseId)) {
                        foundCovers.put(courseId, covers.get(courseId));
                    }
                }
            }
            Map<LearningPorts.SectionKey, String> foundSections = new LinkedHashMap<>();
            for (LearningPorts.SectionKey key : requestedSections) {
                if (foundCourses.containsKey(key.courseId()) && sectionNames.containsKey(key)) {
                    foundSections.put(key, sectionNames.get(key));
                }
            }
            return new LearningPorts.CourseTitles(foundCourses, foundSections, foundCovers);
        });
        when(materialTitles.readCurrentTitles(eq(ACCOUNT), anyList())).thenAnswer(invocation -> {
            List<UUID> requested = invocation.getArgument(1);
            Map<UUID, String> found = new LinkedHashMap<>();
            for (UUID materialId : requested) {
                if (materialNames.containsKey(materialId)) {
                    found.put(materialId, materialNames.get(materialId));
                }
            }
            return found;
        });
    }

    @Test
    void groupsCourseAccessAndMaterialsInShanghaiPeriods() {
        UUID c1 = uuid(1);
        UUID c2 = uuid(2);
        UUID c3 = uuid(3);
        UUID c4 = uuid(4);
        UUID m1 = uuid(11);
        courseNames.putAll(Map.of(c1, "Course 1", c2, "Course 2", c3, "Course 3", c4, "Course 4"));
        covers.put(c1, "/api/v1/public/course-covers/" + c1);
        materialNames.put(m1, "Course material");
        Instant todayCourse = Instant.parse("2026-12-16T16:00:00Z");
        Instant todayMaterial = Instant.parse("2026-12-16T17:00:00Z");
        addCourseFact(TODAY, c1, null, todayCourse);
        addCourseMaterialFact(c1, m1, null, todayMaterial);
        addCandidate(TODAY, c1, todayMaterial);
        Instant yesterdayEvent = Instant.parse("2026-12-16T15:59:59Z");
        addCourseFact(YESTERDAY, c2, null, yesterdayEvent);
        addCandidate(YESTERDAY, c2, yesterdayEvent);
        Instant lastWeekEvent = Instant.parse("2026-12-15T04:00:00Z");
        addCourseFact(TODAY.minusDays(2), c3, null, lastWeekEvent);
        addCandidate(TODAY.minusDays(2), c3, lastWeekEvent);
        Instant oldestEvent = Instant.parse("2026-12-11T04:00:00Z");
        addCourseFact(TODAY.minusDays(6), c4, null, oldestEvent);
        addCandidate(TODAY.minusDays(6), c4, oldestEvent);

        var result = recentBrowsing.read(ACCOUNT, 20, null, NOW);

        assertThat(result.asOf()).isEqualTo(NOW);
        assertThat(result.nextCursor()).isNull();
        assertThat(result.items()).extracting(LearningViews.BrowseDay::date)
                .containsExactly(TODAY, TODAY.minusDays(1), TODAY.minusDays(2), TODAY.minusDays(6));
        assertThat(result.items()).extracting(LearningViews.BrowseDay::period).containsExactly(
                LearningViews.BrowsePeriod.TODAY, LearningViews.BrowsePeriod.YESTERDAY,
                LearningViews.BrowsePeriod.LAST_WEEK, LearningViews.BrowsePeriod.LAST_WEEK);
        LearningViews.BrowseDay today = result.items().getFirst();
        assertThat(today.items()).hasSize(1);
        LearningViews.BrowseCourseItem course = (LearningViews.BrowseCourseItem) today.items().getFirst();
        assertThat(course.courseId()).isEqualTo(c1);
        assertThat(course.cover()).isEqualTo("/api/v1/public/course-covers/" + c1);
        assertThat(course.visitedAt()).isEqualTo(todayMaterial);
        assertThat(course.material().materialId()).isEqualTo(m1);
        assertThat(course.material().title()).isEqualTo("Course material");
        verify(repository).recentBrowsingCandidates(eq(ACCOUNT),
                eq(Instant.parse("2026-12-16T16:00:00Z")), eq(Instant.parse("2026-12-17T16:00:00Z")),
                eq(NOW), isNull(), isNull(), anyInt());
    }

    @Test
    void picksVisibleChildrenAndOmitsHiddenSourceCourses() {
        UUID course = uuid(21);
        UUID hiddenSection = uuid(31);
        UUID visibleSection = uuid(32);
        UUID materialsCourse = uuid(22);
        UUID hiddenCourse = uuid(23);
        UUID hiddenMaterial = uuid(41);
        UUID visibleMaterial = uuid(42);
        UUID fallbackMaterial = uuid(43);
        UUID onlyHiddenMaterial = uuid(45);
        courseNames.putAll(Map.of(course, "Visible course", materialsCourse, "Hidden children course"));
        sectionNames.put(new LearningPorts.SectionKey(course, visibleSection), "Visible section");
        materialNames.putAll(Map.of(visibleMaterial, "Visible material", fallbackMaterial,
                "Material from hidden course"));
        Instant t10 = NOW.minusSeconds(100);
        addCourseFact(TODAY, course, hiddenSection, t10);
        addCourseFact(TODAY, course, visibleSection, NOW.minusSeconds(200));
        addCourseMaterialFact(course, hiddenMaterial, null, NOW.minusSeconds(150));
        addCourseMaterialFact(course, visibleMaterial, null, NOW.minusSeconds(250));
        addCourseMaterialFact(materialsCourse, onlyHiddenMaterial, null, NOW.minusSeconds(400));
        addCourseMaterialFact(hiddenCourse, fallbackMaterial, null, NOW.minusSeconds(350));
        addCandidate(TODAY, course, t10);
        addCandidate(TODAY, hiddenCourse, NOW.minusSeconds(350));
        addCandidate(TODAY, materialsCourse, NOW.minusSeconds(400));

        var day = recentBrowsing.read(ACCOUNT, 20, null, NOW).items().getFirst();

        assertThat(day.items()).hasSize(1);
        LearningViews.BrowseCourseItem group = (LearningViews.BrowseCourseItem) day.items().getFirst();
        assertThat(group.courseId()).isEqualTo(course);
        assertThat(group.section().sectionId()).isEqualTo(visibleSection);
        assertThat(group.section().title()).isEqualTo("Visible section");
        assertThat(group.section().visitedAt()).isEqualTo(NOW.minusSeconds(200));
        assertThat(group.material().materialId()).isEqualTo(visibleMaterial);
        assertThat(group.material().title()).isEqualTo("Visible material");
        assertThat(group.material().visitedAt()).isEqualTo(NOW.minusSeconds(250));
        assertThat(group.visitedAt()).isEqualTo(t10);

    }

    @Test
    void paginatesSameTimestampTiesAcrossDaysWithPinnedAsOfAndNoDuplicateCursor() {
        UUID course = uuid(51);
        UUID secondCourse = uuid(52);
        courseNames.put(course, "Course");
        courseNames.put(secondCourse, "Second course");
        Instant same = NOW.minusSeconds(50);
        addCourseFact(TODAY, course, null, same);
        addCandidate(TODAY, course, same);
        addCourseFact(TODAY, secondCourse, null, same);
        addCandidate(TODAY, secondCourse, same);
        UUID yesterdayCourse = uuid(54);
        courseNames.put(yesterdayCourse, "Yesterday course");
        Instant yesterday = Instant.parse("2026-12-16T04:00:00Z");
        addCourseFact(YESTERDAY, yesterdayCourse, null, yesterday);
        addCandidate(YESTERDAY, yesterdayCourse, yesterday);
        UUID lateCourse = uuid(55);
        courseNames.put(lateCourse, "Late course");
        addCourseFact(TODAY, lateCourse, null, NOW.plusSeconds(10));
        addCandidate(TODAY, lateCourse, NOW.plusSeconds(10));

        List<String> seen = new ArrayList<>();
        String cursor = null;
        Instant initialAsOf = NOW;
        for (int guard = 0; guard < 10; guard++) {
            Instant requestNow = cursor == null ? NOW : NOW.plusSeconds(30);
            var page = recentBrowsing.read(ACCOUNT, 1, cursor, requestNow);
            assertThat(page.asOf()).isEqualTo(initialAsOf);
            for (LearningViews.BrowseDay day : page.items()) {
                for (LearningViews.BrowseCourseItem item : day.items()) {
                    String key = item.courseId().toString();
                    assertThat(seen).doesNotContain(key);
                    seen.add(key);
                }
            }
            if (page.nextCursor() == null) {
                break;
            }
            assertThat(page.nextCursor()).isNotEqualTo(cursor);
            cursor = page.nextCursor();
        }
        assertThat(seen).containsExactly(course.toString(), secondCourse.toString(), yesterdayCourse.toString());
    }

    @Test
    void candidatePageWithOnlyHiddenItemsAdvancesCursorInsteadOfGettingStuck() {
        List<LearningRepository.RecentBrowsingCandidate> hidden = new ArrayList<>();
        for (int index = 0; index < 70; index++) {
            UUID hiddenCourse = uuid(1000 + index);
            hidden.add(new LearningRepository.RecentBrowsingCandidate(hiddenCourse, NOW.minusSeconds(index + 10)));
        }
        candidates.put(TODAY, hidden);
        UUID visible = uuid(2000);
        courseNames.put(visible, "Last visible");
        addCourseFact(TODAY, visible, null, NOW.minusSeconds(500));
        candidates.get(TODAY).add(new LearningRepository.RecentBrowsingCandidate(visible, NOW.minusSeconds(500)));

        var first = recentBrowsing.read(ACCOUNT, 1, null, NOW);
        assertThat(first.items()).isEmpty();
        assertThat(first.nextCursor()).isNotNull();
        var second = recentBrowsing.read(ACCOUNT, 1, first.nextCursor(), NOW.plusSeconds(1));
        assertThat(second.items()).singleElement().satisfies(day -> assertThat(day.items())
                .singleElement().satisfies(item -> assertThat(item.courseId()).isEqualTo(visible)));
        assertThat(second.nextCursor()).isNull();
    }

    @Test
    void rejectsInvalidCursorsBeforeReadingFacts() {
        assertThatThrownBy(() -> recentBrowsing.read(ACCOUNT, 20, "x".repeat(513), NOW))
                .isInstanceOfSatisfying(LearningFailure.class, failure -> assertThat(failure.status()).isEqualTo(400));
        assertThatThrownBy(() -> recentBrowsing.read(ACCOUNT, 20, "not-a-cursor", NOW))
                .isInstanceOfSatisfying(LearningFailure.class, failure -> assertThat(failure.status()).isEqualTo(400));
        String future = RecentBrowsingCursor.encode(NOW.plusSeconds(60), TODAY, null);
        assertThatThrownBy(() -> recentBrowsing.read(ACCOUNT, 20, future, NOW))
                .isInstanceOfSatisfying(LearningFailure.class, failure -> assertThat(failure.status()).isEqualTo(400));
        String oldDay = RecentBrowsingCursor.encode(NOW, TODAY.minusDays(7), null);
        assertThatThrownBy(() -> recentBrowsing.read(ACCOUNT, 20, oldDay, NOW))
                .isInstanceOfSatisfying(LearningFailure.class, failure -> assertThat(failure.status()).isEqualTo(400));
        String afterOutsideDay = RecentBrowsingCursor.encode(NOW, TODAY,
                new RecentBrowsingCursor.Position(Instant.parse("2026-12-16T15:59:59Z"),
                        UUID.randomUUID()));
        assertThatThrownBy(() -> recentBrowsing.read(ACCOUNT, 20, afterOutsideDay, NOW))
                .isInstanceOfSatisfying(LearningFailure.class, failure -> assertThat(failure.status()).isEqualTo(400));
        verify(repository, org.mockito.Mockito.never()).recentBrowsingCandidates(any(), any(), any(), any(), any(),
                any(), anyInt());
    }

    @Test
    void acceptsLimitsAboveOneHundred() {
        UUID course = uuid(61);
        courseNames.put(course, "Course");
        addCandidate(TODAY, course, NOW.minusSeconds(10));
        addCourseFact(TODAY, course, null, NOW.minusSeconds(10));

        assertThat(recentBrowsing.read(ACCOUNT, 101, null, NOW).items().getFirst().items())
                .extracting(LearningViews.BrowseCourseItem::courseId).containsExactly(course);
    }

    @Test
    void titleBatchFailureIsUnavailable() {
        UUID course = uuid(61);
        courseNames.put(course, "Course");
        addCourseFact(TODAY, course, null, NOW.minusSeconds(10));
        addCandidate(TODAY, course, NOW.minusSeconds(10));
        when(courseTitles.readCurrentTitles(eq(ACCOUNT), anyList(), anyList()))
                .thenThrow(new IllegalStateException("Unavailable"));

        assertThatThrownBy(() -> recentBrowsing.read(ACCOUNT, 20, null, NOW))
                .isInstanceOfSatisfying(LearningFailure.class,
                        failure -> assertThat(failure.status()).isEqualTo(503));
    }

    private static final LocalDate YESTERDAY = TODAY.minusDays(1);

    private void addCandidate(LocalDate day, UUID id, Instant at) {
        candidates.computeIfAbsent(day, key -> new ArrayList<>())
                .add(new LearningRepository.RecentBrowsingCandidate(id, at));
    }

    private void addCourseFact(LocalDate day, UUID courseId, UUID sectionId, Instant at) {
        assertThat(DayBuckets.localDate(at)).isEqualTo(day);
        learningRows.add(new Object[] {courseId, sectionId, at});
    }

    private void addCourseMaterialFact(UUID courseId, UUID materialId, UUID sectionId, Instant at) {
        courseMaterialRows.add(new Object[] {courseId, materialId, at});
        if (sectionId != null) {
            throw new IllegalArgumentException("browsing material rows do not carry sections");
        }
    }

    private static boolean isAfter(LearningRepository.RecentBrowsingCandidate candidate, Instant afterAt,
            UUID afterId) {
        return candidateOrder().compare(candidate,
                new LearningRepository.RecentBrowsingCandidate(afterId, afterAt)) > 0;
    }

    private static Comparator<LearningRepository.RecentBrowsingCandidate> candidateOrder() {
        return Comparator.comparing(LearningRepository.RecentBrowsingCandidate::lastAt).reversed()
                .thenComparing(candidate -> candidate.id().toString());
    }

    private static UUID uuid(int value) {
        return UUID.fromString("00000000-0000-4000-8000-" + String.format("%012d", value));
    }
}
