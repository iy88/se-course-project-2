package io.github.iy88.project2.course;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.Mockito.mock;

import io.github.iy88.project2.contracts.course.CoursePorts;
import io.github.iy88.project2.contracts.course.MaterialPorts;
import io.github.iy88.project2.contracts.course.PublicationPort;
import io.github.iy88.project2.material.access.MaterialPortsImpl;
import io.github.iy88.project2.material.audit.MaterialChangeLogRepository;
import io.github.iy88.project2.material.extraction.MaterialExtractionBlockRepository;
import io.github.iy88.project2.material.extraction.MaterialExtractionRepository;
import io.github.iy88.project2.material.extraction.MaterialExtractions;
import io.github.iy88.project2.material.kernel.MaterialAccounts;
import io.github.iy88.project2.material.review.MaterialJointReviews;
import io.github.iy88.project2.material.review.MaterialReviewRepository;
import io.github.iy88.project2.material.takedown.MaterialTakedownRepository;
import io.github.iy88.project2.material.takedown.MaterialTakedowns;
import io.github.iy88.project2.material.tasks.MaterialTasks;
import io.github.iy88.project2.material.upload.MaterialObjectRepository;
import io.github.iy88.project2.material.version.MaterialFileRepository;
import io.github.iy88.project2.material.version.MaterialRepository;
import io.github.iy88.project2.material.version.MaterialVersionRepository;
import io.github.iy88.project2.material.version.MaterialVersions;
import io.github.iy88.project2.notification.ActiveAdministratorReader;
import io.github.iy88.project2.notification.NotificationRegistration;
import io.github.iy88.project2.postgresql.JpaOutboxStore;
import io.github.iy88.project2.postgresql.JpaRuntimeStateStore;
import io.github.iy88.project2.postgresql.PostgresOutboxNotification;
import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.sql.Timestamp;
import java.time.Instant;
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
import org.springframework.boot.autoconfigure.EnableAutoConfiguration;
import org.springframework.boot.persistence.autoconfigure.EntityScan;
import org.springframework.context.annotation.AnnotationConfigApplicationContext;
import org.springframework.context.annotation.Configuration;
import org.springframework.core.env.MapPropertySource;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.transaction.annotation.Transactional;

/** Real PostgreSQL race between a joint course update and taking down a retained material. */
@EnabledIfSystemProperty(named = "it.dbInitEnvFile", matches = ".+")
class CourseJointActivationTakedownIT {
    private static final UUID TEACHER_ID = UUID.fromString("00000000-0000-4000-8000-0000000000a0");
    private static final UUID ADMIN_ID = UUID.fromString("00000000-0000-4000-8000-0000000000a1");
    private static final UUID MATERIAL_A = UUID.fromString("00000000-0000-4000-8000-000000000101");
    private static final UUID VERSION_A = UUID.fromString("00000000-0000-4000-8000-000000000111");
    private static final UUID FILE_A = UUID.fromString("00000000-0000-4000-8000-000000000121");
    private static final UUID OBJECT_A = UUID.fromString("00000000-0000-4000-8000-000000000131");
    private static final UUID MATERIAL_B = UUID.fromString("00000000-0000-4000-8000-000000000202");
    private static final UUID VERSION_B = UUID.fromString("00000000-0000-4000-8000-000000000211");
    private static final UUID FILE_B = UUID.fromString("00000000-0000-4000-8000-000000000221");
    private static final UUID OBJECT_B = UUID.fromString("00000000-0000-4000-8000-000000000231");

    @Test
    void jointUpdateAndTakedownOfRetainedMaterialDoNotDeadlockOrPublishHalfTheGroup() throws Exception {
        runScenario((context, jdbc, monitor) -> {
            JointRace race = prepareScenario(context, jdbc);
            var publication = context.getBean(CoursePublicationService.class);
            var materialTakedowns = context.getBean(MaterialTakedowns.class);
            var materialPorts = context.getBean(PausingMaterialPorts.class);
            var candidate = courseCandidate(jdbc, race.courseId(), race.newContentId());
            materialPorts.pauseAfterActivation();
            ExecutorService pool = Executors.newFixedThreadPool(2);
            try {
                Future<Boolean> joint = pool.submit(() -> publication.applyLatestReceipt(candidate));
                assertThat(materialPorts.awaitPaused(10, TimeUnit.SECONDS)).isTrue();
                Future<?> takedown = pool.submit(() -> materialTakedowns.decide(ADMIN_ID, "ADMIN",
                        race.takedownRequestId(), "APPROVE", "并发撤下保留资料", race.fingerprint(), Instant.now()));
                assertThat(waitForLockWaiter(monitor)).isTrue();
                assertThat(joint.isDone()).isFalse();
                materialPorts.release();

                assertThat(joint.get(15, TimeUnit.SECONDS)).isTrue();
                assertThatThrownBy(() -> takedown.get(15, TimeUnit.SECONDS))
                        .isInstanceOf(ExecutionException.class)
                        .hasCauseInstanceOf(CourseFailure.class)
                        .satisfies(error -> assertThat(((CourseFailure) error.getCause()).code())
                                .isEqualTo("TAKEDOWN_IMPACT_CHANGED"));
                assertThat(column(jdbc, "current_published_content_id", race.courseId()))
                        .isEqualTo(race.newContentId());
                assertThat(column(jdbc, "publication_status", race.courseId())).isEqualTo("PUBLISHED");
                assertThat(column(jdbc, "publication_epoch", race.courseId())).isEqualTo(2L);
                assertThat(versionStatus(jdbc, VERSION_A)).isEqualTo("AVAILABLE");
                assertThat(versionStatus(jdbc, VERSION_B)).isEqualTo("AVAILABLE");
                assertThat(jointReservation(jdbc, VERSION_B)).isNull();
                assertThat(publicationStatus(jdbc, race.newContentId())).isEqualTo("VERIFIED");
                assertThat(takedownStatus(jdbc, race.takedownRequestId())).isEqualTo("OPEN");
                assertThat(snapshotCount(jdbc, race.courseId(), "UPDATE_PUBLISH")).isEqualTo(1);
            } finally {
                pool.shutdownNow();
            }
        });
    }

    @Test
    void takedownCommittedBeforeJointActivationInvalidatesTheWholeGroup() throws Exception {
        runScenario((context, jdbc, monitor) -> {
            JointRace race = prepareScenario(context, jdbc);
            var publication = context.getBean(CoursePublicationService.class);
            var materialTakedowns = context.getBean(MaterialTakedowns.class);
            var coursePorts = context.getBean(PausingCoursePorts.class);
            var candidate = courseCandidate(jdbc, race.courseId(), race.newContentId());
            coursePorts.pauseBeforeCourse();
            ExecutorService pool = Executors.newFixedThreadPool(2);
            try {
                Future<?> takedown = pool.submit(() -> materialTakedowns.decide(ADMIN_ID, "ADMIN",
                        race.takedownRequestId(), "APPROVE", "先撤下保留资料", race.fingerprint(), Instant.now()));
                assertThat(coursePorts.awaitPaused(10, TimeUnit.SECONDS)).isTrue();
                Future<Boolean> joint = pool.submit(() -> publication.applyLatestReceipt(candidate));
                assertThat(waitForLockWaiter(monitor)).isTrue();
                assertThat(takedown.isDone()).isFalse();
                coursePorts.release();

                takedown.get(15, TimeUnit.SECONDS);
                assertThat(joint.get(15, TimeUnit.SECONDS)).isTrue();
                assertThat(column(jdbc, "current_published_content_id", race.courseId())).isNull();
                assertThat(column(jdbc, "publication_status", race.courseId())).isEqualTo("OFFLINE");
                assertThat(column(jdbc, "publication_epoch", race.courseId())).isEqualTo(2L);
                assertThat(versionStatus(jdbc, VERSION_A)).isEqualTo("OFF_SHELF");
                assertThat(versionStatus(jdbc, VERSION_B)).isEqualTo("PUBLICATION_INVALIDATED");
                assertThat(jointReservation(jdbc, VERSION_B)).isNull();
                assertThat(publicationStatus(jdbc, race.newContentId())).isEqualTo("SUPERSEDED");
                assertThat(takedownStatus(jdbc, race.takedownRequestId())).isEqualTo("APPROVED");
                assertThat(snapshotCount(jdbc, race.courseId(), "UPDATE_PUBLISH")).isZero();
                assertThat(snapshotCount(jdbc, race.courseId(), "CASCADE_OFFLINE")).isEqualTo(1);
            } finally {
                pool.shutdownNow();
            }
        });
    }

    @Test
    void replayRechecksBindingsWithdrawsCandidateAndClosesTheOriginalRequest() throws Exception {
        runScenario((context, jdbc, monitor) -> {
            var race = prepareScenario(context, jdbc);
            var service = context.getBean(MaterialTakedowns.class);
            UUID candidate = UUID.randomUUID();
            jdbc.update("""
                    INSERT INTO material_version(id,material_id,version_no,version_status,created_by,file_set_fingerprint)
                    VALUES (?,?,2,'PENDING_REVIEW',?,repeat('a',64))
                    """, candidate, MATERIAL_A, TEACHER_ID);
            var decision = new io.github.iy88.project2.core.recovery.RecoveryChange.Decision(
                    race.takedownRequestId(), "ADMIN", "恢复撤下", race.fingerprint(), candidate);
            var change = new io.github.iy88.project2.core.recovery.RecoveryChange(UUID.randomUUID(),
                    io.github.iy88.project2.core.recovery.RecoveryChange.Action.TAKE_DOWN, ADMIN_ID,
                    MATERIAL_A, VERSION_A, jdbc.queryForObject("SELECT source_revision FROM material WHERE id=?",
                            Long.class, MATERIAL_A), Instant.now(), decision);
            var tx = new org.springframework.transaction.support.TransactionTemplate(
                    context.getBean(org.springframework.transaction.PlatformTransactionManager.class));
            tx.executeWithoutResult(status -> service.restoreTakedown(change));
            assertThat(column(jdbc, "publication_status", race.courseId())).isEqualTo("OFFLINE");
            assertThat(versionStatus(jdbc, VERSION_A)).isEqualTo("OFF_SHELF");
            assertThat(versionStatus(jdbc, candidate)).isEqualTo("WITHDRAWN");
            assertThat(takedownStatus(jdbc, race.takedownRequestId())).isEqualTo("APPROVED");
            assertThat(jdbc.queryForObject("""
                    SELECT auto_withdrawn_version_id FROM material_takedown_request WHERE id=?
                    """, UUID.class, race.takedownRequestId())).isEqualTo(candidate);
            assertThat(snapshotCount(jdbc, race.courseId(), "CASCADE_OFFLINE")).isEqualTo(1);
        });
    }

    @Test
    void replayBeforeApplicationOrConfirmationUsesOriginalFactsAndRestoredBindings() throws Exception {
        for (boolean exists : new boolean[]{false, true}) {
            runScenario((context, jdbc, monitor) -> {
                var race = prepareScenario(context, jdbc);
                var service = context.getBean(MaterialTakedowns.class);
                var facts = jdbc.queryForObject("""
                        SELECT requested_by,reason,created_at,impact_snapshot,impact_confirmed_at
                        FROM material_takedown_request WHERE id=?
                        """, (row, n) -> new io.github.iy88.project2.core.recovery.RecoveryChange.RequestFacts(
                                row.getObject(1, UUID.class), row.getString(2), row.getTimestamp(3).toInstant(),
                                row.getString(4), row.getTimestamp(5).toInstant()), race.takedownRequestId());
                if (exists) {
                    jdbc.update("""
                            UPDATE material_takedown_request SET impact_fingerprint=NULL, impact_snapshot=NULL,
                                impact_confirmed_at=NULL, impact_confirmed_version_id=NULL WHERE id=?
                            """, race.takedownRequestId());
                } else {
                    jdbc.update("DELETE FROM material_takedown_request WHERE id=?", race.takedownRequestId());
                }
                var decision = new io.github.iy88.project2.core.recovery.RecoveryChange.Decision(
                        race.takedownRequestId(), "ADMIN", "原审批", race.fingerprint(), UUID.randomUUID(), facts);
                var change = new io.github.iy88.project2.core.recovery.RecoveryChange(UUID.randomUUID(),
                        io.github.iy88.project2.core.recovery.RecoveryChange.Action.TAKE_DOWN, ADMIN_ID,
                        MATERIAL_A, VERSION_A, jdbc.queryForObject("SELECT source_revision FROM material WHERE id=?",
                                Long.class, MATERIAL_A), Instant.now(), decision);
                var tx = new org.springframework.transaction.support.TransactionTemplate(
                        context.getBean(org.springframework.transaction.PlatformTransactionManager.class));
                tx.executeWithoutResult(status -> service.restoreTakedown(change));
                assertThat(column(jdbc, "publication_status", race.courseId())).isEqualTo("OFFLINE");
                assertThat(versionStatus(jdbc, VERSION_A)).isEqualTo("OFF_SHELF");
                assertThat(jdbc.queryForObject("""
                        SELECT count(*) FROM material_takedown_request WHERE id=? AND requested_by=?
                          AND reviewer_id=? AND impact_confirmed_version_id=? AND impact_fingerprint=?
                          AND takedown_status='APPROVED' AND auto_withdrawn_version_id IS NULL
                          AND decision_reason='原审批' AND impact_snapshot=?::jsonb
                        """, Integer.class, race.takedownRequestId(), facts.requester(), ADMIN_ID, VERSION_A,
                        race.fingerprint(), facts.snapshot())).isEqualTo(1);
            });
        }
    }

    private static JointRace prepareScenario(AnnotationConfigApplicationContext context, JdbcTemplate jdbc) {
        assertThat(jdbc.queryForObject("SELECT to_regclass('public.material_version_joint_review') IS NOT NULL",
                Boolean.class)).isTrue();
        seedMaterial(jdbc, MATERIAL_A, VERSION_A, FILE_A, OBJECT_A, "旧资料", "AVAILABLE", "hash-a");
        seedMaterial(jdbc, MATERIAL_B, VERSION_B, FILE_B, OBJECT_B, "新资料", "EDITING", "hash-b");
        var authoring = context.getBean(CourseAuthoringService.class);
        var reviews = context.getBean(CourseReviewService.class);
        var publication = context.getBean(CoursePublicationService.class);
        var materialTakedowns = context.getBean(MaterialTakedowns.class);
        var teacher = new CourseSupport.Actor(TEACHER_ID, "TEACHER", false);
        var admin = new CourseSupport.Actor(ADMIN_ID, "ADMIN", true);

        var created = authoring.create(teacher, new CourseAuthoringService.CreateRequest("联合并发课程", "并发验收"));
        UUID courseId = created.courseId();
        var structure = authoring.saveStructure(teacher, courseId, new CourseAuthoringService.StructureRequest(0,
                List.of(new CourseAuthoringService.ChapterInput(null, 0, "第一章",
                        List.of(new CourseAuthoringService.SectionInput(null, 0, "第一节"))))));
        UUID sectionId = structure.chapters().getFirst().sections().getFirst().sectionId();
        var firstBindings = authoring.saveBindings(teacher, courseId, new CourseAuthoringService.BindingsRequest(1,
                List.of(new CourseAuthoringService.BindingInput("SECTION", sectionId, MATERIAL_A))));
        var firstSubmitted = reviews.submit(teacher, courseId, new CourseReviewService.Submission("FIRST_PUBLISH",
                firstBindings.draftRevision(), "首次上线"));
        var firstApproved = reviews.decide(admin, firstSubmitted.requestId(),
                new CourseReviewService.Decision("APPROVE", null, null, false, null));
        UUID firstContentId = firstApproved.publishedContentId();
        assertThat(publication.applyLatestReceipt(courseCandidate(jdbc, courseId, firstContentId))).isTrue();

        var draft = authoring.getDraft(teacher, courseId);
        var updatedBindings = authoring.saveBindings(teacher, courseId, new CourseAuthoringService.BindingsRequest(
                draft.draftRevision(), List.of(
                        new CourseAuthoringService.BindingInput("SECTION", sectionId, MATERIAL_A),
                        new CourseAuthoringService.BindingInput("SECTION", sectionId, MATERIAL_B))));
        var jointSubmitted = reviews.submit(teacher, courseId, new CourseReviewService.Submission("UPDATE_PUBLISH",
                updatedBindings.draftRevision(), "联合更新"));
        var jointApproved = reviews.decide(admin, jointSubmitted.requestId(),
                new CourseReviewService.Decision("APPROVE", null, null, false, null));
        UUID newContentId = jointApproved.publishedContentId();
        var accepted = materialTakedowns.request(ADMIN_ID, true, MATERIAL_A, "并发撤下旧资料", Instant.now());
        UUID takedownRequestId = accepted.request().requestId();
        String fingerprint = accepted.impact().fingerprint();
        materialTakedowns.confirm(ADMIN_ID, true, takedownRequestId, fingerprint, Instant.now());
        return new JointRace(courseId, newContentId, takedownRequestId, fingerprint);
    }

    private static void seedMaterial(JdbcTemplate jdbc, UUID materialId, UUID versionId, UUID fileId, UUID objectId,
            String name, String versionStatus, String contentHash) {
        Timestamp now = Timestamp.from(Instant.now());
        String fingerprint = MaterialExtractions.fingerprint(fileId, objectId);
        jdbc.update("""
                INSERT INTO public.material
                (id, name, current_maintainer_id, restrict_new_binding, created_by, created_at, row_version,
                 source_revision)
                VALUES (?, ?, ?, false, ?, ?, 0, 0)
                """, materialId, name, TEACHER_ID, TEACHER_ID, now);
        if ("EDITING".equals(versionStatus)) {
            jdbc.update("""
                    INSERT INTO public.material_version
                    (id, material_id, version_no, version_status, version_note, created_by, created_at, row_version)
                    VALUES (?, ?, 1, ?, '', ?, ?, 0)
                    """, versionId, materialId, versionStatus, TEACHER_ID, now);
        } else {
            jdbc.update("""
                    INSERT INTO public.material_version
                    (id, material_id, version_no, version_status, version_note, file_set_fingerprint,
                     index_input_digest, created_by, created_at, row_version)
                    VALUES (?, ?, 1, ?, '', ?, ?, ?, ?, 0)
                    """, versionId, materialId, versionStatus, fingerprint, contentHash, TEACHER_ID, now);
        }
        jdbc.update("""
                INSERT INTO public.material_file
                (id, version_id, upload_id, object_id, file_name, media_type, size_bytes, checksum, upload_status,
                 extraction_status, created_at)
                VALUES (?, ?, ?, ?, 'sample.pdf', 'application/pdf', 12, 'checksum', 'CONFIRMED', 'READY', ?)
                """, fileId, versionId, UUID.randomUUID(), objectId, now);
        jdbc.update("""
                INSERT INTO public.material_extraction
                (id, material_version_id, material_id, source_file_set_fingerprint, attempt, extraction_status,
                 content_hash, created_at)
                VALUES (?, ?, ?, ?, 0, 'READY', ?, ?)
                """, UUID.randomUUID(), versionId, materialId, fingerprint, contentHash, now);
    }

    private static PublicationPort.Candidate courseCandidate(JdbcTemplate jdbc, UUID courseId, UUID contentId) {
        Map<String, Object> row = jdbc.queryForMap("""
                SELECT publication_epoch, input_digest FROM public.course_publication WHERE content_id = ?
                """, contentId);
        return new PublicationPort.Candidate(PublicationPort.Kind.COURSE, courseId, contentId,
                ((Number) row.get("publication_epoch")).longValue(), (String) row.get("input_digest"));
    }

    private static Object column(JdbcTemplate jdbc, String column, UUID courseId) {
        return jdbc.queryForObject("SELECT " + column + " FROM public.course WHERE id = ?", Object.class, courseId);
    }

    private static String versionStatus(JdbcTemplate jdbc, UUID versionId) {
        return jdbc.queryForObject("SELECT version_status FROM public.material_version WHERE id = ?", String.class,
                versionId);
    }

    private static Object jointReservation(JdbcTemplate jdbc, UUID versionId) {
        return jdbc.queryForObject("SELECT joint_review_request_id FROM public.material_version WHERE id = ?",
                Object.class, versionId);
    }

    private static String publicationStatus(JdbcTemplate jdbc, UUID contentId) {
        return jdbc.queryForObject("SELECT status FROM public.course_publication WHERE content_id = ?", String.class,
                contentId);
    }

    private static String takedownStatus(JdbcTemplate jdbc, UUID requestId) {
        return jdbc.queryForObject("SELECT takedown_status FROM public.material_takedown_request WHERE id = ?",
                String.class, requestId);
    }

    private static int snapshotCount(JdbcTemplate jdbc, UUID courseId, String event) {
        Integer count = jdbc.queryForObject(
                "SELECT count(*) FROM public.course_snapshot WHERE course_id = ? AND event = ?", Integer.class,
                courseId, event);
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

    private static void runScenario(Scenario scenario) throws Exception {
        var admin = Admin.load(Path.of(System.getProperty("it.dbInitEnvFile")));
        String suffix = UUID.randomUUID().toString().replace("-", "");
        String database = "joint_conc_" + suffix;
        var adminJdbc = new JdbcTemplate(admin.source(admin.database()));
        try {
            adminJdbc.execute("CREATE DATABASE " + database);
            var appSource = admin.source(database);
            var owner = new JdbcTemplate(appSource);
            new JdbcTemplate(admin.source(database)).execute("CREATE EXTENSION IF NOT EXISTS vector");
            Flyway.configure().dataSource(appSource).defaultSchema("public").load().migrate();
            owner.update("""
                    INSERT INTO public.async_runtime_state (singleton, gate_state, recovery_epoch, topology_version)
                    VALUES (true, 'OPEN', ?, 'joint-it')
                    """, UUID.randomUUID());
            var monitor = new JdbcTemplate(admin.source(database));
            try (var context = context(appSource)) {
                scenario.run(context, new JdbcTemplate(appSource), monitor);
            }
        } finally {
            adminJdbc.execute("DROP DATABASE IF EXISTS " + database + " WITH (FORCE)");
        }
    }

    private static AnnotationConfigApplicationContext context(PGSimpleDataSource source) {
        var context = new AnnotationConfigApplicationContext();
        context.getEnvironment().getPropertySources().addFirst(new MapPropertySource("joint-it", Map.of(
                "spring.flyway.enabled", "false",
                "spring.jpa.hibernate.ddl-auto", "none",
                "spring.jpa.open-in-view", "false")));
        context.registerBean(PGSimpleDataSource.class, () -> source);
        context.register(JpaConfiguration.class, CourseRepository.class, CourseAuthoringService.class,
                CourseReviewService.class, CoursePublicationService.class, CourseMaintenanceWorkflow.class,
                CourseIndexOutbox.class, PausingMaterialPorts.class, PausingCoursePorts.class,
                MaterialRepository.class, MaterialVersionRepository.class, MaterialFileRepository.class,
                MaterialExtractionRepository.class, MaterialExtractionBlockRepository.class,
                MaterialObjectRepository.class, MaterialReviewRepository.class, MaterialChangeLogRepository.class,
                MaterialTakedownRepository.class, MaterialJointReviews.class, MaterialTakedowns.class,
                JpaRuntimeStateStore.class, PostgresOutboxNotification.class, JpaOutboxStore.class);
        context.registerBean(NotificationRegistration.class, () -> mock(NotificationRegistration.class));
        context.registerBean(ActiveAdministratorReader.class, () -> mock(ActiveAdministratorReader.class));
        context.registerBean(PublicationPort.class, FixedPublicationPort::new);
        context.registerBean(MaterialExtractions.class, () -> mock(MaterialExtractions.class));
        context.registerBean(MaterialVersions.class, () -> mock(MaterialVersions.class));
        context.registerBean(MaterialTasks.class, () -> mock(MaterialTasks.class));
        context.registerBean(MaterialAccounts.class, () -> mock(MaterialAccounts.class));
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
        context.refresh();
        return context;
    }

    @FunctionalInterface
    private interface Scenario {
        void run(AnnotationConfigApplicationContext context, JdbcTemplate jdbc, JdbcTemplate monitor) throws Exception;
    }

    private record JointRace(UUID courseId, UUID newContentId, UUID takedownRequestId, String fingerprint) { }

    private static final class FixedPublicationPort implements PublicationPort {
        @Override
        public void register(Intent intent) {
        }

        @Override
        public ExecutionKey requestRetry(Candidate candidate, String idempotencyKey) {
            return new ExecutionKey(candidate, 2L);
        }

        @Override
        public Optional<Receipt> lockCurrentReceipt(ExecutionKey expected) {
            return Optional.of(receipt(expected.candidate(), expected.attempt()));
        }

        @Override
        public Optional<Receipt> lockLatestReceipt(Candidate candidate) {
            return Optional.of(receipt(candidate, 1L));
        }

        @Override
        public void visibilityChanged() {
        }

        @Override
        public void retire(RetiredScope retiredScope) {
        }

        private static Receipt receipt(Candidate candidate, long attempt) {
            return new Receipt(new ExecutionKey(candidate, attempt), Outcome.VERIFIED,
                    new Verification("generation-1", 1024, "scope-" + candidate.candidateId(), 1, 1, "digest"),
                    null);
        }
    }

    static class PausingMaterialPorts extends MaterialPortsImpl {
        private volatile boolean pausing;
        private volatile CountDownLatch paused = new CountDownLatch(0);
        private volatile CountDownLatch release = new CountDownLatch(0);

        public PausingMaterialPorts(MaterialRepository materials, MaterialVersionRepository versions,
                MaterialFileRepository files, MaterialExtractionRepository extractions,
                MaterialExtractionBlockRepository blocks, MaterialJointReviews jointReviews) {
            super(materials, versions, files, extractions, blocks, jointReviews);
        }

        void pauseAfterActivation() {
            paused = new CountDownLatch(1);
            release = new CountDownLatch(1);
            pausing = true;
        }

        boolean awaitPaused(long timeout, TimeUnit unit) throws InterruptedException {
            return paused.await(timeout, unit);
        }

        void release() {
            release.countDown();
        }

        @Override
        public String activateJointMaterials(UUID reviewRequestId, List<JointMaterialRef> refs, Instant now) {
            String failure = super.activateJointMaterials(reviewRequestId, refs, now);
            if (pausing && failure == null) {
                paused.countDown();
                try {
                    if (!release.await(15, TimeUnit.SECONDS)) {
                        throw new IllegalStateException("Timed out waiting to release the joint activation.");
                    }
                } catch (InterruptedException interrupted) {
                    Thread.currentThread().interrupt();
                    throw new IllegalStateException("Interrupted while holding the joint activation.", interrupted);
                }
                pausing = false;
            }
            return failure;
        }
    }

    static class PausingCoursePorts extends CoursePortsAdapter {
        private volatile boolean pausing;
        private volatile CountDownLatch paused = new CountDownLatch(0);
        private volatile CountDownLatch release = new CountDownLatch(0);

        public PausingCoursePorts(CourseRepository repo, CourseAccountNames accountNames, MaterialPorts materials,
                PublicationPort publications, CourseIndexOutbox indexOutbox) {
            super(repo, accountNames, materials, publications, indexOutbox);
        }

        void pauseBeforeCourse() {
            paused = new CountDownLatch(1);
            release = new CountDownLatch(1);
            pausing = true;
        }

        boolean awaitPaused(long timeout, TimeUnit unit) throws InterruptedException {
            return paused.await(timeout, unit);
        }

        void release() {
            release.countDown();
        }

        @Transactional
        @Override
        public TakedownImpact recheckAndApplyTakedown(UUID materialId, UUID materialVersionId,
                String expectedFingerprint) {
            if (pausing) {
                paused.countDown();
                try {
                    if (!release.await(15, TimeUnit.SECONDS)) {
                        throw new IllegalStateException("Timed out waiting to release the takedown.");
                    }
                } catch (InterruptedException interrupted) {
                    Thread.currentThread().interrupt();
                    throw new IllegalStateException("Interrupted while holding the takedown.", interrupted);
                }
                pausing = false;
            }
            return super.recheckAndApplyTakedown(materialId, materialVersionId, expectedFingerprint);
        }
    }

    @Configuration(proxyBeanMethods = false)
    @EnableAutoConfiguration
    @EntityScan(basePackages = {"io.github.iy88.project2.course", "io.github.iy88.project2.material",
            "io.github.iy88.project2.postgresql"})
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
