package io.github.iy88.project2.course;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyBoolean;
import static org.mockito.ArgumentMatchers.anyList;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

import io.github.iy88.project2.contracts.course.CoursePorts;
import io.github.iy88.project2.contracts.course.FeedbackPorts;
import io.github.iy88.project2.contracts.course.LearningPorts;
import io.github.iy88.project2.contracts.course.MaterialPorts;
import io.github.iy88.project2.contracts.course.PublicCourseTagPort;
import io.github.iy88.project2.contracts.course.PublicationPort;
import io.github.iy88.project2.contracts.semantic.SemanticAccountPort;
import io.github.iy88.project2.contracts.semantic.SemanticCourseCatalogPort;
import io.github.iy88.project2.contracts.semantic.SemanticEventOutbox;
import io.github.iy88.project2.contracts.semantic.SemanticTopology;
import io.github.iy88.project2.core.async.outbox.OutboxStore;
import io.github.iy88.project2.core.async.runtime.RuntimeStateStore;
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
                    WHERE version = '3' AND success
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

    static AnnotationConfigApplicationContext context(PGSimpleDataSource source) {
        var context = new AnnotationConfigApplicationContext();
        context.getEnvironment().getPropertySources().addFirst(new MapPropertySource("course-it", Map.of(
                "spring.flyway.enabled", "false",
                "spring.jpa.hibernate.ddl-auto", "none",
                "spring.jpa.open-in-view", "false")));
        context.registerBean(PGSimpleDataSource.class, () -> source);
        context.registerBean(SemanticAccountPort.class, () -> accountIds ->
                accountIds.stream().filter(id -> id.version() == 4).collect(java.util.stream.Collectors.toSet()));
        context.register(SemanticCourseCatalog.class);
        context.registerBean(SemanticEventOutbox.class, () -> new SemanticEventOutbox(
                context.getBean(OutboxStore.class), context.getBean(RuntimeStateStore.class)));
        context.register(JpaIntegrationConfiguration.class, CourseRepository.class, CourseAuthoringService.class,
                CourseReviewService.class, CourseReadService.class, CoursePublicationService.class,
                CourseMaintenanceService.class, CourseMaintenanceWorkflow.class, CoursePortsAdapter.class,
                JpaRuntimeStateStore.class, PostgresOutboxNotification.class, JpaOutboxStore.class,
                CourseIndexOutbox.class, PracticeRepository.class, PracticeService.class, MistakeNotebook.class);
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
        context.registerBean(MaterialPorts.class, () -> {
            MaterialPorts materials = mock(MaterialPorts.class);
            when(materials.resolveForDraft(any(), any(), any())).thenAnswer(invocation ->
                    new MaterialPorts.LogicalFile(MATERIAL_ID, invocation.getArgument(2), "file.pdf", "application/pdf"));
            when(materials.inspectDraftMaterials(any(), anyBoolean(), anyList())).thenAnswer(invocation -> {
                List<UUID> materialIds = invocation.getArgument(2);
                if (!materialIds.contains(MATERIAL_ID)) {
                    return List.of();
                }
                UUID versionId = UUID.fromString("00000000-0000-4000-8000-0000000000d1");
                UUID fileId = UUID.fromString("00000000-0000-4000-8000-0000000000d2");
                return List.of(new MaterialPorts.DraftMaterial(MATERIAL_ID, "示例资料", LOGICAL_FILE_ID, "file.pdf",
                        "application/pdf", versionId, 1, versionId, 1, "AVAILABLE", fileId, "CONFIRMED", "READY",
                        true, true));
            });
            when(materials.activeProjection(anyList())).thenAnswer(invocation ->
                    List.of(new MaterialPorts.ActiveMaterial(MATERIAL_ID, UUID.randomUUID(), 1L, 1L, "fp", "示例资料")));
            return materials;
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
        var catalog = context.getBean(SemanticCourseCatalogPort.class);
        assertThat(catalog.scanPendingFirstPublications(null, 1)).containsExactly(draft.courseId());
        assertThat(catalog.scanPendingFirstPublications(draft.courseId(), 1)).isEmpty();
        assertThat(catalog.scanCurrent(null, 1)).isEmpty();
        assertThat(ports.isPublished(draft.sectionId())).isFalse();
        verifyPublishedReads(publication, reads, ports, reviews, jdbc, users, draft, published.candidateId());
        assertThat(catalog.scanPendingFirstPublications(null, 1)).isEmpty();
        verifySemanticCatalog(catalog, draft, published.candidateId());
        assertThat(semanticCourseChangeCount(jdbc, draft.courseId())).isEqualTo(1);
        var publishedRow = authoring.listAll(users.admin(), null, 1, 10).items().getFirst();
        assertThat(publishedRow.publicationState()).isEqualTo("PUBLISHED");
        assertThat(publishedRow.reviewStatus()).isEqualTo("APPROVED");
        verifyReviewHistoryBaseline(authoring, reviews, publication, jdbc, users, published);
        int beforeOffline = semanticCourseChangeCount(jdbc, draft.courseId());
        verifyConcurrencyAndOffline(authoring, reviews, reads, ports, jdbc, appSource, users, draft);
        assertThat(semanticCourseChangeCount(jdbc, draft.courseId())).isEqualTo(beforeOffline + 1);
        assertThat(authoring.listAll(users.admin(), "", 1, 10).items().getFirst().publicationState())
                .isEqualTo("OFFLINE");
        verifyAdminEditing(authoring, users);
        verifyFrozenCandidate(authoring, reviews, jdbc, users);
        verifyPractices(context, jdbc, users);
    }

    private static void verifyPractices(AnnotationConfigApplicationContext context, JdbcTemplate jdbc,
            FlowUsers users) throws Exception {
        var editor = context.getBean(CourseAuthoringService.class);
        var service = context.getBean(PracticeService.class);
        var review = context.getBean(CourseReviewService.class);
        var id = editor.create(users.teacher(), new CourseAuthoringService.CreateRequest("试卷", "原介绍")).courseId();
        var tree = editor.saveStructure(users.teacher(), id, new CourseAuthoringService.StructureRequest(0,
                List.of(new CourseAuthoringService.ChapterInput(null, 0, "章节",
                        List.of(new CourseAuthoringService.SectionInput(null, 0, "小节"))))));
        UUID section = tree.chapters().getFirst().sections().getFirst().sectionId();
        var choice = new PracticeViews.Item("SINGLE", "选择一项", List.of("甲", "乙", "丙"), 2);
        var bool = new PracticeViews.Item("BOOLEAN", "判断题", List.of("正确", "错误"), 0);
        var edit = new PracticeViews.Edit(1L, section, List.of(choice, bool));
        var other = new CourseSupport.Actor(UUID.randomUUID(), "TEACHER", false);
        assertThatThrownBy(() -> service.edit(other, id, edit)).isInstanceOfSatisfying(CourseFailure.class,
                failure -> assertThat(failure.status()).isEqualTo(403));
        service.edit(users.teacher(), id, edit);
        assertThatThrownBy(() -> service.edit(users.teacher(), id, edit)).isInstanceOfSatisfying(CourseFailure.class,
                failure -> assertThat(failure.status()).isEqualTo(409));
        service.edit(users.admin(), id, new PracticeViews.Edit(2L, null, List.of(bool)));
        assertThat(editor.getDraft(users.admin(), id).practices()).hasSize(2);
        var first = review.submit(users.teacher(), id, new CourseReviewService.Submission("FIRST_PUBLISH", 3, null));
        assertThat(review.detail(first.requestId()).candidate().content().practices()).hasSize(2);
        UUID student = UUID.randomUUID();
        assertThatThrownBy(() -> service.read(student, id, section)).isInstanceOf(CourseFailure.class);
        publishPaper(context, jdbc, users, first);
        var paper = service.read(student, id, section);
        assertThat(paper.questions()).hasSize(2);
        assertThat(service.read(student, id, null).questions()).hasSize(1);
        UUID version = paper.target().versionId();
        assertThat(service.context(id, section, version, 1).questions()).extracting(item -> item.stem())
                .containsExactly(bool.stem());
        assertThat(service.context(id, section, version, null).questions()).extracting(item -> item.stem())
                .containsExactly(choice.stem(), bool.stem());
        assertThatThrownBy(() -> service.submit(student, id, new PracticeViews.Submission(version, List.of(3, 1))))
                .isInstanceOf(CourseFailure.class);
        var wrong = service.submit(student, id, new PracticeViews.Submission(version, List.of(0, 0)));
        service.submit(student, id, new PracticeViews.Submission(version, List.of(2, 0)));
        var history = service.list(student, false, 1, 2, id);
        assertThat(history.total()).isEqualTo(2);
        assertThat(history.items()).extracting(PracticeViews.Summary::correctCount).containsExactly(2, 1);
        assertThat(service.list(student, false, 2, 1, null).items().getFirst().attemptId())
                .isEqualTo(wrong.summary().attemptId());
        assertThatThrownBy(() -> service.result(other.accountId(), wrong.summary().attemptId()))
                .isInstanceOf(CourseFailure.class);
        verifyPersonalLibrary(context, student, id, section, wrong);
        editor.saveMetadata(users.teacher(), id, new CourseAuthoringService.MetadataRequest("私有修改", "未发布", 3));
        var removed = new PracticeViews.Edit(4L, section, List.of());
        service.edit(users.teacher(), id, removed);
        var only = review.submit(users.teacher(), id, new CourseReviewService.Submission("PRACTICE_UPDATE", 5, null));
        var frozen = review.detail(only.requestId());
        assertThat(frozen.candidate().content().intro()).isEqualTo("原介绍");
        assertThat(frozen.candidate().content().practices()).hasSize(1);
        assertThat(frozen.previous().content().practices()).hasSize(2);
        publishPaper(context, jdbc, users, only);
        assertThatThrownBy(() -> service.read(student, id, section)).isInstanceOf(CourseFailure.class);
        assertThatThrownBy(() -> service.submit(student, id, new PracticeViews.Submission(version, List.of(0, 1))))
                .isInstanceOfSatisfying(CourseFailure.class, failure -> assertThat(failure.status()).isEqualTo(409));
        assertThat(service.result(student, wrong.summary().attemptId()).questions()).containsExactly(choice, bool);
        assertThat(service.list(student, true, 1, 20, null).items()).isEmpty();
        var notebook = context.getBean(MistakeNotebook.class);
        var entry = notebook.list(student, null, 1, 10).items().getFirst();
        assertThat(entry.question()).isEqualTo(choice);
        notebook.remove(student, entry.mistakeId());
        assertThat(notebook.list(student, version, 1, 10).total()).isZero();
        assertThatThrownBy(() -> review.submit(users.admin(), id,
                new CourseReviewService.Submission("PRACTICE_UPDATE", 5, null)))
                .isInstanceOfSatisfying(CourseFailure.class, f -> assertThat(f.code()).isEqualTo("PRACTICE_UNCHANGED"));
    }

    private static void publishPaper(AnnotationConfigApplicationContext context, JdbcTemplate jdbc, FlowUsers users,
            CourseViews.ReviewRequestView request) {
        var review = context.getBean(CourseReviewService.class);
        var publication = context.getBean(CoursePublicationService.class);
        UUID candidate = review.decide(users.admin(), request.requestId(), new CourseReviewService.Decision(
                "APPROVE", request.targetRevision(), null, false, null)).publishedContentId();
        long epoch = jdbc.queryForObject("SELECT publication_epoch FROM public.course WHERE id = ?", Long.class,
                request.courseId());
        publication.activateVerified(new PublicationPort.ExecutionKey(new PublicationPort.Candidate(
                PublicationPort.Kind.COURSE, request.courseId(), candidate, epoch, publicationDigest(jdbc, candidate)), 1));
    }

    private static void verifyPersonalLibrary(AnnotationConfigApplicationContext context, UUID owner,
            UUID course, UUID section, PracticeViews.Result result) throws Exception {
        var service = context.getBean(PracticeService.class);
        var notebook = context.getBean(MistakeNotebook.class);
        UUID attempt = result.summary().attemptId();
        assertThatThrownBy(() -> notebook.add(owner, attempt, 1)).isInstanceOf(CourseFailure.class);
        assertThatThrownBy(() -> notebook.add(UUID.randomUUID(), attempt, 0)).isInstanceOf(CourseFailure.class);
        var gate = new CountDownLatch(1);
        Callable<UUID> save = () -> {
            gate.await(10, TimeUnit.SECONDS);
            service.setCourseFavorite(owner, course, new PracticeViews.Saved(true));
            service.setFavorite(owner, course, new PracticeViews.Favorite(section, true));
            return notebook.add(owner, attempt, 0).mistakeId();
        };
        try (var pool = Executors.newFixedThreadPool(2)) {
            var first = pool.submit(save);
            var second = pool.submit(save);
            gate.countDown();
            assertThat(first.get(15, TimeUnit.SECONDS)).isEqualTo(second.get(15, TimeUnit.SECONDS));
            notebook.remove(UUID.randomUUID(), first.get());
        }
        assertThat(notebook.list(owner, result.summary().target().versionId(), 1, 10).total()).isEqualTo(1);
        assertThat(service.courseFavorite(owner, course).saved()).isTrue();
        assertThat(service.courses(owner, 1, 10).items()).hasSize(1);
        service.setCourseFavorite(owner, course, new PracticeViews.Saved(false));
        assertThat(service.courses(owner, 1, 10).items()).isEmpty();
        assertThat(service.list(owner, true, 1, 10, course).total()).isEqualTo(1);
        service.setFavorite(owner, course, new PracticeViews.Favorite(section, false));
        assertThat(service.list(owner, true, 1, 10, null).total()).isZero();
        service.setFavorite(owner, course, new PracticeViews.Favorite(section, true));
    }

    private static void verifyAdminEditing(CourseAuthoringService authoring, FlowUsers users) {
        var id = authoring.create(users.teacher(), new CourseAuthoringService.CreateRequest("Test%课", "")).courseId();
        var other = new CourseSupport.Actor(UUID.randomUUID(), "TEACHER", false);
        assertThatThrownBy(() -> authoring.listAll(other, null, 1, 10)).isInstanceOf(CourseFailure.class);
        assertThatThrownBy(() -> authoring.getDraft(other, id)).isInstanceOf(CourseFailure.class);
        var update = new CourseAuthoringService.MetadataRequest("修改后的名称", "介绍", 0);
        assertThatThrownBy(() -> authoring.saveMetadata(other, id, update)).isInstanceOf(CourseFailure.class);
        var result = authoring.listAll(users.admin(), " test% ", 1, 1);
        assertThat(result.total()).isEqualTo(1);
        assertThat(result.items().getFirst().publicationState()).isEqualTo("DRAFT");
        assertThat(result.items().getFirst().reviewStatus()).isEqualTo("NOT_SUBMITTED");
        assertThat(result.items().getFirst().maintainers()).extracting(CourseViews.MaintainerContact::accountId)
                .containsExactly(users.teacher().accountId());
        var contacts = result.items().getFirst().maintainers();
        assertThat(authoring.getDraft(users.teacher(), id).maintainers()).isEqualTo(contacts);
        assertThat(authoring.getDraft(users.admin(), id).maintainers()).isEqualTo(contacts);
        assertThat(authoring.listAll(users.admin(), "Test%", 2, 1).items()).isEmpty();
        assertThat(authoring.getDraft(users.admin(), id).draftRevision()).isZero();
        assertThat(authoring.saveMetadata(users.admin(), id, update).draftRevision()).isEqualTo(1);
        assertThatThrownBy(() -> authoring.saveMetadata(users.admin(), id, update)).isInstanceOf(CourseFailure.class);
        assertThat(authoring.getDraft(users.teacher(), id).name()).isEqualTo("修改后的名称");
        assertThat(authoring.listMine(users.admin(), "修改后的名称", 1, 10).items()).isEmpty();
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

    private static int semanticCourseChangeCount(JdbcTemplate jdbc, UUID courseId) {
        return jdbc.queryForObject("""
                SELECT count(*) FROM public.async_outbox WHERE routing_key = ? AND source_id = ?
                """, Integer.class, SemanticTopology.COURSE_CHANGED, courseId);
    }

    private static void verifySemanticCatalog(SemanticCourseCatalogPort catalog, DraftFlow draft, UUID contentId) {
        var allowed = UUID.randomUUID();
        var denied = new UUID(0L, 1L);
        var key = new SemanticCourseCatalogPort.NodeKey(draft.courseId(), draft.sectionId(), contentId);
        assertThat(catalog.readCurrent(allowed, List.of(draft.courseId()))).singleElement().satisfies(entry -> {
            assertThat(entry.contentId()).isEqualTo(contentId);
            assertThat(entry.categoryName()).isNotBlank();
            assertThat(entry.tagIds()).hasSize(1);
            assertThat(entry.coverUrl()).isEqualTo("/api/v1/public/course-covers/" + draft.courseId());
        });
        assertThat(catalog.readCurrent(denied, List.of(draft.courseId()))).isEmpty();
        assertThat(catalog.validateNodes(allowed, List.of(key))).singleElement()
                .satisfies(node -> assertThat(node.key()).isEqualTo(key));
        assertThat(catalog.validateNodes(denied, List.of(key))).isEmpty();
        assertThat(catalog.validateNodes(allowed, List.of(
                new SemanticCourseCatalogPort.NodeKey(draft.courseId(), draft.sectionId(), UUID.randomUUID()))))
                .isEmpty();
        assertThat(catalog.scanCurrent(null, 1)).hasSize(1);
        assertThat(catalog.scanCurrent(draft.courseId(), 1)).isEmpty();
        String courseKey = "COURSE:" + draft.courseId();
        assertThat(catalog.searchTitles(allowed, "示例课程", null, null, 1)).containsExactly(courseKey);
        assertThat(catalog.searchTitles(allowed, "%", null, null, 10)).isEmpty();
        assertThat(catalog.searchTitles(allowed, "_", null, null, 10)).isEmpty();
        assertThat(catalog.searchTitles(allowed, "", draft.courseId(), courseKey, 10))
                .contains("SECTION:" + draft.courseId() + ":" + draft.sectionId()).doesNotContain(courseKey);
        assertThat(catalog.searchTitles(denied, "示例课程", null, null, 10)).isEmpty();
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
        assertThat(ports.isPublished(sectionId)).isTrue();
        assertThat(ports.isPublished(UUID.randomUUID())).isFalse();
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
        assertThat(ports.isPublished(sectionId)).isFalse();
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
