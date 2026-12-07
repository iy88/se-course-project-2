package io.github.iy88.project2.http;

import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.delete;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.patch;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.put;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.header;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import java.time.Instant;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.UUID;

import io.github.iy88.project2.account.AccountAdministration;
import io.github.iy88.project2.account.AccountEnrollment;
import io.github.iy88.project2.account.AccountLifecycleFailure;
import io.github.iy88.project2.account.AccountLifecycleViews.AdminAccount;
import io.github.iy88.project2.account.AccountLifecycleViews.AdminApplication;
import io.github.iy88.project2.account.AccountLifecycleViews.Applicant;
import io.github.iy88.project2.account.AccountLifecycleViews.ApplicationSource;
import io.github.iy88.project2.account.AccountLifecycleViews.ApplicationStatus;
import io.github.iy88.project2.account.AccountLifecycleViews.Decision;
import io.github.iy88.project2.account.AccountLifecycleViews.Invitation;
import io.github.iy88.project2.account.AccountLifecycleViews.MyApplication;
import io.github.iy88.project2.account.AccountLifecycleViews.Profile;
import io.github.iy88.project2.account.AccountLifecycleViews.ResultPage;
import io.github.iy88.project2.account.AccountLifecycleViews.Summary;
import io.github.iy88.project2.account.AccountSessionIdentity.AccountStatus;
import io.github.iy88.project2.account.AccountSessionIdentity.Role;
import io.github.iy88.project2.account.AccountSessionIdentity.TeacherQualificationStatus;
import io.github.iy88.project2.account.AvatarUploads;
import io.github.iy88.project2.account.OwnAccountProfile;
import io.github.iy88.project2.account.TeacherApplications;
import io.github.iy88.project2.core.security.AccessLevel;
import io.github.iy88.project2.core.security.SessionAccess;
import jakarta.servlet.http.Cookie;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.support.StaticListableBeanFactory;
import org.springframework.dao.DataAccessResourceFailureException;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.request.MockHttpServletRequestBuilder;
import org.springframework.test.web.servlet.setup.MockMvcBuilders;

class AccountLifecycleHttpTest {
    private static final String ORIGIN = "https://accounts.example.test";
    private static final String API = ORIGIN + ":443/api/v1";
    private static final UUID STUDENT = UUID.fromString("00000000-0000-4000-8000-000000000001");
    private static final UUID ADMIN = UUID.fromString("00000000-0000-4000-8000-000000000002");
    private static final UUID RECORD = UUID.fromString("00000000-0000-4000-8000-000000000003");
    private static final Instant NOW = Instant.parse("2026-12-07T12:00:00Z");
    private static final String PROFILE = API + "/account/profile";
    private static final String ADMIN_ACCOUNTS = API + "/admin/accounts";
    private static final String APPLICATIONS = API + "/account/teacher-applications";
    private static final String ADMIN_APPLICATIONS = API + "/admin/teacher-applications";
    private static final String EMAIL = "student@example.test";
    private static final String NEW_ACCOUNT =
            """
            {"email":"student@example.test","verificationCode":"123456","displayName":"Student",            "password":"synthetic-password"}
            """;
    private static final String ACTIVATION = """
            {"token":"fixture-invitation-token","inviteRole":"TEACHER",
             "displayName":"Teacher","password":"synthetic-password"}
            """;
    private final SessionAccess sessions = mock(SessionAccess.class);
    private final AccountEnrollment enrollment = mock(AccountEnrollment.class);
    private final AccountAdministration accounts = mock(AccountAdministration.class);
    private final TeacherApplications applications = mock(TeacherApplications.class);
    private final OwnAccountProfile profiles = mock(OwnAccountProfile.class);
    private final AvatarUploads avatars = mock(AvatarUploads.class);
    private MockMvc mvc;

    @BeforeEach
    void setup() {
        var beans = new StaticListableBeanFactory();
        beans.addBean("sessions", sessions);
        mvc = MockMvcBuilders.standaloneSetup(new AccountEnrollmentController(enrollment),
                new AdminAccountLifecycleController(accounts, enrollment), new TeacherApplicationController(applications),
                new OwnAccountProfileController(profiles, avatars)).addFilters(new RequestCorrelation())
                .addInterceptors(new ApiSecurity(beans.getBeanProvider(SessionAccess.class)))
                .setControllerAdvice(new AccountLifecycleErrorAdvice(), new ApiErrorAdvice()).build();
        when(sessions.resolve("student")).thenReturn(Optional.of(new SessionAccess.Identity(STUDENT, AccessLevel.STUDENT)));
        when(sessions.resolve("admin")).thenReturn(Optional.of(new SessionAccess.Identity(ADMIN, AccessLevel.ADMIN)));
        when(sessions.resolve("pending")).thenReturn(
                Optional.of(new SessionAccess.Identity(STUDENT, AccessLevel.PENDING_TEACHER)));
        when(sessions.matchesEntryCsrf("entry", "csrf")).thenReturn(true);
        when(sessions.matchesSessionCsrf("student", "csrf")).thenReturn(true);
        when(sessions.matchesSessionCsrf("admin", "csrf")).thenReturn(true);
    }

    @Test
    void registrationUsesEntryCsrfAndReturnsAccountSummary() throws Exception {
        var summary = new Summary(STUDENT, EMAIL, "Student", Role.STUDENT, TeacherQualificationStatus.NONE,
                AccountStatus.ENABLED, AccessLevel.STUDENT, 1, NOW);
        when(enrollment.register(any(), any())).thenReturn(summary);
        mvc.perform(post(API + "/accounts").contentType("application/json").content(NEW_ACCOUNT))
                .andExpect(status().isForbidden());
        mvc.perform(entry(post(API + "/accounts"), NEW_ACCOUNT)).andExpect(status().isCreated())
                .andExpect(jsonPath("$.accountId").value(STUDENT.toString()))
                .andExpect(header().string("Cache-Control", "no-store"));
    }

    @Test
    void activationAcceptsOnlyAnInvitationRoleAndRequiresEntryCsrf() throws Exception {
        var summary = new Summary(STUDENT, EMAIL, "Teacher", Role.TEACHER, TeacherQualificationStatus.APPROVED,
                AccountStatus.ENABLED, AccessLevel.TEACHER, 1, NOW);
        when(enrollment.activate(any(), any())).thenReturn(summary);
        String endpoint = API + "/account/invitations/activate";
        mvc.perform(post(endpoint).contentType("application/json").content(ACTIVATION))
                .andExpect(status().isForbidden());
        mvc.perform(entry(post(endpoint), ACTIVATION)).andExpect(status().isCreated())
                .andExpect(jsonPath("$.role").value("TEACHER"))
                .andExpect(header().string("Cache-Control", "no-store"));
        verify(enrollment).activate(eq(new AccountEnrollment.ActivationRequest("fixture-invitation-token",
                Role.TEACHER, "Teacher", "synthetic-password")), any());
        mvc.perform(entry(post(endpoint), ACTIVATION.replace("TEACHER", "STUDENT")))
                .andExpect(status().isUnprocessableContent()).andExpect(jsonPath("$.code").value("INPUT_INVALID"));
        mvc.perform(entry(post(endpoint), NEW_ACCOUNT))
                .andExpect(status().isUnprocessableContent()).andExpect(jsonPath("$.code").value("INPUT_INVALID"));
    }

    @Test
    void limitsAccountAdminRoutesToAdministratorsAndMapsResponses() throws Exception {
        var view = account();
        when(accounts.search(any(), any(), any(), any(), any())).thenReturn(new ResultPage<>(List.of(view), 1, 20, 1));
        when(accounts.get(STUDENT)).thenReturn(view);
        when(accounts.setStatus(eq(ADMIN), eq(STUDENT), any(), eq(1L), any())).thenReturn(view);
        when(enrollment.inviteTeacher(ADMIN, EMAIL)).thenReturn(new Invitation(RECORD, "PENDING", NOW));
        mvc.perform(get(ADMIN_ACCOUNTS).cookie(session("student"))).andExpect(status().isForbidden());
        mvc.perform(get(ADMIN_ACCOUNTS).cookie(session("admin")).param("role", "STUDENT")
                .param("accountStatus", "ENABLED").param("teacherQualificationStatus", "NONE")
                .param("sort", "displayName,asc")).andExpect(status().isOk())
                .andExpect(jsonPath("$.items[0].email").value(EMAIL));
        mvc.perform(get(ADMIN_ACCOUNTS).cookie(session("admin")).param("size", "101"))
                .andExpect(status().isUnprocessableContent()).andExpect(jsonPath("$.details.fields[0]").value("size"));
        mvc.perform(get(ADMIN_ACCOUNTS).cookie(session("admin")).param("sort", "unsafe,asc"))
                .andExpect(status().isUnprocessableContent());
        mvc.perform(get(ADMIN_ACCOUNTS + "/" + STUDENT).cookie(session("admin"))).andExpect(status().isOk())
                .andExpect(jsonPath("$.credentialVersion").doesNotExist());
        mvc.perform(write(post(ADMIN_ACCOUNTS + "/teachers"), "admin", "{\"email\":\"" + EMAIL + "\"}"))
                .andExpect(status().isAccepted()).andExpect(jsonPath("$.invitationId").value(RECORD.toString()));
        mvc.perform(write(post(ADMIN_ACCOUNTS + "/" + STUDENT + "/disable"), "admin", "{\"expectedRevision\":1}"))
                .andExpect(status().isOk());
        mvc.perform(write(post(ADMIN_ACCOUNTS + "/" + STUDENT + "/enable"), "admin", "{\"expectedRevision\":1}"))
                .andExpect(status().isOk());
    }

    @Test
    void returnsOwnQualificationAndAdminDecisionWithoutChangingAuthority() throws Exception {
        var mine = new MyApplication(RECORD, ApplicationStatus.PENDING, "Teaching plan", null, NOW, null, 1);
        var view = new AdminApplication(RECORD, new Applicant(STUDENT, "Student", EMAIL), ApplicationSource.SELF_APPLIED,
                ApplicationStatus.PENDING, "Teaching plan", null, NOW, null, null, 1);
        when(applications.submit(STUDENT, "Teaching plan")).thenReturn(mine);
        when(applications.mine(eq(STUDENT), any())).thenReturn(new ResultPage<>(List.of(mine), 1, 20, 1));
        when(applications.queue(eq(ApplicationStatus.PENDING), any())).thenReturn(new ResultPage<>(List.of(view), 1, 20, 1));
        when(applications.detail(RECORD)).thenReturn(view);
        when(applications.decide(eq(ADMIN), eq(RECORD), eq(1L), any(), org.mockito.ArgumentMatchers.anyBoolean()))
                .thenReturn(new Decision(view, account()));
        mvc.perform(write(post(APPLICATIONS), "student", "{\"statement\":\"Teaching plan\"}"))
                .andExpect(status().isCreated()).andExpect(jsonPath("$.applicationStatus").value("PENDING"));
        mvc.perform(get(APPLICATIONS).cookie(session("pending"))).andExpect(status().isOk())
                .andExpect(jsonPath("$.items[0].applicationId").value(RECORD.toString()));
        mvc.perform(get(ADMIN_APPLICATIONS).cookie(session("admin")).param("applicationStatus", "PENDING"))
                .andExpect(status().isOk()).andExpect(jsonPath("$.items[0].applicant.email").value(EMAIL));
        mvc.perform(get(ADMIN_APPLICATIONS + "/" + RECORD).cookie(session("admin"))).andExpect(status().isOk());
        mvc.perform(write(post(ADMIN_APPLICATIONS + "/" + RECORD + "/approve"), "admin", "{\"expectedRevision\":1}"))
                .andExpect(status().isOk()).andExpect(jsonPath("$.account.accountId").value(STUDENT.toString()));
        mvc.perform(write(post(ADMIN_APPLICATIONS + "/" + RECORD + "/reject"), "admin",
                "{\"expectedRevision\":1,\"reason\":\"More detail\"}")).andExpect(status().isOk());
    }

    @Test
    void handlesRevisionedOwnProfileAndAvatarRoutes() throws Exception {
        var profile = new Profile(STUDENT, "Student", EMAIL, NOW, false, 1);
        when(profiles.get(STUDENT)).thenReturn(profile);
        when(profiles.update(STUDENT, "Student", 1L)).thenReturn(profile);
        when(avatars.bind(STUDENT, RECORD, 1L)).thenReturn(profile);
        when(avatars.read(STUDENT)).thenReturn(new AvatarUploads.ReadUrl("https://media.example.test/avatar", NOW));
        when(avatars.begin(eq(STUDENT), any())).thenReturn(new AvatarUploads.Ticket(RECORD,
                "https://media.example.test/put", Map.of("Content-Type", "image/png"), NOW));
        when(avatars.confirm(STUDENT, RECORD)).thenReturn(new AvatarUploads.Receipt(RECORD));
        mvc.perform(get(PROFILE).cookie(session("pending"))).andExpect(status().isOk())
                .andExpect(jsonPath("$.hasAvatar").value(false)).andExpect(header().string("ETag", "\"1\""));
        mvc.perform(write(patch(PROFILE), "student", "{\"displayName\":\"Student\",\"expectedRevision\":1}"))
                .andExpect(status().isOk());
        mvc.perform(write(put(PROFILE + "/avatar"), "student",
                "{\"uploadReceiptId\":\"" + RECORD + "\",\"expectedRevision\":1}")).andExpect(status().isOk());
        mvc.perform(get(PROFILE + "/avatar").cookie(session("student"))).andExpect(status().isOk());
        mvc.perform(write(delete(PROFILE + "/avatar"), "student", "").header("If-Match", "\"1\""))
                .andExpect(status().isNoContent());
        mvc.perform(write(delete(PROFILE + "/avatar"), "student", "").header("If-Match", "\"99999999999999999999999\""))
                .andExpect(status().isUnprocessableContent());
        mvc.perform(write(delete(PROFILE + "/avatar"), "student", "")).andExpect(status().isUnprocessableContent());
        mvc.perform(write(post(PROFILE + "/avatar-uploads"), "student",
                "{\"requestId\":\"" + RECORD + "\",\"sizeBytes\":5,\"mediaType\":\"image/png\"}"))
                .andExpect(status().isCreated()).andExpect(jsonPath("$.uploadId").value(RECORD.toString()));
        mvc.perform(write(post(PROFILE + "/avatar-uploads/" + RECORD + "/confirm"), "student", ""))
                .andExpect(status().isOk()).andExpect(jsonPath("$.uploadReceiptId").value(RECORD.toString()));
    }

    @Test
    void mapsDatabaseAndBusinessErrorsAsNoStore() throws Exception {
        when(profiles.get(STUDENT)).thenThrow(new DataAccessResourceFailureException("synthetic db error"));
        mvc.perform(get(PROFILE).cookie(session("student"))).andExpect(status().isServiceUnavailable())
                .andExpect(jsonPath("$.code").value("DEPENDENCY_UNAVAILABLE"))
                .andExpect(header().string("Cache-Control", "no-store"));
        when(avatars.read(STUDENT)).thenThrow(new AccountLifecycleFailure(404, "AVATAR_NOT_FOUND", "No avatar."));
        mvc.perform(get(PROFILE + "/avatar").cookie(session("student"))).andExpect(status().isNotFound())
                .andExpect(jsonPath("$.details").doesNotExist());
    }

    private static AdminAccount account() {
        return new AdminAccount(STUDENT, EMAIL, "Student", Role.STUDENT, TeacherQualificationStatus.NONE,
                AccountStatus.ENABLED, "STUDENT", 1, NOW, NOW);
    }

    private static MockHttpServletRequestBuilder entry(MockHttpServletRequestBuilder request, String json) {
        return request.cookie(new Cookie(SessionAccess.ENTRY_COOKIE, "entry")).header("Origin", ORIGIN)
                .header("X-CSRF-Token", "csrf").contentType("application/json").content(json);
    }

    private static MockHttpServletRequestBuilder write(MockHttpServletRequestBuilder request, String token, String json) {
        return request.cookie(session(token)).header("Origin", ORIGIN).header("X-CSRF-Token", "csrf")
                .contentType("application/json").content(json);
    }

    private static Cookie session(String token) {
        return new Cookie(SessionAccess.SESSION_COOKIE, token);
    }
}
