package io.github.iy88.project2.search.query;

import static io.github.iy88.project2.search.query.SearchTestDoubles.FakeAdmission;
import static io.github.iy88.project2.search.query.SearchTestDoubles.FakeMaterials;
import static io.github.iy88.project2.search.query.SearchTestDoubles.FakeProjection;
import static io.github.iy88.project2.search.query.SearchTestDoubles.FakeRepository;
import static io.github.iy88.project2.search.query.SearchTestDoubles.FakeScopes;
import static io.github.iy88.project2.search.query.SearchTestDoubles.ScopedCandidate;
import static io.github.iy88.project2.search.query.SearchTestDoubles.TestIds;
import static io.github.iy88.project2.search.query.SearchTestDoubles.scope;
import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import io.github.iy88.project2.contracts.course.CoursePorts;
import io.github.iy88.project2.contracts.course.EmbeddingAdmissionPort;
import io.github.iy88.project2.contracts.course.MaterialPorts;
import io.github.iy88.project2.llm.TextEmbeddingModel;
import io.github.iy88.project2.search.embedding.EmbeddingService;
import io.github.iy88.project2.search.embedding.EmbeddingSettings;
import io.github.iy88.project2.search.embedding.StubEmbeddingBudget;
import io.github.iy88.project2.search.index.GenerationReader;
import io.github.iy88.project2.search.index.IndexGeneration;
import io.github.iy88.project2.search.query.SearchDtos.PublicSearchPage;
import io.lettuce.core.ScriptOutputType;
import io.lettuce.core.api.sync.RedisCommands;
import java.lang.reflect.Proxy;
import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.time.ZoneOffset;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.ExecutionException;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicInteger;
import org.junit.jupiter.api.Test;

class CourseSearchCoalescenceTest {
    private static final Instant NOW = Instant.parse("2026-12-11T01:00:00Z");
    private static final String NAMESPACE = "project2:test";
    private static final IndexGeneration GENERATION = new IndexGeneration("gtest", "model", 3,
            "rag-chunks-gtest-gtest", "ACTIVE");
    private static final UUID CATEGORY = UUID.randomUUID();
    private static final UUID TAG_ONE = UUID.randomUUID();
    private static final UUID TAG_TWO = UUID.randomUUID();
    private static final UUID COURSE_A = UUID.randomUUID();
    private static final UUID CONTENT_A = UUID.randomUUID();
    private static final UUID SECTION_A = UUID.randomUUID();
    private static final UUID COURSE_B = UUID.randomUUID();
    private static final UUID CONTENT_B = UUID.randomUUID();
    private static final UUID SECTION_B = UUID.randomUUID();
    private static final UUID MATERIAL = UUID.randomUUID();
    private static final UUID MATERIAL_VERSION = UUID.randomUUID();

    @Test
    void twoIndependentRedisStoresCoalesceConcurrentColdMissesAndFollowerReusesRank() throws Exception {
        var redis = new SyntheticRedis();
        var backend = backend();
        var leaderModel = new ControllableModel(true);
        var followerModel = new ControllableModel(false);
        var leader = backend.service(new RedisSearchSnapshotStore(redis.commands(), NAMESPACE), leaderModel, new FakeAdmission(NOW));
        var follower = backend.service(new RedisSearchSnapshotStore(redis.commands(), NAMESPACE), followerModel,
                new FakeAdmission(NOW));

        try (var executor = Executors.newVirtualThreadPerTaskExecutor()) {
            Future<PublicSearchPage> first = executor.submit(
                    () -> leader.publicSearch(null, null, "图", 1, 1));
            assertThat(leaderModel.entered.await(5, TimeUnit.SECONDS)).isTrue();
            Future<PublicSearchPage> second = executor.submit(
                    () -> follower.publicSearch(null, null, "图", 1, 1));
            assertThat(redis.awaitEntered.await(5, TimeUnit.SECONDS)).isTrue();
            assertThatThrownBy(() -> second.get(10_200, TimeUnit.MILLISECONDS))
                    .isInstanceOf(java.util.concurrent.TimeoutException.class);
            leaderModel.release.countDown();

            PublicSearchPage owner = first.get(5, TimeUnit.SECONDS);
            PublicSearchPage reused = second.get(5, TimeUnit.SECONDS);
            assertThat(reused).isEqualTo(owner);
            assertThat(leaderModel.calls.get()).isEqualTo(1);
            assertThat(followerModel.calls.get()).isZero();
            assertThat(backend.projection.queries).hasSize(4);
            assertThat(redis.activeLeases()).isZero();

            PublicSearchPage pageTwo = follower.publicSearch(null, null, "图", 2, 1, owner.indexVersion());
            assertThat(pageTwo.page()).isEqualTo(2);
            assertThat(pageTwo.pageResetReason()).isNull();
            assertThat(leaderModel.calls.get()).isEqualTo(1);
            assertThat(followerModel.calls.get()).isZero();
            assertThat(backend.projection.queries).hasSize(4);
        }
    }

    @Test
    void deniedLeaderReleasesItsLeaseSoAnEligibleWaiterBuildsWithItsOwnAccount() throws Exception {
        var redis = new SyntheticRedis();
        var backend = backend();
        var deniedAdmission = new GatedAdmission(true);
        var leaderModel = new ControllableModel(false);
        var followerModel = new ControllableModel(false);
        var leader = backend.service(store(redis, Duration.ofSeconds(1)), leaderModel, deniedAdmission);
        var follower = backend.service(store(redis, Duration.ofSeconds(1)), followerModel, new FakeAdmission(NOW));

        try (var executor = Executors.newVirtualThreadPerTaskExecutor()) {
            Future<PublicSearchPage> failed = executor.submit(
                    () -> leader.publicSearch(null, null, "图", 1, 10));
            assertThat(deniedAdmission.entered.await(5, TimeUnit.SECONDS)).isTrue();
            Future<PublicSearchPage> eligible = executor.submit(
                    () -> follower.publicSearch(null, null, "图", 1, 10));
            assertThat(redis.awaitEntered.await(5, TimeUnit.SECONDS)).isTrue();
            deniedAdmission.release.countDown();

            assertThatThrownBy(() -> failed.get(5, TimeUnit.SECONDS))
                    .isInstanceOf(ExecutionException.class)
                    .hasCauseInstanceOf(SearchExceptions.SearchUnavailable.class);
            PublicSearchPage page = eligible.get(5, TimeUnit.SECONDS);
            assertThat(page.items()).isNotEmpty();
            assertThat(leaderModel.calls.get()).isZero();
            assertThat(followerModel.calls.get()).isEqualTo(1);
            assertThat(redis.activeLeases()).isZero();
        }
    }

    @Test
    void waiterTimeoutFailsClosedWithoutStartingAnotherOutbound() throws Exception {
        var redis = new SyntheticRedis();
        var backend = backend();
        var leaderModel = new ControllableModel(true);
        var followerModel = new ControllableModel(false);
        var leader = backend.service(store(redis, Duration.ofSeconds(1)), leaderModel, new FakeAdmission(NOW));
        var follower = backend.service(new RedisSearchSnapshotStore(redis.commands(), NAMESPACE,
                Duration.ofSeconds(300), Duration.ofMillis(40), Duration.ofMillis(2)), followerModel,
                new FakeAdmission(NOW));

        try (var executor = Executors.newVirtualThreadPerTaskExecutor()) {
            Future<PublicSearchPage> first = executor.submit(
                    () -> leader.publicSearch(null, null, "图", 1, 10));
            assertThat(leaderModel.entered.await(5, TimeUnit.SECONDS)).isTrue();
            Future<PublicSearchPage> waiting = executor.submit(
                    () -> follower.publicSearch(null, null, "图", 1, 10));
            assertThat(redis.awaitEntered.await(5, TimeUnit.SECONDS)).isTrue();

            assertThatThrownBy(() -> waiting.get(3, TimeUnit.SECONDS))
                    .isInstanceOf(ExecutionException.class)
                    .hasCauseInstanceOf(SearchExceptions.SearchUnavailable.class);
            assertThat(followerModel.calls.get()).isZero();
            assertThat(leaderModel.calls.get()).isEqualTo(1);
            assertThat(backend.projection.queries).isEmpty();

            leaderModel.release.countDown();
            PublicSearchPage page = first.get(5, TimeUnit.SECONDS);
            assertThat(page.items()).isNotEmpty();
            assertThat(followerModel.calls.get()).isZero();
            assertThat(backend.projection.queries).hasSize(4);
            assertThat(redis.activeLeases()).isZero();
        }
    }

    private static RedisSearchSnapshotStore store(SyntheticRedis redis, Duration wait) {
        return new RedisSearchSnapshotStore(redis.commands(), NAMESPACE, Duration.ofSeconds(300), wait,
                Duration.ofMillis(5));
    }

    private static Backend backend() {
        var ids = new TestIds(COURSE_A, CONTENT_A, SECTION_A, COURSE_B, CONTENT_B, SECTION_B, MATERIAL,
                MATERIAL_VERSION, CATEGORY);
        List<CoursePorts.ActiveCourse> active = List.of(
                new CoursePorts.ActiveCourse(COURSE_A, CONTENT_A, 1, NOW.plusSeconds(20), CATEGORY,
                        List.of(TAG_ONE)),
                new CoursePorts.ActiveCourse(COURSE_B, CONTENT_B, 1, NOW.plusSeconds(10), CATEGORY,
                        List.of(TAG_TWO)));
        var courses = new SearchTestDoubles.FakeCourses(active, ids);
        var materials = new FakeMaterials(List.of(new MaterialPorts.ActiveMaterial(MATERIAL, MATERIAL_VERSION, 1,
                1, "sha256:file", "讲义")));
        var projection = new FakeProjection(ids);
        Map<UUID, List<ScopedCandidate>> known = new HashMap<>();
        known.put(COURSE_A, List.of(scope(CONTENT_A, 1, 1, "scope-a")));
        known.put(COURSE_B, List.of(scope(CONTENT_B, 1, 1, "scope-b")));
        known.put(MATERIAL, List.of(scope(MATERIAL_VERSION, 1, 1, "scope-m")));
        var scopes = new FakeScopes(known, () -> GENERATION.generation());
        var revision = new AtomicInteger();
        return new Backend(courses, materials, projection, scopes, revision);
    }

    private record Backend(SearchTestDoubles.FakeCourses courses, FakeMaterials materials, FakeProjection projection,
            FakeScopes scopes, AtomicInteger revision) {
        CourseSearchService service(SearchSnapshotStore snapshots, TextEmbeddingModel model,
                EmbeddingAdmissionPort admission) {
            var embedding = new EmbeddingService(model, admission, new FakeRepository(NOW),
                    new EmbeddingSettings("dashscope", "pending-model", 4, 15_000, "rag-chunks-gtest-", "pending",
                            "rag-chunks-gtest-pending"),
                    Clock.fixed(NOW, ZoneOffset.UTC), StubEmbeddingBudget.INSTANCE);
            return new CourseSearchService(courses, materials.port, embedding, projection, scopes,
                    (GenerationReader) () -> java.util.Optional.of(GENERATION), snapshots, revision::get);
        }
    }

    private static final class ControllableModel implements TextEmbeddingModel {
        private final boolean block;
        final CountDownLatch entered = new CountDownLatch(1);
        final CountDownLatch release = new CountDownLatch(1);
        final AtomicInteger calls = new AtomicInteger();

        private ControllableModel(boolean block) {
            this.block = block;
        }

        @Override
        public Result embed(Request request) {
            calls.incrementAndGet();
            entered.countDown();
            if (block) {
                try {
                    if (!release.await(14, TimeUnit.SECONDS)) {
                        throw new AssertionError("The model call was not released");
                    }
                } catch (InterruptedException interrupted) {
                    Thread.currentThread().interrupt();
                    throw new AssertionError("Interrupted while waiting", interrupted);
                }
            }
            float[] vector = new float[request.dimensions()];
            vector[0] = 1;
            return new Result("request", 1L, 1L, List.of(new Item(0, vector)));
        }
    }

    private static final class GatedAdmission implements EmbeddingAdmissionPort {
        private final boolean deny;
        final CountDownLatch entered = new CountDownLatch(1);
        final CountDownLatch release = new CountDownLatch(1);

        private GatedAdmission(boolean deny) {
            this.deny = deny;
        }

        @Override
        public Admission acquire(UUID attemptId, long inputUnits) {
            entered.countDown();
            try {
                if (!release.await(14, TimeUnit.SECONDS)) {
                    throw new AssertionError("The admission call was not released");
                }
            } catch (InterruptedException interrupted) {
                Thread.currentThread().interrupt();
                throw new AssertionError("Interrupted while waiting", interrupted);
            }
            if (deny) {
                return new Denied(Reason.REQUEST_BUDGET, NOW.plusSeconds(30));
            }
            return new Allocated(attemptId, NOW, NOW.plusSeconds(1), NOW.plusSeconds(2));
        }

        @Override
        public boolean verify(Allocated permit) {
            return true;
        }

        @Override
        public void release(UUID permitId) {
        }
    }

    private static final class SyntheticRedis {
        private final Map<String, String> rankings = new HashMap<>();
        private final Map<String, String> leases = new HashMap<>();
        final CountDownLatch awaitEntered = new CountDownLatch(1);

        RedisCommands<String, String> commands() {
            return (RedisCommands<String, String>) Proxy.newProxyInstance(
                    RedisCommands.class.getClassLoader(), new Class<?>[] {RedisCommands.class},
                    (proxy, method, arguments) -> {
                        if (!"eval".equals(method.getName())) {
                            throw new UnsupportedOperationException(method.getName());
                        }
                        return eval((String) arguments[0], (String[]) arguments[2], (String[]) arguments[3]);
                    });
        }

        synchronized int activeLeases() {
            return (int) leases.values().stream().filter(value -> !"FAILED".equals(value)).count();
        }

        private synchronized Object eval(String script, String[] keys, String[] values) {
            if (RedisSearchSnapshotStore.PUBLISH.equals(script)) {
                return publish(keys[0], values);
            }
            if (RedisSearchSnapshotStore.FIND_AND_REFRESH.equals(script)) {
                String current = rankings.get(keys[0]);
                if (current == null || !matches(current, values[0], values[1])) {
                    return null;
                }
                return current;
            }
            if (RedisSearchSnapshotStore.ACQUIRE_BUILD.equals(script)) {
                if (leases.putIfAbsent(keys[0], values[0]) == null) {
                    return "A";
                }
                return "B";
            }
            if (RedisSearchSnapshotStore.RELEASE_BUILD.equals(script)) {
                if (values[0].equals(leases.get(keys[0]))) {
                    leases.remove(keys[0]);
                    return "R";
                }
                return "N";
            }
            if (RedisSearchSnapshotStore.FAIL_BUILD.equals(script)) {
                if (leases.replace(keys[0], values[0], "FAILED")) {
                    return "R";
                }
                return "N";
            }
            if (RedisSearchSnapshotStore.AWAIT_BUILD.equals(script)) {
                return await(keys, values);
            }
            throw new IllegalArgumentException("Unexpected script");
        }

        private String await(String[] keys, String[] values) {
        awaitEntered.countDown();
        String current = rankings.get(keys[0]);
        if (current != null && matches(current, values[0], values[1])) {
            return "S" + current;
        }
        if ("FAILED".equals(leases.get(keys[1]))) {
            return "E";
        }
        return leases.containsKey(keys[1]) ? "W" : "F";
        }

        private String publish(String key, String[] values) {
            String candidate = values[0];
            String current = rankings.get(key);
            if (current == null) {
                rankings.put(key, candidate);
                return "W" + candidate;
            }
            if (current.equals(candidate)) {
                return "R" + current;
            }
            String[] stored = current.split("\\n", 3);
            long storedRevision = Long.parseLong(stored[0]);
            long candidateRevision = Long.parseLong(values[2]);
            if (candidateRevision < storedRevision
                    || (candidateRevision == storedRevision && stored[1].equals(values[3]))) {
                return "R" + current;
            }
            rankings.put(key, candidate);
            return "W" + candidate;
        }

        private static boolean matches(String stored, String revision, String generation) {
            String[] lines = stored.split("\\n", 3);
            return lines.length == 3 && lines[0].equals(revision) && lines[1].equals(generation);
        }
    }
}
