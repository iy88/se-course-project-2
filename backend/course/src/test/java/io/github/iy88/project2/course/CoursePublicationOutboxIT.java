package io.github.iy88.project2.course;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.Mockito.mock;

import io.github.iy88.project2.contracts.course.CoursePorts;
import io.github.iy88.project2.contracts.course.IndexMessageCodec;
import io.github.iy88.project2.contracts.course.MaterialPorts;
import io.github.iy88.project2.contracts.course.PublicationPort;
import io.github.iy88.project2.core.async.message.MessageKind;
import io.github.iy88.project2.core.async.outbox.OutboxRecord;
import io.github.iy88.project2.core.async.outbox.OutboxRoute;
import io.github.iy88.project2.core.async.outbox.OutboxStore;
import io.github.iy88.project2.core.async.runtime.RuntimeStateStore;
import io.github.iy88.project2.notification.ActiveAdministratorReader;
import io.github.iy88.project2.notification.NotificationRegistration;
import io.github.iy88.project2.postgresql.JpaOutboxStore;
import io.github.iy88.project2.postgresql.JpaRuntimeStateStore;
import io.github.iy88.project2.postgresql.PostgresNotificationChannels;
import io.github.iy88.project2.postgresql.PostgresNotificationListener;
import io.github.iy88.project2.postgresql.PostgresOutboxNotification;
import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Duration;
import java.time.Instant;
import java.util.Collection;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Properties;
import java.util.UUID;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;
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
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.support.TransactionTemplate;

@EnabledIfSystemProperty(named = "it.dbInitEnvFile", matches = ".+")
class CoursePublicationOutboxIT {
    @Test
    void approvalOutboxRollsBackWithoutDeliveryAndWakesOnCommit() throws Exception {
        var admin = AdminSettings.load(Path.of(System.getProperty("it.dbInitEnvFile")));
        String suffix = UUID.randomUUID().toString().replace("-", "");
        String database = "course_outbox_" + suffix;
        String ownerRole = "course_outbox_owner_" + suffix;
        String appRole = "course_outbox_app_" + suffix;
        String ownerPassword = UUID.randomUUID().toString();
        String appPassword = UUID.randomUUID().toString();
        var adminJdbc = new JdbcTemplate(admin.source(admin.database()));
        try {
            adminJdbc.execute("CREATE ROLE " + ownerRole + " LOGIN PASSWORD '" + ownerPassword + "'");
            adminJdbc.execute("CREATE ROLE " + appRole + " LOGIN PASSWORD '" + appPassword + "'");
            adminJdbc.execute("CREATE DATABASE " + database + " OWNER " + ownerRole);
            var ownerSource = admin.source(database, ownerRole, ownerPassword);
            var owner = new JdbcTemplate(ownerSource);
            new JdbcTemplate(admin.source(database)).execute("CREATE EXTENSION IF NOT EXISTS vector");
            Flyway.configure().dataSource(ownerSource).defaultSchema("public").load().migrate();
            owner.update("""
                    INSERT INTO public.async_runtime_state (singleton, gate_state, recovery_epoch, topology_version)
                    VALUES (true, 'OPEN', ?, 'course-outbox-it')
                    """, UUID.randomUUID());
            owner.execute("GRANT USAGE ON SCHEMA public TO " + appRole);
            owner.execute("GRANT SELECT, INSERT, UPDATE, DELETE ON ALL TABLES IN SCHEMA public TO " + appRole);
            owner.execute("REVOKE ALL ON TABLE public.flyway_schema_history FROM " + appRole);
            var appSource = admin.source(database, appRole, appPassword);
            try (var context = context(appSource)) {
                runAtomicApproval(context, new JdbcTemplate(appSource), appSource);
            }
        } finally {
            adminJdbc.execute("SELECT pg_terminate_backend(pid) FROM pg_stat_activity WHERE datname = '" + database + "'");
            adminJdbc.execute("DROP DATABASE IF EXISTS " + database);
            adminJdbc.execute("DROP ROLE IF EXISTS " + appRole + ", " + ownerRole);
        }
    }

    private static void runAtomicApproval(AnnotationConfigApplicationContext context, JdbcTemplate jdbc,
            PGSimpleDataSource appSource) throws Exception {
        var authoring = context.getBean(CourseAuthoringService.class);
        var reviews = context.getBean(CourseReviewService.class);
        var store = context.getBean(OutboxStore.class);
        UUID teacherId = UUID.randomUUID();
        var teacher = new CourseSupport.Actor(teacherId, "TEACHER", false);
        var admin = new CourseSupport.Actor(UUID.randomUUID(), "ADMIN", true);
        var created = authoring.create(teacher, new CourseAuthoringService.CreateRequest("原子发布课程", "介绍"));
        UUID courseId = created.courseId();
        authoring.saveStructure(teacher, courseId, new CourseAuthoringService.StructureRequest(0,
                List.of(new CourseAuthoringService.ChapterInput(null, 0, "第一章",
                        List.of(new CourseAuthoringService.SectionInput(null, 0, "第一节"))))));
        var submitted = reviews.submit(teacher, courseId,
                new CourseReviewService.Submission("FIRST_PUBLISH", 1, "请审核"));
        var decision = new CourseReviewService.Decision("APPROVE", null, null, false, null);
        var approved = new CountDownLatch(1);
        try (var listener = new PostgresNotificationListener(appSource,
                Map.of(PostgresNotificationChannels.OUTBOX, approved::countDown))) {
            listener.start();
            assertThat(listener.awaitReady(Duration.ofSeconds(5))).isTrue();
            var transactions = new TransactionTemplate(context.getBean(PlatformTransactionManager.class));
            assertThatThrownBy(() -> transactions.executeWithoutResult(status -> {
                reviews.decide(admin, submitted.requestId(), decision);
                throw new RollbackMarker();
            })).isInstanceOf(RollbackMarker.class);
            assertThat(jdbc.queryForObject("SELECT status FROM public.course_review_request WHERE id = ?",
                    String.class, submitted.requestId())).isEqualTo("OPEN");
            assertThat(jdbc.queryForObject("SELECT count(*) FROM public.course_publication", Integer.class)).isZero();
            assertThat(jdbc.queryForObject("SELECT count(*) FROM public.async_outbox", Integer.class)).isZero();
            assertThat(approved.await(300, TimeUnit.MILLISECONDS)).isFalse();

            var decided = reviews.decide(admin, submitted.requestId(), decision);
            assertThat(decided.status()).isEqualTo("APPROVED");
            assertThat(approved.await(5, TimeUnit.SECONDS)).isTrue();
            UUID candidateId = decided.publishedContentId();
            Map<String, Object> publication = jdbc.queryForMap("""
                    SELECT p.status, p.publication_epoch, p.input_digest, p.index_scope, p.expected_published_content_id
                    FROM public.course_publication p WHERE p.content_id = ?
                    """, candidateId);
            assertThat(publication.get("status")).isEqualTo("PENDING");
            assertThat(publication.get("publication_epoch")).isEqualTo(0L);
            assertThat(publication.get("expected_published_content_id")).isNull();
            assertThat(publication.get("index_scope")).isNull();
            assertThat(publication.get("input_digest")).isInstanceOf(String.class);
            UUID epoch = context.getBean(RuntimeStateStore.class).current().orElseThrow().recoveryEpoch();
            var route = new OutboxRoute(IndexMessageCodec.DESTINATION, IndexMessageCodec.COURSE_ROUTING_KEY);
            List<OutboxRecord> due = store.due(epoch, route, 10, Instant.now().plusSeconds(5));
            assertThat(due).hasSize(1);
            var envelope = due.getFirst().envelope();
            assertThat(envelope.kind()).isEqualTo(MessageKind.TASK);
            assertThat(envelope.schemaVersion()).isEqualTo("1");
            assertThat(envelope.sourceId()).isEqualTo(courseId);
            assertThat(envelope.destination()).isEqualTo("project2.task");
            assertThat(envelope.routingKey()).isEqualTo("course.search");
            var intent = new IndexMessageCodec().decodeIntent(envelope);
            assertThat(intent.candidate().subjectId()).isEqualTo(courseId);
            assertThat(intent.candidate().candidateId()).isEqualTo(candidateId);
            assertThat(intent.candidate().publicationEpoch()).isZero();
            assertThat(intent.candidate().inputDigest()).isEqualTo(publication.get("input_digest"));
            assertThat(intent.expectedPublishedContentId()).isNull();
            assertThat(context.getBean(StubPublicationPort.class).registerCalls).isZero();
        }
    }

    private static AnnotationConfigApplicationContext context(PGSimpleDataSource source) {
        var context = new AnnotationConfigApplicationContext();
        context.getEnvironment().getPropertySources().addFirst(new MapPropertySource("course-outbox-it", Map.of(
                "spring.flyway.enabled", "false",
                "spring.jpa.hibernate.ddl-auto", "none",
                "spring.jpa.open-in-view", "false")));
        context.registerBean(PGSimpleDataSource.class, () -> source);
        context.register(JpaConfiguration.class, CourseRepository.class, CourseAuthoringService.class,
                CourseReviewService.class, CoursePublicationService.class, CourseMaintenanceWorkflow.class,
                JpaRuntimeStateStore.class,
                PostgresOutboxNotification.class, JpaOutboxStore.class, CourseIndexOutbox.class,
                StubPublicationPort.class);
        context.registerBean(NotificationRegistration.class, () -> mock(NotificationRegistration.class));
        context.registerBean(ActiveAdministratorReader.class, () -> mock(ActiveAdministratorReader.class));
        context.registerBean(CourseAccountNames.class, () -> new CourseAccountNames() {
            @Override
            public Map<UUID, String> displayNames(Collection<UUID> accountIds) {
                Map<UUID, String> names = new HashMap<>();
                for (UUID id : accountIds) {
                    names.put(id, "用户-" + id.toString().substring(0, 8));
                }
                return names;
            }

            @Override
            public boolean eligibleMaintainer(UUID accountId) {
                return true;
            }

            @Override
            public boolean administrator(UUID accountId) {
                return false;
            }
        });
        context.registerBean(MaterialPorts.class, () -> new UnsupportedMaterialPorts());
        context.registerBean(MaterialPorts.CourseActivation.class, () -> targets -> Optional.of(List.of()));
        context.refresh();
        return context;
    }

    static final class RollbackMarker extends RuntimeException {
    }

    static final class StubPublicationPort implements PublicationPort {
        int registerCalls;
        int visibilityChanges;

        @Override
        public void register(Intent intent) {
            registerCalls++;
        }

        @Override
        public ExecutionKey requestRetry(Candidate candidate, String idempotencyKey) {
            throw new UnsupportedOperationException();
        }

        @Override
        public Optional<Receipt> lockCurrentReceipt(ExecutionKey expected) {
            return Optional.empty();
        }

        @Override
        public Optional<Receipt> lockLatestReceipt(Candidate candidate) {
            return Optional.empty();
        }

        @Override
        public void visibilityChanged() {
            visibilityChanges++;
        }

        @Override
        public void retire(RetiredScope retiredScope) {
            throw new UnsupportedOperationException();
        }
    }

    static class UnsupportedMaterialPorts implements MaterialPorts {
        @Override
        public LogicalFile resolveForDraft(CoursePorts.Subject editor, DraftContext draft, UUID logicalFileId) {
            throw new UnsupportedOperationException();
        }

        @Override
        public List<DraftMaterial> inspectDraftMaterials(UUID actorId, boolean admin, List<UUID> materialIds) {
            return List.of();
        }

        @Override
        public ConfirmedOriginal resolvePublished(CoursePorts.Subject viewer,
                CoursePorts.SectionReference reference) {
            throw new UnsupportedOperationException();
        }

        @Override
        public FrozenMaterial frozenForIndex(PublicationPort.ExecutionKey execution) {
            throw new UnsupportedOperationException();
        }

        @Override
        public List<ActiveMaterial> activeProjection(List<UUID> materialIds) {
            return List.of();
        }
    }

    @Configuration(proxyBeanMethods = false)
    @EnableAutoConfiguration
    @EntityScan(basePackages = {"io.github.iy88.project2.course", "io.github.iy88.project2.postgresql"})
    static class JpaConfiguration {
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
            return new AdminSettings(required(properties, "DATABASE_URL"), required(properties, "DATABASE_USERNAME"),
                    required(properties, "DATABASE_PASSWORD"));
        }

        String database() {
            return url.substring(url.lastIndexOf('/') + 1);
        }

        PGSimpleDataSource source(String targetDatabase) {
            return source(targetDatabase, username, password);
        }

        PGSimpleDataSource source(String targetDatabase, String user, String secret) {
            int slash = url.lastIndexOf('/');
            var source = new PGSimpleDataSource();
            source.setUrl(url.substring(0, slash + 1) + targetDatabase);
            source.setUser(user);
            source.setPassword(secret);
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
