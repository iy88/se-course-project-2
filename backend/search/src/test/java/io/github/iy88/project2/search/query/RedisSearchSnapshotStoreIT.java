package io.github.iy88.project2.search.query;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.junit.jupiter.api.Assumptions.assumeTrue;

import io.github.iy88.project2.contracts.course.CoursePorts;
import io.github.iy88.project2.search.query.SearchDtos.CourseCategory;
import io.github.iy88.project2.search.query.SearchSnapshotStore.Snapshot;
import io.lettuce.core.RedisClient;
import io.lettuce.core.api.StatefulRedisConnection;
import io.lettuce.core.api.sync.RedisCommands;
import java.nio.charset.StandardCharsets;
import java.time.Instant;
import java.util.List;
import java.util.UUID;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.Executors;
import java.util.concurrent.TimeUnit;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

class RedisSearchSnapshotStoreIT {
    private static final Instant PUBLISHED = Instant.parse("2026-12-11T01:00:00Z");

    private RedisClient client;
    private StatefulRedisConnection<String, String> connection;
    private String namespace;

    @BeforeEach
    void connect() {
        String url = System.getenv("I02_REDIS_TEST_URL");
        assumeTrue(url != null && !url.isBlank(), "Set I02_REDIS_TEST_URL for the isolated Redis probe");
        client = RedisClient.create(url);
        connection = client.connect();
        namespace = "i0203-search-snapshot-it:" + UUID.randomUUID();
    }

    @AfterEach
    void close() {
        if (connection != null) {
            connection.close();
        }
        if (client != null) {
            client.shutdown();
        }
    }

    @Test
    void publishesBothSlotKeysWithAnAbsoluteTtlAndReusesThemAcrossInstances() {
        RedisCommands<String, String> commands = connection.sync();
        var first = new RedisSearchSnapshotStore(commands, namespace);
        Snapshot published = first.publish("reuse", snapshot(3L, "gen-a", materialCandidate(0),
                metadataCandidate(1)));
        String latest = latest("reuse");
        String record = record("reuse", published.searchId());

        assertThat(commands.exists(latest)).isEqualTo(1L);
        assertThat(commands.exists(record)).isEqualTo(1L);
        assertThat(commands.ttl(latest)).isBetween(1L, 300L);
        assertThat(commands.ttl(record)).isBetween(1L, 300L);
        assertThat(commands.get(latest)).isEqualTo(published.searchId().toString());

        try (StatefulRedisConnection<String, String> secondConnection = client.connect()) {
            var second = new RedisSearchSnapshotStore(secondConnection.sync(), namespace);
            assertThat(second.find("reuse")).contains(published);
        }
        long ttlBeforeRead = commands.pttl(latest);
        assertThat(first.find("reuse")).contains(published);
        assertThat(commands.pttl(latest)).isLessThanOrEqualTo(ttlBeforeRead);

        commands.pexpire(latest, 5_000L);
        commands.pexpire(record, 5_000L);
        assertThat(first.find("reuse")).contains(published);
        assertThat(commands.pttl(latest)).isBetween(1L, 5_000L);
    }

    @Test
    void roundTripsRevisionGenerationAndFullMaterialEvidence() {
        var store = new RedisSearchSnapshotStore(connection.sync(), namespace);
        Snapshot published = store.publish("roundtrip", snapshot(9L, "gen-9", materialCandidate(2),
                metadataCandidate(3)));

        Snapshot found = store.find("roundtrip").orElseThrow();

        assertThat(found).isEqualTo(published);
        assertThat(found.revision()).isEqualTo(9L);
        assertThat(found.generation()).isEqualTo("gen-9");
        PathCandidate evidence = found.items().getFirst().evidence();
        assertThat(evidence.documentKind()).isEqualTo("MATERIAL");
        assertThat(evidence.materialId()).isNotNull();
        assertThat(evidence.materialVersionId()).isNotNull();
        assertThat(evidence.materialEpoch()).isEqualTo(3L);
        assertThat(evidence.firstPublishedAt()).isEqualTo(PUBLISHED.plusSeconds(2));
        assertThat(found.items().getLast().evidence().firstPublishedAt()).isEqualTo(PUBLISHED.plusSeconds(3));
    }

    @Test
    void keepsSupersededVersionsAddressableUntilTheirOriginalTtlWithoutRefreshingThem() {
        RedisCommands<String, String> commands = connection.sync();
        var store = new RedisSearchSnapshotStore(commands, namespace);
        Snapshot old = store.publish("versions", snapshot(4L, "gen-a", materialCandidate(4)));
        commands.pexpire(record("versions", old.searchId()), 60_000L);

        Snapshot newer = store.publish("versions", snapshot(5L, "gen-a", materialCandidate(5)));

        assertThat(newer.searchId()).isNotEqualTo(old.searchId());
        assertThat(store.find("versions")).contains(newer);
        assertThat(store.findById("versions", old.searchId())).contains(old);
        assertThat(store.findById("versions", newer.searchId())).contains(newer);
        assertThat(commands.get(latest("versions"))).isEqualTo(newer.searchId().toString());
        assertThat(commands.pttl(record("versions", old.searchId()))).isBetween(1L, 60_000L);
        assertThat(store.findById("versions", UUID.randomUUID())).isEmpty();
    }

    @Test
    void rejectsALowerRevisionAndNeverWritesItBack() {
        RedisCommands<String, String> commands = connection.sync();
        var store = new RedisSearchSnapshotStore(commands, namespace);
        Snapshot newest = store.publish("lower", snapshot(5L, "gen-a", materialCandidate(6)));
        Snapshot lower = snapshot(4L, "gen-a", materialCandidate(7));

        assertThat(store.publish("lower", lower)).isEqualTo(newest);
        assertThat(store.find("lower")).contains(newest);
        assertThat(store.findById("lower", lower.searchId())).isEmpty();
        assertThat(commands.get(latest("lower"))).isEqualTo(newest.searchId().toString());
        assertThat(commands.exists(record("lower", lower.searchId()))).isZero();
    }

    @Test
    void letsANewGenerationReplaceTheSameRevisionWhileKeepingTheOldId() {
        var store = new RedisSearchSnapshotStore(connection.sync(), namespace);
        Snapshot oldGeneration = store.publish("generation", snapshot(5L, "gen-a", materialCandidate(8)));
        Snapshot newGeneration = store.publish("generation", snapshot(5L, "gen-b", materialCandidate(9)));

        assertThat(newGeneration.searchId()).isNotEqualTo(oldGeneration.searchId());
        assertThat(store.find("generation")).contains(newGeneration);
        assertThat(store.find("generation").orElseThrow().generation()).isEqualTo("gen-b");
        assertThat(store.findById("generation", oldGeneration.searchId())).contains(oldGeneration);
    }

    @Test
    void anIdempotentPublishKeepsTheExistingWinnerAndDoesNotRefreshItsRecordTtl() {
        RedisCommands<String, String> commands = connection.sync();
        var store = new RedisSearchSnapshotStore(commands, namespace);
        Snapshot published = store.publish("idempotent", snapshot(5L, "gen-a", materialCandidate(10)));
        commands.pexpire(record("idempotent", published.searchId()), 60_000L);
        Snapshot retry = snapshot(5L, "gen-a", materialCandidate(11));

        assertThat(store.publish("idempotent", retry)).isEqualTo(published);
        assertThat(store.find("idempotent")).contains(published);
        assertThat(store.findById("idempotent", retry.searchId())).isEmpty();
        assertThat(commands.get(latest("idempotent"))).isEqualTo(published.searchId().toString());
        assertThat(commands.pttl(record("idempotent", published.searchId()))).isBetween(1L, 60_000L);
    }

    @Test
    void restoresTheLatestPointerFromAnExactRecordAndRebuildsAfterFullEviction() {
        RedisCommands<String, String> commands = connection.sync();
        var store = new RedisSearchSnapshotStore(commands, namespace);
        Snapshot published = store.publish("restore", snapshot(5L, "gen-a", materialCandidate(12)));

        commands.del(latest("restore"));
        assertThat(store.find("restore")).isEmpty();
        assertThat(store.findById("restore", published.searchId())).contains(published);

        assertThat(store.publish("restore", published)).isEqualTo(published);
        assertThat(store.find("restore")).contains(published);

        commands.del(latest("restore"), record("restore", published.searchId()));
        assertThat(store.find("restore")).isEmpty();
        assertThat(store.findById("restore", published.searchId())).isEmpty();
        Snapshot rebuilt = store.publish("restore", snapshot(6L, "gen-a", materialCandidate(13)));
        assertThat(rebuilt.revision()).isEqualTo(6L);
        assertThat(store.find("restore")).contains(rebuilt);
    }

    @Test
    void concurrentPublishersConvergeOnTheHighestRevision() throws Exception {
        var first = new RedisSearchSnapshotStore(connection.sync(), namespace);
        Snapshot lower = snapshot(1L, "gen-a", materialCandidate(14));
        Snapshot higher = snapshot(2L, "gen-a", materialCandidate(15));
        Snapshot[] outcomes = new Snapshot[2];
        var start = new CountDownLatch(1);
        try (var executor = Executors.newVirtualThreadPerTaskExecutor()) {
            executor.submit(() -> {
                start.await();
                outcomes[0] = first.publish("race", lower);
                return null;
            });
            executor.submit(() -> {
                try (StatefulRedisConnection<String, String> secondConnection = client.connect()) {
                    start.await();
                    outcomes[1] = new RedisSearchSnapshotStore(secondConnection.sync(), namespace)
                            .publish("race", higher);
                    return null;
                }
            });
            start.countDown();
            executor.shutdown();
            assertThat(executor.awaitTermination(10, TimeUnit.SECONDS)).isTrue();
        }

        assertThat(List.of(outcomes[0].searchId(), outcomes[1].searchId()))
                .containsAnyOf(lower.searchId(), higher.searchId());
        Snapshot winner = first.find("race").orElseThrow();
        assertThat(winner.revision()).isEqualTo(2L);
        assertThat(winner.searchId()).isEqualTo(higher.searchId());
    }

    @Test
    void invalidatesTheExactIdAndTheLatestPointerOnlyWhenItStillPointsAtIt() {
        RedisCommands<String, String> commands = connection.sync();
        var store = new RedisSearchSnapshotStore(commands, namespace);
        Snapshot old = store.publish("invalidate", snapshot(1L, "gen-a", materialCandidate(16)));
        Snapshot newer = store.publish("invalidate", snapshot(2L, "gen-a", materialCandidate(17)));

        store.invalidate("invalidate", UUID.randomUUID());
        assertThat(store.findById("invalidate", old.searchId())).contains(old);
        assertThat(commands.get(latest("invalidate"))).isEqualTo(newer.searchId().toString());

        store.invalidate("invalidate", old.searchId());
        assertThat(store.findById("invalidate", old.searchId())).isEmpty();
        assertThat(commands.exists(record("invalidate", old.searchId()))).isZero();
        assertThat(store.find("invalidate")).contains(newer);

        store.invalidate("invalidate", newer.searchId());
        assertThat(store.find("invalidate")).isEmpty();
        assertThat(store.findById("invalidate", newer.searchId())).isEmpty();
        assertThat(commands.exists(latest("invalidate"))).isZero();
    }

    @Test
    void expiredSnapshotsReadAsEmpty() throws Exception {
        var store = new RedisSearchSnapshotStore(connection.sync(), namespace);
        Snapshot published = store.publish("expire", snapshot(1L, "gen-a", materialCandidate(18)));

        connection.sync().pexpire(latest("expire"), 10L);
        connection.sync().pexpire(record("expire", published.searchId()), 10L);
        Thread.sleep(100L);

        assertThat(store.find("expire")).isEmpty();
        assertThat(store.findById("expire", published.searchId())).isEmpty();
    }

    @Test
    void isolatesFingerprintsAndNamespaces() {
        var store = new RedisSearchSnapshotStore(connection.sync(), namespace);
        Snapshot published = store.publish("same", snapshot(1L, "gen-a", materialCandidate(19)));

        assertThat(store.find("same")).contains(published);
        assertThat(store.find("different")).isEmpty();
        assertThat(store.findById("different", published.searchId())).isEmpty();
        var other = new RedisSearchSnapshotStore(connection.sync(), namespace + ":other");
        assertThat(other.find("same")).isEmpty();
        assertThat(other.findById("same", published.searchId())).isEmpty();
    }

    @Test
    void redisFailuresAreReportedAsUnavailable() {
        RedisClient isolatedClient = RedisClient.create(System.getenv("I02_REDIS_TEST_URL"));
        StatefulRedisConnection<String, String> isolated = isolatedClient.connect();
        var store = new RedisSearchSnapshotStore(isolated.sync(), namespace + ":failure");
        Snapshot candidate = snapshot(1L, "gen-a", materialCandidate(20));
        isolated.close();
        try {
            assertThatThrownBy(() -> store.find("failure"))
                    .isInstanceOf(SearchExceptions.SearchUnavailable.class);
            assertThatThrownBy(() -> store.findById("failure", candidate.searchId()))
                    .isInstanceOf(SearchExceptions.SearchUnavailable.class);
            assertThatThrownBy(() -> store.publish("failure", candidate))
                    .isInstanceOf(SearchExceptions.SearchUnavailable.class);
            assertThatThrownBy(() -> store.invalidate("failure", candidate.searchId()))
                    .isInstanceOf(SearchExceptions.SearchUnavailable.class);
        } finally {
            isolatedClient.shutdown();
        }
    }

    private String latest(String fingerprint) {
        return namespace + ":search:ranking:v1:{" + fingerprint + "}:latest";
    }

    private String record(String fingerprint, UUID searchId) {
        return namespace + ":search:ranking:v1:{" + fingerprint + "}:" + searchId;
    }

    private static Snapshot snapshot(long revision, String generation, SearchCandidate... items) {
        return new Snapshot(UUID.randomUUID(), List.of(items), revision, generation);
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
