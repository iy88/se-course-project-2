package io.github.iy88.project2.maintenance.database;

import java.time.Instant;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.UUID;

final class DemoCourseRows {
    private DemoCourseRows() { }

    static void insertProgramMaintainers(DemoContext ctx, String key, UUID courseId, Instant created,
            Instant collaborate, boolean keepCreator) {
        insertMaintainerEvent(ctx, courseId, "field0", "ADDED", "field0", "TEACHER", created);
        if (keepCreator) {
            insertCourseMaintainer(ctx, courseId, "field0", "field0", created);
        }
        insertCourseMaintainer(ctx, courseId, "field1", "field0", collaborate);
        insertMaintainerEvent(ctx, courseId, "field1", "ADDED", "field0", "TEACHER", collaborate);
        insertCourseMaintainer(ctx, courseId, "field2", "field0", collaborate);
        insertMaintainerEvent(ctx, courseId, "field2", "ADDED", "field0", "TEACHER", collaborate);
    }

    static void insertCourseMaintainer(DemoContext ctx, UUID courseId, String accountKey,
            String grantedByKey, Instant grantedAt) {
        ctx.insert("""
                INSERT INTO public.course_maintainer (id, course_id, account_id, granted_by, granted_at)
                VALUES (?, ?, ?, ?, ?)
                ON CONFLICT DO NOTHING
                """, ctx.id("course-maintainer:" + courseId + ":" + ctx.account(accountKey).id()), courseId,
                ctx.account(accountKey).id(), ctx.account(grantedByKey).id(), DemoContext.ts(grantedAt));
    }

    static void contextInsertTransfers(DemoContext ctx, UUID itemId, String itemKey,
            Instant requestedA, Instant resolvedA, Instant requestedB, Instant resolvedB) {
        ctx.insert("""
                INSERT INTO public.course_maintenance_transfer (
                    id, item_id, from_account_id, target_account_id, status, requested_at,
                    resolved_at, close_reason
                ) VALUES (?, ?, ?, ?, 'REJECTED', ?, ?, NULL)
                ON CONFLICT DO NOTHING
                """, ctx.id("maintenance-transfer:" + itemKey + ":a"), itemId,
                ctx.account("field0").id(), ctx.account("field1").id(), DemoContext.ts(requestedA),
                DemoContext.ts(resolvedA));
        ctx.insert("""
                INSERT INTO public.course_maintenance_transfer (
                    id, item_id, from_account_id, target_account_id, status, requested_at,
                    resolved_at, close_reason
                ) VALUES (?, ?, ?, ?, 'ACCEPTED', ?, ?, NULL)
                ON CONFLICT DO NOTHING
                """, ctx.id("maintenance-transfer:" + itemKey + ":b"), itemId,
                ctx.account("field0").id(), ctx.account("field2").id(), DemoContext.ts(requestedB),
                DemoContext.ts(resolvedB));
    }

    static void insertMaintainerEvent(DemoContext ctx, UUID courseId, String accountKey,
            String changeType, String actorKey, String actorRole, Instant occurredAt) {
        UUID id = ctx.id("maintainer-event:" + courseId + ":" + accountKey + ":" + changeType);
        ctx.insert("""
                INSERT INTO public.course_maintainer_event (
                    id, course_id, account_id, change_type, actor_id, actor_role, occurred_at
                ) VALUES (?, ?, ?, ?, ?, ?, ?)
                ON CONFLICT DO NOTHING
                """, id, courseId, ctx.account(accountKey).id(), changeType, ctx.account(actorKey).id(),
                actorRole, DemoContext.ts(occurredAt));
    }

    static boolean insertCourse(DemoContext ctx, UUID courseId, String name, Instant createdAt,
            long draftRevision, long rowVersion, UUID currentPublishedContentId, Instant firstPublishedAt,
            long publicationEpoch, String publicationStatus, String lastError) {
        int inserted = ctx.insert("""
                INSERT INTO public.course (
                    id, name, created_by, created_at, current_published_content_id, draft_revision,
                    row_version, first_published_at, publication_epoch, publication_status,
                    last_publication_error, updated_at
                ) VALUES (?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?)
                ON CONFLICT DO NOTHING
                """, courseId, name, ctx.account("field0").id(), DemoContext.ts(createdAt),
                currentPublishedContentId, draftRevision, rowVersion,
                firstPublishedAt == null ? null : DemoContext.ts(firstPublishedAt), publicationEpoch,
                publicationStatus, lastError, DemoContext.ts(createdAt));
        return inserted == 1;
    }

    static void updateCourseActivity(DemoContext ctx, UUID courseId, UUID currentPublishedContentId,
            long publicationEpoch, String publicationStatus, Instant firstPublishedAt, Instant updatedAt) {
        ctx.jdbc.update("""
                UPDATE public.course
                SET current_published_content_id = ?, publication_epoch = ?, publication_status = ?,
                    first_published_at = ?, updated_at = ?
                WHERE id = ?
                """, currentPublishedContentId, publicationEpoch, publicationStatus,
                firstPublishedAt == null ? null : DemoContext.ts(firstPublishedAt),
                DemoContext.ts(updatedAt), courseId);
    }

    static UUID insertCategory(DemoContext ctx, String key, String name, Instant time) {
        UUID id = ctx.id("category:" + key);
        insertDirectoryRow(ctx, "course_category", id, name, null, true, time);
        return id;
    }

    static void insertDirectoryRow(DemoContext ctx, String table, UUID id, String name, UUID courseId,
            boolean active, Instant time) {
        String sql = "INSERT INTO public." + table + " ("
                + "id, name, normalized_name, status, directory_revision, proposed_for_course_id,"
                + " sort_order, updated_at"
                + ") VALUES (?, ?, ?, ?, ?, ?, 0, ?) ON CONFLICT DO NOTHING";
        ctx.insert(sql, id, name, normalize(name), active ? "ACTIVE" : "PROPOSED", active ? 1L : 0L,
                courseId, DemoContext.ts(time));
    }

    static String normalize(String value) {
        return value == null ? "" : value.trim().replaceAll("\\s+", " ").toLowerCase(Locale.ROOT);
    }

    static void insertContent(DemoContext ctx, String courseKey, String copyKey, UUID contentId,
            UUID courseId, String kind, long revision, String name, String intro, UUID categoryId,
            List<UUID> tagIds, List<ChapterData> chapters, List<BindingSpec> bindings,
            Map<String, List<ReferenceSpec>> refsBySection, Instant createdAt) {
        var cover = ctx.covers.get(courseKey);
        if (cover == null) {
            throw new IllegalStateException("Missing demo course cover: " + courseKey);
        }
        ctx.insert("""
                INSERT INTO public.course_content (
                    id, course_id, kind, revision, name, intro, cover_object_key, cover_media_type,
                    category_id, created_at
                ) VALUES (?, ?, ?, ?, ?, ?, ?, ?, ?, ?)
                ON CONFLICT DO NOTHING
                """, contentId, courseId, kind, revision, name, intro, cover.objectKey(), cover.mediaType(),
                categoryId, DemoContext.ts(createdAt));
        for (int chapterIndex = 0; chapterIndex < chapters.size(); chapterIndex++) {
            ChapterData chapter = chapters.get(chapterIndex);
            UUID chapterId = ctx.id(courseKey + ":chapter:" + chapterIndex);
            ctx.insert("""
                    INSERT INTO public.course_chapter (id, chapter_id, content_id, seq, title)
                    VALUES (?, ?, ?, ?, ?)
                    ON CONFLICT DO NOTHING
                    """, ctx.id(courseKey + ":chapter-row:" + copyKey + ":" + chapterIndex), chapterId,
                    contentId, chapterIndex, chapter.title());
            for (int sectionIndex = 0; sectionIndex < chapter.sections().size(); sectionIndex++) {
                SectionData section = chapter.sections().get(sectionIndex);
                UUID sectionId = ctx.id(courseKey + ":section:" + chapterIndex + ":" + sectionIndex);
                ctx.insert("""
                        INSERT INTO public.course_section (
                            id, section_id, content_id, chapter_id, seq, title, body_markdown
                        ) VALUES (?, ?, ?, ?, ?, ?, ?)
                        ON CONFLICT DO NOTHING
                        """, ctx.id(courseKey + ":section-row:" + copyKey + ":" + chapterIndex + ":"
                                + sectionIndex), sectionId, contentId, chapterId, sectionIndex,
                        section.title(), section.markdown());
            }
        }
        for (int index = 0; index < tagIds.size(); index++) {
            ctx.insert("""
                    INSERT INTO public.course_content_tag (id, content_id, tag_id)
                    VALUES (?, ?, ?)
                    ON CONFLICT DO NOTHING
                    """, ctx.id(courseKey + ":content-tag:" + copyKey + ":" + index), contentId,
                    tagIds.get(index));
        }
        for (int index = 0; index < bindings.size(); index++) {
            BindingSpec binding = bindings.get(index);
            ctx.insert("""
                    INSERT INTO public.course_binding (
                        id, content_id, target_type, target_id, material_id, created_by, created_at
                    ) VALUES (?, ?, ?, ?, ?, ?, ?)
                    ON CONFLICT DO NOTHING
                    """, ctx.id(courseKey + ":binding:" + copyKey + ":" + index), contentId,
                    binding.targetType(), binding.targetId(),
                    ctx.materials.get(binding.materialKey()).materialId(), ctx.account("field0").id(),
                    DemoContext.ts(createdAt.plusMillis(index + 1)));
        }
        if (refsBySection == null || refsBySection.isEmpty()) {
            return;
        }
        for (int chapterIndex = 0; chapterIndex < chapters.size(); chapterIndex++) {
            for (int sectionIndex = 0; sectionIndex < chapters.get(chapterIndex).sections().size();
                    sectionIndex++) {
                List<ReferenceSpec> references = refsBySection.get(chapterIndex + ":" + sectionIndex);
                if (references == null) {
                    continue;
                }
                UUID sectionId = ctx.id(courseKey + ":section:" + chapterIndex + ":" + sectionIndex);
                for (int ordinal = 0; ordinal < references.size(); ordinal++) {
                    ReferenceSpec reference = references.get(ordinal);
                    var material = ctx.materials.get(reference.materialKey());
                    ctx.insert("""
                            INSERT INTO public.course_section_reference (
                                id, content_id, section_id, reference_id, logical_file_id,
                                material_id, display_mode, ordinal
                            ) VALUES (?, ?, ?, ?, ?, ?, ?, ?)
                            ON CONFLICT DO NOTHING
                            """, ctx.id(courseKey + ":reference-row:" + copyKey + ":" + chapterIndex + ":"
                                    + sectionIndex + ":" + ordinal), contentId, sectionId,
                            reference.referenceId(), material.materialId(), material.materialId(),
                            reference.displayMode(), ordinal);
                }
            }
        }
    }

    static void insertReviewRequest(DemoContext ctx, UUID requestId, UUID courseId, String type,
            String status, long targetRevision, String applicantKey, String applicantRole,
            String reviewerKey, String reviewerRole, String reason, boolean requireModification,
            String modificationRequirement, Instant submittedAt, Instant decidedAt, UUID candidateContentId,
            UUID publicationContentId, UUID snapshotId, UUID previousSnapshotId) {
        ctx.insert("""
                INSERT INTO public.course_review_request (
                    id, course_id, type, status, target_revision, applicant_id, applicant_role,
                    reviewer_id, reviewer_role, reason, require_modification, modification_requirement,
                    submitted_at, decided_at, candidate_content_id, publication_content_id, snapshot_id,
                    previous_snapshot_id
                ) VALUES (?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?)
                ON CONFLICT DO NOTHING
                """, requestId, courseId, type, status, targetRevision, ctx.account(applicantKey).id(),
                applicantRole, reviewerKey == null ? null : ctx.account(reviewerKey).id(), reviewerRole,
                reason, requireModification, modificationRequirement, DemoContext.ts(submittedAt),
                decidedAt == null ? null : DemoContext.ts(decidedAt), candidateContentId,
                publicationContentId, snapshotId, previousSnapshotId);
    }

    static void insertSnapshot(DemoContext ctx, UUID snapshotId, UUID courseId, String event,
            UUID contentId, boolean published, UUID requestId, Instant takenAt) {
        ctx.insert("""
                INSERT INTO public.course_snapshot (
                    id, course_id, event, content_id, published_flag, review_request_id,
                    taken_at, taken_by
                ) VALUES (?, ?, ?, ?, ?, ?, ?, ?)
                ON CONFLICT DO NOTHING
                """, snapshotId, courseId, event, contentId, published, requestId,
                DemoContext.ts(takenAt), ctx.account("dean").id());
    }

    static void insertMaintenanceItem(DemoContext ctx, UUID itemId, UUID courseId, UUID requestId,
            String requirement, String disposition, String status, String assigneeKey, long revision,
            String progress, String conclusion, Instant updatedAt, Instant closedAt, Instant createdAt) {
        ctx.insert("""
                INSERT INTO public.course_maintenance_item (
                    id, course_id, source_review_request_id, requirement, disposition, status,
                    assignee_id, revision, progress, conclusion, updated_at, closed_at, created_by,
                    created_at
                ) VALUES (?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?)
                ON CONFLICT DO NOTHING
                """, itemId, courseId, requestId, requirement, disposition, status,
                assigneeKey == null ? null : ctx.account(assigneeKey).id(), revision, progress, conclusion,
                DemoContext.ts(updatedAt), closedAt == null ? null : DemoContext.ts(closedAt),
                ctx.account("dean").id(), DemoContext.ts(createdAt));
    }

    static void insertMaintenanceEvent(DemoContext ctx, UUID itemId, int seq, String action,
            String actorType, String actorKey, String fromAssigneeKey, String toAssigneeKey,
            UUID transferId, String targetAccountKey, String reason, String progress, String conclusion,
            Instant occurredAt) {
        ctx.insert("""
                INSERT INTO public.course_maintenance_event (
                    id, item_id, seq, occurred_at, actor_type, actor_id, action, from_assignee_id,
                    to_assignee_id, transfer_id, target_account_id, reason, progress, conclusion
                ) VALUES (?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?)
                ON CONFLICT DO NOTHING
                """, ctx.id("maintenance-event:" + itemId + ":" + seq), itemId, seq,
                DemoContext.ts(occurredAt), actorType, ctx.account(actorKey).id(), action,
                fromAssigneeKey == null ? null : ctx.account(fromAssigneeKey).id(),
                toAssigneeKey == null ? null : ctx.account(toAssigneeKey).id(), transferId,
                targetAccountKey == null ? null : ctx.account(targetAccountKey).id(), reason, progress,
                conclusion);
    }

    static void insertReceipt(DemoContext ctx, UUID itemId, String itemKey, int seq, String actorKey,
            String action, long expectedRevision, UUID targetAccountId, UUID transferId, String progress,
            String conclusion, Instant time) {
        UUID actorId = ctx.account(actorKey).id();
        List<String> parts = List.of(
                "operation" + receiptField("APPLY_COURSE_MAINTENANCE_ACTION"),
                "item" + receiptField(itemId.toString()),
                "actor" + receiptField(actorId.toString()),
                "action" + receiptField(action),
                "expectedRevision" + receiptField(Long.toString(expectedRevision)),
                "targetAccountId" + receiptField(targetAccountId == null ? null : targetAccountId.toString()),
                "transferId" + receiptField(transferId == null ? null : transferId.toString()),
                "progress" + receiptField(progress),
                "conclusion" + receiptField(conclusion));
        String fingerprint = DemoContext.digestParts(parts);
        ctx.insert("""
                INSERT INTO public.course_maintenance_command_receipt (
                    id, item_id, actor_id, idempotency_key, operation, payload_fingerprint, created_at
                ) VALUES (?, ?, ?, ?, 'APPLY_COURSE_MAINTENANCE_ACTION', ?, ?)
                ON CONFLICT DO NOTHING
                """, ctx.id("maintenance-receipt:" + itemKey + ":" + seq), itemId, actorId,
                ctx.id("maintenance-receipt-key:" + itemKey + ":" + seq).toString(), fingerprint,
                DemoContext.ts(time));
    }

    static String receiptField(String value) {
        return value == null ? "-" : "=" + value.length() + ":" + value;
    }

    record ChapterData(String title, List<SectionData> sections) { }

    record SectionData(String title, String markdown) { }

    record ReferenceSpec(UUID referenceId, String materialKey, String displayMode) { }

    record BindingSpec(String targetType, UUID targetId, String materialKey) { }
}
