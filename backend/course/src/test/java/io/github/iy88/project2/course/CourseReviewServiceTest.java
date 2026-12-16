package io.github.iy88.project2.course;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

import java.util.List;
import java.util.Optional;
import java.util.UUID;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.ObjectProvider;

class CourseReviewServiceTest {
    private final CourseRepository repo = mock(CourseRepository.class);
    private final CourseReviewService service = new CourseReviewService(repo, provider(null), provider(null),
            provider(null));
    private final CourseSupport.Actor teacher = new CourseSupport.Actor(UUID.randomUUID(), "TEACHER", false);
    private final CourseSupport.Actor admin = new CourseSupport.Actor(UUID.randomUUID(), "ADMIN", true);

    @SuppressWarnings("unchecked")
    private static <T> ObjectProvider<T> provider(T value) {
        ObjectProvider<T> provider = mock(ObjectProvider.class);
        when(provider.getIfAvailable()).thenReturn(value);
        return provider;
    }

    @Test
    void submitRejectsExistingOpenRequest() {
        UUID courseId = UUID.randomUUID();
        CourseEntity course = new CourseEntity();
        course.id = courseId;
        course.draftRevision = 2;
        CourseReviewRequestEntity open = new CourseReviewRequestEntity();
        open.id = UUID.randomUUID();
        when(repo.course(courseId, false)).thenReturn(Optional.of(course));
        when(repo.isMaintainer(courseId, teacher.accountId())).thenReturn(true);
        when(repo.openRequest(courseId)).thenReturn(Optional.of(open));
        assertThatThrownBy(() -> service.submit(teacher, courseId,
                new CourseReviewService.Submission("FIRST_PUBLISH", 2, null)))
                .isInstanceOfSatisfying(CourseFailure.class, failure -> {
                    assertThat(failure.code()).isEqualTo("REVIEW_REQUEST_EXISTS");
                    assertThat(failure.details()).containsEntry("requestId", open.id);
                });
    }

    @Test
    void approvePublishWithStaleRevisionKeepsRequestOpen() {
        UUID requestId = UUID.randomUUID();
        UUID courseId = UUID.randomUUID();
        CourseReviewRequestEntity request = new CourseReviewRequestEntity();
        request.id = requestId;
        request.courseId = courseId;
        request.type = "UPDATE_PUBLISH";
        request.status = "OPEN";
        request.targetRevision = 1;
        request.applicantId = teacher.accountId();
        request.submittedAt = java.time.Instant.now();
        CourseEntity course = new CourseEntity();
        course.id = courseId;
        course.draftRevision = 2;
        course.currentPublishedContentId = UUID.randomUUID();
        when(repo.request(requestId, true)).thenReturn(Optional.of(request));
        when(repo.course(courseId, true)).thenReturn(Optional.of(course));
        assertThatThrownBy(() -> service.decide(admin, requestId,
                new CourseReviewService.Decision("APPROVE", null, null, false, null)))
                .isInstanceOfSatisfying(CourseFailure.class,
                        failure -> assertThat(failure.code()).isEqualTo("DRAFT_REVISION_STALE"));
        assertThat(request.status).isEqualTo("OPEN");
    }

    @Test
    void approveOfflineClearsPointerAndWritesSnapshot() {
        UUID requestId = UUID.randomUUID();
        UUID courseId = UUID.randomUUID();
        UUID publishedContentId = UUID.randomUUID();
        CourseReviewRequestEntity request = new CourseReviewRequestEntity();
        request.id = requestId;
        request.courseId = courseId;
        request.type = "OFFLINE";
        request.status = "OPEN";
        request.targetRevision = 4;
        request.applicantId = teacher.accountId();
        request.submittedAt = java.time.Instant.now();
        CourseEntity course = new CourseEntity();
        course.id = courseId;
        course.draftRevision = 4;
        course.currentPublishedContentId = publishedContentId;
        course.publicationEpoch = 3;
        when(repo.request(requestId, true)).thenReturn(Optional.of(request));
        when(repo.course(courseId, true)).thenReturn(Optional.of(course));
        when(repo.bindings(publishedContentId)).thenReturn(List.of());
        when(repo.maintenanceItemByRequest(requestId)).thenReturn(Optional.empty());
        CourseViews.ReviewRequestView view = service.decide(admin, requestId,
                new CourseReviewService.Decision("APPROVE", null, null, false, null));
        assertThat(view.status()).isEqualTo("APPROVED");
        assertThat(view.snapshotId()).isNotNull();
        assertThat(course.currentPublishedContentId).isNull();
        assertThat(course.publicationEpoch).isEqualTo(4);
        assertThat(course.publicationStatus).isEqualTo("OFFLINE");
    }

    @Test
    void rejectRequiringModificationNeedsRequirement() {
        UUID requestId = UUID.randomUUID();
        CourseReviewRequestEntity request = new CourseReviewRequestEntity();
        request.id = requestId;
        request.courseId = UUID.randomUUID();
        request.type = "FIRST_PUBLISH";
        request.status = "OPEN";
        request.targetRevision = 1;
        request.applicantId = teacher.accountId();
        when(repo.request(requestId, true)).thenReturn(Optional.of(request));
        assertThatThrownBy(() -> service.decide(admin, requestId,
                new CourseReviewService.Decision("REJECT", null, "理由", true, " ")))
                .isInstanceOfSatisfying(CourseFailure.class,
                        failure -> assertThat(failure.code()).isEqualTo("MODIFICATION_REQUIREMENT_REQUIRED"));
        assertThat(request.status).isEqualTo("OPEN");
    }

    @Test
    void rejectWithModificationCreatesMaintenanceItem() {
        UUID requestId = UUID.randomUUID();
        UUID courseId = UUID.randomUUID();
        UUID adminId = admin.accountId();
        CourseReviewRequestEntity request = new CourseReviewRequestEntity();
        request.id = requestId;
        request.courseId = courseId;
        request.type = "FIRST_PUBLISH";
        request.status = "OPEN";
        request.targetRevision = 1;
        request.applicantId = teacher.accountId();
        CourseMaintainerEntity maintainer = new CourseMaintainerEntity();
        maintainer.id = UUID.randomUUID();
        maintainer.accountId = teacher.accountId();
        maintainer.courseId = courseId;
        when(repo.request(requestId, true)).thenReturn(Optional.of(request));
        when(repo.maintainers(courseId)).thenReturn(List.of(maintainer));
        java.util.concurrent.atomic.AtomicReference<CourseMaintenanceItemEntity> saved =
                new java.util.concurrent.atomic.AtomicReference<>();
        org.mockito.Mockito.doAnswer(call -> {
            if (call.getArgument(0) instanceof CourseMaintenanceItemEntity item) {
                saved.set(item);
            }
            return null;
        }).when(repo).persist(org.mockito.ArgumentMatchers.any());
        when(repo.maintenanceItemByRequest(requestId)).thenAnswer(call -> Optional.ofNullable(saved.get()));
        CourseViews.ReviewRequestView view = service.decide(admin, requestId,
                new CourseReviewService.Decision("REJECT", null, "需要修改", true, "请补充资料"));
        assertThat(view.status()).isEqualTo("REJECTED");
        assertThat(view.requireModification()).isTrue();
        assertThat(view.maintenanceItemId()).isNotNull();
        assertThat(view.handoff().requirement()).isEqualTo("请补充资料");
        assertThat(adminId).isNotNull();
    }

    @Test
    void detailReportsCurrentPublicationPrecheckState() {
        UUID requestId = UUID.randomUUID();
        UUID candidateId = UUID.randomUUID();
        CourseReviewRequestEntity request = new CourseReviewRequestEntity();
        request.id = requestId;
        request.courseId = UUID.randomUUID();
        request.type = "UPDATE_PUBLISH";
        request.status = "APPROVED";
        request.targetRevision = 2;
        request.applicantId = teacher.accountId();
        request.publicationContentId = candidateId;
        CoursePublicationEntity publication = new CoursePublicationEntity();
        publication.contentId = candidateId;
        publication.status = "FAILED";
        publication.failureCode = "INDEX_FAILED";
        when(repo.request(requestId, false)).thenReturn(Optional.of(request));
        when(repo.publication(candidateId)).thenReturn(Optional.of(publication));
        when(repo.latestSnapshot(request.courseId)).thenReturn(Optional.empty());
        List<CourseViews.Precheck> failedPrechecks = service.detail(requestId).request().precheck();
        assertThat(failedPrechecks)
                .extracting(CourseViews.Precheck::code)
                .contains("PUBLICATION_FAILED", "BINDING_MATERIAL_CHECK_DEFERRED");
        assertThat(failedPrechecks).allSatisfy(precheck -> {
            assertThat(precheck.message()).isNotBlank().doesNotContain("INDEX_FAILED");
            if ("PUBLICATION_FAILED".equals(precheck.code())) {
                assertThat(precheck.failureCode()).isEqualTo("INDEX_FAILED");
            } else {
                assertThat(precheck.failureCode()).isNull();
            }
        });
        for (String status : List.of("PENDING", "SUPERSEDED", "FAILED")) {
            publication.status = status;
            if ("FAILED".equals(status)) {
                publication.failureCode = null;
            }
            List<CourseViews.Precheck> checks = service.detail(requestId).request().precheck();
            assertThat(checks).extracting(CourseViews.Precheck::code).contains("PUBLICATION_" + status);
            assertThat(checks).allSatisfy(precheck -> {
                assertThat(precheck.failureCode()).isNull();
                assertThat(precheck.message()).isNotBlank().doesNotContain("INDEX_FAILED", "null");
            });
        }
    }

    @Test
    void retryRejectsNonAdminAndRequiresFailedCandidate() {
        UUID contentId = UUID.randomUUID();
        CoursePublicationEntity publication = new CoursePublicationEntity();
        publication.contentId = contentId;
        publication.courseId = UUID.randomUUID();
        publication.status = "FAILED";
        publication.publicationEpoch = 0;
        CourseEntity course = new CourseEntity();
        course.id = publication.courseId;
        course.publicationEpoch = 0;
        when(repo.publication(contentId)).thenReturn(Optional.of(publication));
        when(repo.course(publication.courseId, true)).thenReturn(Optional.of(course));
        assertThatThrownBy(() -> service.retry(teacher, contentId, "key"))
                .isInstanceOfSatisfying(CourseFailure.class, failure -> assertThat(failure.status()).isEqualTo(403));
        publication.status = "PENDING";
        assertThatThrownBy(() -> service.retry(admin, contentId, "key"))
                .isInstanceOfSatisfying(CourseFailure.class,
                        failure -> assertThat(failure.code()).isEqualTo("CANDIDATE_NOT_RETRYABLE"));
    }

    @Test
    void withdrawOnlyApplicantAndOnlyOpen() {
        UUID requestId = UUID.randomUUID();
        CourseReviewRequestEntity request = new CourseReviewRequestEntity();
        request.id = requestId;
        request.courseId = UUID.randomUUID();
        request.type = "FIRST_PUBLISH";
        request.status = "OPEN";
        request.targetRevision = 1;
        request.applicantId = teacher.accountId();
        when(repo.request(requestId, true)).thenReturn(Optional.of(request));
        CourseSupport.Actor other = new CourseSupport.Actor(UUID.randomUUID(), "TEACHER", false);
        assertThatThrownBy(() -> service.withdraw(other, requestId))
                .isInstanceOfSatisfying(CourseFailure.class, failure -> assertThat(failure.status()).isEqualTo(403));
        CourseViews.ReviewRequestView view = service.withdraw(teacher, requestId);
        assertThat(view.status()).isEqualTo("WITHDRAWN");
        assertThatThrownBy(() -> service.withdraw(teacher, requestId))
                .isInstanceOfSatisfying(CourseFailure.class,
                        failure -> assertThat(failure.code()).isEqualTo("REVIEW_REQUEST_CLOSED"));
    }
}
