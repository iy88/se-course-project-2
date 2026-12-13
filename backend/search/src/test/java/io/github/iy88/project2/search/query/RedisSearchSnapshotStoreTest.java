package io.github.iy88.project2.search.query;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.AdditionalMatchers.aryEq;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyLong;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.times;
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
    private static final String LATEST = NAMESPACE + ":search:ranking:v1:{" + FINGERPRINT + "}:latest";
    private static final String NIL = RedisSearchSnapshotStore.NIL;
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
    void publishesOneBoundedRankingWithItsRevisionAndGenerationUnderTwoSlotKeys() {
        UUID searchId = UUID.randomUUID();
        List<SearchCandidate> candidates = IntStream.range(0, 150)
                .mapToObj(RedisSearchSnapshotStoreTest::materialCandidate).toList();
        Snapshot candidate = new Snapshot(searchId, candidates, 7L, "gen-7");
        Snapshot bounded = new Snapshot(searchId,
                candidates.subList(0, RedisSearchSnapshotStore.MAX_ITEMS), 7L, "gen-7");
        String encoded = RedisSearchSnapshotStore.encode(bounded);
        when(redis.get(LATEST)).thenReturn(null);
        when(redis.get(record(searchId))).thenReturn(null);
        stubEval("W" + encoded);

        Snapshot winner = store.publish(FINGERPRINT, candidate);

        assertThat(winner).isEqualTo(bounded);
        assertThat(winner.items()).hasSize(RedisSearchSnapshotStore.MAX_ITEMS);
        assertThat(winner.revision()).isEqualTo(7L);
        assertThat(winner.generation()).isEqualTo("gen-7");
        verifyPublish(new String[] {LATEST, record(searchId), record(searchId)},
                NIL, NIL, NIL, "write", encoded, searchId.toString());
        assertThat(RedisSearchSnapshotStore.PUBLISH)
                .contains("redis.call('SET', KEYS[2]", "redis.call('SET', KEYS[1]",
                        "'EX', ARGV[6]", "return 'X'");
        assertThat(LATEST).isEqualTo(NAMESPACE + ":search:ranking:v1:{" + FINGERPRINT + "}:latest");
        assertThat(record(searchId))
                .isEqualTo(NAMESPACE + ":search:ranking:v1:{" + FINGERPRINT + "}:" + searchId);
    }

    @Test
    void returnsTheLiveSnapshotForTheSameRevisionAndGenerationWithoutWriting() {
        Snapshot live = new Snapshot(UUID.randomUUID(), List.of(materialCandidate(1)), 5L, "gen-a");
        Snapshot candidate = new Snapshot(UUID.randomUUID(), List.of(materialCandidate(2)), 5L, "gen-a");
        when(redis.get(LATEST)).thenReturn(live.searchId().toString());
        when(redis.get(record(live.searchId()))).thenReturn(RedisSearchSnapshotStore.encode(live));
        when(redis.get(record(candidate.searchId()))).thenReturn(null);
        stubEval("R" + RedisSearchSnapshotStore.encode(live));

        assertThat(store.publish(FINGERPRINT, candidate)).isEqualTo(live);
        verifyPublish(new String[] {LATEST, record(candidate.searchId()), record(live.searchId())},
                live.searchId().toString(), RedisSearchSnapshotStore.encode(live), NIL, "return",
                RedisSearchSnapshotStore.encode(candidate), candidate.searchId().toString());
    }

    @Test
    void rejectsALowerRevisionAndReturnsThePublishedWinner() {
        Snapshot live = new Snapshot(UUID.randomUUID(), List.of(materialCandidate(3)), 9L, "gen-a");
        Snapshot candidate = new Snapshot(UUID.randomUUID(), List.of(materialCandidate(4)), 8L, "gen-a");
        when(redis.get(LATEST)).thenReturn(live.searchId().toString());
        when(redis.get(record(live.searchId()))).thenReturn(RedisSearchSnapshotStore.encode(live));
        when(redis.get(record(candidate.searchId()))).thenReturn(null);
        stubEval("R" + RedisSearchSnapshotStore.encode(live));

        assertThat(store.publish(FINGERPRINT, candidate)).isEqualTo(live);
        verifyPublish(new String[] {LATEST, record(candidate.searchId()), record(live.searchId())},
                live.searchId().toString(), RedisSearchSnapshotStore.encode(live), NIL, "return",
                RedisSearchSnapshotStore.encode(candidate), candidate.searchId().toString());
    }

    @Test
    void acceptsAHigherRevisionAndMovesTheLatestPointer() {
        Snapshot live = new Snapshot(UUID.randomUUID(), List.of(materialCandidate(5)), 4L, "gen-a");
        Snapshot candidate = new Snapshot(UUID.randomUUID(), List.of(materialCandidate(6)), 5L, "gen-a");
        String encoded = RedisSearchSnapshotStore.encode(candidate);
        when(redis.get(LATEST)).thenReturn(live.searchId().toString());
        when(redis.get(record(live.searchId()))).thenReturn(RedisSearchSnapshotStore.encode(live));
        when(redis.get(record(candidate.searchId()))).thenReturn(null);
        stubEval("W" + encoded);

        assertThat(store.publish(FINGERPRINT, candidate)).isEqualTo(candidate);
        verifyPublish(new String[] {LATEST, record(candidate.searchId()), record(live.searchId())},
                live.searchId().toString(), RedisSearchSnapshotStore.encode(live), NIL, "write",
                encoded, candidate.searchId().toString());
    }

    @Test
    void acceptsANewGenerationForTheSameRevision() {
        Snapshot live = new Snapshot(UUID.randomUUID(), List.of(materialCandidate(7)), 5L, "gen-a");
        Snapshot candidate = new Snapshot(UUID.randomUUID(), List.of(materialCandidate(8)), 5L, "gen-b");
        String encoded = RedisSearchSnapshotStore.encode(candidate);
        when(redis.get(LATEST)).thenReturn(live.searchId().toString());
        when(redis.get(record(live.searchId()))).thenReturn(RedisSearchSnapshotStore.encode(live));
        when(redis.get(record(candidate.searchId()))).thenReturn(null);
        stubEval("W" + encoded);

        assertThat(store.publish(FINGERPRINT, candidate)).isEqualTo(candidate);
        verifyPublish(new String[] {LATEST, record(candidate.searchId()), record(live.searchId())},
                live.searchId().toString(), RedisSearchSnapshotStore.encode(live), NIL, "write",
                encoded, candidate.searchId().toString());
    }

    @Test
    void restoresTheLatestPointerWhenOnlyTheExactRecordSurvives() {
        Snapshot existing = new Snapshot(UUID.randomUUID(), List.of(materialCandidate(9)), 5L, "gen-a");
        String encoded = RedisSearchSnapshotStore.encode(existing);
        when(redis.get(LATEST)).thenReturn(null);
        when(redis.get(record(existing.searchId()))).thenReturn(encoded);
        stubEval("R" + encoded);

        assertThat(store.publish(FINGERPRINT, existing)).isEqualTo(existing);
        verifyPublish(new String[] {LATEST, record(existing.searchId()), record(existing.searchId())},
                NIL, encoded, encoded, "restore", encoded, existing.searchId().toString());
    }

    @Test
    void rebuildsWhenTheLatestPointerLostItsRecord() {
        UUID staleId = UUID.randomUUID();
        Snapshot candidate = new Snapshot(UUID.randomUUID(), List.of(materialCandidate(10)), 6L, "gen-a");
        String encoded = RedisSearchSnapshotStore.encode(candidate);
        when(redis.get(LATEST)).thenReturn(staleId.toString());
        when(redis.get(record(staleId))).thenReturn(null);
        when(redis.get(record(candidate.searchId()))).thenReturn(null);
        stubEval("W" + encoded);

        assertThat(store.publish(FINGERPRINT, candidate)).isEqualTo(candidate);
        verifyPublish(new String[] {LATEST, record(candidate.searchId()), record(staleId)},
                staleId.toString(), NIL, NIL, "write", encoded, candidate.searchId().toString());
    }

    @Test
    void retriesTheCompareAndSetWhenAnotherPublisherWinsTheRace() {
        Snapshot candidate = new Snapshot(UUID.randomUUID(), List.of(materialCandidate(11)), 1L, "gen-a");
        String encoded = RedisSearchSnapshotStore.encode(candidate);
        when(redis.get(LATEST)).thenReturn(null);
        when(redis.get(record(candidate.searchId()))).thenReturn(null);
        stubEval("X", "W" + encoded);

        assertThat(store.publish(FINGERPRINT, candidate)).isEqualTo(candidate);
        verify(redis, times(2)).eval(anyString(), eq(ScriptOutputType.VALUE), any(String[].class),
                anyString(), anyString(), anyString(), anyString(), anyString(), anyString(), anyString());
    }

    @Test
    void findReadsTheLatestPointerAndItsFullRecordWithoutRenewingTheTtl() {
        Snapshot snapshot = new Snapshot(UUID.randomUUID(),
                List.of(materialCandidate(12), metadataCandidate(13)), 3L, "gen-b");
        when(redis.get(LATEST)).thenReturn(snapshot.searchId().toString());
        when(redis.get(record(snapshot.searchId())))
                .thenReturn(RedisSearchSnapshotStore.encode(snapshot));

        assertThat(store.find(FINGERPRINT)).contains(snapshot);
        PathCandidate evidence = snapshot.items().getFirst().evidence();
        assertThat(evidence.firstPublishedAt()).isEqualTo(PUBLISHED.plusSeconds(12));
        assertThat(evidence.materialId()).isNotNull();
        assertThat(evidence.materialVersionId()).isNotNull();
        assertThat(evidence.materialEpoch()).isEqualTo(13L);
        assertThat(evidence.body()).isEqualTo("正文 12");
        assertThat(snapshot.items().getLast().evidence())
                .isNotNull()
                .satisfies(metadata -> {
                    assertThat(metadata.documentKind()).isEqualTo("COURSE_METADATA");
                    assertThat(metadata.title()).isEqualTo("课程 13");
                    assertThat(metadata.body()).isEqualTo("简介 13");
                    assertThat(metadata.sectionId()).isNull();
                    assertThat(metadata.materialId()).isNull();
                    assertThat(metadata.materialVersionId()).isNull();
                    assertThat(metadata.materialEpoch()).isZero();
                    assertThat(metadata.firstPublishedAt()).isEqualTo(PUBLISHED.plusSeconds(13));
                    assertThat(metadata.pathScore()).isEqualTo(0.25);
                });
        verify(redis, never()).expire(anyString(), anyLong());
        verify(redis, never()).pexpire(anyString(), anyLong());
    }

    @Test
    void findByIdReachesAnExactRecordWithoutConsultingTheLatestPointer() {
        Snapshot superseded = new Snapshot(UUID.randomUUID(), List.of(materialCandidate(14)), 2L, "gen-a");
        when(redis.get(record(superseded.searchId())))
                .thenReturn(RedisSearchSnapshotStore.encode(superseded));

        assertThat(store.findById(FINGERPRINT, superseded.searchId())).contains(superseded);
        verify(redis, never()).get(LATEST);
    }

    @Test
    void missingOrEvictedRecordsReadAsEmpty() {
        when(redis.get(LATEST)).thenReturn(null);
        assertThat(store.find(FINGERPRINT)).isEmpty();

        UUID missing = UUID.randomUUID();
        when(redis.get(record(missing))).thenReturn(null);
        assertThat(store.findById(FINGERPRINT, missing)).isEmpty();
        verify(redis, never()).expire(anyString(), anyLong());
        verify(redis, never()).pexpire(anyString(), anyLong());
    }

    @Test
    void malformedStoredValuesAreUnavailableInsteadOfBeingRecomputed() {
        when(redis.get(LATEST)).thenReturn("not-a-search-id");
        assertThatThrownBy(() -> store.find(FINGERPRINT))
                .isInstanceOf(SearchExceptions.SearchUnavailable.class);

        UUID searchId = UUID.randomUUID();
        when(redis.get(LATEST)).thenReturn(searchId.toString());
        when(redis.get(record(searchId))).thenReturn("not-a-snapshot");
        assertThatThrownBy(() -> store.find(FINGERPRINT))
                .isInstanceOf(SearchExceptions.SearchUnavailable.class);

        when(redis.get(record(searchId))).thenReturn(searchId + "\nnot-a-revision\ngen\n[]");
        assertThatThrownBy(() -> store.findById(FINGERPRINT, searchId))
                .isInstanceOf(SearchExceptions.SearchUnavailable.class);
    }

    @Test
    void aRecordWhoseIdDoesNotMatchItsKeyIsUnavailable() {
        UUID requested = UUID.randomUUID();
        Snapshot other = new Snapshot(UUID.randomUUID(), List.of(materialCandidate(15)), 1L, "gen-a");
        when(redis.get(record(requested))).thenReturn(RedisSearchSnapshotStore.encode(other));

        assertThatThrownBy(() -> store.findById(FINGERPRINT, requested))
                .isInstanceOf(SearchExceptions.SearchUnavailable.class);
    }

    @Test
    void redisFailuresOnEveryOperationAreUnavailable() {
        UUID searchId = UUID.randomUUID();
        Snapshot candidate = new Snapshot(searchId, List.of(materialCandidate(16)), 1L, "gen-a");
        when(redis.get(LATEST)).thenThrow(new RedisException("down"));
        when(redis.get(record(searchId))).thenThrow(new RedisException("down"));
        assertThatThrownBy(() -> store.find(FINGERPRINT))
                .isInstanceOf(SearchExceptions.SearchUnavailable.class)
                .hasCauseInstanceOf(RedisException.class);
        assertThatThrownBy(() -> store.findById(FINGERPRINT, searchId))
                .isInstanceOf(SearchExceptions.SearchUnavailable.class)
                .hasCauseInstanceOf(RedisException.class);
        assertThatThrownBy(() -> store.publish(FINGERPRINT, candidate))
                .isInstanceOf(SearchExceptions.SearchUnavailable.class)
                .hasCauseInstanceOf(RedisException.class);

        when(redis.eval(anyString(), eq(ScriptOutputType.INTEGER), any(String[].class), anyString()))
                .thenThrow(new RedisException("down"));
        assertThatThrownBy(() -> store.invalidate(FINGERPRINT, searchId))
                .isInstanceOf(SearchExceptions.SearchUnavailable.class)
                .hasCauseInstanceOf(RedisException.class);
    }

    @Test
    void invalidationDeletesTheExactRecordAndOnlyAMatchingLatestPointer() {
        UUID searchId = UUID.randomUUID();
        when(redis.eval(anyString(), eq(ScriptOutputType.INTEGER), any(String[].class), anyString()))
                .thenReturn(1L);

        store.invalidate(FINGERPRINT, searchId);

        verify(redis).eval(eq(RedisSearchSnapshotStore.INVALIDATE), eq(ScriptOutputType.INTEGER),
                aryEq(new String[] {LATEST, record(searchId)}), eq(searchId.toString()));
        assertThat(RedisSearchSnapshotStore.INVALIDATE)
                .contains("redis.call('GET', KEYS[1])", "== ARGV[1]", "redis.call('DEL', KEYS[1])",
                        "redis.call('DEL', KEYS[2])");
    }

    @Test
    void rejectsInvalidInputBeforeTouchingRedis() {
        Snapshot snapshot = new Snapshot(UUID.randomUUID(), List.of(materialCandidate(17)), 1L, "gen-a");
        assertThatThrownBy(() -> store.find(" ")).isInstanceOf(IllegalArgumentException.class);
        assertThatThrownBy(() -> store.find("has{braces}")).isInstanceOf(IllegalArgumentException.class);
        assertThatThrownBy(() -> store.findById(FINGERPRINT, null))
                .isInstanceOf(IllegalArgumentException.class);
        assertThatThrownBy(() -> store.publish(" ", snapshot)).isInstanceOf(IllegalArgumentException.class);
        assertThatThrownBy(() -> store.publish(FINGERPRINT, null))
                .isInstanceOf(IllegalArgumentException.class);
        assertThatThrownBy(() -> store.invalidate(FINGERPRINT, null))
                .isInstanceOf(IllegalArgumentException.class);
        verifyNoInteractions(redis);
    }

    @Test
    void snapshotRequiresAnIdentityAndAValidIndexVersion() {
        UUID searchId = UUID.randomUUID();
        assertThatThrownBy(() -> new Snapshot(null, List.of(), 0L, "gen-a"))
                .isInstanceOf(NullPointerException.class);
        assertThatThrownBy(() -> new Snapshot(searchId, List.of(), -1L, "gen-a"))
                .isInstanceOf(IllegalArgumentException.class);
        assertThatThrownBy(() -> new Snapshot(searchId, List.of(), 0L, " "))
                .isInstanceOf(IllegalArgumentException.class);
        assertThatThrownBy(() -> new Snapshot(searchId, List.of(), 0L, "gen\na"))
                .isInstanceOf(IllegalArgumentException.class);
    }

    private void stubEval(String first, String... rest) {
        when(redis.eval(anyString(), eq(ScriptOutputType.VALUE), any(String[].class),
                anyString(), anyString(), anyString(), anyString(), anyString(), anyString(), anyString()))
                .thenReturn(first, rest);
    }

    private void verifyPublish(String[] keys, String latest, String current, String candidate,
            String action, String encoded, String searchId) {
        verify(redis).eval(eq(RedisSearchSnapshotStore.PUBLISH), eq(ScriptOutputType.VALUE),
                aryEq(keys), eq(latest), eq(current), eq(candidate), eq(action), eq(encoded),
                eq(TTL), eq(searchId));
    }

    private static String record(UUID searchId) {
        return NAMESPACE + ":search:ranking:v1:{" + FINGERPRINT + "}:" + searchId;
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
