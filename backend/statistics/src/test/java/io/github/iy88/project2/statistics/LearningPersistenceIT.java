package io.github.iy88.project2.statistics;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyList;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

import io.github.iy88.project2.contracts.course.CoursePorts;
import io.github.iy88.project2.contracts.course.LearningPorts;
import io.github.iy88.project2.core.security.access.AccessLevel;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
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
            UUID content = UUID.randomUUID();
            UUID section = UUID.randomUUID();
            UUID material = UUID.randomUUID();
            UUID student = UUID.randomUUID();
            UUID teacher = UUID.randomUUID();
            UUID pendingTeacher = UUID.randomUUID();
            UUID administrator = UUID.randomUUID();
            var courses = mock(CoursePorts.class);
            when(courses.activeProjection(anyList(), anyList())).thenReturn(new CoursePorts.ActiveProjection(
                    List.of(new CoursePorts.ActiveCourse(course, content, 3L, Instant.now(), null, List.of())),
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
                    Map.of(course, "数据结构"),
                    Map.of(new LearningPorts.SectionKey(course, section), "第一个概念")));
            var materialTitles = mock(LearningPorts.MaterialRecordTitles.class);
            when(materialTitles.readCurrentTitles(any(), anyList())).thenReturn(Map.of(material, "讲义.pdf"));

            try (var context = context(source, courses, facts, titles, materialTitles)) {
                var visits = context.getBean(LearningVisits.class);
                var counts = context.getBean(CourseStudentCounts.class);
                var statistics = context.getBean(LearningStatistics.class);
                var projector = context.getBean(MaterialOpenProjector.class);
                var records = context.getBean(PersonalLearningRecords.class);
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

                assertThat(counts.courseCount(course).items().getFirst().studentCount()).isEqualTo(1);
                assertThat(counts.sectionCounts(List.of(section)).items().getFirst().studentCount()).isEqualTo(1);
                assertThat(counts.getCourseCounts(List.of(course)).items().getFirst().studentCount()).isEqualTo(1);

                assertThat(projector.projectNextBatch()).isEqualTo(new MaterialOpenProjector.BatchResult(true, 1));
                assertThat(projector.projectNextBatch()).isEqualTo(new MaterialOpenProjector.BatchResult(false, 0));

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

                var personal = records.read(student, null, null);
                assertThat(personal.courses()).hasSize(1);
                assertThat(personal.courses().getFirst().title()).isEqualTo("数据结构");
                assertThat(personal.courses().getFirst().sections().getFirst().title()).isEqualTo("第一个概念");
                assertThat(personal.courses().getFirst().materials().getFirst().title()).isEqualTo("讲义.pdf");
                assertThat(records.read(pendingTeacher, null, null).courses().getFirst().sections()).hasSize(1);
                assertThat(records.read(administrator, null, null).courses()).hasSize(1);
                assertThat(jdbc.queryForObject("SELECT counts_as_student FROM public.learning_visit WHERE account_id = ?",
                        Boolean.class, pendingTeacher)).isFalse();

                assertConcurrentConfirmationIsIdempotent(visits, jdbc, student, course, content, section);
            }
        } finally {
            adminJdbc.execute("DROP DATABASE IF EXISTS " + database + " WITH (FORCE)");
        }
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
    }

    private static void insertVisit(JdbcTemplate jdbc, UUID course, UUID content, UUID section, Instant occurredAt) {
        jdbc.update("""
                INSERT INTO public.learning_visit
                    (event_id, account_id, course_id, content_id, section_id, visit_id,
                     actor_role, counts_as_student, occurred_at)
                VALUES (?, ?, ?, ?, ?, ?, 'STUDENT', true, ?)
                """, UUID.randomUUID(), UUID.randomUUID(), course, content, section, UUID.randomUUID(),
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

    private static AnnotationConfigApplicationContext context(PGSimpleDataSource source, CoursePorts courses,
            LearningPorts.MaterialOpenFacts facts, LearningPorts.CourseRecordTitles titles,
            LearningPorts.MaterialRecordTitles materialTitles) {
        var context = new AnnotationConfigApplicationContext();
        context.getEnvironment().getPropertySources().addFirst(new MapPropertySource("learning-it", Map.of(
                "spring.flyway.enabled", "false",
                "spring.jpa.hibernate.ddl-auto", "none",
                "spring.jpa.open-in-view", "false")));
        context.registerBean(PGSimpleDataSource.class, () -> source);
        context.registerBean(CoursePorts.class, () -> courses);
        context.registerBean(LearningPorts.MaterialOpenFacts.class, () -> facts);
        context.registerBean(LearningPorts.CourseRecordTitles.class, () -> titles);
        context.registerBean(LearningPorts.MaterialRecordTitles.class, () -> materialTitles);
        context.register(JpaIntegrationConfiguration.class, LearningRepository.class, LearningVisitStore.class, LearningVisits.class,
                CourseStudentCounts.class, LearningStatistics.class, MaterialOpenProjector.class,
                PersonalLearningRecords.class);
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
