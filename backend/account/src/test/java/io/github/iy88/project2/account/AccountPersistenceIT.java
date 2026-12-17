package io.github.iy88.project2.account;

import io.github.iy88.project2.account.admin.AccountAdministration;
import io.github.iy88.project2.account.admin.AdminAccountRepository;
import io.github.iy88.project2.account.admin.AdminTeacherInvitationRepository;
import io.github.iy88.project2.account.enrollment.AccountEnrollment;
import io.github.iy88.project2.account.kernel.AccountEntity;
import io.github.iy88.project2.account.kernel.AccountIdentityEvents;
import io.github.iy88.project2.account.kernel.AccountIdentityOutbox;
import io.github.iy88.project2.account.kernel.AccountLifecycleFailure;
import io.github.iy88.project2.account.kernel.AccountLifecycleRepository;
import io.github.iy88.project2.account.kernel.AccountLifecycleViews;
import io.github.iy88.project2.account.kernel.AccountPasswordHash;
import io.github.iy88.project2.account.kernel.AccountSessionIdentity;
import io.github.iy88.project2.account.enrollment.PendingAdminInvitations;
import io.github.iy88.project2.account.profile.AccountAvatarCleanup;
import io.github.iy88.project2.account.profile.AccountAvatarCleanupRepository;
import io.github.iy88.project2.account.profile.AccountAvatarCleanupTasks;
import io.github.iy88.project2.account.profile.AccountAvatarStorage;
import io.github.iy88.project2.account.profile.AvatarContentTest;
import io.github.iy88.project2.account.profile.AvatarUploads;
import io.github.iy88.project2.account.profile.OwnAccountProfile;
import io.github.iy88.project2.account.session.AccountConfiguration;
import io.github.iy88.project2.account.session.AccountSessionRevoker;
import io.github.iy88.project2.account.verification.AccountVerificationRepository;
import io.github.iy88.project2.postgresql.JpaConsumerReceiptStore;
import io.github.iy88.project2.postgresql.JpaOutboxStore;
import io.github.iy88.project2.postgresql.JpaRuntimeStateStore;
import io.github.iy88.project2.postgresql.PostgresOutboxNotification;
import io.github.iy88.project2.account.teacher.TeacherApplicationRepository;
import io.github.iy88.project2.account.teacher.TeacherApplications;
import io.github.iy88.project2.account.verification.AccountEmailCodes;
import io.github.iy88.project2.account.verification.AccountVerificationSettings;
import io.github.iy88.project2.core.async.consumer.DeliveryDisposition;
import io.github.iy88.project2.core.security.access.AccessLevel;
import io.github.iy88.project2.postgresql.PostgresNotificationChannels;
import io.github.iy88.project2.postgresql.PostgresNotificationListener;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.Mockito.clearInvocations;
import static org.mockito.Mockito.doAnswer;
import static org.mockito.Mockito.doThrow;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.times;
import static org.mockito.Mockito.verify;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyInt;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.mockito.Mockito.when;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.sql.Connection;
import java.sql.PreparedStatement;
import java.sql.SQLException;
import java.sql.Timestamp;
import java.sql.Statement;
import java.time.Instant;
import java.time.Duration;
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
import java.util.concurrent.TimeoutException;
import java.util.concurrent.atomic.AtomicReference;

import jakarta.persistence.PersistenceException;
import org.flywaydb.core.Flyway;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.condition.EnabledIfSystemProperty;
import org.postgresql.ds.PGSimpleDataSource;
import org.springframework.boot.autoconfigure.EnableAutoConfiguration;
import org.springframework.boot.persistence.autoconfigure.EntityScan;
import org.springframework.context.annotation.AnnotationConfigApplicationContext;
import org.springframework.context.annotation.Configuration;
import org.springframework.core.env.MapPropertySource;
import org.springframework.dao.DataAccessException;
import org.springframework.dao.DataIntegrityViolationException;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.orm.jpa.JpaTransactionManager;
import org.springframework.transaction.IllegalTransactionStateException;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.support.TransactionTemplate;

@EnabledIfSystemProperty(named = "it.dbInitEnvFile", matches = ".+")
class AccountPersistenceIT {

    /*
     * The test creates a disposable database, applies the formal Flyway migrations, and inserts
     * test-only accounts. Production migrations never seed accounts. Run with
     * -Dit.dbInitEnvFile=<admin env file>; the file must point at the local PostgreSQL maintenance
     * database and set APP_ENV=dev.
     */

    private static final String FIXTURE_PASSWORD = "i01-01-fixture-password";
    private static final String FIXTURE_HASH = AccountPasswordHash.encode(FIXTURE_PASSWORD.toCharArray());
    private static final String ENABLED_EMAIL = "student@example.test";
    private static final String DISABLED_EMAIL = "disabled@example.test";
    private static final String TEACHER_EMAIL = "teacher@example.test";
    private static final String ADMIN_EMAIL = "admin@example.test";

    @Test
    void migratesAnEmptyDatabaseAndVerifiesAccountCredentialsAndLocks() throws Exception {
        var admin = AdminSettings.load(Path.of(System.getProperty("it.dbInitEnvFile")));
        assertThat(admin.database()).isEqualTo("postgres");

        String suffix = UUID.randomUUID().toString().replace("-", "");
        String database = "sk_i01_" + suffix;
        String ownerRole = "sk_i01_owner_" + suffix;
        String appRole = "sk_i01_app_" + suffix;
        String ownerPassword = UUID.randomUUID().toString();
        String appPassword = UUID.randomUUID().toString();
        var adminJdbc = new JdbcTemplate(admin.source(admin.database()));

        try {
            createDatabase(adminJdbc, database, ownerRole, ownerPassword, appRole, appPassword);
            var ownerSource = admin.source(database, ownerRole, ownerPassword);
            var owner = new JdbcTemplate(ownerSource);
            new JdbcTemplate(admin.source(database)).execute("CREATE EXTENSION IF NOT EXISTS vector");

            assertThat(migrate(ownerSource)).isPositive();
            assertThat(migrate(ownerSource)).isZero();
            assertThat(owner.queryForObject("""
                    SELECT count(*) FROM public.flyway_schema_history
                    WHERE version = '3' AND success
                    """, Integer.class)).isEqualTo(1);
            assertThat(owner.queryForObject("SELECT count(*) FROM public.account", Integer.class)).isZero();

            grantApplicationAccess(owner, appRole);
            var appSource = admin.source(database, appRole, appPassword);
            var app = new JdbcTemplate(appSource);
            UUID enabledId = insertFixture(app, ENABLED_EMAIL, "示例学生", "STUDENT", "NONE", "ENABLED");
            UUID disabledId = insertFixture(app, DISABLED_EMAIL, "停用学生", "STUDENT", "NONE", "DISABLED");
            UUID teacherId = insertFixture(app, TEACHER_EMAIL, "示例教师", "TEACHER", "APPROVED", "ENABLED");
            UUID adminId = insertFixture(app, ADMIN_EMAIL, "示例管理员", "ADMIN", "APPROVED", "ENABLED");

            try (var context = accountContext(appSource)) {
                var identity = context.getBean(AccountSessionIdentity.class);
                var manager = context.getBean(PlatformTransactionManager.class);
                assertThat(manager).isInstanceOf(JpaTransactionManager.class);
                var transactions = new TransactionTemplate(manager);
                assertThatThrownBy(() -> identity.verifyForSession(ENABLED_EMAIL, FIXTURE_PASSWORD))
                        .isInstanceOf(IllegalTransactionStateException.class);
                assertCredentialChecks(identity, transactions, enabledId, disabledId);
                assertIdentityReads(identity, enabledId, disabledId, teacherId, adminId);
                assertUniqueNormalizedEmail(app, identity);
                assertStorageFailure(identity, transactions, owner, appRole, enabledId);
                assertSharedRollback(identity, transactions, app, enabledId);
                assertRowLockUntilCommit(identity, transactions, appSource, enabledId);
                assertLifecycle(context, app, owner, appRole, enabledId, adminId);
            }
        } finally {
            dropDatabase(adminJdbc, database, ownerRole, appRole);
        }
    }

    private static AnnotationConfigApplicationContext accountContext(PGSimpleDataSource source) {
        var context = new AnnotationConfigApplicationContext();
        context.getEnvironment().getPropertySources().addFirst(new MapPropertySource("account-it", Map.of(
                "spring.flyway.enabled", "false",
                "spring.jpa.hibernate.ddl-auto", "none",
                "spring.jpa.open-in-view", "false")));
        context.registerBean(PGSimpleDataSource.class, () -> source);
        context.register(JpaIntegrationConfiguration.class, AccountConfiguration.class, AccountLifecycleRepository.class,
                AdminAccountRepository.class, AdminTeacherInvitationRepository.class, TeacherApplicationRepository.class,
                AccountIdentityEvents.class, TeacherApplications.class,
                AccountAdministration.class, OwnAccountProfile.class, AccountEnrollment.class, AvatarUploads.class,
                PendingAdminInvitations.class, AccountAvatarCleanup.class, AccountAvatarCleanupRepository.class,
                AccountAvatarCleanupTasks.class,
                AccountVerificationRepository.class, JpaRuntimeStateStore.class, PostgresOutboxNotification.class,
                JpaOutboxStore.class, JpaConsumerReceiptStore.class);
        context.registerBean(AccountIdentityOutbox.class, () -> mock(AccountIdentityOutbox.class));
        context.registerBean(AccountSessionRevoker.class, () -> mock(AccountSessionRevoker.class));
        context.registerBean(AccountEmailCodes.class, () -> mock(AccountEmailCodes.class));
        context.registerBean(AccountVerificationSettings.class,
                () -> new AccountVerificationSettings(Duration.ofDays(1), Duration.ofMinutes(10)));
        context.registerBean(AccountAvatarStorage.class, () -> mock(AccountAvatarStorage.class));
        context.refresh();
        return context;
    }

    @Configuration(proxyBeanMethods = false)
    @EnableAutoConfiguration
    @EntityScan(basePackages = {"io.github.iy88.project2.account", "io.github.iy88.project2.postgresql"})
    static class JpaIntegrationConfiguration {
    }

    private static void assertLifecycle(AnnotationConfigApplicationContext context, JdbcTemplate jdbc,
            JdbcTemplate owner, String appRole, UUID student, UUID admin) throws Exception {
        jdbc.update("""
                INSERT INTO public.async_runtime_state (singleton, gate_state, recovery_epoch, topology_version)
                VALUES (true, 'OPEN', ?, 'test')
                """, UUID.randomUUID());
        var teachers = context.getBean(TeacherApplications.class);
        var accounts = context.getBean(AccountAdministration.class);
        var profiles = context.getBean(OwnAccountProfile.class);
        var page = new AccountLifecycleViews.PageQuery(1, 10, "submittedAt", true);
        var first = teachers.submit(student, "我希望维护课程");
        assertThatThrownBy(() -> teachers.submit(student, "重复申请"))
                .isInstanceOfSatisfying(AccountLifecycleFailure.class,
                        error -> assertThat(error.code()).isEqualTo("TEACHER_APPLICATION_PENDING"));
        assertThat(teachers.mine(student, page).total()).isEqualTo(1);
        assertThat(teachers.queue(AccountLifecycleViews.ApplicationStatus.PENDING, page).items())
                .singleElement().satisfies(value -> assertThat(value.applicationId()).isEqualTo(first.applicationId()));
        var rejected = teachers.decide(admin, first.applicationId(), first.revision(), "请补充课件计划", false);
        assertThat(rejected.application().rejectionReason()).isEqualTo("请补充课件计划");
        var second = teachers.submit(student, "已补充课件计划");
        var approved = teachers.decide(admin, second.applicationId(), second.revision(), null, true);
        assertThat(approved.account().role()).isEqualTo(AccountSessionIdentity.Role.TEACHER);
        var found = accounts.search("student@", AccountSessionIdentity.Role.TEACHER, null, null,
                new AccountLifecycleViews.PageQuery(1, 20, "createdAt", true));
        assertThat(found.items()).singleElement().satisfies(value -> assertThat(value.accountId()).isEqualTo(student));
        var all = accounts.search(null, null, null, null,
                new AccountLifecycleViews.PageQuery(1, 20, "createdAt", true));
        assertThat(all.total()).isGreaterThanOrEqualTo(4);
        var blank = accounts.search("   ", null, null, null,
                new AccountLifecycleViews.PageQuery(1, 20, "createdAt", true));
        assertThat(blank.total()).isEqualTo(all.total());
        var disabled = accounts.setStatus(admin, student, AccountSessionIdentity.AccountStatus.DISABLED,
                approved.account().revision(), null);
        assertThat(disabled.accessLevel()).isEqualTo("DISABLED");
        verify(context.getBean(AccountSessionRevoker.class)).revokeAll(student);
        var enabled = accounts.setStatus(admin, student, AccountSessionIdentity.AccountStatus.ENABLED,
                disabled.revision(), null);
        assertThat(enabled.accessLevel()).isEqualTo("TEACHER");
        assertStatusReplay(accounts, jdbc, admin, student, disabled.revision(), enabled);
        assertThatThrownBy(() -> accounts.setStatus(admin, admin, AccountSessionIdentity.AccountStatus.DISABLED,
                1L, "invalid")).isInstanceOfSatisfying(AccountLifecycleFailure.class,
                        error -> assertThat(error.code()).isEqualTo("ADMIN_ACCOUNT_DISABLE_FORBIDDEN"));
        assertThat(jdbc.queryForObject("""
                SELECT count(*) FROM public.identity_change_delivery
                """, Integer.class)).isEqualTo(8);
        assertThat(jdbc.queryForObject("""
                SELECT count(*) FROM public.identity_change_delivery
                WHERE delivery_status = 'PENDING' AND dispatch_no = 1
                  AND execution_epoch = 0 AND attempts = 0
                """, Integer.class)).isEqualTo(8);
        assertThat(jdbc.queryForObject("""
                SELECT count(*) FROM public.async_outbox
                WHERE source_type = 'identity_change' AND kind = 'EVENT'
                  AND destination = 'identity.changed.course' AND routing_key = 'identity.changed.course.0'
                """, Integer.class)).isEqualTo(4);
        assertThat(jdbc.queryForObject("""
                SELECT count(*) FROM public.async_outbox
                WHERE source_type = 'identity_change' AND kind = 'EVENT'
                  AND destination = 'identity.changed.feedback' AND routing_key = 'identity.changed.feedback.0'
                """, Integer.class)).isEqualTo(4);
        assertThat(profiles.update(student, "新昵称", enabled.revision()).displayName()).isEqualTo("新昵称");
        assertEvents(context, jdbc, student);
        assertEnrollment(context, jdbc, admin, owner, appRole);
        assertTeacherInvitationList(context, jdbc, admin);
        assertAvatar(context, student, admin, owner);
        assertConcurrentInvitationCreation(context, jdbc, admin);
        assertConcurrentAvatarCleanup(context, jdbc);
        assertJpaBusinessAndOutboxAtomicity(context, jdbc, student, admin);
    }

    private static void assertConcurrentInvitationCreation(AnnotationConfigApplicationContext context,
            JdbcTemplate jdbc, UUID admin) throws Exception {
        var enrollment = context.getBean(AccountEnrollment.class);
        var codes = context.getBean(AccountEmailCodes.class);
        String email = "concurrent-invite@example.test";
        var entered = new CountDownLatch(1);
        var release = new CountDownLatch(1);
        doAnswer(call -> {
            entered.countDown();
            await(release);
            return null;
        }).when(codes).initialInvitation(org.mockito.ArgumentMatchers.eq(email),
                org.mockito.ArgumentMatchers.eq(AccountEmailCodes.Purpose.INVITE_TEACHER),
                org.mockito.ArgumentMatchers.any(), org.mockito.ArgumentMatchers.any());
        try (var pool = Executors.newFixedThreadPool(2)) {
            var first = pool.submit(() -> enrollment.inviteTeacher(admin, email).invitationId());
            assertThat(entered.await(10, TimeUnit.SECONDS)).isTrue();
            var second = pool.submit(() -> enrollment.inviteTeacher(admin, email).invitationId());
            release.countDown();
            assertThat(first.get(10, TimeUnit.SECONDS)).isEqualTo(second.get(10, TimeUnit.SECONDS));
        } finally {
            release.countDown();
        }
        assertThat(jdbc.queryForObject("""
                SELECT count(*) FROM public.account_invitation
                WHERE email_normalized = ? AND invitation_status = 'PENDING'
                """, Integer.class, email)).isEqualTo(1);
    }

    private static void assertTeacherInvitationList(AnnotationConfigApplicationContext context, JdbcTemplate jdbc,
            UUID admin) {
        UUID acceptedAccount = jdbc.queryForObject(
                "SELECT id FROM public.account WHERE email_normalized = ?", UUID.class, "invite@example.test");
        Instant past = Instant.now().minusSeconds(3600);
        Instant future = Instant.now().plusSeconds(3600);
        jdbc.update("""
                INSERT INTO public.account_invitation
                    (id, email_normalized, role, inviter_account_id, invitation_status, created_at, expires_at)
                VALUES (?, ?, 'TEACHER', ?, 'PENDING', ?, ?)
                """, UUID.randomUUID(), "pending-teacher@example.test", admin, Timestamp.from(past),
                Timestamp.from(future));
        jdbc.update("""
                INSERT INTO public.account_invitation
                    (id, email_normalized, role, inviter_account_id, invitation_status, created_at, expires_at)
                VALUES (?, ?, 'TEACHER', ?, 'EXPIRED', ?, ?)
                """, UUID.randomUUID(), "expired-teacher@example.test", admin, Timestamp.from(past),
                Timestamp.from(past.plusSeconds(60)));
        jdbc.update("""
                INSERT INTO public.account_invitation
                    (id, email_normalized, role, inviter_account_id, invitation_status, created_at, expires_at)
                VALUES (?, ?, 'TEACHER', ?, 'PENDING', ?, ?)
                """, UUID.randomUUID(), "lapsed-teacher@example.test", admin, Timestamp.from(past.minusSeconds(60)),
                Timestamp.from(past));
        jdbc.update("""
                INSERT INTO public.account_invitation
                    (id, email_normalized, role, inviter_account_id, invitation_status, created_at, expires_at)
                VALUES (?, ?, 'TEACHER', ?, 'CANCELLED', ?, ?)
                """, UUID.randomUUID(), "cancelled-teacher@example.test", admin, Timestamp.from(past),
                Timestamp.from(future));
        jdbc.update("""
                INSERT INTO public.account_invitation
                    (id, email_normalized, role, inviter_account_id, invitation_status, created_at, expires_at,
                     accepted_at, accepted_account_id)
                VALUES (?, ?, 'TEACHER', ?, 'ACCEPTED', ?, ?, ?, ?)
                """, UUID.randomUUID(), "accepted-teacher@example.test", admin, Timestamp.from(past),
                Timestamp.from(future), Timestamp.from(past.plusSeconds(30)), acceptedAccount);

        var accounts = context.getBean(AccountAdministration.class);
        var page = new AccountLifecycleViews.PageQuery(1, 20, "createdAt", true);
        var all = accounts.teacherInvitations(null, page);
        assertThat(all.items()).extracting(AccountLifecycleViews.TeacherInvitation::invitationStatus)
                .contains(AccountLifecycleViews.TeacherInvitationStatus.PENDING,
                        AccountLifecycleViews.TeacherInvitationStatus.EXPIRED,
                        AccountLifecycleViews.TeacherInvitationStatus.CANCELLED,
                        AccountLifecycleViews.TeacherInvitationStatus.ACCEPTED);
        assertThat(accounts.teacherInvitations(AccountLifecycleViews.TeacherInvitationStatus.PENDING, page).items())
                .extracting(AccountLifecycleViews.TeacherInvitation::email)
                .doesNotContain("lapsed-teacher@example.test");
        assertThat(accounts.teacherInvitations(AccountLifecycleViews.TeacherInvitationStatus.PENDING, page).items())
                .allSatisfy(value -> assertThat(value.invitationStatus())
                        .isEqualTo(AccountLifecycleViews.TeacherInvitationStatus.PENDING));
        assertThat(accounts.teacherInvitations(AccountLifecycleViews.TeacherInvitationStatus.EXPIRED, page).items())
                .extracting(AccountLifecycleViews.TeacherInvitation::email)
                .contains("lapsed-teacher@example.test");
        assertThat(accounts.teacherInvitations(AccountLifecycleViews.TeacherInvitationStatus.EXPIRED, page).items())
                .allSatisfy(value -> assertThat(value.invitationStatus())
                        .isEqualTo(AccountLifecycleViews.TeacherInvitationStatus.EXPIRED));
        assertThat(accounts.teacherInvitations(AccountLifecycleViews.TeacherInvitationStatus.EXPIRED, page).items())
                .filteredOn(value -> value.email().equals("lapsed-teacher@example.test"))
                .singleElement()
                .satisfies(value -> assertThat(value.cancellable()).isTrue());
        assertThat(accounts.teacherInvitations(AccountLifecycleViews.TeacherInvitationStatus.EXPIRED, page).items())
                .filteredOn(value -> value.email().equals("expired-teacher@example.test"))
                .singleElement()
                .satisfies(value -> assertThat(value.cancellable()).isFalse());
    }

    private static void assertConcurrentAvatarCleanup(AnnotationConfigApplicationContext context, JdbcTemplate jdbc)
            throws Exception {
        UUID epoch = runtimeEpoch(jdbc);
        String firstKey = "account/avatar/processed/concurrent-" + UUID.randomUUID() + ".png";
        String secondKey = "account/avatar/processed/concurrent-" + UUID.randomUUID() + ".png";
        var now = Instant.now().minusSeconds(60);
        jdbc.update("INSERT INTO public.account_avatar_cleanup (id, object_key, available_at) VALUES (?, ?, ?)",
                UUID.randomUUID(), firstKey, Timestamp.from(now));
        jdbc.update("INSERT INTO public.account_avatar_cleanup (id, object_key, available_at) VALUES (?, ?, ?)",
                UUID.randomUUID(), secondKey, Timestamp.from(now));
        var cleanup = context.getBean(AccountAvatarCleanup.class);
        var storage = context.getBean(AccountAvatarStorage.class);
        clearInvocations(storage);
        var start = new CountDownLatch(1);
        try (var pool = Executors.newFixedThreadPool(2)) {
            var first = pool.submit(() -> {
                await(start);
                cleanup.cleanupOne();
                return null;
            });
            var second = pool.submit(() -> {
                await(start);
                cleanup.cleanupOne();
                return null;
            });
            start.countDown();
            first.get(10, TimeUnit.SECONDS);
            second.get(10, TimeUnit.SECONDS);
        }
        assertThat(jdbc.queryForObject("""
                SELECT count(*) FROM public.account_avatar_cleanup WHERE object_key IN (?, ?)
                """, Integer.class, firstKey, secondKey)).isZero();
        verify(storage, times(2)).delete(org.mockito.ArgumentMatchers.anyString());

        String claimedKey = "account/avatar/processed/consumer-" + UUID.randomUUID() + ".png";
        UUID claimedId = UUID.randomUUID();
        jdbc.update("INSERT INTO public.account_avatar_cleanup (id, object_key, available_at) VALUES (?, ?, ?)",
                claimedId, claimedKey, Timestamp.from(now));
        var claimStart = new CountDownLatch(1);
        try (var pool = Executors.newFixedThreadPool(2)) {
            var first = pool.submit(() -> {
                await(claimStart);
                return cleanup.consume(claimedId, claimedKey, epoch);
            });
            var second = pool.submit(() -> {
                await(claimStart);
                return cleanup.consume(claimedId, claimedKey, epoch);
            });
            claimStart.countDown();
            assertThat(List.of(first.get(10, TimeUnit.SECONDS), second.get(10, TimeUnit.SECONDS)))
                    .contains(DeliveryDisposition.PROCESSED);
        }
        assertThat(cleanupCount(jdbc, claimedKey)).isZero();
        verify(storage, times(1)).delete(claimedKey);

        String deduplicated = "account/avatar/processed/dedupe-" + UUID.randomUUID() + ".png";
        var cleanupRows = context.getBean(AccountAvatarCleanupRepository.class);
        cleanupRows.enqueue(deduplicated, Instant.now());
        cleanupRows.enqueue(deduplicated, Instant.now().plusSeconds(60));
        assertThat(jdbc.queryForObject("""
                SELECT count(*) FROM public.account_avatar_cleanup WHERE object_key = ?
                """, Integer.class, deduplicated)).isEqualTo(1);

        String deferredKey = "account/avatar/processed/deferred-" + UUID.randomUUID() + ".png";
        jdbc.update("INSERT INTO public.account_avatar_cleanup (id, object_key, available_at) VALUES (?, ?, ?)",
                UUID.randomUUID(), deferredKey, Timestamp.from(Instant.now().minusSeconds(1)));
        doThrow(io.github.iy88.project2.account.kernel.AccountLifecycleFailure.unavailable())
                .doThrow(io.github.iy88.project2.account.kernel.AccountLifecycleFailure.unavailable())
                .doNothing().when(storage).delete(deferredKey);
        cleanup.cleanupOne();
        assertThat(attempts(jdbc, deferredKey)).isEqualTo(1);
        jdbc.update("UPDATE public.account_avatar_cleanup SET available_at = ? WHERE object_key = ?",
                Timestamp.from(Instant.now().minusSeconds(1)), deferredKey);
        cleanup.cleanupOne();
        assertThat(attempts(jdbc, deferredKey)).isEqualTo(2);
        jdbc.update("UPDATE public.account_avatar_cleanup SET available_at = ? WHERE object_key = ?",
                Timestamp.from(Instant.now().minusSeconds(1)), deferredKey);
        cleanup.cleanupOne();
        assertThat(jdbc.queryForObject("""
                SELECT count(*) FROM public.account_avatar_cleanup WHERE object_key = ?
                """, Integer.class, deferredKey)).isZero();
    }

    private static int attempts(JdbcTemplate jdbc, String objectKey) {
        return jdbc.queryForObject("SELECT attempts FROM public.account_avatar_cleanup WHERE object_key = ?",
                Integer.class, objectKey);
    }

    private static int avatarOutboxCount(JdbcTemplate jdbc) {
        return jdbc.queryForObject("""
                SELECT count(*) FROM public.async_outbox WHERE routing_key = 'account.avatar-cleanup'
                """, Integer.class);
    }

    private static UUID cleanupId(JdbcTemplate jdbc, String objectKey) {
        return jdbc.queryForObject("SELECT id FROM public.account_avatar_cleanup WHERE object_key = ?",
                UUID.class, objectKey);
    }

    private static UUID runtimeEpoch(JdbcTemplate jdbc) {
        return jdbc.queryForObject("SELECT recovery_epoch FROM public.async_runtime_state", UUID.class);
    }

    private static int cleanupCount(JdbcTemplate jdbc, String objectKey) {
        return jdbc.queryForObject("SELECT count(*) FROM public.account_avatar_cleanup WHERE object_key = ?",
                Integer.class, objectKey);
    }

    private static int cleanupAttempts(JdbcTemplate jdbc, String objectKey) {
        return attempts(jdbc, objectKey);
    }

    private static AvatarOutboxRow avatarOutbox(JdbcTemplate jdbc, UUID cleanupId, int dispatchNo) {
        return jdbc.queryForObject("""
                SELECT payload_ref, available_at, publish_state FROM public.async_outbox
                WHERE source_id = ? AND routing_key = 'account.avatar-cleanup' AND dispatch_no = ?
                """, (result, row) -> new AvatarOutboxRow(result.getString(1),
                result.getTimestamp(2).toInstant(), result.getString(3)), cleanupId, dispatchNo);
    }

    private record AvatarOutboxRow(String objectKey, Instant availableAt, String publishState) { }

    private record AvatarProbe(AvatarUploads avatars, OwnAccountProfile profiles, AccountAdministration administration,
            AccountAvatarCleanup cleanup, AccountAvatarStorage storage, JdbcTemplate jdbc,
            TransactionTemplate transactions, PGSimpleDataSource source) { }

    private static void assertJpaBusinessAndOutboxAtomicity(AnnotationConfigApplicationContext context,
            JdbcTemplate jdbc, UUID student, UUID admin) {
        var entities = context.getBean(jakarta.persistence.EntityManager.class);
        var events = context.getBean(AccountIdentityEvents.class);
        var transactions = new TransactionTemplate(context.getBean(PlatformTransactionManager.class));
        int statusChanges = jdbc.queryForObject("SELECT count(*) FROM public.account_status_change", Integer.class);
        int identityChanges = jdbc.queryForObject("SELECT count(*) FROM public.identity_change", Integer.class);
        int deliveries = jdbc.queryForObject("SELECT count(*) FROM public.identity_change_delivery", Integer.class);
        int outbox = jdbc.queryForObject("SELECT count(*) FROM public.async_outbox", Integer.class);
        transactions.executeWithoutResult(status -> events.statusChange(
                entities.find(AccountEntity.class, student), entities.find(AccountEntity.class, admin),
                AccountSessionIdentity.AccountStatus.DISABLED, "committed together", Instant.now()));
        assertThat(jdbc.queryForObject("SELECT count(*) FROM public.account_status_change", Integer.class))
                .isEqualTo(statusChanges + 1);
        assertThat(jdbc.queryForObject("SELECT count(*) FROM public.identity_change", Integer.class))
                .isEqualTo(identityChanges + 1);
        assertThat(jdbc.queryForObject("SELECT reason FROM public.account_status_change "
                + "WHERE account_id = ? ORDER BY occurred_at DESC LIMIT 1", String.class, student))
                .isEqualTo("committed together");
        assertThat(jdbc.queryForObject("SELECT change_type FROM public.identity_change "
                + "WHERE account_id = ? ORDER BY occurred_at DESC LIMIT 1", String.class, student))
                .isEqualTo("ACCOUNT_ENABLED");
        assertThat(jdbc.queryForObject("SELECT count(*) FROM public.identity_change_delivery", Integer.class))
                .isEqualTo(deliveries + 2);
        assertThat(jdbc.queryForObject("SELECT count(*) FROM public.async_outbox", Integer.class))
                .isEqualTo(outbox + 2);
        transactions.executeWithoutResult(status -> {
            events.statusChange(entities.find(AccountEntity.class, student),
                    entities.find(AccountEntity.class, admin), AccountSessionIdentity.AccountStatus.DISABLED,
                    "rolled back together", Instant.now());
            status.setRollbackOnly();
        });
        assertThat(jdbc.queryForObject("SELECT count(*) FROM public.account_status_change", Integer.class))
                .isEqualTo(statusChanges + 1);
        assertThat(jdbc.queryForObject("SELECT count(*) FROM public.identity_change", Integer.class))
                .isEqualTo(identityChanges + 1);
        assertThat(jdbc.queryForObject("SELECT count(*) FROM public.identity_change_delivery", Integer.class))
                .isEqualTo(deliveries + 2);
        assertThat(jdbc.queryForObject("SELECT count(*) FROM public.async_outbox", Integer.class))
                .isEqualTo(outbox + 2);
    }

    private static void assertStatusReplay(AccountAdministration accounts, JdbcTemplate jdbc, UUID admin, UUID student,
            long staleRevision, AccountLifecycleViews.AdminAccount enabled) {
        assertThatThrownBy(() -> accounts.setStatus(admin, student, AccountSessionIdentity.AccountStatus.DISABLED,
                staleRevision, null)).isInstanceOfSatisfying(AccountLifecycleFailure.class, error -> {
                    assertThat(error.code()).isEqualTo("REVISION_CONFLICT");
                    assertThat(error.details().get("revision")).isEqualTo(enabled.revision());
                });
        var replay = accounts.setStatus(admin, student, AccountSessionIdentity.AccountStatus.ENABLED,
                enabled.revision(), null);
        assertThat(replay.revision()).isEqualTo(enabled.revision());
        assertThat(replay.accountStatus()).isEqualTo(enabled.accountStatus());
        assertThat(jdbc.queryForList("""
                SELECT to_account_status FROM public.account_status_change
                WHERE account_id = ?
                """, String.class, student)).containsExactlyInAnyOrder("DISABLED", "ENABLED");
    }

    private static void assertEvents(AnnotationConfigApplicationContext context, JdbcTemplate jdbc, UUID student) {
        assertThat(jdbc.queryForList("""
                SELECT change_type FROM public.identity_change WHERE account_id = ?
                """, String.class, student)).containsExactlyInAnyOrder(
                "QUALIFICATION_REJECTED", "QUALIFICATION_APPROVED", "ACCOUNT_DISABLED", "ACCOUNT_ENABLED");
        assertThat(jdbc.queryForObject("SELECT count(*) FROM public.identity_change_delivery", Integer.class))
                .isEqualTo(8);
        verifyNoInteractions(context.getBean(AccountIdentityOutbox.class));
    }

    private static void assertEnrollment(AnnotationConfigApplicationContext context, JdbcTemplate jdbc, UUID admin,
            JdbcTemplate owner, String appRole) throws Exception {
        var codes = context.getBean(AccountEmailCodes.class);
        var enrollment = context.getBean(AccountEnrollment.class);
        var entry = new AccountEnrollment.EntryContext("entry", "csrf", "127.0.0.1");
        when(codes.entryNonce("entry", "csrf")).thenReturn("nonce");
        when(codes.consumeEntry("new@example.test", AccountEmailCodes.Purpose.REGISTER,
                null, "nonce", "123456")).thenReturn(true);
        var student = enrollment.register(new AccountEnrollment.CreationRequest(" New@Example.Test ", "123456",
                "新学生", FIXTURE_PASSWORD), entry);
        assertThat(student.role()).isEqualTo(AccountSessionIdentity.Role.STUDENT);
        var invitation = enrollment.inviteTeacher(admin, "invite@example.test");
        assertThat(enrollment.inviteTeacher(admin, "Invite@Example.Test").invitationId())
                .isEqualTo(invitation.invitationId());
        verify(codes).initialInvitation("invite@example.test", AccountEmailCodes.Purpose.INVITE_TEACHER,
                invitation.invitationId(), invitation.expiresAt());
        String token = "teacher-invitation-token";
        var credential = new AccountEmailCodes.InvitationCredential("invite@example.test",
                AccountEmailCodes.Purpose.INVITE_TEACHER, invitation.invitationId());
        when(codes.findInvitation(token)).thenReturn(Optional.of(credential));
        var wrongRole = new AccountEnrollment.ActivationRequest(token, AccountSessionIdentity.Role.ADMIN,
                "不匹配的管理员", FIXTURE_PASSWORD);
        assertInvalidInvitation(enrollment, wrongRole, entry);
        verify(codes, never()).consumeInvitation(credential, "nonce", token);
        var request = new AccountEnrollment.ActivationRequest(token, AccountSessionIdentity.Role.TEACHER,
                "新教师", FIXTURE_PASSWORD);
        when(codes.consumeInvitation(credential, "nonce", token)).thenReturn(false, true);
        assertInvalidInvitation(enrollment, request, entry);
        assertActivationRollback(jdbc, owner, appRole, enrollment, request, entry, invitation.invitationId());
        assertSingleActivation(enrollment, request, entry, codes, credential);
        verify(codes, times(3)).consumeInvitation(credential, "nonce", token);
        assertThat(jdbc.queryForObject("SELECT count(*) FROM public.account WHERE email_normalized = ?",
                Integer.class, "invite@example.test")).isEqualTo(1);
        assertControlledAdminInvite(context, jdbc, enrollment, codes, entry);
    }

    private static void assertActivationRollback(JdbcTemplate jdbc, JdbcTemplate owner, String appRole,
            AccountEnrollment enrollment, AccountEnrollment.ActivationRequest request,
            AccountEnrollment.EntryContext entry, UUID invitationId) {
        // Fail the identity fact write after the account and invitation changes, then prove that
        // all three writes still share one transaction.
        owner.execute("REVOKE INSERT ON public.identity_change FROM " + appRole);
        try {
            assertThatThrownBy(() -> enrollment.activate(request, entry))
                    .isInstanceOfAny(DataAccessException.class, PersistenceException.class);
        } finally {
            owner.execute("GRANT INSERT ON public.identity_change TO " + appRole);
        }
        assertThat(jdbc.queryForObject("SELECT invitation_status FROM public.account_invitation WHERE id = ?",
                String.class, invitationId)).isEqualTo("PENDING");
        assertThat(jdbc.queryForObject("SELECT count(*) FROM public.account WHERE email_normalized = ?",
                Integer.class, "invite@example.test")).isZero();
    }

    private static void assertSingleActivation(AccountEnrollment enrollment, AccountEnrollment.ActivationRequest request,
            AccountEnrollment.EntryContext entry, AccountEmailCodes codes,
            AccountEmailCodes.InvitationCredential credential) throws Exception {
        var lookups = new CountDownLatch(2);
        when(codes.findInvitation(request.token())).thenAnswer(call -> {
            lookups.countDown();
            await(lookups);
            return Optional.of(credential);
        });
        try (var attempts = Executors.newFixedThreadPool(2)) {
            var first = attempts.submit(() -> activationResult(enrollment, request, entry));
            var second = attempts.submit(() -> activationResult(enrollment, request, entry));
            assertThat(List.of(first.get(10, TimeUnit.SECONDS), second.get(10, TimeUnit.SECONDS)))
                    .containsExactlyInAnyOrder("TEACHER", "EMAIL_VERIFICATION_INVALID");
        }
    }

    private static String activationResult(AccountEnrollment enrollment, AccountEnrollment.ActivationRequest request,
            AccountEnrollment.EntryContext entry) {
        try {
            var account = enrollment.activate(request, entry);
            assertThat(account.email()).isEqualTo("invite@example.test");
            return account.accessLevel().name();
        } catch (AccountLifecycleFailure denied) {
            return denied.code();
        }
    }

    private static void assertInvalidInvitation(AccountEnrollment enrollment, AccountEnrollment.ActivationRequest request,
            AccountEnrollment.EntryContext entry) {
        assertThatThrownBy(() -> enrollment.activate(request, entry))
                .isInstanceOfSatisfying(AccountLifecycleFailure.class,
                        error -> assertThat(error.code()).isEqualTo("EMAIL_VERIFICATION_INVALID"));
    }

    private static void assertControlledAdminInvite(AnnotationConfigApplicationContext context, JdbcTemplate jdbc,
            AccountEnrollment enrollment, AccountEmailCodes codes, AccountEnrollment.EntryContext entry) {
        String email = "new-admin@example.test";
        String token = "administrator-invitation-token";
        var request = new AccountEnrollment.ActivationRequest(token, AccountSessionIdentity.Role.ADMIN,
                "新管理员", FIXTURE_PASSWORD);
        assertInvalidInvitation(enrollment, request, entry);
        UUID invitationId = UUID.randomUUID();
        jdbc.update("""
                INSERT INTO public.account_invitation
                    (id, email_normalized, role, invitation_status, created_at, expires_at)
                VALUES (?, ?, 'ADMIN', 'PENDING', CURRENT_TIMESTAMP, CURRENT_TIMESTAMP + INTERVAL '1 day')
                """, invitationId, email);
        var poller = context.getBean(PendingAdminInvitations.class);
        poller.enqueueOne();
        poller.enqueueOne();
        verify(codes).initialInvitation(org.mockito.ArgumentMatchers.eq(email),
                org.mockito.ArgumentMatchers.eq(AccountEmailCodes.Purpose.INVITE_ADMIN),
                org.mockito.ArgumentMatchers.eq(invitationId), org.mockito.ArgumentMatchers.any());
        var credential = new AccountEmailCodes.InvitationCredential(email, AccountEmailCodes.Purpose.INVITE_ADMIN,
                invitationId);
        when(codes.findInvitation(token)).thenReturn(Optional.of(credential));
        var wrongRole = new AccountEnrollment.ActivationRequest(token, AccountSessionIdentity.Role.TEACHER,
                "不匹配的教师", FIXTURE_PASSWORD);
        assertInvalidInvitation(enrollment, wrongRole, entry);
        verify(codes, never()).consumeInvitation(credential, "nonce", token);
        when(codes.consumeInvitation(credential, "nonce", token)).thenReturn(true);
        var activated = enrollment.activate(request, entry);
        assertThat(activated.accessLevel()).isEqualTo(AccessLevel.ADMIN);
        assertThat(activated.email()).isEqualTo(email);
        assertThat(jdbc.queryForObject("SELECT invitation_status FROM public.account_invitation WHERE id = ?",
                String.class, invitationId)).isEqualTo("ACCEPTED");
    }

    private static void assertAvatar(AnnotationConfigApplicationContext context, UUID student, UUID anotherAccount,
            JdbcTemplate owner) throws IOException, TimeoutException, InterruptedException {
        var probe = new AvatarProbe(context.getBean(AvatarUploads.class), context.getBean(OwnAccountProfile.class),
                context.getBean(AccountAdministration.class), context.getBean(AccountAvatarCleanup.class),
                context.getBean(AccountAvatarStorage.class), context.getBean(JdbcTemplate.class),
                new TransactionTemplate(context.getBean(PlatformTransactionManager.class)),
                context.getBean(PGSimpleDataSource.class));
        var bytes = AvatarContentTest.samplePng();
        when(probe.storage().signUpload(anyString(), eq("image/png"), eq(bytes.length), any()))
                .thenReturn(new AccountAvatarStorage.SignedUpload("https://oss.example.test/put", Map.of()));
        when(probe.storage().readBounded(anyString(), anyInt())).thenReturn(bytes);
        when(probe.storage().signRead(anyString(), any()))
                .thenAnswer(call -> "https://oss.example.test/" + call.getArgument(0));

        var request = new AvatarUploads.UploadRequest(UUID.randomUUID(), bytes.length, "image/png", "SHA-256",
                AvatarContentTest.checksum(bytes));
        var ticket = probe.avatars().begin(student, request);
        assertThat(probe.avatars().begin(student, request).uploadId()).isEqualTo(ticket.uploadId());
        assertThatThrownBy(() -> probe.avatars().confirm(anotherAccount, ticket.uploadId()))
                .isInstanceOfSatisfying(AccountLifecycleFailure.class,
                        error -> assertThat(error.code()).isEqualTo("AVATAR_NOT_FOUND"));
        String confirmed = "account/avatar/processed/" + ticket.uploadId() + ".png";
        String staging = "account/avatar/staging/" + ticket.uploadId();
        UUID stagingCleanup = cleanupId(probe.jdbc(), staging);
        assertThat(probe.cleanup().consume(stagingCleanup, staging, runtimeEpoch(probe.jdbc())))
                .isEqualTo(DeliveryDisposition.STALE);
        verify(probe.storage(), never()).delete(staging);

        var receipt = probe.avatars().confirm(student, ticket.uploadId());
        assertThat(receipt.uploadReceiptId()).isEqualTo(ticket.uploadId());
        var orphan = probe.avatars().begin(student, new AvatarUploads.UploadRequest(UUID.randomUUID(), bytes.length,
                "image/png", "SHA-256", AvatarContentTest.checksum(bytes)));
        assertOrphanAvatarCompensation(probe, student, orphan.uploadId(), owner);
        var bound = probe.avatars().bind(student, receipt.uploadReceiptId(), probe.profiles().get(student).revision());
        assertThat(bound.hasAvatar()).isTrue();
        assertThat(probe.administration().get(student).hasAvatar()).isTrue();
        assertThat(cleanupCount(probe.jdbc(), confirmed)).isZero();
        assertThat(avatarOutboxCount(probe.jdbc())).isZero();
        assertThat(probe.avatars().read(student).url()).contains(ticket.uploadId() + ".png");
        assertThat(probe.avatars().readForAdministration(student).url()).contains(ticket.uploadId() + ".png");

        var replacement = probe.avatars().begin(student, new AvatarUploads.UploadRequest(UUID.randomUUID(), bytes.length,
                "image/png", "SHA-256", AvatarContentTest.checksum(bytes)));
        var replacementReceipt = probe.avatars().confirm(student, replacement.uploadId());
        assertEventDrivenAvatarReplacement(probe, student, confirmed, replacement.uploadId(), replacementReceipt);
        String replacementKey = "account/avatar/processed/" + replacement.uploadId() + ".png";
        assertAvatarDeleteRetry(probe, student, replacementKey);
        var afterDelete = probe.profiles().get(student);
        assertThat(afterDelete.hasAvatar()).isFalse();
        assertThat(probe.administration().get(student).hasAvatar()).isFalse();
        probe.avatars().delete(student, afterDelete.revision());
        assertThat(probe.profiles().get(student).revision()).isEqualTo(afterDelete.revision());
    }

    private static void assertOrphanAvatarCompensation(AvatarProbe probe, UUID student, UUID orphanId,
            JdbcTemplate owner) {
        owner.execute("""
                CREATE FUNCTION public.sk_avatar_commit_failure() RETURNS trigger
                LANGUAGE plpgsql AS $$
                BEGIN
                    RAISE EXCEPTION 'synthetic avatar commit failure';
                END
                $$
                """);
        owner.execute("""
                CREATE TRIGGER sk_avatar_commit_failure BEFORE UPDATE ON public.account_avatar_upload
                FOR EACH ROW EXECUTE FUNCTION public.sk_avatar_commit_failure()
                """);
        try {
            assertThatThrownBy(() -> probe.avatars().confirm(student, orphanId))
                    .isInstanceOf(RuntimeException.class);
        } finally {
            owner.execute("DROP TRIGGER sk_avatar_commit_failure ON public.account_avatar_upload");
            owner.execute("DROP FUNCTION public.sk_avatar_commit_failure()");
        }
        verify(probe.storage()).putPng(org.mockito.ArgumentMatchers.endsWith(orphanId + ".png"),
                org.mockito.ArgumentMatchers.any());
        assertThat(cleanupCount(probe.jdbc(), "account/avatar/processed/" + orphanId + ".png")).isEqualTo(1);
    }

    private static void assertEventDrivenAvatarReplacement(AvatarProbe probe, UUID student, String oldKey,
            UUID replacementId, AvatarUploads.Receipt replacementReceipt)
            throws InterruptedException {
        var revision = probe.profiles().get(student).revision();
        var notified = new CountDownLatch(1);
        try (var listener = new PostgresNotificationListener(probe.source(),
                Map.of(PostgresNotificationChannels.OUTBOX, notified::countDown))) {
            listener.start();
            assertThat(listener.awaitReady(Duration.ofSeconds(5))).isTrue();
            probe.transactions().executeWithoutResult(status -> {
                probe.avatars().bind(student, replacementReceipt.uploadReceiptId(), revision);
                status.setRollbackOnly();
            });
            assertThat(probe.profiles().get(student).revision()).isEqualTo(revision);
            assertThat(cleanupCount(probe.jdbc(), oldKey)).isZero();
            assertThat(avatarOutboxCount(probe.jdbc())).isZero();
            assertThat(notified.await(500, TimeUnit.MILLISECONDS)).isFalse();

            var replaced = probe.avatars().bind(student, replacementReceipt.uploadReceiptId(), revision);
            assertThat(replaced.hasAvatar()).isTrue();
            assertThat(notified.await(5, TimeUnit.SECONDS)).isTrue();
            verify(probe.storage(), never()).delete(oldKey);
            String replacementKey = "account/avatar/processed/" + replacementId + ".png";
            assertThat(cleanupCount(probe.jdbc(), replacementKey)).isZero();
            assertThat(probe.avatars().read(student).url()).contains(replacementId + ".png");
            UUID oldCleanupId = cleanupId(probe.jdbc(), oldKey);
            var outbox = avatarOutbox(probe.jdbc(), oldCleanupId, 1);
            assertThat(outbox.objectKey()).isEqualTo(oldKey);
            assertThat(outbox.publishState()).isEqualTo("PENDING");
            assertThat(cleanupAttempts(probe.jdbc(), oldKey)).isZero();
            assertCurrentAvatarGuard(probe, replacementKey);
            assertOldAvatarConsumed(probe, student, oldCleanupId, oldKey, replacementId);
        }
    }

    private static void assertCurrentAvatarGuard(AvatarProbe probe, String currentKey) {
        UUID cleanupId = UUID.randomUUID();
        probe.jdbc().update("""
                INSERT INTO public.account_avatar_cleanup (id, object_key, available_at) VALUES (?, ?, ?)
                """, cleanupId, currentKey, Timestamp.from(Instant.now().minusSeconds(1)));
        assertThat(probe.cleanup().consume(cleanupId, currentKey, runtimeEpoch(probe.jdbc())))
                .isEqualTo(DeliveryDisposition.PROCESSED);
        verify(probe.storage(), never()).delete(currentKey);
        assertThat(cleanupAttempts(probe.jdbc(), currentKey)).isEqualTo(1);
        probe.jdbc().update("DELETE FROM public.account_avatar_cleanup WHERE id = ?", cleanupId);
    }

    private static void assertOldAvatarConsumed(AvatarProbe probe, UUID student, UUID cleanupId, String oldKey,
            UUID replacementId) {
        UUID epoch = runtimeEpoch(probe.jdbc());
        assertThat(probe.cleanup().consume(cleanupId, oldKey, epoch)).isEqualTo(DeliveryDisposition.PROCESSED);
        verify(probe.storage()).delete(oldKey);
        assertThat(cleanupCount(probe.jdbc(), oldKey)).isZero();
        assertThat(probe.cleanup().consume(cleanupId, oldKey, epoch)).isEqualTo(DeliveryDisposition.DUPLICATE);
        verify(probe.storage(), times(1)).delete(oldKey);
        assertThat(probe.avatars().read(student).url()).contains(replacementId + ".png");
    }

    private static void assertAvatarDeleteRetry(AvatarProbe probe, UUID student, String objectKey) {
        probe.avatars().delete(student, probe.profiles().get(student).revision());
        assertThat(probe.profiles().get(student).hasAvatar()).isFalse();
        assertThat(probe.administration().get(student).hasAvatar()).isFalse();
        assertThatThrownBy(() -> probe.avatars().read(student)).isInstanceOfSatisfying(AccountLifecycleFailure.class,
                error -> assertThat(error.code()).isEqualTo("AVATAR_NOT_FOUND"));
        verify(probe.storage(), never()).delete(objectKey);
        UUID cleanupId = cleanupId(probe.jdbc(), objectKey);
        UUID epoch = runtimeEpoch(probe.jdbc());
        doThrow(AccountLifecycleFailure.unavailable()).doNothing().when(probe.storage()).delete(objectKey);
        assertThat(probe.cleanup().consume(cleanupId, objectKey, epoch))
                .isEqualTo(DeliveryDisposition.PROCESSED);
        assertThat(cleanupAttempts(probe.jdbc(), objectKey)).isEqualTo(1);
        assertThat(cleanupCount(probe.jdbc(), objectKey)).isEqualTo(1);
        var retry = avatarOutbox(probe.jdbc(), cleanupId, 2);
        assertThat(retry.objectKey()).isEqualTo(objectKey);
        assertThat(retry.availableAt()).isAfter(Instant.now());
        verify(probe.storage(), times(1)).delete(objectKey);
        probe.jdbc().update("UPDATE public.account_avatar_cleanup SET available_at = ? WHERE id = ?",
                Timestamp.from(Instant.now().minusSeconds(1)), cleanupId);
        assertThat(probe.cleanup().consume(cleanupId, objectKey, epoch))
                .isEqualTo(DeliveryDisposition.PROCESSED);
        assertThat(cleanupCount(probe.jdbc(), objectKey)).isZero();
        verify(probe.storage(), times(2)).delete(objectKey);
    }

    private static void assertSharedRollback(AccountSessionIdentity identity, TransactionTemplate transactions,
            JdbcTemplate jdbc, UUID accountId) {
        transactions.executeWithoutResult(status -> {
            jdbc.update("UPDATE public.account SET display_name = ? WHERE id = ?", "uncommitted", accountId);
            assertThat(identity.findIdentity(accountId)).hasValueSatisfying(
                    account -> assertThat(account.displayName()).isEqualTo("uncommitted"));
            status.setRollbackOnly();
        });
        assertThat(identity.findIdentity(accountId)).hasValueSatisfying(
                account -> assertThat(account.displayName()).isEqualTo("示例学生"));
    }

    private static void assertCredentialChecks(AccountSessionIdentity identity, TransactionTemplate transactions,
            UUID enabledId, UUID disabledId) {
        var verified = transactions.execute(
                status -> identity.verifyForSession("  Student@Example.Test ", FIXTURE_PASSWORD));
        assertThat(verified).isInstanceOf(AccountSessionIdentity.Verified.class);
        var account = ((AccountSessionIdentity.Verified) verified).identity();
        assertThat(account.accountId()).isEqualTo(enabledId);
        assertThat(account.email()).isEqualTo(ENABLED_EMAIL);
        assertThat(account.accountStatus()).isEqualTo(AccountSessionIdentity.AccountStatus.ENABLED);
        assertThat(account.role()).isEqualTo(AccountSessionIdentity.Role.STUDENT);
        assertThat(account.accessLevel()).isEqualTo(AccessLevel.STUDENT);
        assertThat(account.revision()).isEqualTo(1);
        assertThat(account.credentialVersion()).isEqualTo(1);

        AccountSessionIdentity.CredentialCheck wrongPassword =
                transactions.execute(status -> identity.verifyForSession(ENABLED_EMAIL, "wrong password"));
        assertThat(wrongPassword).isEqualTo(AccountSessionIdentity.Rejected.INVALID_CREDENTIALS);
        AccountSessionIdentity.CredentialCheck unknownEmail =
                transactions.execute(status -> identity.verifyForSession("missing@example.test", FIXTURE_PASSWORD));
        assertThat(unknownEmail).isEqualTo(AccountSessionIdentity.Rejected.INVALID_CREDENTIALS);
        AccountSessionIdentity.CredentialCheck disabled =
                transactions.execute(status -> identity.verifyForSession(DISABLED_EMAIL, FIXTURE_PASSWORD));
        assertThat(disabled).isEqualTo(AccountSessionIdentity.Rejected.DISABLED);
        AccountSessionIdentity.CredentialCheck disabledWrongPassword =
                transactions.execute(status -> identity.verifyForSession(DISABLED_EMAIL, "wrong password"));
        assertThat(disabledWrongPassword).isEqualTo(AccountSessionIdentity.Rejected.INVALID_CREDENTIALS);
    }

    private static void assertIdentityReads(AccountSessionIdentity identity, UUID enabledId, UUID disabledId,
            UUID teacherId, UUID adminId) {
        assertThat(identity.findIdentity(enabledId)).hasValueSatisfying(account ->
                assertThat(account.role()).isEqualTo(AccountSessionIdentity.Role.STUDENT));
        assertThat(identity.findIdentity(disabledId)).hasValueSatisfying(account ->
                assertThat(account.accountStatus()).isEqualTo(AccountSessionIdentity.AccountStatus.DISABLED));
        assertThat(identity.findIdentity(teacherId)).hasValueSatisfying(account -> {
            assertThat(account.role()).isEqualTo(AccountSessionIdentity.Role.TEACHER);
            assertThat(account.teacherQualificationStatus())
                    .isEqualTo(AccountSessionIdentity.TeacherQualificationStatus.APPROVED);
            assertThat(account.accessLevel()).isEqualTo(AccessLevel.TEACHER);
        });
        assertThat(identity.findIdentity(adminId)).hasValueSatisfying(account ->
                assertThat(account.accessLevel()).isEqualTo(AccessLevel.ADMIN));
        assertThat(identity.findIdentity(UUID.randomUUID())).isEmpty();
    }

    private static void assertUniqueNormalizedEmail(JdbcTemplate app, AccountSessionIdentity identity) {
        assertThatThrownBy(() -> insertFixture(app, identity.normalizeEmail(" STUDENT@Example.Test "),
                "重复学生", "STUDENT", "NONE", "ENABLED"))
                .isInstanceOf(DataIntegrityViolationException.class);
    }

    private static void assertStorageFailure(AccountSessionIdentity identity, TransactionTemplate transactions,
            JdbcTemplate owner, String appRole, UUID enabledId) {
        owner.execute("REVOKE SELECT ON public.account FROM " + appRole);
        try {
            assertThatThrownBy(() -> identity.findIdentity(enabledId))
                    .isInstanceOf(AccountSessionIdentity.Unavailable.class);
            assertThatThrownBy(() -> transactions.execute(
                    status -> identity.verifyForSession(ENABLED_EMAIL, FIXTURE_PASSWORD)))
                    .isInstanceOf(AccountSessionIdentity.Unavailable.class);
        } finally {
            owner.execute("GRANT SELECT ON public.account TO " + appRole);
        }
        assertThat(identity.findIdentity(enabledId)).isPresent();
    }

    private static void assertRowLockUntilCommit(AccountSessionIdentity identity,
            TransactionTemplate transactions, PGSimpleDataSource appSource, UUID enabledId) throws Exception {
        var locked = new CountDownLatch(1);
        var attempted = new CountDownLatch(1);
        var lockState = new AtomicReference<String>();
        ExecutorService holder = Executors.newSingleThreadExecutor();
        ExecutorService contender = Executors.newSingleThreadExecutor();
        try {
            Future<?> holding = holder.submit(() -> transactions.executeWithoutResult(status -> {
                assertThat(identity.verifyForSession(ENABLED_EMAIL, FIXTURE_PASSWORD))
                        .isInstanceOf(AccountSessionIdentity.Verified.class);
                locked.countDown();
                await(attempted);
            }));
            Future<?> competing = contender.submit((Callable<Void>) () -> {
                await(locked);
                try (Connection connection = appSource.getConnection();
                        Statement timeout = connection.createStatement()) {
                    timeout.execute("SET lock_timeout = '250ms'");
                    try (PreparedStatement update = connection.prepareStatement(
                            "UPDATE public.account SET display_name = display_name WHERE email_normalized = ?")) {
                        update.setString(1, ENABLED_EMAIL);
                        update.executeUpdate();
                    } catch (SQLException failure) {
                        lockState.set(failure.getSQLState());
                    }
                } finally {
                    attempted.countDown();
                }
                return null;
            });
            holding.get(10, TimeUnit.SECONDS);
            competing.get(10, TimeUnit.SECONDS);
        } finally {
            holder.shutdownNow();
            contender.shutdownNow();
        }

        assertThat(lockState.get()).isEqualTo("55P03");
        new JdbcTemplate(appSource).update(
                "UPDATE public.account SET display_name = ? WHERE id = ?", "renamed after commit", enabledId);
        assertThat(new JdbcTemplate(appSource).queryForObject(
                "SELECT display_name FROM public.account WHERE id = ?", String.class, enabledId))
                .isEqualTo("renamed after commit");
    }

    private static void createDatabase(JdbcTemplate admin, String database, String ownerRole, String ownerPassword,
            String appRole, String appPassword) {
        admin.execute("CREATE ROLE " + ownerRole + " LOGIN PASSWORD '" + ownerPassword + "'");
        admin.execute("CREATE ROLE " + appRole + " LOGIN PASSWORD '" + appPassword + "'");
        admin.execute("CREATE DATABASE " + database + " OWNER " + ownerRole);
    }

    private static int migrate(PGSimpleDataSource ownerSource) {
        return Flyway.configure().dataSource(ownerSource).defaultSchema("public").load().migrate().migrationsExecuted;
    }

    private static void grantApplicationAccess(JdbcTemplate owner, String appRole) {
        owner.execute("GRANT USAGE ON SCHEMA public TO " + appRole);
        owner.execute("GRANT SELECT, INSERT, UPDATE, DELETE ON ALL TABLES IN SCHEMA public TO " + appRole);
        owner.execute("REVOKE ALL ON TABLE public.flyway_schema_history FROM " + appRole);
    }

    private static UUID insertFixture(JdbcTemplate jdbc, String email, String displayName, String role,
            String qualification, String status) {
        UUID id = UUID.randomUUID();
        jdbc.update("""
                INSERT INTO public.account (id, email_normalized, display_name, password_hash, email_verified_at,
                        role, teacher_qualification_status, account_status)
                VALUES (?, ?, ?, ?, clock_timestamp(), ?, ?, ?)
                """, id, email, displayName, FIXTURE_HASH, role, qualification, status);
        return id;
    }

    private static void dropDatabase(JdbcTemplate admin, String database, String ownerRole, String appRole) {
        admin.execute("SELECT pg_terminate_backend(pid) FROM pg_stat_activity WHERE datname = '" + database + "'");
        admin.execute("DROP DATABASE IF EXISTS " + database);
        admin.execute("DROP ROLE IF EXISTS " + appRole + ", " + ownerRole);
    }

    private static void await(CountDownLatch latch) {
        try {
            if (!latch.await(10, TimeUnit.SECONDS)) {
                throw new IllegalStateException("Timed out waiting for the lock test");
            }
        } catch (InterruptedException interrupted) {
            Thread.currentThread().interrupt();
            throw new IllegalStateException("Interrupted while waiting for the lock test", interrupted);
        }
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
            return new AdminSettings(required(properties, "DATABASE_URL"),
                    required(properties, "DATABASE_USERNAME"), required(properties, "DATABASE_PASSWORD"));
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
