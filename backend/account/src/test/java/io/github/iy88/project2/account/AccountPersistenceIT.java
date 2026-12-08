package io.github.iy88.project2.account;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.Mockito.doThrow;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.times;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.sql.Connection;
import java.sql.PreparedStatement;
import java.sql.SQLException;
import java.sql.Statement;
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
import java.util.concurrent.atomic.AtomicReference;

import io.github.iy88.project2.core.async.MessageIntent;
import io.github.iy88.project2.core.security.AccessLevel;
import org.flywaydb.core.Flyway;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.condition.EnabledIfSystemProperty;
import org.mockito.ArgumentCaptor;
import org.postgresql.ds.PGSimpleDataSource;
import org.springframework.boot.autoconfigure.EnableAutoConfiguration;
import org.springframework.context.annotation.AnnotationConfigApplicationContext;
import org.springframework.context.annotation.Configuration;
import org.springframework.core.env.MapPropertySource;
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
                assertLifecycle(context, app, enabledId, adminId);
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
                TeacherApplicationRepository.class, AccountIdentityEvents.class, TeacherApplications.class,
                AccountAdministration.class, OwnAccountProfile.class, AccountEnrollment.class, AvatarUploads.class,
                PendingAdminInvitations.class);
        context.registerBean(AccountIdentityOutbox.class, () -> mock(AccountIdentityOutbox.class));
        context.registerBean(AccountSessionRevoker.class, () -> mock(AccountSessionRevoker.class));
        context.registerBean(AccountEmailCodes.class, () -> mock(AccountEmailCodes.class));
        context.registerBean(AccountAvatarStorage.class, () -> mock(AccountAvatarStorage.class));
        context.refresh();
        return context;
    }

    @Configuration(proxyBeanMethods = false)
    @EnableAutoConfiguration
    static class JpaIntegrationConfiguration {
    }

    private static void assertLifecycle(AnnotationConfigApplicationContext context, JdbcTemplate jdbc,
            UUID student, UUID admin) throws Exception {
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
        assertThat(jdbc.queryForObject("SELECT count(*) FROM public.identity_change_delivery", Integer.class))
                .isEqualTo(8);
        assertThat(profiles.update(student, "新昵称", enabled.revision()).displayName()).isEqualTo("新昵称");
        assertEvents(context, student);
        assertEnrollment(context, jdbc, admin);
        assertAvatar(context, student, admin);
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

    private static void assertEvents(AnnotationConfigApplicationContext context, UUID student) {
        var event = ArgumentCaptor.forClass(MessageIntent.class);
        verify(context.getBean(AccountIdentityOutbox.class), times(8)).enqueue(event.capture());
        assertThat(event.getAllValues()).allSatisfy(intent -> {
            assertThat(intent.envelope().sourceId()).isEqualTo(student);
            assertThat(intent.envelope().payloadRef()).isEqualTo(intent.envelope().eventOrTaskId().toString());
            assertThat(intent.envelope().routingKey()).isIn("identity.changed.course.0", "identity.changed.feedback.0");
        });
        assertThat(event.getAllValues().stream().map(intent -> intent.envelope().destination()))
                .containsOnly("identity.changed.course", "identity.changed.feedback");
    }

    private static void assertEnrollment(AnnotationConfigApplicationContext context, JdbcTemplate jdbc, UUID admin)
            throws Exception {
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
        assertActivationRollback(context, jdbc, enrollment, request, entry, invitation.invitationId());
        assertSingleActivation(enrollment, request, entry, codes, credential);
        verify(codes, times(3)).consumeInvitation(credential, "nonce", token);
        assertThat(jdbc.queryForObject("SELECT count(*) FROM public.account WHERE email_normalized = ?",
                Integer.class, "invite@example.test")).isEqualTo(1);
        assertControlledAdminInvite(context, jdbc, enrollment, codes, entry);
    }

    private static void assertActivationRollback(AnnotationConfigApplicationContext context, JdbcTemplate jdbc,
            AccountEnrollment enrollment, AccountEnrollment.ActivationRequest request,
            AccountEnrollment.EntryContext entry, UUID invitationId) {
        var outbox = context.getBean(AccountIdentityOutbox.class);
        doThrow(AccountLifecycleFailure.unavailable()).doNothing()
                .when(outbox).enqueue(org.mockito.ArgumentMatchers.any());
        assertThatThrownBy(() -> enrollment.activate(request, entry))
                .isInstanceOfSatisfying(AccountLifecycleFailure.class,
                        error -> assertThat(error.code()).isEqualTo("DEPENDENCY_UNAVAILABLE"));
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

    private static void assertAvatar(AnnotationConfigApplicationContext context, UUID student, UUID anotherAccount)
            throws IOException {
        var avatars = context.getBean(AvatarUploads.class);
        var profiles = context.getBean(OwnAccountProfile.class);
        var storage = context.getBean(AccountAvatarStorage.class);
        var bytes = AvatarContentTest.samplePng();
        when(storage.signUpload(org.mockito.ArgumentMatchers.anyString(), org.mockito.ArgumentMatchers.eq("image/png"),
                org.mockito.ArgumentMatchers.eq(bytes.length), org.mockito.ArgumentMatchers.any()))
                .thenReturn(new AccountAvatarStorage.SignedUpload("https://oss.example.test/put", Map.of()));
        var request = new AvatarUploads.UploadRequest(UUID.randomUUID(), bytes.length, "image/png", "SHA-256",
                AvatarContentTest.checksum(bytes));
        var ticket = avatars.begin(student, request);
        assertThat(avatars.begin(student, request).uploadId()).isEqualTo(ticket.uploadId());
        assertThatThrownBy(() -> avatars.confirm(anotherAccount, ticket.uploadId()))
                .isInstanceOfSatisfying(AccountLifecycleFailure.class,
                        error -> assertThat(error.code()).isEqualTo("AVATAR_NOT_FOUND"));
        when(storage.readBounded(org.mockito.ArgumentMatchers.endsWith(ticket.uploadId().toString()),
                org.mockito.ArgumentMatchers.anyInt())).thenReturn(bytes);
        var confirmed = avatars.confirm(student, ticket.uploadId());
        assertThat(confirmed.uploadReceiptId()).isEqualTo(ticket.uploadId());
        var bound = avatars.bind(student, confirmed.uploadReceiptId(), profiles.get(student).revision());
        assertThat(bound.hasAvatar()).isTrue();
        when(storage.signRead(org.mockito.ArgumentMatchers.endsWith(ticket.uploadId() + ".png"),
                org.mockito.ArgumentMatchers.any())).thenReturn("https://oss.example.test/avatar");
        assertThat(avatars.read(student).url()).isEqualTo("https://oss.example.test/avatar");
        avatars.delete(student, bound.revision());
        var fallback = profiles.get(student);
        assertThat(fallback.hasAvatar()).isFalse();
        assertThatThrownBy(() -> avatars.read(student)).isInstanceOfSatisfying(AccountLifecycleFailure.class,
                error -> assertThat(error.code()).isEqualTo("AVATAR_NOT_FOUND"));
        avatars.delete(student, fallback.revision());
        assertThat(profiles.get(student).revision()).isEqualTo(fallback.revision());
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
