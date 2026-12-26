package io.github.iy88.project2.statistics;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyList;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.times;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

import io.github.iy88.project2.contracts.course.CoursePorts;
import io.github.iy88.project2.contracts.course.LearningPorts;
import io.github.iy88.project2.contracts.semantic.SemanticEventOutbox;
import io.github.iy88.project2.contracts.semantic.SemanticLearningPort;
import io.github.iy88.project2.core.security.access.AccessLevel;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Clock;
import java.time.Instant;
import java.time.OffsetDateTime;
import java.time.ZoneOffset;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.Properties;
import java.util.UUID;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;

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
 * Verifies the learning aggregate against a disposable PostgreSQL database with the formal Flyway
 * migrations. Run with -Dit.dbInitEnvFile=<admin env file> pointing at a local maintenance database.
 */
@EnabledIfSystemProperty(named = "it.dbInitEnvFile", matches = ".+")
class LearningPersistenceIT {

    @Test
    void confirmsVisitsIdempotentlyAndAggregatesCounts() throws Exception {
        var admin = AdminSettings.load(Path.of(System.getProperty("it.dbInitEnvFile")));
        String suffix = UUID.randomUUID().toString().replace("-", "");
        String database = "sk_i02_learning_" + suffix;
        var adminJdbc = new JdbcTemplate(admin.source(admin.database()));
        try {
            adminJdbc.execute("CREATE DATABASE " + database);
            var source = admin.source(database);
            assertThat(migrate(source)).isPositive();
            assertThat(migrate(source)).isZero();

            UUID course = UUID.randomUUID();
            UUID secondCourse = UUID.randomUUID();
            UUID content = UUID.randomUUID();
            UUID section = UUID.randomUUID();
            UUID secondContent = UUID.randomUUID();
            UUID readingSection = UUID.randomUUID();
            UUID practiceSection = UUID.randomUUID();
            UUID material = UUID.randomUUID();
            UUID student = UUID.randomUUID();
            UUID teacher = UUID.randomUUID();
            UUID pendingTeacher = UUID.randomUUID();
            UUID administrator = UUID.randomUUID();
            var courses = mock(CoursePorts.class);
            when(courses.activeProjection(anyList(), anyList())).thenReturn(new CoursePorts.ActiveProjection(
                    List.of(new CoursePorts.ActiveCourse(course, content, 3L, Instant.now(), null, List.of()),
                            new CoursePorts.ActiveCourse(secondCourse, secondContent, 1L, Instant.EPOCH, null, List.of())),
                    List.of(), List.of(), List.of()));
            var facts = mock(LearningPorts.MaterialOpenFacts.class);
            var materialOpen = new LearningPorts.MaterialOpen(UUID.randomUUID(), UUID.randomUUID(), student,
                    LearningPorts.ActorRole.STUDENT, true, Instant.now(), material,
                    UUID.randomUUID(), UUID.randomUUID(),
                    LearningPorts.MaterialSource.COURSE_PAGE, course, content, section);
            when(facts.readCommitted(null, 200)).thenReturn(new LearningPorts.MaterialOpenPage(
                    List.of(materialOpen), "feed-1"));
            when(facts.readCommitted("feed-1", 200)).thenReturn(new LearningPorts.MaterialOpenPage(List.of(), null));
            var titles = mock(LearningPorts.CourseRecordTitles.class);
            when(titles.readCurrentTitles(any(), anyList(), anyList())).thenReturn(new LearningPorts.CourseTitles(
                    Map.of(course, "数据结构", secondCourse, "计算机网络"),
                    Map.of(new LearningPorts.SectionKey(course, section), "第一个概念",
                            new LearningPorts.SectionKey(secondCourse, readingSection), "网络层",
                            new LearningPorts.SectionKey(secondCourse, practiceSection), "传输层")));
            var materialTitles = mock(LearningPorts.MaterialRecordTitles.class);
            when(materialTitles.readCurrentTitles(any(), anyList())).thenReturn(Map.of(material, "讲义.pdf"));

            var published = List.of(section, readingSection, practiceSection);
            try (var context = context(source, courses, facts, titles, materialTitles, published::contains)) {
                var visits = context.getBean(LearningVisits.class);
                var counts = context.getBean(CourseStudentCounts.class);
                var statistics = context.getBean(LearningStatistics.class);
                var projector = context.getBean(MaterialOpenProjector.class);
                var recentCourses = context.getBean(RecentCourses.class);
                var recentBrowsing = context.getBean(RecentBrowsing.class);
                var jdbc = new JdbcTemplate(source);

                UUID studentVisit = UUID.randomUUID();
                visits.confirm(student, AccessLevel.STUDENT,
                        new LearningViews.VisitRequest(studentVisit, course, content, section));
                visits.confirm(student, AccessLevel.STUDENT,
                        new LearningViews.VisitRequest(studentVisit, course, content, section));
                visits.confirm(teacher, AccessLevel.TEACHER,
                        new LearningViews.VisitRequest(UUID.randomUUID(), course, content, null));
                visits.confirm(pendingTeacher, AccessLevel.PENDING_TEACHER,
                        new LearningViews.VisitRequest(UUID.randomUUID(), course, content, section));
                visits.confirm(administrator, AccessLevel.ADMIN,
                        new LearningViews.VisitRequest(UUID.randomUUID(), course, content, section));

                assertVisitRejections(visits, student, studentVisit, course, content);
                assertPublishedCourseCounts(counts, course, section);
                assertSemanticReads(context, jdbc, student, course, content, section, teacher);

                assertThat(projector.projectNextBatch()).isEqualTo(new MaterialOpenProjector.BatchResult(true, 1));
                assertThat(projector.projectNextBatch()).isEqualTo(new MaterialOpenProjector.BatchResult(false, 0));
                assertThat(statistics.materialCount(student, material).studentVisits()).isEqualTo(1);

                Instant to = Instant.now().plusSeconds(60);
                var overview = statistics.overview(to.minusSeconds(3600), to);
                assertThat(overview.activeStudents()).isEqualTo(1);
                assertThat(overview.courseVisits()).isEqualTo(1);
                assertThat(overview.sectionVisits()).isEqualTo(1);
                assertThat(overview.materialVisits()).isEqualTo(1);
                assertThat(overview.daily()).isNotEmpty();
                var object = statistics.object("course", course, to.minusSeconds(3600), to);
                assertThat(object.studentsTotal()).isEqualTo(1);
                assertThat(object.visitsInPeriod()).isEqualTo(1);
                assertThat(object.daily()).isNotEmpty();

                assertAsiaShanghaiBoundaries(statistics, jdbc, course, content, section);
                assertQuestions(context.getBean(QuestionActivityProjector.class), statistics, jdbc);

                assertRecentCourses(recentCourses, student, pendingTeacher, administrator, section);
                var latest = onlyCourse(recentBrowsing.read(student, 20, null, Instant.now()));
                assertThat(latest.material().materialId()).isEqualTo(material);
                assertPracticeHistory(context, secondCourse, secondContent, readingSection, practiceSection);
                assertBrowsingKeyset(recentBrowsing, jdbc, course, secondCourse, content, material);
                assertThat(jdbc.queryForObject("SELECT counts_as_student FROM public.learning_visit WHERE account_id = ?",
                        Boolean.class, pendingTeacher)).isFalse();

                assertConcurrentConfirmationIsIdempotent(visits, jdbc, student, course, content, section);
            }
        } finally {
            adminJdbc.execute("DROP DATABASE IF EXISTS " + database + " WITH (FORCE)");
        }
    }

    private static void assertVisitRejections(LearningVisits visits, UUID student, UUID studentVisit,
            UUID course, UUID content) {
        assertThatThrownBy(() -> visits.confirm(student, AccessLevel.STUDENT,
                new LearningViews.VisitRequest(studentVisit, course, content, UUID.randomUUID())))
                .isInstanceOfSatisfying(LearningFailure.class,
                        failure -> assertThat(failure.code()).isEqualTo("LEARNING_VISIT_CONFLICT"));
        assertThatThrownBy(() -> visits.confirm(student, AccessLevel.STUDENT,
                new LearningViews.VisitRequest(UUID.randomUUID(), course, UUID.randomUUID(), null)))
                .isInstanceOfSatisfying(LearningFailure.class,
                        failure -> assertThat(failure.code()).isEqualTo("COURSE_CONTENT_CHANGED"));
        assertThatThrownBy(() -> visits.confirm(student, AccessLevel.STUDENT,
                new LearningViews.VisitRequest(UUID.randomUUID(), course, content, UUID.randomUUID())))
                .isInstanceOfSatisfying(LearningFailure.class,
                        failure -> assertThat(failure.code()).isEqualTo("SECTION_NOT_FOUND"));
    }

    private static void assertSemanticReads(AnnotationConfigApplicationContext context, JdbcTemplate jdbc,
            UUID student, UUID course, UUID content, UUID section, UUID teacher) {
        var reads = context.getBean(SemanticLearningPort.class);
        verify(context.getBean(SemanticEventOutbox.class), times(3)).learningConfirmed(any(), any(), any());
        assertThat(reads.readVisitedCourseIds(teacher, List.of(course, UUID.randomUUID()))).containsExactly(course);
        assertThat(reads.readRecentSectionVisits(teacher, null, 5)).isEmpty();
        var latest = reads.readRecentSectionVisits(student, null, 1).getFirst();
        assertThat(latest.sectionId()).isEqualTo(section);
        var cursor = new SemanticLearningPort.VisitCursor(latest.occurredAt(), latest.visitId());
        assertThat(reads.readRecentSectionVisits(student, cursor, 1)).isEmpty();

        var scan = reads.openSectionLearnerScan();
        var first = reads.readSectionLearnerAccounts(scan, null, 1);
        assertThat(first.complete()).isFalse();
        assertThat(first.accountIds()).hasSize(1);
        var rest = reads.readSectionLearnerAccounts(scan, first.nextAfterAccountId(), 10);
        assertThat(rest.complete()).isTrue();
        assertThat(rest.accountIds()).hasSize(2).doesNotContain(first.accountIds().getFirst(), teacher);

        var newAccount = UUID.fromString("ffffffff-ffff-ffff-ffff-ffffffffffff");
        insertVisit(jdbc, newAccount, course, content, section, Instant.now());
        assertThat(reads.readSectionLearnerAccounts(scan, null, 10).accountIds()).doesNotContain(newAccount);
        assertThat(reads.openSectionLearnerScan().upperAccountId()).isEqualTo(newAccount);
        jdbc.update("DELETE FROM public.learning_visit WHERE account_id = ?", newAccount);
    }

    private static void assertRecentCourses(RecentCourses recentCourses, UUID student, UUID pendingTeacher,
            UUID administrator, UUID section) {
        Instant viewTime = Instant.now();
        var personal = recentCourses.read(student, viewTime);
        assertThat(personal.items()).hasSize(1);
        assertThat(personal.items().getFirst().title()).isEqualTo("数据结构");
        assertThat(personal.items().getFirst().visitedSectionIds()).containsExactly(section);
        assertThat(personal.items().getFirst().resumeSection().title()).isEqualTo("第一个概念");
        assertThat(recentCourses.read(pendingTeacher, viewTime).items().getFirst().visitedSectionIds()).hasSize(1);
        assertThat(recentCourses.read(administrator, viewTime).items()).hasSize(1);
    }

    private static void assertPracticeHistory(AnnotationConfigApplicationContext context, UUID course,
            UUID content, UUID readingSection, UUID practiceSection) {
        var visits = context.getBean(LearningVisits.class);
        var counts = context.getBean(CourseStudentCounts.class);
        var statistics = context.getBean(LearningStatistics.class);
        var recent = context.getBean(RecentCourses.class);
        var browsing = context.getBean(RecentBrowsing.class);
        var semantic = context.getBean(SemanticLearningPort.class);
        UUID learner = UUID.randomUUID();
        Instant first = Instant.parse("2024-03-04T05:00:00Z");
        Instant end = first.plusSeconds(60);
        var courseAttempt = new LearningViews.VisitRequest(UUID.randomUUID(), course, content, null);
        visits.recordPractice(learner, AccessLevel.STUDENT, courseAttempt, "课程练习", first);
        var attempt = new LearningViews.VisitRequest(UUID.randomUUID(), course, content, practiceSection);
        visits.recordPractice(learner, AccessLevel.STUDENT, attempt, "传输层", first.plusSeconds(1));

        var practiceOnly = recent.read(learner, end).items().getFirst();
        var history = onlyCourse(browsing.read(learner, 10, null, end));
        assertThat(practiceOnly.courseId()).isEqualTo(course);
        assertThat(practiceOnly.practice()).isEqualTo(
                new LearningViews.RecentPractice(attempt.visitId(), practiceSection, "传输层", first.plusSeconds(1)));
        assertThat(practiceOnly.resumeSection()).isNull();
        assertThat(practiceOnly.visitedSectionIds()).isEmpty();
        assertThat(history.practice()).isEqualTo(practiceOnly.practice());
        assertThat(history.section()).isNull();
        assertThat(counts.getCourseCounts(List.of(course)).items().getFirst().studentCount()).isZero();
        assertThat(counts.sectionCounts(List.of(practiceSection)).items().getFirst().studentCount()).isZero();
        var summary = statistics.overview(first, end);
        assertThat(summary.activeStudents()).isZero();
        assertThat(summary.courseVisits()).isZero();
        assertThat(summary.sectionVisits()).isZero();
        for (var object : List.of(statistics.object("course", course, first, end),
                statistics.object("section", practiceSection, first, end))) {
            assertThat(object.studentsTotal()).isZero();
            assertThat(object.visitsInPeriod()).isZero();
            assertThat(object.daily()).isEmpty();
        }
        assertThat(semantic.readRecentSectionVisits(learner, null, 10)).isEmpty();
        assertThat(semantic.readVisitedCourseIds(learner, List.of(course))).isEmpty();
        assertThat(semantic.readSectionLearnerAccounts(semantic.openSectionLearnerScan(), null, 100)
                .accountIds()).doesNotContain(learner);

        assertThatThrownBy(() -> visits.confirm(learner, AccessLevel.STUDENT, attempt))
                .isInstanceOfSatisfying(LearningFailure.class,
                        failure -> assertThat(failure.code()).isEqualTo("LEARNING_VISIT_CONFLICT"));
        var reading = new LearningViews.VisitRequest(UUID.randomUUID(), course, content, readingSection);
        visits.confirm(learner, AccessLevel.STUDENT, reading);
        var resume = recent.read(learner).items().getFirst().resumeSection();
        Instant submitted = resume.visitedAt().plusSeconds(2);
        var retry = new LearningViews.VisitRequest(UUID.randomUUID(), course, content, practiceSection);
        visits.recordPractice(learner, AccessLevel.STUDENT, retry, "传输层", submitted);
        var latest = recent.read(learner, submitted).items().getFirst();
        assertThat(latest.visitedSectionIds()).containsExactly(readingSection);
        assertThat(latest.resumeSection()).isEqualTo(resume);
        assertThat(latest.visitedAt()).isEqualTo(submitted);
        assertThat(latest.practice()).isEqualTo(
                new LearningViews.RecentPractice(retry.visitId(), practiceSection, "传输层", submitted));
        var browse = onlyCourse(browsing.read(learner, 1, null, submitted));
        assertThat(browse.visitedAt()).isEqualTo(submitted);
        assertThat(browse.practice()).isEqualTo(latest.practice());
        assertThat(counts.sectionCount(practiceSection).studentVisits()).isZero();
        assertThat(statistics.object("course", course, resume.visitedAt(), submitted.plusSeconds(1))
                .visitsInPeriod()).isOne();
        assertThat(semantic.readRecentSectionVisits(learner, null, 10))
                .extracting(SemanticLearningPort.SectionVisit::visitId).containsExactly(reading.visitId());
    }

    private static void assertBrowsingKeyset(RecentBrowsing browsing, JdbcTemplate jdbc,
            UUID course, UUID secondCourse, UUID content, UUID material) {
        UUID account = UUID.randomUUID();
        Instant midnight = Instant.parse("2026-12-16T16:00:00Z");
        Instant asOf = midnight.plusSeconds(30);
        insertVisit(jdbc, account, course, content, null, midnight);
        insertVisit(jdbc, account, secondCourse, content, null, midnight);
        insertVisit(jdbc, account, course, content, null, midnight.minusSeconds(1));

        jdbc.update("""
                INSERT INTO public.material_open_projection
                    (event_id, account_id, counts_as_student, occurred_at, material_id, source)
                VALUES (?, ?, true, ?, ?, 'DIRECT_LINK')
                """, UUID.randomUUID(), account, OffsetDateTime.ofInstant(midnight.plusSeconds(1), ZoneOffset.UTC),
                material);

        var first = browsing.read(account, 1, null, asOf);
        assertThat(first.nextCursor()).isNotNull();
        insertVisit(jdbc, account, secondCourse, content, null, asOf.plusSeconds(1));
        var second = browsing.read(account, 1, first.nextCursor(), asOf.plusSeconds(2));
        assertThat(second.asOf()).isEqualTo(asOf);
        assertThat(second.nextCursor()).isNotNull();
        assertThat(List.of(onlyCourse(first).courseId(), onlyCourse(second).courseId()))
                .containsExactlyInAnyOrder(course, secondCourse);
        assertThat(onlyCourse(second).visitedAt()).isEqualTo(midnight);

        var third = browsing.read(account, 1, second.nextCursor(), asOf.plusSeconds(2));
        assertThat(third.nextCursor()).isNull();
        assertThat(third.items().getFirst().period()).isEqualTo(LearningViews.BrowsePeriod.YESTERDAY);
        assertThat(onlyCourse(third).courseId()).isEqualTo(course);
    }

    private static LearningViews.BrowseCourseItem onlyCourse(LearningViews.RecentBrowsing page) {
        assertThat(page.items()).hasSize(1);
        assertThat(page.items().getFirst().items()).hasSize(1);
        return page.items().getFirst().items().getFirst();
    }

    private static void assertQuestions(QuestionActivityProjector projector, LearningStatistics statistics,
            JdbcTemplate jdbc) throws Exception {
        var midnight = Instant.parse("2025-02-01T16:00:00Z");
        UUID student = UUID.randomUUID();
        UUID session = UUID.randomUUID();
        UUID question = UUID.randomUUID();
        UUID questionVersion = UUID.randomUUID();
        var ask = new QuestionActivityPort.QuestionActivity(UUID.randomUUID(), student,
                "STUDENT", true, session, question, questionVersion, null, null, null, midnight);
        seedQuestionActivity(jdbc, ask);
        try (var pool = Executors.newFixedThreadPool(2)) {
            var start = new CountDownLatch(1);
            List<Future<Boolean>> results = new ArrayList<>();
            for (int i = 0; i < 2; i++) {
                results.add(pool.submit(() -> {
                    start.await();
                    return projector.consume(ask);
                }));
            }
            start.countDown();
            assertThat(List.of(results.getFirst().get(), results.getLast().get())).containsExactlyInAnyOrder(true, false);
        }
        assertThat(projector.consume(new QuestionActivityPort.QuestionActivity(UUID.randomUUID(), student,
                "STUDENT", true, session, question, UUID.randomUUID(), null, null, null, midnight.plusSeconds(1)))).isFalse();
        for (AccessLevel role : AccessLevel.values()) {
            assertThat(projector.consume(new QuestionActivityPort.QuestionActivity(UUID.randomUUID(), student,
                    role.name(), role != AccessLevel.STUDENT, session, UUID.randomUUID(), UUID.randomUUID(),
                    null, null, null, midnight))).isFalse();
        }
        jdbc.update("""
                INSERT INTO public.material_open_projection
                    (event_id, account_id, counts_as_student, occurred_at, material_id, source)
                VALUES (?, ?, true, ?, ?, 'DIRECT_LINK')
                """, UUID.randomUUID(), UUID.randomUUID(), midnight.minusSeconds(1).atOffset(ZoneOffset.UTC),
                UUID.randomUUID());
        var summary = statistics.overview(midnight.minusSeconds(2), midnight.plusSeconds(2));
        assertThat(summary.activeStudents()).isEqualTo(2);
        assertThat(summary.questionCount()).isOne();
        assertThat(summary.courseVisits()).isZero();
        assertThat(summary.sectionVisits()).isZero();
        assertThat(summary.materialVisits()).isOne();
        assertThat(summary.daily()).extracting(LearningViews.DailyLearning::questionCount).containsExactly(0L, 1L);
        assertThat(statistics.overview(midnight.minusSeconds(1), midnight).questionCount()).isZero();
        assertThat(statistics.overview(midnight.plusSeconds(2), midnight.plusSeconds(3)).daily()).isEmpty();
    }

    private static void seedQuestionActivity(JdbcTemplate jdbc, QuestionActivityPort.QuestionActivity ask) {
        var occurredAt = OffsetDateTime.ofInstant(ask.occurredAt(), ZoneOffset.UTC);
        jdbc.update("""
                INSERT INTO public.qa_session (id, owner_id, origin_type, origin_snapshot, last_activity_at)
                VALUES (?, ?, 'DIRECT', jsonb_build_object('type','DIRECT','titleSnapshots','{}'::jsonb), ?)
                """, ask.sessionId(), ask.actorId(), occurredAt);
        jdbc.update("""
                INSERT INTO public.qa_question_version
                    (id, session_id, question_id, version_no, prompt_markdown, created_at)
                VALUES (?, ?, ?, 1, 'synthetic question', ?)
                """, ask.questionVersionId(), ask.sessionId(), ask.questionId(), occurredAt);
        jdbc.update("""
                INSERT INTO public.qa_question_activity
                    (event_id, actor_id, actor_role_snapshot, counts_as_student, session_id,
                     question_id, question_version_id, occurred_at)
                VALUES (?, ?, ?, ?, ?, ?, ?, ?)
                """, ask.eventId(), ask.actorId(), ask.actorRoleSnapshot(), ask.countsAsStudent(),
                ask.sessionId(), ask.questionId(), ask.questionVersionId(), occurredAt);
    }

    private static void assertAsiaShanghaiBoundaries(LearningStatistics statistics, JdbcTemplate jdbc,
            UUID course, UUID content, UUID section) {
        var from = Instant.parse("2026-12-01T00:00:00Z");
        var to = Instant.parse("2026-12-03T00:00:00Z");
        insertVisit(jdbc, course, content, section, Instant.parse("2026-12-01T15:59:59Z"));
        insertVisit(jdbc, course, content, null, Instant.parse("2026-12-02T16:00:00Z"));

        var overview = statistics.overview(from, to);
        assertThat(overview.daily()).hasSize(2);
        assertThat(overview.daily().getFirst().bucketFrom()).isEqualTo(from);
        assertThat(overview.daily().getFirst().bucketTo()).isEqualTo(Instant.parse("2026-12-01T16:00:00Z"));
        assertThat(overview.daily().getFirst().activeStudents()).isOne();
        assertThat(overview.daily().getLast().bucketFrom()).isEqualTo(Instant.parse("2026-12-02T16:00:00Z"));
        assertThat(overview.daily().getLast().bucketTo()).isEqualTo(to);
        assertThat(overview.daily().getLast().activeStudents()).isOne();
        var object = statistics.object("course", course, from, to);
        assertThat(object.daily()).hasSize(2);
        assertThat(object.visitsInPeriod()).isEqualTo(2);

        Instant anchor = Instant.parse("2025-10-01T15:27:00Z");
        UUID isolated = UUID.randomUUID();
        for (long offset : new long[] {-1, 0, 3599, 3600, 86399, 86400}) {
            insertVisit(jdbc, isolated, content, section, anchor.plusSeconds(offset));
        }
        var end = anchor.plusSeconds(86400);
        var hourly = statistics.object("course", isolated, anchor, end);
        assertThat(hourly.studentsTotal()).isEqualTo(6);
        assertThat(hourly.visitsInPeriod()).isEqualTo(4);
        assertThat(hourly.daily()).extracting(LearningViews.DailyObjectVisits::visits).containsExactly(2L, 1L, 1L);
        assertThat(hourly.daily().getFirst().bucketFrom()).isEqualTo(anchor);
        assertThat(hourly.daily().getLast().bucketTo()).isEqualTo(end);
        assertThat(statistics.overview(anchor, end).daily()).extracting(LearningViews.DailyLearning::activeStudents)
                .containsExactly(2L, 1L, 1L);
        assertThat(statistics.object("section", section, anchor, end).daily()).hasSize(3);
        assertThat(statistics.object("material", isolated, anchor, end).daily()).isEmpty();
    }

    private static void insertVisit(JdbcTemplate jdbc, UUID course, UUID content, UUID section, Instant occurredAt) {
        insertVisit(jdbc, UUID.randomUUID(), course, content, section, occurredAt);
    }

    private static void insertVisit(JdbcTemplate jdbc, UUID account, UUID course, UUID content, UUID section,
            Instant occurredAt) {
        jdbc.update("""
                INSERT INTO public.learning_visit
                    (event_id, account_id, course_id, content_id, section_id, visit_id,
                     actor_role, counts_as_student, occurred_at)
                VALUES (?, ?, ?, ?, ?, ?, 'STUDENT', true, ?)
                """, UUID.randomUUID(), account, course, content, section, UUID.randomUUID(),
                OffsetDateTime.ofInstant(occurredAt, ZoneOffset.UTC));
    }

    /** Two transactions confirm the same visit at once; one row must remain and neither must fail. */
    private static void assertConcurrentConfirmationIsIdempotent(LearningVisits visits, JdbcTemplate jdbc,
            UUID student, UUID course, UUID content, UUID section) throws Exception {
        UUID visitId = UUID.randomUUID();
        var request = new LearningViews.VisitRequest(visitId, course, content, section);
        var latch = new CountDownLatch(1);
        ExecutorService pool = Executors.newFixedThreadPool(2);
        try {
            List<Future<Throwable>> futures = new ArrayList<>();
            for (int index = 0; index < 2; index++) {
                futures.add(pool.submit(() -> {
                    latch.await();
                    try {
                        visits.confirm(student, AccessLevel.STUDENT, request);
                        return null;
                    } catch (Throwable failure) {
                        return failure;
                    }
                }));
            }
            latch.countDown();
            for (Future<Throwable> future : futures) {
                assertThat(future.get()).as("concurrent confirmation failure").isNull();
            }
        } finally {
            pool.shutdownNow();
        }
        assertThat(jdbc.queryForObject("SELECT count(*) FROM public.learning_visit WHERE visit_id = ?",
                Integer.class, visitId)).isEqualTo(1);
    }

    private static void assertPublishedCourseCounts(CourseStudentCounts counts, UUID course, UUID section) {
        assertThat(counts.courseCount(course).items().getFirst().studentCount()).isEqualTo(1);
        assertThat(counts.sectionCounts(List.of(section)).items().getFirst().studentCount()).isEqualTo(1);
        assertThat(counts.sectionCount(section).studentVisits()).isEqualTo(1);
        assertThat(counts.getCourseCounts(List.of(course)).items().getFirst().studentCount()).isEqualTo(1);
    }

    private static AnnotationConfigApplicationContext context(PGSimpleDataSource source, CoursePorts courses,
            LearningPorts.MaterialOpenFacts facts, LearningPorts.CourseRecordTitles titles,
            LearningPorts.MaterialRecordTitles materialTitles, LearningPorts.PublishedSections publishedSections) {
        var context = new AnnotationConfigApplicationContext();
        context.getEnvironment().getPropertySources().addFirst(new MapPropertySource("learning-it", Map.of(
                "spring.flyway.enabled", "false",
                "spring.jpa.hibernate.ddl-auto", "none",
                "spring.jpa.open-in-view", "false")));
        context.registerBean(PGSimpleDataSource.class, () -> source);
        context.registerBean(SemanticEventOutbox.class, () -> mock(SemanticEventOutbox.class));
        context.registerBean(Clock.class, Clock::systemUTC);
        context.register(SemanticLearningReads.class);
        context.registerBean(CoursePorts.class, () -> courses);
        context.registerBean(LearningPorts.MaterialOpenFacts.class, () -> facts);
        context.registerBean(LearningPorts.CourseRecordTitles.class, () -> titles);
        context.registerBean(LearningPorts.MaterialRecordTitles.class, () -> materialTitles);
        context.registerBean(LearningPorts.PublishedSections.class, () -> publishedSections);
        context.register(JpaIntegrationConfiguration.class, LearningRepository.class, LearningVisitStore.class, LearningVisits.class,
                CourseStudentCounts.class, LearningStatistics.class, MaterialOpenProjector.class, QuestionActivityProjector.class,
                RecentCourses.class, RecentBrowsing.class);
        context.refresh();
        return context;
    }

    @Configuration(proxyBeanMethods = false)
    @EnableAutoConfiguration
    @EntityScan(basePackages = "io.github.iy88.project2.statistics")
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
