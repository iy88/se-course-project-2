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
import io.github.iy88.project2.search.query.SearchSnapshotStore.BuildLease;
import io.github.iy88.project2.search.query.SearchSnapshotStore.Snapshot;
import io.lettuce.core.ScriptOutputType;
import io.lettuce.core.api.sync.RedisCommands;
import java.nio.charset.StandardCharsets;
import java.time.Duration;
import java.time.Instant;
import java.util.List;
import java.util.UUID;
import java.util.concurrent.atomic.AtomicReference;
import java.util.stream.IntStream;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

class RedisSearchSnapshotStoreTest {
    private static final String NAMESPACE = "project2";
    private static final String FINGERPRINT = "f3a1c2d4e5b6a7c8d9e0f1a2b3c4d5e6";
    private static final String KEY = NAMESPACE + ":search:ranking:v2:{" + FINGERPRINT + "}";
    private static final String LEASE_KEY = KEY + ":build";
    private static final String TTL = Integer.toString(RedisSearchSnapshotStore.TTL_SECONDS);
    private static final String LEASE_TTL = Long.toString(RedisSearchSnapshotStore.BUILD_LEASE_TTL_SECONDS * 1000L);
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
        assertThatThrownBy(() -> store.tryAcquireBuild(" ", 1L, "gen-a"))
                .isInstanceOf(IllegalArgumentException.class);
        assertThatThrownBy(() -> store.tryAcquireBuild(FINGERPRINT, -1L, "gen-a"))
                .isInstanceOf(IllegalArgumentException.class);
        assertThatThrownBy(() -> store.tryAcquireBuild(FINGERPRINT, 1L, "gen\na"))
                .isInstanceOf(IllegalArgumentException.class);
        assertThatThrownBy(() -> store.awaitBuild(" ", 1L, "gen-a"))
                .isInstanceOf(IllegalArgumentException.class);
        assertThatThrownBy(() -> store.releaseBuild(null))
                .isInstanceOf(IllegalArgumentException.class);
        verifyNoInteractions(redis);
    }

    @Test
    void acquiresARandomOwnerLeaseForTheFingerprintWithBoundedTtl() {
        when(redis.eval(eq(RedisSearchSnapshotStore.ACQUIRE_BUILD), eq(ScriptOutputType.VALUE),
                any(String[].class), anyString(), anyString())).thenReturn("A");

        BuildLease first = store.tryAcquireBuild(FINGERPRINT, 7L, "gen-7").orElseThrow();
        BuildLease second = store.tryAcquireBuild(FINGERPRINT, 7L, "gen-7").orElseThrow();

        assertThat(first.fingerprint()).isEqualTo(FINGERPRINT);
        assertThat(first.revision()).isEqualTo(7L);
        assertThat(first.generation()).isEqualTo("gen-7");
        assertThat(first.owner()).isNotBlank().isNotEqualTo(second.owner());
        verify(redis).eval(eq(RedisSearchSnapshotStore.ACQUIRE_BUILD), eq(ScriptOutputType.VALUE),
                aryEq(new String[] {LEASE_KEY}), eq(first.owner()), eq(LEASE_TTL));
    }

    @Test
    void busyLeaseReturnsEmptyWithoutCreatingALeaseToken() {
        when(redis.eval(eq(RedisSearchSnapshotStore.ACQUIRE_BUILD), eq(ScriptOutputType.VALUE),
                any(String[].class), anyString(), anyString())).thenReturn("B");

        assertThat(store.tryAcquireBuild(FINGERPRINT, 7L, "gen-7")).isEmpty();
    }

    @Test
    void releasesOnlyTheRandomOwnerLeaseWithCompareAndDelete() {
        BuildLease lease = new BuildLease(FINGERPRINT, 7L, "gen-7", "owner-a");

        store.releaseBuild(lease);

        verify(redis).eval(eq(RedisSearchSnapshotStore.RELEASE_BUILD), eq(ScriptOutputType.VALUE),
                aryEq(new String[] {LEASE_KEY}), eq("owner-a"));
        assertThat(RedisSearchSnapshotStore.RELEASE_BUILD).contains("GET", "DEL", "ARGV[1]");
    }

    @Test
    void awaitBuildReturnsThePublishedMatchEmptyWhenReleasedAndFailsOnTimeout() {
        Snapshot snapshot = new Snapshot(List.of(materialCandidate(15)), 7L, "gen-7");
        String encoded = RedisSearchSnapshotStore.encode(snapshot);
        AtomicReference<String> outcome = new AtomicReference<>("S" + encoded);
        when(redis.eval(eq(RedisSearchSnapshotStore.AWAIT_BUILD), eq(ScriptOutputType.VALUE),
                any(String[].class), anyString(), anyString(), anyString()))
                .thenAnswer(invocation -> outcome.get());

        assertThat(store.awaitBuild(FINGERPRINT, 7L, "gen-7")).contains(snapshot);
        verify(redis).eval(eq(RedisSearchSnapshotStore.AWAIT_BUILD), eq(ScriptOutputType.VALUE),
                aryEq(new String[] {KEY, LEASE_KEY}), eq("7"), eq("gen-7"), eq(TTL));

        outcome.set("F");
        assertThat(store.awaitBuild(FINGERPRINT, 7L, "gen-7")).isEmpty();

        outcome.set("W");
        var shortStore = new RedisSearchSnapshotStore(redis, NAMESPACE, Duration.ofSeconds(300),
                Duration.ofMillis(30), Duration.ofMillis(2));
        assertThatThrownBy(() -> shortStore.awaitBuild(FINGERPRINT, 7L, "gen-7"))
                .isInstanceOf(SearchExceptions.SearchUnavailable.class);
    }

    @Test
    void leaseRedisOutagesAreUnavailable() {
        RedisCommands<String, String> down = mock(RedisCommands.class,
                invocation -> { throw new IllegalStateException("synthetic outage"); });
        var failing = new RedisSearchSnapshotStore(down, NAMESPACE);
        BuildLease lease = new BuildLease(FINGERPRINT, 7L, "gen-7", "owner-a");

        assertThatThrownBy(() -> failing.tryAcquireBuild(FINGERPRINT, 7L, "gen-7"))
                .isInstanceOf(SearchExceptions.SearchUnavailable.class);
        assertThatThrownBy(() -> failing.awaitBuild(FINGERPRINT, 7L, "gen-7"))
                .isInstanceOf(SearchExceptions.SearchUnavailable.class);
        assertThatThrownBy(() -> failing.releaseBuild(lease))
                .isInstanceOf(SearchExceptions.SearchUnavailable.class);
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
