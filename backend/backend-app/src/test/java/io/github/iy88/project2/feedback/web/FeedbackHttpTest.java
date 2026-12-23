package io.github.iy88.project2.feedback.web;

import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import io.github.iy88.project2.core.security.access.AccessLevel;
import io.github.iy88.project2.core.security.session.SessionAccess;
import io.github.iy88.project2.feedback.FeedbackFailure;
import io.github.iy88.project2.feedback.FeedbackHandling;
import io.github.iy88.project2.feedback.FeedbackQueries;
import io.github.iy88.project2.feedback.FeedbackSubmissions;
import io.github.iy88.project2.feedback.FeedbackViews;
import io.github.iy88.project2.http.ApiErrorAdvice;
import io.github.iy88.project2.http.ApiSecurity;
import io.github.iy88.project2.http.PaginationLimits;
import io.github.iy88.project2.http.RequestCorrelation;

import jakarta.servlet.http.Cookie;
import java.time.Instant;
import java.util.List;
import java.util.Optional;
import java.util.UUID;

import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.support.StaticListableBeanFactory;
import org.springframework.http.MediaType;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.setup.MockMvcBuilders;

/** HTTP behaviour of the feedback endpoints: routing, access rules, and error envelopes. */
class FeedbackHttpTest {
    private static final String ORIGIN = "https://admin.example.test";
    private static final String WRITE_ORIGIN = ORIGIN + ":443";
    private static final UUID FEEDBACK = UUID.randomUUID();
    private static final FeedbackViews.FeedbackAssignee HANDLER =
            new FeedbackViews.FeedbackAssignee(UUID.randomUUID(), "示例教师", "teacher");

    private final SessionAccess sessions = mock(SessionAccess.class);
    private final FeedbackSubmissions submissions = mock(FeedbackSubmissions.class);
    private final FeedbackHandling handling = mock(FeedbackHandling.class);
    private final FeedbackQueries queries = mock(FeedbackQueries.class);
    private MockMvc mvc;

    @BeforeEach
    void setUp() {
        var beans = new StaticListableBeanFactory();
        beans.addBean("sessions", sessions);
        mvc = MockMvcBuilders.standaloneSetup(new FeedbackController(submissions, handling, queries,
                        new PaginationLimits(100)))
                .setControllerAdvice(new FeedbackErrorAdvice(), new ApiErrorAdvice())
                .addInterceptors(new ApiSecurity(beans.getBean(SessionAccess.class)))
                .addFilters(new RequestCorrelation()).build();
        when(sessions.resolve("student")).thenReturn(Optional.of(identity(AccessLevel.STUDENT)));
        when(sessions.resolve("admin")).thenReturn(Optional.of(identity(AccessLevel.ADMIN)));
        when(sessions.matchesSessionCsrf("student", "csrf")).thenReturn(true);
        when(sessions.matchesSessionCsrf("admin", "csrf")).thenReturn(true);
    }

    @Test
    void onlyAdministratorsCanQueryAssignmentCandidates() throws Exception {
        String url = "/api/v1/feedbacks/" + FEEDBACK + "/assignment-candidates";
        when(handling.assignmentCandidates(any(), eq(AccessLevel.STUDENT), eq(FEEDBACK)))
                .thenThrow(FeedbackFailure.forbidden());
        when(handling.assignmentCandidates(any(), eq(AccessLevel.ADMIN), eq(FEEDBACK))).thenReturn(List.of(
                new FeedbackViews.AssignmentCandidate(HANDLER.id(), HANDLER.name(), "teacher@example.test")));
        mvc.perform(get(url)).andExpect(status().isUnauthorized());
        mvc.perform(get(url).cookie(session("student"))).andExpect(status().isForbidden());
        mvc.perform(get(url).cookie(session("admin"))).andExpect(status().isOk())
                .andExpect(jsonPath("$[0].accountId").value(HANDLER.id().toString()))
                .andExpect(jsonPath("$[0].email").value("teacher@example.test"));
    }

    @Test
    void anonymousSubmissionIsRejected() throws Exception {
        mvc.perform(post("/api/v1/feedbacks").contentType(MediaType.APPLICATION_JSON)
                        .content(submitBody())).andExpect(status().isUnauthorized());
    }

    @Test
    void submissionReturnsCreated() throws Exception {
        when(submissions.submit(any(), any(), eq("key-1"), any())).thenReturn(
                new FeedbackViews.FeedbackSubmitResult(FEEDBACK, "pending", 1, HANDLER, null, false));

        mvc.perform(post(WRITE_ORIGIN + "/api/v1/feedbacks").cookie(session("student"))
                        .header("Origin", ORIGIN).header("X-CSRF-Token", "csrf")
                        .header("Idempotency-Key", "key-1")
                        .contentType(MediaType.APPLICATION_JSON).content(submitBody()))
                .andExpect(status().isCreated())
                .andExpect(jsonPath("$.feedbackId").value(FEEDBACK.toString()));
    }

    @Test
    void teacherCanReadBothListsAndHandleOwnAssignedFeedback() throws Exception {
        var level = AccessLevel.TEACHER;
        UUID id = HANDLER.id();
        when(sessions.resolve("teacher")).thenReturn(Optional.of(new SessionAccess.Identity(id, level)));
        when(sessions.matchesSessionCsrf("teacher", "csrf")).thenReturn(true);
        when(queries.mine(id, null, 1, 20)).thenReturn(new FeedbackViews.FeedbackUserPage(List.of(), 1, 1, 20));
        when(queries.inbox(id, level, null, 1, 20))
                .thenReturn(new FeedbackViews.FeedbackInboxPage(List.of(), 1, 1, 20));
        when(queries.detail(id, level, FEEDBACK)).thenReturn(studentDetail());
        when(handling.accept(id, level, FEEDBACK, 1L))
                .thenReturn(new FeedbackViews.FeedbackAccepted("in_progress", HANDLER, 2, Instant.now()));
        when(handling.conclude(eq(id), eq(level), eq(FEEDBACK), any()))
                .thenReturn(new FeedbackViews.FeedbackConcluded("replied", conclusion(), HANDLER));
        String url = "/api/v1/feedbacks/" + FEEDBACK;
        for (String path : List.of("/api/v1/feedbacks", "/api/v1/feedback-inbox")) {
            mvc.perform(get(path).cookie(session("teacher"))).andExpect(status().isOk())
                    .andExpect(jsonPath("$.total").value(1));
            mvc.perform(get(url).cookie(session("teacher"))).andExpect(status().isOk())
                    .andExpect(jsonPath("$.assignee.id").value(id.toString()))
                    .andExpect(jsonPath("$.evidence").doesNotExist());
        }
        mvc.perform(post(WRITE_ORIGIN + url + "/acceptance").param("expectedRevision", "1")
                        .cookie(session("teacher")).header("Origin", ORIGIN).header("X-CSRF-Token", "csrf"))
                .andExpect(status().isOk()).andExpect(jsonPath("$.stage").value("in_progress"));
        mvc.perform(post(WRITE_ORIGIN + url + "/conclusions")
                        .cookie(session("teacher")).header("Origin", ORIGIN).header("X-CSRF-Token", "csrf")
                        .contentType(MediaType.APPLICATION_JSON).content(conclusionBody()))
                .andExpect(status().isOk()).andExpect(jsonPath("$.stage").value("replied"));
    }

    @Test
    void ownListRejectsUnknownStage() throws Exception {
        when(queries.mine(any(), any(), eq(1), eq(20))).thenReturn(
                new FeedbackViews.FeedbackUserPage(List.of(), 0, 1, 20));

        mvc.perform(get("/api/v1/feedbacks").cookie(session("student")))
                .andExpect(status().isOk()).andExpect(jsonPath("$.total").value(0));
        mvc.perform(get("/api/v1/feedbacks").cookie(session("student")).param("stage", "unknown"))
                .andExpect(status().isUnprocessableEntity());
    }

    @Test
    void inboxReadsAndRejectsInvalidStage() throws Exception {
        var row = new FeedbackViews.FeedbackInboxItem(FEEDBACK, "section_content", "pending", "第一节",
                true, "ADMIN_QUEUE", null, 2L, Instant.now(), Instant.now());
        when(queries.inbox(any(), any(), any(), eq(1), eq(20))).thenReturn(
                new FeedbackViews.FeedbackInboxPage(List.of(row), 1, 1, 20));

        mvc.perform(get("/api/v1/feedback-inbox").cookie(session("admin")))
                .andExpect(status().isOk()).andExpect(jsonPath("$.total").value(1))
                .andExpect(jsonPath("$.items[0].hasAssignee").value(true))
                .andExpect(jsonPath("$.items[0].transferReason").value("ADMIN_QUEUE"))
                .andExpect(jsonPath("$.items[0].assignee").doesNotExist());
        mvc.perform(get("/api/v1/feedback-inbox").cookie(session("admin")).param("stage", "replied"))
                .andExpect(status().isBadRequest());
    }

    @Test
    void handlingEndpointsReturnProjections() throws Exception {
        when(queries.detail(any(), any(), eq(FEEDBACK))).thenReturn(studentDetail());
        when(handling.accept(any(), any(), eq(FEEDBACK), any())).thenReturn(
                new FeedbackViews.FeedbackAccepted("in_progress", HANDLER, 2, Instant.now()));
        when(handling.assign(any(), any(), eq(FEEDBACK), any())).thenReturn(
                new FeedbackViews.FeedbackAssignmentResult("in_progress", HANDLER, 3, null, null));
        when(handling.conclude(any(), any(), eq(FEEDBACK), any())).thenReturn(
                new FeedbackViews.FeedbackConcluded("replied", conclusion(), HANDLER));
        when(handling.dispute(any(), any(), eq(FEEDBACK), any())).thenReturn(
                new FeedbackViews.FeedbackDisputed("in_progress", null, 1));

        mvc.perform(get("/api/v1/feedbacks/" + FEEDBACK).cookie(session("student")))
                .andExpect(status().isOk()).andExpect(jsonPath("$.stage").value("pending"))
                .andExpect(jsonPath("$.targetLabel").value("物理"))
                .andExpect(jsonPath("$.coursePath").isArray())
                .andExpect(jsonPath("$.qaContext").isEmpty());
        mvc.perform(post(WRITE_ORIGIN + "/api/v1/feedbacks/" + FEEDBACK + "/acceptance")
                        .cookie(session("admin")).header("Origin", ORIGIN).header("X-CSRF-Token", "csrf"))
                .andExpect(status().isOk()).andExpect(jsonPath("$.stage").value("in_progress"));
        mvc.perform(post(WRITE_ORIGIN + "/api/v1/feedbacks/" + FEEDBACK + "/assignment")
                        .cookie(session("admin")).header("Origin", ORIGIN).header("X-CSRF-Token", "csrf")
                        .contentType(MediaType.APPLICATION_JSON).content(assignmentBody()))
                .andExpect(status().isOk()).andExpect(jsonPath("$.revision").value(3));
        mvc.perform(post(WRITE_ORIGIN + "/api/v1/feedbacks/" + FEEDBACK + "/conclusions")
                        .cookie(session("admin")).header("Origin", ORIGIN).header("X-CSRF-Token", "csrf")
                        .contentType(MediaType.APPLICATION_JSON).content(conclusionBody()))
                .andExpect(status().isOk()).andExpect(jsonPath("$.stage").value("replied"));
        mvc.perform(post(WRITE_ORIGIN + "/api/v1/feedbacks/" + FEEDBACK + "/disputes")
                        .cookie(session("student")).header("Origin", ORIGIN).header("X-CSRF-Token", "csrf")
                        .contentType(MediaType.APPLICATION_JSON).content(disputeBody()))
                .andExpect(status().isOk()).andExpect(jsonPath("$.disputeCount").value(1));
    }

    @Test
    void feedbackFailureIsMappedToTheSharedErrorEnvelope() throws Exception {
        when(queries.detail(any(), any(), any())).thenThrow(FeedbackFailure.targetNotFound());

        mvc.perform(get("/api/v1/feedbacks/" + FEEDBACK).cookie(session("student")))
                .andExpect(status().isNotFound()).andExpect(jsonPath("$.code").value("FEEDBACK_TARGET_NOT_FOUND"));
    }

    private static String submitBody() {
        return "{\"targetType\":\"course\",\"targetId\":\"" + UUID.randomUUID()
                + "\",\"type\":\"course_metadata\",\"description\":\"说明\",\"contentId\":\""
                + UUID.randomUUID() + "\"}";
    }

    private static String assignmentBody() {
        return "{\"action\":\"take_over\",\"reason\":\"接管处理\",\"expectedRevision\":2}";
    }

    private static String conclusionBody() {
        return "{\"result\":\"已修正\",\"basis\":\"新草稿\",\"needRevision\":true,\"expectedRevision\":3}";
    }

    private static String disputeBody() {
        return "{\"reason\":\"仍未修正\"}";
    }

    private static FeedbackViews.StudentFeedbackDetail studentDetail() {
        return new FeedbackViews.StudentFeedbackDetail(FEEDBACK, "course_metadata", "pending", 1, "course",
                HANDLER, null, null, new FeedbackViews.FeedbackEvidenceSummary(1, null), UUID.randomUUID(),
                "说明", List.of(), false, List.of(), "物理", List.of(), List.of(), null, null);
    }

    private static FeedbackViews.FeedbackConclusion conclusion() {
        return new FeedbackViews.FeedbackConclusion("已修正", "新草稿", true, Instant.now());
    }

    private static SessionAccess.Identity identity(AccessLevel level) {
        return new SessionAccess.Identity(UUID.randomUUID(), level);
    }

    private static Cookie session(String token) {
        return new Cookie(SessionAccess.SESSION_COOKIE, token);
    }
}
