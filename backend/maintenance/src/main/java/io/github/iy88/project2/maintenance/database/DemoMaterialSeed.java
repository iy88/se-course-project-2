package io.github.iy88.project2.maintenance.database;

import com.aliyun.sdk.service.oss2.OSSClient;
import com.aliyun.sdk.service.oss2.exceptions.ServiceException;
import com.aliyun.sdk.service.oss2.models.HeadObjectRequest;
import com.aliyun.sdk.service.oss2.models.PutObjectRequest;
import com.aliyun.sdk.service.oss2.transport.BinaryData;
import io.github.iy88.project2.contracts.course.IndexMessageCodec;
import io.github.iy88.project2.contracts.course.PublicationPort;
import io.github.iy88.project2.material.extraction.DefaultMaterialTextExtractor;
import io.github.iy88.project2.material.extraction.MaterialExtractionLimits;
import io.github.iy88.project2.material.extraction.MaterialExtractions;
import io.github.iy88.project2.material.extraction.MaterialTextExtractor;
import io.github.iy88.project2.material.tasks.MaterialTasks;
import io.github.iy88.project2.oss.OssConnection;

import java.io.IOException;
import java.io.InputStream;
import java.nio.charset.StandardCharsets;
import java.time.Duration;
import java.time.Instant;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.UUID;

final class DemoMaterialSeed {
    private static final String[] LIBRARY_FILES = {
            "guide.pdf", "sites.jpg", "field.docx", "observations.xlsx", "curve.png", "seminar.pptx",
            "safety.pdf", "scale.pdf", "wind.pdf", "cloud.pdf", "archive.docx", "permit.docx",
            "draft.docx", "windlog.docx"
    };
    private static final String[] LIBRARY_NAMES = {
            "同一时刻，哪里更热？", "广场到水岸的观测样带", "微气候现场记录单", "校园三点同步气温记录",
            "六个时刻的气温变化", "从一条样带到城市热岛", "高温观测安全简报", "尺度与参照站选择",
            "辨别来风方向", "云量记录与修订", "旧广场观测点交接单", "夜间观测值班表",
            "暴雨后样地复测计划", "风向记录卡"
    };
    private static final String NORMAL_REVIEW_REASON = "已核对课堂使用范围、单位及文件内容。";
    private static final String NORMAL_APPROVE = "APPROVED";
    // The main course prepares these candidates as confirmed, READY inputs to the joint review flow.
    private static final Set<String> JOINT_FIRST_PUBLISH_FILES = Set.of(
            "guide.pdf", "sites.jpg", "field.docx", "observations.xlsx", "curve.png", "seminar.pptx",
            "safety.pdf");
    private static final MaterialExtractionLimits EXTRACTION_LIMITS =
            new MaterialExtractionLimits(104_857_600L, 268_435_456L, List.of());
    private static final IndexMessageCodec INDEX_CODEC = new IndexMessageCodec();

    private DemoMaterialSeed() { }

    static Prepared prepare(DemoContext ctx) throws IOException {
        Map<String, byte[]> assets = new LinkedHashMap<>();
        for (String fileName : allFileNames()) {
            assets.put(fileName, readAsset(fileName));
        }
        ctx.catalog = DemoCourseCatalog.read();
        List<MaterialPlan> plans = materialPlans();
        for (String key : DemoCourseCatalog.KEYS) {
            var entry = ctx.catalog.get(key);
            var course = entry.course();
            addHandout(assets, plans, course.name(), course.fileName(), course.handout());
            addHandout(assets, plans, course.name(), entry.supplement().fileName(), entry.supplement().handout());
        }
        MaterialTextExtractor extractor = new DefaultMaterialTextExtractor(EXTRACTION_LIMITS);
        Map<String, PreparedExtraction> extractions = new LinkedHashMap<>();
        for (var entry : assets.entrySet()) {
            MaterialTextExtractor.Result result = extractor.extract(entry.getKey(), mediaType(entry.getKey()),
                    entry.getValue());
            extractions.put(entry.getKey(), new PreparedExtraction(result,
                    MaterialExtractions.contentHash(result.units())));
        }
        Map<String, Map<Integer, VersionRef>> refs = buildRefs(ctx, plans);
        for (MaterialPlan plan : plans) {
            for (VersionPlan version : plan.versions()) {
                VersionRef ref = refs.get(plan.materialKey()).get(version.versionNo());
                ctx.materials.put(version.fileName(), new DemoContext.MaterialRef(ref.materialId(),
                        ref.versionId(), ref.fileId(), ref.objectId(), version.fileName(), plan.name(),
                        mediaType(version.fileName()), assets.get(version.fileName()).length,
                        version.versionNo()));
            }
        }
        return new Prepared(Map.copyOf(assets), List.copyOf(plans), refs, Map.copyOf(extractions));
    }

    private static void addHandout(Map<String, byte[]> assets, List<MaterialPlan> plans, String course,
            String file, DemoCourseCatalog.Handout handout) throws IOException {
        assets.put(file, DemoHandout.encode(course, handout));
        VersionPlan candidate = new VersionPlan(file, 1, course + " · " + handout.title(),
                "EDITING", false, null, null, null, true);
        plans.add(new MaterialPlan(file, handout.title(), List.of(candidate)));
    }

    static void upload(DemoContext ctx, Prepared prepared) throws IOException {
        uploadMissingObjects(ctx, prepared.assets(), prepared.refs());
    }

    static void insert(DemoContext ctx, Prepared prepared) {
        insertRows(ctx, prepared.plans(), prepared.refs(), prepared.assets(), prepared.extractions());
    }

    private static List<String> allFileNames() {
        List<String> names = new ArrayList<>(List.of(LIBRARY_FILES));
        names.add("corrected.docx");
        return names;
    }

    private static byte[] readAsset(String fileName) throws IOException {
        try (InputStream stream = DemoMaterialSeed.class.getResourceAsStream("/demo/assets/" + fileName)) {
            if (stream == null) {
                throw new IOException("Missing packaged demo asset: " + fileName);
            }
            return stream.readAllBytes();
        }
    }

    private static String mediaType(String fileName) {
        String extension = fileName.substring(fileName.lastIndexOf('.') + 1);
        return switch (extension) {
            case "pdf" -> "application/pdf";
            case "png" -> "image/png";
            case "jpg" -> "image/jpeg";
            case "docx" -> "application/vnd.openxmlformats-officedocument.wordprocessingml.document";
            case "xlsx" -> "application/vnd.openxmlformats-officedocument.spreadsheetml.sheet";
            case "pptx" -> "application/vnd.openxmlformats-officedocument.presentationml.presentation";
            default -> throw new IllegalArgumentException("Unsupported demo file: " + fileName);
        };
    }

    private static List<MaterialPlan> materialPlans() {
        List<MaterialPlan> plans = new ArrayList<>();
        for (int index = 0; index < LIBRARY_FILES.length; index++) {
            String fileName = LIBRARY_FILES[index];
            String name = LIBRARY_NAMES[index];
            String note = "校园微气候调查 · " + name + "（课堂版）";
            if (fileName.equals("field.docx")) {
                VersionPlan first = new VersionPlan("field.docx", 1, note, "SUPERSEDED", true,
                        NORMAL_APPROVE, NORMAL_REVIEW_REASON, null, true);
                VersionPlan revised = new VersionPlan("corrected.docx", 2,
                        "根据学生反馈，新增基准读数、仪器偏差和复核人栏。", "EDITING", false,
                        null, null, null, false);
                plans.add(new MaterialPlan("field.docx", name, List.of(first, revised)));
                continue;
            }
            if (JOINT_FIRST_PUBLISH_FILES.contains(fileName)) {
                VersionPlan version = new VersionPlan(fileName, 1, note, "EDITING", false, null, null, null, true);
                plans.add(new MaterialPlan(fileName, name, List.of(version)));
                continue;
            }
            VersionPlan version = switch (fileName) {
                case "scale.pdf" -> new VersionPlan(fileName, 1, note, "PENDING_REVIEW", false, null, null,
                        null, true);
                case "wind.pdf" -> new VersionPlan(fileName, 1, note, "REJECTED", true, "REJECTED",
                        "缺少风向标读数示意图，请补充箭头说明。", null, true);
                case "cloud.pdf" -> new VersionPlan(fileName, 1, note, "WITHDRAWN", false, null, null,
                        "补录观测时段的云量变化后再提交。", true);
                case "archive.docx" -> new VersionPlan(fileName, 1, note, "OFF_SHELF", true, NORMAL_APPROVE,
                        NORMAL_REVIEW_REASON, null, true);
                case "draft.docx" -> new VersionPlan(fileName, 1, note, "EDITING", false, null, null,
                        null, true);
                default -> new VersionPlan(fileName, 1, note, "APPROVED_PENDING_PUBLICATION", true,
                        NORMAL_APPROVE, NORMAL_REVIEW_REASON, null, true);
            };
            plans.add(new MaterialPlan(fileName, name, List.of(version)));
        }
        return plans;
    }

    private static Map<String, Map<Integer, VersionRef>> buildRefs(DemoContext ctx, List<MaterialPlan> plans) {
        Map<String, Map<Integer, VersionRef>> refs = new LinkedHashMap<>();
        for (MaterialPlan plan : plans) {
            Map<Integer, VersionRef> versions = new LinkedHashMap<>();
            for (VersionPlan version : plan.versions()) {
                String versionKey = plan.materialKey() + ":" + version.versionNo();
                UUID materialId = ctx.id("material:" + plan.materialKey());
                UUID versionId = ctx.id("material-version:" + versionKey);
                UUID objectId = ctx.id("material-object:" + versionKey);
                UUID ticketId = ctx.id("material-ticket:" + versionKey);
                UUID fileId = ctx.id("material-file:" + versionKey);
                versions.put(version.versionNo(), new VersionRef(versionKey, materialId, versionId, objectId,
                        ticketId, fileId));
            }
            refs.put(plan.materialKey(), versions);
        }
        return refs;
    }

    private static void uploadMissingObjects(DemoContext ctx, Map<String, byte[]> assets,
            Map<String, Map<Integer, VersionRef>> refs) throws IOException {
        String prefix = ctx.external.required("OSS_PREFIX");
        String bucket = ctx.external.required("OSS_MATERIAL_BUCKET");
        if (!bucket.matches("[a-z0-9][a-z0-9-]{1,61}[a-z0-9]")) {
            throw new IllegalArgumentException("Invalid OSS_MATERIAL_BUCKET");
        }
        List<Upload> uploads = new ArrayList<>();
        for (var entry : refs.entrySet()) {
            String fileName = entry.getKey();
            for (var versionEntry : entry.getValue().entrySet()) {
                VersionRef ref = versionEntry.getValue();
                Integer existing = ctx.jdbc.queryForObject(
                        "SELECT count(*) FROM public.material_object WHERE id = ?", Integer.class, ref.objectId());
                if (existing != null && existing > 0) {
                    continue;
                }
                String sourceName = fileName.equals("field.docx") && versionEntry.getKey() == 2
                        ? "corrected.docx" : fileName;
                uploads.add(new Upload(prefix + "/material/original/" + ref.objectId(),
                        mediaType(sourceName), assets.get(sourceName)));
            }
        }
        if (uploads.isEmpty()) {
            return;
        }
        String region = ctx.external.required("OSS_REGION");
        String endpoint = ctx.external.required("OSS_ENDPOINT");
        String accessKey = ctx.external.required("OSS_ACCESS_KEY_ID");
        String secret = ctx.external.required("OSS_ACCESS_KEY_SECRET");
        try (OSSClient client = OssConnection.open(region, endpoint, accessKey, secret)) {
            for (Upload upload : uploads) {
                if (alreadyUploaded(client, bucket, upload)) {
                    continue;
                }
                client.putObject(PutObjectRequest.newBuilder()
                        .bucket(bucket)
                        .key(upload.key())
                        .contentType(upload.mediaType())
                        .contentLength(upload.content().length)
                        .body(BinaryData.fromBytes(upload.content()))
                        .build());
            }
        } catch (Exception failure) {
            throw new IOException("Cannot upload demo materials", failure);
        }
    }

    private static boolean alreadyUploaded(OSSClient client, String bucket, Upload upload) {
        try {
            var head = client.headObject(HeadObjectRequest.newBuilder().bucket(bucket).key(upload.key()).build());
            return head != null && head.contentLength() != null
                    && head.contentLength() == upload.content().length;
        } catch (RuntimeException failure) {
            ServiceException missing = ServiceException.asCause(failure);
            if (missing != null && missing.statusCode() == 404) {
                return false;
            }
            throw failure;
        }
    }

    private static void insertRows(DemoContext ctx, List<MaterialPlan> plans,
            Map<String, Map<Integer, VersionRef>> refs, Map<String, byte[]> assets,
            Map<String, PreparedExtraction> extractions) {
        UUID field0 = ctx.account("field0").id();
        UUID review = ctx.account("review").id();
        for (MaterialPlan plan : plans) {
            Instant materialCreated = ctx.next();
            String maintainerKey = plan.materialKey().equals("windlog.docx") ? "field2" : "field0";
            UUID maintainer = ctx.account(maintainerKey).id();
            boolean restricted = plan.materialKey().equals("windlog.docx");
            long materialRowVersion = restricted ? 3 : 1;
            long sourceRevision = plan.materialKey().equals("field.docx") ? 1
                    : plan.materialKey().equals("archive.docx") ? 2 : 0;
            ctx.insert("""
                    INSERT INTO public.material (
                        id, name, current_maintainer_id, restrict_new_binding, created_by, created_at,
                        row_version, source_revision
                    ) VALUES (?, ?, ?, ?, ?, ?, ?, ?)
                    ON CONFLICT DO NOTHING
                    """, ctx.id("material:" + plan.materialKey()), plan.name(), maintainer, restricted, field0,
                    DemoContext.ts(materialCreated), materialRowVersion, sourceRevision);
            for (VersionPlan version : plan.versions()) {
                VersionRef ref = refs.get(plan.materialKey()).get(version.versionNo());
                insertVersion(ctx, plan, version, ref, assets.get(version.fileName()), sourceRevision,
                        extractions.get(version.fileName()));
            }
        }
        insertTakedowns(ctx, refs, field0, review);
        insertMaterialAudit(ctx, field0, review);
    }

    private static long revision(VersionPlan version) {
        return switch (version.status()) {
            case "EDITING" -> 1;
            case "PENDING_REVIEW" -> 2;
            case "APPROVED_PENDING_PUBLICATION" -> 3;
            case "REJECTED", "WITHDRAWN" -> 3;
            case "OFF_SHELF", "SUPERSEDED" -> 5;
            default -> 3;
        };
    }

    private static void insertVersion(DemoContext ctx, MaterialPlan plan, VersionPlan version,
            VersionRef ref, byte[] bytes, long sourceRevision, PreparedExtraction preparedExtraction) {
        UUID field0 = ctx.account("field0").id();
        String prefix = ctx.external.required("OSS_PREFIX");
        String fileName = version.fileName();
        String media = mediaType(fileName);
        String checksum = DemoContext.sha256Hex(bytes);
        String fingerprint = DemoContext.sha256Hex(ref.fileId() + ":" + ref.objectId());
        boolean editable = "EDITING".equals(version.status());
        Instant created = ctx.next();
        Instant submitted = editable ? null : ctx.next();
        Instant decided = version.hasReview() ? ctx.next() : null;
        Instant withdrawn = null;
        Instant effective = null;
        if ("WITHDRAWN".equals(version.status())) {
            withdrawn = ctx.next();
        } else if ("SUPERSEDED".equals(version.status())) {
            effective = ctx.next();
        } else if ("OFF_SHELF".equals(version.status())) {
            effective = ctx.next();
            withdrawn = ctx.next();
        }
        boolean frozen = NORMAL_APPROVE.equals(version.reviewDecision());
        ctx.insert("""
                INSERT INTO public.material_version (
                    id, material_id, version_no, version_status, version_note, submitted_at,
                    effective_at, file_set_fingerprint, index_input_digest, withdrawn_at,
                    withdraw_reason, created_by, created_at, row_version
                ) VALUES (?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?)
                ON CONFLICT DO NOTHING
                """, ref.versionId(), ref.materialId(), version.versionNo(), version.status(),
                version.versionNote(), submitted == null ? null : DemoContext.ts(submitted),
                effective == null ? null : DemoContext.ts(effective),
                editable ? null : fingerprint, frozen ? preparedExtraction.contentHash() : null,
                withdrawn == null ? null : DemoContext.ts(withdrawn),
                version.withdrawReason(), field0, DemoContext.ts(created), revision(version));
        ctx.insert("""
                INSERT INTO public.material_object (
                    id, object_key, object_status, media_type, size_bytes, checksum,
                    checksum_algorithm, created_at
                ) VALUES (?, ?, 'CONFIRMED', ?, ?, ?, 'SHA-256', ?)
                ON CONFLICT DO NOTHING
                """, ref.objectId(), prefix + "/material/original/" + ref.objectId(), media,
                (long) bytes.length, checksum, DemoContext.ts(created));
        UUID requestId = version.createRequest()
                ? ctx.id("material-create-request:" + ref.versionKey())
                : ctx.id("material-upload-request:" + ref.versionKey());
        ctx.insert("""
                INSERT INTO public.material_upload_ticket (
                    id, object_id, issuer_id, version_id, request_id, file_name, declared_size,
                    media_type, declared_checksum, checksum_algorithm, expires_at, created_at
                ) VALUES (?, ?, ?, ?, ?, ?, ?, ?, NULL, NULL, ?, ?)
                ON CONFLICT DO NOTHING
                """, ref.ticketId(), ref.objectId(), field0, ref.versionId(), requestId,
                fileName, (long) bytes.length, media,
                DemoContext.ts(created.plus(Duration.ofHours(24))), DemoContext.ts(created));
        ctx.insert("""
                INSERT INTO public.material_file (
                    id, version_id, upload_id, object_id, file_name, media_type, size_bytes,
                    checksum, upload_status, extraction_status, created_at
                ) VALUES (?, ?, ?, ?, ?, ?, ?, ?, 'CONFIRMED', 'READY', ?)
                ON CONFLICT DO NOTHING
                """, ref.fileId(), ref.versionId(), ref.ticketId(), ref.objectId(), fileName, media,
                (long) bytes.length, checksum, DemoContext.ts(created));
        if (version.createRequest()) {
            String digestInput = plan.name() + "|" + version.versionNote() + "|" + fileName + "|"
                    + media + "|" + bytes.length + "|null|null";
            ctx.insert("""
                    INSERT INTO public.material_create_request (
                        issuer_id, request_id, request_digest, material_id, version_id, created_at
                    ) VALUES (?, ?, ?, ?, ?, ?)
                    ON CONFLICT DO NOTHING
                    """, field0, requestId, DemoContext.sha256Hex(digestInput), ref.materialId(),
                    ref.versionId(), DemoContext.ts(created));
        }
        insertExtraction(ctx, ref, fingerprint, created, preparedExtraction);
        if (version.hasReview()) {
            UUID review = ctx.account("review").id();
            ctx.insert("""
                    INSERT INTO public.material_review (
                        id, version_id, review_decision, reason, visible_reason_summary,
                        reviewer_id, reviewer_role, decided_at
                    ) VALUES (?, ?, ?, ?, NULL, ?, 'ADMIN', ?)
                    ON CONFLICT DO NOTHING
                    """, ctx.id("material-review:" + ref.versionKey()), ref.versionId(),
                    version.reviewDecision(), version.reviewReason(), review,
                    DemoContext.ts(decided));
        }
        if ("APPROVED_PENDING_PUBLICATION".equals(version.status())) {
            insertIndexTask(ctx, ref, sourceRevision, fingerprint, preparedExtraction, decided);
        }
    }

    private static void insertExtraction(DemoContext ctx, VersionRef ref, String fingerprint, Instant created,
            PreparedExtraction prepared) {
        UUID extractionId = ctx.id("material-extraction:" + ref.versionKey() + ":0");
        MaterialTextExtractor.Result result = prepared.result();
        long chars = 0;
        for (MaterialTextExtractor.Unit unit : result.units()) {
            chars += unit.text().length();
        }
        ctx.insert("""
                INSERT INTO public.material_extraction (
                    id, material_version_id, material_id, source_file_set_fingerprint, attempt,
                    extraction_status, extractor_name, extractor_version, block_count, char_count,
                    content_hash, started_at, finished_at, next_attempt_at, created_at
                ) VALUES (?, ?, ?, ?, 0, 'READY', ?, ?, ?, ?, ?, ?, ?, ?, ?)
                ON CONFLICT DO NOTHING
                """, extractionId, ref.versionId(), ref.materialId(), fingerprint,
                result.extractorName(), result.extractorVersion(), result.units().size(),
                (int) Math.min(Integer.MAX_VALUE, chars), prepared.contentHash(), DemoContext.ts(created),
                DemoContext.ts(created), DemoContext.ts(ctx.now), DemoContext.ts(created));
        int ordinal = 1;
        for (MaterialTextExtractor.Unit unit : result.units()) {
            ctx.insert("""
                    INSERT INTO public.material_extraction_block (
                        extraction_id, ordinal, unit_type, unit_ref, file_id, object_id, text
                    ) VALUES (?, ?, ?, ?, ?, ?, ?)
                    ON CONFLICT DO NOTHING
                    """, extractionId, ordinal++, unit.unitType(), unit.unitRef(), ref.fileId(),
                    ref.objectId(), unit.text());
        }
    }

    private static void insertIndexTask(DemoContext ctx, VersionRef ref, long sourceRevision, String fingerprint,
            PreparedExtraction prepared, Instant decided) {
        var candidate = new PublicationPort.Candidate(PublicationPort.Kind.MATERIAL, ref.materialId(), ref.versionId(),
                sourceRevision + 1, prepared.contentHash());
        var intent = new PublicationPort.Intent(candidate, null, sourceRevision, fingerprint);
        var routed = INDEX_CODEC.encode(intent);
        UUID taskId = UUID.nameUUIDFromBytes((MaterialTasks.INDEX_WRITE_TYPE + ":" + ref.versionId())
                .getBytes(StandardCharsets.UTF_8));
        String dedupe = DemoContext.sha256Hex(routed.routingKey() + ":" + routed.payloadRef());
        Instant due = ctx.now.minusSeconds(1);
        ctx.insert("""
                INSERT INTO public.async_outbox (
                    message_id, recovery_epoch, kind, schema_version, producer, source_type,
                    source_id, source_version, event_or_task_id, destination, routing_key,
                    dispatch_no, payload_ref, dedupe_digest, correlation_id, causation_id,
                    created_at, available_at, publish_state, publish_attempts, next_publish_at
                ) VALUES (?, ?, 'TASK', '1', ?, ?, ?, ?, ?, ?, ?, 1, ?, ?, NULL, NULL, ?, ?, 'PENDING', 0, ?)
                ON CONFLICT DO NOTHING
                """, ctx.id("outbox:material-index:" + ref.versionId()), ctx.recoveryEpoch,
                MaterialTasks.PRODUCER, MaterialTasks.INDEX_WRITE_TYPE, ref.materialId(),
                candidate.publicationEpoch(), taskId, IndexMessageCodec.DESTINATION, routed.routingKey(),
                routed.payloadRef(), dedupe, DemoContext.ts(due), DemoContext.ts(due), DemoContext.ts(due));
        Instant attemptDue = ctx.now.minusSeconds(10);
        ctx.insert("""
                INSERT INTO public.search_index_attempt (
                    kind, subject_id, candidate_id, publication_epoch, attempt, input_digest,
                    source_revision, file_set_fingerprint, status, next_attempt_at, created_at, updated_at
                ) VALUES ('MATERIAL', ?, ?, ?, 1, ?, ?, ?, 'PENDING', ?, ?, ?)
                ON CONFLICT DO NOTHING
                """, ref.materialId(), ref.versionId(), candidate.publicationEpoch(), candidate.inputDigest(),
                sourceRevision, fingerprint, DemoContext.ts(attemptDue), DemoContext.ts(attemptDue),
                DemoContext.ts(attemptDue));
    }

    private static void insertTakedowns(DemoContext ctx, Map<String, Map<Integer, VersionRef>> refs,
            UUID field0, UUID review) {
        String impactFingerprint = DemoContext.digestParts(List.of());
        UUID archiveVersion = refs.get("archive.docx").get(1).versionId();
        UUID permitVersion = refs.get("permit.docx").get(1).versionId();
        UUID windlogVersion = refs.get("windlog.docx").get(1).versionId();
        Instant archiveRequest = ctx.next();
        Instant archiveConfirm = ctx.next();
        Instant archiveDecided = ctx.next();
        ctx.insert(takedownSql(), ctx.id("takedown:archive.docx:approved"), ctx.id("material:archive.docx"),
                archiveVersion, field0, "APPROVED", "原喷泉周边已围挡，旧点位不再开放。",
                impactFingerprint, snapshot(impactFingerprint, archiveVersion), archiveVersion,
                DemoContext.ts(archiveConfirm), review, "ADMIN", DemoContext.ts(archiveDecided),
                "旧点位停用，归档本版。", archiveVersion, null, DemoContext.ts(archiveRequest));
        Instant permitRequest = ctx.next();
        Instant permitConfirm = ctx.next();
        ctx.insert(takedownSql(), ctx.id("takedown:permit.docx:open"), ctx.id("material:permit.docx"),
                permitVersion, field0, "OPEN", "夜间入场时间变更，需重新确认安排。",
                impactFingerprint, snapshot(impactFingerprint, permitVersion), permitVersion,
                DemoContext.ts(permitConfirm), null, null, null, null, null, null,
                DemoContext.ts(permitRequest));
        Instant windlogWithdraw = ctx.next();
        Instant windlogWithdrawTime = ctx.next();
        ctx.insert(takedownSql(), ctx.id("takedown:windlog.docx:withdraw"), ctx.id("material:windlog.docx"),
                windlogVersion, field0, "WITHDRAWN", "误将风向卡当作风速表，撤回申请。",
                null, null, null, null, null, null, DemoContext.ts(windlogWithdrawTime), null, null, null,
                DemoContext.ts(windlogWithdraw));
        Instant windlogRejectRequest = ctx.next();
        Instant windlogRejectConfirm = ctx.next();
        Instant windlogRejectDecided = ctx.next();
        ctx.insert(takedownSql(), ctx.id("takedown:windlog.docx:reject"), ctx.id("material:windlog.docx"),
                windlogVersion, field0, "REJECTED", "申请整合风速与风向记录卡。",
                impactFingerprint, snapshot(impactFingerprint, windlogVersion), windlogVersion,
                DemoContext.ts(windlogRejectConfirm), review, "ADMIN", DemoContext.ts(windlogRejectDecided),
                "申请整合风速与风向记录卡。", null, null, DemoContext.ts(windlogRejectRequest));
    }

    private static String takedownSql() {
        return """
                INSERT INTO public.material_takedown_request (
                    id, material_id, target_version_id, requested_by, takedown_status, reason,
                    impact_fingerprint, impact_snapshot, impact_confirmed_version_id, impact_confirmed_at,
                    reviewer_id, reviewer_role, decided_at, decision_reason, decided_version_id,
                    auto_withdrawn_version_id, created_at
                ) VALUES (?, ?, ?, ?, ?, ?, ?, CAST(? AS jsonb), ?, ?, ?, ?, ?, ?, ?, ?, ?)
                ON CONFLICT DO NOTHING
                """;
    }

    private static String snapshot(String fingerprint, UUID versionId) {
        return "{\"fingerprint\":\"" + fingerprint + "\",\"targetVersionId\":\""
                + versionId + "\"}";
    }

    private static void insertMaterialAudit(DemoContext ctx, UUID field0, UUID review) {
        Instant changed = ctx.next();
        ctx.insert("""
                INSERT INTO public.material_change_log (
                    id, material_id, change_type, actor_id, actor_role, before_value, after_value,
                    reason, occurred_at
                ) VALUES (?, ?, 'MAINTAINER_CHANGED', ?, 'ADMIN', ?, ?, ?, ?)
                ON CONFLICT DO NOTHING
                """, ctx.id("material-change:windlog.docx:maintainer"), ctx.id("material:windlog.docx"),
                review, field0.toString(), ctx.account("field2").id().toString(),
                "风场课程恢复开放，由沈禾接手观测卡修订。", DemoContext.ts(changed));
        Instant restricted = ctx.next();
        ctx.insert("""
                INSERT INTO public.material_change_log (
                    id, material_id, change_type, actor_id, actor_role, before_value, after_value,
                    reason, occurred_at
                ) VALUES (?, ?, 'RESTRICTION_ENABLED', ?, 'ADMIN', 'false', 'true', NULL, ?)
                ON CONFLICT DO NOTHING
                """, ctx.id("material-change:windlog.docx:restriction"), ctx.id("material:windlog.docx"),
                review, DemoContext.ts(restricted));
    }

    private record MaterialPlan(String materialKey, String name, List<VersionPlan> versions) { }

    private record VersionPlan(String fileName, int versionNo, String versionNote, String status,
            boolean hasReview, String reviewDecision, String reviewReason, String withdrawReason,
            boolean createRequest) { }

    private record VersionRef(String versionKey, UUID materialId, UUID versionId, UUID objectId,
            UUID ticketId, UUID fileId) { }

    private record Upload(String key, String mediaType, byte[] content) { }

    record Prepared(Map<String, byte[]> assets, List<MaterialPlan> plans,
            Map<String, Map<Integer, VersionRef>> refs, Map<String, PreparedExtraction> extractions) { }

    record PreparedExtraction(MaterialTextExtractor.Result result, String contentHash) { }
}
