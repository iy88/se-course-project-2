package io.github.iy88.project2.search.query;

import static io.github.iy88.project2.search.query.SearchTestDoubles.FakeAdmission;
import static io.github.iy88.project2.search.query.SearchTestDoubles.FakeMaterials;
import static io.github.iy88.project2.search.query.SearchTestDoubles.FakeModel;
import static io.github.iy88.project2.search.query.SearchTestDoubles.FakeProjection;
import static io.github.iy88.project2.search.query.SearchTestDoubles.FakeRepository;
import static io.github.iy88.project2.search.query.SearchTestDoubles.FakeScopes;
import static io.github.iy88.project2.search.query.SearchTestDoubles.ScopedCandidate;
import static io.github.iy88.project2.search.query.SearchTestDoubles.TestIds;
import static io.github.iy88.project2.search.query.SearchTestDoubles.scope;
import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import io.github.iy88.project2.contracts.course.CoursePorts;
import io.github.iy88.project2.contracts.course.MaterialPorts;
import io.github.iy88.project2.contracts.course.ModelBudgetPort;
import io.github.iy88.project2.contracts.course.ModelCosting;
import io.github.iy88.project2.contracts.course.ModelUsagePort;
import io.github.iy88.project2.search.embedding.EmbeddingService;
import io.github.iy88.project2.search.embedding.EmbeddingSettings;
import io.github.iy88.project2.search.index.GenerationReader;
import io.github.iy88.project2.search.index.IndexGeneration;
import java.math.BigDecimal;
import java.time.Clock;
import java.time.Instant;
import java.time.ZoneOffset;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.atomic.AtomicLong;
import org.junit.jupiter.api.Test;

class CourseSearchBudgetAttributionTest {
    private static final Instant NOW = Instant.parse("2026-12-11T01:00:00Z");
    private static final UUID CATEGORY = UUID.randomUUID();
    private static final UUID TAG_ONE = UUID.randomUUID();
    private static final UUID TAG_TWO = UUID.randomUUID();
    private static final IndexGeneration GENERATION = new IndexGeneration("gtest", "model", 3,
            "rag-chunks-gtest-gtest", "ACTIVE");
    private final UUID courseA = UUID.randomUUID();
    private final UUID contentA = UUID.randomUUID();
    private final UUID sectionA = UUID.randomUUID();
    private final UUID courseB = UUID.randomUUID();
    private final UUID contentB = UUID.randomUUID();
    private final UUID sectionB = UUID.randomUUID();
    private final UUID material = UUID.randomUUID();
    private final UUID materialVersion = UUID.randomUUID();
    private final TestIds ids = new TestIds(courseA, contentA, sectionA, courseB, contentB, sectionB, material,
            materialVersion, CATEGORY);

    @Test
    void onlyARealCacheMissPassesTheTrustedActorAndChargesOnceAcrossPagesAndHits() {
        var fixture = fixture();
        UUID student = UUID.randomUUID();
        UUID otherStudent = UUID.randomUUID();
        UUID admin = UUID.randomUUID();
        ModelBudgetPort.Actor studentActor = ModelBudgetPort.Actor.account(student);
        ModelBudgetPort.Actor otherActor = ModelBudgetPort.Actor.account(otherStudent);
        ModelBudgetPort.Actor adminActor = ModelBudgetPort.Actor.account(admin);

        fixture.service.sessionBrowse(null, null, 1, 10);
        fixture.service.publicBrowse(null, null, null, 10);
        assertThat(fixture.budget.authorizeRequests).isEmpty();
        assertThat(fixture.model.calls).isZero();

        var first = fixture.service.sessionSearch(null, null, "图", 1, 1, null, studentActor);
        assertThat(first.hasNext()).isTrue();
        assertThat(fixture.budget.authorizeRequests).hasSize(1);
        assertThat(fixture.budget.authorizeRequests.getFirst().actor()).isEqualTo(studentActor);
        assertThat(fixture.model.calls).isEqualTo(1);
        int queries = fixture.projection.queries.size();

        // Pagination and a cache hit for another account share the snapshot without another call or charge.
        var second = fixture.service.sessionSearch(null, null, "图", 2, 1, first.indexVersion(), studentActor);
        var other = fixture.service.sessionSearch(null, null, "图", 1, 1, first.indexVersion(), otherActor);
        assertThat(second.page()).isEqualTo(2);
        assertThat(other.page()).isEqualTo(1);
        assertThat(fixture.budget.authorizeRequests).hasSize(1);
        assertThat(fixture.model.calls).isEqualTo(1);
        assertThat(fixture.projection.queries).hasSize(queries);

        // The anonymous audience has its own snapshot and passes the anonymous actor on its miss.
        var publicFirst = fixture.service.publicSearch(null, null, "图", 1, 1);
        assertThat(fixture.budget.authorizeRequests).hasSize(2);
        assertThat(fixture.budget.authorizeRequests.getLast().actor())
                .isEqualTo(ModelBudgetPort.Actor.anonymous());
        var publicSecond = fixture.service.publicSearch(null, null, "图", 2, 1, publicFirst.indexVersion());
        assertThat(publicSecond.page()).isEqualTo(2);
        assertThat(fixture.budget.authorizeRequests).hasSize(2);

        // A trusted request context carries the admin account without paying at the search layer.
        var adminPage = SearchActorContext.withActor(adminActor,
                () -> fixture.service.sessionSearch(null, null, "管理员", 1, 10));
        assertThat(adminPage.items()).isNotEmpty();
        assertThat(fixture.budget.authorizeRequests).hasSize(3);
        assertThat(fixture.budget.authorizeRequests.getLast().actor()).isEqualTo(adminActor);
    }

    @Test
    void budgetDenialIsABusinessErrorAndDoesNotCallTheProvider() {
        var fixture = fixture();
        UUID student = UUID.randomUUID();
        ModelBudgetPort.Actor actor = ModelBudgetPort.Actor.account(student);
        fixture.budget.denied = new ModelBudgetPort.Denied(ModelBudgetPort.DenialReason.BUDGET_EXCEEDED,
                Set.of(ModelBudgetPort.WindowType.FIVE_HOUR), NOW.plusSeconds(90), 90L);
        assertThatThrownBy(() -> fixture.service.sessionSearch(null, null, "图", 1, 10, null, actor))
                .isInstanceOfSatisfying(SearchExceptions.ModelBudgetExceeded.class,
                        exceeded -> assertThat(exceeded.retryAfterSeconds()).isEqualTo(90L));
        assertThat(fixture.model.calls).isZero();

        fixture.budget.denied = new ModelBudgetPort.Denied(ModelBudgetPort.DenialReason.BUDGET_CONCURRENCY_LIMITED,
                Set.of(ModelBudgetPort.WindowType.SEVEN_DAY), null, null);
        assertThatThrownBy(() -> fixture.service.sessionSearch(null, null, "图", 1, 10, null, actor))
                .isInstanceOf(SearchExceptions.ModelBudgetConcurrencyLimited.class);
        assertThat(fixture.model.calls).isZero();
    }

    private Fixture fixture() {
        var revision = new AtomicLong();
        var courses = new SearchTestDoubles.FakeCourses(List.of(
                active(courseA, contentA, TAG_ONE, NOW.plusSeconds(20)),
                active(courseB, contentB, TAG_TWO, NOW.plusSeconds(10))), ids);
        var materials = new FakeMaterials(List.of(new MaterialPorts.ActiveMaterial(material, materialVersion, 1,
                1, "sha256:file", "讲义")));
        var projection = new FakeProjection(ids);
        Map<UUID, List<ScopedCandidate>> known = new HashMap<>();
        known.put(courseA, List.of(scope(contentA, 1, 1, "scope-a")));
        known.put(courseB, List.of(scope(contentB, 1, 1, "scope-b")));
        known.put(material, List.of(scope(materialVersion, 1, 1, "scope-m")));
        var scopes = new FakeScopes(known, () -> GENERATION.generation());
        var model = new FakeModel();
        var budget = new RecordingBudget();
        var embedding = new EmbeddingService(model, new FakeAdmission(NOW), new FakeRepository(NOW),
                new EmbeddingSettings("dashscope", "pending-model", 4, 1000, "rag-chunks-gtest-", "pending",
                        "rag-chunks-gtest-pending"),
                Clock.fixed(NOW, ZoneOffset.UTC), budget);
        var snapshots = new FakeSnapshotStore();
        var service = new CourseSearchService(courses, materials.port, embedding, projection, scopes,
                (GenerationReader) () -> java.util.Optional.of(GENERATION), snapshots, revision::get);
        return new Fixture(service, projection, model, budget);
    }

    private CoursePorts.ActiveCourse active(UUID courseId, UUID contentId, UUID tag, Instant firstPublishedAt) {
        return new CoursePorts.ActiveCourse(courseId, contentId, 1, firstPublishedAt, CATEGORY, List.of(tag));
    }

    private record Fixture(CourseSearchService service, FakeProjection projection, FakeModel model,
            RecordingBudget budget) { }

    private static final class RecordingBudget implements ModelBudgetPort {
        final List<AuthorizationRequest> authorizeRequests = new ArrayList<>();
        Denied denied;

        @Override
        public Decision authorize(AuthorizationRequest request) {
            authorizeRequests.add(request);
            if (denied != null) {
                return denied;
            }
            String pricing = "price-test";
            BigDecimal estimated = ModelCosting.estimateForInputUnits(request.estimatedTokens());
            boolean exempt = request.actor().type() != ActorType.ACCOUNT;
            Authorization authorization = new Authorization(request.attemptId(), BudgetMode.STUDENT_OR_TEACHER,
                    exempt, request.actor().accountId(), pricing, UUID.randomUUID(), 1, 1, 1, null, null,
                    estimated, NOW, request.sendBefore());
            return new Authorized(authorization);
        }

        @Override
        public UsageRecord settle(Settlement settlement) {
            return new UsageRecord(settlement.attemptId(), UUID.randomUUID(), "SETTLED", BigDecimal.ZERO,
                    settlement.costPoints(), BigDecimal.ZERO, BudgetMode.STUDENT_OR_TEACHER, null, "price-test");
        }

        @Override
        public void release(UUID attemptId, ReleaseBasis basis) {
        }
    }
}
