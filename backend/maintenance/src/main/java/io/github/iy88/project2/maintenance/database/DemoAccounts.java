package io.github.iy88.project2.maintenance.database;

import java.io.IOException;
import java.nio.file.Path;
import java.time.Duration;
import java.time.Instant;
import java.util.ArrayList;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.UUID;

final class DemoAccounts {
    private static final String[][] ACCOUNTS = {
            {"student", "student@example.test", "示例学生", "STUDENT", "NONE", "STUDENT"},
            {"admin", "admin@example.test", "示例管理员", "ADMIN", "APPROVED", "ADMIN"},
            {"dean", "dean@example.test", "许明远", "ADMIN", "APPROVED", "ADMIN"},
            {"review", "review@example.test", "陈晓舟", "ADMIN", "APPROVED", "ADMIN"},
            {"field0", "field0@example.test", "林知夏", "STUDENT", "NONE", "TEACHER"},
            {"field1", "field1@example.test", "周砚", "STUDENT", "NONE", "TEACHER"},
            {"field2", "field2@example.test", "沈禾", "STUDENT", "NONE", "TEACHER"},
            {"field3", "field3@example.test", "顾小满", "STUDENT", "NONE", "STUDENT"},
            {"field4", "field4@example.test", "许宁", "STUDENT", "NONE", "STUDENT"},
            {"field5", "field5@example.test", "韩舟", "STUDENT", "NONE", "STUDENT"},
            {"field6", "field6@example.test", "江澄", "STUDENT", "NONE", "STUDENT"},
            {"field7", "field7@example.test", "叶芷", "STUDENT", "NONE", "STUDENT"},
            {"field8", "field8@example.test", "方言", "STUDENT", "NONE", "STUDENT"},
            {"field9", "field9@example.test", "宋晓", "STUDENT", "NONE", "STUDENT"},
            {"guest", "guest@example.test", "郑雨青", "TEACHER", "APPROVED", "TEACHER"}
    };

    private static final String[] STATEMENTS = {
            "负责城市气候学课程，拟带领学生完成校园热岛观测、数据分析与小组汇报。",
            "地理信息实验室教师，负责传感器校准和空间分析，协助指导学生开展实地调查。",
            "申请开设城市生态专题，负责复核实验数据、组织答辩及维护配套讲义。",
            "计划在秋季开设水文实验课，已准备河岸采样方案与雨量计操作规程。",
            "希望开设一门户外观察课，课程安排和授课单位还在联系中。"
    };

    private static final String REJECTED_STATEMENT_REASON = "请补充授课单位、课程大纲和户外教学安全预案。";

    private DemoAccounts() { }

    static int seed(DemoContext ctx, DemoAccountManifest manifest) {
        var credentials = new ArrayList<DemoAccountManifest.Credential>();
        for (String[] account : ACCOUNTS) {
            int before = credentials.size();
            AccountSetup.insertDemo(ctx.jdbc, credentials, account[1], account[2], account[3], account[4]);
            if (before == credentials.size() && !account[0].equals("admin") && !account[0].equals("student")) {
                throw new IllegalStateException("Demo email already in use. No account changes applied.");
            }
        }
        var joined = DemoContext.ts(ctx.now.minus(Duration.ofDays(30)));
        for (var credential : credentials) {
            ctx.jdbc.update("""
                    UPDATE public.account SET created_at = ?, email_verified_at = ?, updated_at = ?
                    WHERE email_normalized = ?
                    """, joined, joined, joined, credential.email());
        }
        manifest.write(credentials);
        loadAccounts(ctx);
        seedHistories(ctx, credentials.stream().map(DemoAccountManifest.Credential::email)
                .collect(java.util.stream.Collectors.toSet()));
        return credentials.size();
    }

    private static void loadAccounts(DemoContext ctx) {
        for (String[] account : ACCOUNTS) {
            UUID id = ctx.jdbc.queryForObject(
                    "SELECT id FROM public.account WHERE email_normalized = ?", UUID.class, account[1]);
            ctx.accounts.put(account[0], new DemoContext.AccountInfo(id, account[2], account[5]));
        }
    }

    private static void seedHistories(DemoContext ctx, Set<String> newEmails) {
        seedTeacherApplications(ctx);
        seedStatusChanges(ctx);
        seedGuestInvitation(ctx, newEmails);
    }

    private static void seedTeacherApplications(DemoContext ctx) {
        UUID dean = ctx.account("dean").id();
        for (int index = 0; index < 5; index++) {
            String key = "field" + index;
            UUID accountId = ctx.account(key).id();
            String applicationStatus;
            String role;
            String qualification;
            long revision;
            String reason = null;
            Instant submittedAt = ctx.next();
            Instant decidedAt = null;
            UUID decider = null;
            String deciderRole = null;
            if (index < 3) {
                applicationStatus = "APPROVED";
                role = "TEACHER";
                qualification = "APPROVED";
                revision = 3;
                decidedAt = ctx.next();
                decider = dean;
                deciderRole = "ADMIN";
            } else if (index == 3) {
                applicationStatus = "PENDING";
                role = "STUDENT";
                qualification = "PENDING";
                revision = 2;
            } else {
                applicationStatus = "REJECTED";
                role = "STUDENT";
                qualification = "REJECTED";
                revision = 3;
                reason = REJECTED_STATEMENT_REASON;
                decidedAt = ctx.next();
                decider = dean;
                deciderRole = "ADMIN";
            }
            UUID applicationId = ctx.id("teacher-application:" + key);
            Integer existing = ctx.jdbc.queryForObject("""
                    SELECT count(*) FROM public.teacher_qualification_application
                    WHERE account_id = ? AND source = 'SELF_APPLIED'
                    """, Integer.class, accountId);
            boolean inserted = existing == null || existing == 0;
            if (inserted) {
                ctx.insert("""
                        INSERT INTO public.teacher_qualification_application (
                            id, account_id, source, application_status, statement, rejection_reason,
                            submitted_at, decided_at, decided_by, decided_by_role, revision
                        ) VALUES (?, ?, 'SELF_APPLIED', ?, ?, ?, ?, ?, ?, ?, ?)
                        ON CONFLICT DO NOTHING
                        """, applicationId, accountId, applicationStatus, STATEMENTS[index], reason,
                        DemoContext.ts(submittedAt), reason == null && decidedAt == null ? null
                                : DemoContext.ts(decidedAt), decider, deciderRole, revision - 1);
            }
            if (inserted) {
                updateAccount(ctx, accountId, role, qualification, "ENABLED", 1, revision,
                        decidedAt == null ? submittedAt : decidedAt);
            }
            if (index < 3) {
                seedIdentityChange(ctx, key + ":qualification-approved", accountId, "QUALIFICATION_APPROVED",
                        "教师资格批准", decidedAt);
            } else if (index == 4) {
                seedIdentityChange(ctx, key + ":qualification-rejected", accountId, "QUALIFICATION_REJECTED",
                        REJECTED_STATEMENT_REASON, decidedAt);
            }
        }
    }

    private static void seedStatusChanges(DemoContext ctx) {
        UUID dean = ctx.account("dean").id();
        for (int index : List.of(8, 9)) {
            String key = "field" + index;
            UUID accountId = ctx.account(key).id();
            boolean changed = false;
            Instant disabledAt = ctx.next();
            UUID disableId = ctx.id("account-status-change:" + key + ":disable");
            int inserted = ctx.insert("""
                    INSERT INTO public.account_status_change (
                        id, account_id, from_account_status, to_account_status, actor_id, actor_role,
                        reason, occurred_at
                    ) VALUES (?, ?, 'ENABLED', 'DISABLED', ?, 'ADMIN', ?, ?)
                    ON CONFLICT DO NOTHING
                    """, disableId, accountId, dean, "校外交流项目结束，暂停原有访问权限。",
                    DemoContext.ts(disabledAt));
            if (inserted == 1) {
                changed = true;
            }
            seedIdentityChange(ctx, key + ":disabled", accountId, "ACCOUNT_DISABLED",
                    "校外交流项目结束，暂停原有访问权限。", disabledAt);
            Instant finalTime = disabledAt;
            long finalRevision = 2;
            String finalStatus = "DISABLED";
            if (index == 8) {
                Instant enabledAt = ctx.next();
                UUID enableId = ctx.id("account-status-change:" + key + ":enable");
                int enableInserted = ctx.insert("""
                        INSERT INTO public.account_status_change (
                            id, account_id, from_account_status, to_account_status, actor_id, actor_role,
                            reason, occurred_at
                        ) VALUES (?, ?, 'DISABLED', 'ENABLED', ?, 'ADMIN', ?, ?)
                        ON CONFLICT DO NOTHING
                        """, enableId, accountId, dean, "已完成返校报到，恢复课程学习权限。",
                        DemoContext.ts(enabledAt));
                if (enableInserted == 1) {
                    changed = true;
                }
                seedIdentityChange(ctx, key + ":enabled", accountId, "ACCOUNT_ENABLED",
                        "已完成返校报到，恢复课程学习权限。", enabledAt);
                finalTime = enabledAt;
                finalRevision = 3;
                finalStatus = "ENABLED";
            }
            if (changed) {
                updateAccount(ctx, accountId, "STUDENT", "NONE", finalStatus, 2, finalRevision, finalTime);
            }
        }
    }

    private static void seedGuestInvitation(DemoContext ctx, Set<String> newEmails) {
        UUID guestId = ctx.account("guest").id();
        UUID dean = ctx.account("dean").id();
        Instant now = ctx.now;
        insertInvitation(ctx, "guest", "guest@example.test", dean, "ACCEPTED",
                now.minus(Duration.ofDays(1)), now.plus(Duration.ofDays(2)), now.minus(Duration.ofHours(6)),
                guestId);
        insertInvitation(ctx, "survey", "survey@example.test", dean, "PENDING",
                now.minus(Duration.ofDays(1)), now.plus(Duration.ofDays(5)), null, null);
        insertInvitation(ctx, "former", "former@example.test", dean, "EXPIRED",
                now.minus(Duration.ofDays(8)), now.minus(Duration.ofDays(2)), null, null);
        insertInvitation(ctx, "backup", "backup@example.test", dean, "CANCELLED",
                now.minus(Duration.ofDays(3)), now.plus(Duration.ofDays(1)), null, null);

        Integer existing = ctx.jdbc.queryForObject("""
                SELECT count(*) FROM public.teacher_qualification_application
                WHERE account_id = ? AND source = 'ADMIN_CREATED' AND application_status = 'APPROVED'
                """, Integer.class, guestId);
        boolean inserted = existing == null || existing == 0;
        Instant submittedAt = now.minus(Duration.ofDays(1));
        Instant decidedAt = now.minus(Duration.ofHours(12));
        if (inserted) {
            ctx.insert("""
                    INSERT INTO public.teacher_qualification_application (
                        id, account_id, source, application_status, statement, rejection_reason,
                        submitted_at, decided_at, decided_by, decided_by_role, revision
                    ) VALUES (?, ?, 'ADMIN_CREATED', 'APPROVED', NULL, NULL, ?, ?, ?, 'ADMIN', 1)
                    ON CONFLICT DO NOTHING
                    """, ctx.id("teacher-application:guest"), guestId, DemoContext.ts(submittedAt),
                    DemoContext.ts(decidedAt), dean);
        }
        if (inserted || newEmails.contains("guest@example.test")) {
            updateAccount(ctx, guestId, "TEACHER", "APPROVED", "ENABLED", 1, 1, decidedAt);
        }
        seedIdentityChange(ctx, "guest:qualification-approved", guestId, "QUALIFICATION_APPROVED",
                "管理员直接创建教师", decidedAt);
    }

    private static void insertInvitation(DemoContext ctx, String key, String email, UUID inviter,
            String status, Instant createdAt, Instant expiresAt, Instant acceptedAt, UUID acceptedAccountId) {
        Integer existing = ctx.jdbc.queryForObject("""
                SELECT count(*) FROM public.account_invitation
                WHERE email_normalized = ? AND role = 'TEACHER' AND invitation_status = ?
                """, Integer.class, email, status);
        if (existing != null && existing > 0) {
            return;
        }
        ctx.insert("""
                INSERT INTO public.account_invitation (
                    id, email_normalized, role, inviter_account_id, invitation_status, created_at,
                    expires_at, initial_delivery_queued_at, accepted_at, accepted_account_id
                ) VALUES (?, ?, 'TEACHER', ?, ?, ?, ?, NULL, ?, ?)
                ON CONFLICT DO NOTHING
                """, ctx.id("invitation:" + key), email, inviter, status, DemoContext.ts(createdAt),
                DemoContext.ts(expiresAt), acceptedAt == null ? null : DemoContext.ts(acceptedAt),
                acceptedAccountId);
    }

    private static void updateAccount(DemoContext ctx, UUID accountId, String role, String qualification,
            String accountStatus, long credentialVersion, long revision, Instant updatedAt) {
        ctx.insert("""
                UPDATE public.account
                SET role = ?, teacher_qualification_status = ?, account_status = ?,
                    credential_version = ?, revision = ?, updated_at = ?
                WHERE id = ?
                """, role, qualification, accountStatus, credentialVersion, revision,
                DemoContext.ts(updatedAt), accountId);
    }

    private static void seedIdentityChange(DemoContext ctx, String key, UUID accountId, String changeType,
            String reason, Instant occurredAt) {
        UUID changeId = ctx.id("identity-change:" + key);
        ctx.insert("""
                INSERT INTO public.identity_change (change_id, account_id, change_type, reason, occurred_at)
                VALUES (?, ?, ?, ?, ?)
                ON CONFLICT DO NOTHING
                """, changeId, accountId, changeType, reason, DemoContext.ts(occurredAt));
        Map<String, String> consumers = new LinkedHashMap<>();
        consumers.put("COURSE", "identity.changed.course");
        consumers.put("FEEDBACK", "identity.changed.feedback");
        for (var entry : consumers.entrySet()) {
            ctx.insert("""
                    INSERT INTO public.identity_change_delivery (
                        change_id, consumer, delivery_status, dispatch_no, execution_epoch,
                        execution_attempt_id, attempts, execution_deadline, completed_at, last_error_code
                    ) VALUES (?, ?, 'COMPLETED', 1, 1, ?, 1, ?, ?, NULL)
                    ON CONFLICT DO NOTHING
                    """, changeId, entry.getKey(),
                    ctx.id("identity-attempt:" + key + ":" + entry.getKey()),
                    DemoContext.ts(occurredAt.plus(Duration.ofMinutes(5))),
                    DemoContext.ts(occurredAt.plusSeconds(1)));
            ctx.insert("""
                    INSERT INTO public.event_consumer_receipt (
                        event_or_task_id, consumer_name, scope_key, receipt_state, claimed_at, completed_at
                    ) VALUES (?, ?, 'root', 'COMPLETED', ?, ?)
                    ON CONFLICT DO NOTHING
                    """, changeId, entry.getValue(), DemoContext.ts(occurredAt),
                    DemoContext.ts(occurredAt.plusSeconds(1)));
        }
    }
}
