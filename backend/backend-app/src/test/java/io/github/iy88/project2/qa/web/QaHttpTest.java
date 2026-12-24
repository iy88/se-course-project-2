package io.github.iy88.project2.qa.web;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.doThrow;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.delete;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.put;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.header;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import io.github.iy88.project2.runtime.ledger.RecoveryJournal;
import io.github.iy88.project2.core.security.access.AccessLevel;
import io.github.iy88.project2.core.security.session.SessionAccess;
import io.github.iy88.project2.http.ApiErrorAdvice;
import io.github.iy88.project2.http.ApiSecurity;
import io.github.iy88.project2.http.PaginationLimits;
import io.github.iy88.project2.http.RequestCorrelation;
import io.github.iy88.project2.qa.QaArchivedFailure;
import io.github.iy88.project2.qa.QaFailure;
import io.github.iy88.project2.qa.QaGenerationOptions;
import io.github.iy88.project2.qa.QaSessionService;
import io.github.iy88.project2.qa.QaSessionService.CreateSessionCommand;
import io.github.iy88.project2.qa.QaSessionService.GenerationBase;
import io.github.iy88.project2.qa.QaSessionService.GenerationCommand;
import io.github.iy88.project2.qa.QaSessionService.SessionDeletion;
import io.github.iy88.project2.qa.QaViews;
import io.github.iy88.project2.qa.attachment.QaAttachmentFailure;
import io.github.iy88.project2.qa.attachment.QaAttachmentPorts;
import io.github.iy88.project2.qa.attachment.QaAttachmentService;

import jakarta.servlet.http.Cookie;
import java.time.Instant;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.UUID;

import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.mockito.ArgumentCaptor;
import org.springframework.beans.factory.support.StaticListableBeanFactory;
import org.springframework.http.MediaType;
import org.springframework.mock.env.MockEnvironment;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.setup.MockMvcBuilders;

/** HTTP behaviour for the QA session endpoints: routing, access, headers and error envelopes. */
class QaHttpTest {
    private static final String ORIGIN = "https://user.example.test";
    private static final String WRITE_ORIGIN = ORIGIN + ":443";
    private static final UUID SESSION = UUID.fromString("10000000-0000-4000-8000-000000000001");
    private static final UUID QUESTION = UUID.fromString("20000000-0000-4000-8000-000000000001");
    private static final UUID ANSWER = UUID.fromString("30000000-0000-4000-8000-000000000001");
    private static final UUID REQUEST = UUID.fromString("40000000-0000-4000-8000-000000000001");

    private final SessionAccess sessions = mock(SessionAccess.class);
    private final QaSessionService service = mock(QaSessionService.class);
    private MockMvc mvc;

    private final RecoveryJournal journal = mock(RecoveryJournal.class);

    @BeforeEach
    void setUp() {
        var beans = new StaticListableBeanFactory();
        beans.addBean("sessions", sessions);
        var attachments = mock(QaAttachmentPorts.class);
        var uploads = mock(QaAttachmentService.class);
        when(attachments.maxCount()).thenReturn(3);
        when(uploads.maxBytes()).thenReturn(8192L);
        var capabilities = new QaCapabilitiesController(QaGenerationOptions.Policy.dashScopeVerified(),
                attachments, uploads, new MockEnvironment());
        mvc = MockMvcBuilders.standaloneSetup(new QaController(service, new PaginationLimits(100), journal), capabilities)
                .setControllerAdvice(new QaErrorAdvice(), new ApiErrorAdvice())
                .addInterceptors(new ApiSecurity(beans.getBean(SessionAccess.class)))
                .addFilters(new RequestCorrelation()).build();
        when(sessions.resolve("student")).thenReturn(Optional.of(
                new SessionAccess.Identity(UUID.randomUUID(), AccessLevel.STUDENT)));
        when(sessions.resolve("pending")).thenReturn(Optional.of(
                new SessionAccess.Identity(UUID.randomUUID(), AccessLevel.PENDING_TEACHER)));
        when(sessions.matchesSessionCsrf("student", "csrf")).thenReturn(true);
        when(sessions.matchesSessionCsrf("pending", "csrf")).thenReturn(true);
    }

    @Test
    void capabilitiesRequireLoginAndReflectTheActivePolicyAndLimits() throws Exception {
        String path = "/api/v1/qa/capabilities";
        mvc.perform(get(path)).andExpect(status().isUnauthorized());
        mvc.perform(get(path).cookie(session("student"))).andExpect(status().isOk())
                .andExpect(jsonPath("$.generationOptionsCapabilities.queryRewriteEnabledSupported").value(true))
                .andExpect(jsonPath("$.generationOptionsCapabilities.queryRewriteEnabledDefault").value(false))
                .andExpect(jsonPath("$.generationOptionsCapabilities.supportedThinkingLevels.length()").value(4))
                .andExpect(jsonPath("$.generationOptionsCapabilities.defaultThinkingLevel").value("MEDIUM"))
                .andExpect(jsonPath("$.attachmentLimits.maxCount").value(3))
                .andExpect(jsonPath("$.attachmentLimits.maxBytes").value(8192));
    }

    @Test
    void capabilitiesExposeOnlyVersionedComposerFieldsToStudentsAndAdmins() throws Exception {
        when(sessions.resolve("admin")).thenReturn(Optional.of(
                new SessionAccess.Identity(UUID.randomUUID(), AccessLevel.ADMIN)));
        String path = "/api/v1/qa/capabilities";
        mvc.perform(get(path)).andExpect(status().isUnauthorized())
                .andExpect(jsonPath("$.configVersion").doesNotExist())
                .andExpect(jsonPath("$.attachmentLimits").doesNotExist());
        String student = mvc.perform(get(path).cookie(session("student"))).andExpect(status().isOk())
                .andExpect(jsonPath("$.configVersion").value(org.hamcrest.Matchers.matchesPattern("[0-9a-f]{64}")))
                .andExpect(jsonPath("$.length()").value(3))
                .andExpect(jsonPath("$.generationOptionsCapabilities.length()").value(5))
                .andExpect(jsonPath("$.attachmentLimits.length()").value(2))
                .andReturn().getResponse().getContentAsString();
        String admin = mvc.perform(get(path).cookie(session("admin"))).andExpect(status().isOk())
                .andReturn().getResponse().getContentAsString();
        assertThat(admin).isEqualTo(student);
    }

    @Test
    void composerVersionTracksLimitsAndReferenceRevisionButIgnoresCredentials() {
        var policy = QaGenerationOptions.Policy.dashScopeVerified();
        var attachments = mock(QaAttachmentPorts.class);
        var uploads = mock(QaAttachmentService.class);
        when(attachments.maxCount()).thenReturn(3);
        when(uploads.maxBytes()).thenReturn(8192L);
        var environment = new MockEnvironment().withProperty("SECRET_REFERENCE_VERSION", "r1");
        var first = new QaCapabilitiesController(policy, attachments, uploads, environment);
        String version = first.capabilities().configVersion();
        environment.setProperty("DATABASE_PASSWORD", "dummy");
        assertThat(new QaCapabilitiesController(policy, attachments, uploads, environment)
                .capabilities().configVersion()).isEqualTo(version);
        environment.setProperty("SECRET_REFERENCE_VERSION", "r2");
        assertThat(new QaCapabilitiesController(policy, attachments, uploads, environment)
                .capabilities().configVersion()).isNotEqualTo(version);
        environment.setProperty("SECRET_REFERENCE_VERSION", "r1");
        when(attachments.maxCount()).thenReturn(4);
        assertThat(new QaCapabilitiesController(policy, attachments, uploads, environment)
                .capabilities().configVersion()).isNotEqualTo(version);
        assertThat(first.capabilities().configVersion()).isEqualTo(version);
    }

    @Test
    void anonymousRequestsAreRejected() throws Exception {
        mvc.perform(get("/api/v1/qa/sessions")).andExpect(status().isUnauthorized())
                .andExpect(jsonPath("$.code").value("AUTHENTICATION_REQUIRED"));
        mvc.perform(post("/api/v1/qa/sessions").contentType(MediaType.APPLICATION_JSON)
                        .content("{\"origin\":\"DIRECT\"}"))
                .andExpect(status().isUnauthorized());
    }

    @Test
    void writesRequireOriginAndCsrf() throws Exception {
        mvc.perform(post(WRITE_ORIGIN + "/api/v1/qa/sessions").cookie(session("student"))
                        .contentType(MediaType.APPLICATION_JSON).content("{\"origin\":\"DIRECT\"}"))
                .andExpect(status().isForbidden())
                .andExpect(jsonPath("$.code").value("CSRF_INVALID"));
        mvc.perform(post(WRITE_ORIGIN + "/api/v1/qa/sessions").cookie(session("student"))
                        .header("Origin", ORIGIN).header("X-CSRF-Token", "wrong")
                        .contentType(MediaType.APPLICATION_JSON).content("{\"origin\":\"DIRECT\"}"))
                .andExpect(status().isForbidden());
    }

    @Test
    void createsAndReadsSessionsWithSharedPagination() throws Exception {
        when(service.createSession(any(), any())).thenReturn(snapshot());
        mvc.perform(post(WRITE_ORIGIN + "/api/v1/qa/sessions").cookie(session("student"))
                        .header("Origin", ORIGIN).header("X-CSRF-Token", "csrf")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"origin\":\"DIRECT\"}"))
                .andExpect(status().isCreated())
                .andExpect(jsonPath("$.sessionId").value(SESSION.toString()))
                .andExpect(jsonPath("$.origin.type").value("DIRECT"))
                .andExpect(jsonPath("$.messages").isArray());
        ArgumentCaptor<QaSessionService.CreateSessionCommand> captor =
                ArgumentCaptor.forClass(CreateSessionCommand.class);
        verify(service).createSession(any(), captor.capture());
        assertThat(captor.getValue().origin()).isEqualTo("DIRECT");

        when(service.getSession(any(), eq(SESSION), any())).thenReturn(snapshot());
        mvc.perform(get("/api/v1/qa/sessions/" + SESSION).param("answerVersionId",
                        ANSWER.toString()).cookie(session("pending")))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.historyRevision").value("2"));

        when(service.listSessions(any(), eq(1), eq(20))).thenReturn(
                new QaViews.SessionPage(List.of(), 1, 20, 0));
        mvc.perform(get("/api/v1/qa/sessions").cookie(session("student")))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.total").value(0));
        mvc.perform(get("/api/v1/qa/sessions").cookie(session("student")).param("page", "0"))
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.code").value("INVALID_REQUEST"));
        mvc.perform(get("/api/v1/qa/sessions").cookie(session("student")).param("size", "101"))
                .andExpect(status().isBadRequest());
    }

    @Test
    void acceptsGenerationAndSwitchesActiveAnswer() throws Exception {
        when(service.acceptGeneration(any(), any(), eq(SESSION), any())).thenReturn(
                new QaViews.GenerationAccepted(QUESTION, ANSWER, "1", REQUEST, "CURRENT",
                        "/api/v1/qa/sessions/" + SESSION + "/events", null, null));
        mvc.perform(post(WRITE_ORIGIN + "/api/v1/qa/sessions/" + SESSION + "/generations")
                        .cookie(session("student")).header("Origin", ORIGIN)
                        .header("X-CSRF-Token", "csrf").contentType(MediaType.APPLICATION_JSON)
                        .content("{\"requestId\":\"" + REQUEST
                                + "\",\"operation\":\"ASK\",\"text\":\"问题\",\"base\":{"
                                + "\"tailAnswerVersionId\":null,\"historyRevision\":\"0\"}}"))
                .andExpect(status().isAccepted())
                .andExpect(jsonPath("$.questionVersionId").value(QUESTION.toString()))
                .andExpect(jsonPath("$.sync").value("CURRENT"))
                .andExpect(jsonPath("$.streamUrl").value("/api/v1/qa/sessions/" + SESSION + "/events"));
        ArgumentCaptor<GenerationCommand> captor = ArgumentCaptor.forClass(GenerationCommand.class);
        verify(service).acceptGeneration(any(), eq(AccessLevel.STUDENT), eq(SESSION),
                captor.capture());
        assertThat(captor.getValue().operation()).isEqualTo("ASK");
        assertThat(captor.getValue().base()).isEqualTo(new GenerationBase(null, "0"));

        when(service.activateAnswer(any(), eq(SESSION), eq(ANSWER), eq("2")))
                .thenReturn(snapshot());
        mvc.perform(put(WRITE_ORIGIN + "/api/v1/qa/sessions/" + SESSION + "/active-answer")
                        .cookie(session("student")).header("Origin", ORIGIN)
                        .header("X-CSRF-Token", "csrf").contentType(MediaType.APPLICATION_JSON)
                        .content("{\"answerVersionId\":\"" + ANSWER
                                + "\",\"expectedHistoryRevision\":\"2\"}"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.sessionId").value(SESSION.toString()));
    }

    @Test
    void pendingConfirmationPreservesSuccessfulDeletion() throws Exception {
        when(journal.confirmation(REQUEST)).thenReturn("PENDING");
        when(service.deleteSession(any(), eq(SESSION)))
                .thenReturn(new QaSessionService.SessionDeletion(REQUEST, "CONFIRMED"));
        mvc.perform(delete(WRITE_ORIGIN + "/api/v1/qa/sessions/" + SESSION)
                        .cookie(session("student")).header("Origin", ORIGIN)
                        .header("X-CSRF-Token", "csrf"))
                .andExpect(status().isNoContent())
                .andExpect(header().string("X-Recovery-Operation-Id", REQUEST.toString()))
                .andExpect(header().string("X-Recovery-Confirmation", "PENDING"));
    }

    @Test
    void deletesSessionWithRecoveryHeadersAndDeletesMessages() throws Exception {
        UUID operation = UUID.fromString("50000000-0000-4000-8000-000000000001");
        when(journal.confirmation(operation)).thenReturn("CONFIRMED");
        when(service.deleteSession(any(), eq(SESSION)))
                .thenReturn(new SessionDeletion(operation, "CONFIRMED"));
        mvc.perform(delete(WRITE_ORIGIN + "/api/v1/qa/sessions/" + SESSION)
                        .cookie(session("student")).header("Origin", ORIGIN)
                        .header("X-CSRF-Token", "csrf"))
                .andExpect(status().isNoContent())
                .andExpect(header().string("X-Recovery-Operation-Id", operation.toString()))
                .andExpect(header().string("X-Recovery-Confirmation", "CONFIRMED"))
                .andExpect(header().string("Cache-Control", "no-store"));

        when(service.deleteMessage(any(), eq(SESSION), eq(QUESTION), eq("4")))
                .thenReturn(snapshot());
        mvc.perform(delete(WRITE_ORIGIN + "/api/v1/qa/sessions/" + SESSION + "/messages/"
                        + QUESTION).param("expectedHistoryRevision", "4")
                        .cookie(session("student")).header("Origin", ORIGIN)
                        .header("X-CSRF-Token", "csrf"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.historyRevision").value("2"));

        mvc.perform(delete(WRITE_ORIGIN + "/api/v1/qa/sessions/" + SESSION + "/messages/"
                        + QUESTION).cookie(session("student")).header("Origin", ORIGIN)
                        .header("X-CSRF-Token", "csrf"))
                .andExpect(status().isUnprocessableEntity())
                .andExpect(jsonPath("$.code").value("INVALID_REQUEST"));
    }

    @Test
    void mapsGenerationOptionsAndOptionErrors() throws Exception {
        String baseBody = "{\"requestId\":\"" + REQUEST + "\",\"operation\":\"ASK\",\"text\":\"你好\"";
        when(service.acceptGeneration(any(), any(), eq(SESSION), any())).thenReturn(
                new QaViews.GenerationAccepted(QUESTION, ANSWER, "1", REQUEST, "CURRENT",
                        "/api/v1/qa/sessions/" + SESSION + "/events", null, null));
        mvc.perform(post(WRITE_ORIGIN + "/api/v1/qa/sessions/" + SESSION + "/generations")
                        .cookie(session("student")).header("Origin", ORIGIN).header("X-CSRF-Token", "csrf")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(baseBody + ",\"options\":{\"queryRewriteEnabled\":true,"
                                + "\"thinkingLevel\":\"HIGH\"}}"))
                .andExpect(status().isAccepted());
        ArgumentCaptor<GenerationCommand> captor = ArgumentCaptor.forClass(GenerationCommand.class);
        verify(service).acceptGeneration(any(), any(), eq(SESSION), captor.capture());
        assertThat(captor.getValue().options())
                .isEqualTo(new io.github.iy88.project2.qa.QaGenerationOptions.Request(true,
                        io.github.iy88.project2.qa.QaGenerationOptions.ThinkingLevel.HIGH));

        mvc.perform(post(WRITE_ORIGIN + "/api/v1/qa/sessions/" + SESSION + "/generations")
                        .cookie(session("student")).header("Origin", ORIGIN).header("X-CSRF-Token", "csrf")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(baseBody + ",\"options\":{\"thinkingLevel\":\"ULTRA\"}}"))
                .andExpect(status().isUnprocessableEntity());

        when(service.acceptGeneration(any(), any(), eq(SESSION), any())).thenThrow(
                new io.github.iy88.project2.qa.QaGenerationOptions.UnsupportedOptionException(
                        "options.thinkingLevel", "unsupported"));
        mvc.perform(post(WRITE_ORIGIN + "/api/v1/qa/sessions/" + SESSION + "/generations")
                        .cookie(session("student")).header("Origin", ORIGIN).header("X-CSRF-Token", "csrf")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(baseBody + ",\"options\":{\"thinkingLevel\":\"HIGH\"}}"))
                .andExpect(status().isUnprocessableEntity())
                .andExpect(jsonPath("$.code").value("QA_MODEL_OPTION_UNSUPPORTED"));

        when(service.acceptGeneration(any(), any(), eq(SESSION), any())).thenThrow(
                new io.github.iy88.project2.qa.QaGenerationOptions.RequestConflictException());
        mvc.perform(post(WRITE_ORIGIN + "/api/v1/qa/sessions/" + SESSION + "/generations")
                        .cookie(session("student")).header("Origin", ORIGIN).header("X-CSRF-Token", "csrf")
                        .contentType(MediaType.APPLICATION_JSON).content(baseBody + "}"))
                .andExpect(status().isConflict())
                .andExpect(jsonPath("$.code").value("REQUEST_ID_REUSED"));
    }

    @Test
    void mapsAttachmentFailuresOnGenerationRequestsBeforeTheGenericErrorHandler() throws Exception {
        List<QaAttachmentFailure> failures = List.of(QaAttachmentFailure.notFound(),
                QaAttachmentFailure.invalidRequest("Too many attachments were selected."),
                QaAttachmentFailure.storageUnavailable());
        for (QaAttachmentFailure failure : failures) {
            doThrow(failure).when(service)
                    .acceptGeneration(any(), eq(AccessLevel.STUDENT), eq(SESSION), any());
            mvc.perform(post(WRITE_ORIGIN + "/api/v1/qa/sessions/" + SESSION + "/generations")
                            .cookie(session("student")).header("Origin", ORIGIN).header("X-CSRF-Token", "csrf")
                            .contentType(MediaType.APPLICATION_JSON).content("""
                                    {"requestId":"%s","operation":"ASK","attachmentIds":["%s"],
                                     "base":{"tailAnswerVersionId":null,"historyRevision":"0"}}
                                    """.formatted(REQUEST, UUID.randomUUID())))
                    .andExpect(status().is(failure.statusCode()))
                    .andExpect(jsonPath("$.code").value(failure.code()))
                    .andExpect(jsonPath("$.details").doesNotExist())
                    .andExpect(jsonPath("$.traceId").isNotEmpty());
        }
    }

    @Test
    void mapsInvisibleCourseOriginToNotFound() throws Exception {
        when(service.createSession(any(), any())).thenThrow(QaAttachmentFailure.notFound());
        mvc.perform(post(WRITE_ORIGIN + "/api/v1/qa/sessions").cookie(session("student"))
                        .header("Origin", ORIGIN).header("X-CSRF-Token", "csrf")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("""
                                {"origin":"COURSE","courseId":"%s"}
                                """.formatted(UUID.randomUUID())))
                .andExpect(status().isNotFound())
                .andExpect(jsonPath("$.code").value("QA_NOT_FOUND"))
                .andExpect(jsonPath("$.details").doesNotExist());
    }

    @Test
    void mapsDomainFailuresAndRetryAfter() throws Exception {
        when(service.getSession(any(), eq(SESSION), any())).thenThrow(
                new QaFailure(409, "SESSION_ARCHIVED", "会话已归档，仅可继续阅读。",
                        Map.of("snapshot", snapshot())));
        mvc.perform(get("/api/v1/qa/sessions/" + SESSION).cookie(session("student")))
                .andExpect(status().isConflict())
                .andExpect(jsonPath("$.code").value("SESSION_ARCHIVED"))
                .andExpect(jsonPath("$.details.snapshot.sessionId").value(SESSION.toString()))
                .andExpect(jsonPath("$.traceId").isNotEmpty());

        when(service.acceptGeneration(any(), any(), eq(SESSION), any())).thenThrow(
                new QaArchivedFailure(snapshot()));
        mvc.perform(post(WRITE_ORIGIN + "/api/v1/qa/sessions/" + SESSION + "/generations")
                        .cookie(session("student")).header("Origin", ORIGIN)
                        .header("X-CSRF-Token", "csrf").contentType(MediaType.APPLICATION_JSON)
                        .content("{\"requestId\":\"" + REQUEST + "\",\"operation\":\"ASK\","
                                + "\"text\":\"续作\",\"base\":{\"tailAnswerVersionId\":null,"
                                + "\"historyRevision\":\"2\"}}"))
                .andExpect(status().isConflict())
                .andExpect(jsonPath("$.code").value("SESSION_ARCHIVED"))
                .andExpect(jsonPath("$.details.snapshot.archivedAt").doesNotExist());

        when(service.acceptGeneration(any(), any(), eq(SESSION), any())).thenThrow(
                QaFailure.budgetExhausted(7L));
        mvc.perform(post(WRITE_ORIGIN + "/api/v1/qa/sessions/" + SESSION + "/generations")
                        .cookie(session("student")).header("Origin", ORIGIN)
                        .header("X-CSRF-Token", "csrf").contentType(MediaType.APPLICATION_JSON)
                        .content("{\"requestId\":\"" + REQUEST + "\",\"operation\":\"ASK\","
                                + "\"text\":\"额度耗尽\",\"base\":{\"tailAnswerVersionId\":null,"
                                + "\"historyRevision\":\"2\"}}"))
                .andExpect(status().isTooManyRequests())
                .andExpect(header().string("Retry-After", "7"))
                .andExpect(jsonPath("$.code").value("MODEL_BUDGET_EXCEEDED"));

        when(service.acceptGeneration(any(), any(), eq(SESSION), any())).thenThrow(
                new IllegalStateException("failure"));
        mvc.perform(post(WRITE_ORIGIN + "/api/v1/qa/sessions/" + SESSION + "/generations")
                        .cookie(session("student")).header("Origin", ORIGIN)
                        .header("X-CSRF-Token", "csrf").contentType(MediaType.APPLICATION_JSON)
                        .content("{\"requestId\":\"" + REQUEST + "\",\"operation\":\"ASK\","
                                + "\"text\":\"内部错误\",\"base\":{\"tailAnswerVersionId\":null,"
                                + "\"historyRevision\":\"2\"}}"))
                .andExpect(status().isInternalServerError())
                .andExpect(jsonPath("$.code").value("INTERNAL_ERROR"));
    }

    private static QaViews.SessionSnapshot snapshot() {
        return new QaViews.SessionSnapshot(SESSION,
                new QaViews.OriginView("DIRECT", null, null, null,
                        new QaViews.TitleSnapshots(null, null, null)),
                "2", "3", ANSWER, null, null, null, List.of(), List.of(),
                new QaViews.ContextUsage(10L, 128000L, 120000L, 119990L, 8000L, "EXACT"), List.of(),
                null, null, null);
    }

    private static Cookie session(String token) {
        return new Cookie(SessionAccess.SESSION_COOKIE, token);
    }
}
