package io.github.iy88.project2.maintenance.database;

import com.aliyun.sdk.service.oss2.OSSClient;
import com.aliyun.sdk.service.oss2.exceptions.ServiceException;
import com.aliyun.sdk.service.oss2.models.HeadObjectRequest;
import com.aliyun.sdk.service.oss2.models.HeadObjectResult;
import com.aliyun.sdk.service.oss2.models.PutObjectRequest;
import com.aliyun.sdk.service.oss2.transport.BinaryData;
import io.github.iy88.project2.oss.OssLifecycle;
import io.github.iy88.project2.qa.QaGenerationOptions;
import java.io.IOException;
import java.time.Duration;
import java.time.Instant;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;

/**
 * Independent I03 teaching demo seed: owned QA conversations (success, failure, branch, archived),
 * real openable temporary attachments plus expired/missing attachment metadata, answer/citation
 * feedback evidence and displayable quota windows. No model or QA service is invoked; rows are
 * deterministic and inserted through JDBC inside the caller's single seed transaction.
 */
final class DemoQaSeed {
    static final String SESSION_COURSE_KEY = "qa-session:course";
    static final String SESSION_BRANCH_KEY = "qa-session:branch";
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
    private static final QaGenerationOptions.Resolved DEFAULT_OPTIONS = QaGenerationOptions.resolve(
            QaGenerationOptions.Request.defaults(), QaGenerationOptions.Policy.dashScopeVerified());
    static final String COURSE_TITLE = "城市热岛调查：从校园出发";
    static final String SECTION_TITLE = "从六次配对读数画出温差曲线";
    static final String FEEDBACK_QUEUE_REASON = "ADMIN_QUEUE";
    static final String FAILED_GENERATION_CODE = "QA_GENERATION_FAILED";
    static final String ARCHIVE_REASON = "ATTACHMENT_UNAVAILABLE";

    private DemoQaSeed() { }

    static Prepared prepare(DemoContext ctx) throws IOException {
        String prefix = ctx.external.required("OSS_PREFIX");
        if (!prefix.matches("[a-zA-Z0-9_-]+(/[a-zA-Z0-9_-]+)*")) {
            throw new IllegalArgumentException("Use a dedicated OSS prefix");
        }
        DemoQaAssets.Responses responses = DemoQaAssets.readResponses();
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
        return new Prepared(List.copyOf(specs), List.copyOf(uploads.values()), responses);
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
                    spec.withExpiry(expiry.get(spec.objectId()))).toList(), prepared.uploads(), prepared.responses());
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
        UUID courseId = ctx.courses.get("course0").courseId();
        UUID sectionId = ctx.courses.get("course0").chapters().get(1).sectionIds().getFirst();
        DemoContext.MaterialRef guide = ctx.materials.get("guide.pdf");

        Instant courseSessionCreated = ctx.next();
        Instant branchSessionCreated = ctx.next();
        Instant archivedSessionCreated = ctx.next();
        insertSession(ctx, ctx.id(SESSION_COURSE_KEY), ownerId, "SECTION",
                DemoQaAssets.originJson("SECTION", courseId, sectionId, null, COURSE_TITLE, SECTION_TITLE, null),
                courseId, sectionId, null, courseSessionCreated);
        insertSession(ctx, ctx.id(SESSION_BRANCH_KEY), ownerId, "MATERIAL",
                DemoQaAssets.originJson("MATERIAL", courseId, null, guide.versionId(), COURSE_TITLE, null, guide.name()),
                courseId, null, guide.versionId(), branchSessionCreated);
        insertSession(ctx, ctx.id(SESSION_ARCHIVED_KEY), ownerId, "DIRECT",
                DemoQaAssets.originJson("DIRECT", null, null, null, null, null, null),
                null, null, null, archivedSessionCreated);

        insertAttachments(ctx, prepared, ownerId);
        Conversation section = seedCourseConversation(ctx, ownerId, courseId, sectionId, prepared);
        seedBranchConversation(ctx, ownerId, courseId, guide, prepared.responses());
        seedArchivedConversation(ctx, ownerId, prepared);
        seedFeedback(ctx, ownerId, section);
        seedAdditionalConversations(ctx, courseId, prepared.responses());
        DemoQuotaSeed.seed(ctx);
    }

    private static void seedAdditionalConversations(DemoContext ctx, UUID courseId, DemoQaAssets.Responses responses) {
        Conversation student = seedCourseEntry(ctx, "field5", courseId, responses.field5());
        seedDisputedAnswerFeedback(ctx, student);
        seedCourseEntry(ctx, "field0", courseId, responses.field0());
    }

    private static Conversation seedCourseEntry(DemoContext ctx, String accountKey, UUID courseId,
            DemoQaAssets.Response response) {
        var actor = ctx.account(accountKey);
        String key = accountKey + ":course";
        UUID session = ctx.id("qa-session:" + key);
        UUID questionLogical = ctx.id("qa-question:" + key + ":q1");
        UUID question = ctx.id("qa-question-version:" + key + ":q1:1");
        UUID answer = ctx.id("qa-answer:" + key + ":q1:1:1");
        String answerKey = key + ":a1";
        Instant asked = ctx.next();
        Instant answered = ctx.next();
        insertSession(ctx, session, actor.id(), "COURSE",
                DemoQaAssets.originJson("COURSE", courseId, null, null, COURSE_TITLE, null, null),
                courseId, null, null, asked);
        insertFirstQuestion(ctx, question, session, questionLogical, response, asked);
        insertAnswer(ctx, answer, session, question, 1, "COMPLETED", null, asked, answered);
        List<CitationRow> citations = insertCapturedResponse(ctx, answerKey, answer, response, null, asked, answered);
        insertGeneration(ctx, session, answerKey, question, answer, actor.id(), actor.roleUpper(), "COMPLETED",
                asked, answered, List.of(ContextRef.user(question)));
        insertActivity(ctx, session, questionLogical, question, actor.id(), courseId, null, null, asked,
                actor.roleUpper());
        updateSession(ctx, session, answer, 1, answered, null, null);
        return new Conversation(session, question, answer, citations);
    }

    private static void insertSession(DemoContext ctx, UUID id, UUID ownerId, String originType,
            String originSnapshot, UUID courseId, UUID sectionId, UUID materialVersionId, Instant createdAt) {
        ctx.insert("""
                INSERT INTO public.qa_session (
                    id, owner_id, origin_type, origin_snapshot, course_id, section_id, material_version_id,
                    active_answer_id, history_revision, last_message_delete_revision, stream_seq,
                    last_activity_at, archived_at, archive_reason, deleted_at
                ) VALUES (?, ?, ?, CAST(? AS jsonb), ?, ?, ?, NULL, 0, 0, 0, ?, NULL, NULL, NULL)
                """, id, ownerId, originType, originSnapshot, courseId, sectionId, materialVersionId,
                DemoContext.ts(createdAt));
    }

    private static void updateSession(DemoContext ctx, UUID sessionId, UUID activeAnswerId, long historyRevision,
            Instant lastActivityAt, Instant archivedAt, String archiveReason) {
        ctx.insert("""
                UPDATE public.qa_session
                SET active_answer_id = ?, history_revision = ?, last_activity_at = ?,
                    archived_at = ?, archive_reason = ?
                WHERE id = ?
                """, activeAnswerId, historyRevision, DemoContext.ts(lastActivityAt),
                archivedAt == null ? null : DemoContext.ts(archivedAt), archiveReason, sessionId);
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

    private static Conversation seedCourseConversation(DemoContext ctx, UUID ownerId, UUID courseId, UUID sectionId,
            Prepared prepared) {
        var response = prepared.responses().section();
        UUID sessionId = ctx.id(SESSION_COURSE_KEY);
        UUID question1Logical = ctx.id("qa-question:course:q1");
        UUID question1 = ctx.id("qa-question-version:course:q1:1");
        Instant q1Time = ctx.next();
        Instant q1End = ctx.next();
        insertFirstQuestion(ctx, question1, sessionId, question1Logical, response, q1Time);
        UUID answer1 = ctx.id("qa-answer:course:q1:1:1");
        insertAnswer(ctx, answer1, sessionId, question1, 1, "COMPLETED", null, q1Time, q1End);
        ctx.insert("""
                INSERT INTO public.qa_question_attachment (session_id, question_version_id, attachment_id, ordinal)
                VALUES (?, ?, ?, 0), (?, ?, ?, 1)
                """, sessionId, question1, attachment(prepared, ATTACHMENT_PDF_KEY).attachmentId(),
                sessionId, question1, attachment(prepared, ATTACHMENT_IMAGE_KEY).attachmentId());
        List<CitationRow> citations = insertCapturedResponse(ctx, "course:a1", answer1, response,
                "先核对观测时间是否一致，再寻找同高度、同设备的配对读数。", q1Time, q1End);
        insertGeneration(ctx, sessionId, "course:a1", question1, answer1, ownerId, "STUDENT", "COMPLETED",
                q1Time, q1End, List.of(ContextRef.user(question1)));
        insertActivity(ctx, sessionId, question1Logical, question1, ownerId, courseId, sectionId, null, q1Time, "STUDENT");

        UUID question2Logical = ctx.id("qa-question:course:q2");
        UUID question2 = ctx.id("qa-question-version:course:q2:1");
        Instant q2Time = ctx.next();
        Instant q2End = ctx.next();
        insertQuestion(ctx, question2, sessionId, question2Logical, 1, answer1,
                "如果林下读数缺失，还能得出同样的温差结论吗？", q2Time);
        UUID answer2 = ctx.id("qa-answer:course:q2:1:1");
        insertAnswer(ctx, answer2, sessionId, question2, 1, "FAILED", FAILED_GENERATION_CODE, q2Time, q2End);
        // Keep the partial output mid-sentence. The UI renders the failure separately.
        insertMessage(ctx, answer2, "FAILED",
                "如果林下读数缺失，就无法直接计算该时刻广场与林下的温差。要判断此前的温差结论是否仍然成立，还需要结合",
                null, q2Time, q2End);
        insertGeneration(ctx, sessionId, "course:a2", question2, answer2, ownerId, "STUDENT", "FAILED",
                q2Time, q2End, List.of(ContextRef.user(question1), ContextRef.assistant(answer1),
                        ContextRef.user(question2)));
        insertActivity(ctx, sessionId, question2Logical, question2, ownerId, courseId, sectionId, null, q2Time, "STUDENT");
        updateSession(ctx, sessionId, answer2, 2, q2End, null, null);
        return new Conversation(sessionId, question1, answer1, citations);
    }

    private static void seedBranchConversation(DemoContext ctx, UUID ownerId, UUID courseId,
            DemoContext.MaterialRef guide, DemoQaAssets.Responses responses) {
        UUID sessionId = ctx.id(SESSION_BRANCH_KEY);
        UUID questionLogical = ctx.id("qa-question:branch:q1");
        UUID questionV1 = ctx.id("qa-question-version:branch:q1:1");
        Instant q1Time = ctx.next();
        Instant q1End = ctx.next();
        insertFirstQuestion(ctx, questionV1, sessionId, questionLogical, responses.guide(), q1Time);
        UUID answerV1 = ctx.id("qa-answer:branch:q1:1:1");
        insertAnswer(ctx, answerV1, sessionId, questionV1, 1, "COMPLETED", null, q1Time, q1End);
        insertCapturedResponse(ctx, "branch:a1v1", answerV1, responses.guide(),
                "先确认观测高度相同，再比较同一时刻的配对读数。", q1Time, q1End);
        insertGeneration(ctx, sessionId, "branch:a1v1", questionV1, answerV1, ownerId, "STUDENT", "COMPLETED",
                q1Time, q1End, List.of(ContextRef.user(questionV1)));
        insertActivity(ctx, sessionId, questionLogical, questionV1, ownerId, courseId, null,
                guide.versionId(), q1Time, "STUDENT");

        Instant regenTime = ctx.next();
        Instant regenEnd = ctx.next();
        UUID answerV2 = ctx.id("qa-answer:branch:q1:1:2");
        insertAnswer(ctx, answerV2, sessionId, questionV1, 2, "COMPLETED", null, regenTime, regenEnd);
        insertCapturedResponse(ctx, "branch:a1v1-regen", answerV2, responses.regen(), null, regenTime, regenEnd);
        insertGeneration(ctx, sessionId, "branch:a1v1-regen", questionV1, answerV2, ownerId, "STUDENT",
                "COMPLETED", regenTime, regenEnd, List.of(ContextRef.user(questionV1)));

        UUID questionV2 = ctx.id("qa-question-version:branch:q1:2");
        Instant editTime = ctx.next();
        Instant editEnd = ctx.next();
        insertQuestion(ctx, questionV2, sessionId, questionLogical, 2, null, responses.edit().question(), editTime);
        UUID answerEdit = ctx.id("qa-answer:branch:q1:2:1");
        insertAnswer(ctx, answerEdit, sessionId, questionV2, 1, "COMPLETED", null, editTime, editEnd);
        insertCapturedResponse(ctx, "branch:a1v2", answerEdit, responses.edit(),
                "先按同一观测高度和相同时段配对，再分别解释三个点位的差异。",
                editTime, editEnd);
        insertGeneration(ctx, sessionId, "branch:a1v2", questionV2, answerEdit, ownerId, "STUDENT", "COMPLETED",
                editTime, editEnd, List.of(ContextRef.user(questionV2)));
        updateSession(ctx, sessionId, answerEdit, 3, editEnd, null, null);
    }

    private static void seedArchivedConversation(DemoContext ctx, UUID ownerId, Prepared prepared) {
        var response = prepared.responses().archived();
        UUID sessionId = ctx.id(SESSION_ARCHIVED_KEY);
        UUID questionLogical = ctx.id("qa-question:archived:q1");
        UUID question = ctx.id("qa-question-version:archived:q1:1");
        Instant qTime = ctx.next();
        Instant qEnd = ctx.next();
        insertFirstQuestion(ctx, question, sessionId, questionLogical, response, qTime);
        UUID answer = ctx.id("qa-answer:archived:q1:1:1");
        insertAnswer(ctx, answer, sessionId, question, 1, "COMPLETED", null, qTime, qEnd);
        ctx.insert("""
                INSERT INTO public.qa_question_attachment (session_id, question_version_id, attachment_id, ordinal)
                VALUES (?, ?, ?, 0), (?, ?, ?, 1)
                """, sessionId, question, attachment(prepared, ATTACHMENT_EXPIRED_KEY).attachmentId(),
                sessionId, question, attachment(prepared, ATTACHMENT_MISSING_KEY).attachmentId());
        insertCapturedResponse(ctx, "archived:a1", answer, response, null, qTime, qEnd);
        insertGeneration(ctx, sessionId, "archived:a1", question, answer, ownerId, "STUDENT", "COMPLETED",
                qTime, qEnd, List.of(ContextRef.user(question)));
        insertActivity(ctx, sessionId, questionLogical, question, ownerId, null, null, null, qTime, "STUDENT");
        Instant archivedAt = ctx.next();
        updateSession(ctx, sessionId, answer, 2, archivedAt, archivedAt, ARCHIVE_REASON);
    }

    private static void seedFeedback(DemoContext ctx, UUID ownerId, Conversation conversation) {
        UUID sessionId = conversation.sessionId();
        UUID question = conversation.questionId();
        UUID answer = conversation.answerId();
        CitationRow guide = conversation.citations().get(0);
        CitationRow curve = conversation.citations().get(1);
        UUID guideCitation = guide.citationId();
        UUID curveCitation = curve.citationId();
        UUID guideMaterial = guide.material().materialId();
        UUID curveMaterial = curve.material().materialId();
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
                "核对了《同一时刻，哪里更热？》与《六个时刻的气温变化》两处引用。", false,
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
        String citationDescription = "引用页码没有标出观测时段，希望明确对应的是午后数据。";
        insertFeedback(ctx, new FeedbackRow(citationFeedback, ownerId, "CITATION", guideCitation, "问答引用",
                "CITATION_ISSUE", citationDescription, "PENDING", 1, null, null, null,
                FEEDBACK_QUEUE_REASON,
                null, null, null, null, null, null, null, null, question, answer,
                List.of(guideCitation), List.of(guideMaterial), citationSubmitted, citationSubmitted,
                "demo-seed:feedback:citation-guide"));
        insertFeedbackEvidence(ctx, citationFeedback, sessionId, question, answer, List.of(guideCitation),
                citationSubmitted);
        insertFeedbackEvent(ctx, "citation-guide:submitted", citationFeedback, "SUBMITTED", ownerId,
                studentName, "student", null, "PENDING", null, 1, citationSubmitted);

        Instant curveSubmitted = ctx.next();
        Instant curveAssigned = ctx.next();
        Instant curveAccepted = ctx.next();
        UUID curveFeedback = ctx.id("qa-feedback:course-citation-curve");
        String curveDescription = "曲线图引用缺少点位说明，希望补充 A、B、C 对应地点。";
        insertFeedback(ctx, new FeedbackRow(curveFeedback, ownerId, "CITATION", curveCitation, "问答引用",
                "CITATION_ISSUE", curveDescription, "IN_PROGRESS", 3, adminId, adminName, "admin",
                "管理员接手核对引用截图。", null, null, null, null, null, null, null, curveAccepted,
                question, answer, List.of(curveCitation), List.of(curveMaterial), curveSubmitted,
                curveAccepted, "demo-seed:feedback:citation-curve"));
        insertFeedbackEvidence(ctx, curveFeedback, sessionId, question, answer, List.of(curveCitation),
                curveSubmitted);
        insertFeedbackEvent(ctx, "citation-curve:submitted", curveFeedback, "SUBMITTED", ownerId,
                studentName, "student", null, "PENDING", null, 1, curveSubmitted);
        insertFeedbackEvent(ctx, "citation-curve:assigned", curveFeedback, "ASSIGNED", adminId,
                adminName, "admin", "PENDING", "PENDING", "管理员接手核对引用截图。", 2, curveAssigned);
        insertFeedbackEvent(ctx, "citation-curve:accepted", curveFeedback, "ACCEPTED", adminId,
                adminName, "admin", "PENDING", "IN_PROGRESS", null, 3, curveAccepted);
        ctx.notify("FEEDBACK", curveFeedback, "assignment:2", "FEEDBACK_ASSIGNED", curveAssigned,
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

    private static void insertFirstQuestion(DemoContext ctx, UUID questionVersionId, UUID sessionId,
            UUID questionId, DemoQaAssets.Response first, Instant askedAt) {
        insertQuestion(ctx, questionVersionId, sessionId, questionId, 1, null, first.question(), askedAt);
        ctx.insert("""
                UPDATE public.qa_session SET generated_title = ?, title_question_id = ?
                WHERE id = ?
                """, first.generatedTitle(), questionVersionId, sessionId);
    }

    private static void insertQuestion(DemoContext ctx, UUID questionVersionId, UUID sessionId,
            UUID questionLogicalId, int versionNo, UUID parentAnswerId, String prompt, Instant createdAt) {
        ctx.insert("""
                INSERT INTO public.qa_question_version (
                    id, session_id, question_id, version_no, parent_answer_id, prompt_markdown,
                    created_at, deleted_at
                ) VALUES (?, ?, ?, ?, ?, ?, ?, NULL)
                """, questionVersionId, sessionId, questionLogicalId, versionNo, parentAnswerId, prompt,
                DemoContext.ts(createdAt));
    }

    private static void insertAnswer(DemoContext ctx, UUID answerId, UUID sessionId, UUID questionVersionId,
            int versionNo, String state, String failureCode, Instant createdAt, Instant endedAt) {
        ctx.insert("""
                INSERT INTO public.qa_answer_version (
                    id, session_id, question_version_id, version_no, state, failure_code,
                    created_at, ended_at, deleted_at
                ) VALUES (?, ?, ?, ?, ?, ?, ?, ?, NULL)
                """, answerId, sessionId, questionVersionId, versionNo, state, failureCode,
                DemoContext.ts(createdAt), DemoContext.ts(endedAt));
    }

    private static void insertMessage(DemoContext ctx, UUID answerId, String status, String content,
            String thinking, Instant createdAt, Instant sealedAt) {
        ctx.insert("""
                INSERT INTO public.qa_llm_message (
                    message_id, role, message_status, content, thinking, source, source_version_id,
                    answer_version_id, created_at, updated_at, sealed_at
                ) VALUES (?, 'ASSISTANT', ?, ?, ?, 'ASSISTANT_OUTPUT', NULL, ?, ?, ?, ?)
                """, answerId, status, content, thinking, answerId, DemoContext.ts(createdAt),
                DemoContext.ts(sealedAt), DemoContext.ts(sealedAt));
    }

    private static List<CitationRow> insertCapturedResponse(DemoContext ctx, String answerKey, UUID answerId,
            DemoQaAssets.Response response, String demoThinking, Instant createdAt, Instant sealedAt) {
        String thinking = demoThinking == null ? null : "教学演示 · 合成思考\n\n" + demoThinking;
        insertMessage(ctx, answerId, "COMPLETED", response.answer(), thinking, createdAt, sealedAt);
        List<CitationSpec> citations = response.sources().stream().map(source -> {
            var material = ctx.materials.get(source.file());
            if (material == null) {
                throw new IllegalStateException("Unknown demo QA citation material: " + source.file());
            }
            return new CitationSpec(material, source.unitRef(), source.start(), source.end(), COURSE_TITLE);
        }).toList();
        return insertCitations(ctx, answerKey, answerId, citations);
    }

    private static List<CitationRow> insertCitations(DemoContext ctx, String citationKey, UUID answerId,
            List<CitationSpec> specs) {
        List<CitationRow> rows = new ArrayList<>();
        for (int index = 0; index < specs.size(); index++) {
            CitationSpec spec = specs.get(index);
            UUID citationId = ctx.id("qa-citation:" + citationKey + ":" + index);
            var material = spec.material();
            ctx.insert("""
                    INSERT INTO public.qa_citation (
                        citation_id, answer_version_id, material_id, material_version_id,
                        material_file_id, title_snapshot, file_name_snapshot, course_title_snapshot,
                        locator_snapshot, ordinal
                    ) VALUES (?, ?, ?, ?, ?, ?, ?, ?, CAST(? AS jsonb), ?)
                    """, citationId, answerId, material.materialId(), material.versionId(), material.fileId(),
                    material.name(), material.fileName(), spec.courseTitle(),
                    DemoQaAssets.locatorJson(spec.unitRef(), spec.start(), spec.end()), index);
            ctx.insert("""
                    INSERT INTO public.qa_answer_basis (answer_version_id, material_version_id, material_id)
                    VALUES (?, ?, ?)
                    ON CONFLICT DO NOTHING
                    """, answerId, material.versionId(), material.materialId());
            rows.add(new CitationRow(citationId, material));
        }
        return List.copyOf(rows);
    }

    private static void insertGeneration(DemoContext ctx, UUID sessionId, String generationKey,
            UUID questionVersionId, UUID answerId, UUID actorId, String accessLevel, String state, Instant acceptedAt,
            Instant endedAt, List<ContextRef> context) {
        UUID generationId = ctx.id("qa-generation:" + generationKey);
        UUID requestId = ctx.id("qa-request:" + generationKey);
        String payloadHash = DemoContext.sha256Hex("demo-generation|" + generationKey);
        ctx.insert("""
                INSERT INTO public.qa_generation (
                    id, session_id, question_version_id, answer_version_id, actor_id, access_level,
                    request_id, payload_hash, state, stage, stage_revision, active_model_task_id,
                    stream_attempt_id, stream_producer_execution_epoch, committed_batch_no,
                    generation_deadline, accepted_at, ended_at, dispatch_no, execution_epoch,
                    execution_deadline, requested_query_rewrite_enabled, requested_thinking_level,
                    effective_query_rewrite_enabled, effective_thinking_level, options_version,
                    options_fingerprint
                ) VALUES (?, ?, ?, ?, ?, ?, ?, ?, ?, 'TERMINAL', 1, NULL, NULL, NULL, 0,
                    ?, ?, ?, 1, 0, NULL, false, NULL, false, ?, ?, ?)
                """, generationId, sessionId, questionVersionId, answerId, actorId, accessLevel, requestId, payloadHash,
                state, DemoContext.ts(acceptedAt.plus(Duration.ofMinutes(5))),
                DemoContext.ts(acceptedAt), DemoContext.ts(endedAt), DEFAULT_OPTIONS.effective().thinkingLevel(),
                DEFAULT_OPTIONS.version(), DEFAULT_OPTIONS.fingerprint());
        int ordinal = 0;
        for (ContextRef ref : context) {
            ctx.insert("""
                    INSERT INTO public.qa_generation_context (
                        session_id, generation_id, ordinal, question_version_id, answer_version_id
                    ) VALUES (?, ?, ?, ?, ?)
                    """, sessionId, generationId, ordinal++, "USER".equals(ref.role()) ? ref.versionId() : null,
                    "ASSISTANT".equals(ref.role()) ? ref.versionId() : null);
        }
    }

    private static void insertActivity(DemoContext ctx, UUID sessionId, UUID questionLogicalId,
            UUID questionVersionId, UUID actorId, UUID courseId, UUID sectionId, UUID materialVersionId,
            Instant occurredAt, String role) {
        UUID eventId = ctx.id("qa-activity:" + sessionId + ":" + questionLogicalId);
        boolean countsAsStudent = "STUDENT".equals(role);
        ctx.insert("""
                INSERT INTO public.qa_question_activity (
                    event_id, actor_id, actor_role_snapshot, counts_as_student, session_id,
                    question_id, question_version_id, course_id, section_id, material_version_id, occurred_at
                ) VALUES (?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?)
                """, eventId, actorId, role, countsAsStudent, sessionId, questionLogicalId, questionVersionId,
                courseId, sectionId, materialVersionId, DemoContext.ts(occurredAt));
        if (countsAsStudent) {
            ctx.insert("""
                    INSERT INTO public.student_question_projection (
                        event_id, session_id, question_id, account_id, occurred_at
                    ) VALUES (?, ?, ?, ?, ?)
                    """, eventId, sessionId, questionLogicalId, actorId, DemoContext.ts(occurredAt));
        }
    }

    private static AttachmentSpec attachment(Prepared prepared, String key) {
        for (AttachmentSpec spec : prepared.attachments()) {
            if (spec.key().equals(key)) {
                return spec;
            }
        }
        throw new IllegalStateException("Missing demo QA attachment: " + key);
    }

    record Prepared(List<AttachmentSpec> attachments, List<UploadAsset> uploads, DemoQaAssets.Responses responses) { }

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

    record CitationSpec(DemoContext.MaterialRef material, String unitRef, Integer start, Integer end,
            String courseTitle) { }

    record CitationRow(UUID citationId, DemoContext.MaterialRef material) { }

    private record Conversation(UUID sessionId, UUID questionId, UUID answerId, List<CitationRow> citations) {
        List<UUID> citationIds() {
            return citations.stream().map(CitationRow::citationId).toList();
        }

        List<UUID> materialIds() {
            return citations.stream().map(citation -> citation.material().materialId()).distinct().toList();
        }
    }

    record ContextRef(String role, UUID versionId) {
        static ContextRef user(UUID versionId) {
            return new ContextRef("USER", versionId);
        }

        static ContextRef assistant(UUID versionId) {
            return new ContextRef("ASSISTANT", versionId);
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
