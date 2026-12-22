package io.github.iy88.project2.maintenance.database;

import com.aliyun.sdk.service.oss2.OSSClient;
import com.aliyun.sdk.service.oss2.exceptions.ServiceException;
import com.aliyun.sdk.service.oss2.models.HeadObjectRequest;
import com.aliyun.sdk.service.oss2.models.PutObjectRequest;
import com.aliyun.sdk.service.oss2.transport.BinaryData;
import java.io.IOException;
import java.math.BigDecimal;
import java.math.RoundingMode;
import java.time.Duration;
import java.time.Instant;
import java.time.temporal.ChronoUnit;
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
    static final String DEFAULT_OPTIONS_FINGERPRINT =
            "46097a14a67b4a7685175ff25634824bbe5c550dbc16fcd56080009db29ffe96";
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
                now.minus(Duration.ofMinutes(10)), now.plus(Duration.ofDays(30)),
                false, "CONFIRMED", pdfUnits));
        specs.add(attachmentSpec(ctx, prefix, ATTACHMENT_IMAGE_KEY, courseSession, ATTACHMENT_IMAGE_FILENAME,
                PNG_MEDIA_TYPE, chartPng.length, chartChecksum,
                now.minus(Duration.ofMinutes(10)), now.plus(Duration.ofDays(30)),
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
                now.minus(Duration.ofHours(3)), now.plus(Duration.ofDays(30)),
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
        return new Prepared(List.copyOf(specs), List.copyOf(uploads.values()));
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

    static void upload(DemoContext ctx, Prepared prepared) throws IOException {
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
            return;
        }
        try (OSSClient client = ctx.external.openOss(bucket)) {
            for (UploadAsset upload : pending) {
                if (alreadyUploaded(client, bucket, upload)) {
                    continue;
                }
                client.putObject(PutObjectRequest.newBuilder()
                        .bucket(bucket)
                        .key(upload.objectKey())
                        .contentType(upload.mediaType())
                        .contentLength(upload.content().length)
                        .body(BinaryData.fromBytes(upload.content()))
                        .build());
            }
        } catch (Exception failure) {
            throw new IOException("Cannot upload demo QA attachments", failure);
        }
    }

    private static boolean alreadyUploaded(OSSClient client, String bucket, UploadAsset asset) {
        try {
            var head = client.headObject(HeadObjectRequest.newBuilder()
                    .bucket(bucket).key(asset.objectKey()).build());
            if (head == null || head.contentLength() == null
                    || head.contentLength() != asset.content().length) {
                return false;
            }
            String contentType = head.contentType();
            return contentType == null || DemoQaAssets.normalizeMediaType(contentType).equals(asset.mediaType());
        } catch (RuntimeException failure) {
            ServiceException missing = ServiceException.asCause(failure);
            if (missing != null && missing.statusCode() == 404) {
                return false;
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
        seedCourseConversation(ctx, ownerId, courseId, sectionId, prepared);
        seedBranchConversation(ctx, ownerId, courseId, guide);
        seedArchivedConversation(ctx, ownerId, prepared);
        seedFeedback(ctx, ownerId);
        seedQuota(ctx, ownerId);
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
                    DemoContext.ts(spec.expiresAt()),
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

    private static void seedCourseConversation(DemoContext ctx, UUID ownerId, UUID courseId, UUID sectionId,
            Prepared prepared) {
        UUID sessionId = ctx.id(SESSION_COURSE_KEY);
        UUID question1Logical = ctx.id("qa-question:course:q1");
        UUID question1 = ctx.id("qa-question-version:course:q1:1");
        Instant q1Time = ctx.next();
        Instant q1End = ctx.next();
        insertQuestion(ctx, question1, sessionId, question1Logical, 1, null,
                "请根据我上传的观测记录和曲线截图，说明广场、林下与清晨水岸的温差应如何比较。", q1Time);
        UUID answer1 = ctx.id("qa-answer:course:q1:1:1");
        insertAnswer(ctx, answer1, sessionId, question1, 1, "COMPLETED", null, q1Time, q1End);
        ctx.insert("""
                INSERT INTO public.qa_question_attachment (session_id, question_version_id, attachment_id, ordinal)
                VALUES (?, ?, ?, 0), (?, ?, ?, 1)
                """, sessionId, question1, attachment(prepared, ATTACHMENT_PDF_KEY).attachmentId(),
                sessionId, question1, attachment(prepared, ATTACHMENT_IMAGE_KEY).attachmentId());
        String answer1Content = "请先把同一时刻的读数配对，再比较广场与林下的温差：14 时广场为 36.4 ℃、"
                + "林下为 31.6 ℃，相差 4.8 ℃。清晨水岸读数只适合作为同一时段的对照，"
                + "不能与午后读数混在一起计算。\n\n[cite:1,2]";
        insertMessage(ctx, answer1, "COMPLETED", answer1Content,
                "先核对观测时间是否一致，再寻找同高度、同设备的配对读数。", q1Time, q1End);
        insertCitations(ctx, "course:a1", answer1, List.of(
                new CitationSpec(ctx.materials.get("guide.pdf"), "p=1", 0, 120, COURSE_TITLE),
                new CitationSpec(ctx.materials.get("curve.png"), "file=curve.png", null, null, COURSE_TITLE)));
        insertGeneration(ctx, sessionId, "course:a1", question1, answer1, ownerId, "COMPLETED",
                q1Time, q1End, List.of(ContextRef.user(question1)));
        insertActivity(ctx, sessionId, question1Logical, question1, ownerId, courseId, sectionId, null, q1Time);

        UUID question2Logical = ctx.id("qa-question:course:q2");
        UUID question2 = ctx.id("qa-question-version:course:q2:1");
        Instant q2Time = ctx.next();
        Instant q2End = ctx.next();
        insertQuestion(ctx, question2, sessionId, question2Logical, 1, answer1,
                "如果林下读数缺失，还能得出同样的温差结论吗？", q2Time);
        UUID answer2 = ctx.id("qa-answer:course:q2:1:1");
        insertAnswer(ctx, answer2, sessionId, question2, 1, "FAILED", FAILED_GENERATION_CODE, q2Time, q2End);
        insertMessage(ctx, answer2, "FAILED", "已定位到部分观测记录，但模型调用在生成完整说明前失败。",
                null, q2Time, q2End);
        insertGeneration(ctx, sessionId, "course:a2", question2, answer2, ownerId, "FAILED",
                q2Time, q2End, List.of(ContextRef.user(question1), ContextRef.assistant(answer1),
                        ContextRef.user(question2)));
        insertActivity(ctx, sessionId, question2Logical, question2, ownerId, courseId, sectionId, null, q2Time);
        updateSession(ctx, sessionId, answer2, 2, q2End, null, null);
    }

    private static void seedBranchConversation(DemoContext ctx, UUID ownerId, UUID courseId,
            DemoContext.MaterialRef guide) {
        UUID sessionId = ctx.id(SESSION_BRANCH_KEY);
        UUID questionLogical = ctx.id("qa-question:branch:q1");
        UUID questionV1 = ctx.id("qa-question-version:branch:q1:1");
        Instant q1Time = ctx.next();
        Instant q1End = ctx.next();
        insertQuestion(ctx, questionV1, sessionId, questionLogical, 1, null,
                "为什么广场和树下的读数会差这么多？", q1Time);
        UUID answerV1 = ctx.id("qa-answer:branch:q1:1:1");
        insertAnswer(ctx, answerV1, sessionId, questionV1, 1, "COMPLETED", null, q1Time, q1End);
        insertMessage(ctx, answerV1, "COMPLETED",
                "同一时刻，广场地面升温更快，树冠遮阴减少了到达地面的太阳辐射，"
                        + "近地面气温因此较低。\n\n[cite:1]",
                "先确认观测高度相同，再比较同一时刻的配对读数。", q1Time, q1End);
        insertCitations(ctx, "branch:a1v1", answerV1, List.of(
                new CitationSpec(guide, "p=1", 0, 120, COURSE_TITLE)));
        insertGeneration(ctx, sessionId, "branch:a1v1", questionV1, answerV1, ownerId, "COMPLETED",
                q1Time, q1End, List.of(ContextRef.user(questionV1)));
        insertActivity(ctx, sessionId, questionLogical, questionV1, ownerId, courseId, null,
                guide.versionId(), q1Time);

        Instant regenTime = ctx.next();
        Instant regenEnd = ctx.next();
        UUID answerV2 = ctx.id("qa-answer:branch:q1:1:2");
        insertAnswer(ctx, answerV2, sessionId, questionV1, 2, "COMPLETED", null, regenTime, regenEnd);
        insertMessage(ctx, answerV2, "COMPLETED",
                "除了遮阴差异，还要检查两个点位的地面材质：广场硬质地表蓄热更多，"
                        + "林下土壤和植被蒸发带走了一部分热量。\n\n[cite:1]",
                null, regenTime, regenEnd);
        insertCitations(ctx, "branch:a1v1-regen", answerV2, List.of(
                new CitationSpec(ctx.materials.get("curve.png"), "file=curve.png", null, null,
                        COURSE_TITLE)));
        insertGeneration(ctx, sessionId, "branch:a1v1-regen", questionV1, answerV2, ownerId,
                "COMPLETED", regenTime, regenEnd, List.of(ContextRef.user(questionV1)));

        UUID questionV2 = ctx.id("qa-question-version:branch:q1:2");
        Instant editTime = ctx.next();
        Instant editEnd = ctx.next();
        insertQuestion(ctx, questionV2, sessionId, questionLogical, 2, null,
                "为什么广场、林下和水岸的读数会差这么多？", editTime);
        UUID answerEdit = ctx.id("qa-answer:branch:q1:2:1");
        insertAnswer(ctx, answerEdit, sessionId, questionV2, 1, "COMPLETED", null, editTime, editEnd);
        insertMessage(ctx, answerEdit, "COMPLETED",
                "三处的差异来自地表材质、遮阴和通风条件：广场硬质地面升温快，林下受树冠遮阴，"
                        + "水岸比热容较大且风速更高，午后升温相对缓慢。\n\n[cite:1,2]",
                "先按同一观测高度和相同时段配对，再分别解释三个点位的差异。",
                editTime, editEnd);
        insertCitations(ctx, "branch:a1v2", answerEdit, List.of(
                new CitationSpec(guide, "p=1", 0, 120, COURSE_TITLE),
                new CitationSpec(ctx.materials.get("observations.xlsx"), "sheet=0", 0, 120, COURSE_TITLE)));
        insertGeneration(ctx, sessionId, "branch:a1v2", questionV2, answerEdit, ownerId, "COMPLETED",
                editTime, editEnd, List.of(ContextRef.user(questionV2)));
        updateSession(ctx, sessionId, answerEdit, 3, editEnd, null, null);
    }

    private static void seedArchivedConversation(DemoContext ctx, UUID ownerId, Prepared prepared) {
        UUID sessionId = ctx.id(SESSION_ARCHIVED_KEY);
        UUID questionLogical = ctx.id("qa-question:archived:q1");
        UUID question = ctx.id("qa-question-version:archived:q1:1");
        Instant qTime = ctx.next();
        Instant qEnd = ctx.next();
        insertQuestion(ctx, question, sessionId, questionLogical, 1, null,
                "这两份临时资料还能作为继续提问的依据吗？", qTime);
        UUID answer = ctx.id("qa-answer:archived:q1:1:1");
        insertAnswer(ctx, answer, sessionId, question, 1, "COMPLETED", null, qTime, qEnd);
        ctx.insert("""
                INSERT INTO public.qa_question_attachment (session_id, question_version_id, attachment_id, ordinal)
                VALUES (?, ?, ?, 0), (?, ?, ?, 1)
                """, sessionId, question, attachment(prepared, ATTACHMENT_EXPIRED_KEY).attachmentId(),
                sessionId, question, attachment(prepared, ATTACHMENT_MISSING_KEY).attachmentId());
        insertMessage(ctx, answer, "COMPLETED",
                "其中一份资料已过期，另一份原件已不可用，因此本会话已归档，只能按只读历史查看。",
                null, qTime, qEnd);
        insertGeneration(ctx, sessionId, "archived:a1", question, answer, ownerId, "COMPLETED",
                qTime, qEnd, List.of(ContextRef.user(question)));
        insertActivity(ctx, sessionId, questionLogical, question, ownerId, null, null, null, qTime);
        Instant archivedAt = ctx.next();
        updateSession(ctx, sessionId, answer, 2, archivedAt, archivedAt, ARCHIVE_REASON);
    }

    private static void seedFeedback(DemoContext ctx, UUID ownerId) {
        UUID sessionId = ctx.id(SESSION_COURSE_KEY);
        UUID question = ctx.id("qa-question-version:course:q1:1");
        UUID answer = ctx.id("qa-answer:course:q1:1:1");
        UUID guideCitation = ctx.id("qa-citation:course:a1:0");
        UUID curveCitation = ctx.id("qa-citation:course:a1:1");
        UUID guideMaterial = ctx.materials.get("guide.pdf").materialId();
        UUID curveMaterial = ctx.materials.get("curve.png").materialId();
        UUID adminId = ctx.account("admin").id();
        String adminName = ctx.account("admin").name();
        String studentName = ctx.account("student").name();

        List<UUID> answerCitations = DemoQaAssets.sortedIds(List.of(guideCitation, curveCitation));
        List<UUID> answerMaterials = DemoQaAssets.sortedIds(List.of(guideMaterial, curveMaterial));
        Instant submittedAt = ctx.next();
        Instant assignedAt = ctx.next();
        Instant acceptedAt = ctx.next();
        Instant concludedAt = ctx.next();
        UUID answerFeedback = ctx.id("qa-feedback:course-answer");
        String answerDescription = "回答中的温差比较没有说明观测高度，希望补充测量条件。";
        insertFeedback(ctx, new FeedbackRow(answerFeedback, ownerId, "ANSWER", answer, "问答回答",
                "ANSWER_ERROR", answerDescription, "REPLIED", 4, adminId, adminName, "admin",
                "由管理员核对回答证据与引用。", adminId, adminName, "admin",
                "已在回答中补充 1.5 米观测高度，并说明 14 时配对读数。",
                "回答依据《同一时刻，哪里更热？》与《六个时刻的气温变化》两处引用。", false,
                concludedAt, acceptedAt, question, answer, answerCitations,
                answerMaterials, submittedAt, concludedAt, "demo-seed:feedback:answer"));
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

    private static void seedQuota(DemoContext ctx, UUID accountId) {
        ensureQuotaPolicy(ctx);
        Integer existingState = ctx.jdbc.queryForObject(
                "SELECT count(*) FROM public.account_llm_quota_state WHERE account_id = ?",
                Integer.class, accountId);
        if (existingState != null && existingState > 0) {
            return;
        }
        List<QuotaPolicyRow> policies = ctx.jdbc.query("""
                SELECT config_revision, global_reset_epoch, seven_day_cost_limit, five_hour_cost_limit
                FROM public.llm_quota_policy WHERE singleton
                """, (rs, rowNum) -> new QuotaPolicyRow(rs.getLong(1), rs.getLong(2),
                rs.getBigDecimal(3), rs.getBigDecimal(4)));
        long revision;
        long globalEpoch;
        BigDecimal weeklyLimit;
        BigDecimal fiveHourLimit;
        BigDecimal weeklySettled;
        BigDecimal fiveHourSettled;
        if (!policies.isEmpty()) {
            QuotaPolicyRow policy = policies.getFirst();
            revision = policy.configRevision();
            globalEpoch = policy.globalResetEpoch();
            weeklyLimit = policy.sevenDayCostLimit();
            fiveHourLimit = policy.fiveHourCostLimit();
            weeklySettled = usedFraction(weeklyLimit, "0.10");
            fiveHourSettled = usedFraction(fiveHourLimit, "0.05");
        } else {
            revision = 1;
            globalEpoch = 1;
            weeklyLimit = new BigDecimal("150.000000000000");
            fiveHourLimit = new BigDecimal("30.000000000000");
            weeklySettled = new BigDecimal("0.000001000000");
            fiveHourSettled = new BigDecimal("0.000001000000");
        }
        Instant base = ctx.now.truncatedTo(ChronoUnit.SECONDS).minus(Duration.ofMinutes(1));
        Instant weekStart = base;
        Instant weekEnd = weekStart.plus(Duration.ofHours(168));
        Instant shortStart = base;
        Instant shortEnd = shortStart.plus(Duration.ofHours(5));
        UUID weekWindow = ctx.id("qa-quota-window:student:seven-day");
        UUID shortWindow = ctx.id("qa-quota-window:student:five-hour");
        insertQuotaWindow(ctx, weekWindow, accountId, revision, globalEpoch, "SEVEN_DAY", weekStart,
                weekEnd, weeklyLimit, weeklySettled);
        insertQuotaWindow(ctx, shortWindow, accountId, revision, globalEpoch, "FIVE_HOUR", shortStart,
                shortEnd, fiveHourLimit, fiveHourSettled);
        ctx.insert("""
                INSERT INTO public.account_llm_quota_state (
                    account_id, policy_revision, global_reset_epoch, account_reset_epoch,
                    seven_day_window_id, five_hour_window_id, last_used_at, row_version
                ) VALUES (?, ?, ?, 1, ?, ?, ?, 1)
                """, accountId, revision, globalEpoch, weekWindow, shortWindow, DemoContext.ts(ctx.now));
    }

    private static void ensureQuotaPolicy(DemoContext ctx) {
        var values = ctx.external.values();
        List<String> keys = List.of("APP_LLM_QUOTA_SEVEN_DAY_LIMIT_CREDIT",
                "APP_LLM_QUOTA_FIVE_HOUR_LIMIT_CREDIT", "APP_LLM_QUOTA_PRICING_VERSION");
        if (keys.stream().noneMatch(key -> values.getProperty(key) != null)) {
            return;
        }
        Integer existing = ctx.jdbc.queryForObject("SELECT count(*) FROM public.llm_quota_policy",
                Integer.class);
        if (existing != null && existing > 0) {
            return;
        }
        String pricingVersion = values.getProperty("APP_LLM_QUOTA_PRICING_VERSION");
        if (pricingVersion == null || pricingVersion.isBlank()) {
            throw new IllegalArgumentException("APP_LLM_QUOTA_PRICING_VERSION must be configured");
        }
        pricingVersion = pricingVersion.trim();
        BigDecimal sevenDay = quotaLimit(values.getProperty("APP_LLM_QUOTA_SEVEN_DAY_LIMIT_CREDIT"),
                "APP_LLM_QUOTA_SEVEN_DAY_LIMIT_CREDIT", "150");
        BigDecimal fiveHour = quotaLimit(values.getProperty("APP_LLM_QUOTA_FIVE_HOUR_LIMIT_CREDIT"),
                "APP_LLM_QUOTA_FIVE_HOUR_LIMIT_CREDIT", "30");
        int inserted = ctx.insert("""
                INSERT INTO public.llm_quota_policy (
                    singleton, seven_day_cost_limit, five_hour_cost_limit, cost_unit, pricing_version,
                    config_revision, global_reset_epoch, updated_by, updated_at
                ) VALUES (true, ?, ?, 'CREDIT', ?, 1, 1, NULL, ?)
                ON CONFLICT (singleton) DO NOTHING
                """, sevenDay, fiveHour, pricingVersion, DemoContext.ts(ctx.now));
        if (inserted == 1) {
            ctx.insert("""
                    INSERT INTO public.llm_quota_policy_change (
                        change_id, change_source, previous_config_revision, new_config_revision,
                        previous_global_reset_epoch, new_global_reset_epoch,
                        previous_seven_day_cost_limit, new_seven_day_cost_limit,
                        previous_five_hour_cost_limit, new_five_hour_cost_limit,
                        previous_pricing_version, new_pricing_version, reason, actor_id, occurred_at
                    ) VALUES (?, 'BOOTSTRAP_ENV', 0, 1, 0, 1, NULL, ?, NULL, ?, NULL, ?,
                        'Initial policy from environment', NULL, ?)
                    """, ctx.id("qa-quota-policy-change:demo"), sevenDay, fiveHour, pricingVersion,
                    DemoContext.ts(ctx.now));
        }
    }

    private static BigDecimal quotaLimit(String raw, String key, String fallback) {
        String value = raw == null || raw.isBlank() ? fallback : raw.trim();
        BigDecimal parsed;
        try {
            parsed = new BigDecimal(value).setScale(6, RoundingMode.UNNECESSARY);
        } catch (NumberFormatException | ArithmeticException failure) {
            throw new IllegalArgumentException(key + " must be a positive credit value", failure);
        }
        if (parsed.signum() <= 0) {
            throw new IllegalArgumentException(key + " must be a positive credit value");
        }
        return parsed;
    }

    private static BigDecimal usedFraction(BigDecimal limit, String fraction) {
        BigDecimal used = limit.multiply(new BigDecimal(fraction)).setScale(12, RoundingMode.DOWN);
        return used.signum() > 0 ? used : new BigDecimal("0.000000000001");
    }

    private static void insertQuotaWindow(DemoContext ctx, UUID windowId, UUID accountId, long revision,
            long globalEpoch, String type, Instant start, Instant end, BigDecimal limit, BigDecimal settled) {
        ctx.insert("""
                INSERT INTO public.account_llm_quota_window (
                    window_id, account_id, policy_revision, global_reset_epoch, account_reset_epoch,
                    window_type, window_start, window_end, cost_limit, reserved_cost, settled_cost, created_at
                ) VALUES (?, ?, ?, ?, 1, ?, ?, ?, ?, 0, ?, ?)
                """, windowId, accountId, revision, globalEpoch, type, DemoContext.ts(start),
                DemoContext.ts(end), limit, settled, DemoContext.ts(start));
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
            UUID questionVersionId, UUID answerId, UUID actorId, String state, Instant acceptedAt,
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
                ) VALUES (?, ?, ?, ?, ?, 'STUDENT', ?, ?, ?, 'TERMINAL', 1, NULL, NULL, NULL, 0,
                    ?, ?, ?, 1, 0, NULL, false, NULL, false, 'PROVIDER_DEFAULT',
                    'qa-generation-options-v1', ?)
                """, generationId, sessionId, questionVersionId, answerId, actorId, requestId, payloadHash,
                state, DemoContext.ts(acceptedAt.plus(Duration.ofMinutes(5))),
                DemoContext.ts(acceptedAt), DemoContext.ts(endedAt), DEFAULT_OPTIONS_FINGERPRINT);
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
            Instant occurredAt) {
        UUID eventId = ctx.id("qa-activity:" + sessionId + ":" + questionLogicalId);
        ctx.insert("""
                INSERT INTO public.qa_question_activity (
                    event_id, actor_id, actor_role_snapshot, counts_as_student, session_id,
                    question_id, question_version_id, course_id, section_id, material_version_id, occurred_at
                ) VALUES (?, ?, 'STUDENT', true, ?, ?, ?, ?, ?, ?, ?)
                """, eventId, actorId, sessionId, questionLogicalId, questionVersionId, courseId,
                sectionId, materialVersionId, DemoContext.ts(occurredAt));
        ctx.insert("""
                INSERT INTO public.student_question_projection (
                    event_id, session_id, question_id, account_id, occurred_at
                ) VALUES (?, ?, ?, ?, ?)
                """, eventId, sessionId, questionLogicalId, actorId, DemoContext.ts(occurredAt));
    }

    private static AttachmentSpec attachment(Prepared prepared, String key) {
        for (AttachmentSpec spec : prepared.attachments()) {
            if (spec.key().equals(key)) {
                return spec;
            }
        }
        throw new IllegalStateException("Missing demo QA attachment: " + key);
    }

    record Prepared(List<AttachmentSpec> attachments, List<UploadAsset> uploads) { }

    record AttachmentSpec(String key, UUID sessionId, UUID attachmentId, UUID objectId, UUID uploadId,
            UUID extractionId, String filename, String mediaType, String objectKey, long sizeBytes,
            String checksum, Instant storedAt, Instant expiresAt, boolean missingObject, String objectState,
            boolean uploaded, List<ExtractedUnit> segments) { }

    record UploadAsset(UUID objectId, String objectKey, String mediaType, byte[] content) { }

    record ExtractedUnit(String unitType, String unitRef, String text) { }

    record CitationSpec(DemoContext.MaterialRef material, String unitRef, Integer start, Integer end,
            String courseTitle) { }

    record CitationRow(UUID citationId, DemoContext.MaterialRef material) { }

    record ContextRef(String role, UUID versionId) {
        static ContextRef user(UUID versionId) {
            return new ContextRef("USER", versionId);
        }

        static ContextRef assistant(UUID versionId) {
            return new ContextRef("ASSISTANT", versionId);
        }
    }

    record QuotaPolicyRow(long configRevision, long globalResetEpoch, BigDecimal sevenDayCostLimit,
            BigDecimal fiveHourCostLimit) { }

    record FeedbackRow(UUID feedbackId, UUID submitterId, String targetType, UUID targetId,
            String targetLabel, String feedbackType, String description, String stage, long revision,
            UUID assigneeId, String assigneeName, String assigneeRole, String transferReason,
            UUID concludedById, String concludedByName, String concludedByRole, String conclusionResult,
            String conclusionBasis, Boolean conclusionNeedRevision, Instant concludedAt, Instant acceptedAt,
            UUID questionVersionId, UUID answerVersionId, List<UUID> citationIds, List<UUID> materialIds,
            Instant submittedAt, Instant updatedAt, String idempotencyKey) { }
}
