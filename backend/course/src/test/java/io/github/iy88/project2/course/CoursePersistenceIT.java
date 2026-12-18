package io.github.iy88.project2.course;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.Mockito.mock;

import io.github.iy88.project2.contracts.course.CoursePorts;
import io.github.iy88.project2.contracts.course.FeedbackPorts;
import io.github.iy88.project2.contracts.course.LearningPorts;
import io.github.iy88.project2.contracts.course.MaterialPorts;
import io.github.iy88.project2.contracts.course.PublicCourseTagPort;
import io.github.iy88.project2.contracts.course.PublicationPort;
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
import java.util.ArrayList;
import java.util.Collection;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.Optional;
import java.util.Properties;
import java.util.concurrent.Callable;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.TimeUnit;
import org.flywaydb.core.Flyway;
import org.flywaydb.core.api.MigrationVersion;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.condition.EnabledIfSystemProperty;
import org.postgresql.ds.PGSimpleDataSource;
import org.springframework.boot.autoconfigure.EnableAutoConfiguration;
import org.springframework.boot.persistence.autoconfigure.EntityScan;
import org.springframework.context.annotation.AnnotationConfigApplicationContext;
import org.springframework.context.annotation.Configuration;
import org.springframework.core.env.MapPropertySource;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.orm.jpa.JpaTransactionManager;
import org.springframework.transaction.PlatformTransactionManager;

@EnabledIfSystemProperty(named = "it.dbInitEnvFile", matches = ".+")
class CoursePersistenceIT {
    private static final UUID MATERIAL_ID = UUID.fromString("00000000-0000-4000-8000-0000000000a1");
    private static final UUID LOGICAL_FILE_ID = UUID.fromString("00000000-0000-4000-8000-0000000000b2");

    @Test
    void migratesAndRunsAuthoringReviewActivationAndRead() throws Exception {
        var admin = AdminSettings.load(Path.of(System.getProperty("it.dbInitEnvFile")));
        assertThat(admin.database()).isEqualTo("postgres");
        String suffix = UUID.randomUUID().toString().replace("-", "");
        String database = "sk_i02_" + suffix;
        String ownerRole = "sk_i02_owner_" + suffix;
        String appRole = "sk_i02_app_" + suffix;
        String ownerPassword = UUID.randomUUID().toString();
        String appPassword = UUID.randomUUID().toString();
        var adminJdbc = new JdbcTemplate(admin.source(admin.database()));
        try {
            createDatabase(adminJdbc, database, ownerRole, ownerPassword, appRole, appPassword);
            var ownerSource = admin.source(database, ownerRole, ownerPassword);
            var owner = new JdbcTemplate(ownerSource);
            new JdbcTemplate(admin.source(database)).execute("CREATE EXTENSION IF NOT EXISTS vector");
            var flyway = Flyway.configure().dataSource(ownerSource).defaultSchema("public").load();
            assertThat(flyway.migrate().migrationsExecuted).isPositive();
            assertThat(flyway.migrate().migrationsExecuted).isZero();
            assertThat(owner.queryForObject("""
                    SELECT count(*) FROM public.flyway_schema_history
                    WHERE version = '8' AND success
                    """, Integer.class)).isEqualTo(1);
            seedRuntimeState(owner);
            grantApplicationAccess(owner, appRole);
            var appSource = admin.source(database, appRole, appPassword);
            try (var context = context(appSource)) {
                assertThat(context.getBean(PlatformTransactionManager.class))
                        .isInstanceOf(JpaTransactionManager.class);
                runFlow(context, new JdbcTemplate(appSource), appSource);
            }
        } finally {
            dropDatabase(adminJdbc, database, ownerRole, appRole);
        }
    }

    @Test
    void migratesExistingReviewRequestsWithFrozenPreviousPublishedSnapshots() throws Exception {
        var admin = AdminSettings.load(Path.of(System.getProperty("it.dbInitEnvFile")));
        assertThat(admin.database()).isEqualTo("postgres");
        String suffix = UUID.randomUUID().toString().replace("-", "");
        String database = "sk_i02_migration_" + suffix;
        String ownerRole = "sk_i02_migration_owner_" + suffix;
        String appRole = "sk_i02_migration_app_" + suffix;
        String ownerPassword = UUID.randomUUID().toString();
        String appPassword = UUID.randomUUID().toString();
        var adminJdbc = new JdbcTemplate(admin.source(admin.database()));
        try {
            createDatabase(adminJdbc, database, ownerRole, ownerPassword, appRole, appPassword);
            var ownerSource = admin.source(database, ownerRole, ownerPassword);
            var owner = new JdbcTemplate(ownerSource);
            new JdbcTemplate(admin.source(database)).execute("CREATE EXTENSION IF NOT EXISTS vector");
            Flyway.configure().dataSource(ownerSource).defaultSchema("public")
                    .target(MigrationVersion.fromVersion("48")).load().migrate();

            UUID courseId = UUID.randomUUID();
            UUID applicantId = UUID.randomUUID();
            UUID reviewerId = UUID.randomUUID();
            UUID contentOne = UUID.randomUUID();
            UUID contentTwo = UUID.randomUUID();
            UUID contentThree = UUID.randomUUID();
            UUID contentFour = UUID.randomUUID();
            UUID firstRequest = UUID.randomUUID();
            UUID updateRequest = UUID.randomUUID();
            UUID laterRequest = UUID.randomUUID();
            UUID offlineRequest = UUID.randomUUID();
            UUID republishRequest = UUID.randomUUID();
            UUID firstSnapshot = UUID.randomUUID();
            UUID updateSnapshot = UUID.randomUUID();
            UUID laterSnapshot = UUID.randomUUID();
            UUID offlineSnapshot = UUID.randomUUID();
            Instant base = Instant.parse("2026-01-01T00:00:00Z");
            owner.update("""
                    INSERT INTO public.course (id, name, created_by, first_published_at, publication_status)
                    VALUES (?, '迁移课程', ?, ?, 'PUBLISHED')
                    """, courseId, applicantId, Timestamp.from(base.plusSeconds(120)));
            for (UUID contentId : List.of(contentOne, contentTwo, contentThree, contentFour)) {
                owner.update("""
                        INSERT INTO public.course_content (id, course_id, kind, revision, name)
                        VALUES (?, ?, 'PUBLISHED', 1, '迁移课程')
                        """, contentId, courseId);
            }
            insertReviewRequest(owner, firstRequest, courseId, "FIRST_PUBLISH", applicantId, reviewerId,
                    base.plusSeconds(10), base.plusSeconds(20), contentOne);
            insertSnapshot(owner, firstSnapshot, courseId, "FIRST_PUBLISH", contentOne, true, firstRequest,
                    reviewerId, base.plusSeconds(20));
            insertReviewRequest(owner, updateRequest, courseId, "UPDATE_PUBLISH", applicantId, reviewerId,
                    base.plusSeconds(30), base.plusSeconds(40), contentTwo);
            insertSnapshot(owner, updateSnapshot, courseId, "UPDATE_PUBLISH", contentTwo, true, updateRequest,
                    reviewerId, base.plusSeconds(40));
            insertReviewRequest(owner, laterRequest, courseId, "UPDATE_PUBLISH", applicantId, reviewerId,
                    base.plusSeconds(50), base.plusSeconds(60), contentThree);
            insertSnapshot(owner, laterSnapshot, courseId, "UPDATE_PUBLISH", contentThree, true, laterRequest,
                    reviewerId, base.plusSeconds(60));
            insertReviewRequest(owner, offlineRequest, courseId, "OFFLINE", applicantId, reviewerId,
                    base.plusSeconds(70), base.plusSeconds(80), null);
            insertSnapshot(owner, offlineSnapshot, courseId, "OFFLINE", contentThree, false, offlineRequest,
                    reviewerId, base.plusSeconds(80));
            insertReviewRequest(owner, republishRequest, courseId, "REPUBLISH", applicantId, reviewerId,
                    base.plusSeconds(90), base.plusSeconds(100), contentFour);

            Flyway.configure().dataSource(ownerSource).defaultSchema("public").load().migrate();

            assertThat(previousSnapshot(owner, firstRequest)).isNull();
            assertThat(previousSnapshot(owner, updateRequest)).isEqualTo(firstSnapshot);
            assertThat(previousSnapshot(owner, laterRequest)).isEqualTo(updateSnapshot);
            assertThat(previousSnapshot(owner, offlineRequest)).isEqualTo(laterSnapshot);
            assertThat(previousSnapshot(owner, republishRequest)).isEqualTo(laterSnapshot);
        } finally {
            dropDatabase(adminJdbc, database, ownerRole, appRole);
        }
    }

    static AnnotationConfigApplicationContext context(PGSimpleDataSource source) {
        var context = new AnnotationConfigApplicationContext();
        context.getEnvironment().getPropertySources().addFirst(new MapPropertySource("course-it", Map.of(
                "spring.flyway.enabled", "false",
                "spring.jpa.hibernate.ddl-auto", "none",
                "spring.jpa.open-in-view", "false")));
        context.registerBean(PGSimpleDataSource.class, () -> source);
        context.register(JpaIntegrationConfiguration.class, CourseRepository.class, CourseAuthoringService.class,
                CourseReviewService.class, CourseReadService.class, CoursePublicationService.class,
                CourseMaintenanceService.class, CourseMaintenanceWorkflow.class, CoursePortsAdapter.class,
                JpaRuntimeStateStore.class, PostgresOutboxNotification.class, JpaOutboxStore.class,
                CourseIndexOutbox.class);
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
        context.registerBean(MaterialPorts.class, () -> new MaterialPorts() {
            @Override
            public LogicalFile resolveForDraft(CoursePorts.Subject editor, DraftContext draft, UUID logicalFileId) {
                return new LogicalFile(MATERIAL_ID, logicalFileId, "file.pdf", "application/pdf");
            }

            @Override
            public List<DraftMaterial> inspectDraftMaterials(UUID actorId, boolean admin, List<UUID> materialIds) {
                if (!materialIds.contains(MATERIAL_ID)) {
                    return List.of();
                }
                UUID versionId = UUID.fromString("00000000-0000-4000-8000-0000000000d1");
                UUID fileId = UUID.fromString("00000000-0000-4000-8000-0000000000d2");
                return List.of(new DraftMaterial(MATERIAL_ID, "示例资料", LOGICAL_FILE_ID, "file.pdf",
                        "application/pdf", versionId, 1, versionId, 1, "AVAILABLE", fileId, "CONFIRMED", "READY",
                        true, true));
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
        context.registerBean(MaterialPorts.CourseActivation.class, () -> targets -> Optional.of(List.of()));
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

    private record FlowUsers(UUID teacherId, UUID adminId, CourseSupport.Actor teacher,
            CourseSupport.Actor admin) { }

    private record DraftFlow(UUID courseId, UUID sectionId, String body) { }

    private record SubmittedReview(UUID requestId, UUID candidateId) { }

    private static void runFlow(AnnotationConfigApplicationContext context, JdbcTemplate jdbc,
            PGSimpleDataSource appSource) throws Exception {
        var authoring = context.getBean(CourseAuthoringService.class);
        var reviews = context.getBean(CourseReviewService.class);
        var reads = context.getBean(CourseReadService.class);
        var publication = context.getBean(CoursePublicationService.class);
        var ports = context.getBean(CoursePortsAdapter.class);
        UUID teacherId = UUID.randomUUID();
        UUID adminId = UUID.randomUUID();
        var users = new FlowUsers(teacherId, adminId,
                new CourseSupport.Actor(teacherId, "TEACHER", false),
                new CourseSupport.Actor(adminId, "ADMIN", true));
        DraftFlow draft = authorDraft(authoring, users.teacher());
        UUID draftContentId = jdbc.queryForObject("""
                SELECT id FROM public.course_content WHERE course_id = ? AND kind = 'DRAFT'
                """, UUID.class, draft.courseId());
        jdbc.update("""
                UPDATE public.course_content SET cover_object_key = ?, cover_media_type = 'image/jpeg'
                WHERE id = ?
                """, "test/course-cover/persisted.jpg", draftContentId);
        SubmittedReview published = submitAndApprove(reviews, reads, jdbc, users, draft);
        verifyPublishedReads(publication, reads, ports, reviews, jdbc, users, draft, published.candidateId());
        verifyReviewHistoryBaseline(authoring, reviews, publication, jdbc, users, published);
        verifyConcurrencyAndOffline(authoring, reviews, reads, ports, jdbc, appSource, users, draft);
        verifyFrozenCandidate(authoring, reviews, jdbc, users);
    }

    private static void verifyReviewHistoryBaseline(CourseAuthoringService authoring, CourseReviewService reviews,
            CoursePublicationService publication, JdbcTemplate jdbc, FlowUsers users, SubmittedReview published) {
        UUID courseId = jdbc.queryForObject("SELECT course_id FROM public.course_review_request WHERE id = ?",
                UUID.class, published.requestId());
        UUID firstSnapshotId = jdbc.queryForObject("""
                SELECT id FROM public.course_snapshot
                WHERE course_id = ? AND event = 'FIRST_PUBLISH'
                ORDER BY taken_at DESC, id DESC LIMIT 1
                """, UUID.class, courseId);
        assertThat(reviews.detail(published.requestId()).previous()).isNull();

        long revision = authoring.getDraft(users.teacher(), courseId).draftRevision();
        var changed = authoring.saveMetadata(users.teacher(), courseId,
                new CourseAuthoringService.MetadataRequest("示例课程更新", "更新后的课程介绍", revision));
        var updateSubmitted = reviews.submit(users.teacher(), courseId,
                new CourseReviewService.Submission("UPDATE_PUBLISH", changed.draftRevision(), "更新审核"));
        assertThat(jdbc.queryForObject("""
                SELECT previous_snapshot_id FROM public.course_review_request WHERE id = ?
                """, UUID.class, updateSubmitted.requestId())).isEqualTo(firstSnapshotId);

        var updateApproved = reviews.decide(users.admin(), updateSubmitted.requestId(),
                new CourseReviewService.Decision("APPROVE", null, null, false, null));
        UUID updateCandidateId = updateApproved.publishedContentId();
        long epoch = jdbc.queryForObject("SELECT publication_epoch FROM public.course WHERE id = ?", Long.class,
                courseId);
        var execution = new PublicationPort.ExecutionKey(new PublicationPort.Candidate(PublicationPort.Kind.COURSE,
                courseId, updateCandidateId, epoch, publicationDigest(jdbc, updateCandidateId)), 1L);
        var activated = publication.activateVerified(execution);
        assertThat(activated.event()).isEqualTo("UPDATE_PUBLISH");

        assertThat(reviews.detail(published.requestId()).previous()).isNull();
        var updateDetail = reviews.detail(updateSubmitted.requestId());
        assertThat(updateDetail.previous()).isNotNull();
        assertThat(updateDetail.previous().snapshotId())
                .isEqualTo(firstSnapshotId)
                .isNotEqualTo(activated.snapshotId());
        assertThat(updateDetail.previous().event()).isEqualTo("FIRST_PUBLISH");
        assertThat(updateDetail.previous().content().name()).isEqualTo("示例课程二");
    }

    private static void verifyFrozenCandidate(CourseAuthoringService authoring, CourseReviewService reviews,
            JdbcTemplate jdbc, FlowUsers users) {
        UUID courseId = authoring.create(users.teacher(),
                new CourseAuthoringService.CreateRequest("冻结候选", "简介")).courseId();
        authoring.saveStructure(users.teacher(), courseId,
                new CourseAuthoringService.StructureRequest(0, List.of(new CourseAuthoringService.ChapterInput(
                        null, 0, "第一章",
                        List.of(new CourseAuthoringService.SectionInput(null, 0, "第一节"))))));
        var submitted = reviews.submit(users.teacher(), courseId,
                new CourseReviewService.Submission("FIRST_PUBLISH", 1, "待审"));
        var frozen = reviews.detail(submitted.requestId()).candidate();
        assertThat(frozen).isNotNull();
        authoring.saveMetadata(users.teacher(), courseId,
                new CourseAuthoringService.MetadataRequest("草稿已修改", "新简介", 1));
        assertThat(reviews.detail(submitted.requestId()).candidate().content()).isEqualTo(frozen.content());
        reviews.withdraw(users.teacher(), submitted.requestId());
        assertThat(reviews.detail(submitted.requestId()).candidate().content()).isEqualTo(frozen.content());

        var rejectedRequest = reviews.submit(users.teacher(), courseId,
                new CourseReviewService.Submission("FIRST_PUBLISH", 2, "待审"));
        var rejectedCandidate = reviews.detail(rejectedRequest.requestId()).candidate();
        reviews.decide(users.admin(), rejectedRequest.requestId(),
                new CourseReviewService.Decision("REJECT", null, "请修改", false, null));
        assertThat(reviews.detail(rejectedRequest.requestId()).candidate().content())
                .isEqualTo(rejectedCandidate.content());

        var approvedRequest = reviews.submit(users.teacher(), courseId,
                new CourseReviewService.Submission("FIRST_PUBLISH", 2, "通过"));
        UUID frozenCandidateId = jdbc.queryForObject(
                "SELECT candidate_content_id FROM public.course_review_request WHERE id = ?", UUID.class,
                approvedRequest.requestId());
        var approved = reviews.decide(users.admin(), approvedRequest.requestId(),
                new CourseReviewService.Decision("APPROVE", null, null, false, null));
        assertThat(approved.publishedContentId()).isEqualTo(frozenCandidateId);
        assertThat(reviews.detail(approvedRequest.requestId()).candidate().content().name())
                .isEqualTo("草稿已修改");
    }

    private static DraftFlow authorDraft(CourseAuthoringService authoring, CourseSupport.Actor teacher) {
        var created = authoring.create(teacher, new CourseAuthoringService.CreateRequest("示例课程", "课程介绍"));
        UUID courseId = created.courseId();
        assertThat(authoring.listMine(teacher, null, 1, 20).total()).isEqualTo(1);
        assertThat(authoring.saveMetadata(teacher, courseId,
                new CourseAuthoringService.MetadataRequest("示例课程二", "修订介绍", 0)).draftRevision())
                .isEqualTo(1);
        var structure = authoring.saveStructure(teacher, courseId, new CourseAuthoringService.StructureRequest(1,
                List.of(new CourseAuthoringService.ChapterInput(null, 0, "第一章",
                        List.of(new CourseAuthoringService.SectionInput(null, 0, "第一节"))))));
        UUID chapterOne = structure.chapters().getFirst().chapterId();
        UUID sectionId = structure.chapters().getFirst().sections().getFirst().sectionId();
        assertThat(structure.draftRevision()).isEqualTo(2);
        var second = authoring.saveStructure(teacher, courseId, new CourseAuthoringService.StructureRequest(2,
                List.of(new CourseAuthoringService.ChapterInput(chapterOne, 0, "第一章",
                        List.of(new CourseAuthoringService.SectionInput(sectionId, 0, "第一节"))),
                        new CourseAuthoringService.ChapterInput(null, 1, "第二章", List.of()))));
        assertThat(second.draftRevision()).isEqualTo(3);
        UUID chapterTwo = second.chapters().get(1).chapterId();
        assertThat(authoring.saveBindings(teacher, courseId, new CourseAuthoringService.BindingsRequest(3,
                List.of(new CourseAuthoringService.BindingInput("SECTION", sectionId, MATERIAL_ID))))
                .draftRevision()).isEqualTo(4);
        UUID referenceId = UUID.randomUUID();
        String body = "正文 ::material{ref=\"" + referenceId + "\"}";
        var savedBody = authoring.saveSectionBody(teacher, courseId, sectionId,
                new CourseAuthoringService.BodyRequest(4, body,
                        List.of(new CourseAuthoringService.ReferenceInput(referenceId, LOGICAL_FILE_ID, "PDF"))));
        assertThat(savedBody.draftRevision()).isEqualTo(5);
        var moved = authoring.saveStructure(teacher, courseId, new CourseAuthoringService.StructureRequest(5,
                List.of(new CourseAuthoringService.ChapterInput(chapterTwo, 0, "第二章",
                        List.of(new CourseAuthoringService.SectionInput(sectionId, 0, "第一节"))),
                        new CourseAuthoringService.ChapterInput(chapterOne, 1, "第一章", List.of()))));
        assertThat(moved.draftRevision()).isEqualTo(6);
        assertThat(moved.chapters().get(0).sections().get(0).sectionId()).isEqualTo(sectionId);
        assertThat(authoring.getDraftSectionBody(teacher, courseId, sectionId).bodyMarkdown()).isEqualTo(body);
        assertThat(authoring.getDraft(teacher, courseId).chapters().stream()
                .flatMap(chapter -> chapter.sections().stream())
                .filter(section -> section.sectionId().equals(sectionId)).findFirst().orElseThrow().bindingCount())
                .isEqualTo(1);

        UUID clientCategory = UUID.randomUUID();
        UUID clientTag = UUID.randomUUID();
        var taxonomy = authoring.saveTaxonomy(teacher, courseId, new CourseAuthoringService.TaxonomyRequest(6,
                new CourseAuthoringService.TargetInput(null, clientCategory),
                List.of(new CourseAuthoringService.TargetInput(null, clientTag)),
                new CourseAuthoringService.CreateDirectoryInput(clientCategory, "新分类"),
                List.of(new CourseAuthoringService.CreateDirectoryInput(clientTag, "新标签")),
                null, List.of()));
        assertThat(taxonomy.draftRevision()).isEqualTo(7);
        assertThat(taxonomy.category().status()).isEqualTo("PROPOSED");
        assertThat(taxonomy.tags()).singleElement()
                .satisfies(tag -> assertThat(tag.status()).isEqualTo("PROPOSED"));
        return new DraftFlow(courseId, sectionId, body);
    }

    private static SubmittedReview submitAndApprove(CourseReviewService reviews, CourseReadService reads,
            JdbcTemplate jdbc,
            FlowUsers users, DraftFlow draft) {
        UUID courseId = draft.courseId();
        var submitted = reviews.submit(users.teacher(), courseId,
                new CourseReviewService.Submission("FIRST_PUBLISH", 7, "请审核"));
        assertThat(submitted.status()).isEqualTo("OPEN");
        assertThatThrownBy(() -> reviews.submit(users.teacher(), courseId,
                new CourseReviewService.Submission("FIRST_PUBLISH", 7, "重复")))
                .isInstanceOfSatisfying(CourseFailure.class,
                        failure -> assertThat(failure.code()).isEqualTo("REVIEW_REQUEST_EXISTS"));
        var queue = reviews.queue("FIRST_PUBLISH", "OPEN", 1, 20);
        assertThat(queue.total()).isEqualTo(1);
        var decided = reviews.decide(users.admin(), submitted.requestId(),
                new CourseReviewService.Decision("APPROVE", null, null, false, null));
        assertThat(decided.status()).isEqualTo("APPROVED");
        UUID candidateId = decided.publishedContentId();
        assertThat(candidateId).isNotNull();
        assertThat(jdbc.queryForObject("SELECT publication_status FROM public.course WHERE id = ?", String.class,
                courseId)).isEqualTo("PENDING_PUBLICATION");
        assertThatThrownBy(() -> reads.getCourse(courseId, 1, 20))
                .isInstanceOfSatisfying(CourseFailure.class, failure -> assertThat(failure.status()).isEqualTo(404));
        var detail = reviews.detail(submitted.requestId());
        assertThat(detail.candidate()).isNotNull();
        assertThat(detail.candidate().content().sections()).singleElement()
                .satisfies(section -> assertThat(section.bodyMarkdown()).isEqualTo(draft.body()));
        assertThat(detail.candidate().content().cover())
                .isEqualTo(CourseCoverUrls.authorizedUrl(courseId, candidateId, "test/course-cover/persisted.jpg"));
        return new SubmittedReview(submitted.requestId(), candidateId);
    }

    private static void verifyPublishedReads(CoursePublicationService publication, CourseReadService reads,
            CoursePortsAdapter ports, CourseReviewService reviews, JdbcTemplate jdbc, FlowUsers users,
            DraftFlow draft, UUID candidateId) {
        UUID courseId = draft.courseId();
        UUID sectionId = draft.sectionId();
        String body = draft.body();
        long epoch = jdbc.queryForObject("SELECT publication_epoch FROM public.course WHERE id = ?", Long.class,
                courseId);
        var execution = new PublicationPort.ExecutionKey(new PublicationPort.Candidate(PublicationPort.Kind.COURSE,
                courseId, candidateId, epoch, publicationDigest(jdbc, candidateId)), 1L);
        assertThat(ports.frozenForIndex(execution).inputDigest()).isEqualTo(execution.candidate().inputDigest());
        var activated = publication.activateVerified(execution);
        assertThat(activated.event()).isEqualTo("FIRST_PUBLISH");
        assertThat(activated.publicationEpoch()).isEqualTo(epoch + 1);
        assertThat(jdbc.queryForObject("SELECT publication_status FROM public.course WHERE id = ?", String.class,
                courseId)).isEqualTo("PUBLISHED");
        assertThat(jdbc.queryForObject("SELECT count(*) FROM public.course_category WHERE status = 'ACTIVE'",
                Integer.class)).isEqualTo(1);
        assertThat(jdbc.queryForObject("SELECT count(*) FROM public.course_tag WHERE status = 'ACTIVE'",
                Integer.class)).isEqualTo(1);

        var course = reads.getCourse(courseId, 1, 20);
        assertThat(course.contentId()).isEqualTo(candidateId);
        assertThat(course.name()).isEqualTo("示例课程二");
        assertThat(course.chapters()).hasSize(2);
        assertThat(course.materials()).singleElement().satisfies(material -> {
            assertThat(material.materialId()).isEqualTo(MATERIAL_ID);
            assertThat(material.materialName()).isEqualTo("示例资料");
        });
        assertThat(reads.getToc(courseId).contentId()).isEqualTo(candidateId);
        var section = reads.getSection(courseId, sectionId, null, null, false);
        assertThat(section).isInstanceOfSatisfying(CourseViews.SectionBody.class, value -> {
            assertThat(value.bodyMarkdown()).isEqualTo(body);
            assertThat(value.references()).hasSize(1);
            assertThat(value.prefetchBytes()).isGreaterThan(0);
        });
        long bytes = ((CourseViews.SectionBody) section).prefetchBytes();
        assertThat(reads.getSection(courseId, sectionId, null, (int) bytes - 1, false))
                .isInstanceOf(CourseViews.PrefetchTooLarge.class);
        assertThat(reads.getSection(courseId, sectionId, candidateId, null, true)).isNull();
        assertThatThrownBy(() -> reads.getSection(courseId, sectionId, UUID.randomUUID(), null, true))
                .isInstanceOfSatisfying(CourseFailure.class,
                        failure -> assertThat(failure.code()).isEqualTo("COURSE_CONTENT_CHANGED"));
        assertThat(reviews.snapshots(users.teacher(), courseId, 1, 20).total()).isEqualTo(1);
        var snapshot = reviews.snapshots(users.teacher(), courseId, 1, 20).items().getFirst();
        var snapshotDetails = reviews.snapshotDetails(users.teacher(), courseId, snapshot.snapshotId());
        assertThat(snapshotDetails.event()).isEqualTo("FIRST_PUBLISH");
        assertThat(snapshotDetails.content().cover())
                .isEqualTo(CourseCoverUrls.authorizedUrl(courseId, candidateId, "test/course-cover/persisted.jpg"));
        assertThat(ports.browse(new CoursePorts.BrowseFilter(null, null, null, 10)).items()).singleElement()
                .satisfies(item -> assertThat(item.cover())
                        .isEqualTo(CourseCoverUrls.publicUrl(courseId, "test/course-cover/persisted.jpg")));
        assertThat(ports.list(new PublicCourseTagPort.Filter(null, null, 10)).items()).hasSize(1);
        var projection = ports.activeProjection(List.of(courseId), List.of());
        assertThat(projection.courses()).hasSize(1);
        assertThat(projection.sectionBindings()).hasSize(1);
        assertThat(ports.readCurrentTitles(users.teacherId(), List.of(courseId),
                List.of(new io.github.iy88.project2.contracts.course.LearningPorts.SectionKey(courseId, sectionId)))
                .sections().values()).containsExactly("第一节");
        var evidence = ports.resolve(new CoursePorts.Subject(users.adminId()),
                new io.github.iy88.project2.contracts.course.FeedbackPorts.Target(
                        io.github.iy88.project2.contracts.course.FeedbackPorts.TargetType.SECTION, sectionId, courseId,
                        candidateId),
                List.of(new io.github.iy88.project2.contracts.course.FeedbackPorts.RelatedMaterial(MATERIAL_ID, null)));
        assertThat(evidence.label()).isEqualTo("第一节");
        assertThat(evidence.authorizedMaterials()).hasSize(1);
        assertThat(evidence.currentMaintainerIds()).containsExactly(users.teacherId());
    }

    private static void verifyConcurrencyAndOffline(CourseAuthoringService authoring, CourseReviewService reviews,
            CourseReadService reads, CoursePortsAdapter ports, JdbcTemplate jdbc, PGSimpleDataSource appSource,
            FlowUsers users, DraftFlow draft) throws Exception {
        UUID courseId = draft.courseId();
        UUID sectionId = draft.sectionId();
        CourseSupport.Actor teacher = users.teacher();
        CourseSupport.Actor admin = users.admin();
        long revision = jdbc.queryForObject("SELECT draft_revision FROM public.course WHERE id = ?", Long.class,
                courseId);
        var start = new CountDownLatch(1);
        ExecutorService pool = Executors.newFixedThreadPool(2);
        try {
            List<Future<String>> results = new ArrayList<>();
            for (int index = 0; index < 2; index++) {
                results.add(pool.submit((Callable<String>) () -> {
                    start.await(10, TimeUnit.SECONDS);
                    try {
                        authoring.saveMetadata(teacher, courseId,
                                new CourseAuthoringService.MetadataRequest("并发" + Thread.currentThread().getId(),
                                        "并发", revision));
                        return "OK";
                    } catch (CourseFailure failure) {
                        return failure.code();
                    }
                }));
            }
            start.countDown();
            List<String> outcomes = new ArrayList<>();
            for (Future<String> result : results) {
                outcomes.add(result.get(20, TimeUnit.SECONDS));
            }
            assertThat(outcomes).containsExactlyInAnyOrder("OK", "DRAFT_REVISION_CONFLICT");
        } finally {
            pool.shutdownNow();
        }
        assertThat(jdbc.queryForObject("SELECT draft_revision FROM public.course WHERE id = ?", Long.class, courseId))
                .isEqualTo(revision + 1);
        reads.getSection(courseId, sectionId, null, null, false);
        assertThat(ports.takedownImpact(MATERIAL_ID, null).courses()).hasSize(1);
        var offline = reviews.submitOffline(teacher, courseId, new CourseReviewService.OfflineSubmission("维护下线"));
        var offlineApproved = reviews.decide(admin, offline.requestId(),
                new CourseReviewService.Decision("APPROVE", null, null, false, null));
        assertThat(offlineApproved.status()).isEqualTo("APPROVED");
        assertThat(jdbc.queryForObject("SELECT current_published_content_id FROM public.course WHERE id = ?",
                UUID.class, courseId)).isNull();
        assertThatThrownBy(() -> reads.getCourse(courseId, 1, 20))
                .isInstanceOfSatisfying(CourseFailure.class, failure -> assertThat(failure.status()).isEqualTo(404));
        assertThat(appSource.getUrl()).isNotBlank();
    }

    static void createDatabase(JdbcTemplate admin, String database, String ownerRole, String ownerPassword,
            String appRole, String appPassword) {
        admin.execute("CREATE ROLE " + ownerRole + " LOGIN PASSWORD '" + ownerPassword + "'");
        admin.execute("CREATE ROLE " + appRole + " LOGIN PASSWORD '" + appPassword + "'");
        admin.execute("CREATE DATABASE " + database + " OWNER " + ownerRole);
    }

    static void seedRuntimeState(JdbcTemplate owner) {
        owner.update("""
                INSERT INTO public.async_runtime_state (singleton, gate_state, recovery_epoch, topology_version)
                VALUES (true, 'OPEN', ?, 'course-it')
                ON CONFLICT (singleton) DO UPDATE SET gate_state = 'OPEN', recovery_epoch = EXCLUDED.recovery_epoch
                """, UUID.randomUUID());
    }

    private static String publicationDigest(JdbcTemplate jdbc, UUID contentId) {
        return jdbc.queryForObject("SELECT input_digest FROM public.course_publication WHERE content_id = ?",
                String.class, contentId);
    }

    static void grantApplicationAccess(JdbcTemplate owner, String appRole) {
        owner.execute("GRANT USAGE ON SCHEMA public TO " + appRole);
        owner.execute("GRANT SELECT, INSERT, UPDATE, DELETE ON ALL TABLES IN SCHEMA public TO " + appRole);
        owner.execute("REVOKE ALL ON TABLE public.flyway_schema_history FROM " + appRole);
    }

    private static void insertReviewRequest(JdbcTemplate owner, UUID requestId, UUID courseId, String type,
            UUID applicantId, UUID reviewerId, Instant submittedAt, Instant decidedAt, UUID candidateContentId) {
        owner.update("""
                INSERT INTO public.course_review_request (
                    id, course_id, type, status, target_revision, applicant_id, applicant_role,
                    reviewer_id, reviewer_role, submitted_at, decided_at, candidate_content_id
                ) VALUES (?, ?, ?, 'APPROVED', 1, ?, 'TEACHER', ?, 'ADMIN', ?, ?, ?)
                """, requestId, courseId, type, applicantId, reviewerId, Timestamp.from(submittedAt),
                Timestamp.from(decidedAt), candidateContentId);
    }

    private static void insertSnapshot(JdbcTemplate owner, UUID snapshotId, UUID courseId, String event,
            UUID contentId, boolean published, UUID requestId, UUID takenBy, Instant takenAt) {
        owner.update("""
                INSERT INTO public.course_snapshot (
                    id, course_id, event, content_id, published_flag, review_request_id, taken_at, taken_by
                ) VALUES (?, ?, ?, ?, ?, ?, ?, ?)
                """, snapshotId, courseId, event, contentId, published, requestId, Timestamp.from(takenAt), takenBy);
    }

    private static UUID previousSnapshot(JdbcTemplate owner, UUID requestId) {
        return owner.queryForObject("SELECT previous_snapshot_id FROM public.course_review_request WHERE id = ?",
                UUID.class, requestId);
    }

    static void dropDatabase(JdbcTemplate admin, String database, String ownerRole, String appRole) {
        admin.execute("SELECT pg_terminate_backend(pid) FROM pg_stat_activity WHERE datname = '" + database + "'");
        admin.execute("DROP DATABASE IF EXISTS " + database);
        admin.execute("DROP ROLE IF EXISTS " + appRole + ", " + ownerRole);
    }

    @Configuration(proxyBeanMethods = false)
    @EnableAutoConfiguration
    @EntityScan(basePackages = {"io.github.iy88.project2.course", "io.github.iy88.project2.postgresql"})
    static class JpaIntegrationConfiguration {
    }

    record AdminSettings(String url, String username, String password) {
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
