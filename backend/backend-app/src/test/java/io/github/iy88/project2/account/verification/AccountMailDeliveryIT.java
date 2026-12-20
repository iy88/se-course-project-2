package io.github.iy88.project2.account.verification;

import io.github.iy88.project2.account.testsupport.RuntimeTestProperties;

import io.github.iy88.project2.account.admin.AccountAdministration;
import io.github.iy88.project2.account.admin.AdminAccountLifecycleController;
import io.github.iy88.project2.account.enrollment.AccountEnrollment;
import io.github.iy88.project2.account.enrollment.AccountEnrollmentController;
import io.github.iy88.project2.account.kernel.AccountEmail;
import io.github.iy88.project2.account.kernel.AccountPasswordHash;
import io.github.iy88.project2.account.kernel.AccountSessionIdentity.Role;
import io.github.iy88.project2.account.kernel.AccountSessionIdentity.TeacherQualificationStatus;
import io.github.iy88.project2.account.profile.AvatarUploads;
import io.github.iy88.project2.account.security.AccountLifecycleSecurityController;
import io.github.iy88.project2.account.session.AccountSessionController;
import io.github.iy88.project2.account.session.AccountSessionService;
import io.github.iy88.project2.account.support.AccountLifecycleErrorAdvice;
import io.github.iy88.project2.account.testsupport.MailAcceptanceEnvironment;
import io.github.iy88.project2.account.testsupport.MailpitInbox;
import io.github.iy88.project2.account.testsupport.RabbitTestConsumer;
import io.github.iy88.project2.account.testsupport.SessionTestFixture;
import io.github.iy88.project2.account.verification.AccountEmailCodes.Purpose;
import io.github.iy88.project2.core.async.consumer.DeliveryDisposition;
import io.github.iy88.project2.core.async.message.MessageEnvelope;
import io.github.iy88.project2.core.async.message.MessageEnvelopeCodec;
import io.github.iy88.project2.core.async.message.MessageKind;
import io.github.iy88.project2.core.async.outbox.OutboxPublisher;
import io.github.iy88.project2.core.security.session.SessionAccess;
import io.github.iy88.project2.http.ApiErrorAdvice;
import io.github.iy88.project2.http.PaginationLimits;
import io.github.iy88.project2.http.ApiSecurity;
import io.github.iy88.project2.http.RequestCorrelation;
import io.github.iy88.project2.rabbitmq.RabbitPublisher;
import io.github.iy88.project2.rabbitmq.OutboxRabbitTransport;
import io.github.iy88.project2.smtp.MailDelivery;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.Mockito.mock;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import jakarta.servlet.http.Cookie;
import java.io.IOException;
import java.net.URI;
import java.nio.file.Path;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.sql.Timestamp;
import java.time.Duration;
import java.time.Instant;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.Executors;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.TimeoutException;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.regex.Pattern;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.condition.EnabledIfSystemProperty;
import org.junit.jupiter.api.parallel.Execution;
import org.junit.jupiter.api.parallel.ExecutionMode;
import org.springframework.http.MediaType;
import org.springframework.mock.web.MockHttpServletResponse;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.setup.MockMvcBuilders;
import tools.jackson.databind.json.JsonMapper;

/**
 * Opt-in acceptance of the real HTTP, PostgreSQL outbox, RabbitMQ, SMTP adapter and test-inbox path.
 * Set it.mailEnvFile to a disposable dev environment; default CI does not enable this test.
 */
@EnabledIfSystemProperty(named = "it.mailEnvFile", matches = ".+")
@Execution(ExecutionMode.SAME_THREAD)
class AccountMailDeliveryIT {
    private static final String ORIGIN = "https://accounts.example.test";
    private static final String API = ORIGIN + ":443/api/v1";
    private static final String PASSWORD = "synthetic-mail-password";
    private static final String CODE_SUBJECT = "注册账号验证码";
    private static final String INVITE_SUBJECT = "教师账号激活邀请";
    private static final Pattern CODE = Pattern.compile(">([0-9]{6})</p>");
    private static final Pattern LINK = Pattern.compile("https?://[^\"<\\s]+/activate\\?token=([A-Za-z0-9_-]{43})");
    private static final JsonMapper JSON = JsonMapper.builder().build();

    @Test
    void deliveredCodeRegistersStudentAndInvitationLinkActivatesTeacher() throws Exception {
        var env = environment();
        try (var fixture = SessionTestFixture.accountLifecycle();
                var rig = new MailRig(fixture, env, new ProbeMail(env.smtp()))) {
            var mvc = mvc(fixture);
            var tag = tag();
            var admin = "admin." + tag + "@example.test";
            var student = AccountEmail.requireNormalized(env.address(tag + "-student"));
            var teacher = AccountEmail.requireNormalized(env.address(tag + "-teacher"));
            insertAccount(fixture, admin, Role.ADMIN, TeacherQualificationStatus.APPROVED);
            var adminSession = login(mvc, admin, "ADMIN");
            inviteTeacher(mvc, adminSession, teacher);
            var entry = entry(mvc);
            requestCode(mvc, entry, student);

            var studentVerification = verificationId(fixture, student, Purpose.REGISTER);
            var teacherVerification = verificationId(fixture, teacher, Purpose.INVITE_TEACHER);
            var historical = insertHistoricalTask(fixture);

            rig.publish();
            assertThat(outbox(fixture, studentVerification, 1).publishState()).isEqualTo("CONFIRMED");
            assertThat(outbox(fixture, teacherVerification, 1).publishState()).isEqualTo("CONFIRMED");
            rig.consume(Set.of(outbox(fixture, studentVerification, 1).messageId(),
                    outbox(fixture, teacherVerification, 1).messageId()));

            var studentMail = rig.await(student, CODE_SUBJECT);
            var teacherMail = rig.await(teacher, INVITE_SUBJECT);
            assertThat(rig.sends()).isEqualTo(2);
            String code = code(studentMail);
            String token = token(teacherMail, env.teacherOrigin());

            register(mvc, entry, student, code);
            activate(mvc, token);
            login(mvc, student, "STUDENT");
            login(mvc, teacher, "TEACHER");

            assertActivated(fixture, student, teacher, studentVerification, teacherVerification);
            assertHistoricalUntouched(fixture, historical);
            assertTerminalRedelivery(fixture, rig, studentVerification, student);
        }
    }

    @Test
    void smtpAcceptanceWithoutPersistedResultReusesTheSameMail() throws Exception {
        var env = environment();
        var probe = new ProbeMail(env.smtp());
        probe.failAfterAcceptance();
        try (var fixture = SessionTestFixture.accountLifecycle();
                var rig = new MailRig(fixture, env, probe)) {
            var mvc = mvc(fixture);
            var tag = tag();
            var student = AccountEmail.requireNormalized(env.address(tag + "-student"));
            var entry = entry(mvc);
            requestCode(mvc, entry, student);
            var verification = verificationId(fixture, student, Purpose.REGISTER);

            rig.publish();
            rig.consume(Set.of(outbox(fixture, verification, 1).messageId()));
            var first = rig.await(student, CODE_SUBJECT);
            String code = code(first);
            var firstRow = verification(fixture, verification);
            assertThat(firstRow.deliveryAttempts()).isEqualTo(1);
            assertThat(firstRow.deliveredAt()).isNull();
            assertThat(firstRow.protectedCode()).isNotNull();
            assertThat(outbox(fixture, verification, 2).publishState()).isEqualTo("PENDING");
            assertThat(probe.sends()).isEqualTo(1);

            fixture.clock.tick(Duration.ofSeconds(31));
            rig.publish();
            rig.consume(Set.of(outbox(fixture, verification, 2).messageId()));
            var second = rig.await(student, CODE_SUBJECT);
            if (!code(second).equals(code)) {
                throw new IllegalStateException("Retry changed the verification code");
            }
            var secondRow = verification(fixture, verification);
            assertThat(secondRow.expiresAt()).isEqualTo(firstRow.expiresAt());
            assertThat(secondRow.deliveryAttempts()).isEqualTo(2);
            assertThat(secondRow.deliveredAt()).isNotNull();
            assertThat(secondRow.protectedCode()).isNull();
            assertThat(probe.sends()).isEqualTo(2);

            register(mvc, entry, student, code);
            assertThat(account(fixture, student).role()).isEqualTo("STUDENT");
        }
    }

    @Test
    void concurrentRegistrationConsumesDeliveredCodeAtMostOnce() throws Exception {
        var env = environment();
        try (var fixture = SessionTestFixture.accountLifecycle();
                var rig = new MailRig(fixture, env, new ProbeMail(env.smtp()))) {
            var mvc = mvc(fixture);
            var tag = tag();
            var student = AccountEmail.requireNormalized(env.address(tag + "-student"));
            var entry = entry(mvc);
            requestCode(mvc, entry, student);
            var verification = verificationId(fixture, student, Purpose.REGISTER);
            rig.publish();
            rig.consume(Set.of(outbox(fixture, verification, 1).messageId()));
            String code = code(rig.await(student, CODE_SUBJECT));

            var start = new CountDownLatch(1);
            try (var pool = Executors.newFixedThreadPool(2)) {
                var first = pool.submit(() -> {
                    start.await();
                    return registerStatus(mvc, entry, student, code);
                });
                var second = pool.submit(() -> {
                    start.await();
                    return registerStatus(mvc, entry, student, code);
                });
                start.countDown();
                List<Integer> statuses = List.of(first.get(30, TimeUnit.SECONDS), second.get(30, TimeUnit.SECONDS));
                assertThat(statuses).filteredOn(status -> status == 201).hasSize(1);
                assertThat(statuses).allMatch(status -> status == 201 || status == 409 || status == 422);
            }
            assertThat(count(fixture, "account", "email_normalized", student)).isEqualTo(1);
            assertThat(verification(fixture, verification).consumedAt()).isNotNull();
        }
    }

    @Test
    void expiredInvitationCanBeResentAndTheReplacementLinkActivates() throws Exception {
        var env = environment();
        try (var fixture = SessionTestFixture.accountLifecycle();
                var rig = new MailRig(fixture, env, new ProbeMail(env.smtp()))) {
            var mvc = mvc(fixture);
            var tag = tag();
            var admin = "admin." + tag + "@example.test";
            var teacher = AccountEmail.requireNormalized(env.address(tag + "-teacher"));
            insertAccount(fixture, admin, Role.ADMIN, TeacherQualificationStatus.APPROVED);
            inviteTeacher(mvc, login(mvc, admin, "ADMIN"), teacher);
            var invitation = invitation(fixture, teacher);
            var original = verificationId(fixture, teacher, Purpose.INVITE_TEACHER);
            rig.publish();
            rig.consume(Set.of(outbox(fixture, original, 1).messageId()));
            String oldToken = token(rig.await(teacher, INVITE_SUBJECT), env.teacherOrigin());

            expireVerification(fixture, invitation.id());
            var resendEntry = entry(mvc);
            resend(mvc, resendEntry, oldToken, teacher);
            var replacement = verificationId(fixture, teacher, Purpose.INVITE_TEACHER);
            assertThat(replacement).isNotEqualTo(original);
            assertThat(verification(fixture, replacement).expiresAt()).isEqualTo(invitation.expiresAt());

            rig.publish();
            rig.consume(Set.of(outbox(fixture, replacement, 1).messageId()));
            String newToken = token(rig.await(teacher, INVITE_SUBJECT), env.teacherOrigin());
            if (newToken.equals(oldToken)) {
                throw new IllegalStateException("Resend kept the previous invitation token");
            }
            assertThat(invitationStatus(mvc, entry(mvc), oldToken)).isEqualTo("INVALID");
            assertThat(invitationStatus(mvc, entry(mvc), newToken)).isEqualTo("ACTIVE");

            activate(mvc, newToken);
            assertThat(invitation(fixture, teacher).status()).isEqualTo("ACCEPTED");
            assertThat(account(fixture, teacher).role()).isEqualTo("TEACHER");
        }
    }

    private static void assertActivated(SessionTestFixture fixture, String student, String teacher,
            UUID studentVerification, UUID teacherVerification) {
        assertThat(account(fixture, student).role()).isEqualTo("STUDENT");
        assertThat(account(fixture, student).status()).isEqualTo("ENABLED");
        assertThat(account(fixture, teacher).role()).isEqualTo("TEACHER");
        assertThat(account(fixture, teacher).qualification()).isEqualTo("APPROVED");

        var studentRow = verification(fixture, studentVerification);
        assertThat(studentRow.deliveredAt()).isNotNull();
        assertThat(studentRow.consumedAt()).isNotNull();
        assertThat(studentRow.protectedCode()).isNull();
        assertThat(studentRow.deliveryAttempts()).isEqualTo(1);
        var teacherRow = verification(fixture, teacherVerification);
        assertThat(teacherRow.deliveredAt()).isNotNull();
        assertThat(teacherRow.consumedAt()).isNotNull();
        assertThat(teacherRow.protectedCode()).isNull();
        assertThat(teacherRow.deliveryAttempts()).isEqualTo(1);

        var invitation = invitation(fixture, teacher);
        assertThat(invitation.status()).isEqualTo("ACCEPTED");
        assertThat(invitation.acceptedAccountId()).isEqualTo(account(fixture, teacher).id());
        assertThat(count(fixture, "identity_change", "account_id", account(fixture, teacher).id())).isEqualTo(1);
        assertThat(count(fixture, "teacher_qualification_application", "account_id",
                account(fixture, teacher).id())).isEqualTo(1);
    }

    private static void assertHistoricalUntouched(SessionTestFixture fixture, UUID event) {
        var outbox = outbox(fixture, event, 1);
        assertThat(outbox.publishState()).isEqualTo("PENDING");
        assertThat(outbox.publishAttempts()).isZero();
        assertThat(outbox.nextPublishAt()).isBefore(fixture.clock.instant());
    }

    private static void assertTerminalRedelivery(SessionTestFixture fixture, MailRig rig, UUID verification,
            String student) throws Exception {
        int before = rig.count(student, CODE_SUBJECT);
        var envelope = envelope(fixture, verification, 1);
        assertThat(rig.publish(envelope)).isEqualTo(RabbitPublisher.Outcome.CONFIRMED);
        UUID unrelated = UUID.randomUUID();
        assertThatThrownBy(() -> rig.consumeOne(unrelated))
                .isInstanceOf(IllegalStateException.class)
                .hasMessageContaining("Unexpected RabbitMQ delivery")
                .hasMessageContaining(envelope.messageId().toString())
                .hasMessageContaining(unrelated.toString());
        rig.consumeOne(envelope.messageId());
        assertThat(rig.count(student, CODE_SUBJECT)).isEqualTo(before);
        assertThat(rig.sends()).isEqualTo(2);
        assertThat(verification(fixture, verification).deliveryAttempts()).isEqualTo(1);
    }

    private static MockMvc mvc(SessionTestFixture fixture) {
        var enrollment = fixture.bean(AccountEnrollment.class);
        var sessions = fixture.bean(AccountSessionService.class);
        return MockMvcBuilders.standaloneSetup(
                        new AccountSessionController(sessions),
                        new AccountEnrollmentController(enrollment),
                        new AdminAccountLifecycleController(mock(AccountAdministration.class), enrollment,
                                mock(AvatarUploads.class), new PaginationLimits(100)),
                        fixture.bean(AccountLifecycleSecurityController.class))
                .addFilters(new RequestCorrelation())
                .addInterceptors(fixture.bean(ApiSecurity.class))
                .setControllerAdvice(new AccountLifecycleErrorAdvice(), new ApiErrorAdvice())
                .build();
    }

    private static Entry entry(MockMvc mvc) throws Exception {
        var response = mvc.perform(get(API + "/account/entry-context")).andExpect(status().isOk())
                .andReturn().getResponse();
        return new Entry(cookie(response, SessionAccess.ENTRY_COOKIE),
                JSON.readTree(response.getContentAsByteArray()).get("csrfToken").asText());
    }

    private static Session login(MockMvc mvc, String email, String role) throws Exception {
        var entry = entry(mvc);
        var response = mvc.perform(post(API + "/account/session").cookie(entry.cookie())
                        .header("Origin", ORIGIN).header("X-CSRF-Token", entry.csrf())
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(JSON.writeValueAsString(Map.of("email", email, "password", PASSWORD))))
                .andExpect(status().isOk()).andExpect(jsonPath("$.role").value(role))
                .andReturn().getResponse();
        return new Session(cookie(response, SessionAccess.SESSION_COOKIE),
                cookie(response, SessionAccess.CSRF_COOKIE).getValue());
    }

    private static void inviteTeacher(MockMvc mvc, Session session, String email) throws Exception {
        mvc.perform(post(API + "/admin/accounts/teachers").cookie(session.cookie())
                        .header("Origin", ORIGIN).header("X-CSRF-Token", session.csrf())
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(JSON.writeValueAsString(Map.of("email", email))))
                .andExpect(status().isAccepted());
    }

    private static void requestCode(MockMvc mvc, Entry entry, String email) throws Exception {
        mvc.perform(post(API + "/account/email-verifications").cookie(entry.cookie())
                        .header("Origin", ORIGIN).header("X-CSRF-Token", entry.csrf())
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(JSON.writeValueAsString(Map.of("email", email, "purpose", "REGISTER"))))
                .andExpect(status().isAccepted());
    }

    private static void register(MockMvc mvc, Entry entry, String email, String code) throws Exception {
        mvc.perform(post(API + "/accounts").cookie(entry.cookie())
                        .header("Origin", ORIGIN).header("X-CSRF-Token", entry.csrf())
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(JSON.writeValueAsString(Map.of("email", email, "verificationCode", code,
                                "displayName", "Synthetic Student", "password", PASSWORD))))
                .andExpect(status().isCreated()).andExpect(jsonPath("$.role").value("STUDENT"));
    }

    private static int registerStatus(MockMvc mvc, Entry entry, String email, String code) throws Exception {
        return mvc.perform(post(API + "/accounts").cookie(entry.cookie())
                        .header("Origin", ORIGIN).header("X-CSRF-Token", entry.csrf())
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(JSON.writeValueAsString(Map.of("email", email, "verificationCode", code,
                                "displayName", "Synthetic Student", "password", PASSWORD))))
                .andReturn().getResponse().getStatus();
    }

    private static void activate(MockMvc mvc, String token) throws Exception {
        var entry = entry(mvc);
        mvc.perform(post(API + "/account/invitations/activate").cookie(entry.cookie())
                        .header("Origin", ORIGIN).header("X-CSRF-Token", entry.csrf())
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(JSON.writeValueAsString(Map.of("token", token, "inviteRole", "TEACHER",
                                "displayName", "Synthetic Teacher", "password", PASSWORD))))
                .andExpect(status().isCreated()).andExpect(jsonPath("$.role").value("TEACHER"));
    }

    private static void resend(MockMvc mvc, Entry entry, String token, String email) throws Exception {
        mvc.perform(post(API + "/account/invitations/resend").cookie(entry.cookie())
                        .header("Origin", ORIGIN).header("X-CSRF-Token", entry.csrf())
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(JSON.writeValueAsString(Map.of("token", token, "email", email))))
                .andExpect(status().isAccepted()).andExpect(jsonPath("$.resendAfterSeconds").value(60));
    }

    private static String invitationStatus(MockMvc mvc, Entry entry, String token) throws Exception {
        var response = mvc.perform(post(API + "/account/invitations/status").cookie(entry.cookie())
                        .header("Origin", ORIGIN).header("X-CSRF-Token", entry.csrf())
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(JSON.writeValueAsString(Map.of("token", token))))
                .andExpect(status().isOk()).andReturn().getResponse();
        return JSON.readTree(response.getContentAsByteArray()).get("status").asText();
    }

    private static UUID insertAccount(SessionTestFixture fixture, String email, Role role,
            TeacherQualificationStatus qualification) {
        String normalized = AccountEmail.requireNormalized(email);
        UUID id = UUID.randomUUID();
        fixture.jdbc().update("""
                INSERT INTO public.account
                (id, email_normalized, display_name, password_hash, email_verified_at, role,
                 teacher_qualification_status, account_status)
                VALUES (?, ?, ?, ?, clock_timestamp(), ?, ?, 'ENABLED')
                """, id, normalized, "Synthetic " + role, AccountPasswordHash.encode(PASSWORD.toCharArray()),
                role.name(), qualification.name());
        return id;
    }

    private static UUID verificationId(SessionTestFixture fixture, String email, Purpose purpose) {
        return fixture.jdbc().queryForObject("""
                SELECT id FROM public.account_email_verification
                WHERE email_normalized=? AND purpose=? AND consumed_at IS NULL AND revoked_at IS NULL
                ORDER BY expires_at DESC LIMIT 1
                """, UUID.class, email, purpose.name());
    }

    private static Verification verification(SessionTestFixture fixture, UUID id) {
        return fixture.jdbc().queryForObject("""
                SELECT expires_at, delivered_at, consumed_at, protected_code, delivery_attempts, invitation_id
                FROM public.account_email_verification WHERE id=?
                """, (row, index) -> new Verification(id, instant(row, "expires_at"), instant(row, "delivered_at"),
                instant(row, "consumed_at"), row.getString("protected_code"), row.getInt("delivery_attempts"),
                row.getObject("invitation_id", UUID.class)), id);
    }

    private static Outbox outbox(SessionTestFixture fixture, UUID event, int dispatch) {
        return fixture.jdbc().queryForObject("""
                SELECT message_id, publish_state, publish_attempts, next_publish_at
                FROM public.async_outbox WHERE event_or_task_id=? AND dispatch_no=?
                """, (row, index) -> new Outbox(row.getObject("message_id", UUID.class), row.getString("publish_state"),
                row.getInt("publish_attempts"), instant(row, "next_publish_at")), event, dispatch);
    }

    private static MessageEnvelope envelope(SessionTestFixture fixture, UUID event, int dispatch) {
        return fixture.jdbc().queryForObject("""
                SELECT message_id, recovery_epoch, kind, schema_version, producer, source_type, source_id,
                       source_version, event_or_task_id, destination, routing_key, dispatch_no, payload_ref,
                       correlation_id, causation_id
                FROM public.async_outbox WHERE event_or_task_id=? AND dispatch_no=?
                """, (row, index) -> new MessageEnvelope(row.getObject("message_id", UUID.class),
                row.getObject("recovery_epoch", UUID.class), MessageKind.valueOf(row.getString("kind")),
                row.getString("schema_version"), row.getString("producer"), row.getString("source_type"),
                row.getObject("source_id", UUID.class), row.getLong("source_version"),
                row.getObject("event_or_task_id", UUID.class), row.getString("destination"),
                row.getString("routing_key"), row.getInt("dispatch_no"), row.getString("payload_ref"),
                row.getObject("correlation_id", UUID.class), row.getObject("causation_id", UUID.class)),
                event, dispatch);
    }

    private static Invitation invitation(SessionTestFixture fixture, String email) {
        return fixture.jdbc().queryForObject("""
                SELECT id, invitation_status, accepted_account_id, expires_at
                FROM public.account_invitation WHERE email_normalized=?
                """, (row, index) -> new Invitation(row.getObject("id", UUID.class), row.getString("invitation_status"),
                row.getObject("accepted_account_id", UUID.class), instant(row, "expires_at")), email);
    }

    private static Account account(SessionTestFixture fixture, String email) {
        return fixture.jdbc().queryForObject("""
                SELECT id, email_normalized, role, teacher_qualification_status, account_status
                FROM public.account WHERE email_normalized=?
                """, (row, index) -> new Account(row.getObject("id", UUID.class), row.getString("email_normalized"),
                row.getString("role"), row.getString("teacher_qualification_status"),
                row.getString("account_status")), email);
    }

    private static int count(SessionTestFixture fixture, String table, String column, Object value) {
        return fixture.jdbc().queryForObject("SELECT count(*) FROM public." + table + " WHERE " + column + "=?",
                Integer.class, value);
    }

    private static UUID insertHistoricalTask(SessionTestFixture fixture) {
        UUID event = UUID.randomUUID();
        Instant past = fixture.clock.instant().minusSeconds(3600);
        fixture.jdbc().update("""
                INSERT INTO public.async_outbox
                (message_id, recovery_epoch, kind, schema_version, producer, source_type, source_id, source_version,
                 event_or_task_id, destination, routing_key, dispatch_no, payload_ref, dedupe_digest,
                 available_at, next_publish_at, publish_state, publish_attempts)
                VALUES (?, ?, 'TASK', '1', 'test', 'history', ?, 1, ?, 'project2.event',
                        'identity.changed.course', 1, ?, ?, ?, ?, 'PENDING', 0)
                """, UUID.randomUUID(), epoch(fixture), event, event, event.toString(), UUID.randomUUID().toString(),
                Timestamp.from(past), Timestamp.from(past));
        return event;
    }

    private static UUID epoch(SessionTestFixture fixture) {
        return fixture.jdbc().queryForObject("SELECT recovery_epoch FROM public.async_runtime_state", UUID.class);
    }

    private static void expireVerification(SessionTestFixture fixture, UUID invitation) {
        fixture.jdbc().update("""
                UPDATE public.account_email_verification SET expires_at=?
                WHERE invitation_id=? AND consumed_at IS NULL AND revoked_at IS NULL
                """, Timestamp.from(fixture.clock.instant().minusSeconds(1)), invitation);
    }

    private static String code(MailpitInbox.Mail mail) {
        var matcher = CODE.matcher(mail.html());
        if (!matcher.find()) {
            throw new IllegalStateException("Verification email did not contain a code");
        }
        return matcher.group(1);
    }

    private static String token(MailpitInbox.Mail mail, String expectedOrigin) {
        var matcher = LINK.matcher(mail.html());
        if (!matcher.find()) {
            throw new IllegalStateException("Invitation email did not contain a link");
        }
        URI link = URI.create(matcher.group());
        if (!expectedOrigin.equals(link.getScheme() + "://" + link.getRawAuthority())) {
            throw new IllegalStateException("Invitation link did not use the configured site");
        }
        return matcher.group(1);
    }

    private static Cookie cookie(MockHttpServletResponse response, String name) {
        String header = response.getHeaders("Set-Cookie").stream()
                .filter(value -> value.startsWith(name + "=")).findFirst()
                .orElseThrow(() -> new IllegalStateException("Expected response cookie is missing"));
        String value = header.substring(name.length() + 1, header.indexOf(';'));
        return new Cookie(name, value);
    }

    private static Instant instant(ResultSet row, String column) throws SQLException {
        Timestamp value = row.getTimestamp(column);
        return value == null ? null : value.toInstant();
    }

    private static MailAcceptanceEnvironment environment() throws IOException {
        String mail = System.getProperty("it.mailEnvFile");
        if (mail == null) {
            throw new IllegalStateException("it.mailEnvFile is required");
        }
        String runtime = System.getProperty("it.envFile");
        return MailAcceptanceEnvironment.load(runtime == null ? null : Path.of(runtime), Path.of(mail));
    }

    private static String tag() {
        return UUID.randomUUID().toString().replace("-", "").substring(0, 12);
    }

    private record Entry(Cookie cookie, String csrf) { }

    private record Session(Cookie cookie, String csrf) { }

    private record Verification(UUID id, Instant expiresAt, Instant deliveredAt, Instant consumedAt,
            String protectedCode, int deliveryAttempts, UUID invitationId) { }

    private record Outbox(UUID messageId, String publishState, int publishAttempts, Instant nextPublishAt) { }

    private record Invitation(UUID id, String status, UUID acceptedAccountId, Instant expiresAt) { }

    private record Account(UUID id, String email, String role, String qualification, String status) { }

    private static final class ProbeMail implements MailDelivery {
        private final MailDelivery delegate;
        private final AtomicInteger sends = new AtomicInteger();
        private volatile boolean failAfterAcceptance;

        ProbeMail(MailDelivery delegate) {
            this.delegate = delegate;
        }

        void failAfterAcceptance() {
            failAfterAcceptance = true;
        }

        int sends() {
            return sends.get();
        }

        @Override
        public void sendHtml(String recipient, String subject, String html) {
            // Accept the message through the real adapter first, then fail the completion write.
            delegate.sendHtml(recipient, subject, html);
            sends.incrementAndGet();
            if (failAfterAcceptance) {
                failAfterAcceptance = false;
                throw new IllegalStateException("Synthetic post-acceptance failure");
            }
        }
    }

    private static final class MailRig implements AutoCloseable {
        private final ProbeMail mail;
        private final AccountVerificationMessaging messaging;
        private final AccountVerificationOutbox outbox;
        private final OutboxPublisher outboxPublisher;
        private final RabbitTestConsumer consumer;
        private final RabbitPublisher publisher;
        private final MailpitInbox inbox;
        private final MessageEnvelopeCodec codec = new MessageEnvelopeCodec();

        MailRig(SessionTestFixture fixture, MailAcceptanceEnvironment environment, ProbeMail mail) {
            this.mail = mail;
            var store = fixture.bean(AccountVerificationStore.class);
            outbox = fixture.bean(AccountVerificationOutbox.class);
            var publisherConnection = environment.publisherConnection();
            var consumerConnection = environment.consumerConnection();
            var delivery = new AccountVerificationDelivery(store, fixture.crypto(), outbox, mail, fixture.clock,
                    fixture.transactions(), environment.links());
            var runtimeSettings = AccountVerificationRuntimeSettings.from(RuntimeTestProperties.environment());
            messaging = new AccountVerificationMessaging(outbox, delivery, consumerConnection, runtimeSettings);
            outboxPublisher = new OutboxPublisher(outbox.store(),
                    new OutboxRabbitTransport(new RabbitPublisher(publisherConnection), Duration.ofSeconds(5)), codec);
            consumer = new RabbitTestConsumer(environment.rabbitClient("CONSUMER"));
            publisher = new RabbitPublisher(publisherConnection);
            inbox = environment.inbox();
        }

        void publish() {
            try {
                var epoch = outbox.openEpoch().orElseThrow();
                outboxPublisher.publishDue(epoch, AccountVerificationOutbox.ROUTE, 10, Instant.now());
            } catch (InterruptedException interrupted) {
                Thread.currentThread().interrupt();
                throw new IllegalStateException("RabbitMQ publication was interrupted", interrupted);
            }
        }

        RabbitPublisher.Outcome publish(MessageEnvelope envelope) {
            try {
                return publisher.publish(AccountVerificationOutbox.EXCHANGE, AccountVerificationOutbox.ROUTING_KEY,
                        envelope.messageId(), codec.encode(envelope), Duration.ofSeconds(10));
            } catch (InterruptedException interrupted) {
                Thread.currentThread().interrupt();
                throw new IllegalStateException("RabbitMQ publish was interrupted");
            }
        }

        void consume(Set<UUID> expected) {
            var remaining = new HashSet<>(expected);
            long deadline = System.nanoTime() + Duration.ofSeconds(30).toNanos();
            try {
                while (!remaining.isEmpty()) {
                    long budget = TimeUnit.NANOSECONDS.toMillis(deadline - System.nanoTime());
                    if (budget <= 0) {
                        throw new TimeoutException();
                    }
                    consumer.consumeOne(AccountVerificationOutbox.QUEUE, Duration.ofMillis(budget), () -> true,
                            message -> {
                                if (!remaining.contains(message.messageId())) {
                                    // Closing the channel without settling the delivery preserves the message.
                                    throw new IllegalStateException("Unexpected RabbitMQ delivery " + message.messageId()
                                            + "; waiting for " + remaining);
                                }
                                var disposition = messaging.process(message);
                                if (disposition != DeliveryDisposition.DEFERRED) {
                                    remaining.remove(message.messageId());
                                }
                                return disposition;
                            });
                }
            } catch (TimeoutException timeout) {
                throw new IllegalStateException("RabbitMQ delivery timed out; still waiting for " + remaining, timeout);
            } catch (InterruptedException interrupted) {
                Thread.currentThread().interrupt();
                throw new IllegalStateException("RabbitMQ delivery was interrupted; waiting for " + remaining, interrupted);
            } catch (IOException failure) {
                throw new IllegalStateException("RabbitMQ delivery failed; waiting for " + remaining, failure);
            }
        }

        void consumeOne(UUID expected) {
            consume(Set.of(expected));
        }

        MailpitInbox.Mail await(String recipient, String subject) throws Exception {
            return inbox.await(recipient, subject, Duration.ofSeconds(30));
        }

        int count(String recipient, String subject) throws Exception {
            return inbox.count(recipient, subject);
        }

        int sends() {
            return mail.sends();
        }

        @Override
        public void close() {
            messaging.close();
        }
    }
}
