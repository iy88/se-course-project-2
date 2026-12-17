package io.github.iy88.project2.course;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import io.github.iy88.project2.contracts.course.CoursePorts;
import io.github.iy88.project2.contracts.course.FeedbackPorts;
import io.github.iy88.project2.contracts.course.IndexMessageCodec;
import io.github.iy88.project2.contracts.course.LearningPorts;
import io.github.iy88.project2.contracts.course.MaterialPorts;
import io.github.iy88.project2.contracts.course.PublicCourseTagPort;
import io.github.iy88.project2.contracts.course.PublicationPort;
import io.github.iy88.project2.core.async.message.MessageEnvelope;
import io.github.iy88.project2.core.async.message.MessageKind;
import io.github.iy88.project2.postgresql.JpaOutboxStore;
import io.github.iy88.project2.postgresql.JpaRuntimeStateStore;
import io.github.iy88.project2.postgresql.PostgresOutboxNotification;
import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.sql.SQLException;
import java.time.Instant;
import java.util.ArrayList;
import java.util.Collection;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Properties;
import java.util.UUID;
import java.util.concurrent.Callable;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.TimeUnit;
import java.util.function.Supplier;
import org.assertj.core.api.ThrowableAssert.ThrowingCallable;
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
import org.springframework.transaction.support.TransactionTemplate;

@EnabledIfSystemProperty(named = "it.dbInitEnvFile", matches = ".+")
class CoursePersistenceIT {
    private static final UUID MATERIAL_ID = UUID.fromString("00000000-0000-4000-8000-0000000000a1");
    private static final UUID MATERIAL_TWO_ID = UUID.fromString("00000000-0000-4000-8000-0000000000a2");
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
    void migratesAndExercisesMaintenanceRepositoryAndPortBranches() throws Exception {
        var admin = AdminSettings.load(Path.of(System.getProperty("it.dbInitEnvFile")));
        assertThat(admin.database()).isEqualTo("postgres");
        String suffix = UUID.randomUUID().toString().replace("-", "");
        String database = "sk_i02_ext_" + suffix;
        String ownerRole = "sk_i02_ext_owner_" + suffix;
        String appRole = "sk_i02_ext_app_" + suffix;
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
            seedRuntimeState(owner);
            grantApplicationAccess(owner, appRole);
            var appSource = admin.source(database, appRole, appPassword);
            try (var context = context(appSource)) {
                verifyExtendedFlow(context, new JdbcTemplate(appSource));
            }
        } finally {
            dropDatabase(adminJdbc, database, ownerRole, appRole);
        }
    }

    private static void verifyExtendedFlow(AnnotationConfigApplicationContext context, JdbcTemplate jdbc) {
        var authoring = context.getBean(CourseAuthoringService.class);
        var reviews = context.getBean(CourseReviewService.class);
        var publication = context.getBean(CoursePublicationService.class);
        var maintenance = context.getBean(CourseMaintenanceService.class);
        var ports = context.getBean(CoursePortsAdapter.class);
        var repo = context.getBean(CourseRepository.class);
        UUID teacherId = UUID.randomUUID();
        UUID teacher2Id = UUID.randomUUID();
        UUID adminId = UUID.randomUUID();
        var teacher = new CourseSupport.Actor(teacherId, "TEACHER", false);
        var teacher2 = new CourseSupport.Actor(teacher2Id, "TEACHER", false);
        var admin = new CourseSupport.Actor(adminId, "ADMIN", true);
        ExtendedDraft draft = authorExtendedDraft(context, authoring, repo, teacher, teacher2, admin);
        verifyDraftPorts(ports, teacher, draft);
        var submitted = reviews.submit(teacher, draft.courseId(),
                new CourseReviewService.Submission("FIRST_PUBLISH", draft.draftRevision(), "请审核"));
        var submittedSnapshot = reviews.detail(submitted.requestId());
        assertThat(submittedSnapshot.candidate()).isNotNull();
        assertThat(submittedSnapshot.candidate().content().name()).isEqualTo("示例课程二");
        UUID submittedCandidateId = jdbc.queryForObject(
                "SELECT candidate_content_id FROM public.course_review_request WHERE id = ?", UUID.class,
                submitted.requestId());
        assertThat(submittedCandidateId).isNotNull();
        var rejected = reviews.decide(admin, submitted.requestId(),
                new CourseReviewService.Decision("REJECT", null, "需要修改", true, "请完善章节"));
        assertThat(rejected.maintenanceItemId()).isNotNull();
        var rejectedSnapshot = reviews.detail(submitted.requestId());
        assertThat(rejectedSnapshot.request().status()).isEqualTo("REJECTED");
        assertThat(rejectedSnapshot.candidate()).isNotNull();
        assertThat(rejectedSnapshot.candidate().content())
                .isEqualTo(submittedSnapshot.candidate().content());
        assertThat(rejectedSnapshot.taxonomy()).isEqualTo(submittedSnapshot.taxonomy());
        assertThat(jdbc.queryForObject(
                "SELECT candidate_content_id FROM public.course_review_request WHERE id = ?", UUID.class,
                submitted.requestId())).isEqualTo(submittedCandidateId);
        verifyMaintenanceFlow(maintenance, teacher, teacher2, admin, rejected.maintenanceItemId());
        UUID candidateOne = publishFirst(reviews, publication, jdbc, admin, teacher, draft);
        verifyFrozenDigest(ports, jdbc, draft.courseId(), candidateOne);
        UUID candidateTwo = publishUpdateWithRenames(authoring, reviews, publication, jdbc, admin, teacher, draft,
                candidateOne);
        verifyTaxonomyAndDirectories(context, authoring, repo, jdbc, teacher, admin, draft);
        UUID courseTwo = publishSecondCourse(authoring, reviews, publication, jdbc, admin, teacher);
        verifyPublishedPorts(ports, draft, candidateTwo, courseTwo);
        verifyFeedbackAndTitles(ports, draft, candidateTwo, teacherId, adminId, courseTwo);
        verifyTakedown(ports, jdbc, draft, candidateTwo);
        verifyRepositoryTail(context, repo, draft, teacher, courseTwo, candidateTwo);
    }

    private static ExtendedDraft authorExtendedDraft(AnnotationConfigApplicationContext context,
            CourseAuthoringService authoring, CourseRepository repo, CourseSupport.Actor teacher,
            CourseSupport.Actor teacher2, CourseSupport.Actor admin) {
        var created = authoring.create(teacher, new CourseAuthoringService.CreateRequest("示例课程", "课程介绍"));
        UUID courseId = created.courseId();
        assertThat(authoring.listMine(teacher, "示例", 1, 20).total()).isEqualTo(1);
        assertThat(authoring.listMine(teacher, "不存在", 1, 20).total()).isZero();
        assertThat(authoring.listMine(teacher2, null, 1, 20).total()).isZero();
        verifyMaintainers(authoring, teacher, teacher2, admin, courseId);
        assertThat(authoring.saveMetadata(teacher, courseId,
                new CourseAuthoringService.MetadataRequest("示例课程二", "修订介绍", 0)).draftRevision())
                .isEqualTo(1);
        var structure = authoring.saveStructure(teacher, courseId, new CourseAuthoringService.StructureRequest(1,
                List.of(new CourseAuthoringService.ChapterInput(null, 0, "第一章",
                                List.of(new CourseAuthoringService.SectionInput(null, 0, "第一节"))),
                        new CourseAuthoringService.ChapterInput(null, 1, "第二章",
                                List.of(new CourseAuthoringService.SectionInput(null, 0, "第二节"))))));
        UUID chapterOne = structure.chapters().get(0).chapterId();
        UUID sectionOne = structure.chapters().get(0).sections().get(0).sectionId();
        assertThat(authoring.saveBindings(teacher, courseId, new CourseAuthoringService.BindingsRequest(2,
                List.of(new CourseAuthoringService.BindingInput("SECTION", sectionOne, MATERIAL_ID),
                        new CourseAuthoringService.BindingInput("COURSE", null, MATERIAL_TWO_ID))))
                .draftRevision()).isEqualTo(3);
        UUID referenceId = UUID.randomUUID();
        String body = "正文 ::material{ref=\"" + referenceId + "\"}";
        assertThat(authoring.saveSectionBody(teacher, courseId, sectionOne,
                new CourseAuthoringService.BodyRequest(3, body,
                        List.of(new CourseAuthoringService.ReferenceInput(referenceId, LOGICAL_FILE_ID, "PDF"))))
                .draftRevision()).isEqualTo(4);
        var taxonomy = authorExtendedTaxonomy(authoring, teacher, courseId, 4);
        var draftView = authoring.getDraft(teacher, courseId);
        assertThat(draftView.chapters()).hasSize(2);
        assertThat(draftView.bindings()).hasSize(2);
        assertThat(draftView.maintainers()).hasSize(2);
        assertThat(authoring.getDraftSectionBody(teacher, courseId, sectionOne).bodyMarkdown()).isEqualTo(body);
        assertThat(authoring.getTaxonomy(teacher, courseId).tags()).hasSize(2);
        UUID draftContentId = inTx(context, () -> repo.draftContent(courseId).orElseThrow().id);
        return new ExtendedDraft(courseId, chapterOne, sectionOne, referenceId, taxonomy.categoryId(),
                taxonomy.tagOne(), taxonomy.tagTwo(), draftContentId, taxonomy.draftRevision());
    }

    private static void verifyMaintainers(CourseAuthoringService authoring, CourseSupport.Actor teacher,
            CourseSupport.Actor teacher2, CourseSupport.Actor admin, UUID courseId) {
        var added = authoring.changeMaintainers(teacher, courseId,
                new CourseAuthoringService.MaintainerRequest(List.of(teacher2.accountId()), null));
        assertThat(added.maintainers()).extracting(CourseViews.AccountSummary::accountId)
                .containsExactlyInAnyOrder(teacher.accountId(), teacher2.accountId());
        assertFailure(() -> authoring.changeMaintainers(teacher, courseId,
                new CourseAuthoringService.MaintainerRequest(List.of(teacher2.accountId()),
                        List.of(teacher2.accountId()))), 400, "INVALID_MAINTAINER_CHANGE");
        assertFailure(() -> authoring.changeMaintainers(teacher, courseId,
                new CourseAuthoringService.MaintainerRequest(null, List.of(teacher2.accountId()))), 403,
                "FORBIDDEN");
        var revoked = authoring.changeMaintainers(admin, courseId,
                new CourseAuthoringService.MaintainerRequest(null, List.of(teacher2.accountId())));
        assertThat(revoked.maintainers()).extracting(CourseViews.AccountSummary::accountId)
                .containsExactly(teacher.accountId());
        var reassigned = authoring.changeMaintainers(admin, courseId,
                new CourseAuthoringService.MaintainerRequest(List.of(teacher2.accountId()), null));
        assertThat(reassigned.maintainers()).hasSize(2);
    }

    private static TaxonomyState authorExtendedTaxonomy(CourseAuthoringService authoring,
            CourseSupport.Actor teacher, UUID courseId, long revision) {
        UUID categoryRef = UUID.randomUUID();
        UUID tagRefOne = UUID.randomUUID();
        UUID tagRefTwo = UUID.randomUUID();
        var created = authoring.saveTaxonomy(teacher, courseId, new CourseAuthoringService.TaxonomyRequest(revision,
                new CourseAuthoringService.TargetInput(null, categoryRef),
                List.of(new CourseAuthoringService.TargetInput(null, tagRefOne),
                        new CourseAuthoringService.TargetInput(null, tagRefTwo)),
                new CourseAuthoringService.CreateDirectoryInput(categoryRef, "示例分类"),
                List.of(new CourseAuthoringService.CreateDirectoryInput(tagRefOne, "示例标签一"),
                        new CourseAuthoringService.CreateDirectoryInput(tagRefTwo, "示例标签二")),
                null, null));
        UUID categoryId = created.category().id();
        UUID tagOne = created.tags().stream().filter(tag -> "示例标签一".equals(tag.name())).findFirst()
                .orElseThrow().id();
        UUID tagTwo = created.tags().stream().filter(tag -> "示例标签二".equals(tag.name())).findFirst()
                .orElseThrow().id();
        assertThat(created.draftRevision()).isEqualTo(revision + 1);
        assertThat(created.category().status()).isEqualTo("PROPOSED");
        var renamed = authoring.saveTaxonomy(teacher, courseId, new CourseAuthoringService.TaxonomyRequest(
                revision + 1, new CourseAuthoringService.TargetInput(categoryId, null),
                List.of(new CourseAuthoringService.TargetInput(tagOne, null),
                        new CourseAuthoringService.TargetInput(tagTwo, null)),
                null, null,
                new CourseAuthoringService.RenameDirectoryInput(categoryId, 0, "示例分类改名"),
                List.of(new CourseAuthoringService.RenameDirectoryInput(tagOne, 0, "示例标签一改名"))));
        assertThat(renamed.renameCategory()).isNotNull();
        assertThat(renamed.renameTags()).singleElement()
                .satisfies(rename -> assertThat(rename.name()).isEqualTo("示例标签一改名"));
        var cleared = authoring.saveTaxonomy(teacher, courseId, new CourseAuthoringService.TaxonomyRequest(
                revision + 2, new CourseAuthoringService.TargetInput(categoryId, null),
                List.of(new CourseAuthoringService.TargetInput(tagOne, null),
                        new CourseAuthoringService.TargetInput(tagTwo, null)),
                null, null, null, null));
        assertThat(cleared.renameCategory()).isNull();
        assertThat(cleared.renameTags()).isEmpty();
        assertThat(cleared.draftRevision()).isEqualTo(revision + 3);
        return new TaxonomyState(categoryId, tagOne, tagTwo, cleared.draftRevision());
    }

    private static void verifyDraftPorts(CoursePortsAdapter ports, CourseSupport.Actor teacher, ExtendedDraft draft) {
        var subject = new CoursePorts.Subject(teacher.accountId());
        var access = new CoursePorts.DraftAccessContext(draft.courseId(), draft.draftContentId(),
                draft.draftRevision());
        ports.requireDraftAccess(subject, access);
        assertFailure(() -> ports.requireDraftAccess(new CoursePorts.Subject(UUID.randomUUID()), access), 403,
                "FORBIDDEN");
        assertFailure(() -> ports.requireDraftAccess(subject, new CoursePorts.DraftAccessContext(draft.courseId(),
                draft.draftContentId(), draft.draftRevision() - 1)), 409, "DRAFT_REVISION_CONFLICT");
        var resolved = ports.resolveDraftReference(subject, access, draft.sectionOne(), draft.referenceId());
        assertThat(resolved.binding().materialId()).isEqualTo(MATERIAL_ID);
        assertThat(resolved.binding().section()).isEqualTo(new CoursePorts.SectionContext(draft.courseId(),
                draft.draftContentId(), draft.sectionOne()));
        assertThat(resolved.logicalFileId()).isEqualTo(LOGICAL_FILE_ID);
        assertThat(resolved.displayMode()).isEqualTo(CoursePorts.DisplayMode.PDF);
        assertFailure(() -> ports.resolveDraftReference(subject, access, draft.sectionOne(), UUID.randomUUID()),
                404, "REFERENCE_NOT_FOUND");
    }

    private static void verifyMaintenanceFlow(CourseMaintenanceService maintenance, CourseSupport.Actor teacher,
            CourseSupport.Actor teacher2, CourseSupport.Actor admin, UUID itemId) {
        var open = maintenance.list(teacher, null, null, 1, 20);
        assertThat(open.items()).anySatisfy(item -> assertThat(item.itemId()).isEqualTo(itemId));
        var shared = maintenance.list(teacher, "OPEN", "SHARED_POOL", 1, 20);
        assertThat(shared.items()).anySatisfy(item -> assertThat(item.itemId()).isEqualTo(itemId));
        assertFailure(() -> maintenance.get(new CourseSupport.Actor(UUID.randomUUID(), "TEACHER", false), itemId),
                403, "FORBIDDEN");
        var view = maintenance.get(teacher, itemId);
        assertThat(view.allowedActions()).contains("CLAIM");
        var claimed = maintenance.act(teacher, itemId,
                new CourseMaintenanceService.ActionInput("CLAIM", 1, null, null, null, null));
        assertThat(claimed.assignee().accountId()).isEqualTo(teacher.accountId());
        var progress = maintenance.act(teacher, itemId,
                new CourseMaintenanceService.ActionInput("UPDATE_PROGRESS", 2, null, null, "处理中", null));
        assertThat(progress.progress()).isEqualTo("处理中");
        var requested = maintenance.act(teacher, itemId,
                new CourseMaintenanceService.ActionInput("REQUEST_TRANSFER", 3, teacher2.accountId(), null, null,
                        null));
        UUID transferId = requested.pendingTransfer().transferId();
        assertThat(transferId).isNotNull();
        var withdrawn = maintenance.act(teacher, itemId,
                new CourseMaintenanceService.ActionInput("WITHDRAW_TRANSFER", 4, null, transferId, null, null));
        assertThat(withdrawn.pendingTransfer()).isNull();
        var again = maintenance.act(teacher, itemId,
                new CourseMaintenanceService.ActionInput("REQUEST_TRANSFER", 5, teacher2.accountId(), null, null,
                        null));
        UUID secondTransfer = again.pendingTransfer().transferId();
        var accepted = maintenance.act(teacher2, itemId,
                new CourseMaintenanceService.ActionInput("ACCEPT_TRANSFER", 6, null, secondTransfer, null, null));
        assertThat(accepted.assignee().accountId()).isEqualTo(teacher2.accountId());
        var updated = maintenance.act(teacher2, itemId,
                new CourseMaintenanceService.ActionInput("UPDATE_PROGRESS", 7, null, null, "继续处理", null));
        assertThat(updated.progress()).isEqualTo("继续处理");
        var completed = maintenance.act(teacher2, itemId,
                new CourseMaintenanceService.ActionInput("COMPLETE", 8, null, null, null, "已完成"));
        assertThat(completed.status()).isEqualTo("CLOSED");
        assertThat(completed.allowedActions()).isEmpty();
        var history = maintenance.history(teacher, itemId, 1, 2);
        assertThat(history.total()).isEqualTo(9);
        assertThat(history.items()).hasSize(2);
        assertThat(maintenance.history(teacher, itemId, 2, 2).items()).hasSize(2);
        var closed = maintenance.list(admin, "CLOSED", null, 1, 20);
        assertThat(closed.items()).anySatisfy(item -> assertThat(item.itemId()).isEqualTo(itemId));
    }

    private static void verifyFrozenDigest(CoursePortsAdapter ports, JdbcTemplate jdbc, UUID courseId,
            UUID candidateId) {
        var intent = searchIntent(jdbc, courseId, candidateId);
        assertThat(intent).isNotNull();
        var execution = new PublicationPort.ExecutionKey(intent.candidate(), 1L);
        var first = ports.frozenForIndex(execution);
        var second = ports.frozenForIndex(execution);
        assertThat(first.identity().courseId()).isEqualTo(intent.candidate().subjectId());
        assertThat(first.identity().contentId()).isEqualTo(intent.candidate().candidateId());
        assertThat(first.identity().publicationEpoch()).isEqualTo(intent.candidate().publicationEpoch());
        assertThat(first.inputDigest()).isEqualTo(intent.candidate().inputDigest());
        assertThat(second.inputDigest()).isEqualTo(first.inputDigest());
        assertThat(ports.activeProjection(List.of(intent.candidate().subjectId()), null).courses())
                .singleElement().satisfies(active -> {
                    assertThat(active.categoryId()).isNotNull();
                    assertThat(active.tagIds()).hasSize(2);
                });
    }

    private static UUID publishFirst(CourseReviewService reviews, CoursePublicationService publication,
            JdbcTemplate jdbc, CourseSupport.Actor admin, CourseSupport.Actor teacher, ExtendedDraft draft) {
        var submitted = reviews.submit(teacher, draft.courseId(),
                new CourseReviewService.Submission("FIRST_PUBLISH", draft.draftRevision(), "再次请审核"));
        UUID frozenCandidateId = jdbc.queryForObject(
                "SELECT candidate_content_id FROM public.course_review_request WHERE id = ?", UUID.class,
                submitted.requestId());
        assertThat(frozenCandidateId).isNotNull();
        var approved = reviews.decide(admin, submitted.requestId(),
                new CourseReviewService.Decision("APPROVE", null, null, false, null));
        UUID candidateId = approved.publishedContentId();
        assertThat(candidateId).isNotNull().isEqualTo(frozenCandidateId);
        long epoch = jdbc.queryForObject("SELECT publication_epoch FROM public.course WHERE id = ?", Long.class,
                draft.courseId());
        var execution = new PublicationPort.ExecutionKey(new PublicationPort.Candidate(PublicationPort.Kind.COURSE,
                draft.courseId(), candidateId, epoch, publicationDigest(jdbc, candidateId)), 1L);
        var activation = publication.activateVerified(execution);
        assertThat(activation.event()).isEqualTo("FIRST_PUBLISH");
        assertThat(activation.publicationEpoch()).isEqualTo(epoch + 1);
        return candidateId;
    }

    private static UUID publishUpdateWithRenames(CourseAuthoringService authoring, CourseReviewService reviews,
            CoursePublicationService publication, JdbcTemplate jdbc, CourseSupport.Actor admin,
            CourseSupport.Actor teacher, ExtendedDraft draft, UUID candidateOne) {
        long draftRevision = authoring.getDraft(teacher, draft.courseId()).draftRevision();
        var renamed = authoring.saveTaxonomy(teacher, draft.courseId(), new CourseAuthoringService.TaxonomyRequest(
                draftRevision, new CourseAuthoringService.TargetInput(draft.categoryId(), null),
                List.of(new CourseAuthoringService.TargetInput(draft.tagOne(), null),
                        new CourseAuthoringService.TargetInput(draft.tagTwo(), null)),
                null, null,
                new CourseAuthoringService.RenameDirectoryInput(draft.categoryId(), 1, "示例分类改名"),
                List.of(new CourseAuthoringService.RenameDirectoryInput(draft.tagOne(), 1, "示例标签一改名"))));
        assertThat(renamed.draftRevision()).isEqualTo(draftRevision + 1);
        assertThat(renamed.renameCategory()).isNotNull();
        var submitted = reviews.submit(teacher, draft.courseId(),
                new CourseReviewService.Submission("UPDATE_PUBLISH", renamed.draftRevision(), "更新分类名称"));
        var approved = reviews.decide(admin, submitted.requestId(),
                new CourseReviewService.Decision("APPROVE", null, null, false, null));
        UUID candidateId = approved.publishedContentId();
        assertThat(candidateId).isNotNull().isNotEqualTo(candidateOne);
        long epoch = jdbc.queryForObject("SELECT publication_epoch FROM public.course WHERE id = ?", Long.class,
                draft.courseId());
        var execution = new PublicationPort.ExecutionKey(new PublicationPort.Candidate(PublicationPort.Kind.COURSE,
                draft.courseId(), candidateId, epoch, publicationDigest(jdbc, candidateId)), 1L);
        var activation = publication.activateVerified(execution);
        assertThat(activation.event()).isEqualTo("UPDATE_PUBLISH");
        assertThat(activation.publicationEpoch()).isEqualTo(epoch + 1);
        Map<String, Object> category = jdbc.queryForMap(
                "SELECT name, status, directory_revision FROM public.course_category WHERE id = ?",
                draft.categoryId());
        assertThat(category.get("name")).isEqualTo("示例分类改名");
        assertThat(category.get("status")).isEqualTo("ACTIVE");
        assertThat(((Number) category.get("directory_revision")).longValue()).isEqualTo(2L);
        Map<String, Object> tag = jdbc.queryForMap(
                "SELECT name, status, directory_revision FROM public.course_tag WHERE id = ?", draft.tagOne());
        assertThat(tag.get("name")).isEqualTo("示例标签一改名");
        assertThat(tag.get("status")).isEqualTo("ACTIVE");
        assertThat(((Number) tag.get("directory_revision")).longValue()).isEqualTo(2L);
        return candidateId;
    }

    private static void verifyTaxonomyAndDirectories(AnnotationConfigApplicationContext context,
            CourseAuthoringService authoring, CourseRepository repo, JdbcTemplate jdbc,
            CourseSupport.Actor teacher, CourseSupport.Actor admin, ExtendedDraft draft) {
        assertThat(authoring.listTaxonomy("category", "改名", 1, 20).items())
                .extracting(CourseViews.TaxonomyEntry::id).contains(draft.categoryId());
        assertThat(authoring.listTaxonomy("category", null, 1, 20).items())
                .extracting(CourseViews.TaxonomyEntry::id).contains(draft.categoryId());
        assertThat(authoring.listTaxonomy("category", " ", 1, 20).items()).hasSize(1);
        assertThat(authoring.listTaxonomy("category", null, 2, 1).items()).isEmpty();
        assertThat(authoring.listTaxonomy("tag", "标签", 1, 20).items())
                .extracting(CourseViews.TaxonomyEntry::id).contains(draft.tagOne(), draft.tagTwo());
        assertThat(authoring.listTaxonomy("tag", null, 1, 20).items()).hasSize(2);
        long categoryRevision = jdbc.queryForObject(
                "SELECT directory_revision FROM public.course_category WHERE id = ?", Long.class,
                draft.categoryId());
        var managed = authoring.manageDirectory(admin, "category", draft.categoryId(),
                new CourseAuthoringService.AdminDirectoryRequest(categoryRevision, null, 5));
        assertThat(managed.status()).isEqualTo("ACTIVE");
        assertThat(managed.directoryRevision()).isEqualTo(categoryRevision + 1);
        assertFailure(() -> authoring.manageDirectory(admin, "category", draft.categoryId(),
                new CourseAuthoringService.AdminDirectoryRequest(categoryRevision, null, 1)), 409,
                "DIRECTORY_REVISION_CONFLICT");
        assertFailure(() -> authoring.manageDirectory(admin, "category", draft.categoryId(),
                new CourseAuthoringService.AdminDirectoryRequest(categoryRevision + 1, true, null)), 409,
                "DIRECTORY_IN_USE");
        assertFailure(() -> authoring.manageDirectory(teacher, "category", draft.categoryId(),
                new CourseAuthoringService.AdminDirectoryRequest(categoryRevision + 1, null, 1)), 403, "FORBIDDEN");
        long tagRevision = jdbc.queryForObject(
                "SELECT directory_revision FROM public.course_tag WHERE id = ?", Long.class, draft.tagOne());
        var managedTag = authoring.manageDirectory(admin, "tag", draft.tagOne(),
                new CourseAuthoringService.AdminDirectoryRequest(tagRevision, null, 6));
        assertThat(managedTag.status()).isEqualTo("ACTIVE");
        assertThat(managedTag.directoryRevision()).isEqualTo(tagRevision + 1);
        assertFailure(() -> authoring.manageDirectory(admin, "tag", draft.tagOne(),
                new CourseAuthoringService.AdminDirectoryRequest(tagRevision + 1, true, null)), 409,
                "DIRECTORY_IN_USE");
    }

    private static UUID publishSecondCourse(CourseAuthoringService authoring, CourseReviewService reviews,
            CoursePublicationService publication, JdbcTemplate jdbc, CourseSupport.Actor admin,
            CourseSupport.Actor teacher) {
        var created = authoring.create(teacher, new CourseAuthoringService.CreateRequest("第二课程", null));
        UUID courseId = created.courseId();
        assertThat(authoring.saveStructure(teacher, courseId, new CourseAuthoringService.StructureRequest(0,
                List.of())).draftRevision()).isEqualTo(1);
        var submitted = reviews.submit(teacher, courseId,
                new CourseReviewService.Submission("FIRST_PUBLISH", 1, "首次发布"));
        var approved = reviews.decide(admin, submitted.requestId(),
                new CourseReviewService.Decision("APPROVE", null, null, false, null));
        UUID candidateId = approved.publishedContentId();
        long epoch = jdbc.queryForObject("SELECT publication_epoch FROM public.course WHERE id = ?", Long.class,
                courseId);
        var execution = new PublicationPort.ExecutionKey(new PublicationPort.Candidate(PublicationPort.Kind.COURSE,
                courseId, candidateId, epoch, publicationDigest(jdbc, candidateId)), 1L);
        assertThat(publication.activateVerified(execution).event()).isEqualTo("FIRST_PUBLISH");
        return courseId;
    }

    private static void verifyPublishedPorts(CoursePortsAdapter ports, ExtendedDraft draft, UUID candidateTwo,
            UUID courseTwo) {
        var reference = ports.resolveReference(new CoursePorts.Subject(UUID.randomUUID()),
                new CoursePorts.SectionContext(draft.courseId(), candidateTwo, draft.sectionOne()),
                draft.referenceId());
        assertThat(reference.binding().materialId()).isEqualTo(MATERIAL_ID);
        assertThat(reference.binding().section().courseId()).isEqualTo(draft.courseId());
        assertThat(reference.logicalFileId()).isEqualTo(LOGICAL_FILE_ID);
        assertThat(reference.displayMode()).isEqualTo(CoursePorts.DisplayMode.PDF);
        var frozen = ports.frozenForIndex(new PublicationPort.ExecutionKey(new PublicationPort.Candidate(
                PublicationPort.Kind.COURSE, draft.courseId(), candidateTwo, 1L, "digest"), 1L));
        assertThat(frozen.name()).isEqualTo("示例课程二");
        assertThat(frozen.sections()).hasSize(2);
        assertThat(frozen.expectedPublishedContentId()).isNotNull();
        var filtered = ports.browse(new CoursePorts.BrowseFilter(draft.categoryId(), List.of(draft.tagOne()), null,
                10));
        assertThat(filtered.items()).singleElement()
                .satisfies(item -> assertThat(item.name()).isEqualTo("示例课程二"));
        var tagFiltered = ports.browse(new CoursePorts.BrowseFilter(null, List.of(draft.tagOne()), null, 10));
        assertThat(tagFiltered.items()).singleElement()
                .satisfies(item -> assertThat(item.name()).isEqualTo("示例课程二"));
        var pageOne = ports.browse(new CoursePorts.BrowseFilter(null, null, null, 1));
        assertThat(pageOne.items()).hasSize(1);
        assertThat(pageOne.nextCursor()).isNotNull();
        var pageTwo = ports.browse(new CoursePorts.BrowseFilter(null, null, pageOne.nextCursor(), 1));
        assertThat(pageTwo.items()).hasSize(1);
        assertThat(pageTwo.nextCursor()).isNull();
        var tagPage = ports.list(new PublicCourseTagPort.Filter(null, null, 1));
        assertThat(tagPage.items()).hasSize(1);
        assertThat(tagPage.nextCursor()).isNotNull();
        var secondTagPage = ports.list(new PublicCourseTagPort.Filter(null, tagPage.nextCursor(), 1));
        assertThat(secondTagPage.items()).hasSize(1);
        assertThat(secondTagPage.nextCursor()).isNull();
        assertThat(ports.list(new PublicCourseTagPort.Filter(draft.categoryId(), null, 10)).items()).hasSize(2);
        assertThat(ports.activeProjection(List.of(), null).courses()).isEmpty();
        var projection = ports.activeProjection(List.of(draft.courseId(), courseTwo), null);
        assertThat(projection.courses()).hasSize(2);
        assertThat(projection.sectionBindings()).hasSize(1);
        assertThat(projection.categories()).extracting(CoursePorts.DirectoryEntry::id).contains(draft.categoryId());
        assertThat(projection.tags()).extracting(CoursePorts.DirectoryEntry::id)
                .contains(draft.tagOne(), draft.tagTwo());
        var materialProjection = ports.activeProjection(List.of(draft.courseId(), courseTwo),
                List.of(MATERIAL_ID));
        assertThat(materialProjection.courses()).extracting(CoursePorts.ActiveCourse::courseId)
                .containsExactly(draft.courseId());
        assertThat(materialProjection.sectionBindings()).hasSize(1);
        assertThat(ports.activeProjection(List.of(draft.courseId(), courseTwo), List.of(UUID.randomUUID()))
                .courses()).isEmpty();
    }

    private static void verifyFeedbackAndTitles(CoursePortsAdapter ports, ExtendedDraft draft, UUID candidateTwo,
            UUID teacherId, UUID adminId, UUID courseTwo) {
        var courseEvidence = ports.resolve(new CoursePorts.Subject(adminId),
                new FeedbackPorts.Target(FeedbackPorts.TargetType.COURSE, null, draft.courseId(), null),
                List.of(new FeedbackPorts.RelatedMaterial(MATERIAL_TWO_ID, null),
                        new FeedbackPorts.RelatedMaterial(MATERIAL_ID, null)));
        assertThat(courseEvidence.label()).isEqualTo("示例课程二");
        assertThat(courseEvidence.authorizedMaterials()).extracting(FeedbackPorts.RelatedMaterial::materialId)
                .containsExactly(MATERIAL_TWO_ID);
        assertThat(courseEvidence.currentMaintainerIds()).contains(teacherId);
        var chapterEvidence = ports.resolve(new CoursePorts.Subject(adminId),
                new FeedbackPorts.Target(FeedbackPorts.TargetType.CHAPTER, draft.chapterOne(), draft.courseId(),
                        candidateTwo),
                List.of(new FeedbackPorts.RelatedMaterial(MATERIAL_ID, null),
                        new FeedbackPorts.RelatedMaterial(MATERIAL_TWO_ID, null)));
        assertThat(chapterEvidence.label()).isEqualTo("第一章");
        assertThat(chapterEvidence.authorizedMaterials()).extracting(FeedbackPorts.RelatedMaterial::materialId)
                .containsExactly(MATERIAL_ID);
        var sectionEvidence = ports.resolve(new CoursePorts.Subject(adminId),
                new FeedbackPorts.Target(FeedbackPorts.TargetType.SECTION, draft.sectionOne(), draft.courseId(),
                        candidateTwo),
                List.of(new FeedbackPorts.RelatedMaterial(MATERIAL_ID, null)));
        assertThat(sectionEvidence.label()).isEqualTo("第一节");
        assertThat(sectionEvidence.authorizedMaterials()).extracting(FeedbackPorts.RelatedMaterial::materialId)
                .containsExactly(MATERIAL_ID);
        assertFailure(() -> ports.resolve(new CoursePorts.Subject(adminId),
                new FeedbackPorts.Target(FeedbackPorts.TargetType.MATERIAL, MATERIAL_ID, draft.courseId(),
                        candidateTwo), List.of()), 404, "FEEDBACK_TARGET_NOT_FOUND");
        var titles = ports.readCurrentTitles(teacherId, List.of(draft.courseId(), courseTwo, UUID.randomUUID()),
                List.of(new LearningPorts.SectionKey(draft.courseId(), draft.sectionOne()),
                        new LearningPorts.SectionKey(draft.courseId(), UUID.randomUUID()),
                        new LearningPorts.SectionKey(courseTwo, draft.sectionOne())));
        assertThat(titles.courses()).containsEntry(draft.courseId(), "示例课程二")
                .containsEntry(courseTwo, "第二课程");
        assertThat(titles.sections()).hasSize(1);
        assertThat(titles.sections()).containsEntry(new LearningPorts.SectionKey(draft.courseId(),
                draft.sectionOne()), "第一节");
    }

    private static void verifyTakedown(CoursePortsAdapter ports, JdbcTemplate jdbc, ExtendedDraft draft,
            UUID candidateTwo) {
        long epoch = jdbc.queryForObject("SELECT publication_epoch FROM public.course WHERE id = ?", Long.class,
                draft.courseId());
        var impact = ports.takedownImpact(MATERIAL_ID, null);
        assertThat(impact.courses()).containsExactly(
                new CoursePorts.ActiveCourseIdentity(draft.courseId(), candidateTwo, epoch));
        assertThat(impact.fingerprint()).isNotBlank();
        assertFailure(() -> ports.recheckAndApplyTakedown(MATERIAL_ID, null, "stale"), 409,
                "TAKEDOWN_IMPACT_CHANGED");
        var applied = ports.recheckAndApplyTakedown(MATERIAL_ID, null, impact.fingerprint());
        assertThat(applied.fingerprint()).isEqualTo(impact.fingerprint());
        assertThat(jdbc.queryForObject("SELECT current_published_content_id FROM public.course WHERE id = ?",
                UUID.class, draft.courseId())).isNull();
        assertThat(jdbc.queryForObject("SELECT publication_status FROM public.course WHERE id = ?", String.class,
                draft.courseId())).isEqualTo("OFFLINE");
        assertThat(jdbc.queryForObject("SELECT publication_epoch FROM public.course WHERE id = ?", Long.class,
                draft.courseId())).isEqualTo(epoch + 1);
        assertThat(jdbc.queryForObject("""
                SELECT count(*) FROM public.course_snapshot s
                JOIN public.course_snapshot_binding b ON b.snapshot_id = s.id
                WHERE s.course_id = ? AND s.event = 'CASCADE_OFFLINE' AND s.taken_by = ?
                  AND s.published_flag = false AND b.material_id IN (?, ?)
                """, Integer.class, draft.courseId(), MATERIAL_ID, MATERIAL_ID, MATERIAL_TWO_ID)).isEqualTo(2);
        assertThat(ports.activeProjection(List.of(draft.courseId()), null).courses()).isEmpty();
        assertThat(ports.takedownImpact(MATERIAL_ID, null).courses()).isEmpty();
    }

    private static void verifyRepositoryTail(AnnotationConfigApplicationContext context, CourseRepository repo,
            ExtendedDraft draft, CourseSupport.Actor teacher, UUID courseTwo, UUID candidateTwo) {
        runInTx(context, () -> {
            assertThat(repo.contents(draft.courseId())).extracting(content -> content.id)
                    .contains(draft.draftContentId());
            assertThat(repo.categoryRename(draft.draftContentId(), draft.categoryId())).isPresent();
            assertThat(repo.categoryRenames(draft.draftContentId())).isNotEmpty();
            assertThat(repo.tagRenames(draft.draftContentId())).isNotEmpty();
            assertThat(repo.maintainersForAccount(teacher.accountId())).extracting(value -> value.courseId)
                    .contains(draft.courseId(), courseTwo);
            assertThat(repo.courseRequests(draft.courseId())).hasSizeGreaterThanOrEqualTo(3);
            assertThat(repo.contentIdsOf(List.of())).isEmpty();
            assertThat(repo.contentIdsOf(List.of(draft.courseId(), courseTwo, UUID.randomUUID()))).hasSize(1);
            assertThat(repo.contentTagsForContents(List.of())).isEmpty();
            assertThat(repo.contentTagsForContents(List.of(candidateTwo))).hasSize(2);
            assertThat(repo.bindingsForContents(List.of())).isEmpty();
            assertThat(repo.bindingsForContents(List.of(candidateTwo))).hasSize(2);
            assertThat(repo.publishedCourses(List.of())).isEmpty();
            repo.deleteBindings(draft.draftContentId());
            repo.flush();
            assertThat(repo.bindings(draft.draftContentId())).isEmpty();
            repo.offsetChapterSequences(draft.draftContentId());
            repo.offsetSectionSequences(draft.draftContentId());
            repo.flush();
            assertThat(repo.chapters(draft.draftContentId()))
                    .allSatisfy(chapter -> assertThat(chapter.seq).isGreaterThanOrEqualTo(100000));
            assertThat(repo.sections(draft.draftContentId()))
                    .allSatisfy(section -> assertThat(section.seq).isGreaterThanOrEqualTo(100000));
            repo.clear();
        });
    }

    private static void assertFailure(ThrowingCallable call, int status, String code) {
        assertThatThrownBy(call).isInstanceOfSatisfying(CourseFailure.class, failure -> {
            assertThat(failure.status()).isEqualTo(status);
            assertThat(failure.code()).isEqualTo(code);
        });
    }

    private static <T> T inTx(AnnotationConfigApplicationContext context, Supplier<T> action) {
        return new TransactionTemplate(context.getBean(PlatformTransactionManager.class))
                .execute(status -> action.get());
    }

    private static void runInTx(AnnotationConfigApplicationContext context, Runnable action) {
        new TransactionTemplate(context.getBean(PlatformTransactionManager.class))
                .executeWithoutResult(status -> action.run());
    }

    private record TaxonomyState(UUID categoryId, UUID tagOne, UUID tagTwo, long draftRevision) { }

    private record ExtendedDraft(UUID courseId, UUID chapterOne, UUID sectionOne, UUID referenceId,
            UUID categoryId, UUID tagOne, UUID tagTwo, UUID draftContentId, long draftRevision) { }

    private static AnnotationConfigApplicationContext context(PGSimpleDataSource source) {
        var context = new AnnotationConfigApplicationContext();
        context.getEnvironment().getPropertySources().addFirst(new MapPropertySource("course-it", Map.of(
                "spring.flyway.enabled", "false",
                "spring.jpa.hibernate.ddl-auto", "none",
                "spring.jpa.open-in-view", "false")));
        context.registerBean(PGSimpleDataSource.class, () -> source);
        context.register(JpaIntegrationConfiguration.class, CourseRepository.class, CourseAuthoringService.class,
                CourseReviewService.class, CourseReadService.class, CoursePublicationService.class,
                CourseMaintenanceService.class, CoursePortsAdapter.class, JpaRuntimeStateStore.class,
                PostgresOutboxNotification.class, JpaOutboxStore.class, CourseIndexOutbox.class);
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
        var withdrawnRequest = reviews.submit(users.teacher(), draft.courseId(),
                new CourseReviewService.Submission("FIRST_PUBLISH", 7, "撤回验证"));
        var pendingSnapshot = reviews.detail(withdrawnRequest.requestId());
        assertThat(pendingSnapshot.candidate()).isNotNull();
        assertThat(pendingSnapshot.candidate().content().name()).isEqualTo("示例课程二");
        assertThat(pendingSnapshot.candidate().content().sections()).singleElement()
                .satisfies(section -> assertThat(section.bodyMarkdown()).isEqualTo(draft.body()));
        assertThat(reviews.withdraw(users.teacher(), withdrawnRequest.requestId()).status())
                .isEqualTo("WITHDRAWN");
        var withdrawnSnapshot = reviews.detail(withdrawnRequest.requestId());
        assertThat(withdrawnSnapshot.candidate()).isNotNull();
        assertThat(withdrawnSnapshot.candidate().content())
                .isEqualTo(pendingSnapshot.candidate().content());
        assertThat(withdrawnSnapshot.taxonomy()).isEqualTo(pendingSnapshot.taxonomy());
        assertThat(jdbc.queryForObject(
                "SELECT candidate_content_id FROM public.course_review_request WHERE id = ?", UUID.class,
                withdrawnRequest.requestId())).isNotNull();
        UUID candidateId = submitAndApprove(reviews, reads, jdbc, users, draft);
        verifyPublishedReads(publication, reads, ports, reviews, jdbc, users, draft, candidateId);
        verifyConcurrencyAndOffline(authoring, reviews, reads, ports, jdbc, appSource, users, draft);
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

    private static UUID submitAndApprove(CourseReviewService reviews, CourseReadService reads, JdbcTemplate jdbc,
            FlowUsers users, DraftFlow draft) {
        UUID courseId = draft.courseId();
        var submitted = reviews.submit(users.teacher(), courseId,
                new CourseReviewService.Submission("FIRST_PUBLISH", 7, "请审核"));
        assertThat(submitted.status()).isEqualTo("OPEN");
        UUID frozenCandidateId = jdbc.queryForObject(
                "SELECT candidate_content_id FROM public.course_review_request WHERE id = ?", UUID.class,
                submitted.requestId());
        assertThat(frozenCandidateId).isNotNull();
        var openDetail = reviews.detail(submitted.requestId());
        assertThat(openDetail.candidate()).isNotNull();
        assertThat(openDetail.candidate().content().name()).isEqualTo("示例课程二");
        assertThat(openDetail.candidate().content().sections()).singleElement()
                .satisfies(section -> assertThat(section.bodyMarkdown()).isEqualTo(draft.body()));
        assertThat(openDetail.taxonomy()).isNotNull();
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
        assertThat(candidateId).isNotNull().isEqualTo(frozenCandidateId);
        assertThat(jdbc.queryForObject("SELECT publication_status FROM public.course WHERE id = ?", String.class,
                courseId)).isEqualTo("PENDING_PUBLICATION");
        assertThatThrownBy(() -> reads.getCourse(courseId, null, 1, 20))
                .isInstanceOfSatisfying(CourseFailure.class, failure -> assertThat(failure.status()).isEqualTo(404));
        var detail = reviews.detail(submitted.requestId());
        assertThat(detail.candidate()).isNotNull();
        assertThat(detail.candidate().content().sections()).singleElement()
                .satisfies(section -> assertThat(section.bodyMarkdown()).isEqualTo(draft.body()));
        return candidateId;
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
        var activated = publication.activateVerified(execution);
        assertThat(activated.event()).isEqualTo("FIRST_PUBLISH");
        assertThat(activated.publicationEpoch()).isEqualTo(epoch + 1);
        assertThat(jdbc.queryForObject("SELECT publication_status FROM public.course WHERE id = ?", String.class,
                courseId)).isEqualTo("PUBLISHED");
        assertThat(jdbc.queryForObject("SELECT count(*) FROM public.course_category WHERE status = 'ACTIVE'",
                Integer.class)).isEqualTo(1);
        assertThat(jdbc.queryForObject("SELECT count(*) FROM public.course_tag WHERE status = 'ACTIVE'",
                Integer.class)).isEqualTo(1);

        var course = reads.getCourse(courseId, null, 1, 20);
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
        assertThat(reviews.snapshotDetails(users.teacher(), courseId, snapshot.snapshotId()).event())
                .isEqualTo("FIRST_PUBLISH");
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
        assertThatThrownBy(() -> reads.getCourse(courseId, null, 1, 20))
                .isInstanceOfSatisfying(CourseFailure.class, failure -> assertThat(failure.status()).isEqualTo(404));
        assertThat(appSource.getUrl()).isNotBlank();
    }

    private static void createDatabase(JdbcTemplate admin, String database, String ownerRole, String ownerPassword,
            String appRole, String appPassword) {
        admin.execute("CREATE ROLE " + ownerRole + " LOGIN PASSWORD '" + ownerPassword + "'");
        admin.execute("CREATE ROLE " + appRole + " LOGIN PASSWORD '" + appPassword + "'");
        admin.execute("CREATE DATABASE " + database + " OWNER " + ownerRole);
    }

    private static PublicationPort.Intent searchIntent(JdbcTemplate jdbc, UUID courseId, UUID candidateId) {
        var codec = new IndexMessageCodec();
        for (String payload : jdbc.queryForList("""
                SELECT payload_ref FROM public.async_outbox
                WHERE routing_key = 'course.search' AND source_id = ? ORDER BY created_at, message_id
                """, String.class, courseId)) {
            var envelope = new MessageEnvelope(UUID.randomUUID(), UUID.randomUUID(), MessageKind.TASK,
                    IndexMessageCodec.SCHEMA_VERSION, "course", "course.publication", courseId, 0,
                    candidateId, IndexMessageCodec.DESTINATION, IndexMessageCodec.COURSE_ROUTING_KEY, 1,
                    payload, null, null);
            PublicationPort.Intent intent = codec.decodeIntent(envelope);
            if (intent.candidate().candidateId().equals(candidateId)) {
                return intent;
            }
        }
        throw new AssertionError("Missing course.search outbox intent for candidate " + candidateId);
    }

    private static void seedRuntimeState(JdbcTemplate owner) {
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
    static class JpaIntegrationConfiguration {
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
