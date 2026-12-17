package io.github.iy88.project2.search.query;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.AdditionalMatchers.aryEq;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.mockito.Mockito.when;

import io.github.iy88.project2.contracts.course.CoursePorts;
import io.github.iy88.project2.search.query.SearchDtos.CourseCategory;
import io.github.iy88.project2.search.query.SearchSnapshotStore.Snapshot;
import io.lettuce.core.ScriptOutputType;
import io.lettuce.core.api.sync.RedisCommands;
import java.nio.charset.StandardCharsets;
import java.time.Instant;
import java.util.List;
import java.util.UUID;
import java.util.stream.IntStream;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

class RedisSearchSnapshotStoreTest {
    private static final String NAMESPACE = "project2";
    private static final String FINGERPRINT = "f3a1c2d4e5b6a7c8d9e0f1a2b3c4d5e6";
    private static final String KEY = NAMESPACE + ":search:ranking:v2:{" + FINGERPRINT + "}";
    private static final String TTL = Integer.toString(RedisSearchSnapshotStore.TTL_SECONDS);
    private static final Instant PUBLISHED = Instant.parse("2026-12-11T01:00:00Z");

    private RedisCommands<String, String> redis;
    private RedisSearchSnapshotStore store;

    @BeforeEach
    void setUp() {
        redis = mock(RedisCommands.class);
        store = new RedisSearchSnapshotStore(redis, NAMESPACE);
    }

    @Test
    void publishesOneBoundedRankingUnderASingleKeyWithTtl() {
        List<SearchCandidate> candidates = IntStream.range(0, 150)
                .mapToObj(RedisSearchSnapshotStoreTest::materialCandidate).toList();
        Snapshot candidate = new Snapshot(candidates, 7L, "gen-7");
        Snapshot bounded = new Snapshot(candidates.subList(0, SearchSnapshotStore.MAX_ITEMS), 7L, "gen-7");
        String encoded = RedisSearchSnapshotStore.encode(bounded);
        stubPublish("W" + encoded);

        Snapshot winner = store.publish(FINGERPRINT, candidate);

        assertThat(winner).isEqualTo(bounded);
        assertThat(winner.items()).hasSize(SearchSnapshotStore.MAX_ITEMS);
        verifyPublish(encoded, "7", "gen-7");
    }

    @Test
    void rejectsInvalidInputBeforeTouchingRedis() {
        Snapshot snapshot = new Snapshot(List.of(materialCandidate(12)), 1L, "gen-a");
        assertThatThrownBy(() -> store.findAndRefresh(" ", 3L, "gen-b"))
                .isInstanceOf(IllegalArgumentException.class);
        assertThatThrownBy(() -> store.findAndRefresh("has{braces}", 3L, "gen-b"))
                .isInstanceOf(IllegalArgumentException.class);
        assertThatThrownBy(() -> store.publish(" ", snapshot))
                .isInstanceOf(IllegalArgumentException.class);
        assertThatThrownBy(() -> store.publish(FINGERPRINT, null))
                .isInstanceOf(IllegalArgumentException.class);
        verifyNoInteractions(redis);
    }

    @Test
    void snapshotRequiresARankingAndAValidIndexVersion() {
        assertThatThrownBy(() -> new Snapshot(null, 0L, "gen-a"))
                .isInstanceOf(NullPointerException.class);
        assertThatThrownBy(() -> new Snapshot(List.of(), -1L, "gen-a"))
                .isInstanceOf(IllegalArgumentException.class);
        assertThatThrownBy(() -> new Snapshot(List.of(), 0L, " "))
                .isInstanceOf(IllegalArgumentException.class);
        assertThatThrownBy(() -> new Snapshot(List.of(), 0L, "gen\na"))
                .isInstanceOf(IllegalArgumentException.class);
    }

    private void stubPublish(String outcome) {
        when(redis.eval(anyString(), eq(ScriptOutputType.VALUE), any(String[].class),
                anyString(), anyString(), anyString(), anyString())).thenReturn(outcome);
    }

    private void verifyPublish(String encoded, String revision, String generation) {
        verify(redis).eval(eq(RedisSearchSnapshotStore.PUBLISH), eq(ScriptOutputType.VALUE),
                aryEq(new String[] {KEY}), eq(encoded), eq(TTL), eq(revision), eq(generation));
    }

    private static SearchCandidate materialCandidate(int index) {
        UUID courseId = UUID.nameUUIDFromBytes(("course-" + index).getBytes(StandardCharsets.UTF_8));
        UUID contentId = UUID.nameUUIDFromBytes(("content-" + index).getBytes(StandardCharsets.UTF_8));
        UUID categoryId = UUID.nameUUIDFromBytes(("category-" + index).getBytes(StandardCharsets.UTF_8));
        UUID sectionId = UUID.nameUUIDFromBytes(("section-" + index).getBytes(StandardCharsets.UTF_8));
        UUID materialId = UUID.nameUUIDFromBytes(("material-" + index).getBytes(StandardCharsets.UTF_8));
        UUID materialVersionId = UUID.nameUUIDFromBytes(("version-" + index).getBytes(StandardCharsets.UTF_8));
        Instant published = PUBLISHED.plusSeconds(index);
        CoursePorts.ActiveCourse active = new CoursePorts.ActiveCourse(courseId, contentId, index + 1L,
                published, categoryId, List.of(categoryId));
        CoursePorts.BrowseCourse course = new CoursePorts.BrowseCourse(active, "课程 " + index,
                "介绍 " + index, "cover-" + index);
        PathCandidate evidence = new PathCandidate(courseId, contentId, sectionId, materialId,
                materialVersionId, index + 1L, "MATERIAL", "资料 " + index, "正文 " + index, published,
                0.5 + index);
        return new SearchCandidate(course, new CourseCategory(categoryId, "分类 " + index), evidence, true);
    }
}
