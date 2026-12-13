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
import java.util.List;
import java.util.Map;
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
            UUID student = UUID.randomUUID();
            UUID teacher = UUID.randomUUID();
            var courses = mock(CoursePorts.class);
            when(courses.activeProjection(anyList(), anyList())).thenReturn(new CoursePorts.ActiveProjection(
                    List.of(new CoursePorts.ActiveCourse(course, content, 3L, Instant.now(), null, List.of())),
                    List.of(), List.of(), List.of()));
            var facts = mock(LearningPorts.MaterialOpenFacts.class);
            when(facts.readCommitted(any(), any(Integer.class))).thenReturn(new LearningPorts.MaterialOpenPage(
                    List.of(new LearningPorts.MaterialOpen(UUID.randomUUID(), UUID.randomUUID(), student,
                            LearningPorts.ActorRole.STUDENT, true, Instant.now(), UUID.randomUUID(),
                            UUID.randomUUID(), UUID.randomUUID(),
                            LearningPorts.MaterialSource.COURSE_PAGE, course, content, section)),
                    null));

            try (var context = context(source, courses, facts)) {
                var visits = context.getBean(LearningVisits.class);
                var counts = context.getBean(CourseStudentCounts.class);
                var statistics = context.getBean(LearningStatistics.class);
                var projector = context.getBean(MaterialOpenProjector.class);

                UUID studentVisit = UUID.randomUUID();
                visits.confirm(student, AccessLevel.STUDENT,
                        new LearningViews.VisitRequest(studentVisit, course, content, section));
                visits.confirm(student, AccessLevel.STUDENT,
                        new LearningViews.VisitRequest(studentVisit, course, content, section));
                visits.confirm(teacher, AccessLevel.TEACHER,
                        new LearningViews.VisitRequest(UUID.randomUUID(), course, content, null));

                assertThatThrownBy(() -> visits.confirm(student, AccessLevel.STUDENT,
                        new LearningViews.VisitRequest(studentVisit, course, content, UUID.randomUUID())))
                        .isInstanceOfSatisfying(LearningFailure.class,
                                failure -> assertThat(failure.code()).isEqualTo("LEARNING_VISIT_CONFLICT"));
                assertThatThrownBy(() -> visits.confirm(student, AccessLevel.STUDENT,
                        new LearningViews.VisitRequest(UUID.randomUUID(), course, UUID.randomUUID(), null)))
                        .isInstanceOfSatisfying(LearningFailure.class,
                                failure -> assertThat(failure.code()).isEqualTo("COURSE_CONTENT_CHANGED"));

                assertThat(counts.courseCount(course).items().getFirst().studentCount()).isEqualTo(1);
                assertThat(counts.sectionCounts(List.of(section)).items().getFirst().studentCount()).isEqualTo(1);
                assertThat(counts.getCourseCounts(List.of(course)).items().getFirst().studentCount()).isEqualTo(1);

                assertThat(projector.projectPending()).isEqualTo(1);
                assertThat(projector.projectPending()).isZero();

                Instant to = Instant.now().plusSeconds(60);
                var aggregates = statistics.read("course", course, to.minusSeconds(3600), to);
                assertThat(aggregates.object().studentsTotal()).isEqualTo(1);
                assertThat(aggregates.activeStudents()).isEqualTo(1);
                assertThat(aggregates.courseVisits()).isEqualTo(1);
                assertThat(aggregates.sectionVisits()).isEqualTo(1);
                assertThat(aggregates.materialVisits()).isEqualTo(1);
            }
        } finally {
            adminJdbc.execute("DROP DATABASE IF EXISTS " + database + " WITH (FORCE)");
        }
    }

    private static AnnotationConfigApplicationContext context(PGSimpleDataSource source, CoursePorts courses,
            LearningPorts.MaterialOpenFacts facts) {
        var context = new AnnotationConfigApplicationContext();
        context.getEnvironment().getPropertySources().addFirst(new MapPropertySource("learning-it", Map.of(
                "spring.flyway.enabled", "false",
                "spring.jpa.hibernate.ddl-auto", "none",
                "spring.jpa.open-in-view", "false")));
        context.registerBean(PGSimpleDataSource.class, () -> source);
        context.registerBean(CoursePorts.class, () -> courses);
        context.registerBean(LearningPorts.MaterialOpenFacts.class, () -> facts);
        context.register(JpaIntegrationConfiguration.class, LearningRepository.class, LearningVisits.class,
                CourseStudentCounts.class, LearningStatistics.class, MaterialOpenProjector.class);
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
