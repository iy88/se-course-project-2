package io.github.iy88.project2.course.web;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyBoolean;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.times;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.delete;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import io.github.iy88.project2.account.kernel.AccountSessionIdentity;
import io.github.iy88.project2.core.security.access.AccessLevel;
import io.github.iy88.project2.core.security.session.SessionAccess;
import io.github.iy88.project2.course.CourseAuthoringService;
import io.github.iy88.project2.course.CourseFailure;
import io.github.iy88.project2.course.CourseMaintenanceService;
import io.github.iy88.project2.course.CourseReadService;
import io.github.iy88.project2.course.CourseReviewService;
import io.github.iy88.project2.course.CourseViews;
import io.github.iy88.project2.course.MistakeNotebook;
import io.github.iy88.project2.http.ApiAccess;
import io.github.iy88.project2.http.ApiErrorAdvice;
import io.github.iy88.project2.http.ApiFailure;
import io.github.iy88.project2.http.PaginationLimits;
import io.github.iy88.project2.http.RequestCorrelation;
import java.util.List;
import java.util.Optional;
import java.util.UUID;
import org.junit.jupiter.api.Test;
import org.springframework.http.HttpStatus;
import org.springframework.http.MediaType;
import org.springframework.http.ResponseEntity;
import org.springframework.test.web.servlet.setup.MockMvcBuilders;
import org.springframework.web.context.request.RequestAttributes;

class CourseControllersTest {
    private final CourseAuthoringService authoring = mock(CourseAuthoringService.class);
    private final CourseReviewService reviews = mock(CourseReviewService.class);
    private final CourseReadService reads = mock(CourseReadService.class);
    private final CourseMaintenanceService maintenance = mock(CourseMaintenanceService.class);
    private final PaginationLimits limits = new PaginationLimits(100);
    private final SessionAccess.Identity identity =
            new SessionAccess.Identity(UUID.randomUUID(), AccessLevel.TEACHER);
    private final UUID courseId = UUID.randomUUID();

    @Test
    void authoringControllerDelegatesAllEndpointsAndValidatesPagination() {
        var controller = new CourseAuthoringController(authoring, reviews, limits);
        var created = new CourseViews.CreatedCourseDraft(courseId, 0);
        when(authoring.create(any(), any())).thenReturn(created);
        assertThat(controller.create(identity, new CourseAuthoringService.CreateRequest("课程", "介绍"))).isEqualTo(created);
        when(authoring.listMine(any(), any(), eq(1), eq(20))).thenReturn(new CourseViews.CourseAuthoringPage(List.of(),
                1, 20, 0));
        assertThat(controller.listMine(identity, null, null, null).total()).isZero();
        var admin = new SessionAccess.Identity(UUID.randomUUID(), AccessLevel.ADMIN);
        when(authoring.listAll(eq(CourseWebSupport.actor(admin)), eq("课"), eq(2), eq(10)))
                .thenReturn(new CourseViews.AdminCoursePage(List.of(), 2, 10, 0));
        assertThat(controller.listAll(admin, "课", 2, 10).page()).isEqualTo(2);
        when(authoring.getDraft(any(), eq(courseId))).thenReturn(null);
        assertThat(controller.getDraft(identity, courseId)).isNull();
        when(authoring.saveMetadata(any(), eq(courseId), any())).thenReturn(new CourseViews.DraftRevision(2));
        assertThat(controller.saveMetadata(identity, courseId,
                new CourseAuthoringService.MetadataRequest("n", "i", 1)).draftRevision()).isEqualTo(2);
        when(authoring.createDraftMaterial(any(), eq(courseId), any(), any())).thenReturn(null);
        assertThat(controller.createDraftMaterial(identity, courseId, "00000000-0000-4000-8000-000000000001",
                new CourseAuthoringService.DraftMaterialRequest("m", "note", null))).isNull();
        assertThatThrownBy(() -> controller.createDraftMaterial(identity, courseId, "bad", null))
                .isInstanceOfSatisfying(ApiFailure.class,
                        failure -> assertThat(failure.code()).isEqualTo("INVALID_REQUEST"));
        when(authoring.saveStructure(any(), eq(courseId), any())).thenReturn(null);
        assertThat(controller.saveStructure(identity, courseId,
                new CourseAuthoringService.StructureRequest(2, List.of()))).isNull();
        when(authoring.saveBindings(any(), eq(courseId), any())).thenReturn(null);
        assertThat(controller.saveBindings(identity, courseId,
                new CourseAuthoringService.BindingsRequest(3, List.of()))).isNull();
        when(authoring.getDraftSectionBody(any(), eq(courseId), any())).thenReturn(null);
        assertThat(controller.getBody(identity, courseId, UUID.randomUUID())).isNull();
        when(authoring.saveSectionBody(any(), eq(courseId), any(), any())).thenReturn(null);
        assertThat(controller.saveBody(identity, courseId, UUID.randomUUID(),
                new CourseAuthoringService.BodyRequest(4, "", List.of()))).isNull();
        when(authoring.getTaxonomy(any(), eq(courseId))).thenReturn(null);
        assertThat(controller.getTaxonomy(identity, courseId)).isNull();
        when(authoring.saveTaxonomy(any(), eq(courseId), any())).thenReturn(null);
        assertThat(controller.saveTaxonomy(identity, courseId, null)).isNull();
        when(authoring.listTaxonomy("tag", null, 1, 20)).thenReturn(null);
        assertThat(controller.listTaxonomy("tag", null, null, null)).isNull();
        assertThatThrownBy(() -> controller.listTaxonomy("bad", null, null, null))
                .isInstanceOfSatisfying(ApiFailure.class,
                        failure -> assertThat(failure.code()).isEqualTo("INVALID_REQUEST"));
        when(authoring.changeMaintainers(any(), eq(courseId), any())).thenReturn(null);
        assertThat(controller.changeMaintainers(identity, courseId,
                new CourseAuthoringService.MaintainerRequest(List.of(), List.of()))).isNull();
        when(reviews.snapshots(any(), eq(courseId), eq(1), eq(20))).thenReturn(null);
        assertThat(controller.snapshots(identity, courseId, null, null)).isNull();
        when(reviews.snapshotDetails(any(), eq(courseId), any())).thenReturn(null);
        assertThat(controller.snapshot(identity, courseId, UUID.randomUUID())).isNull();
        assertThatThrownBy(() -> controller.listMine(identity, null, 0, null))
                .isInstanceOfSatisfying(ApiFailure.class,
                        failure -> assertThat(failure.code()).isEqualTo("INVALID_REQUEST"));
        assertThatThrownBy(() -> controller.listMine(identity, null, 1, 101))
                .isInstanceOfSatisfying(ApiFailure.class,
                        failure -> assertThat(failure.code()).isEqualTo("INVALID_REQUEST"));
    }

    @Test
    void reviewQueueAcceptsPracticeOnlyFilter() throws Exception {
        var mvc = MockMvcBuilders.standaloneSetup(new CourseReviewController(reviews, authoring, limits)).build();
        when(reviews.queue("PRACTICE_UPDATE", "OPEN", 1, 20))
                .thenReturn(new CourseViews.ReviewQueuePage(List.of(), 1, 20, 0));
        mvc.perform(get("/api/v1/admin/course-review-requests")
                        .param("type", "PRACTICE_UPDATE").param("status", "OPEN"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.total").value(0));
        verify(reviews).queue("PRACTICE_UPDATE", "OPEN", 1, 20);
    }

    @Test
    void repeatedMistakeRemovalReturnsTheRequestedIdForTheCaller() throws Exception {
        var notebook = mock(MistakeNotebook.class);
        var mvc = MockMvcBuilders.standaloneSetup(new MistakeController(notebook, limits)).build();
        UUID mistakeId = UUID.randomUUID();
        for (int i = 0; i < 2; i++) {
            mvc.perform(delete("/api/v1/me/mistakes/{mistakeId}", mistakeId)
                            .requestAttr(ApiAccess.IDENTITY, identity))
                    .andExpect(status().isOk())
                    .andExpect(jsonPath("$.mistakeId").value(mistakeId.toString()));
        }
        verify(notebook, times(2)).remove(identity.accountId(), mistakeId);
    }

    @Test
    void reviewControllerDelegatesAllEndpointsAndValidatesKind() {
        var controller = new CourseReviewController(reviews, authoring, limits);
        when(reviews.submit(any(), eq(courseId), any())).thenReturn(null);
        assertThat(controller.submit(identity, courseId,
                new CourseReviewService.Submission("FIRST_PUBLISH", 1, null))).isNull();
        when(reviews.submitOffline(any(), eq(courseId), any())).thenReturn(null);
        assertThat(controller.submitOffline(identity, courseId,
                new CourseReviewService.OfflineSubmission("原因"))).isNull();
        when(reviews.decide(any(), any(), any())).thenReturn(null);
        assertThat(controller.decide(identity, UUID.randomUUID(),
                new CourseReviewService.Decision("APPROVE", null, null, false, null))).isNull();
        when(reviews.withdraw(any(), any())).thenReturn(null);
        assertThat(controller.withdraw(identity, UUID.randomUUID())).isNull();
        when(reviews.queue(null, null, 1, 20)).thenReturn(null);
        assertThat(controller.queue(null, null, null, null)).isNull();
        when(reviews.detail(UUID.fromString("00000000-0000-4000-8000-000000000001"))).thenReturn(null);
        assertThat(controller.detail(UUID.fromString("00000000-0000-4000-8000-000000000001"))).isNull();
        when(reviews.retry(any(), any(), any())).thenReturn(
                new CourseViews.PublicationRetryAccepted(UUID.randomUUID(), 1, 2));
        ResponseEntity<CourseViews.PublicationRetryAccepted> retry =
                controller.retry(identity, UUID.randomUUID(), "key");
        assertThat(retry.getStatusCode()).isEqualTo(HttpStatus.ACCEPTED);
        assertThat(retry.getBody().attempt()).isEqualTo(2);
        when(authoring.manageDirectory(any(), eq("category"), any(), any())).thenReturn(null);
        assertThat(controller.manageTaxonomy(identity, UUID.randomUUID(), "category",
                new CourseAuthoringService.AdminDirectoryRequest(1, false, 2))).isNull();
        assertThatThrownBy(() -> controller.manageTaxonomy(identity, UUID.randomUUID(), "bad",
                new CourseAuthoringService.AdminDirectoryRequest(1, false, 2)))
                .isInstanceOfSatisfying(ApiFailure.class,
                        failure -> assertThat(failure.code()).isEqualTo("INVALID_REQUEST"));
    }

    @Test
    void maintenanceControllerDelegatesAllEndpoints() {
        var controller = new CourseMaintenanceController(maintenance, limits);
        UUID itemId = UUID.randomUUID();
        when(maintenance.list(any(), any(), any(), eq(1), eq(20))).thenReturn(null);
        assertThat(controller.list(identity, null, null, null, null)).isNull();
        when(maintenance.get(any(), eq(itemId))).thenReturn(null);
        assertThat(controller.get(identity, itemId)).isNull();
        var action = new CourseMaintenanceService.ActionInput("CLAIM", 1, null, null, null, null);
        when(maintenance.act(any(), eq(itemId), eq("idem-key"), any())).thenReturn(null);
        assertThat(controller.act(identity, itemId, "idem-key", action)).isNull();
        verify(maintenance).act(any(), eq(itemId), eq("idem-key"), any());
        when(maintenance.history(any(), eq(itemId), eq(1), eq(20))).thenReturn(null);
        assertThat(controller.history(identity, itemId, null, null)).isNull();
    }

    @Test
    void maintenanceControllerRequiresIdempotencyKeyHeaderAndForwardsIt() throws Exception {
        var controller = new CourseMaintenanceController(maintenance, limits);
        var mvc = MockMvcBuilders.standaloneSetup(controller)
                .setControllerAdvice(new CourseErrorAdvice(), new ApiErrorAdvice()).build();
        UUID itemId = UUID.randomUUID();
        String body = "{\"action\":\"CLAIM\",\"expectedRevision\":1}";
        mvc.perform(post("/api/v1/maintenance-items/{itemId}/actions", itemId)
                        .requestAttr(ApiAccess.IDENTITY, identity)
                        .requestAttr(RequestCorrelation.ATTRIBUTE, "trace")
                        .contentType(MediaType.APPLICATION_JSON).content(body))
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.code").value("INVALID_REQUEST"));
        var action = new CourseMaintenanceService.ActionInput("CLAIM", 1, null, null, null, null);
        when(maintenance.act(any(), eq(itemId), eq("header-key"),
                any(CourseMaintenanceService.ActionInput.class))).thenReturn(null);
        mvc.perform(post("/api/v1/maintenance-items/{itemId}/actions", itemId)
                        .requestAttr(ApiAccess.IDENTITY, identity)
                        .requestAttr(RequestCorrelation.ATTRIBUTE, "trace")
                        .header("Idempotency-Key", "header-key")
                        .contentType(MediaType.APPLICATION_JSON).content(body))
                .andExpect(status().isOk());
        verify(maintenance).act(any(), eq(itemId), eq("header-key"), eq(action));
    }

    @Test
    void readControllerHandlesNormalAndValidateOnlyResponses() {
        var controller = new CourseReadController(reads, limits);
        when(reads.getCourse(eq(courseId), eq(1), eq(20), eq(null), eq(null), eq(null))).thenReturn(null);
        assertThat(controller.getCourse(courseId, null, null, null, null, null)).isNull();
        when(reads.getToc(courseId)).thenReturn(null);
        assertThat(controller.getToc(courseId)).isNull();
        UUID sectionId = UUID.randomUUID();
        var body = new CourseViews.SectionBody(courseId, UUID.randomUUID(), sectionId, "节", "章", "正文",
                List.of(), 10, null, null, false);
        when(reads.getSection(courseId, sectionId, null, null, false)).thenReturn(body);
        ResponseEntity<Object> normal = controller.getSection(courseId, sectionId, null, null, false);
        assertThat(normal.getStatusCode()).isEqualTo(HttpStatus.OK);
        assertThat(normal.getBody()).isEqualTo(body);
        assertThat(normal.getHeaders().getCacheControl()).contains("private");
        when(reads.getSection(courseId, sectionId, UUID.randomUUID(), null, true)).thenReturn(null);
        ResponseEntity<Object> validated = controller.getSection(courseId, sectionId, UUID.randomUUID(), null, true);
        assertThat(validated.getStatusCode()).isEqualTo(HttpStatus.NO_CONTENT);
        assertThat(validated.getBody()).isNull();
        assertThat(validated.getHeaders().getCacheControl()).contains("no-store");
    }

    @Test
    void webSupportMapsIdentityAndPagination() {
        assertThat(CourseWebSupport.actor(identity).admin()).isFalse();
        assertThat(CourseWebSupport.actor(identity).role()).isEqualTo("TEACHER");
        var admin = new SessionAccess.Identity(UUID.randomUUID(), AccessLevel.ADMIN);
        assertThat(CourseWebSupport.actor(admin).admin()).isTrue();
        assertThat(CourseWebSupport.page(null)).isEqualTo(1);
        assertThat(CourseWebSupport.size(limits, null)).isEqualTo(20);
        assertThatThrownBy(() -> CourseWebSupport.page(-1))
                .isInstanceOfSatisfying(ApiFailure.class,
                        failure -> assertThat(failure.code()).isEqualTo("INVALID_REQUEST"));
    }

    @Test
    void accountNamesAdapterMapsDisplayNamesEligibilityAndFailures() {
        AccountSessionIdentity identityPort = mock(AccountSessionIdentity.class);
        var adapter = new CourseAccountNamesAdapter(identityPort);
        UUID id = UUID.randomUUID();
        AccountSessionIdentity.AccountIdentity teacher = new AccountSessionIdentity.AccountIdentity(id,
                "teacher@example.test", "教师", AccountSessionIdentity.Role.TEACHER,
                AccountSessionIdentity.TeacherQualificationStatus.APPROVED,
                AccountSessionIdentity.AccountStatus.ENABLED, AccessLevel.TEACHER, 1, 1);
        when(identityPort.findIdentity(id)).thenReturn(Optional.of(teacher));
        assertThat(adapter.displayNames(List.of(id))).containsEntry(id, "教师");
        assertThat(adapter.maintainerContacts(List.of(id))).containsEntry(id,
                new CourseViews.MaintainerContact(id, "教师", "teacher@example.test"));
        assertThat(adapter.eligibleMaintainer(id)).isTrue();
        assertThat(adapter.transferCandidates(List.of(id, UUID.randomUUID())))
                .singleElement().satisfies(candidate -> {
                    assertThat(candidate.accountId()).isEqualTo(id);
                    assertThat(candidate.email()).isEqualTo("teacher@example.test");
                });
        assertThat(adapter.administrator(id)).isFalse();
        AccountSessionIdentity.AccountIdentity admin = new AccountSessionIdentity.AccountIdentity(id,
                "admin@example.test", "管理员", AccountSessionIdentity.Role.ADMIN,
                AccountSessionIdentity.TeacherQualificationStatus.APPROVED,
                AccountSessionIdentity.AccountStatus.ENABLED, AccessLevel.ADMIN, 1, 1);
        when(identityPort.findIdentity(id)).thenReturn(Optional.of(admin));
        assertThat(adapter.administrator(id)).isTrue();
        when(identityPort.findIdentity(id)).thenReturn(Optional.of(new AccountSessionIdentity.AccountIdentity(id,
                "disabled@example.test", "停用", AccountSessionIdentity.Role.TEACHER,
                AccountSessionIdentity.TeacherQualificationStatus.APPROVED,
                AccountSessionIdentity.AccountStatus.DISABLED, AccessLevel.TEACHER, 1, 1)));
        assertThat(adapter.eligibleMaintainer(id)).isFalse();
        assertThat(adapter.transferCandidates(List.of(id))).isEmpty();
        assertThat(adapter.maintainerContacts(List.of(id)).get(id).email()).isEqualTo("disabled@example.test");
        when(identityPort.findIdentity(id)).thenThrow(new AccountSessionIdentity.Unavailable(null));
        assertThatThrownBy(() -> adapter.displayNames(List.of(id)))
                .isInstanceOfSatisfying(CourseFailure.class,
                        failure -> assertThat(failure.code()).isEqualTo("DEPENDENCY_UNAVAILABLE"));
        assertThatThrownBy(() -> adapter.eligibleMaintainer(id))
                .isInstanceOfSatisfying(CourseFailure.class,
                        failure -> assertThat(failure.code()).isEqualTo("DEPENDENCY_UNAVAILABLE"));
        assertThatThrownBy(() -> adapter.administrator(id))
                .isInstanceOfSatisfying(CourseFailure.class,
                        failure -> assertThat(failure.code()).isEqualTo("DEPENDENCY_UNAVAILABLE"));
    }

    @Test
    void errorAdviceMapsDomainAndDataAccessFailures() {
        var advice = new CourseErrorAdvice();
        org.springframework.web.context.request.WebRequest request =
                mock(org.springframework.web.context.request.WebRequest.class);
        when(request.getAttribute(eq(RequestCorrelation.ATTRIBUTE), eq(RequestAttributes.SCOPE_REQUEST)))
                .thenReturn("trace");
        ResponseEntity<ApiErrorAdvice.ErrorBody> failure = advice.courseFailure(
                CourseFailure.badRequest("BAD", "bad"), request);
        assertThat(failure.getStatusCode().value()).isEqualTo(400);
        assertThat(failure.getBody().code()).isEqualTo("BAD");
        assertThat(failure.getBody().traceId()).isEqualTo("trace");
        ResponseEntity<ApiErrorAdvice.ErrorBody> data = advice.dataAccess(request);
        assertThat(data.getStatusCode().value()).isEqualTo(503);
        assertThat(data.getBody().code()).isEqualTo("DEPENDENCY_UNAVAILABLE");
    }


}
