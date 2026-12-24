package io.github.iy88.project2.account;

import io.github.iy88.project2.account.quota.AdminQuotaController;
import io.github.iy88.project2.model.AdminUsageReader;
import io.github.iy88.project2.account.quota.AdminQuotaDetail;
import io.github.iy88.project2.account.quota.AdminQuotaViews;
import io.github.iy88.project2.account.quota.QuotaAdministration;
import io.github.iy88.project2.account.kernel.AccountLifecycleFailure;
import io.github.iy88.project2.account.kernel.AccountLifecycleViews.AdminAccount;
import io.github.iy88.project2.account.kernel.AccountLifecycleViews.AdminApplication;
import io.github.iy88.project2.account.kernel.AccountLifecycleViews.AdminWindow;
import io.github.iy88.project2.account.kernel.AccountLifecycleViews.Applicant;
import io.github.iy88.project2.account.kernel.AccountLifecycleViews.ApplicationSource;
import io.github.iy88.project2.account.kernel.AccountLifecycleViews.ApplicationStatus;
import io.github.iy88.project2.account.kernel.AccountLifecycleViews.Decision;
import io.github.iy88.project2.account.kernel.AccountLifecycleViews.MyApplication;
import io.github.iy88.project2.account.kernel.AccountLifecycleViews.Profile;
import io.github.iy88.project2.account.kernel.AccountLifecycleViews.QuotaState;
import io.github.iy88.project2.account.kernel.AccountLifecycleViews.QuotaSummary;
import io.github.iy88.project2.account.kernel.AccountLifecycleViews.ResultPage;
import io.github.iy88.project2.account.kernel.AccountLifecycleViews.Summary;
import io.github.iy88.project2.account.kernel.AccountLifecycleViews.TeacherInvitation;
import io.github.iy88.project2.account.kernel.AccountLifecycleViews.TeacherInvitationStatus;
import io.github.iy88.project2.account.kernel.AccountSessionIdentity.AccountStatus;
import io.github.iy88.project2.account.kernel.AccountSessionIdentity.Role;
import io.github.iy88.project2.account.kernel.AccountSessionIdentity.TeacherQualificationStatus;
import io.github.iy88.project2.account.admin.AccountAdministration;
import io.github.iy88.project2.account.enrollment.AccountEnrollment;
import io.github.iy88.project2.account.enrollment.AccountEnrollment.InvitationStatus;
import io.github.iy88.project2.account.enrollment.AccountEnrollment.ResendCooldown;
import io.github.iy88.project2.account.profile.AvatarUploads;
import io.github.iy88.project2.account.profile.OwnAccountProfile;
import io.github.iy88.project2.account.teacher.TeacherApplications;
import io.github.iy88.project2.http.RateLimited;
import io.github.iy88.project2.http.PaginationLimits;
import io.github.iy88.project2.core.security.access.AccessLevel;
import io.github.iy88.project2.core.security.session.SessionAccess;

import io.github.iy88.project2.account.admin.AdminAccountLifecycleController;
import io.github.iy88.project2.account.enrollment.AccountEnrollmentController;
import io.github.iy88.project2.account.profile.OwnAccountProfileController;
import io.github.iy88.project2.account.profile.AvatarUploads;
import io.github.iy88.project2.account.support.AccountLifecycleErrorAdvice;
import io.github.iy88.project2.account.teacher.TeacherApplicationController;
import io.github.iy88.project2.http.ApiErrorAdvice;
import io.github.iy88.project2.http.ApiSecurity;
import io.github.iy88.project2.http.RequestCorrelation;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.mockito.Mockito.when;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.delete;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.patch;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.put;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.header;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import java.math.BigDecimal;
import java.time.Instant;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.UUID;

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
    private final AvatarUploads avatars = mock(AvatarUploads.class);
    private final AccountAdministration accounts = mock(AccountAdministration.class);
    private final TeacherApplications applications = mock(TeacherApplications.class);
    private final OwnAccountProfile profiles = mock(OwnAccountProfile.class);
    private final AdminUsageReader usageReader = mock(AdminUsageReader.class);
    private final AdminQuotaDetail quotas = mock(AdminQuotaDetail.class);
    private final QuotaAdministration policies = mock(QuotaAdministration.class);
    private MockMvc mvc;

    @BeforeEach
    void setup() {
        var beans = new StaticListableBeanFactory();
        beans.addBean("sessions", sessions);
        mvc = MockMvcBuilders.standaloneSetup(new AccountEnrollmentController(enrollment),
                new AdminQuotaController(quotas, policies, usageReader),
                new AdminAccountLifecycleController(accounts, enrollment, avatars, new PaginationLimits(100)),
                new TeacherApplicationController(applications, new PaginationLimits(100)),
                new OwnAccountProfileController(profiles, avatars)).addFilters(new RequestCorrelation())
                .addInterceptors(new ApiSecurity(beans.getBean(SessionAccess.class)))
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
    void rejectsReadOnlyOrUnexpectedPolicyFieldsBeforeAnyReset() throws Exception {
        var path = API + "/admin/llm-quota-policy";
        for (String extra : List.of("\"pricingVersion\":\"forged\"", "\"pricingVersion\":null",
                "\"globalResetEpoch\":7", "\"costUnit\":\"TOKEN\"")) {
            var fields = """
                    "sevenDayCostLimit":1,"fiveHourCostLimit":0.002,"expectedRevision":1,"reason":"change"
                    """;
            for (var payload : List.of("{" + extra + "," + fields + "}", "{" + fields + "," + extra + "}")) {
                mvc.perform(write(put(path), "admin", payload).header("Idempotency-Key", "invalid"))
                        .andExpect(status().isBadRequest()).andExpect(jsonPath("$.code").value("INVALID_REQUEST"));
            }
        }
        verifyNoInteractions(policies);
    }

    @Test
    void adminQuotaRequiresCurrentAdministratorAndCsrfForWrites() throws Exception {
        var path = API + "/admin/llm-quota-policy";
        var detail = ADMIN_ACCOUNTS + "/" + STUDENT + "/llm-quota";
        var update = """
                {"sevenDayCostLimit":1,"fiveHourCostLimit":0.002,
                 "expectedRevision":1,"reason":"change"}
                """;
        var policy = new AdminQuotaViews.Policy(2, BigDecimal.ONE, new BigDecimal("0.002"), "CREDIT", "p1", 2,
                NOW.toString(), new AdminQuotaViews.Editor(ADMIN, "Admin"), "ADMIN");
        when(policies.policy()).thenReturn(policy);
        when(policies.change(ADMIN, "change", new AdminQuotaViews.PolicyChange(BigDecimal.ONE,
                new BigDecimal("0.002"), 1L, "change")))
                .thenReturn(new AdminQuotaViews.ChangeResult(policy, 2, NOW.toString()));
        mvc.perform(get(path)).andExpect(status().isUnauthorized());
        mvc.perform(get(detail).cookie(session("student"))).andExpect(status().isForbidden());
        mvc.perform(get(path).cookie(session("admin"))).andExpect(status().isOk())
                .andExpect(header().string("Cache-Control", "no-store"))
                .andExpect(jsonPath("$.updatedBy.accountId").value(ADMIN.toString()));
        mvc.perform(put(path).cookie(session("admin")).contentType("application/json").content(update))
                .andExpect(status().isForbidden());
        mvc.perform(write(put(path), "admin", update).header("Idempotency-Key", "change"))
                .andExpect(status().isOk()).andExpect(jsonPath("$.policy.revision").value(2))
                .andExpect(jsonPath("$.policy.pricingVersion").value("p1"))
                .andExpect(jsonPath("$.globalResetEpoch").value(2));
        var reset = """
                {"scope":"ALL","expectedPolicyRevision":2,"confirmation":"RESET_ALL_USERS","reason":"again"}
                """;
        mvc.perform(write(post(API + "/admin/llm-quota-resets"), "admin", reset).header("Idempotency-Key", "reset"))
                .andExpect(status().isOk());
        verify(policies).reset(ADMIN, "reset", new AdminQuotaViews.Reset("ALL", null, 2L, null, "again",
                "RESET_ALL_USERS"));
        mvc.perform(get(ADMIN_ACCOUNTS).cookie(session("admin")).param("quotaState", "UNKNOWN"))
                .andExpect(status().isUnprocessableContent());
    }

    @Test
    void administratorDetailReadsExemptUsageForTheTargetOnly() throws Exception {
        var raw = new AdminQuotaViews.RawUsage(null, null, null, null, null, null, null, 0, 0);
        when(quotas.get(RECORD)).thenReturn(new AdminQuotaViews.Detail(RECORD, "ADMIN_EXEMPT", 1, 1, 1, 0,
                null, null, raw, List.of(), List.of(), BigDecimal.ZERO, null, List.of()));
        when(usageReader.read(RECORD)).thenReturn(new AdminUsageReader.Usage(NOW,
                new AdminUsageReader.Window(BigDecimal.ONE, 1, 0),
                new AdminUsageReader.Window(BigDecimal.TEN, 4, 1)));
        var url = ADMIN_ACCOUNTS + "/" + RECORD + "/llm-quota";
        mvc.perform(get(url).cookie(session("student"))).andExpect(status().isForbidden());
        verifyNoInteractions(usageReader);
        mvc.perform(get(url).cookie(session("admin")))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.accountId").value(RECORD.toString()))
                .andExpect(jsonPath("$.exemptUsage.fiveHour.knownCost").value(1))
                .andExpect(jsonPath("$.exemptUsage.sevenDay.knownCost").value(10))
                .andExpect(jsonPath("$.exemptUsage.sevenDay.missingCostCount").value(1));
        verify(usageReader).read(RECORD);
    }

    @Test
    void newAndResetAccountsExposeNumericZeroCountsWithoutInventingTokenMeasurements() throws Exception {
        var window = new AdminWindow(BigDecimal.TEN, BigDecimal.ZERO, BigDecimal.ZERO, BigDecimal.TEN,
                null, null, "UNSTARTED");
        var usage = new AdminQuotaViews.RawUsage(null, null, null, null, null, null, null, 0, 0);
        var reset = new AdminQuotaViews.RecentReset(RECORD, "SELECTED", ADMIN, "reset", NOW);
        for (int epoch : List.of(1, 2)) {
            when(quotas.get(STUDENT)).thenReturn(new AdminQuotaViews.Detail(STUDENT, "STUDENT_OR_TEACHER", 1, 1,
                    epoch, epoch - 1, window, window, usage, List.of(), List.of(), BigDecimal.ZERO, null,
                    epoch == 1 ? List.of() : List.of(reset)));
            mvc.perform(get(ADMIN_ACCOUNTS + "/" + STUDENT + "/llm-quota").cookie(session("admin")))
                    .andExpect(status().isOk())
                    .andExpect(jsonPath("$.exemptUsage").doesNotExist())
                    .andExpect(jsonPath("$.accountResetEpoch").value(epoch))
                    .andExpect(jsonPath("$.rawUsage.attempts").value(0))
                    .andExpect(jsonPath("$.rawUsage.unknownUsageAttempts").value(0))
                    .andExpect(jsonPath("$.rawUsage.inputTokens").value(org.hamcrest.Matchers.nullValue()))
                    .andExpect(jsonPath("$.rawUsage.totalTokens").value(org.hamcrest.Matchers.nullValue()));
        }
    }

    @Test
    void adminQuotaResetAcceptsD7SelectedBaselineAndReturnsReceipt() throws Exception {
        var input = new AdminQuotaViews.Reset("SELECTED",
                List.of(new AdminQuotaViews.SelectedAccount(STUDENT, 2L),
                        new AdminQuotaViews.SelectedAccount(RECORD, 5L)), 3L, 8L, "调整额度");
        var receipt = new AdminQuotaViews.ResetResult(RECORD, "SELECTED", 2, 8,
                Map.of(STUDENT, 3L, RECORD, 6L), NOW.toString());
        when(policies.reset(ADMIN, "selected-key", input)).thenReturn(receipt);
        var body = """
                {"scope":"SELECTED","selectedAccounts":[
                  {"accountId":"%s","expectedAccountResetEpoch":2},
                  {"accountId":"%s","expectedAccountResetEpoch":5}],
                 "expectedPolicyRevision":3,"expectedGlobalResetEpoch":8,"reason":"调整额度"}
                """.formatted(STUDENT, RECORD);
        mvc.perform(write(post(API + "/admin/llm-quota-resets"), "admin", body)
                        .header("Idempotency-Key", "selected-key"))
                .andExpect(status().isOk())
                .andExpect(header().string("Cache-Control", "no-store"))
                .andExpect(jsonPath("$.resetId").value(RECORD.toString()))
                .andExpect(jsonPath("$.scope").value("SELECTED"))
                .andExpect(jsonPath("$.affectedAccounts").value(2))
                .andExpect(jsonPath("$.globalResetEpoch").value(8))
                .andExpect(jsonPath("$.accountResetEpochs['" + STUDENT + "']").value(3))
                .andExpect(jsonPath("$.accountResetEpochs['" + RECORD + "']").value(6))
                .andExpect(jsonPath("$.effectiveAt").value(NOW.toString()));
        verify(policies).reset(ADMIN, "selected-key", input);
    }

    @Test
    void adminQuotaAllResetAndBootstrapPolicyExposePublishedNullableFields() throws Exception {
        var bootstrap = new AdminQuotaViews.Policy(1, BigDecimal.TEN, new BigDecimal("0.002"), "CREDIT", "p1",
                1, NOW.toString(), null, "BOOTSTRAP_ENV");
        when(policies.policy()).thenReturn(bootstrap);
        mvc.perform(get(API + "/admin/llm-quota-policy").cookie(session("admin")))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.revision").value(1))
                .andExpect(jsonPath("$.updatedBy").value(org.hamcrest.Matchers.nullValue()))
                .andExpect(jsonPath("$.source").value("BOOTSTRAP_ENV"));

        var all = new AdminQuotaViews.Reset("ALL", null, 1L, null, "全员", "RESET_ALL_USERS");
        var receipt = new AdminQuotaViews.ResetResult(RECORD, "ALL", null, 2, null, NOW.toString());
        when(policies.reset(ADMIN, "all-key", all)).thenReturn(receipt);
        mvc.perform(write(post(API + "/admin/llm-quota-resets"), "admin", """
                        {"scope":"ALL","expectedPolicyRevision":1,"reason":"全员","confirmation":"RESET_ALL_USERS"}
                        """).header("Idempotency-Key", "all-key"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.affectedAccounts").value(org.hamcrest.Matchers.nullValue()))
                .andExpect(jsonPath("$.scope").value("ALL"))
                .andExpect(jsonPath("$.globalResetEpoch").value(2))
                .andExpect(jsonPath("$.effectiveAt").value(NOW.toString()));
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
    void invitationStatusAndResendRequireEntryCsrfAndExposePublishedShapes() throws Exception {
        when(enrollment.invitationStatus("unknown")).thenReturn(new InvitationStatus("INVALID", null));
        when(enrollment.invitationStatus("active"))
                .thenReturn(new InvitationStatus("ACTIVE", Role.TEACHER));
        when(enrollment.resendInvitation(eq("expired"), eq("Recipient@Example.test"), any()))
                .thenReturn(new ResendCooldown(60));
        String statusEndpoint = API + "/account/invitations/status";
        mvc.perform(post(statusEndpoint).contentType("application/json").content("{\"token\":\"unknown\"}"))
                .andExpect(status().isForbidden());
        mvc.perform(entry(post(statusEndpoint), "{\"token\":\"unknown\"}"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.status").value("INVALID"))
                .andExpect(jsonPath("$.inviteRole").isEmpty())
                .andExpect(header().string("Cache-Control", "no-store"));
        mvc.perform(entry(post(statusEndpoint), "{\"token\":\"active\"}"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.status").value("ACTIVE"))
                .andExpect(jsonPath("$.inviteRole").value("TEACHER"));

        String resendEndpoint = API + "/account/invitations/resend";
        mvc.perform(post(resendEndpoint).contentType("application/json")
                        .content("{\"token\":\"expired\",\"email\":\"Recipient@Example.test\"}"))
                .andExpect(status().isForbidden());
        mvc.perform(entry(post(resendEndpoint),
                        "{\"token\":\"expired\",\"email\":\"Recipient@Example.test\"}"))
                .andExpect(status().isAccepted())
                .andExpect(jsonPath("$.resendAfterSeconds").value(60))
                .andExpect(header().string("Cache-Control", "no-store"));
        verify(enrollment).resendInvitation(eq("expired"), eq("Recipient@Example.test"), any());
    }

    @Test
    void invitationResendKeepsTheRateLimitContract() throws Exception {
        when(enrollment.resendInvitation(eq("expired"), eq(EMAIL), any()))
                .thenThrow(new RateLimited(45, "EMAIL_VERIFICATION_RATE_LIMITED"));
        mvc.perform(entry(post(API + "/account/invitations/resend"),
                        "{\"token\":\"expired\",\"email\":\"" + EMAIL + "\"}"))
                .andExpect(status().isTooManyRequests())
                .andExpect(header().string("Retry-After", "45"))
                .andExpect(jsonPath("$.code").value("EMAIL_VERIFICATION_RATE_LIMITED"));
    }

    @Test
    void accountListAndDetailReturnConsumptionTimeWhileSortingByActivity() throws Exception {
        var window = new AdminWindow(BigDecimal.TEN, BigDecimal.ONE, BigDecimal.ZERO, BigDecimal.valueOf(9),
                NOW, NOW.plusSeconds(18_000), "ACTIVE");
        var summary = new QuotaSummary("STUDENT_OR_TEACHER", QuotaState.ACTIVE, window, window, NOW,
                3L, 2L, 1L);
        var view = new AdminAccount(STUDENT, EMAIL, "Student", Role.STUDENT, TeacherQualificationStatus.NONE,
                AccountStatus.ENABLED, "STUDENT", false, 1, NOW, NOW, summary, 3L, 2L, 1L);
        when(accounts.search(any(), any(), any(), any(), any())).thenReturn(new ResultPage<>(List.of(view), 1, 20, 1));
        when(accounts.get(STUDENT)).thenReturn(view);
        mvc.perform(get(ADMIN_ACCOUNTS).cookie(session("admin")).param("sort", "lastActivityAt,desc"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.items[0].quotaSummary.lastConsumedAt").value(NOW.toString()))
                .andExpect(jsonPath("$.items[0].quotaSummary.policyRevision").value(3))
                .andExpect(jsonPath("$.items[0].quotaSummary.globalResetEpoch").value(2))
                .andExpect(jsonPath("$.items[0].quotaSummary.accountResetEpoch").value(1))
                .andExpect(jsonPath("$.items[0].quotaSummary.lastActivityAt").doesNotExist());
        mvc.perform(get(ADMIN_ACCOUNTS + "/" + STUDENT).cookie(session("admin")))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.quotaSummary.lastConsumedAt").value(NOW.toString()))
                .andExpect(jsonPath("$.quotaSummary.policyRevision").value(3));
    }

    @Test
    void limitsAccountAdminRoutesToAdministratorsAndMapsResponses() throws Exception {
        var view = account();
        when(accounts.search(any(), any(), any(), any(), any())).thenReturn(new ResultPage<>(List.of(view), 1, 20, 1));
        when(accounts.get(STUDENT)).thenReturn(view);
        when(accounts.setStatus(eq(ADMIN), eq(STUDENT), any(), eq(1L), any())).thenReturn(view);
        var pending = new TeacherInvitation(RECORD, EMAIL, TeacherInvitationStatus.PENDING, true, NOW,
                NOW.plusSeconds(3600), null, null);
        when(accounts.teacherInvitations(any(), any())).thenReturn(new ResultPage<>(List.of(pending), 1, 20, 1));
        var cancelled = new TeacherInvitation(RECORD, EMAIL, TeacherInvitationStatus.CANCELLED, false, NOW,
                NOW.plusSeconds(3600), null, null);
        when(accounts.cancelTeacherInvitation(ADMIN, RECORD)).thenReturn(cancelled);
        when(enrollment.inviteTeacher(ADMIN, EMAIL)).thenReturn(pending);
        when(avatars.readForAdministration(STUDENT))
                .thenReturn(new AvatarUploads.ReadUrl("https://storage.example.test/avatar", NOW));
        mvc.perform(get(ADMIN_ACCOUNTS).cookie(session("student"))).andExpect(status().isForbidden());
        mvc.perform(get(ADMIN_ACCOUNTS).cookie(session("admin")).param("role", "STUDENT")
                .param("accountStatus", "ENABLED").param("teacherQualificationStatus", "NONE")
                .param("sort", "displayName,asc")).andExpect(status().isOk())
                .andExpect(jsonPath("$.items[0].email").value(EMAIL))
                .andExpect(jsonPath("$.items[0].hasAvatar").value(false));
        mvc.perform(get(ADMIN_ACCOUNTS).cookie(session("admin")).param("size", "101"))
                .andExpect(status().isBadRequest()).andExpect(jsonPath("$.code").value("INVALID_REQUEST"));
        mvc.perform(get(ADMIN_ACCOUNTS).cookie(session("admin")).param("sort", "unsafe,asc"))
                .andExpect(status().isUnprocessableContent());
        mvc.perform(get(ADMIN_ACCOUNTS + "/" + STUDENT).cookie(session("admin"))).andExpect(status().isOk())
                .andExpect(jsonPath("$.credentialVersion").doesNotExist());
        mvc.perform(get(ADMIN_ACCOUNTS + "/teachers").cookie(session("admin"))
                        .param("invitationStatus", "PENDING").param("sort", "createdAt,desc"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.items[0].email").value(EMAIL))
                .andExpect(jsonPath("$.items[0].invitationStatus").value("PENDING"))
                .andExpect(jsonPath("$.items[0].cancellable").value(true));
        verify(accounts).teacherInvitations(eq(TeacherInvitationStatus.PENDING), any());
        mvc.perform(get(ADMIN_ACCOUNTS + "/" + STUDENT + "/avatar").cookie(session("admin")))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.url").value("https://storage.example.test/avatar"));
        mvc.perform(write(post(ADMIN_ACCOUNTS + "/teachers"), "admin", "{\"email\":\"" + EMAIL + "\"}"))
                .andExpect(status().isAccepted()).andExpect(jsonPath("$.invitationId").value(RECORD.toString()));
        mvc.perform(write(post(ADMIN_ACCOUNTS + "/teachers/" + RECORD + "/cancel"), "admin", "{}"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.invitationStatus").value("CANCELLED"))
                .andExpect(jsonPath("$.cancellable").value(false));
        mvc.perform(write(post(ADMIN_ACCOUNTS + "/" + STUDENT + "/disable"), "admin", "{\"expectedRevision\":1}"))
                .andExpect(status().isOk());
        mvc.perform(write(post(ADMIN_ACCOUNTS + "/" + STUDENT + "/enable"), "admin", "{\"expectedRevision\":1}"))
                .andExpect(status().isOk());
    }

    @Test
    void returnsOwnQualificationAndAdminDecisionWithoutChangingAuthority() throws Exception {
        var mine = new MyApplication(RECORD, ApplicationStatus.PENDING, "Teaching plan", null, NOW, null, 1);
        var view = new AdminApplication(RECORD, new Applicant(STUDENT, "Student", EMAIL, true),
                ApplicationSource.SELF_APPLIED,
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
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.items[0].applicant.email").value(EMAIL))
                .andExpect(jsonPath("$.items[0].applicant.hasAvatar").value(true));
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
        var window = new AdminWindow(BigDecimal.TEN, BigDecimal.ZERO, BigDecimal.ZERO, BigDecimal.TEN,
                null, null, "UNSTARTED");
        var summary = new QuotaSummary("STUDENT_OR_TEACHER", QuotaState.UNSTARTED, window, window, null,
                1L, 1L, 1L);
        return new AdminAccount(STUDENT, EMAIL, "Student", Role.STUDENT, TeacherQualificationStatus.NONE,
                AccountStatus.ENABLED, "STUDENT", false, 1, NOW, NOW, summary, 1L, 1L, 1L);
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
