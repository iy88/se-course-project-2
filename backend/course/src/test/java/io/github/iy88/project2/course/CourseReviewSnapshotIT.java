package io.github.iy88.project2.course;

import static org.assertj.core.api.Assertions.assertThat;

import java.nio.file.Path;
import java.util.List;
import java.util.UUID;
import org.flywaydb.core.Flyway;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.condition.EnabledIfSystemProperty;
import org.springframework.context.annotation.AnnotationConfigApplicationContext;
import org.springframework.jdbc.core.JdbcTemplate;

@EnabledIfSystemProperty(named = "it.dbInitEnvFile", matches = ".+")
class CourseReviewSnapshotIT {
    private static final UUID MATERIAL_ID = UUID.fromString("00000000-0000-4000-8000-0000000000a1");
    private static final UUID LOGICAL_FILE_ID = UUID.fromString("00000000-0000-4000-8000-0000000000b2");

    @Test
    void freezesSubmittedCandidateAcrossPendingRejectWithdrawAndApprove() throws Exception {
        var admin = CoursePersistenceIT.AdminSettings.load(Path.of(System.getProperty("it.dbInitEnvFile")));
        assertThat(admin.database()).isEqualTo("postgres");
        String suffix = UUID.randomUUID().toString().replace("-", "");
        String database = "sk_i02_snapshot_" + suffix;
        String ownerRole = "sk_i02_snapshot_owner_" + suffix;
        String appRole = "sk_i02_snapshot_app_" + suffix;
        String ownerPassword = UUID.randomUUID().toString();
        String appPassword = UUID.randomUUID().toString();
        var adminJdbc = new JdbcTemplate(admin.source(admin.database()));
        try {
            CoursePersistenceIT.createDatabase(adminJdbc, database, ownerRole, ownerPassword, appRole, appPassword);
            var ownerSource = admin.source(database, ownerRole, ownerPassword);
            var owner = new JdbcTemplate(ownerSource);
            new JdbcTemplate(admin.source(database)).execute("CREATE EXTENSION IF NOT EXISTS vector");
            var flyway = Flyway.configure().dataSource(ownerSource).defaultSchema("public").load();
            assertThat(flyway.migrate().migrationsExecuted).isPositive();
            assertThat(flyway.migrate().migrationsExecuted).isZero();
            assertThat(owner.queryForObject("""
                    SELECT count(*) FROM information_schema.columns
                    WHERE table_schema = 'public' AND table_name = 'course_review_request'
                      AND column_name = 'candidate_content_id'
                    """, Integer.class)).isEqualTo(1);
            CoursePersistenceIT.seedRuntimeState(owner);
            CoursePersistenceIT.grantApplicationAccess(owner, appRole);
            var appSource = admin.source(database, appRole, appPassword);
            try (var context = CoursePersistenceIT.context(appSource)) {
                runSnapshotFlow(context.getBean(CourseAuthoringService.class),
                        context.getBean(CourseReviewService.class), new JdbcTemplate(appSource));
            }
        } finally {
            CoursePersistenceIT.dropDatabase(adminJdbc, database, ownerRole, appRole);
        }
    }

    private static void runSnapshotFlow(CourseAuthoringService authoring, CourseReviewService reviews,
            JdbcTemplate jdbc) {
        var teacher = new CourseSupport.Actor(UUID.randomUUID(), "TEACHER", false);
        var admin = new CourseSupport.Actor(UUID.randomUUID(), "ADMIN", true);
        var draft = createDraft(authoring, teacher);
        var submitted = reviews.submit(teacher, draft.courseId(),
                new CourseReviewService.Submission("FIRST_PUBLISH", draft.revision(), "待审"));
        var pending = reviews.detail(submitted.requestId());
        UUID candidateId = frozenCandidateId(jdbc, submitted.requestId());
        assertThat(candidateId).isNotNull();
        assertFrozenCandidate(pending, draft);
        reviews.decide(admin, submitted.requestId(),
                new CourseReviewService.Decision("REJECT", null, "请修改", false, null));
        var rejected = reviews.detail(submitted.requestId());
        assertThat(rejected.request().status()).isEqualTo("REJECTED");
        assertSnapshotUnchanged(rejected, pending, candidateId, jdbc, submitted.requestId());
        verifyWithdrawAndApprove(reviews, jdbc, teacher, admin, draft);
    }

    private static void verifyWithdrawAndApprove(CourseReviewService reviews, JdbcTemplate jdbc,
            CourseSupport.Actor teacher, CourseSupport.Actor admin, DraftFixture draft) {
        var withdrawnRequest = reviews.submit(teacher, draft.courseId(),
                new CourseReviewService.Submission("FIRST_PUBLISH", draft.revision(), "撤回"));
        var beforeWithdraw = reviews.detail(withdrawnRequest.requestId());
        UUID withdrawnCandidate = frozenCandidateId(jdbc, withdrawnRequest.requestId());
        assertFrozenCandidate(beforeWithdraw, draft);
        reviews.withdraw(teacher, withdrawnRequest.requestId());
        var withdrawn = reviews.detail(withdrawnRequest.requestId());
        assertThat(withdrawn.request().status()).isEqualTo("WITHDRAWN");
        assertSnapshotUnchanged(withdrawn, beforeWithdraw, withdrawnCandidate, jdbc, withdrawnRequest.requestId());
        var approvedRequest = reviews.submit(teacher, draft.courseId(),
                new CourseReviewService.Submission("FIRST_PUBLISH", draft.revision(), "通过"));
        UUID frozenCandidate = frozenCandidateId(jdbc, approvedRequest.requestId());
        var approved = reviews.decide(admin, approvedRequest.requestId(),
                new CourseReviewService.Decision("APPROVE", null, null, false, null));
        assertThat(approved.publishedContentId()).isEqualTo(frozenCandidate);
        var approvedDetail = reviews.detail(approvedRequest.requestId());
        assertThat(approvedDetail.candidate()).isNotNull();
        assertThat(approvedDetail.candidate().content().name()).isEqualTo("冻结候选测试二");
        assertThat(frozenCandidateId(jdbc, approvedRequest.requestId())).isEqualTo(frozenCandidate);
    }

    private static DraftFixture createDraft(CourseAuthoringService authoring, CourseSupport.Actor teacher) {
        UUID courseId = authoring.create(teacher,
                new CourseAuthoringService.CreateRequest("冻结候选测试", "课程简介")).courseId();
        assertThat(authoring.saveMetadata(teacher, courseId,
                new CourseAuthoringService.MetadataRequest("冻结候选测试二", "修订简介", 0)).draftRevision())
                .isEqualTo(1);
        var structure = authoring.saveStructure(teacher, courseId,
                new CourseAuthoringService.StructureRequest(1, List.of(new CourseAuthoringService.ChapterInput(
                        null, 0, "第一章",
                        List.of(new CourseAuthoringService.SectionInput(null, 0, "第一节"))))));
        UUID sectionId = structure.chapters().getFirst().sections().getFirst().sectionId();
        assertThat(authoring.saveBindings(teacher, courseId, new CourseAuthoringService.BindingsRequest(2,
                List.of(new CourseAuthoringService.BindingInput("SECTION", sectionId, MATERIAL_ID))))
                .draftRevision()).isEqualTo(3);
        UUID referenceId = UUID.randomUUID();
        String body = "正文 ::material{ref=\"" + referenceId + "\"}";
        var saved = authoring.saveSectionBody(teacher, courseId, sectionId,
                new CourseAuthoringService.BodyRequest(3, body,
                        List.of(new CourseAuthoringService.ReferenceInput(referenceId, LOGICAL_FILE_ID, "PDF"))));
        assertThat(saved.draftRevision()).isEqualTo(4);
        return new DraftFixture(courseId, 4, body);
    }

    private static void assertFrozenCandidate(CourseViews.FrozenReviewDetails detail, DraftFixture draft) {
        assertThat(detail.candidate()).isNotNull();
        assertThat(detail.candidate().content().name()).isEqualTo("冻结候选测试二");
        assertThat(detail.candidate().content().sections()).singleElement()
                .satisfies(section -> assertThat(section.bodyMarkdown()).isEqualTo(draft.body()));
    }

    private static void assertSnapshotUnchanged(CourseViews.FrozenReviewDetails current,
            CourseViews.FrozenReviewDetails original, UUID candidateId, JdbcTemplate jdbc, UUID requestId) {
        assertThat(current.candidate()).isNotNull();
        assertThat(current.candidate().content()).isEqualTo(original.candidate().content());
        assertThat(current.candidate().bindings()).isEqualTo(original.candidate().bindings());
        assertThat(current.taxonomy()).isEqualTo(original.taxonomy());
        assertThat(frozenCandidateId(jdbc, requestId)).isEqualTo(candidateId);
    }

    private static UUID frozenCandidateId(JdbcTemplate jdbc, UUID requestId) {
        return jdbc.queryForObject(
                "SELECT candidate_content_id FROM public.course_review_request WHERE id = ?", UUID.class,
                requestId);
    }

    private record DraftFixture(UUID courseId, long revision, String body) { }
}
