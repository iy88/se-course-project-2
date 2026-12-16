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
import io.lettuce.core.RedisException;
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
    void publishesOneBoundedRankingUnderASingleV2KeyWithInitialTtl() {
        List<SearchCandidate> candidates = IntStream.range(0, 150)
                .mapToObj(RedisSearchSnapshotStoreTest::materialCandidate).toList();
        Snapshot candidate = new Snapshot(candidates, 7L, "gen-7");
        Snapshot bounded = new Snapshot(candidates.subList(0, RedisSearchSnapshotStore.MAX_ITEMS), 7L, "gen-7");
        String encoded = RedisSearchSnapshotStore.encode(bounded);
        stubPublish("W" + encoded);

        Snapshot winner = store.publish(FINGERPRINT, candidate);

        assertThat(winner).isEqualTo(bounded);
        assertThat(winner.items()).hasSize(RedisSearchSnapshotStore.MAX_ITEMS);
        assertThat(winner.revision()).isEqualTo(7L);
        assertThat(winner.generation()).isEqualTo("gen-7");
        verifyPublish(encoded, "7", "gen-7");
        assertThat(RedisSearchSnapshotStore.PUBLISH)
                .contains("redis.call('GET', KEYS[1])", "redis.call('SET', KEYS[1]",
                        "'EX', ARGV[2]", "revisionLess(ARGV[3], revision)", "return 'R' .. current");
        assertThat(KEY)
                .isEqualTo(NAMESPACE + ":search:ranking:v2:{" + FINGERPRINT + "}")
                .doesNotContain(":latest");
    }

    @Test
    void returnsTheLiveSnapshotForTheSameRevisionAndGenerationWithoutWriting() {
        Snapshot live = new Snapshot(List.of(materialCandidate(1)), 5L, "gen-a");
        Snapshot candidate = new Snapshot(List.of(materialCandidate(2)), 5L, "gen-a");
        stubPublish("R" + RedisSearchSnapshotStore.encode(live));

        assertThat(store.publish(FINGERPRINT, candidate)).isEqualTo(live);
        verifyPublish(RedisSearchSnapshotStore.encode(candidate), "5", "gen-a");
    }

    @Test
    void rejectsALowerRevisionAndReturnsThePublishedWinner() {
        Snapshot live = new Snapshot(List.of(materialCandidate(3)), 9L, "gen-a");
        Snapshot candidate = new Snapshot(List.of(materialCandidate(4)), 8L, "gen-a");
        stubPublish("R" + RedisSearchSnapshotStore.encode(live));

        assertThat(store.publish(FINGERPRINT, candidate)).isEqualTo(live);
        verifyPublish(RedisSearchSnapshotStore.encode(candidate), "8", "gen-a");
    }

    @Test
    void acceptsAHigherRevisionAndReplacesTheRecord() {
        Snapshot candidate = new Snapshot(List.of(materialCandidate(5)), 5L, "gen-a");
        String encoded = RedisSearchSnapshotStore.encode(candidate);
        stubPublish("W" + encoded);

        assertThat(store.publish(FINGERPRINT, candidate)).isEqualTo(candidate);
        verifyPublish(encoded, "5", "gen-a");
    }

    @Test
    void acceptsANewGenerationForTheSameRevision() {
        Snapshot candidate = new Snapshot(List.of(materialCandidate(6)), 5L, "gen-b");
        String encoded = RedisSearchSnapshotStore.encode(candidate);
        stubPublish("W" + encoded);

        assertThat(store.publish(FINGERPRINT, candidate)).isEqualTo(candidate);
        verifyPublish(encoded, "5", "gen-b");
    }

    @Test
    void comparesRevisionsAsDecimalStringsBeyondDoublePrecision() {
        assertThat(RedisSearchSnapshotStore.PUBLISH)
                .contains("local function revisionLess(left, right)",
                        "if #left ~= #right then return #left < #right end",
                        "return left < right", "validRevision(revision)", "validRevision(ARGV[3])")
                .doesNotContain("tonumber(revision)", "tonumber(ARGV[3])");
    }

    @Test
    void readsAndRenewsTheMatchingVersionInOneRedisCall() {
        Snapshot snapshot = new Snapshot(
                List.of(materialCandidate(7), metadataCandidate(8)), 3L, "gen-b");
        when(redis.eval(eq(RedisSearchSnapshotStore.FIND_AND_REFRESH), eq(ScriptOutputType.VALUE),
                aryEq(new String[] {KEY}), eq("3"), eq("gen-b"), eq(TTL)))
                .thenReturn(RedisSearchSnapshotStore.encode(snapshot));

        assertThat(store.findAndRefresh(FINGERPRINT, 3L, "gen-b")).contains(snapshot);
        PathCandidate evidence = snapshot.items().getFirst().evidence();
        assertThat(evidence.firstPublishedAt()).isEqualTo(PUBLISHED.plusSeconds(7));
        assertThat(evidence.materialId()).isNotNull();
        assertThat(evidence.materialVersionId()).isNotNull();
        assertThat(evidence.materialEpoch()).isEqualTo(8L);
        assertThat(evidence.body()).isEqualTo("正文 7");
        assertThat(snapshot.items().getLast().evidence())
                .isNotNull()
                .satisfies(metadata -> {
                    assertThat(metadata.documentKind()).isEqualTo("COURSE_METADATA");
                    assertThat(metadata.title()).isEqualTo("课程 8");
                    assertThat(metadata.body()).isEqualTo("简介 8");
                    assertThat(metadata.sectionId()).isNull();
                    assertThat(metadata.materialId()).isNull();
                    assertThat(metadata.materialVersionId()).isNull();
                    assertThat(metadata.materialEpoch()).isZero();
                    assertThat(metadata.firstPublishedAt()).isEqualTo(PUBLISHED.plusSeconds(8));
                    assertThat(metadata.pathScore()).isEqualTo(0.25);
                });
    }

    @Test
    void aMissingOrEvictedRecordReadsAsEmpty() {
        assertThat(store.findAndRefresh(FINGERPRINT, 3L, "gen-b")).isEmpty();
    }

    @Test
    void malformedStoredValuesAreUnavailableInsteadOfBeingRecomputed() {
        when(redis.eval(eq(RedisSearchSnapshotStore.FIND_AND_REFRESH), eq(ScriptOutputType.VALUE),
                aryEq(new String[] {KEY}), eq("3"), eq("gen-b"), eq(TTL)))
                .thenReturn("not-a-snapshot");
        assertThatThrownBy(() -> store.findAndRefresh(FINGERPRINT, 3L, "gen-b"))
                .isInstanceOf(SearchExceptions.SearchUnavailable.class);

        Snapshot candidate = new Snapshot(List.of(materialCandidate(9)), 1L, "gen-a");
        stubPublish("E");
        assertThatThrownBy(() -> store.publish(FINGERPRINT, candidate))
                .isInstanceOf(SearchExceptions.SearchUnavailable.class);
    }

    @Test
    void redisFailuresOnEveryOperationAreUnavailable() {
        Snapshot candidate = new Snapshot(List.of(materialCandidate(10)), 1L, "gen-a");
        when(redis.eval(eq(RedisSearchSnapshotStore.FIND_AND_REFRESH), eq(ScriptOutputType.VALUE),
                aryEq(new String[] {KEY}), eq("3"), eq("gen-b"), eq(TTL)))
                .thenThrow(new RedisException("down"));
        when(redis.eval(anyString(), eq(ScriptOutputType.VALUE), any(String[].class),
                anyString(), anyString(), anyString(), anyString()))
                .thenThrow(new RedisException("down"));
        assertThatThrownBy(() -> store.findAndRefresh(FINGERPRINT, 3L, "gen-b"))
                .isInstanceOf(SearchExceptions.SearchUnavailable.class)
                .hasCauseInstanceOf(RedisException.class);
        assertThatThrownBy(() -> store.publish(FINGERPRINT, candidate))
                .isInstanceOf(SearchExceptions.SearchUnavailable.class)
                .hasCauseInstanceOf(RedisException.class);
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

    private static SearchCandidate metadataCandidate(int index) {
        UUID courseId = UUID.nameUUIDFromBytes(("course-" + index).getBytes(StandardCharsets.UTF_8));
        UUID contentId = UUID.nameUUIDFromBytes(("content-" + index).getBytes(StandardCharsets.UTF_8));
        UUID categoryId = UUID.nameUUIDFromBytes(("category-" + index).getBytes(StandardCharsets.UTF_8));
        Instant published = PUBLISHED.plusSeconds(index);
        CoursePorts.ActiveCourse active = new CoursePorts.ActiveCourse(courseId, contentId, index + 1L,
                published, categoryId, List.of(categoryId));
        CoursePorts.BrowseCourse course = new CoursePorts.BrowseCourse(active, "课程 " + index,
                "介绍 " + index, "cover-" + index);
        PathCandidate evidence = new PathCandidate(courseId, contentId, null, null, null, 0L,
                "COURSE_METADATA", "课程 " + index, "简介 " + index, published, 0.25);
        return new SearchCandidate(course, new CourseCategory(categoryId, "分类 " + index), evidence, false);
    }
}
