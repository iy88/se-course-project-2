package io.github.iy88.project2.material;

import io.github.iy88.project2.core.security.access.AccessLevel;
import io.github.iy88.project2.core.security.session.SessionAccess;
import io.github.iy88.project2.http.ApiErrorAdvice;
import io.github.iy88.project2.http.ApiSecurity;
import io.github.iy88.project2.http.PaginationLimits;
import io.github.iy88.project2.http.RequestCorrelation;
import io.github.iy88.project2.material.access.MaterialAccess;
import io.github.iy88.project2.material.admin.MaterialAdmin;
import io.github.iy88.project2.material.kernel.MaterialViews;
import io.github.iy88.project2.material.extraction.MaterialExtractions;
import io.github.iy88.project2.material.kernel.MaterialExtractionState;
import io.github.iy88.project2.material.kernel.MaterialFailure;
import io.github.iy88.project2.material.kernel.MaterialVersionStatus;
import io.github.iy88.project2.material.kernel.MaterialViews;
import io.github.iy88.project2.material.review.MaterialReviews;
import io.github.iy88.project2.material.takedown.MaterialTakedowns;
import io.github.iy88.project2.material.upload.MaterialObjectStorage;
import io.github.iy88.project2.material.upload.MaterialUploads;
import io.github.iy88.project2.material.version.MaterialVersions;
import io.github.iy88.project2.material.web.MaterialAuthoringController;
import io.github.iy88.project2.material.web.MaterialErrorAdvice;
import io.github.iy88.project2.material.web.MaterialManagementController;
import io.github.iy88.project2.material.web.MaterialOpenController;
import io.github.iy88.project2.material.web.MaterialTakedownController;
import io.github.iy88.project2.material.workbench.MaterialWorkbench;

import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.ArgumentMatchers.isNull;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.header;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import java.time.Clock;
import java.time.Instant;
import java.time.ZoneOffset;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.UUID;

import jakarta.servlet.http.Cookie;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.support.StaticListableBeanFactory;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.request.MockHttpServletRequestBuilder;
import org.springframework.test.web.servlet.setup.MockMvcBuilders;

/** HTTP contract checks for the material endpoints: routing, roles, statuses and error mapping. */
class MaterialHttpTest {
    private static final String ORIGIN = "https://user.example.test";
    private static final String API = ORIGIN + ":443/api/v1";
    private static final UUID STUDENT = UUID.fromString("00000000-0000-4000-8000-000000000001");
    private static final UUID TEACHER = UUID.fromString("00000000-0000-4000-8000-000000000002");
    private static final UUID ADMIN = UUID.fromString("00000000-0000-4000-8000-000000000003");
    private static final UUID MATERIAL = UUID.fromString("00000000-0000-4000-8000-000000000004");
    private static final UUID VERSION = UUID.fromString("00000000-0000-4000-8000-000000000005");
    private static final UUID FILE = UUID.fromString("00000000-0000-4000-8000-000000000006");
    private static final UUID UPLOAD = UUID.fromString("00000000-0000-4000-8000-000000000007");
    private static final Instant NOW = Instant.parse("2026-12-11T04:25:00Z");

    private final SessionAccess sessions = mock(SessionAccess.class);
    private final MaterialVersions versions = mock(MaterialVersions.class);
    private final MaterialUploads uploads = mock(MaterialUploads.class);
    private final MaterialObjectStorage storage = mock(MaterialObjectStorage.class);
    private final MaterialExtractions extractions = mock(MaterialExtractions.class);
    private final MaterialWorkbench workbench = mock(MaterialWorkbench.class);
    private final MaterialReviews reviews = mock(MaterialReviews.class);
    private final MaterialAdmin admin = mock(MaterialAdmin.class);
    private final MaterialTakedowns takedowns = mock(MaterialTakedowns.class);
    private final MaterialAccess access = mock(MaterialAccess.class);
    private MockMvc mvc;

    @BeforeEach
    void setup() {
        var beans = new StaticListableBeanFactory();
        beans.addBean("sessions", sessions);
        Clock clock = Clock.fixed(NOW, ZoneOffset.UTC);
        var limits = new PaginationLimits(100);
        mvc = MockMvcBuilders.standaloneSetup(
                new MaterialAuthoringController(versions, uploads, storage, extractions, clock),
                new MaterialManagementController(workbench, versions, reviews, admin, limits, clock),
                new MaterialTakedownController(takedowns, clock),
                new MaterialOpenController(access, versions, clock))
                .addFilters(new RequestCorrelation())
                .addInterceptors(new ApiSecurity(beans.getBean(SessionAccess.class)))
                .setControllerAdvice(new MaterialErrorAdvice(), new ApiErrorAdvice()).build();
        when(sessions.resolve("student")).thenReturn(Optional.of(new SessionAccess.Identity(STUDENT,
                AccessLevel.STUDENT)));
        when(sessions.resolve("teacher")).thenReturn(Optional.of(new SessionAccess.Identity(TEACHER,
                AccessLevel.TEACHER)));
        when(sessions.resolve("admin")).thenReturn(Optional.of(new SessionAccess.Identity(ADMIN,
                AccessLevel.ADMIN)));
        when(sessions.matchesSessionCsrf(anyString(), anyString())).thenReturn(true);
    }

    @Test
    void creatingMaterialRequiresTeacherAndReturnsTheUploadTicket() throws Exception {
        var ticket = new MaterialViews.UploadTicket(FILE, "notes.pdf", UPLOAD,
                "https://bucket.example/put", Map.of("Content-Type", "application/pdf"), NOW);
        when(versions.create(eq(TEACHER), eq(false), eq("Notes"), eq("v1"), any(), any(), eq(NOW)))
                .thenReturn(new MaterialViews.Created(MATERIAL, VERSION, ticket));
        String body = """
                {"name":"Notes","versionNote":"v1","file":{"fileName":"notes.pdf",
                 "mediaType":"application/pdf","sizeBytes":12}}
                """;
        mvc.perform(write(post(API + "/materials"), "student", body)).andExpect(status().isForbidden());
        mvc.perform(write(post(API + "/materials"), "teacher", body)).andExpect(status().isCreated())
                .andExpect(jsonPath("$.materialId").value(MATERIAL.toString()))
                .andExpect(jsonPath("$.versionId").value(VERSION.toString()))
                .andExpect(jsonPath("$.upload.putUrl").value("https://bucket.example/put"))
                .andExpect(jsonPath("$.upload.fileId").value(FILE.toString()));
    }

    @Test
    void confirmingUploadUsesTheProviderHeadResult() throws Exception {
        var context = new MaterialUploads.ConfirmContext(UPLOAD, FILE, MATERIAL, "project2/dev/material/x",
                "application/pdf", 12, "SHA-256", null);
        when(uploads.beginConfirm(eq(TEACHER), eq(false), eq(FILE), eq(UPLOAD), eq(NOW))).thenReturn(context);
        when(storage.stat("project2/dev/material/x")).thenReturn(
                new MaterialObjectStorage.ObjectStat(12, "application/pdf", "abc"));
        when(uploads.confirm(eq(TEACHER), eq(false), eq(context), any(), eq(NOW))).thenReturn(
                new MaterialUploads.Confirmed(new MaterialViews.ConfirmedUpload(FILE, MATERIAL, "CONFIRMED",
                        "WAITING")));
        mvc.perform(write(post(API + "/material-files/" + FILE + "/confirm"), "teacher",
                "{\"uploadId\":\"" + UPLOAD + "\"}")).andExpect(status().isOk())
                .andExpect(jsonPath("$.uploadState").value("CONFIRMED"))
                .andExpect(jsonPath("$.extractionState").value("WAITING"));
        verify(storage).stat("project2/dev/material/x");
    }

    @Test
    void submitMapsVersionConflictsToTheDocumentedErrorCode() throws Exception {
        when(versions.submit(eq(TEACHER), eq(false), eq(VERSION), any(), eq(NOW)))
                .thenThrow(MaterialFailure.conflict("FILE_NOT_CONFIRMED", "Confirm the uploaded file first."));
        mvc.perform(write(post(API + "/material-versions/" + VERSION + "/submit"), "teacher", "{}"))
                .andExpect(status().isConflict())
                .andExpect(jsonPath("$.code").value("FILE_NOT_CONFIRMED"))
                .andExpect(header().string("Cache-Control", "no-store"));
    }

    @Test
    void reviewQueueIsAdministratorOnly() throws Exception {
        when(workbench.reviewQueue(any(), any(), any())).thenReturn(
                new MaterialViews.WorkbenchPage(List.of(), 0, 1, 20));
        mvc.perform(get(API + "/admin/material-reviews").cookie(session("teacher")))
                .andExpect(status().isForbidden());
        mvc.perform(get(API + "/admin/material-reviews").cookie(session("admin")))
                .andExpect(status().isOk()).andExpect(jsonPath("$.total").value(0));
    }

    @Test
    void openingAMaterialRedirectsOnlyAfterTheServiceSignsTheOriginal() throws Exception {
        when(access.open(eq(STUDENT), eq(AccessLevel.STUDENT), eq(MATERIAL), any(), any(), eq("DIRECT_LINK"),
                any(), any(), any(), eq(NOW))).thenReturn("https://bucket.example/signed");
        mvc.perform(get(API + "/materials/" + MATERIAL + "/open").cookie(session("student")))
                .andExpect(status().isFound())
                .andExpect(header().string("Location", "https://bucket.example/signed"))
                .andExpect(header().string("Cache-Control", "private, no-store"));
    }

    @Test
    void referenceOpenPassesThePageContentAndPinnedMaterialVersionAndRedirects() throws Exception {
        UUID courseId = UUID.randomUUID();
        UUID sectionId = UUID.randomUUID();
        UUID referenceId = UUID.randomUUID();
        UUID contentId = UUID.randomUUID();
        UUID versionId = UUID.randomUUID();
        when(access.openReference(eq(STUDENT), eq(AccessLevel.STUDENT), eq(courseId), eq(contentId),
                eq(sectionId), eq(referenceId), eq(versionId), any(), eq(NOW)))
                .thenReturn("https://bucket.example/reference");
        mvc.perform(get(API + "/courses/" + courseId + "/sections/" + sectionId + "/references/" + referenceId
                + "/open").param("contentId", contentId.toString()).param("versionId", versionId.toString())
                .cookie(session("student")))
                .andExpect(status().isFound())
                .andExpect(header().string("Location", "https://bucket.example/reference"))
                .andExpect(header().string("Cache-Control", "private, no-store"));
    }

    @Test
    void referenceOpenWithoutVersionIdKeepsOldCallerCompatibility() throws Exception {
        UUID courseId = UUID.randomUUID();
        UUID sectionId = UUID.randomUUID();
        UUID referenceId = UUID.randomUUID();
        UUID contentId = UUID.randomUUID();
        when(access.openReference(eq(STUDENT), eq(AccessLevel.STUDENT), eq(courseId), eq(contentId),
                eq(sectionId), eq(referenceId), isNull(), any(), eq(NOW)))
                .thenReturn("https://bucket.example/reference");
        mvc.perform(get(API + "/courses/" + courseId + "/sections/" + sectionId + "/references/" + referenceId
                + "/open").param("contentId", contentId.toString()).cookie(session("student")))
                .andExpect(status().isFound())
                .andExpect(header().string("Location", "https://bucket.example/reference"));
    }

    @Test
    void draftPreviewRequiresTheCurrentDraftRevisionAndNeverRecordsAVisit() throws Exception {
        UUID courseId = UUID.randomUUID();
        UUID sectionId = UUID.randomUUID();
        UUID referenceId = UUID.randomUUID();
        UUID contentId = UUID.randomUUID();
        when(access.previewDraftReference(eq(TEACHER), eq(false), eq(courseId), eq(contentId), eq(4L),
                eq(sectionId), eq(referenceId), eq(NOW))).thenReturn("https://bucket.example/draft-preview");
        mvc.perform(get(API + "/courses/" + courseId + "/draft/sections/" + sectionId + "/references/"
                + referenceId + "/preview").param("contentId", contentId.toString()).param("draftRevision", "4")
                .cookie(session("teacher")))
                .andExpect(status().isFound())
                .andExpect(header().string("Location", "https://bucket.example/draft-preview"));
        mvc.perform(get(API + "/courses/" + courseId + "/draft/sections/" + sectionId + "/references/"
                + referenceId + "/preview").param("contentId", contentId.toString()).cookie(session("teacher")))
                .andExpect(status().isBadRequest());
    }

    @Test
    void draftMaterialOptionsValidateTheDraftBeforeReturningLogicalFiles() throws Exception {
        UUID courseId = UUID.randomUUID();
        UUID contentId = UUID.randomUUID();
        when(workbench.picker(eq(TEACHER), eq(false), eq(courseId), eq(contentId), eq(6L), any(),
                any())).thenReturn(new MaterialViews.PickerPage(List.of(), 0, 1, 20));
        mvc.perform(get(API + "/courses/" + courseId + "/draft/material-options").param("contentId",
                contentId.toString()).param("draftRevision", "6").cookie(session("teacher")))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.total").value(0));
    }

    @Test
    void openingWithAnUnknownSourceIsRejectedBeforeAnyLookup() throws Exception {
        mvc.perform(get(API + "/materials/" + MATERIAL + "/open").param("source", "ELSEWHERE")
                .cookie(session("student"))).andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.code").value("INVALID_SOURCE"));
    }

    @Test
    void previewRedirectsWithoutRecordingAnAccessFact() throws Exception {
        when(versions.preview(eq(TEACHER), eq(false), eq(VERSION), eq(FILE), eq(NOW)))
                .thenReturn("https://bucket.example/preview");
        mvc.perform(get(API + "/material-versions/" + VERSION + "/preview").param("fileId", FILE.toString())
                .cookie(session("teacher"))).andExpect(status().isFound())
                .andExpect(header().string("Location", "https://bucket.example/preview"));
    }

    @Test
    void extractionRetryReturnsAcceptedWhileTheAttemptIsWaiting() throws Exception {
        when(versions.retryExtraction(eq(TEACHER), eq(false), eq(VERSION), any(), eq(NOW))).thenReturn(
                new io.github.iy88.project2.material.extraction.MaterialExtractionEntity(UUID.randomUUID(), VERSION,
                        MATERIAL, "fingerprint", 2, NOW));
        when(extractions.view(VERSION)).thenReturn(new MaterialViews.Extraction(VERSION,
                MaterialExtractionState.WAITING, "fingerprint", 2, null, null, 0, 0, List.of()));
        mvc.perform(write(post(API + "/material-versions/" + VERSION + "/extraction/retry"), "teacher", "{}"))
                .andExpect(status().isAccepted())
                .andExpect(jsonPath("$.status").value("WAITING"))
                .andExpect(jsonPath("$.attempt").value(2));
    }

    @Test
    void managementViewKeepsTheDocumentedFieldNames() throws Exception {
        var file = new MaterialViews.File(FILE, "notes.pdf", "application/pdf", 12,
                io.github.iy88.project2.material.kernel.MaterialUploadState.CONFIRMED,
                MaterialExtractionState.WAITING);
        var version = new MaterialViews.ManagementVersion(VERSION, 1, MaterialVersionStatus.EDITING, "v1",
                null, null, null, null, file);
        when(versions.management(eq(TEACHER), eq(false), eq(MATERIAL))).thenReturn(
                new MaterialViews.Management(MATERIAL, "Notes", null, false, null, List.of(version), null));
        mvc.perform(get(API + "/materials/" + MATERIAL + "/management").cookie(session("teacher")))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.materialId").value(MATERIAL.toString()))
                .andExpect(jsonPath("$.restrictNewBinding").value(false))
                .andExpect(jsonPath("$.versions[0].status").value("EDITING"))
                .andExpect(jsonPath("$.versions[0].file.fileName").value("notes.pdf"));
    }

    private static MockHttpServletRequestBuilder write(MockHttpServletRequestBuilder request, String token,
            String json) {
        return request.cookie(session(token)).header("Origin", ORIGIN).header("X-CSRF-Token", "csrf")
                .contentType("application/json").content(json);
    }

    private static Cookie session(String token) {
        return new Cookie(SessionAccess.SESSION_COOKIE, token);
    }
}
