package io.github.iy88.project2.maintenance.database;

import com.aliyun.sdk.service.oss2.OSSClient;
import com.aliyun.sdk.service.oss2.exceptions.ServiceException;
import com.aliyun.sdk.service.oss2.models.HeadObjectRequest;
import com.aliyun.sdk.service.oss2.models.HeadObjectResult;
import com.aliyun.sdk.service.oss2.models.PutObjectRequest;
import com.aliyun.sdk.service.oss2.transport.BinaryData;
import io.github.iy88.project2.oss.OssLifecycle;
import java.io.IOException;
import java.time.Duration;
import java.time.Instant;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;

/**
 * Independent I03 teaching demo seed: owned QA conversations (success, follow-up, branch, archived),
 * real openable temporary attachments plus expired/missing attachment metadata, answer/citation
 * feedback evidence and displayable quota windows. No model or QA service is invoked; rows are
 * deterministic and inserted through JDBC inside the caller's single seed transaction.
 */
final class DemoQaSeed {
    static final String SESSION_COURSE_KEY = "qa-session:course";
    static final String SESSION_ARCHIVED_KEY = "qa-session:archived";

    static final String ATTACHMENT_PDF_KEY = "course-pdf";
    static final String ATTACHMENT_IMAGE_KEY = "course-png";
    static final String ATTACHMENT_EXPIRED_KEY = "archived-expired-pdf";
    static final String ATTACHMENT_MISSING_KEY = "archived-missing-pdf";

    static final String ATTACHMENT_PDF_FILENAME = "qa-demo-heat-island-notes.pdf";
    static final String ATTACHMENT_IMAGE_FILENAME = "qa-demo-observation-chart.png";
    static final String ATTACHMENT_EXPIRED_FILENAME = "qa-demo-expired-notice.pdf";
    static final String ATTACHMENT_MISSING_FILENAME = "qa-demo-missing-handout.pdf";

    static final String PDF_MEDIA_TYPE = "application/pdf";
    static final String PNG_MEDIA_TYPE = "image/png";
    static final String QA_EXTRACTOR_VERSION = "2";
    static final String FEEDBACK_QUEUE_REASON = "ADMIN_QUEUE";
    private DemoQaSeed() { }

    static Prepared prepare(DemoContext ctx) throws IOException {
        String prefix = ctx.external.required("OSS_PREFIX");
        if (!prefix.matches("[a-zA-Z0-9_-]+(/[a-zA-Z0-9_-]+)*")) {
            throw new IllegalArgumentException("Use a dedicated OSS prefix");
        }
        DemoModelCapture capture = DemoModelCapture.load();
        byte[] notesPdf = DemoQaAssets.readAsset("heat-island-notes.pdf");
        byte[] chartPng = DemoQaAssets.readAsset("observation-chart.png");
        byte[] expiredPdf = DemoQaAssets.readAsset("expired-notice.pdf");
        String notesChecksum = DemoContext.sha256Hex(notesPdf);
        String chartChecksum = DemoContext.sha256Hex(chartPng);
        String expiredChecksum = DemoContext.sha256Hex(expiredPdf);
        List<ExtractedUnit> pdfUnits = DemoQaAssets.extractPdfUnits(ATTACHMENT_PDF_FILENAME, notesPdf);
        DemoQaAssets.validatePng(chartPng, "observation-chart.png");
        DemoQaAssets.extractPdfUnits(ATTACHMENT_EXPIRED_FILENAME, expiredPdf);

        Instant now = ctx.now;
        List<AttachmentSpec> specs = new ArrayList<>();
        Map<String, UploadAsset> uploads = new LinkedHashMap<>();

        UUID courseSession = ctx.id(SESSION_COURSE_KEY);
        specs.add(attachmentSpec(ctx, prefix, ATTACHMENT_PDF_KEY, courseSession, ATTACHMENT_PDF_FILENAME,
                PDF_MEDIA_TYPE, notesPdf.length, notesChecksum,
                now.minus(Duration.ofMinutes(10)), null,
                false, "CONFIRMED", pdfUnits));
        specs.add(attachmentSpec(ctx, prefix, ATTACHMENT_IMAGE_KEY, courseSession, ATTACHMENT_IMAGE_FILENAME,
                PNG_MEDIA_TYPE, chartPng.length, chartChecksum,
                now.minus(Duration.ofMinutes(10)), null,
                false, "CONFIRMED",
                List.of(new ExtractedUnit("FILE_NAME", DemoQaAssets.clip("file=" + ATTACHMENT_IMAGE_FILENAME, 200),
                        ATTACHMENT_IMAGE_FILENAME))));

        UUID archivedSession = ctx.id(SESSION_ARCHIVED_KEY);
        specs.add(attachmentSpec(ctx, prefix, ATTACHMENT_EXPIRED_KEY, archivedSession,
                ATTACHMENT_EXPIRED_FILENAME, PDF_MEDIA_TYPE, expiredPdf.length, expiredChecksum,
                now.minus(Duration.ofDays(2)), now.minus(Duration.ofDays(1)),
                false, "CONFIRMED", List.of()));
        specs.add(attachmentSpec(ctx, prefix, ATTACHMENT_MISSING_KEY, archivedSession,
                ATTACHMENT_MISSING_FILENAME, PDF_MEDIA_TYPE, expiredPdf.length, expiredChecksum,
                now.minus(Duration.ofHours(3)), null,
                true, "DELETED", List.of()));

        for (AttachmentSpec spec : specs) {
            if (spec.uploaded()) {
                byte[] content = switch (spec.key()) {
                    case ATTACHMENT_PDF_KEY -> notesPdf;
                    case ATTACHMENT_IMAGE_KEY -> chartPng;
                    case ATTACHMENT_EXPIRED_KEY -> expiredPdf;
                    default -> throw new IllegalStateException("Unknown demo QA attachment: " + spec.key());
                };
                uploads.put(spec.objectKey(), new UploadAsset(spec.objectId(), spec.objectKey(),
                        spec.mediaType(), content));
            }
        }
        return new Prepared(List.copyOf(specs), List.copyOf(uploads.values()), capture);
    }

    private static AttachmentSpec attachmentSpec(DemoContext ctx, String prefix, String key, UUID sessionId,
            String filename, String mediaType, long sizeBytes, String checksum, Instant storedAt,
            Instant expiresAt, boolean missingObject, String objectState, List<ExtractedUnit> segments) {
        UUID attachmentId = ctx.id("qa-attachment:" + key);
        UUID objectId = ctx.id("qa-attachment-object:" + key);
        UUID uploadId = ctx.id("qa-attachment-upload:" + key);
        UUID extractionId = ctx.id("qa-attachment-extraction:" + key);
        String objectKey = prefix + "/qa/attachment/original/" + objectId;
        return new AttachmentSpec(key, sessionId, attachmentId, objectId, uploadId, extractionId, filename,
                mediaType, objectKey, sizeBytes, checksum, storedAt, expiresAt, missingObject, objectState,
                !missingObject, List.copyOf(segments));
    }

    static Prepared upload(DemoContext ctx, Prepared prepared) throws IOException {
        String bucket = ctx.external.verifiedBucket(ctx.external.required("OSS_QA_BUCKET"));
        List<UploadAsset> pending = new ArrayList<>();
        for (UploadAsset upload : prepared.uploads()) {
            Integer existing = ctx.jdbc.queryForObject(
                    "SELECT count(*) FROM public.qa_attachment_object WHERE id = ?", Integer.class,
                    upload.objectId());
            if (existing == null || existing == 0) {
                pending.add(upload);
            }
        }
        if (pending.isEmpty()) {
            return prepared;
        }
        Map<UUID, Instant> expiry = new LinkedHashMap<>();
        try (OSSClient client = ctx.external.openOss(bucket)) {
            for (UploadAsset upload : pending) {
                HeadObjectRequest headRequest = HeadObjectRequest.newBuilder()
                        .bucket(bucket).key(upload.objectKey()).build();
                HeadObjectResult head = findMatchingObject(client, headRequest, upload);
                if (head == null) {
                    client.putObject(PutObjectRequest.newBuilder()
                            .bucket(bucket)
                            .key(upload.objectKey())
                            .contentType(upload.mediaType())
                            .contentLength(upload.content().length)
                            .body(BinaryData.fromBytes(upload.content()))
                            .build());
                    head = client.headObject(headRequest);
                }
                expiry.put(upload.objectId(), OssLifecycle.expiration(head.expiration()));
            }
            return new Prepared(prepared.attachments().stream().map(spec ->
                    spec.withExpiry(expiry.get(spec.objectId()))).toList(), prepared.uploads(), prepared.capture());
        } catch (Exception failure) {
            throw new IOException("Cannot upload demo QA attachments", failure);
        }
    }

    private static HeadObjectResult findMatchingObject(OSSClient client, HeadObjectRequest request, UploadAsset asset) {
        try {
            var head = client.headObject(request);
            if (head == null || head.contentLength() == null
                    || head.contentLength() != asset.content().length) {
                return null;
            }
            String contentType = head.contentType();
            return contentType == null || DemoQaAssets.normalizeMediaType(contentType).equals(asset.mediaType())
                    ? head : null;
        } catch (RuntimeException failure) {
            ServiceException missing = ServiceException.asCause(failure);
            if (missing != null && missing.statusCode() == 404) {
                return null;
            }
            throw failure;
        }
    }

    static void insert(DemoContext ctx, Prepared prepared) {
        UUID ownerId = ctx.account("student").id();
        insertAttachments(ctx, prepared, ownerId);
        DemoQuotaSeed.ensureQuotaPolicy(ctx);
        prepared.capture().restore(ctx);
        seedFeedback(ctx, ownerId, conversation(ctx, SESSION_COURSE_KEY));
        seedHandoutFeedback(ctx, ownerId, conversation(ctx, "qa-session:branch"));
        seedDisputedAnswerFeedback(ctx, conversation(ctx, "qa-session:field5:course"));
    }

    private static Conversation conversation(DemoContext ctx, String key) {
        UUID session = ctx.id(key);
        // Feedback targets the original observation, even when a follow-up is active.
        record Target(UUID question, UUID answer) { }
        var target = ctx.jdbc.queryForObject("""
                SELECT q.id, a.id FROM public.qa_answer_version a
                JOIN public.qa_question_version q ON q.id = a.question_version_id
                JOIN public.qa_session s ON s.id = q.session_id
                WHERE q.session_id = ? AND (s.origin_type = 'SECTION' AND q.parent_answer_id IS NULL
                    OR s.origin_type <> 'SECTION' AND a.id = s.active_answer_id)
                """, (row, index) -> new Target(row.getObject(1, UUID.class), row.getObject(2, UUID.class)), session);
        var citations = ctx.jdbc.query("""
                SELECT citation_id, material_id FROM public.qa_citation
                WHERE answer_version_id = ? ORDER BY ordinal
                """, (row, index) -> new CitationRow(row.getObject(1, UUID.class),
                        row.getObject(2, UUID.class)), target.answer());
        return new Conversation(session, target.question(), target.answer(), citations);
    }

    private static void insertAttachments(DemoContext ctx, Prepared prepared, UUID ownerId) {
        for (AttachmentSpec spec : prepared.attachments()) {
            ctx.insert("""
                    INSERT INTO public.qa_attachment_object (
                        id, immutable_key, media_type, size_bytes, checksum, object_state, created_at
                    ) VALUES (?, ?, ?, ?, ?, ?, ?)
                    """, spec.objectId(), spec.objectKey(), spec.mediaType(), spec.sizeBytes(),
                    spec.checksum(), spec.objectState(), DemoContext.ts(spec.storedAt()));
            ctx.insert("""
                    INSERT INTO public.qa_attachment (
                        id, session_id, object_id, filename, media_type, size_bytes, stored_at, expires_at,
                        object_missing_at
                    ) VALUES (?, ?, ?, ?, ?, ?, ?, ?, ?)
                    """, spec.attachmentId(), spec.sessionId(), spec.objectId(), spec.filename(),
                    spec.mediaType(), spec.sizeBytes(), DemoContext.ts(spec.storedAt()),
                    spec.expiresAt() == null ? null : DemoContext.ts(spec.expiresAt()),
                    spec.missingObject() ? DemoContext.ts(ctx.now.minus(Duration.ofHours(1))) : null);
            UUID requestId = ctx.id("qa-attachment-request:" + spec.key());
            String specHash = DemoContext.sha256Hex(requestId + "|" + spec.filename() + "|" + spec.mediaType()
                    + "|" + spec.sizeBytes() + "|" + spec.checksum());
            ctx.insert("""
                    INSERT INTO public.qa_attachment_upload (
                        id, session_id, issuer_id, request_id, object_id, declared_size, filename, media_type,
                        checksum_algorithm, checksum, spec_hash, latest_signature_expiry, created_at,
                        confirmed_attachment_id
                    ) VALUES (?, ?, ?, ?, ?, ?, ?, ?, 'SHA-256', ?, ?, ?, ?, ?)
                    """, spec.uploadId(), spec.sessionId(), ownerId, requestId, spec.objectId(),
                    spec.sizeBytes(), spec.filename(), spec.mediaType(), spec.checksum(), specHash,
                    DemoContext.ts(spec.storedAt().plus(Duration.ofMinutes(15))),
                    DemoContext.ts(spec.storedAt()), spec.attachmentId());
            if (spec.segments().isEmpty()) {
                continue;
            }
            Instant completed = spec.storedAt().plusSeconds(1);
            ctx.insert("""
                    INSERT INTO public.qa_attachment_extraction (
                        id, attachment_id, original_checksum, extractor_version, extraction_status, attempt,
                        execution_epoch, started_at, completed_at, failure_code, retryable, created_at
                    ) VALUES (?, ?, ?, ?, 'READY', 1, NULL, ?, ?, NULL, false, ?)
                    """, spec.extractionId(), spec.attachmentId(), spec.checksum(), QA_EXTRACTOR_VERSION,
                    DemoContext.ts(spec.storedAt()), DemoContext.ts(completed), DemoContext.ts(spec.storedAt()));
            int ordinal = 0;
            for (ExtractedUnit segment : spec.segments()) {
                ctx.insert("""
                        INSERT INTO public.qa_attachment_text_segment (
                            id, extraction_id, ordinal, unit_type, unit_ref, text
                        ) VALUES (?, ?, ?, ?, ?, ?)
                        """, ctx.id("qa-attachment-segment:" + spec.key() + ":" + ordinal),
                        spec.extractionId(), ordinal, DemoQaAssets.clip(segment.unitType(), 16),
                        DemoQaAssets.clip(segment.unitRef(), 200), segment.text() == null ? "" : segment.text());
                ordinal++;
            }
            if (spec.mediaType().startsWith("image/")) {
                ctx.insert("""
                        INSERT INTO public.qa_attachment_image (
                            id, extraction_id, ordinal, unit_type, unit_ref, image_ordinal, kind, media_type,
                            checksum, object_id
                        ) VALUES (?, ?, 0, 'FILE_NAME', ?, 1, 'ORIGINAL', ?, ?, ?)
                        """, ctx.id("qa-attachment-image:" + spec.key() + ":0"), spec.extractionId(),
                        DemoQaAssets.clip("file=" + spec.filename(), 200), spec.mediaType(), spec.checksum(),
                        spec.objectId());
            }
        }
    }

    private static void seedFeedback(DemoContext ctx, UUID ownerId, Conversation conversation) {
        UUID sessionId = conversation.sessionId();
        UUID question = conversation.questionId();
        UUID answer = conversation.answerId();
        CitationRow first = conversation.citations().get(0);
        UUID firstCitation = first.citationId();
        UUID firstMaterial = first.materialId();
        UUID adminId = ctx.account("admin").id();
        String adminName = ctx.account("admin").name();
        String studentName = ctx.account("student").name();

        List<UUID> answerCitations = conversation.citationIds();
        Instant submittedAt = ctx.next();
        Instant assignedAt = ctx.next();
        Instant acceptedAt = ctx.next();
        Instant concludedAt = ctx.next();
        UUID answerFeedback = ctx.id("qa-feedback:course-answer");
        String answerDescription = "希望进一步说明配对观测中的测量条件，例如温度计距离地面的高度。";
        insertFeedback(ctx, new FeedbackRow(answerFeedback, ownerId, "ANSWER", answer, "问答回答",
                "ANSWER_ERROR", answerDescription, "REPLIED", 4, adminId, adminName, "admin",
                "由管理员核对回答证据与引用。", adminId, adminName, "admin",
                "请将温度计统一放在距地面 1.5 米处，再比较 14 时的配对读数。",
                "核对了观测表中同一时刻的 B5 和 C5 两处读数。", false,
                concludedAt, acceptedAt, question, answer, answerCitations,
                conversation.materialIds(), submittedAt, concludedAt, "demo-seed:feedback:answer"));
        insertFeedbackEvidence(ctx, answerFeedback, sessionId, question, answer, answerCitations, submittedAt);
        insertFeedbackEvent(ctx, "answer:submitted", answerFeedback, "SUBMITTED", ownerId, studentName,
                "student", null, "PENDING", null, 1, submittedAt);
        insertFeedbackEvent(ctx, "answer:assigned", answerFeedback, "ASSIGNED", adminId, adminName,
                "admin", "PENDING", "PENDING", "由管理员核对回答证据与引用。", 2, assignedAt);
        insertFeedbackEvent(ctx, "answer:accepted", answerFeedback, "ACCEPTED", adminId, adminName,
                "admin", "PENDING", "IN_PROGRESS", null, 3, acceptedAt);
        insertFeedbackEvent(ctx, "answer:concluded", answerFeedback, "CONCLUDED", adminId, adminName,
                "admin", "IN_PROGRESS", "REPLIED", null, 4, concludedAt);
        ctx.notify("FEEDBACK", answerFeedback, "assignment:2", "FEEDBACK_ASSIGNED", assignedAt,
                List.of(adminId), null);
        ctx.notify("FEEDBACK", answerFeedback, "conclusion:4", "FEEDBACK_REPLIED", concludedAt,
                List.of(ownerId), null);

        Instant citationSubmitted = ctx.next();
        UUID citationFeedback = ctx.id("qa-feedback:course-citation-guide");
        String citationDescription = "表格引用只显示气温，希望一并说明测量时刻。";
        insertFeedback(ctx, new FeedbackRow(citationFeedback, ownerId, "CITATION", firstCitation, "问答引用",
                "CITATION_ISSUE", citationDescription, "PENDING", 1, null, null, null,
                FEEDBACK_QUEUE_REASON,
                null, null, null, null, null, null, null, null, question, answer,
                List.of(firstCitation), List.of(firstMaterial), citationSubmitted, citationSubmitted,
                "demo-seed:feedback:citation-guide"));
        insertFeedbackEvidence(ctx, citationFeedback, sessionId, question, answer, List.of(firstCitation),
                citationSubmitted);
        insertFeedbackEvent(ctx, "citation-guide:submitted", citationFeedback, "SUBMITTED", ownerId,
                studentName, "student", null, "PENDING", null, 1, citationSubmitted);
    }

    private static void seedHandoutFeedback(DemoContext ctx, UUID ownerId, Conversation conversation) {
        UUID sessionId = conversation.sessionId();
        UUID question = conversation.questionId();
        UUID answer = conversation.answerId();
        UUID materialId = ctx.materials.get("guide.pdf").materialId();
        UUID citationId = conversation.citations().stream().filter(row -> row.materialId().equals(materialId))
                .map(CitationRow::citationId).findFirst().orElseThrow();
        UUID adminId = ctx.account("admin").id();
        String adminName = ctx.account("admin").name();
        String studentName = ctx.account("student").name();
        Instant handoutSubmitted = ctx.next();
        Instant handoutAssigned = ctx.next();
        Instant handoutAccepted = ctx.next();
        UUID handoutFeedback = ctx.id("qa-feedback:course-citation-handout");
        String description = "讲义引用标出了测量高度，能否同时标注遮阳和通风的要求？";
        insertFeedback(ctx, new FeedbackRow(handoutFeedback, ownerId, "CITATION", citationId, "问答引用",
                "CITATION_ISSUE", description, "IN_PROGRESS", 3, adminId, adminName, "admin",
                "管理员接手核对讲义中的测量条件。", null, null, null, null, null, null, null, handoutAccepted,
                question, answer, List.of(citationId), List.of(materialId), handoutSubmitted,
                handoutAccepted, "demo-seed:feedback:citation-handout"));
        insertFeedbackEvidence(ctx, handoutFeedback, sessionId, question, answer, List.of(citationId),
                handoutSubmitted);
        insertFeedbackEvent(ctx, "citation-handout:submitted", handoutFeedback, "SUBMITTED", ownerId,
                studentName, "student", null, "PENDING", null, 1, handoutSubmitted);
        insertFeedbackEvent(ctx, "citation-handout:assigned", handoutFeedback, "ASSIGNED", adminId,
                adminName, "admin", "PENDING", "PENDING", "管理员接手核对讲义中的测量条件。", 2, handoutAssigned);
        insertFeedbackEvent(ctx, "citation-handout:accepted", handoutFeedback, "ACCEPTED", adminId,
                adminName, "admin", "PENDING", "IN_PROGRESS", null, 3, handoutAccepted);
        ctx.notify("FEEDBACK", handoutFeedback, "assignment:2", "FEEDBACK_ASSIGNED", handoutAssigned,
                List.of(adminId), null);
    }

    private static void seedDisputedAnswerFeedback(DemoContext ctx, Conversation conversation) {
        var student = ctx.account("field5");
        var admin = ctx.account("admin");
        UUID feedbackId = ctx.id("qa-feedback:field5:disputed-answer");
        Instant submitted = ctx.next();
        Instant assigned = ctx.next();
        Instant accepted = ctx.next();
        Instant concluded = ctx.next();
        Instant disputed = ctx.next();
        String description = "希望举例说明三个小组错时测量会怎样影响温差。";
        String assignment = "核对答复与讲义的观测方法。";
        String result = "如果下午气温正在下降，先测广场再测林下，就可能把后来降温的部分误当成两个点位的温差。";
        String basis = "课程讲义要求在同一时刻比较两个观测点。";
        String dispute = "如果三组只能共用一支温度计，希望补充错时测量的限制和记录方法。";
        insertFeedback(ctx, new FeedbackRow(feedbackId, student.id(), "ANSWER", conversation.answerId(),
                "问答回答", "ANSWER_ERROR", description, "IN_PROGRESS", 5, null, null, null,
                "DISPUTE_ESCALATED", admin.id(), admin.name(), "admin", result, basis, false, concluded, accepted,
                conversation.questionId(), conversation.answerId(), conversation.citationIds(),
                conversation.materialIds(), submitted, disputed, "demo-seed:feedback:field5:disputed-answer"));
        insertFeedbackEvidence(ctx, feedbackId, conversation.sessionId(), conversation.questionId(),
                conversation.answerId(), conversation.citationIds(), submitted);
        insertFeedbackEvent(ctx, "field5:submitted", feedbackId, "SUBMITTED", student.id(), student.name(),
                "student", null, "PENDING", null, 1, submitted);
        insertFeedbackEvent(ctx, "field5:assigned", feedbackId, "ASSIGNED", admin.id(), admin.name(), "admin",
                "PENDING", "PENDING", assignment, 2, assigned);
        insertFeedbackEvent(ctx, "field5:accepted", feedbackId, "ACCEPTED", admin.id(), admin.name(), "admin",
                "PENDING", "IN_PROGRESS", null, 3, accepted);
        insertFeedbackEvent(ctx, "field5:concluded", feedbackId, "CONCLUDED", admin.id(), admin.name(), "admin",
                "IN_PROGRESS", "REPLIED", null, 4, concluded);
        insertFeedbackEvent(ctx, "field5:disputed", feedbackId, "DISPUTED", student.id(), student.name(), "student",
                "REPLIED", "IN_PROGRESS", dispute, 5, disputed);
        ctx.notify("FEEDBACK", feedbackId, "assignment:2", "FEEDBACK_ASSIGNED", assigned, List.of(admin.id()), null);
        ctx.notify("FEEDBACK", feedbackId, "conclusion:4", "FEEDBACK_REPLIED", concluded, List.of(student.id()), null);
        ctx.notify("FEEDBACK", feedbackId, "dispute:5", "FEEDBACK_DISPUTED", disputed,
                ctx.activeAdministratorIds(), null);
    }

    private static void insertFeedback(DemoContext ctx, FeedbackRow row) {
        String evidenceFingerprint = qaEvidenceFingerprint(row.targetType().toLowerCase(java.util.Locale.ROOT),
                row.targetId(), row.questionVersionId(), row.answerVersionId(), row.citationIds(),
                row.materialIds());
        String payloadHash = DemoContext.sha256Hex(row.description() + "|" + row.targetType() + "|"
                + row.targetId());
        ctx.insert("""
                INSERT INTO public.feedback (
                    feedback_id, submitter_id, target_type, target_id, target_course_id, target_content_id,
                    target_label, target_file_id, feedback_type, feedback_description, feedback_stage,
                    feedback_revision, assignee_id, assignee_name, assignee_role, transfer_reason,
                    initial_assignee_id, initial_assignee_name, initial_assignee_role,
                    initial_transfer_reason, concluded_by_id, concluded_by_name, concluded_by_role,
                    conclusion_result, conclusion_basis, conclusion_need_revision, concluded_at,
                    accepted_at, evidence_fingerprint, submission_idempotency_key,
                    submission_payload_hash, submitted_at, updated_at, qa_question_version_id,
                    qa_answer_version_id, qa_citation_ids, qa_material_ids
                ) VALUES (?, ?, ?, ?, NULL, NULL, ?, NULL, ?, ?, ?, ?, ?, ?, ?, ?, NULL, NULL, NULL,
                    ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, CAST(? AS uuid[]), CAST(? AS uuid[]))
                """, row.feedbackId(), row.submitterId(), row.targetType(), row.targetId(),
                row.targetLabel(), row.feedbackType(), row.description(), row.stage(), row.revision(),
                row.assigneeId(), row.assigneeName(), row.assigneeRole(), row.transferReason(),
                FEEDBACK_QUEUE_REASON, row.concludedById(), row.concludedByName(),
                row.concludedByRole(), row.conclusionResult(), row.conclusionBasis(),
                row.conclusionNeedRevision(), row.concludedAt() == null ? null
                        : DemoContext.ts(row.concludedAt()), row.acceptedAt() == null ? null
                        : DemoContext.ts(row.acceptedAt()), evidenceFingerprint,
                row.idempotencyKey(), payloadHash, DemoContext.ts(row.submittedAt()),
                DemoContext.ts(row.updatedAt()), row.questionVersionId(), row.answerVersionId(),
                DemoQaAssets.uuidArray(row.citationIds()), DemoQaAssets.uuidArray(row.materialIds()));
    }

    private static void insertFeedbackEvidence(DemoContext ctx, UUID feedbackId, UUID sessionId,
            UUID questionVersionId, UUID answerVersionId, List<UUID> citationIds, Instant retainedAt) {
        ctx.insert("""
                INSERT INTO public.qa_feedback_evidence (
                    feedback_id, session_id, question_version_id, answer_version_id, retained_at, citation_ids
                ) VALUES (?, ?, ?, ?, ?, CAST(? AS jsonb))
                """, feedbackId, sessionId, questionVersionId, answerVersionId,
                DemoContext.ts(retainedAt), DemoQaAssets.jsonUuidArray(citationIds));
    }

    private static void insertFeedbackEvent(DemoContext ctx, String key, UUID feedbackId, String eventType,
            UUID actorId, String actorName, String actorRole, String fromStage, String toStage, String note,
            long revision, Instant occurredAt) {
        ctx.insert("""
                INSERT INTO public.feedback_event (
                    event_id, feedback_id, event_type, actor_id, actor_name, actor_role, from_stage,
                    to_stage, event_note, event_revision, occurred_at
                ) VALUES (?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?)
                """, ctx.id("qa-feedback-event:" + key), feedbackId, eventType, actorId, actorName,
                actorRole, fromStage, toStage, note, revision, DemoContext.ts(occurredAt));
    }

    static String qaEvidenceFingerprint(String targetType, UUID targetId, UUID questionVersionId,
            UUID answerVersionId, List<UUID> citationIds, List<UUID> materialIds) {
        List<UUID> citations = citationIds == null ? List.of() : citationIds.stream().distinct().sorted().toList();
        List<UUID> materials = materialIds == null ? List.of() : materialIds.stream().distinct().sorted().toList();
        String raw = DemoContext.sha256Hex(targetType + "|" + targetId + "|" + questionVersionId + "|"
                + answerVersionId + "|" + citations + "|" + materials);
        return DemoContext.sha256Hex(raw);
    }

    record Prepared(List<AttachmentSpec> attachments, List<UploadAsset> uploads, DemoModelCapture capture) { }

    record AttachmentSpec(String key, UUID sessionId, UUID attachmentId, UUID objectId, UUID uploadId,
            UUID extractionId, String filename, String mediaType, String objectKey, long sizeBytes,
            String checksum, Instant storedAt, Instant expiresAt, boolean missingObject, String objectState,
            boolean uploaded, List<ExtractedUnit> segments) {
        AttachmentSpec withExpiry(Instant expiry) {
            if (missingObject || expiresAt != null || expiry == null || !expiry.isAfter(storedAt)) {
                return this;
            }
            return new AttachmentSpec(key, sessionId, attachmentId, objectId, uploadId, extractionId,
                    filename, mediaType, objectKey, sizeBytes, checksum, storedAt, expiry,
                    missingObject, objectState, uploaded, segments);
        }
    }

    record UploadAsset(UUID objectId, String objectKey, String mediaType, byte[] content) { }

    record ExtractedUnit(String unitType, String unitRef, String text) { }

    record CitationRow(UUID citationId, UUID materialId) { }

    private record Conversation(UUID sessionId, UUID questionId, UUID answerId, List<CitationRow> citations) {
        List<UUID> citationIds() {
            return citations.stream().map(CitationRow::citationId).toList();
        }

        List<UUID> materialIds() {
            return citations.stream().map(CitationRow::materialId).distinct().toList();
        }
    }

    record FeedbackRow(UUID feedbackId, UUID submitterId, String targetType, UUID targetId,
            String targetLabel, String feedbackType, String description, String stage, long revision,
            UUID assigneeId, String assigneeName, String assigneeRole, String transferReason,
            UUID concludedById, String concludedByName, String concludedByRole, String conclusionResult,
            String conclusionBasis, Boolean conclusionNeedRevision, Instant concludedAt, Instant acceptedAt,
            UUID questionVersionId, UUID answerVersionId, List<UUID> citationIds, List<UUID> materialIds,
            Instant submittedAt, Instant updatedAt, String idempotencyKey) { }
}
