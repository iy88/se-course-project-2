package io.github.iy88.project2.course;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.Mockito.mock;

import io.github.iy88.project2.contracts.course.CoursePorts;
import io.github.iy88.project2.contracts.course.MaterialPorts;
import io.github.iy88.project2.contracts.course.PublicationPort;
import io.github.iy88.project2.notification.ActiveAdministratorReader;
import io.github.iy88.project2.notification.NotificationRegistration;
import io.github.iy88.project2.postgresql.JpaOutboxStore;
import io.github.iy88.project2.postgresql.JpaRuntimeStateStore;
import io.github.iy88.project2.postgresql.PostgresOutboxNotification;
import jakarta.persistence.EntityManager;
import jakarta.persistence.PersistenceContext;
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
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.ExecutionException;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.TimeUnit;
import org.flywaydb.core.Flyway;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.condition.EnabledIfSystemProperty;
import org.postgresql.ds.PGSimpleDataSource;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.autoconfigure.EnableAutoConfiguration;
import org.springframework.boot.persistence.autoconfigure.EntityScan;
import org.springframework.context.annotation.AnnotationConfigApplicationContext;
import org.springframework.context.annotation.Configuration;
import org.springframework.core.env.MapPropertySource;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.transaction.annotation.Transactional;

@EnabledIfSystemProperty(named = "it.dbInitEnvFile", matches = ".+")
class CourseActivationTakedownIT {
    private static final UUID MATERIAL_ID = UUID.fromString("00000000-0000-4000-8000-0000000000c1");
    private static final UUID LOGICAL_FILE_ID = UUID.fromString("00000000-0000-4000-8000-0000000000c2");
    private static final UUID SECOND_MATERIAL_ID = UUID.fromString("00000000-0000-4000-8000-0000000000c3");

    @Test
    void serializesActivationAndMaterialTakedownInBothTransactionOrders() throws Exception {
        var admin = Admin.load(Path.of(System.getProperty("it.dbInitEnvFile")));
        String suffix = UUID.randomUUID().toString().replace("-", "");
        String database = "sk_i02_conc_" + suffix;
        String ownerRole = "sk_i02_conc_owner_" + suffix;
        String appRole = "sk_i02_conc_app_" + suffix;
        String ownerPassword = UUID.randomUUID().toString();
        String appPassword = UUID.randomUUID().toString();
        var adminJdbc = new JdbcTemplate(admin.source(admin.database()));
        try {
            createDatabase(adminJdbc, database, ownerRole, ownerPassword, appRole, appPassword);
            var ownerSource = admin.source(database, ownerRole, ownerPassword);
            var owner = new JdbcTemplate(ownerSource);
            new JdbcTemplate(admin.source(database)).execute("CREATE EXTENSION IF NOT EXISTS vector");
            Flyway.configure().dataSource(ownerSource).defaultSchema("public").load().migrate();
            owner.update("""
                    INSERT INTO public.async_runtime_state (singleton, gate_state, recovery_epoch, topology_version)
                    VALUES (true, 'OPEN', ?, 'course-it')
                    """, UUID.randomUUID());
            owner.execute("""
                    CREATE TABLE public.test_material (
                        material_id uuid PRIMARY KEY,
                        available boolean NOT NULL
                    )
                    """);
            owner.update("INSERT INTO public.test_material (material_id, available) VALUES (?, true)",
                    MATERIAL_ID);
            grantApplicationAccess(owner, appRole);
            var appSource = admin.source(database, appRole, appPassword);
            var appJdbc = new JdbcTemplate(appSource);
            var adminMonitor = new JdbcTemplate(admin.source(database));
            try (var context = context(appSource)) {
                runBothOrders(context, appJdbc, adminMonitor);
            }
        } finally {
            dropDatabase(adminJdbc, database, ownerRole, appRole);
        }
    }

    private static void runBothOrders(AnnotationConfigApplicationContext context, JdbcTemplate jdbc,
            JdbcTemplate monitor) throws Exception {
        var authoring = context.getBean(CourseAuthoringService.class);
        var reviews = context.getBean(CourseReviewService.class);
        var publication = context.getBean(CoursePublicationService.class);
        var activation = context.getBean(LockedActivation.class);
        var harness = context.getBean(MaterialTakedownHarness.class);
        var teacherId = UUID.randomUUID();
        var adminId = UUID.randomUUID();
        var teacher = new CourseSupport.Actor(teacherId, "TEACHER", false);
        var admin = new CourseSupport.Actor(adminId, "ADMIN", true);
        ExecutorService pool = Executors.newFixedThreadPool(3);
        try {
            runActivationThenTakedown(pool, jdbc, monitor, authoring, reviews, publication, activation, harness,
                    teacher, admin);
            jdbc.update("UPDATE public.test_material SET available = true WHERE material_id = ?", MATERIAL_ID);
            activation.clearHold();
            runTakedownThenActivation(pool, jdbc, monitor, authoring, reviews, publication, activation, harness,
                    teacher, admin);
            jdbc.update("UPDATE public.test_material SET available = true WHERE material_id = ?", MATERIAL_ID);
            runInvalidatedUpdateKeepsPublishedVersion(jdbc, authoring, reviews, publication, teacher, admin);
        } finally {
            pool.shutdownNow();
        }
    }

    private static void runActivationThenTakedown(ExecutorService pool, JdbcTemplate jdbc, JdbcTemplate monitor,
            CourseAuthoringService authoring, CourseReviewService reviews, CoursePublicationService publication,
            LockedActivation activation, MaterialTakedownHarness harness, CourseSupport.Actor teacher,
            CourseSupport.Actor admin) throws Exception {
        var pending = prepareCandidate(authoring, reviews, jdbc, teacher, admin, "激活先于撤下");
        var acquired = new CountDownLatch(1);
        var release = new CountDownLatch(1);
        activation.hold(acquired, release);
        Future<CoursePublicationService.Activation> activationFuture =
                pool.submit(() -> publication.activateVerified(pending.execution()));
        assertThat(acquired.await(10, TimeUnit.SECONDS)).isTrue();
        var takedownLocked = new CountDownLatch(1);
        Future<CoursePorts.TakedownImpact> takedownFuture =
                pool.submit(() -> harness.takeDown(MATERIAL_ID, takedownLocked, null));
        assertThat(waitForLockWaiter(monitor)).isTrue();
        assertThat(activationFuture.isDone()).isFalse();
        release.countDown();
        var activated = activationFuture.get(15, TimeUnit.SECONDS);
        assertThat(activated.courseId()).isEqualTo(pending.courseId());
        var impact = takedownFuture.get(15, TimeUnit.SECONDS);
        assertThat(impact.courses()).extracting(CoursePorts.ActiveCourseIdentity::courseId)
                .contains(pending.courseId());
        assertThat(column(jdbc, "current_published_content_id", pending.courseId())).isNull();
        assertThat(column(jdbc, "publication_status", pending.courseId())).isEqualTo("OFFLINE");
        assertThat(snapshotCount(jdbc, pending.courseId(), "FIRST_PUBLISH")).isEqualTo(1);
        assertThat(snapshotCount(jdbc, pending.courseId(), "CASCADE_OFFLINE")).isEqualTo(1);
        assertThat(jdbc.queryForList("""
                SELECT payload_ref FROM public.async_outbox
                WHERE routing_key = 'qa.index.cleanup' AND payload_ref LIKE ?
                """, String.class, "%" + pending.candidateId() + "%")).singleElement()
                .satisfies(payload -> assertThat(payload).contains("\"publicationEpoch\":0",
                        "\"scope\":\"scope\"", "\"candidateId\":\"" + pending.candidateId() + "\""));
    }

    private static void runTakedownThenActivation(ExecutorService pool, JdbcTemplate jdbc, JdbcTemplate monitor,
            CourseAuthoringService authoring, CourseReviewService reviews, CoursePublicationService publication,
            LockedActivation activation, MaterialTakedownHarness harness, CourseSupport.Actor teacher,
            CourseSupport.Actor admin) throws Exception {
        var pending = prepareCandidate(authoring, reviews, jdbc, teacher, admin, "撤下先于激活");
        activation.clearHold();
        var takedownLocked = new CountDownLatch(1);
        var proceed = new CountDownLatch(1);
        Future<CoursePorts.TakedownImpact> takedownFuture =
                pool.submit(() -> harness.takeDown(MATERIAL_ID, takedownLocked, proceed));
        assertThat(takedownLocked.await(10, TimeUnit.SECONDS)).isTrue();
        Future<CoursePublicationService.Activation> activationFuture =
                pool.submit(() -> publication.activateVerified(pending.execution()));
        assertThat(waitForLockWaiter(monitor)).isTrue();
        assertThat(activationFuture.isDone()).isFalse();
        proceed.countDown();
        takedownFuture.get(15, TimeUnit.SECONDS);
        assertThatThrownBy(() -> activationFuture.get(15, TimeUnit.SECONDS))
                .isInstanceOf(ExecutionException.class)
                .hasCauseInstanceOf(CourseFailure.class)
                .satisfies(error -> assertThat(((CourseFailure) error.getCause()).code())
                        .isEqualTo("BINDING_MATERIAL_NOT_AVAILABLE"));
        assertThat(column(jdbc, "current_published_content_id", pending.courseId())).isNull();
        assertThat(column(jdbc, "publication_status", pending.courseId())).isEqualTo("PENDING_PUBLICATION");
        assertThat(snapshotCount(jdbc, pending.courseId(), "FIRST_PUBLISH")).isZero();
        assertThat(publicationStatus(jdbc, pending.candidateId())).isEqualTo("PENDING");
        // The receipt recovery entry settles the business conflict instead of leaving the candidate pending.
        var recovery = new CourseReceiptRecovery(publication, 10);
        recovery.recoverOnce();
        assertThat(publicationStatus(jdbc, pending.candidateId())).isEqualTo("INVALIDATED");
        assertThat(publicationFailure(jdbc, pending.candidateId())).isEqualTo("BINDING_MATERIAL_NOT_AVAILABLE");
        assertThat(column(jdbc, "current_published_content_id", pending.courseId())).isNull();
        assertThat(column(jdbc, "publication_status", pending.courseId())).isEqualTo("FAILED");
        assertThat(snapshotCount(jdbc, pending.courseId(), "FIRST_PUBLISH")).isZero();
        // Replaying the wake and asking for a manual retry cannot publish the invalidated candidate again.
        recovery.receiptAvailable(new PublicationPort.ReceiptAvailable(pending.execution().candidate()));
        assertThat(publicationStatus(jdbc, pending.candidateId())).isEqualTo("INVALIDATED");
        assertThatThrownBy(() -> reviews.retry(admin, pending.candidateId(), "retry-after-takedown"))
                .isInstanceOfSatisfying(CourseFailure.class,
                        failure -> assertThat(failure.code()).isEqualTo("CANDIDATE_INVALIDATED"));
        assertThat(publicationStatus(jdbc, pending.candidateId())).isEqualTo("INVALIDATED");
        assertThat(column(jdbc, "current_published_content_id", pending.courseId())).isNull();
        assertThat(snapshotCount(jdbc, pending.courseId(), "FIRST_PUBLISH")).isZero();
    }

    private static void runInvalidatedUpdateKeepsPublishedVersion(JdbcTemplate jdbc,
            CourseAuthoringService authoring, CourseReviewService reviews, CoursePublicationService publication,
            CourseSupport.Actor teacher, CourseSupport.Actor admin) {
        var first = prepareCandidate(authoring, reviews, jdbc, teacher, admin, "旧正式版保持");
        assertThat(publication.applyLatestReceipt(first.execution().candidate())).isTrue();
        assertThat(column(jdbc, "current_published_content_id", first.courseId())).isEqualTo(first.candidateId());
        assertThat(column(jdbc, "publication_epoch", first.courseId())).isEqualTo(1L);

        jdbc.update("INSERT INTO public.test_material (material_id, available) VALUES (?, true)", SECOND_MATERIAL_ID);
        var draft = authoring.getDraft(teacher, first.courseId());
        UUID sectionId = draft.chapters().getFirst().sections().getFirst().sectionId();
        long revision = draft.draftRevision();
        authoring.saveBindings(teacher, first.courseId(), new CourseAuthoringService.BindingsRequest(revision,
                List.of(new CourseAuthoringService.BindingInput("SECTION", sectionId, MATERIAL_ID),
                        new CourseAuthoringService.BindingInput("SECTION", sectionId, SECOND_MATERIAL_ID))));
        var submitted = reviews.submit(teacher, first.courseId(),
                new CourseReviewService.Submission("UPDATE_PUBLISH", revision + 1, "更新发布"));
        var approved = reviews.decide(admin, submitted.requestId(),
                new CourseReviewService.Decision("APPROVE", null, null, false, null));
        UUID candidateId = approved.publishedContentId();
        PublicationPort.Candidate candidate = candidate(jdbc, candidateId);

        jdbc.update("UPDATE public.test_material SET available = false WHERE material_id = ?", SECOND_MATERIAL_ID);
        var recovery = new CourseReceiptRecovery(publication, 10);
        recovery.recoverOnce();

        assertThat(publicationStatus(jdbc, candidateId)).isEqualTo("INVALIDATED");
        assertThat(publicationFailure(jdbc, candidateId)).isEqualTo("BINDING_MATERIAL_NOT_AVAILABLE");
        assertThat(column(jdbc, "current_published_content_id", first.courseId())).isEqualTo(first.candidateId());
        assertThat(column(jdbc, "publication_epoch", first.courseId())).isEqualTo(1L);
        assertThat(snapshotCount(jdbc, first.courseId(), "FIRST_PUBLISH")).isEqualTo(1);
        assertThat(snapshotCount(jdbc, first.courseId(), "UPDATE_PUBLISH")).isZero();
        recovery.receiptAvailable(new PublicationPort.ReceiptAvailable(candidate));
        assertThatThrownBy(() -> reviews.retry(admin, candidateId, "retry-update-invalidated"))
                .isInstanceOfSatisfying(CourseFailure.class,
                        failure -> assertThat(failure.code()).isEqualTo("CANDIDATE_INVALIDATED"));
        assertThat(publicationStatus(jdbc, candidateId)).isEqualTo("INVALIDATED");
        assertThat(column(jdbc, "current_published_content_id", first.courseId())).isEqualTo(first.candidateId());
        assertThat(column(jdbc, "publication_epoch", first.courseId())).isEqualTo(1L);
        assertThat(snapshotCount(jdbc, first.courseId(), "UPDATE_PUBLISH")).isZero();
    }

    private static PublicationPort.Candidate candidate(JdbcTemplate jdbc, UUID contentId) {
        Map<String, Object> row = jdbc.queryForMap("""
                SELECT course_id, publication_epoch, input_digest FROM public.course_publication
                WHERE content_id = ?
                """, contentId);
        return new PublicationPort.Candidate(PublicationPort.Kind.COURSE, (UUID) row.get("course_id"), contentId,
                ((Number) row.get("publication_epoch")).longValue(), (String) row.get("input_digest"));
    }

    private static String publicationStatus(JdbcTemplate jdbc, UUID contentId) {
        return jdbc.queryForObject("SELECT status FROM public.course_publication WHERE content_id = ?",
                String.class, contentId);
    }

    private static String publicationFailure(JdbcTemplate jdbc, UUID contentId) {
        return jdbc.queryForObject("SELECT failure_code FROM public.course_publication WHERE content_id = ?",
                String.class, contentId);
    }

    private record PendingCourse(UUID courseId, UUID candidateId, PublicationPort.ExecutionKey execution) { }

    private static PendingCourse prepareCandidate(CourseAuthoringService authoring, CourseReviewService reviews,
            JdbcTemplate jdbc, CourseSupport.Actor teacher, CourseSupport.Actor admin, String name) {
        var created = authoring.create(teacher, new CourseAuthoringService.CreateRequest(name, "并发验收课程"));
        UUID courseId = created.courseId();
        var structure = authoring.saveStructure(teacher, courseId, new CourseAuthoringService.StructureRequest(0,
                List.of(new CourseAuthoringService.ChapterInput(null, 0, "第一章",
                        List.of(new CourseAuthoringService.SectionInput(null, 0, "第一节"))))));
        UUID sectionId = structure.chapters().getFirst().sections().getFirst().sectionId();
        authoring.saveBindings(teacher, courseId, new CourseAuthoringService.BindingsRequest(1,
                List.of(new CourseAuthoringService.BindingInput("SECTION", sectionId, MATERIAL_ID))));
        UUID referenceId = UUID.randomUUID();
        authoring.saveSectionBody(teacher, courseId, sectionId, new CourseAuthoringService.BodyRequest(2,
                "正文 ::material{ref=\"" + referenceId + "\"}",
                List.of(new CourseAuthoringService.ReferenceInput(referenceId, LOGICAL_FILE_ID, "PDF"))));
        var submitted = reviews.submit(teacher, courseId,
                new CourseReviewService.Submission("FIRST_PUBLISH", 3, "并发发布"));
        var approved = reviews.decide(admin, submitted.requestId(),
                new CourseReviewService.Decision("APPROVE", null, null, false, null));
        UUID candidateId = approved.publishedContentId();
        long epoch = 0;
        String digest = jdbc.queryForObject(
                "SELECT input_digest FROM public.course_publication WHERE content_id = ?", String.class, candidateId);
        var candidate = new PublicationPort.Candidate(PublicationPort.Kind.COURSE, courseId, candidateId, epoch,
                digest);
        return new PendingCourse(courseId, candidateId, new PublicationPort.ExecutionKey(candidate, 1L));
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

    private static boolean waitForLockWaiter(JdbcTemplate monitor) throws InterruptedException {
        long deadline = System.nanoTime() + TimeUnit.SECONDS.toNanos(10);
        while (System.nanoTime() < deadline) {
            Integer waiting = monitor.queryForObject("""
                    SELECT count(*) FROM pg_stat_activity
                    WHERE datname = current_database() AND wait_event_type = 'Lock'
                    """, Integer.class);
            if (waiting != null && waiting > 0) {
                return true;
            }
            Thread.sleep(25);
        }
        return false;
    }

    static class LockedActivation implements MaterialPorts.CourseActivation {
        @PersistenceContext
        private EntityManager em;
        private volatile CountDownLatch acquired;
        private volatile CountDownLatch release;

        void hold(CountDownLatch acquiredLatch, CountDownLatch releaseLatch) {
            this.acquired = acquiredLatch;
            this.release = releaseLatch;
        }

        void clearHold() {
            this.acquired = null;
            this.release = null;
        }

        @Override
        public Optional<List<MaterialPorts.ActivationEvidence>> lockAndValidate(
                List<MaterialPorts.ActivationTarget> targets) {
            for (MaterialPorts.ActivationTarget target : targets) {
                List<?> rows = em.createNativeQuery("""
                        SELECT available FROM public.test_material WHERE material_id = :id FOR UPDATE
                        """).setParameter("id", target.materialId()).getResultList();
                if (rows.isEmpty() || !Boolean.TRUE.equals(rows.getFirst())) {
                    return Optional.empty();
                }
            }
            pauseIfHeld();
            return Optional.of(List.of());
        }

        private void pauseIfHeld() {
            CountDownLatch acquiredLatch = this.acquired;
            CountDownLatch releaseLatch = this.release;
            if (acquiredLatch == null || releaseLatch == null) {
                return;
            }
            acquiredLatch.countDown();
            try {
                if (!releaseLatch.await(15, TimeUnit.SECONDS)) {
                    throw new IllegalStateException("Timed out waiting to release the activation lock.");
                }
            } catch (InterruptedException failure) {
                Thread.currentThread().interrupt();
                throw new IllegalStateException("Interrupted while holding activation lock.", failure);
            }
        }
    }

    static class MaterialTakedownHarness {
        @PersistenceContext
        private EntityManager em;
        @Autowired
        private CoursePortsAdapter ports;

        @Transactional
        public CoursePorts.TakedownImpact takeDown(UUID materialId, CountDownLatch locked,
                CountDownLatch proceed) {
            List<?> rows = em.createNativeQuery("""
                    SELECT available FROM public.test_material WHERE material_id = :id FOR UPDATE
                    """).setParameter("id", materialId).getResultList();
            assertThat(rows).hasSize(1);
            em.createNativeQuery("""
                    UPDATE public.test_material SET available = false WHERE material_id = :id
                    """).setParameter("id", materialId).executeUpdate();
            signal(locked);
            await(proceed);
            return ports.recheckAndApplyTakedown(materialId, null, null);
        }

        private static void signal(CountDownLatch latch) {
            if (latch != null) {
                latch.countDown();
            }
        }

        private static void await(CountDownLatch latch) {
            if (latch == null) {
                return;
            }
            try {
                if (!latch.await(15, TimeUnit.SECONDS)) {
                    throw new IllegalStateException("Timed out waiting to release takedown.");
                }
            } catch (InterruptedException failure) {
                Thread.currentThread().interrupt();
                throw new IllegalStateException("Interrupted during takedown.", failure);
            }
        }
    }

    private static AnnotationConfigApplicationContext context(PGSimpleDataSource source) {
        var context = new AnnotationConfigApplicationContext();
        context.getEnvironment().getPropertySources().addFirst(new MapPropertySource("course-it", Map.of(
                "spring.flyway.enabled", "false",
                "spring.jpa.hibernate.ddl-auto", "none",
                "spring.jpa.open-in-view", "false")));
        context.registerBean(PGSimpleDataSource.class, () -> source);
        context.register(JpaConfiguration.class, CourseRepository.class, CourseAuthoringService.class,
                CourseReviewService.class, CoursePublicationService.class, CourseMaintenanceWorkflow.class,
                CoursePortsAdapter.class,
                JpaRuntimeStateStore.class, PostgresOutboxNotification.class, JpaOutboxStore.class,
                CourseIndexOutbox.class);
        context.registerBean(NotificationRegistration.class, () -> mock(NotificationRegistration.class));
        context.registerBean(ActiveAdministratorReader.class, () -> mock(ActiveAdministratorReader.class));
        context.registerBean(LockedActivation.class);
        context.registerBean(MaterialTakedownHarness.class);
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
        context.registerBean(MaterialPorts.class, () -> new MaterialPorts() {
            @Override
            public LogicalFile resolveForDraft(CoursePorts.Subject editor, DraftContext draft, UUID logicalFileId) {
                return new LogicalFile(MATERIAL_ID, logicalFileId, "file.pdf", "application/pdf");
            }

            @Override
            public List<DraftMaterial> inspectDraftMaterials(UUID actorId, boolean admin, List<UUID> materialIds) {
                List<DraftMaterial> result = new ArrayList<>();
                for (UUID materialId : materialIds) {
                    UUID versionId = UUID.nameUUIDFromBytes(("version:" + materialId).getBytes(
                            java.nio.charset.StandardCharsets.UTF_8));
                    UUID fileId = UUID.nameUUIDFromBytes(("file:" + materialId).getBytes(
                            java.nio.charset.StandardCharsets.UTF_8));
                    result.add(new DraftMaterial(materialId, "示例资料", materialId, "file.pdf", "application/pdf",
                            versionId, 1, versionId, 1, "AVAILABLE", fileId, "CONFIRMED", "READY", true, true));
                }
                return result;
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
                return List.of(new ActiveMaterial(MATERIAL_ID, UUID.randomUUID(), 1L, 1L, "fp", "示例资料"));
            }
        });
        context.registerBean(PublicationPort.class, () -> new PublicationPort() {
            @Override
            public void register(Intent intent) {
                throw new AssertionError("Production approval must write the outbox instead of calling register");
            }

            @Override
            public ExecutionKey requestRetry(Candidate candidate, String idempotencyKey) {
                return new ExecutionKey(candidate, 2L);
            }

            @Override
            public Optional<Receipt> lockCurrentReceipt(ExecutionKey expected) {
                return Optional.of(new Receipt(expected, Outcome.VERIFIED,
                        new Verification("model-gen", 1024, "scope", 1, 1, "digest"), null));
            }

            @Override
            public Optional<Receipt> lockLatestReceipt(Candidate candidate) {
                return lockCurrentReceipt(new ExecutionKey(candidate, 1L));
            }

            @Override
            public void visibilityChanged() {
            }

            @Override
            public void retire(RetiredScope retiredScope) {
            }
        });
        context.refresh();
        return context;
    }

    private static void createDatabase(JdbcTemplate admin, String database, String ownerRole, String ownerPassword,
            String appRole, String appPassword) {
        admin.execute("CREATE ROLE " + ownerRole + " LOGIN PASSWORD '" + ownerPassword + "'");
        admin.execute("CREATE ROLE " + appRole + " LOGIN PASSWORD '" + appPassword + "'");
        admin.execute("CREATE DATABASE " + database + " OWNER " + ownerRole);
    }

    private static void grantApplicationAccess(JdbcTemplate owner, String appRole) {
        owner.execute("GRANT USAGE ON SCHEMA public TO " + appRole);
        owner.execute("GRANT SELECT, INSERT, UPDATE, DELETE ON ALL TABLES IN SCHEMA public TO " + appRole);
        owner.execute("REVOKE ALL ON TABLE public.flyway_schema_history FROM " + appRole);
    }

    private static void dropDatabase(JdbcTemplate admin, String database, String ownerRole, String appRole) {
        admin.execute("SELECT pg_terminate_backend(pid) FROM pg_stat_activity WHERE datname = '" + database + "'");
        admin.execute("DROP DATABASE IF EXISTS " + database);
        admin.execute("DROP ROLE IF EXISTS " + appRole + ", " + ownerRole);
    }

    @Configuration(proxyBeanMethods = false)
    @EnableAutoConfiguration
    @EntityScan(basePackages = {"io.github.iy88.project2.course", "io.github.iy88.project2.postgresql"})
    static class JpaConfiguration {
    }

    private record Admin(String url, String username, String password) {
        static Admin load(Path file) throws IOException {
            var properties = new Properties();
            try (var reader = Files.newBufferedReader(file)) {
                properties.load(reader);
            }
            if (!"dev".equals(properties.getProperty("APP_ENV"))) {
                throw new IllegalArgumentException("The PostgreSQL integration file must set APP_ENV=dev");
            }
            return new Admin(required(properties, "DATABASE_URL"), required(properties, "DATABASE_USERNAME"),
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
