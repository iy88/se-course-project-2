package io.github.iy88.project2.feedback;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

import io.github.iy88.project2.contracts.course.FeedbackPorts;
import io.github.iy88.project2.core.security.access.AccessLevel;
import io.github.iy88.project2.feedback.stats.FeedbackMetrics;
import io.github.iy88.project2.notification.ActiveAdministratorReader;
import io.github.iy88.project2.notification.NotificationRegistration;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Instant;
import java.time.OffsetDateTime;
import java.time.ZoneOffset;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.Properties;
import java.util.UUID;

import org.flywaydb.core.Flyway;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.condition.EnabledIfSystemProperty;
import org.postgresql.ds.PGSimpleDataSource;
import org.springframework.boot.autoconfigure.EnableAutoConfiguration;
import org.springframework.boot.persistence.autoconfigure.EntityScan;
import org.springframework.context.annotation.AnnotationConfigApplicationContext;
import org.springframework.context.annotation.Configuration;
import org.springframework.core.env.MapPropertySource;
import org.springframework.jdbc.core.JdbcTemplate;

/**
 * Exercises the feedback lifecycle against a disposable PostgreSQL database with the formal Flyway
 * migrations. Run with -Dit.dbInitEnvFile=<admin env file> pointing at a local maintenance database.
 */
@EnabledIfSystemProperty(named = "it.dbInitEnvFile", matches = ".+")
class FeedbackPersistenceIT {

    @Test
    void submitsHandlesAndDisputesFeedbackAgainstRealPostgres() throws Exception {
        var admin = AdminSettings.load(Path.of(System.getProperty("it.dbInitEnvFile")));
        String suffix = UUID.randomUUID().toString().replace("-", "");
        String database = "sk_i02_feedback_" + suffix;
        var adminJdbc = new JdbcTemplate(admin.source(admin.database()));
        try {
            adminJdbc.execute("CREATE DATABASE " + database);
            var source = admin.source(database);
            assertThat(migrate(source)).isPositive();
            assertThat(migrate(source)).isZero();

            UUID course = UUID.randomUUID();
            UUID content = UUID.randomUUID();
            UUID student = UUID.randomUUID();
            UUID maintainer = UUID.randomUUID();
            UUID administrator = UUID.randomUUID();
            var evidence = mock(FeedbackPorts.TargetEvidence.class);
            when(evidence.resolve(any(), any(), any())).thenAnswer(invocation -> {
                FeedbackPorts.Target target = invocation.getArgument(1);
                return new FeedbackPorts.Evidence(target, "数据结构示例课", null, List.of(), List.of(maintainer));
            });
            var actors = mock(FeedbackActors.class);
            when(actors.find(any())).thenAnswer(invocation -> {
                UUID accountId = invocation.getArgument(0);
                String role = accountId.equals(administrator) ? "admin" : "teacher";
                return Optional.of(new FeedbackActors.Actor(accountId, "示例处理人", role, "handler@example.test"));
            });
            var registration = mock(NotificationRegistration.class);
            var administrators = mock(ActiveAdministratorReader.class);
            when(administrators.listActiveAdministratorIds()).thenReturn(Set.of(administrator));
            var eligibility = mock(FeedbackEligibility.class);
            when(eligibility.eligibleHandler(any())).thenReturn(true);

            try (var context = context(source, evidence, actors, registration, administrators, eligibility)) {
                var submissions = context.getBean(FeedbackSubmissions.class);
                var handling = context.getBean(FeedbackHandling.class);
                var queries = context.getBean(FeedbackQueries.class);
                var metrics = context.getBean(FeedbackMetrics.class);
                var statistics = context.getBean(FeedbackStatistics.class);

                var request = new FeedbackCommands.SubmitFeedback("course", course, "course_metadata",
                        "第 2 章正文与资料不一致", content, null, List.of());
                var submitted = submissions.submit(student, AccessLevel.STUDENT, "key-1", request);
                assertThat(submitted.stage()).isEqualTo("pending");
                assertThat(submitted.assignee().id()).isEqualTo(maintainer);
                assertThat(submitted.duplicate()).isFalse();
                UUID feedbackId = submitted.feedbackId();

                assertThat(submissions.submit(student, AccessLevel.STUDENT, "key-1", request).feedbackId())
                        .isEqualTo(feedbackId);

                assertThatThrownBy(() -> submissions.submit(student, AccessLevel.STUDENT, "key-1",
                        new FeedbackCommands.SubmitFeedback("course", course, "course_metadata", "另一段说明",
                                content, null, List.of())))
                        .isInstanceOfSatisfying(FeedbackFailure.class, failure ->
                                assertThat(failure.code()).isEqualTo("IDEMPOTENCY_KEY_REUSED"));

                assertThat(queries.mine(student, null, 1, 20).total()).isEqualTo(1);
                var detail = queries.detail(student, AccessLevel.STUDENT, feedbackId);
                assertThat(detail).isInstanceOf(FeedbackViews.StudentFeedbackDetail.class);
                assertThat(queries.inbox(administrator, AccessLevel.ADMIN, null, 1, 20).total()).isEqualTo(1);

                var accepted = handling.accept(maintainer, AccessLevel.TEACHER, feedbackId, null);
                assertThat(accepted.stage()).isEqualTo("in_progress");

                var transfer = handling.assign(maintainer, AccessLevel.TEACHER, feedbackId,
                        new FeedbackCommands.Assignment("request_transfer", "需要课程负责人复核", accepted.revision(),
                                null));
                assertThat(transfer.pendingTransferRequest()).isNotNull();
                var handler = (FeedbackViews.HandlerFeedbackDetail) queries.detail(
                        maintainer, AccessLevel.TEACHER, feedbackId);
                assertThat(handler.pendingTransferRequest().requestId())
                        .isEqualTo(transfer.pendingTransferRequest().requestId());
                var takeover = handling.assign(administrator, AccessLevel.ADMIN, feedbackId,
                        new FeedbackCommands.Assignment("take_over", "管理员接管", transfer.revision(), null));
                assertThat(takeover.assignee().id()).isEqualTo(administrator);
                assertCandidateRevalidation(handling, queries, eligibility, feedbackId, maintainer,
                        administrator, student, takeover.revision());
                var reassigned = handling.assign(administrator, AccessLevel.ADMIN, feedbackId,
                        new FeedbackCommands.Assignment("reassign", "转回课程维护人", takeover.revision(), maintainer));
                assertThat(reassigned.assignee().id()).isEqualTo(maintainer);
                assertThat(queries.mine(student, null, 1, 10).items().getFirst().handler().id()).isEqualTo(maintainer);

                var concluded = handling.conclude(maintainer, AccessLevel.TEACHER, feedbackId,
                        new FeedbackCommands.Conclusion("已修正章节正文", "按新草稿重新送审", true,
                                reassigned.revision()));
                assertThat(concluded.stage()).isEqualTo("replied");

                var disputed = handling.dispute(student, AccessLevel.STUDENT, feedbackId,
                        new FeedbackCommands.Dispute("修正后的正文仍与资料不一致"));
                assertThat(disputed.stage()).isEqualTo("in_progress");
                assertThat(disputed.disputeCount()).isEqualTo(1);

                assertStatistics(metrics, statistics);
                var jdbc = new JdbcTemplate(source);
                assertAsiaShanghaiBoundaries(statistics, jdbc, administrator);
                assertConcurrentSubmissionIsIdempotent(submissions, jdbc, student, course, content);
                context.getBean(QaFeedbackScenario.class).exercise(context, student, administrator);
                assertSelfAssignment(submissions, queries, handling, maintainer);
            }
        } finally {
            adminJdbc.execute("DROP DATABASE IF EXISTS " + database + " WITH (FORCE)");
        }
    }

    private static void assertStatistics(FeedbackMetrics metrics, FeedbackStatistics statistics) {
        Instant now = Instant.now();
        var snapshot = metrics.snapshot(now.minusSeconds(3600), now.plusSeconds(60));
        assertThat(snapshot.total()).isEqualTo(1);
        assertThat(snapshot.inProgress()).isEqualTo(1);
        assertThat(snapshot.disputeCount()).isEqualTo(1);
        var statisticsView = statistics.read(now.minusSeconds(3600), now.plusSeconds(60));
        assertThat(statisticsView.totals().total()).isEqualTo(1);
        assertThat(statisticsView.daily()).isNotEmpty();
    }

    private static void assertSelfAssignment(FeedbackSubmissions submissions, FeedbackQueries queries,
            FeedbackHandling handling, UUID teacher) {
        var level = AccessLevel.TEACHER;
        var request = new FeedbackCommands.SubmitFeedback("course", UUID.randomUUID(), "course_metadata",
                "本人维护的课程", UUID.randomUUID(), null, List.of());
        var id = submissions.submit(teacher, level, "self", request).feedbackId();
        assertThat(queries.mine(teacher, null, 1, 20).items()).anyMatch(item -> item.feedbackId().equals(id));
        assertThat(queries.inbox(teacher, level, null, 1, 20).items()).anyMatch(item -> item.feedbackId().equals(id));
        var own = (FeedbackViews.StudentFeedbackDetail) queries.detail(teacher, level, id);
        assertThat(own.assignee().id()).isEqualTo(teacher);
        var accepted = handling.accept(teacher, level, id, own.revision());
        handling.conclude(teacher, level, id, new FeedbackCommands.Conclusion(
                "已修正", "核对讲义", true, accepted.revision()));
        var reply = (FeedbackViews.StudentFeedbackDetail) queries.detail(teacher, level, id);
        assertThat(reply.canDispute()).isTrue();
        assertThat(handling.dispute(teacher, level, id, new FeedbackCommands.Dispute("仍需更正")).stage())
                .isEqualTo("in_progress");
    }

    private static void assertCandidateRevalidation(FeedbackHandling handling, FeedbackQueries queries,
            FeedbackEligibility eligibility, UUID feedbackId, UUID maintainer, UUID administrator,
            UUID student, long revision) {
        assertThat(handling.assignmentCandidates(administrator, AccessLevel.ADMIN, feedbackId))
                .extracting(FeedbackViews.AssignmentCandidate::accountId).containsExactly(maintainer);
        when(eligibility.eligibleHandler(maintainer)).thenReturn(false);
        assertThatThrownBy(() -> handling.assign(administrator, AccessLevel.ADMIN, feedbackId,
                new FeedbackCommands.Assignment("reassign", "资格已失效", revision, maintainer)))
                .isInstanceOfSatisfying(FeedbackFailure.class, failure ->
                        assertThat(failure.status()).isEqualTo(409));
        assertThat(queries.mine(student, null, 1, 10).items().getFirst().handler().id())
                .isEqualTo(administrator);
        when(eligibility.eligibleHandler(maintainer)).thenReturn(true);
    }

    private static void assertAsiaShanghaiBoundaries(FeedbackStatistics statistics, JdbcTemplate jdbc,
            UUID administrator) {
        var from = Instant.parse("2026-12-01T00:00:00Z");
        var to = Instant.parse("2026-12-04T00:00:00Z");
        UUID firstFeedback = UUID.randomUUID();
        insertFeedback(jdbc, firstFeedback, Instant.parse("2026-12-01T15:59:59Z"), "b");
        insertFeedback(jdbc, UUID.randomUUID(), Instant.parse("2026-12-03T16:00:00Z"), "c");
        jdbc.update("""
                INSERT INTO public.feedback_event
                    (event_id, feedback_id, event_type, actor_id, actor_name, actor_role,
                     from_stage, to_stage, event_note, event_revision, occurred_at)
                VALUES (?, ?, 'CONCLUDED', ?, '管理员', 'ADMIN', 'IN_PROGRESS', 'REPLIED', NULL, 1, ?)
                """, UUID.randomUUID(), firstFeedback, administrator,
                OffsetDateTime.ofInstant(Instant.parse("2026-12-03T16:00:00Z"), ZoneOffset.UTC));

        var boundary = statistics.read(from, to);
        assertThat(boundary.daily()).hasSize(2);
        assertThat(boundary.daily().getFirst().bucketFrom()).isEqualTo(from);
        assertThat(boundary.daily().getFirst().bucketTo()).isEqualTo(Instant.parse("2026-12-01T16:00:00Z"));
        assertThat(boundary.daily().getFirst().submitted()).isOne();
        assertThat(boundary.daily().getFirst().replied()).isZero();
        assertThat(boundary.daily().getLast().bucketFrom()).isEqualTo(Instant.parse("2026-12-03T16:00:00Z"));
        assertThat(boundary.daily().getLast().bucketTo()).isEqualTo(to);
        assertThat(boundary.daily().getLast().submitted()).isOne();
        assertThat(boundary.daily().getLast().replied()).isOne();
        Instant start = Instant.parse("2026-12-03T15:25:00Z");
        var hourly = statistics.read(start, start.plusSeconds(86400));
        assertThat(hourly.daily().getFirst().bucketFrom()).isEqualTo(start);
        assertThat(hourly.daily().getFirst().bucketTo()).isEqualTo(start.plusSeconds(3600));
        assertThat(hourly.daily().getFirst().replied()).isOne();
        assertThat(hourly.daily().getFirst().submitted()).isOne();
    }

    private static void insertFeedback(JdbcTemplate jdbc, UUID feedbackId, Instant submittedAt, String fingerprint) {
        jdbc.update("""
                INSERT INTO public.feedback
                    (feedback_id, submitter_id, target_type, target_id, target_label, feedback_type,
                     feedback_description, feedback_stage, feedback_revision, evidence_fingerprint,
                     initial_transfer_reason, submitted_at, updated_at)
                VALUES (?, ?, 'COURSE', ?, '边界课程', 'COURSE_METADATA', '边界验收', 'PENDING', 1, ?, '测试兜底', ?, ?)
                """, feedbackId, UUID.randomUUID(), UUID.randomUUID(), fingerprint.repeat(64),
                OffsetDateTime.ofInstant(submittedAt, ZoneOffset.UTC),
                OffsetDateTime.ofInstant(submittedAt, ZoneOffset.UTC));
    }

    /** Two transactions submit the same idempotency key at once; one row and one receipt remain. */
    private static void assertConcurrentSubmissionIsIdempotent(FeedbackSubmissions submissions, JdbcTemplate jdbc,
            UUID student, UUID course, UUID content) throws Exception {
        var request = new FeedbackCommands.SubmitFeedback("section", UUID.randomUUID(), "section_content",
                "并发提交的纠错说明", content, course, List.of());
        var latch = new CountDownLatch(1);
        ExecutorService pool = Executors.newFixedThreadPool(2);
        try {
            List<Future<FeedbackViews.FeedbackSubmitResult>> futures = new ArrayList<>();
            for (int index = 0; index < 2; index++) {
                futures.add(pool.submit(() -> {
                    latch.await();
                    return submissions.submit(student, AccessLevel.STUDENT, "concurrent-key", request);
                }));
            }
            latch.countDown();
            UUID first = futures.get(0).get().feedbackId();
            UUID second = futures.get(1).get().feedbackId();
            assertThat(second).isEqualTo(first);
        } finally {
            pool.shutdownNow();
        }
        assertThat(jdbc.queryForObject("SELECT count(*) FROM public.feedback WHERE submission_idempotency_key = ?",
                Integer.class, "concurrent-key")).isEqualTo(1);
    }

    private static AnnotationConfigApplicationContext context(PGSimpleDataSource source,
            FeedbackPorts.TargetEvidence evidence, FeedbackActors actors, NotificationRegistration registration,
            ActiveAdministratorReader administrators, FeedbackEligibility eligibility) {
        var context = new AnnotationConfigApplicationContext();
        context.getEnvironment().getPropertySources().addFirst(new MapPropertySource("feedback-it", Map.of(
                "spring.flyway.enabled", "false",
                "spring.jpa.hibernate.ddl-auto", "none",
                "spring.jpa.open-in-view", "false")));
        context.registerBean(PGSimpleDataSource.class, () -> source);
        context.registerBean(FeedbackPorts.TargetEvidence.class, () -> evidence);
        context.registerBean(FeedbackPorts.TargetDescriptions.class,
                () -> (target, materials) -> new FeedbackPorts.TargetDescription(List.of(), List.of()));
        context.registerBean(FeedbackPorts.MaterialRevisions.class,
                () -> (feedbackId, materialIds) -> List.of());
        context.registerBean(QaFeedbackScenario.class, () -> new QaFeedbackScenario(new JdbcTemplate(source),
                context.getBean(jakarta.persistence.EntityManager.class), context.getBean(QaEvidenceScope.class)));
        context.registerBean(FeedbackActors.class, () -> actors);
        context.registerBean(NotificationRegistration.class, () -> registration);
        context.registerBean(ActiveAdministratorReader.class, () -> administrators);
        context.registerBean(FeedbackEligibility.class, () -> eligibility);
        context.register(JpaIntegrationConfiguration.class, FeedbackRepository.class, FeedbackTargets.class,
                FeedbackSubmissions.class, FeedbackSubmissionStore.class, FeedbackSubmissionWriter.class,
                FeedbackHandling.class, FeedbackQueries.class, FeedbackMaterialScope.class, QaEvidenceScope.class,
                JpaFeedbackMetrics.class, FeedbackStatistics.class);
        context.refresh();
        return context;
    }

    @Configuration(proxyBeanMethods = false)
    @EnableAutoConfiguration
    @EntityScan(basePackages = "io.github.iy88.project2.feedback")
    static class JpaIntegrationConfiguration {
    }

    private static int migrate(PGSimpleDataSource source) {
        return Flyway.configure().dataSource(source).defaultSchema("public").load().migrate()
                .migrationsExecuted;
    }

    private record AdminSettings(String url, String username, String password) {

        static AdminSettings load(Path file) throws IOException {
            var properties = new Properties();
            try (var reader = Files.newBufferedReader(file)) {
                properties.load(reader);
            }
            if (!"dev".equals(properties.getProperty("APP_ENV"))) {
                throw new IllegalArgumentException("The PostgreSQL integration file must set APP_ENV=dev");
            }
            return new AdminSettings(required(properties, "DATABASE_URL"),
                    required(properties, "DATABASE_USERNAME"),
                    required(properties, "DATABASE_PASSWORD"));
        }

        String database() {
            return url.substring(url.lastIndexOf('/') + 1);
        }

        PGSimpleDataSource source(String targetDatabase) {
            int slash = url.lastIndexOf('/');
            var source = new PGSimpleDataSource();
            source.setUrl(url.substring(0, slash + 1) + targetDatabase);
            source.setUser(username);
            source.setPassword(password);
            return source;
        }

        private static String required(Properties properties, String key) {
            String value = properties.getProperty(key);
            if (value == null || value.isBlank()) {
                throw new IllegalArgumentException(key + " is required");
            }
            return value;
        }
    }
}
