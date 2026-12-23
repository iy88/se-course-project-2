package io.github.iy88.project2.qa.attachment.web;

import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.doThrow;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.header;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import io.github.iy88.project2.core.security.access.AccessLevel;
import io.github.iy88.project2.core.security.session.SessionAccess;
import io.github.iy88.project2.http.ApiErrorAdvice;
import io.github.iy88.project2.http.ApiSecurity;
import io.github.iy88.project2.http.RequestCorrelation;
import io.github.iy88.project2.qa.QaViews;
import io.github.iy88.project2.qa.attachment.QaAttachmentFailure;
import io.github.iy88.project2.qa.attachment.QaAttachmentService;
import io.github.iy88.project2.qa.web.QaErrorAdvice;
import jakarta.servlet.http.Cookie;
import java.time.Instant;
import java.util.Map;
import java.util.Optional;
import java.util.UUID;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.mockito.ArgumentCaptor;
import org.springframework.beans.factory.support.StaticListableBeanFactory;
import org.springframework.http.MediaType;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.setup.MockMvcBuilders;

/** HTTP contract for QA-10, QA-11 and QA-12 attachment endpoints. */
class QaAttachmentHttpTest {
    private static final String ORIGIN = "https://user.example.test";
    private static final String WRITE_ORIGIN = ORIGIN + ":443";
    private static final UUID ACTOR = UUID.fromString("10000000-0000-4000-8000-000000000001");
    private static final UUID SESSION = UUID.fromString("10000000-0000-4000-8000-000000000002");
    private static final UUID UPLOAD = UUID.fromString("10000000-0000-4000-8000-000000000003");
    private static final UUID ATTACHMENT = UUID.fromString("10000000-0000-4000-8000-000000000004");
    private static final UUID REQUEST = UUID.fromString("10000000-0000-4000-8000-000000000005");
    private static final Instant NOW = Instant.parse("2026-12-21T04:00:00Z");

    private final SessionAccess sessions = mock(SessionAccess.class);
    private final QaAttachmentService service = mock(QaAttachmentService.class);
    private MockMvc mvc;

    @BeforeEach
    void setUp() {
        var beans = new StaticListableBeanFactory();
        beans.addBean("sessions", sessions);
        mvc = MockMvcBuilders.standaloneSetup(new QaAttachmentController(service))
                .setControllerAdvice(new QaAttachmentErrorAdvice(), new QaErrorAdvice(), new ApiErrorAdvice())
                .addInterceptors(new ApiSecurity(beans.getBean(SessionAccess.class)))
                .addFilters(new RequestCorrelation()).build();
        when(sessions.resolve("student")).thenReturn(Optional.of(new SessionAccess.Identity(ACTOR,
                AccessLevel.STUDENT)));
        when(sessions.matchesSessionCsrf("student", "csrf")).thenReturn(true);
    }

    @Test
    void beginRequiresSessionAndReturnsTicketWithNoStore() throws Exception {
        when(service.beginUpload(eq(ACTOR), eq(SESSION), any())).thenReturn(
                new QaAttachmentService.UploadTicket(UPLOAD, "https://oss.example.test/put",
                        Map.of("Content-Type", "text/plain"), NOW.plusSeconds(900)));

        mvc.perform(post(WRITE_ORIGIN + "/api/v1/qa/sessions/" + SESSION + "/attachments/uploads")
                        .cookie(session("student")).header("Origin", ORIGIN).header("X-CSRF-Token", "csrf")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(body()))
                .andExpect(status().isCreated())
                .andExpect(header().string("Cache-Control", "no-store"))
                .andExpect(jsonPath("$.uploadId").value(UPLOAD.toString()))
                .andExpect(jsonPath("$.putUrl").value("https://oss.example.test/put"))
                .andExpect(jsonPath("$.requiredHeaders.Content-Type").value("text/plain"))
                .andExpect(jsonPath("$.uploadExpiresAt").exists());
        ArgumentCaptor<QaAttachmentService.BeginUpload> captor =
                ArgumentCaptor.forClass(QaAttachmentService.BeginUpload.class);
        verify(service).beginUpload(eq(ACTOR), eq(SESSION), captor.capture());
        org.assertj.core.api.Assertions.assertThat(captor.getValue().requestId()).isEqualTo(REQUEST);
        org.assertj.core.api.Assertions.assertThat(captor.getValue().filename()).isEqualTo("notes.txt");
        org.assertj.core.api.Assertions.assertThat(captor.getValue().fileSpec().mediaType())
                .isEqualTo("text/plain");

        mvc.perform(post(WRITE_ORIGIN + "/api/v1/qa/sessions/" + SESSION + "/attachments/uploads")
                        .contentType(MediaType.APPLICATION_JSON).content(body()))
                .andExpect(status().isUnauthorized());
    }

    @Test
    void confirmAndOpenReturnSharedEnvelopesAndNoStoreHeaders() throws Exception {
        QaViews.AttachmentView view = new QaViews.AttachmentView(ATTACHMENT, "notes.txt", "text/plain", 12,
                NOW.plusSeconds(3600), "AVAILABLE");
        when(service.confirmUpload(ACTOR, SESSION, UPLOAD)).thenReturn(view);

        mvc.perform(post(WRITE_ORIGIN + "/api/v1/qa/sessions/" + SESSION
                        + "/attachments/uploads/" + UPLOAD + "/confirm")
                        .cookie(session("student")).header("Origin", ORIGIN).header("X-CSRF-Token", "csrf"))
                .andExpect(status().isOk())
                .andExpect(header().string("Cache-Control", "no-store"))
                .andExpect(jsonPath("$.attachmentId").value(ATTACHMENT.toString()))
                .andExpect(jsonPath("$.availability").value("AVAILABLE"));

        when(service.openAttachment(ACTOR, SESSION, ATTACHMENT)).thenReturn("https://oss.example.test/get");
        mvc.perform(get("/api/v1/qa/sessions/" + SESSION + "/attachments/" + ATTACHMENT + "/open")
                        .cookie(session("student")))
                .andExpect(status().isFound())
                .andExpect(header().string("Location", "https://oss.example.test/get"))
                .andExpect(header().string("Cache-Control", "private, no-store"));
    }

    @Test
    void attachmentFailuresMapToStatusAndCodeWithoutStorageDetails() throws Exception {
        doThrow(QaAttachmentFailure.uploadMismatch("The uploaded checksum does not match."))
                .when(service).confirmUpload(ACTOR, SESSION, UPLOAD);
        mvc.perform(post(WRITE_ORIGIN + "/api/v1/qa/sessions/" + SESSION
                        + "/attachments/uploads/" + UPLOAD + "/confirm")
                        .cookie(session("student")).header("Origin", ORIGIN).header("X-CSRF-Token", "csrf"))
                .andExpect(status().isConflict())
                .andExpect(jsonPath("$.code").value("UPLOAD_MISMATCH"));

        doThrow(QaAttachmentFailure.storageUnavailable())
                .when(service).confirmUpload(ACTOR, SESSION, UPLOAD);
        mvc.perform(post(WRITE_ORIGIN + "/api/v1/qa/sessions/" + SESSION
                        + "/attachments/uploads/" + UPLOAD + "/confirm")
                        .cookie(session("student")).header("Origin", ORIGIN).header("X-CSRF-Token", "csrf"))
                .andExpect(status().isServiceUnavailable())
                .andExpect(jsonPath("$.code").value("STORAGE_UNAVAILABLE"));

        doThrow(QaAttachmentFailure.storageUnavailable())
                .when(service).openAttachment(ACTOR, SESSION, ATTACHMENT);
        mvc.perform(get("/api/v1/qa/sessions/" + SESSION + "/attachments/" + ATTACHMENT + "/open")
                        .cookie(session("student")))
                .andExpect(status().isServiceUnavailable())
                .andExpect(jsonPath("$.code").value("STORAGE_UNAVAILABLE"));

        doThrow(QaAttachmentFailure.attachmentExpired())
                .when(service).openAttachment(ACTOR, SESSION, ATTACHMENT);
        mvc.perform(get("/api/v1/qa/sessions/" + SESSION + "/attachments/" + ATTACHMENT + "/open")
                        .cookie(session("student")))
                .andExpect(status().isGone())
                .andExpect(jsonPath("$.code").value("ATTACHMENT_EXPIRED"));

        doThrow(QaAttachmentFailure.notFound())
                .when(service).openAttachment(ACTOR, SESSION, ATTACHMENT);
        mvc.perform(get("/api/v1/qa/sessions/" + SESSION + "/attachments/" + ATTACHMENT + "/open")
                        .cookie(session("student")))
                .andExpect(status().isNotFound())
                .andExpect(jsonPath("$.code").value("QA_NOT_FOUND"));
    }

    @Test
    void malformedUploadRequestIsRejectedWithoutCallingService() throws Exception {
        mvc.perform(post(WRITE_ORIGIN + "/api/v1/qa/sessions/" + SESSION + "/attachments/uploads")
                        .cookie(session("student")).header("Origin", ORIGIN).header("X-CSRF-Token", "csrf")
                        .contentType(MediaType.APPLICATION_JSON).content("{\"requestId\":\"" + REQUEST + "\"}"))
                .andExpect(status().isUnprocessableEntity())
                .andExpect(jsonPath("$.code").value("INVALID_REQUEST"));
    }

    private static String body() {
        return "{\"requestId\":\"" + REQUEST + "\",\"filename\":\"notes.txt\",\"fileSpec\":{"
                + "\"mediaType\":\"text/plain\",\"sizeBytes\":12,\"checksumAlgorithm\":\"SHA-256\","
                + "\"checksum\":\"" + "a".repeat(64) + "\"}}";
    }

    private static Cookie session(String token) {
        return new Cookie(SessionAccess.SESSION_COOKIE, token);
    }
}
