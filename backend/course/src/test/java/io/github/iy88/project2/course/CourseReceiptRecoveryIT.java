package io.github.iy88.project2.course;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.Mockito.mock;

import io.github.iy88.project2.contracts.course.CoursePorts;
import io.github.iy88.project2.contracts.course.IndexMessageCodec;
import io.github.iy88.project2.contracts.course.MaterialPorts;
import io.github.iy88.project2.contracts.course.PublicationPort;
import io.github.iy88.project2.core.async.message.MessageEnvelope;
import io.github.iy88.project2.core.async.message.MessageKind;
import io.github.iy88.project2.notification.ActiveAdministratorReader;
import io.github.iy88.project2.notification.NotificationRegistration;
import io.github.iy88.project2.postgresql.JpaOutboxStore;
import io.github.iy88.project2.postgresql.JpaRuntimeStateStore;
import io.github.iy88.project2.postgresql.PostgresOutboxNotification;
import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.Collection;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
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

@EnabledIfSystemProperty(named = "it.dbInitEnvFile", matches = ".+")
class CourseReceiptRecoveryIT {
    private static final UUID MATERIAL_ID = UUID.fromString("00000000-0000-4000-8000-0000000000d1");

    @Test
    void appliesLatestReceiptsRetiresExactScopesAndDoesNotBlockOnConflicts() throws Exception {
        var admin = AdminSettings.load(Path.of(System.getProperty("it.dbInitEnvFile")));
        String suffix = UUID.randomUUID().toString().replace("-", "");
        String database = "course_receipt_" + suffix;
        String ownerRole = "course_receipt_owner_" + suffix;
        String appRole = "course_receipt_app_" + suffix;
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
                    VALUES (true, 'OPEN', ?, 'course-receipt-it')
                    """, UUID.randomUUID());
            owner.execute("GRANT USAGE ON SCHEMA public TO " + appRole);
            owner.execute("GRANT SELECT, INSERT, UPDATE, DELETE ON ALL TABLES IN SCHEMA public TO " + appRole);
            owner.execute("REVOKE ALL ON TABLE public.flyway_schema_history FROM " + appRole);
            var appSource = admin.source(database, appRole, appPassword);
            try (var context = context(appSource)) {
                runRecovery(context, new JdbcTemplate(appSource));
            }
        } finally {
            adminJdbc.execute("SELECT pg_terminate_backend(pid) FROM pg_stat_activity WHERE datname = '" + database + "'");
            adminJdbc.execute("DROP DATABASE IF EXISTS " + database);
            adminJdbc.execute("DROP ROLE IF EXISTS " + appRole + ", " + ownerRole);
        }
    }

    private static void runRecovery(AnnotationConfigApplicationContext context, JdbcTemplate jdbc) {
        var authoring = context.getBean(CourseAuthoringService.class);
        var reviews = context.getBean(CourseReviewService.class);
        var publicationService = context.getBean(CoursePublicationService.class);
        var port = context.getBean(ReceiptPort.class);
        var activation = context.getBean(RecordingActivation.class);
        var teacher = new CourseSupport.Actor(UUID.randomUUID(), "TEACHER", false);
        var admin = new CourseSupport.Actor(UUID.randomUUID(), "ADMIN", true);
        UUID courseA = createCourse(authoring, teacher, "回执课程 A");
        UUID candidateA = approve(authoring, reviews, teacher, admin, courseA, "FIRST_PUBLISH");
        PublicationPort.Candidate a = candidate(jdbc, candidateA);
        assertThat(searchIntent(jdbc, candidateA).expectedPublishedContentId()).isNull();

        port.latest(a, receipt(a, 1, PublicationPort.Outcome.RETRYABLE_FAILURE, null));
        assertThat(publicationService.applyLatestReceipt(a)).isTrue();
        assertThat(publicationStatus(jdbc, candidateA)).isEqualTo("PENDING");
        port.latest(a, receipt(a, 2, PublicationPort.Outcome.RETRYABLE_FAILURE, null));
        assertThat(publicationService.applyLatestReceipt(a)).isTrue();
        assertThat(publicationAttempt(jdbc, candidateA)).isEqualTo(2L);
        assertThat(column(jdbc, "current_published_content_id", courseA)).isNull();
        assertThat(port.visibilityChanges).isZero();

        UUID courseB = createCourse(authoring, teacher, "冲突课程 B");
        UUID candidateB = approve(authoring, reviews, teacher, admin, courseB, "FIRST_PUBLISH");
        PublicationPort.Candidate b = candidate(jdbc, candidateB);
        port.latest(b, receipt(b, 1, PublicationPort.Outcome.VERIFIED, "scope-b-conflict"));
        activation.reject = true;
        List<PublicationPort.Candidate> pending = publicationService.pendingReceiptCandidates(10);
        assertThat(pending.getFirst().candidateId()).isEqualTo(candidateB);
        PublicationPort.Candidate blocked = pending.getFirst();
        assertThatThrownBy(() -> publicationService.applyLatestReceipt(blocked))
                .isInstanceOfSatisfying(CourseFailure.class,
                        failure -> assertThat(failure.code()).isEqualTo("BINDING_MATERIAL_NOT_AVAILABLE"));
        var recovery = new CourseReceiptRecovery(publicationService, 10);
        recovery.recoverOnce();
        activation.reject = false;
        assertThat(publicationStatus(jdbc, candidateB)).isEqualTo("INVALIDATED");
        assertThat(publicationFailure(jdbc, candidateB)).isEqualTo("BINDING_MATERIAL_NOT_AVAILABLE");
        assertThat(column(jdbc, "publication_status", courseB)).isEqualTo("FAILED");
        assertThat(column(jdbc, "current_published_content_id", courseB)).isNull();
        assertThat(publicationService.pendingReceiptCandidates(10))
                .extracting(PublicationPort.Candidate::candidateId).containsExactly(candidateA);
        assertCleanup(jdbc, b, "scope-b-conflict", 0L);
        // Replaying the provider wake and retrying the invalidated candidate must not republish it.
        recovery.receiptAvailable(new PublicationPort.ReceiptAvailable(b));
        assertThat(publicationStatus(jdbc, candidateB)).isEqualTo("INVALIDATED");
        assertThat(snapshotCount(jdbc, courseB, "FIRST_PUBLISH")).isZero();
        assertThatThrownBy(() -> reviews.retry(admin, candidateB, "retry-invalidated"))
                .isInstanceOfSatisfying(CourseFailure.class,
                        failure -> assertThat(failure.code()).isEqualTo("CANDIDATE_INVALIDATED"));
        assertThat(publicationStatus(jdbc, candidateB)).isEqualTo("INVALIDATED");
        assertThat(column(jdbc, "current_published_content_id", courseB)).isNull();

        port.latest(a, receipt(a, 3, PublicationPort.Outcome.VERIFIED, "scope-a-3"));
        assertThat(publicationService.applyLatestReceipt(a)).isTrue();
        assertThat(column(jdbc, "current_published_content_id", courseA)).isEqualTo(candidateA);
        assertThat(column(jdbc, "publication_epoch", courseA)).isEqualTo(1L);
        assertThat(publicationScope(jdbc, candidateA)).isEqualTo("scope-a-3");
        assertThat(publicationDigest(jdbc, candidateA)).isEqualTo(a.inputDigest());
        assertThat(snapshotCount(jdbc, courseA, "FIRST_PUBLISH")).isEqualTo(1);
        assertThat(port.visibilityChanges).isEqualTo(1);
        assertThat(publicationService.applyLatestReceipt(a)).isFalse();
        assertThat(snapshotCount(jdbc, courseA, "FIRST_PUBLISH")).isEqualTo(1);

        long revision = currentDraftRevision(authoring, teacher, courseA);
        authoring.saveMetadata(teacher, courseA, new CourseAuthoringService.MetadataRequest("回执课程 A2", "新版",
                revision));
        UUID candidateC = approve(authoring, reviews, teacher, admin, courseA, "UPDATE_PUBLISH");
        PublicationPort.Candidate c = candidate(jdbc, candidateC);
        assertThat(searchIntent(jdbc, candidateC).expectedPublishedContentId()).isEqualTo(candidateA);
        port.latest(c, receipt(c, 1, PublicationPort.Outcome.VERIFIED, "scope-c-1"));
        assertThat(publicationService.applyLatestReceipt(c)).isTrue();
        assertThat(column(jdbc, "current_published_content_id", courseA)).isEqualTo(candidateC);
        assertThat(column(jdbc, "publication_epoch", courseA)).isEqualTo(2L);
        assertThat(publicationScope(jdbc, candidateC)).isEqualTo("scope-c-1");
        assertCleanup(jdbc, a, "scope-a-3", 0L);

        revision = currentDraftRevision(authoring, teacher, courseA);
        authoring.saveMetadata(teacher, courseA, new CourseAuthoringService.MetadataRequest("待作废版本", "待作废",
                revision));
        UUID candidateD = approve(authoring, reviews, teacher, admin, courseA, "UPDATE_PUBLISH");
        PublicationPort.Candidate d = candidate(jdbc, candidateD);
        port.latest(d, receipt(d, 1, PublicationPort.Outcome.VERIFIED, "scope-d-never-active"));
        var offline = reviews.submitOffline(teacher, courseA, new CourseReviewService.OfflineSubmission("维护下线"));
        reviews.decide(admin, offline.requestId(), new CourseReviewService.Decision("APPROVE", null, null, false, null));
        assertThat(publicationStatus(jdbc, candidateD)).isEqualTo("SUPERSEDED");
        assertThat(column(jdbc, "current_published_content_id", courseA)).isNull();
        assertThat(column(jdbc, "publication_epoch", courseA)).isEqualTo(3L);
        assertCleanup(jdbc, c, "scope-c-1", 1L);
        assertThat(cleanupFor(jdbc, candidateD)).isEmpty();

        verifyPendingMaterialDeferral(context, authoring, reviews, publicationService, port, activation,
                recovery, jdbc, teacher, admin);
    }

    private static void verifyPendingMaterialDeferral(AnnotationConfigApplicationContext context,
            CourseAuthoringService authoring, CourseReviewService reviews, CoursePublicationService publicationService,
            ReceiptPort port, RecordingActivation activation, CourseReceiptRecovery recovery, JdbcTemplate jdbc,
            CourseSupport.Actor teacher, CourseSupport.Actor admin) {
        UUID courseId = createCourse(authoring, teacher, "等待资料课程 E");
        UUID candidateId = approve(authoring, reviews, teacher, admin, courseId, "FIRST_PUBLISH");
        PublicationPort.Candidate candidate = candidate(jdbc, candidateId);
        port.latest(candidate, receipt(candidate, 1, PublicationPort.Outcome.VERIFIED, "scope-e-1"));
        activation.pending = true;
        recovery.recoverOnce();
        assertThat(publicationStatus(jdbc, candidateId)).isEqualTo("PENDING");
        assertThat(column(jdbc, "current_published_content_id", courseId)).isNull();
        assertThat(publicationService.pendingReceiptCandidates(10))
                .extracting(PublicationPort.Candidate::candidateId).contains(candidateId);

        activation.pending = false;
        recovery.recoverOnce();
        assertThat(publicationStatus(jdbc, candidateId)).isEqualTo("VERIFIED");
        assertThat(column(jdbc, "current_published_content_id", courseId)).isEqualTo(candidateId);
        assertThat(context.getBean(CoursePortsAdapter.class)
                .browse(new CoursePorts.BrowseFilter(null, null, null, 10)).items())
                .extracting(CoursePorts.BrowseCourse::name).contains("等待资料课程 E");
    }

    private static UUID createCourse(CourseAuthoringService authoring, CourseSupport.Actor teacher, String name) {
        var created = authoring.create(teacher, new CourseAuthoringService.CreateRequest(name, "介绍"));
        UUID courseId = created.courseId();
        authoring.saveStructure(teacher, courseId, new CourseAuthoringService.StructureRequest(0,
                List.of(new CourseAuthoringService.ChapterInput(null, 0, "第一章",
                        List.of(new CourseAuthoringService.SectionInput(null, 0, "第一节"))))));
        return courseId;
    }

    private static UUID approve(CourseAuthoringService authoring, CourseReviewService reviews,
            CourseSupport.Actor teacher, CourseSupport.Actor admin, UUID courseId, String type) {
        long revision = authoring.getDraft(teacher, courseId).draftRevision();
        var submitted = reviews.submit(teacher, courseId, new CourseReviewService.Submission(type, revision, "审核"));
        var approved = reviews.decide(admin, submitted.requestId(),
                new CourseReviewService.Decision("APPROVE", null, null, false, null));
        assertThat(approved.status()).isEqualTo("APPROVED");
        assertThat(approved.publishedContentId()).isNotNull();
        return approved.publishedContentId();
    }

    private static long currentDraftRevision(CourseAuthoringService authoring, CourseSupport.Actor teacher,
            UUID courseId) {
        return authoring.getDraft(teacher, courseId).draftRevision();
    }

    private static PublicationPort.Candidate candidate(JdbcTemplate jdbc, UUID contentId) {
        Map<String, Object> row = jdbc.queryForMap("""
                SELECT course_id, publication_epoch, input_digest FROM public.course_publication
                WHERE content_id = ?
                """, contentId);
        return new PublicationPort.Candidate(PublicationPort.Kind.COURSE, (UUID) row.get("course_id"),
                contentId, ((Number) row.get("publication_epoch")).longValue(), (String) row.get("input_digest"));
    }

    private static PublicationPort.Intent searchIntent(JdbcTemplate jdbc, UUID candidateId) {
        var codec = new IndexMessageCodec();
        for (Map<String, Object> row : jdbc.queryForList("""
                SELECT source_id, payload_ref FROM public.async_outbox
                WHERE routing_key = 'course.search' ORDER BY created_at, message_id
                """)) {
            var envelope = envelope((UUID) row.get("source_id"), (String) row.get("payload_ref"),
                    IndexMessageCodec.COURSE_ROUTING_KEY);
            PublicationPort.Intent intent = codec.decodeIntent(envelope);
            if (intent.candidate().candidateId().equals(candidateId)) {
                return intent;
            }
        }
        throw new AssertionError("Missing course.search intent for " + candidateId);
    }

    private static List<PublicationPort.RetiredScope> cleanupScopes(JdbcTemplate jdbc) {
        var codec = new IndexMessageCodec();
        List<PublicationPort.RetiredScope> scopes = new ArrayList<>();
        for (Map<String, Object> row : jdbc.queryForList("""
                SELECT source_id, payload_ref FROM public.async_outbox
                WHERE routing_key = 'qa.index.cleanup' ORDER BY created_at, message_id
                """)) {
            scopes.add(codec.decodeRetiredScope(envelope((UUID) row.get("source_id"),
                    (String) row.get("payload_ref"), IndexMessageCodec.CLEANUP_ROUTING_KEY)));
        }
        return scopes;
    }

    private static List<PublicationPort.RetiredScope> cleanupFor(JdbcTemplate jdbc, UUID candidateId) {
        return cleanupScopes(jdbc).stream()
                .filter(scope -> scope.candidate().candidateId().equals(candidateId)).toList();
    }

    private static void assertCleanup(JdbcTemplate jdbc, PublicationPort.Candidate candidate, String scope,
            long epoch) {
        assertThat(candidate.publicationEpoch()).isEqualTo(epoch);
        assertThat(cleanupFor(jdbc, candidate.candidateId()))
                .containsExactly(new PublicationPort.RetiredScope(candidate, scope));
    }

    private static MessageEnvelope envelope(UUID sourceId, String payload, String routingKey) {
        return new MessageEnvelope(UUID.randomUUID(), UUID.randomUUID(), MessageKind.TASK,
                IndexMessageCodec.SCHEMA_VERSION, "course", "course.publication", sourceId, 0,
                UUID.randomUUID(), IndexMessageCodec.DESTINATION, routingKey, 1, payload, null, null);
    }

    private static PublicationPort.Receipt receipt(PublicationPort.Candidate candidate, long attempt,
            PublicationPort.Outcome outcome, String scope) {
        PublicationPort.ExecutionKey key = new PublicationPort.ExecutionKey(candidate, attempt);
        PublicationPort.Verification verification = outcome == PublicationPort.Outcome.VERIFIED
                ? new PublicationPort.Verification("generation-1", 1024, scope, 2, 2, "sha256:verified") : null;
        String failure = outcome == PublicationPort.Outcome.VERIFIED ? null : "INDEX_RETRYABLE_FAILURE";
        return new PublicationPort.Receipt(key, outcome, verification, failure);
    }

    private static String publicationStatus(JdbcTemplate jdbc, UUID contentId) {
        return jdbc.queryForObject("SELECT status FROM public.course_publication WHERE content_id = ?",
                String.class, contentId);
    }

    private static long publicationAttempt(JdbcTemplate jdbc, UUID contentId) {
        Long attempt = jdbc.queryForObject("SELECT attempt FROM public.course_publication WHERE content_id = ?",
                Long.class, contentId);
        return attempt == null ? 0 : attempt;
    }

    private static String publicationFailure(JdbcTemplate jdbc, UUID contentId) {
        return jdbc.queryForObject("SELECT failure_code FROM public.course_publication WHERE content_id = ?",
                String.class, contentId);
    }

    private static String publicationScope(JdbcTemplate jdbc, UUID contentId) {
        return jdbc.queryForObject("SELECT index_scope FROM public.course_publication WHERE content_id = ?",
                String.class, contentId);
    }

    private static String publicationDigest(JdbcTemplate jdbc, UUID contentId) {
        return jdbc.queryForObject("SELECT input_digest FROM public.course_publication WHERE content_id = ?",
                String.class, contentId);
    }

    private static Object column(JdbcTemplate jdbc, String column, UUID courseId) {
        return jdbc.queryForObject("SELECT " + column + " FROM public.course WHERE id = ?", Object.class, courseId);
    }

    private static int snapshotCount(JdbcTemplate jdbc, UUID courseId, String event) {
        Integer count = jdbc.queryForObject(
                "SELECT count(*) FROM public.course_snapshot WHERE course_id = ? AND event = ?",
                Integer.class, courseId, event);
        return count == null ? 0 : count;
    }

    static final class ReceiptPort implements PublicationPort {
        private final Map<UUID, Receipt> latest = new HashMap<>();
        int visibilityChanges;

        void latest(Candidate candidate, Receipt receipt) {
            latest.put(candidate.candidateId(), receipt);
        }

        @Override
        public void register(Intent intent) {
            throw new AssertionError("Production approval must not call register");
        }

        @Override
        public ExecutionKey requestRetry(Candidate candidate, String idempotencyKey) {
            Receipt current = latest.get(candidate.candidateId());
            long attempt = current == null ? 2 : current.execution().attempt() + 1;
            return new ExecutionKey(candidate, attempt);
        }

        @Override
        public Optional<Receipt> lockCurrentReceipt(ExecutionKey expected) {
            Receipt receipt = latest.get(expected.candidate().candidateId());
            if (receipt == null || !receipt.execution().equals(expected)) {
                return Optional.empty();
            }
            return Optional.of(receipt);
        }

        @Override
        public Optional<Receipt> lockLatestReceipt(Candidate candidate) {
            Receipt receipt = latest.get(candidate.candidateId());
            if (receipt == null || !same(candidate, receipt.execution().candidate())) {
                return Optional.empty();
            }
            return Optional.of(receipt);
        }

        @Override
        public void visibilityChanged() {
            visibilityChanges++;
        }

        @Override
        public void retire(RetiredScope retiredScope) {
            throw new UnsupportedOperationException();
        }

        private static boolean same(Candidate left, Candidate right) {
            return left.kind() == right.kind() && left.subjectId().equals(right.subjectId())
                    && left.candidateId().equals(right.candidateId())
                    && left.publicationEpoch() == right.publicationEpoch()
                    && left.inputDigest().equals(right.inputDigest());
        }
    }

    static final class RecordingActivation implements MaterialPorts.CourseActivation {
        volatile boolean reject;
        volatile boolean pending;

        @Override
        public Optional<List<MaterialPorts.ActivationEvidence>> lockAndValidate(
                List<MaterialPorts.ActivationTarget> targets) {
            return reject || pending ? Optional.empty() : Optional.of(List.of());
        }

        @Override
        public boolean hasPendingActivation(List<MaterialPorts.ActivationTarget> targets) {
            return pending;
        }
    }

    private static AnnotationConfigApplicationContext context(PGSimpleDataSource source) {
        var context = new AnnotationConfigApplicationContext();
        context.getEnvironment().getPropertySources().addFirst(new MapPropertySource("course-receipt-it", Map.of(
                "spring.flyway.enabled", "false",
                "spring.jpa.hibernate.ddl-auto", "none",
                "spring.jpa.open-in-view", "false")));
        context.registerBean(PGSimpleDataSource.class, () -> source);
        context.register(JpaConfiguration.class, CourseRepository.class, CourseAuthoringService.class,
                CourseReviewService.class, CoursePublicationService.class, CourseMaintenanceWorkflow.class,
                JpaRuntimeStateStore.class,
                PostgresOutboxNotification.class, JpaOutboxStore.class, CourseIndexOutbox.class,
                ReceiptPort.class, RecordingActivation.class, CoursePortsAdapter.class);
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
        context.registerBean(MaterialPorts.class, () -> new CoursePublicationOutboxIT.UnsupportedMaterialPorts());
        context.refresh();
        return context;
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
