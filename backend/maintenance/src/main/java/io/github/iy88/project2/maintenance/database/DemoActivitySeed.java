package io.github.iy88.project2.maintenance.database;

import io.github.iy88.project2.contracts.semantic.SemanticEventOutbox;

import java.time.Instant;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.List;
import java.util.Locale;
import java.util.Objects;
import java.util.UUID;

final class DemoActivitySeed {
    private static final String NO_MAINTAINER = "NO_ELIGIBLE_MAINTAINER";

    private DemoActivitySeed() { }

    static void seed(DemoContext ctx, SemanticEventOutbox semanticEvents) {
        DemoContext.CourseRef main = ctx.courses.get("probability");
        DemoContext.CourseRef software = ctx.courses.get("software");
        DemoContext.CourseRef vision = ctx.courses.get("vision");
        UUID mainContent = main.contentIds().get("c0");
        UUID softwareContent = software.contentIds().get("c0");
        UUID visionContent = vision.contentIds().get("c0");
        List<UUID> mainSections = List.of(main.chapters().getFirst().sectionIds().getFirst(),
                main.chapters().getFirst().sectionIds().get(1), main.chapters().get(3).sectionIds().getFirst(),
                main.chapters().get(4).sectionIds().get(2));
        UUID mainChapter1 = main.chapters().get(3).chapterId();
        UUID mainSection0 = main.chapters().get(3).sectionIds().getFirst();
        UUID softwareChapter0 = software.chapters().get(0).chapterId();
        UUID softwareSection0 = software.chapters().get(0).sectionIds().getFirst();
        UUID visionSection0 = vision.chapters().get(0).sectionIds().getFirst();

        insertVisit(ctx, semanticEvents, "field5", software.courseId(), softwareContent, null);
        insertVisit(ctx, semanticEvents, "field5", software.courseId(), softwareContent, softwareSection0);

        new FeedbackBuilder(ctx, "feedback:software-course-field5", "field5", "COURSE", software.courseId(),
                software.courseId(), softwareContent, "软件工程", null, "course_metadata",
                "预约过程中取消和逾期归还都是异常流程吗？能用同一个验收条件吗？", List.of(), List.of())
                .submit("field0", ctx.next())
                .requestTransfer("field0", "请由负责本节数据复核的老师补充说明。", ctx.next())
                .reassign("dean", "field1", "由复核人统一核对记录与题意。", ctx.next())
                .accept("field1", ctx.next())
                .conclude("field1", "取消和逾期归还需要分别验收。",
                        "前者要求尚未领取并释放时段，后者要记录实还时间并结清逾期状态。", false, ctx.next())
                .insert();
        new FeedbackBuilder(ctx, "feedback:software-chapter-field6", "field6", "CHAPTER", softwareChapter0,
                software.courseId(), softwareContent, "软件过程与配置管理", null, "chapter_metadata",
                "能否在第一章的导读中标出每种过程模型的交付边界？", List.of(), List.of())
                .submit("field0", ctx.next())
                .requestTransfer("field0", "请由负责本节数据复核的老师补充说明。", ctx.next())
                .insert();
        new FeedbackBuilder(ctx, "feedback:software-section-field7", "field7", "SECTION", softwareSection0,
                software.courseId(), softwareContent, "瀑布、增量与演化模型", null, "section_content",
                "如果先做出一套不能上线的交互原型，它算第一个交付增量吗？", List.of(), List.of())
                .submit("field0", ctx.next())
                .requestTransfer("field0", "请由负责本节数据复核的老师补充说明。", ctx.next())
                .takeOver("dean", "由复核人统一核对记录与题意。", ctx.next())
                .accept("dean", ctx.next())
                .insert();

        int feedSeq = 0;
        for (int index = 0; index < 4; index++) {
            String student = "field" + (index + 5);
            int sectionCount = 4 - index;
            insertVisit(ctx, semanticEvents, student, main.courseId(), mainContent, null);
            for (int sectionIndex = 0; sectionIndex < sectionCount; sectionIndex++) {
                UUID sectionId = mainSections.get(sectionIndex);
                insertVisit(ctx, semanticEvents, student, main.courseId(), mainContent, sectionId);
                for (DemoContext.ReferenceRef reference : main.referencesBySection().get(sectionId)) {
                    feedSeq++;
                    insertDirectMaterialOpen(ctx, ctx.id("material-open:" + student + ":"
                                    + reference.referenceId()), ctx.id("visit:open:" + student + ":"
                                    + reference.referenceId()), ctx.account(student).id(),
                            ctx.account(student).roleUpper(),
                            ctx.materials.get(reference.materialKey()), feedSeq,
                            ctx.next());
                }
            }
        }
        ctx.jdbc.update("UPDATE public.material_open_feed_head SET last_seq = GREATEST(last_seq, ?) "
                + "WHERE id = 1", (long) feedSeq);
        ctx.jdbc.update("""
                UPDATE public.material_open_projection_checkpoint
                SET material_open_feed_cursor = ?, updated_at = ?
                WHERE checkpoint_id = 1
                  AND CASE WHEN material_open_feed_cursor ~ '^[0-9]+$'
                           THEN CAST(material_open_feed_cursor AS bigint) < ?
                           ELSE true END
                """, Long.toString(feedSeq), DemoContext.ts(ctx.next()), (long) feedSeq);

        readSections(ctx, semanticEvents, "student", "j2ee", 2);
        readSections(ctx, semanticEvents, "student", "software", 3);
        readSections(ctx, semanticEvents, "student", "automata", 2);
        readSections(ctx, semanticEvents, "field6", "cpp", 3);
        readSections(ctx, semanticEvents, "field6", "software", 2);
        readSections(ctx, semanticEvents, "field7", "learning", 3);
        readSections(ctx, semanticEvents, "field7", "vision", 2);

        DemoPracticeSeed.seed(ctx, semanticEvents);
        seedFeedback(ctx, main, mainContent, mainChapter1, mainSection0, vision, visionContent, visionSection0);
    }

    private static void readSections(DemoContext ctx, SemanticEventOutbox semanticEvents, String student,
            String key, int count) {
        DemoContext.CourseRef course = ctx.courses.get(key);
        UUID contentId = course.contentIds().get("c0");
        insertVisit(ctx, semanticEvents, student, course.courseId(), contentId, null);
        for (UUID section : course.chapters().getFirst().sectionIds().subList(0, count)) {
            insertVisit(ctx, semanticEvents, student, course.courseId(), contentId, section);
        }
    }

    private static void seedFeedback(DemoContext ctx, DemoContext.CourseRef main, UUID mainContent,
            UUID mainChapter1, UUID mainSection0, DemoContext.CourseRef vision, UUID visionContent, UUID visionSection0) {
        DemoContext.MaterialRef fieldV1 = ctx.materials.get("field.docx");
        DemoContext.MaterialRef fieldV2 = ctx.materials.get("corrected.docx");
        DemoContext.MaterialRef observations = ctx.materials.get("observations.xlsx");
        DemoContext.MaterialRef curve = ctx.materials.get("curve.png");
        DemoContext.MaterialRef guide = ctx.materials.get("guide.pdf");

        new FeedbackBuilder(ctx, "feedback:main-course-student", "student", "COURSE", main.courseId(),
                main.courseId(), mainContent, "概率论基础", null, "course_metadata",
                "配对案例里的 4.8 ℃ 是地面温度还是空气温度？可以标明观测高度吗？", List.of(), List.of())
                .submit("field0", ctx.next())
                .accept("field0", ctx.next())
                .conclude("field0", "这里指距地面 1.5 米处的空气温度。",
                        "三支温度计在相同高度通风遮阳，广场和林下的读数分别为 36.4 ℃ 和 31.6 ℃。",
                        false, ctx.next())
                .insert();
        new FeedbackBuilder(ctx, "feedback:main-chapter-field6", "field6", "CHAPTER", mainChapter1,
                main.courseId(), mainContent, "均值、方差与多维特征", null, "chapter_metadata",
                "第四章的导读能否注明配对差的方差与协方差的关系？", List.of(), List.of())
                .submit("field0", ctx.next())
                .accept("field0", ctx.next())
                .insert();
        new FeedbackBuilder(ctx, "feedback:main-chapter-field7", "field7", "CHAPTER", mainChapter1,
                main.courseId(), mainContent, "均值、方差与多维特征", null, "chapter_metadata",
                "条件方差和回归树的关系是否也能画成一张分组示意图？", List.of(), List.of())
                .submit("field0", ctx.next())
                .insert();
        List<RelatedSpec> mainSectionRelated = List.of(
                new RelatedSpec(observations.materialId(), observations.versionId()),
                new RelatedSpec(curve.materialId(), curve.versionId()));
        new FeedbackBuilder(ctx, "feedback:main-section-field6", "field6", "SECTION", mainSection0,
                main.courseId(), mainContent, "数学期望与平方损失", null, "section_content",
                "如果有一次洒水车经过，计算温差时要不要去掉这次观测？", mainSectionRelated,
                mainSectionRelated)
                .submit("field0", ctx.next())
                .accept("field0", ctx.next())
                .conclude("field0", "先保留全部六次读数，逐一计算差值。",
                        "先做同一时刻的组间比较，再复核峰值。", false, ctx.next())
                .dispute("field6", "答复给出了计算方法，但没有解释如何判定异常观测，希望再核对原始记录。",
                        ctx.next())
                .insert();
        new FeedbackBuilder(ctx, "feedback:main-section-field5", "field5", "SECTION", mainSection0,
                main.courseId(), mainContent, "数学期望与平方损失", null, "section_content",
                "换用水岸作参照时，为什么 14 时差值只有 3.3 ℃？", mainSectionRelated, mainSectionRelated)
                .submit("field0", ctx.next())
                .accept("field0", ctx.next())
                .conclude("field0", "水岸读数高于林下，所以温差缩小。",
                        "广场 36.4 ℃ 减去水岸 33.1 ℃，得 3.3 ℃。", false, ctx.next())
                .insert();
        new FeedbackBuilder(ctx, "feedback:main-material-curve-field7", "field7", "MATERIAL",
                curve.versionId(), null, null, curve.name(), curve.fileId(), "material_content",
                "曲线图用英文标记点位，能否给出 A、B、C 的中文图例？", List.of(),
                List.of(new RelatedSpec(curve.materialId(), curve.versionId())))
                .submit("field0", ctx.next())
                .accept("field0", ctx.next())
                .conclude("field0", "A 是广场，B 是林下，C 是水岸。",
                        "第一章的样带示意图与曲线图使用相同字母及配色。", false, ctx.next())
                .insert();
        new FeedbackBuilder(ctx, "feedback:main-material-guide-field8", "field8", "MATERIAL",
                guide.versionId(), null, null, guide.name(), guide.fileId(), "material_content",
                "讲义中的模拟数据是否也可以用于比较不同季节？", List.of(),
                List.of(new RelatedSpec(guide.materialId(), guide.versionId())))
                .submit("field0", ctx.next())
                .requestTransfer("field0", "请由负责本节数据复核的老师补充说明。", ctx.next())
                .insert();
        FeedbackBuilder fieldRevision = new FeedbackBuilder(ctx, "feedback:main-material-field-field5",
                "field5", "MATERIAL", fieldV1.versionId(), null, null, fieldV1.name(), fieldV1.fileId(),
                "material_content", "记录单里没有填写校准偏差的位置，能否增加基准读数、偏差和复核人？",
                List.of(), List.of(new RelatedSpec(fieldV1.materialId(), fieldV1.versionId())))
                .submit("field0", ctx.next())
                .accept("field0", ctx.next())
                .conclude("field0", "接受建议，将在记录单中加入专门的复核栏。",
                        "偏差需要与仪器编号一起保存，方便复算校正值。", true, ctx.next());
        fieldRevision.insert();
        ctx.insert("""
                INSERT INTO public.material_feedback_revision (
                    candidate_version_id, feedback_id, material_id, submission_order
                ) VALUES (?, ?, ?, 1)
                ON CONFLICT DO NOTHING
                """, fieldV2.versionId(), fieldRevision.id(), fieldV1.materialId());
        FeedbackBuilder fallbackFeedback = new FeedbackBuilder(ctx, "feedback:vision-section-field8", "field8",
                "SECTION", visionSection0,
                vision.courseId(), visionContent, "采样、量化与灰度刻度", null, "section_content",
                "灰度级从 256 降为 16 之后，量化误差始终小于半个量化间隔吗？", List.of(), List.of());
        Instant submittedAt = ctx.next();
        Instant removedAt = ctx.next();
        fallbackFeedback.submit("field0", submittedAt);
        ctx.insert("""
                INSERT INTO public.course_maintainer_event (
                    id, course_id, account_id, change_type, actor_id, actor_role, occurred_at
                ) VALUES (?, ?, ?, 'ADMIN_REVOKED', ?, 'ADMIN', ?)
                ON CONFLICT DO NOTHING
                """, ctx.id("maintainer-event:" + vision.courseId() + ":" + ctx.account("field0").id()
                        + ":ADMIN_REVOKED"), vision.courseId(), ctx.account("field0").id(),
                ctx.account("dean").id(), DemoContext.ts(removedAt));
        ctx.jdbc.update("DELETE FROM public.course_maintainer WHERE course_id = ? AND account_id = ?",
                vision.courseId(), ctx.account("field0").id());
        fallbackFeedback.fallbackIneligible("field0", removedAt).insert();
    }

    private static void insertVisit(DemoContext ctx, SemanticEventOutbox semanticEvents, String studentKey,
            UUID courseId, UUID contentId, UUID sectionId) {
        String target = sectionId == null ? "home" : sectionId.toString();
        String key = "learning:" + studentKey + ":" + contentId + ":" + target;
        UUID eventId = ctx.id("learning-event:" + key);
        UUID accountId = ctx.account(studentKey).id();
        Instant occurredAt = ctx.next();
        int inserted = ctx.insert("""
                INSERT INTO public.learning_visit (
                    event_id, account_id, course_id, content_id, section_id, visit_id, actor_role,
                    counts_as_student, occurred_at
                ) VALUES (?, ?, ?, ?, ?, ?, 'STUDENT', true, ?)
                ON CONFLICT DO NOTHING
                """, eventId, accountId, courseId, contentId, sectionId, ctx.id("visit:" + key), DemoContext.ts(occurredAt));
        if (inserted == 1 && sectionId != null) {
            semanticEvents.learningConfirmed(accountId, eventId.toString(), occurredAt);
        }
    }

    private static void insertDirectMaterialOpen(DemoContext ctx, UUID eventId, UUID visitId, UUID actorId,
            String actorRole, DemoContext.MaterialRef material, int feedSeq, Instant occurredAt) {
        String digest = DemoContext.sha256Hex(material.materialId() + ":" + material.versionId() + ":"
                + material.fileId() + ":DIRECT_LINK");
        ctx.insert("""
                INSERT INTO public.material_open_fact (
                    event_id, visit_id, actor_id, actor_role_snapshot, counts_as_student, occurred_at,
                    material_id, material_version_id, file_id, source, course_id, content_id, section_id,
                    feed_seq, target_digest
                ) VALUES (?, ?, ?, ?, true, ?, ?, ?, ?, 'DIRECT_LINK', NULL, NULL, NULL, ?, ?)
                ON CONFLICT DO NOTHING
                """, eventId, visitId, actorId, actorRole, DemoContext.ts(occurredAt), material.materialId(),
                material.versionId(), material.fileId(), (long) feedSeq, digest);
        ctx.insert("""
                INSERT INTO public.material_open_projection (
                    event_id, account_id, counts_as_student, occurred_at, material_id, course_id,
                    section_id, source
                ) VALUES (?, ?, true, ?, ?, NULL, NULL, 'DIRECT_LINK')
                ON CONFLICT DO NOTHING
                """, eventId, actorId, DemoContext.ts(occurredAt), material.materialId());
    }

    private record RelatedSpec(UUID materialId, UUID materialVersionId) { }

    private static final class FeedbackBuilder {
        private final DemoContext ctx;
        private final String key;
        private final UUID id;
        private final String submitterKey;
        private final UUID submitterId;
        private final String submitterName;
        private final String submitterRole;
        private final String targetType;
        private final UUID targetId;
        private final UUID courseId;
        private final UUID contentId;
        private final String targetLabel;
        private final UUID targetFileId;
        private final String typeWire;
        private final String typeUpper;
        private final String description;
        private final List<RelatedSpec> authorizedRelated;
        private final List<RelatedSpec> inputRelated;
        private final List<EventSpec> events = new ArrayList<>();
        private final List<TransferSpec> transferSpecs = new ArrayList<>();
        private String stage = "PENDING";
        private long revision;
        private String assigneeKey;
        private String assigneeName;
        private String assigneeRole;
        private String initialAssigneeKey;
        private String initialAssigneeName;
        private String initialAssigneeRole;
        private String transferReason;
        private String concludedByKey;
        private String concludedByName;
        private String concludedByRole;
        private String conclusionResult;
        private String conclusionBasis;
        private boolean conclusionNeedRevision;
        private Instant concludedAt;
        private Instant acceptedAt;
        private Instant submittedAt;
        private Instant updatedAt;
        private int transferSeq;

        FeedbackBuilder(DemoContext ctx, String key, String submitterKey, String targetType, UUID targetId,
                UUID courseId, UUID contentId, String targetLabel, UUID targetFileId, String typeWire,
                String description, List<RelatedSpec> inputRelated, List<RelatedSpec> authorizedRelated) {
            this.ctx = ctx;
            this.key = key;
            this.id = ctx.id(key);
            this.submitterKey = submitterKey;
            this.submitterId = ctx.account(submitterKey).id();
            this.submitterName = ctx.account(submitterKey).name();
            this.submitterRole = ctx.account(submitterKey).roleLower();
            this.targetType = targetType;
            this.targetId = targetId;
            this.courseId = courseId;
            this.contentId = contentId;
            this.targetLabel = targetLabel;
            this.targetFileId = targetFileId;
            this.typeWire = typeWire;
            this.typeUpper = typeWire.toUpperCase(Locale.ROOT);
            this.description = description.strip();
            this.inputRelated = List.copyOf(inputRelated);
            this.authorizedRelated = List.copyOf(authorizedRelated);
        }

        UUID id() {
            return id;
        }

        FeedbackBuilder submit(String initialKey, Instant time) {
            this.initialAssigneeKey = initialKey;
            this.initialAssigneeName = ctx.account(initialKey).name();
            this.initialAssigneeRole = ctx.account(initialKey).roleLower();
            this.assigneeKey = initialKey;
            this.assigneeName = initialAssigneeName;
            this.assigneeRole = initialAssigneeRole;
            this.revision = 1;
            this.submittedAt = time;
            this.updatedAt = time;
            addEvent("SUBMITTED", submitterId, submitterName, submitterRole, null, "PENDING", null,
                    revision, time);
            return this;
        }

        FeedbackBuilder requestTransfer(String actorKey, String reason, Instant time) {
            requireAssignee(actorKey);
            UUID actorId = ctx.account(actorKey).id();
            String actorName = ctx.account(actorKey).name();
            String actorRole = ctx.account(actorKey).roleLower();
            UUID transferId = ctx.id(key + ":transfer:" + transferSeq++);
            transferSpecs.add(new TransferSpec(transferId, actorId, actorName, actorRole, reason, time,
                    null, null, null));
            revision++;
            updatedAt = time;
            String fromStage = stage;
            addEvent("TRANSFER_REQUESTED", actorId, actorName, actorRole, fromStage, stage, reason,
                    revision, time);
            ctx.notify("FEEDBACK", id, "assignment:" + revision, "FEEDBACK_TRANSFER_REQUESTED", time,
                    ctx.activeAdministratorIds(), null);
            return this;
        }

        FeedbackBuilder reassign(String adminKey, String newAssigneeKey, String reason, Instant time) {
            UUID adminId = ctx.account(adminKey).id();
            closeTransfers(adminId, "REASSIGNED", time);
            String previous = assigneeKey;
            assigneeKey = newAssigneeKey;
            assigneeName = ctx.account(newAssigneeKey).name();
            assigneeRole = ctx.account(newAssigneeKey).roleLower();
            transferReason = reason;
            revision++;
            updatedAt = time;
            String fromStage = stage;
            addEvent("ASSIGNED", ctx.account(newAssigneeKey).id(), assigneeName, assigneeRole, fromStage,
                    stage, reason, revision, time);
            if (!Objects.equals(previous, newAssigneeKey)) {
                ctx.notify("FEEDBACK", id, "assignment:" + revision, "FEEDBACK_ASSIGNED", time,
                        List.of(ctx.account(newAssigneeKey).id()), null);
            }
            return this;
        }

        FeedbackBuilder takeOver(String adminKey, String reason, Instant time) {
            UUID adminId = ctx.account(adminKey).id();
            closeTransfers(adminId, "TAKEN_OVER", time);
            String previous = assigneeKey;
            assigneeKey = adminKey;
            assigneeName = ctx.account(adminKey).name();
            assigneeRole = ctx.account(adminKey).roleLower();
            transferReason = reason;
            revision++;
            updatedAt = time;
            String fromStage = stage;
            addEvent("ASSIGNED", adminId, assigneeName, assigneeRole, fromStage, stage, reason, revision,
                    time);
            if (!Objects.equals(previous, adminKey)) {
                ctx.notify("FEEDBACK", id, "assignment:" + revision, "FEEDBACK_ASSIGNED", time,
                        List.of(adminId), null);
            }
            return this;
        }

        FeedbackBuilder accept(String actorKey, Instant time) {
            requireAssignee(actorKey);
            String fromStage = stage;
            stage = "IN_PROGRESS";
            acceptedAt = time;
            revision++;
            updatedAt = time;
            addEvent("ACCEPTED", ctx.account(actorKey).id(), assigneeName, assigneeRole, fromStage, stage,
                    null, revision, time);
            return this;
        }

        FeedbackBuilder conclude(String actorKey, String result, String basis, boolean needRevision,
                Instant time) {
            requireAssignee(actorKey);
            String fromStage = stage;
            stage = "REPLIED";
            conclusionResult = result;
            conclusionBasis = basis;
            conclusionNeedRevision = needRevision;
            concludedByKey = actorKey;
            concludedByName = ctx.account(actorKey).name();
            concludedByRole = ctx.account(actorKey).roleLower();
            concludedAt = time;
            revision++;
            updatedAt = time;
            addEvent("CONCLUDED", ctx.account(actorKey).id(), concludedByName, concludedByRole, fromStage,
                    stage, null, revision, time);
            ctx.notify("FEEDBACK", id, "conclusion:" + revision, "FEEDBACK_REPLIED", time,
                    List.of(submitterId), null);
            return this;
        }

        FeedbackBuilder dispute(String submitter, String reason, Instant time) {
            if (!submitter.equals(submitterKey)) {
                throw new IllegalStateException("Only the submitter can dispute");
            }
            String fromStage = stage;
            stage = "IN_PROGRESS";
            assigneeKey = null;
            assigneeName = null;
            assigneeRole = null;
            transferReason = "DISPUTE_ESCALATED";
            revision++;
            updatedAt = time;
            addEvent("DISPUTED", submitterId, submitterName, submitterRole, fromStage, stage, reason,
                    revision, time);
            ctx.notify("FEEDBACK", id, "dispute:" + revision, "FEEDBACK_DISPUTED", time,
                    ctx.activeAdministratorIds(), null);
            return this;
        }

        FeedbackBuilder fallbackIneligible(String previousKey, Instant time) {
            if (!previousKey.equals(assigneeKey)) {
                throw new IllegalStateException("Unexpected feedback assignee");
            }
            String previousName = assigneeName;
            String previousRole = assigneeRole;
            UUID previousId = ctx.account(previousKey).id();
            assigneeKey = null;
            assigneeName = null;
            assigneeRole = null;
            transferReason = NO_MAINTAINER;
            revision++;
            updatedAt = time;
            addEvent("ASSIGNED", previousId, previousName, previousRole, stage, stage, NO_MAINTAINER,
                    revision, time);
            ctx.notify("FEEDBACK", id, "assignment:" + revision, "FEEDBACK_ADMIN_FALLBACK", time,
                    ctx.activeAdministratorIds(), null);
            return this;
        }

        void insert() {
            String fingerprint = fingerprint();
            String payloadHash = payloadHash();
            UUID initialId = ctx.account(initialAssigneeKey).id();
            UUID assigneeId = assigneeKey == null ? null : ctx.account(assigneeKey).id();
            UUID concludedId = concludedByKey == null ? null : ctx.account(concludedByKey).id();
            ctx.insert("""
                    INSERT INTO public.feedback (
                        feedback_id, submitter_id, target_type, target_id, target_course_id,
                        target_content_id, target_label, target_file_id, feedback_type,
                        feedback_description, feedback_stage, feedback_revision, assignee_id,
                        assignee_name, assignee_role, transfer_reason, initial_assignee_id,
                        initial_assignee_name, initial_assignee_role, initial_transfer_reason,
                        concluded_by_id, concluded_by_name, concluded_by_role, conclusion_result,
                        conclusion_basis, conclusion_need_revision, concluded_at, accepted_at,
                        evidence_fingerprint, submission_idempotency_key, submission_payload_hash,
                        submitted_at, updated_at
                    ) VALUES (?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, NULL, ?, ?, ?, ?,
                        ?, ?, ?, ?, ?, ?, ?, ?, ?)
                    ON CONFLICT DO NOTHING
                    """, id, submitterId, targetType, targetId, courseId, contentId, targetLabel,
                    targetFileId, typeUpper, description, stage, revision, assigneeId, assigneeName,
                    assigneeRole, transferReason, initialId, initialAssigneeName, initialAssigneeRole,
                    concludedId, concludedByName, concludedByRole, conclusionResult, conclusionBasis,
                    concludedAt != null && conclusionNeedRevision, concludedAt == null ? null
                            : DemoContext.ts(concludedAt),
                    acceptedAt == null ? null : DemoContext.ts(acceptedAt), fingerprint,
                    ctx.id(key + ":idempotency").toString(), payloadHash, DemoContext.ts(submittedAt),
                    DemoContext.ts(updatedAt));
            List<RelatedSpec> sorted = new ArrayList<>(authorizedRelated);
            sorted.sort(Comparator.comparing(RelatedSpec::materialId).thenComparing(RelatedSpec::materialVersionId));
            List<RelatedSpec> unique = new ArrayList<>();
            for (RelatedSpec spec : sorted) {
                boolean seen = unique.stream().anyMatch(existing -> existing.materialId().equals(spec.materialId()));
                if (!seen) {
                    unique.add(spec);
                }
            }
            for (RelatedSpec related : unique) {
                ctx.insert("""
                        INSERT INTO public.feedback_related_material (
                            related_material_id, feedback_id, material_id, material_version_id
                        ) VALUES (?, ?, ?, ?)
                        ON CONFLICT DO NOTHING
                        """, ctx.id(key + ":related:" + related.materialId()), id, related.materialId(),
                        related.materialVersionId());
            }
            int eventSeq = 0;
            for (EventSpec event : events) {
                eventSeq++;
                ctx.insert("""
                        INSERT INTO public.feedback_event (
                            event_id, feedback_id, event_type, actor_id, actor_name, actor_role,
                            from_stage, to_stage, event_note, event_revision, occurred_at
                        ) VALUES (?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?)
                        ON CONFLICT DO NOTHING
                        """, ctx.id(key + ":event:" + eventSeq), id, event.eventType(), event.actorId(),
                        event.actorName(), event.actorRole(), event.fromStage(), event.toStage(),
                        event.note(), event.revision(), DemoContext.ts(event.occurredAt()));
            }
            for (TransferSpec transfer : transferSpecs) {
                ctx.insert("""
                        INSERT INTO public.feedback_transfer_request (
                            request_id, feedback_id, requested_by, requested_by_name, requested_by_role,
                            request_reason, requested_at, closed_at, closed_by, close_outcome
                        ) VALUES (?, ?, ?, ?, ?, ?, ?, ?, ?, ?)
                        ON CONFLICT DO NOTHING
                        """, transfer.id(), id, transfer.requestedById(), transfer.requestedByName(),
                        transfer.requestedByRole(), transfer.reason(), DemoContext.ts(transfer.requestedAt()),
                        transfer.closedAt() == null ? null : DemoContext.ts(transfer.closedAt()),
                        transfer.closedBy(), transfer.closeOutcome());
            }
        }

        private void closeTransfers(UUID actorId, String outcome, Instant time) {
            for (int index = 0; index < transferSpecs.size(); index++) {
                TransferSpec transfer = transferSpecs.get(index);
                if (transfer.closedAt() == null) {
                    transferSpecs.set(index, new TransferSpec(transfer.id(), transfer.requestedById(),
                            transfer.requestedByName(), transfer.requestedByRole(), transfer.reason(),
                            transfer.requestedAt(), time, actorId, outcome));
                }
            }
        }

        private void requireAssignee(String actorKey) {
            if (assigneeKey == null || !assigneeKey.equals(actorKey)) {
                throw new IllegalStateException("Account is not the feedback assignee");
            }
        }

        private void addEvent(String type, UUID actorId, String actorName, String actorRole,
                String fromStage, String toStage, String note, long eventRevision, Instant occurredAt) {
            events.add(new EventSpec(type, actorId, actorName, actorRole, fromStage, toStage, note,
                    eventRevision, occurredAt));
        }

        private String fingerprint() {
            List<RelatedSpec> sorted = new ArrayList<>(authorizedRelated);
            sorted.sort(Comparator.comparing(RelatedSpec::materialId).thenComparing(RelatedSpec::materialVersionId));
            List<RelatedSpec> unique = new ArrayList<>();
            for (RelatedSpec spec : sorted) {
                boolean seen = unique.stream().anyMatch(existing -> existing.materialId().equals(spec.materialId()));
                if (!seen) {
                    unique.add(spec);
                }
            }
            String materialScope = unique.stream()
                    .map(spec -> spec.materialId() + ":" + spec.materialVersionId())
                    .reduce("", (left, right) -> left + "|" + right);
            String raw = typeWire + "|" + targetType + "|" + targetId + "|" + String.valueOf(courseId)
                    + "|" + String.valueOf(contentId) + materialScope;
            return DemoContext.sha256Hex(raw);
        }

        private String payloadHash() {
            String materialScope = inputRelated.stream()
                    .map(spec -> spec.materialId() + ":" + spec.materialVersionId())
                    .sorted()
                    .reduce("", (left, right) -> left + "|" + right);
            UUID inputCourseId = "COURSE_METADATA".equals(typeUpper) ? null : courseId;
            String raw = typeWire + "|" + targetId + "|" + Objects.toString(inputCourseId, "") + "|"
                    + Objects.toString(contentId, "") + "|" + description + materialScope;
            return DemoContext.sha256Hex(raw);
        }
    }

    private record EventSpec(String eventType, UUID actorId, String actorName, String actorRole,
            String fromStage, String toStage, String note, long revision, Instant occurredAt) { }

    private record TransferSpec(UUID id, UUID requestedById, String requestedByName, String requestedByRole,
            String reason, Instant requestedAt, Instant closedAt, UUID closedBy, String closeOutcome) { }
}
