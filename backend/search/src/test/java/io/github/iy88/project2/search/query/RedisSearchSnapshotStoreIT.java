package io.github.iy88.project2.search.query;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.junit.jupiter.api.Assumptions.assumeTrue;

import io.github.iy88.project2.contracts.course.CoursePorts;
import io.github.iy88.project2.search.query.SearchDtos.CourseCategory;
import io.github.iy88.project2.search.query.SearchSnapshotStore.BuildLease;
import io.github.iy88.project2.search.query.SearchSnapshotStore.Snapshot;
import io.lettuce.core.RedisClient;
import io.lettuce.core.api.StatefulRedisConnection;
import io.lettuce.core.api.sync.RedisCommands;
import java.nio.charset.StandardCharsets;
import java.time.Duration;
import java.time.Instant;
import java.util.List;
import java.util.UUID;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.Executors;
import java.util.concurrent.TimeUnit;
import java.util.stream.IntStream;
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
    void renewsTheMatchingVersionOnlyAcrossInstances() {
        RedisCommands<String, String> commands = connection.sync();
        var first = new RedisSearchSnapshotStore(commands, namespace);
        Snapshot published = first.publish("reuse", snapshot(3L, "gen-a", materialCandidate(0),
                metadataCandidate(1)));
        String key = key("reuse");

        assertThat(commands.keys(namespace + "*")).containsExactly(key);
        assertThat(commands.ttl(key)).isBetween(1L, 300L);
        assertThat(key).contains(":search:ranking:v2:{").doesNotContain(":latest");

        commands.pexpire(key, 5_000L);
        assertThat(first.findAndRefresh("reuse", 4L, "gen-a")).isEmpty();
        assertThat(first.findAndRefresh("reuse", 3L, "gen-b")).isEmpty();
        assertThat(commands.pttl(key)).isBetween(1L, 5_000L);
        try (StatefulRedisConnection<String, String> secondConnection = client.connect()) {
            var second = new RedisSearchSnapshotStore(secondConnection.sync(), namespace);
            assertThat(second.findAndRefresh("reuse", 3L, "gen-a")).contains(published);
        }
        assertThat(commands.pttl(key)).isBetween(290_000L, 300_000L);
    }

    @Test
    void roundTripsTheBoundedRankingRevisionGenerationAndMaterialEvidence() {
        var store = new RedisSearchSnapshotStore(connection.sync(), namespace);
        List<SearchCandidate> candidates = IntStream.range(0, 150)
                .mapToObj(RedisSearchSnapshotStoreIT::materialCandidate).toList();
        Snapshot published = store.publish("roundtrip", snapshot(9L, "gen-9", candidates.toArray(SearchCandidate[]::new)));

        Snapshot found = store.findAndRefresh("roundtrip", 9L, "gen-9").orElseThrow();

        assertThat(found).isEqualTo(published);
        assertThat(found.items()).hasSize(SearchSnapshotStore.MAX_ITEMS);
        assertThat(found.revision()).isEqualTo(9L);
        assertThat(found.generation()).isEqualTo("gen-9");
        PathCandidate evidence = found.items().getFirst().evidence();
        assertThat(evidence.documentKind()).isEqualTo("MATERIAL");
        assertThat(evidence.materialId()).isNotNull();
        assertThat(evidence.materialVersionId()).isNotNull();
        assertThat(evidence.materialEpoch()).isEqualTo(1L);
        assertThat(evidence.firstPublishedAt()).isEqualTo(PUBLISHED);
        assertThat(found.items().getLast().evidence().firstPublishedAt())
                .isEqualTo(PUBLISHED.plusSeconds(SearchSnapshotStore.MAX_ITEMS - 1L));
    }

    @Test
    void ordersRevisionsAndReplacesOnlyANewerGenerationAtomically() {
        RedisCommands<String, String> commands = connection.sync();
        var store = new RedisSearchSnapshotStore(commands, namespace);
        Snapshot newest = store.publish("lower", snapshot(5L, "gen-a", materialCandidate(4)));
        Snapshot lower = snapshot(4L, "gen-a", materialCandidate(5));
        commands.pexpire(key("lower"), 60_000L);
        assertThat(store.publish("lower", lower)).isEqualTo(newest);
        assertThat(commands.pttl(key("lower"))).isBetween(1L, 60_000L);
        assertThat(store.findAndRefresh("lower", 5L, "gen-a")).contains(newest);

        long precise = 9_007_199_254_740_992L;
        Snapshot lowerBig = store.publish("bigint", snapshot(precise, "gen-a", materialCandidate(17)));
        Snapshot higher = snapshot(precise + 1, "gen-a", materialCandidate(18));
        assertThat(store.publish("bigint", higher)).isEqualTo(higher);
        assertThat(store.findAndRefresh("bigint", precise + 1, "gen-a")).contains(higher);
        assertThat(lowerBig.revision()).isEqualTo(precise);

        Snapshot oldGeneration = store.publish("generation", snapshot(5L, "gen-a", materialCandidate(6)));
        Snapshot newGeneration = store.publish("generation", snapshot(5L, "gen-b", materialCandidate(7)));
        assertThat(store.findAndRefresh("generation", 5L, "gen-b")).contains(newGeneration);
        assertThat(store.findAndRefresh("generation", 5L, "gen-a")).isEmpty();
        assertThat(oldGeneration.items()).isNotEqualTo(newGeneration.items());
    }

    @Test
    void anIdempotentPublishKeepsTheExistingWinnerAndDoesNotRefreshItsTtl() {
        RedisCommands<String, String> commands = connection.sync();
        var store = new RedisSearchSnapshotStore(commands, namespace);
        Snapshot published = store.publish("idempotent", snapshot(5L, "gen-a", materialCandidate(8)));
        commands.pexpire(key("idempotent"), 60_000L);
        Snapshot retry = snapshot(5L, "gen-a", materialCandidate(9));

        assertThat(store.publish("idempotent", retry)).isEqualTo(published);
        assertThat(commands.pttl(key("idempotent"))).isBetween(1L, 60_000L);
        assertThat(store.findAndRefresh("idempotent", 5L, "gen-a")).contains(published);
    }

    @Test
    void rejectsAMalformedRecordRatherThanTreatingItAsACacheMiss() {
        var store = new RedisSearchSnapshotStore(connection.sync(), namespace);
        connection.sync().setex(key("bad"), 30, "not-a-ranking");
        assertThatThrownBy(() -> store.findAndRefresh("bad", 1L, "gen-a"))
                .isInstanceOf(SearchExceptions.SearchUnavailable.class);
        assertThat(connection.sync().ttl(key("bad"))).isBetween(1L, 30L);
    }

    @Test
    void concurrentPublishersConvergeOnTheHighestRevision() throws Exception {
        var first = new RedisSearchSnapshotStore(connection.sync(), namespace);
        Snapshot lower = snapshot(1L, "gen-a", materialCandidate(12));
        Snapshot higher = snapshot(2L, "gen-a", materialCandidate(13));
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

        assertThat(List.of(outcomes[0], outcomes[1])).contains(higher);
        Snapshot winner = first.findAndRefresh("race", 2L, "gen-a").orElseThrow();
        assertThat(winner.revision()).isEqualTo(2L);
        assertThat(winner).isEqualTo(higher);
    }

    @Test
    void expiredSnapshotsReadAsEmpty() throws Exception {
        var store = new RedisSearchSnapshotStore(connection.sync(), namespace);
        store.publish("expire", snapshot(1L, "gen-a", materialCandidate(14)));

        connection.sync().pexpire(key("expire"), 10L);
        Thread.sleep(100L);

        assertThat(store.findAndRefresh("expire", 1L, "gen-a")).isEmpty();
    }

    @Test
    void isolatesFingerprintsAndNamespaces() {
        var store = new RedisSearchSnapshotStore(connection.sync(), namespace);
        Snapshot published = store.publish("same", snapshot(1L, "gen-a", materialCandidate(15)));

        assertThat(store.findAndRefresh("same", 1L, "gen-a")).contains(published);
        assertThat(store.findAndRefresh("different", 1L, "gen-a")).isEmpty();
        var other = new RedisSearchSnapshotStore(connection.sync(), namespace + ":other");
        assertThat(other.findAndRefresh("same", 1L, "gen-a")).isEmpty();
    }

    @Test
    void redisFailuresAreReportedAsUnavailable() {
        RedisClient isolatedClient = RedisClient.create(System.getenv("I02_REDIS_TEST_URL"));
        StatefulRedisConnection<String, String> isolated = isolatedClient.connect();
        var store = new RedisSearchSnapshotStore(isolated.sync(), namespace + ":failure");
        Snapshot candidate = snapshot(1L, "gen-a", materialCandidate(16));
        isolated.close();
        try {
            assertThatThrownBy(() -> store.findAndRefresh("failure", 1L, "gen-a"))
                    .isInstanceOf(SearchExceptions.SearchUnavailable.class);
            assertThatThrownBy(() -> store.publish("failure", candidate))
                    .isInstanceOf(SearchExceptions.SearchUnavailable.class);
        } finally {
            isolatedClient.shutdown();
        }
    }

    @Test
    void coalescesBuildLeaseAcrossIndependentConnectionsAndComparesTheOwner() {
        RedisCommands<String, String> commands = connection.sync();
        var first = new RedisSearchSnapshotStore(commands, namespace);
        try (StatefulRedisConnection<String, String> secondConnection = client.connect()) {
            var second = new RedisSearchSnapshotStore(secondConnection.sync(), namespace);
            BuildLease firstLease = first.tryAcquireBuild("build", 3L, "gen-a").orElseThrow();

            assertThat(second.tryAcquireBuild("build", 3L, "gen-a")).isEmpty();
            assertThat(second.tryAcquireBuild("build", 4L, "gen-a")).isEmpty();
            assertThat(second.tryAcquireBuild("build", 3L, "gen-b")).isEmpty();
            String leaseKey = namespace + ":search:ranking:v2:{build}:build";
            assertThat(commands.pttl(leaseKey)).isBetween(1L, 300_000L);

            first.releaseBuild(firstLease);
            BuildLease secondLease = second.tryAcquireBuild("build", 3L, "gen-a").orElseThrow();
            first.releaseBuild(firstLease);
            assertThat(commands.exists(leaseKey)).isEqualTo(1L);
            assertThat(second.tryAcquireBuild("build", 3L, "gen-a")).isEmpty();
            second.releaseBuild(secondLease);
            assertThat(commands.exists(leaseKey)).isZero();
        }
    }

    @Test
    void awaitsAPublishedRankingOrLeaseReleaseWithABoundedWait() {
        RedisCommands<String, String> commands = connection.sync();
        var first = new RedisSearchSnapshotStore(commands, namespace);
        var bounded = new RedisSearchSnapshotStore(commands, namespace, Duration.ofSeconds(300),
                Duration.ofMillis(100), Duration.ofMillis(5));
        BuildLease lease = first.tryAcquireBuild("await", 5L, "gen-a").orElseThrow();

        assertThatThrownBy(() -> bounded.awaitBuild("await", 5L, "gen-a"))
                .isInstanceOf(SearchExceptions.SearchUnavailable.class);
        first.releaseBuild(lease);
        assertThat(bounded.awaitBuild("await", 5L, "gen-a")).isEmpty();

        Snapshot published = first.publish("await", snapshot(5L, "gen-a", materialCandidate(20)));
        assertThat(bounded.awaitBuild("await", 5L, "gen-a")).contains(published);
    }

    private String key(String fingerprint) {
        return namespace + ":search:ranking:v2:{" + fingerprint + "}";
    }

    private static Snapshot snapshot(long revision, String generation, SearchCandidate... items) {
        return new Snapshot(List.of(items), revision, generation);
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
