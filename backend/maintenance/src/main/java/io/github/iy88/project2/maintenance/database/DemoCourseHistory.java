package io.github.iy88.project2.maintenance.database;

import java.time.Instant;
import java.util.List;
import java.util.Map;
import java.util.UUID;

/** Retain the review, transfer and reassignment examples without exposing one-section placeholder courses. */
final class DemoCourseHistory {
    private DemoCourseHistory() { }

    static String prepare(DemoContext ctx, DemoCourseCatalog.Entry entry, UUID id, UUID category, List<UUID> tags) {
        String key = entry.course().key();
        if (!"vision".equals(key) && !"software".equals(key)) {
            return "FIRST_PUBLISH";
        }
        if ("vision".equals(key)) {
            previousRejection(ctx, entry, id, category, tags);
        }
        Instant submitted = ctx.next();
        UUID first = ctx.id(key + ":first");
        DemoCourseRows.insertContent(ctx, key, "first", first, id, "PUBLISHED", 4,
                entry.course().name(), entry.course().intro() + "（初版）", category, tags,
                entry.chapters(), List.of(), Map.of(), submitted);
        UUID review = ctx.id(key + ":first-review");
        UUID snapshot = ctx.id(key + ":first-snapshot");
        Instant published = ctx.next();
        DemoCourseRows.insertReviewRequest(ctx, review, id, "FIRST_PUBLISH", "APPROVED", 4,
                "field0", "TEACHER", "dean", "ADMIN", "首版章节已校对。", false, null, submitted, published,
                first, first, snapshot, null);
        DemoCourseRows.insertSnapshot(ctx, snapshot, id, "FIRST_PUBLISH", first, true, review, published);
        if ("software".equals(key)) {
            DemoCourseRows.updateCourseActivity(ctx, id, first, 1L, "PUBLISHED", published, published);
            return "UPDATE_PUBLISH";
        }
        UUID offline = ctx.id(key + ":offline");
        UUID taken = ctx.id(key + ":offline-snapshot");
        Instant requested = ctx.next();
        Instant decided = ctx.next();
        DemoCourseRows.insertReviewRequest(ctx, offline, id, "OFFLINE", "APPROVED", 4,
                "field2", "TEACHER", "dean", "ADMIN", "按新版教学大纲调整资料和测验。", false, null,
                requested, decided, null, null, taken, snapshot);
        DemoCourseRows.insertSnapshot(ctx, taken, id, "OFFLINE", first, false, offline, decided);
        DemoCourseRows.updateCourseActivity(ctx, id, null, 2L, "OFFLINE", published, decided);
        return "REPUBLISH";
    }

    private static void previousRejection(DemoContext ctx, DemoCourseCatalog.Entry entry, UUID course,
            UUID category, List<UUID> tags) {
        String key = entry.course().key();
        UUID rejected = ctx.id(key + ":rejected-content");
        UUID request = ctx.id(key + ":rejected-request");
        Instant submitted = ctx.next();
        DemoCourseRows.insertContent(ctx, key, "rejected", rejected, course, "PUBLISHED", 3,
                entry.course().name(), entry.course().intro(), category, tags, entry.chapters(),
                List.of(), Map.of(), submitted);
        String reason = "请增加采样间隔与灰度分辨率的对比例题。";
        Instant decided = ctx.next();
        DemoCourseRows.insertReviewRequest(ctx, request, course, "FIRST_PUBLISH", "REJECTED", 3,
                "field0", "TEACHER", "dean", "ADMIN", reason, true, reason, submitted, decided,
                rejected, null, null, null);
        visionMaintenance(ctx, key, course, request, reason, decided);
    }

    static void seedHandoff(DemoContext ctx) {
        String key = "handoff";
        UUID courseId = ctx.id("course:" + key);
        Instant created = ctx.next();
        UUID draftId = ctx.id("course-content:" + key + ":draft");
        UUID contentId = ctx.id("course-content:" + key + ":p1");
        boolean courseNew = DemoCourseRows.insertCourse(ctx, courseId, "面向对象程序设计 · 备课组", created, 2, 2L, null, null, 0L,
                "NOT_PUBLISHED", null);
        ctx.next();
        DemoCourseRows.insertMaintainerEvent(ctx, courseId, "field0", "ADDED", "field0", "TEACHER", created);
        var chapters = ctx.catalog.get("cpp").chapters();
        DemoCourseRows.insertContent(ctx, key, "draft", draftId, courseId, "DRAFT", 0, "面向对象程序设计 · 备课组",
                "以 C++ 对象模型解释资源所有权、虚函数分派和模板实例化。", null, List.of(), chapters,
                List.of(), Map.of(), created);
        Instant submitted = ctx.next();
        DemoCourseRows.insertContent(ctx, key, "p1", contentId, courseId, "PUBLISHED", 2, "面向对象程序设计 · 备课组",
                "以 C++ 对象模型解释资源所有权、虚函数分派和模板实例化。", null, List.of(), chapters,
                List.of(), Map.of(), submitted);
        Instant removedAt = ctx.next();
        ctx.insert("""
                INSERT INTO public.course_maintainer_event (
                    id, course_id, account_id, change_type, actor_id, actor_role, occurred_at
                ) VALUES (?, ?, ?, 'ADMIN_REVOKED', ?, 'ADMIN', ?)
                ON CONFLICT DO NOTHING
                """, ctx.id("maintainer-event:" + key + ":remove-field0"), courseId,
                ctx.account("field0").id(), ctx.account("dean").id(), DemoContext.ts(removedAt));
        String requirement = "补充析构次序的时间线和对象切片反例。";
        Instant rejectedAt = ctx.next();
        UUID requestId = ctx.id("review-request:handoff:r1");
        DemoCourseRows.insertReviewRequest(ctx, requestId, courseId, "FIRST_PUBLISH", "REJECTED", 2, "field0", "TEACHER",
                "dean", "ADMIN", requirement, true, requirement, submitted, rejectedAt, contentId, null, null, null);
        UUID itemId = ctx.id("maintenance-item:" + key);
        Instant assignAt = ctx.next();
        DemoCourseRows.insertMaintenanceItem(ctx, itemId, courseId, requestId, requirement, "ASSIGNED", "OPEN", "guest",
                2, null, null, assignAt, null, rejectedAt);
        DemoCourseRows.insertMaintenanceEvent(ctx, itemId, 1, "CREATED", "ACCOUNT", "dean", null, null, null, null,
                requirement, null, null, rejectedAt);
        ctx.notify("COURSE_MAINTENANCE_ITEM", itemId, "history:1", "COURSE_ADMIN_FALLBACK", rejectedAt,
                ctx.activeAdministratorIds(), null);
        DemoCourseRows.insertMaintenanceEvent(ctx, itemId, 2, "ADMIN_ASSIGNED", "ACCOUNT", "dean", null, "guest", null,
                "guest", null, null, null, assignAt);
        ctx.notify("COURSE_MAINTENANCE_ITEM", itemId, "history:2", "COURSE_ASSIGNED", assignAt,
                List.of(ctx.account("guest").id()), null);
        ctx.insert("""
                INSERT INTO public.course_maintainer (
                    id, course_id, account_id, granted_by, granted_at
                ) VALUES (?, ?, ?, ?, ?)
                ON CONFLICT DO NOTHING
                """, ctx.id(key + ":maintainer:guest"), courseId, ctx.account("guest").id(),
                ctx.account("dean").id(), DemoContext.ts(assignAt));
        DemoCourseRows.insertMaintainerEvent(ctx, courseId, "guest", "ADMIN_ASSIGNED", "dean", "ADMIN", assignAt);
        DemoCourseRows.insertReceipt(ctx, itemId, key, 2, "dean", "ASSIGN_FALLBACK", 1, ctx.account("guest").id(), null,
                null, null, assignAt);
        if (courseNew) {
            DemoCourseRows.updateCourseActivity(ctx, courseId, null, 0L, "NOT_PUBLISHED", null, assignAt);
        }
    }

    private static void visionMaintenance(DemoContext ctx, String key, UUID courseId, UUID r1,
            String rejectReason, Instant rejected1) {
        UUID itemId = ctx.id("maintenance-item:" + key);
        Instant t2 = ctx.next();
        Instant t3 = ctx.next();
        Instant t4 = ctx.next();
        Instant t5 = ctx.next();
        Instant t6 = ctx.next();
        Instant t7 = ctx.next();
        Instant t8 = ctx.next();
        String progress = "已复核采样间隔与像素值的定义，正在补充量化例题。";
        String conclusion = "已补充等距采样和灰度量化的对比例题。";
        DemoCourseRows.insertMaintenanceItem(ctx, itemId, courseId, r1, rejectReason, null, "CLOSED", null, 8, progress,
                conclusion, t8, t8, rejected1);
        DemoCourseRows.contextInsertTransfers(ctx, itemId, key, t3, t4, t5, t6);
        ctx.notify("COURSE_MAINTENANCE_ITEM", itemId, "history:1", "COURSE_POOL_AVAILABLE", rejected1,
                ctx.includingAdministrators("field0", "field1", "field2"), null);
        UUID transferA = ctx.id("maintenance-transfer:" + key + ":a");
        DemoCourseRows.insertMaintenanceEvent(ctx, itemId, 1, "CREATED", "ACCOUNT", "dean", null, null, null, null,
                rejectReason, null, null, rejected1);
        DemoCourseRows.insertMaintenanceEvent(ctx, itemId, 2, "CLAIMED", "ACCOUNT", "field0", null, "field0", null, null,
                null, null, null, t2);
        ctx.notify("COURSE_MAINTENANCE_ITEM", itemId, "history:2", "COURSE_CLAIMED", t2,
                ctx.includingAdministrators("field0"), null);
        DemoCourseRows.insertMaintenanceEvent(ctx, itemId, 3, "TRANSFER_REQUESTED", "ACCOUNT", "field0", "field0", "field0",
                transferA, "field1", null, null, null, t3);
        ctx.notify("COURSE_MAINTENANCE_ITEM", itemId, "history:3", "COURSE_TRANSFER_REQUESTED", t3,
                List.of(ctx.account("field1").id()), transferA);
        DemoCourseRows.insertMaintenanceEvent(ctx, itemId, 4, "TRANSFER_REJECTED", "ACCOUNT", "field1", "field0", "field0",
                transferA, "field1", null, null, null, t4);
        ctx.notify("COURSE_MAINTENANCE_ITEM", itemId, "history:4", "COURSE_TRANSFER_RESOLVED", t4,
                ctx.includingAdministrators("field0", "field1"), null);
        UUID transferB = ctx.id("maintenance-transfer:" + key + ":b");
        DemoCourseRows.insertMaintenanceEvent(ctx, itemId, 5, "TRANSFER_REQUESTED", "ACCOUNT", "field0", "field0", "field0",
                transferB, "field2", null, null, null, t5);
        ctx.notify("COURSE_MAINTENANCE_ITEM", itemId, "history:5", "COURSE_TRANSFER_REQUESTED", t5,
                List.of(ctx.account("field2").id()), transferB);
        DemoCourseRows.insertMaintenanceEvent(ctx, itemId, 6, "TRANSFER_ACCEPTED", "ACCOUNT", "field2", "field0", "field2",
                transferB, "field2", null, null, null, t6);
        ctx.notify("COURSE_MAINTENANCE_ITEM", itemId, "history:6", "COURSE_TRANSFER_RESOLVED", t6,
                ctx.includingAdministrators("field0", "field2"), null);
        DemoCourseRows.insertMaintenanceEvent(ctx, itemId, 7, "PROGRESS_UPDATED", "ACCOUNT", "field2", "field2", "field2",
                null, null, null, progress, null, t7);
        ctx.notify("COURSE_MAINTENANCE_ITEM", itemId, "history:7", "COURSE_PROGRESS_UPDATED", t7,
                ctx.includingAdministrators("field2"), null);
        DemoCourseRows.insertMaintenanceEvent(ctx, itemId, 8, "COMPLETED", "ACCOUNT", "field2", "field2", null, null, null,
                null, null, conclusion, t8);
        ctx.notify("COURSE_MAINTENANCE_ITEM", itemId, "history:8", "COURSE_COMPLETED", t8,
                ctx.includingAdministrators("field2"), null);
        DemoCourseRows.insertReceipt(ctx, itemId, key, 2, "field0", "CLAIM", 1, null, null, null, null, t2);
        DemoCourseRows.insertReceipt(ctx, itemId, key, 3, "field0", "REQUEST_TRANSFER", 2, ctx.account("field1").id(),
                null, null, null, t3);
        DemoCourseRows.insertReceipt(ctx, itemId, key, 4, "field1", "REJECT_TRANSFER", 3, null, transferA, null, null, t4);
        DemoCourseRows.insertReceipt(ctx, itemId, key, 5, "field0", "REQUEST_TRANSFER", 4, ctx.account("field2").id(),
                null, null, null, t5);
        DemoCourseRows.insertReceipt(ctx, itemId, key, 6, "field2", "ACCEPT_TRANSFER", 5, null, transferB, null, null, t6);
        DemoCourseRows.insertReceipt(ctx, itemId, key, 7, "field2", "UPDATE_PROGRESS", 6, null, null, progress, null, t7);
        DemoCourseRows.insertReceipt(ctx, itemId, key, 8, "field2", "COMPLETE", 7, null, null, null, conclusion, t8);
    }
}
