package io.github.iy88.project2.course;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.atLeastOnce;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

import io.github.iy88.project2.contracts.course.MaterialPorts;
import io.github.iy88.project2.contracts.course.PublicationPort;
import java.time.Instant;
import java.util.List;
import java.util.Optional;
import java.util.UUID;
import org.junit.jupiter.api.Test;
import org.mockito.ArgumentCaptor;

class CourseReviewServiceTest {
    private final CourseRepository repo = mock(CourseRepository.class);
    private final CourseIndexOutbox indexOutbox = mock(CourseIndexOutbox.class);
    private final CourseReviewService service = CourseTestSupport.reviews(repo, CourseTestSupport.accountNames(),
            mock(MaterialPorts.class), mock(PublicationPort.class), indexOutbox);
    private final CourseSupport.Actor teacher = new CourseSupport.Actor(UUID.randomUUID(), "TEACHER", false);
    private final CourseSupport.Actor admin = new CourseSupport.Actor(UUID.randomUUID(), "ADMIN", true);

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
    void submitFreezesCoverReferenceIntoTheCandidate() {
        UUID courseId = UUID.randomUUID();
        UUID draftId = UUID.randomUUID();
        CourseEntity course = new CourseEntity();
        course.id = courseId;
        course.draftRevision = 1;
        CourseContentEntity draft = new CourseContentEntity();
        draft.id = draftId;
        draft.courseId = courseId;
        draft.kind = "DRAFT";
        draft.revision = 0;
        draft.name = "带封面课程";
        draft.intro = "简介";
        draft.coverObjectKey = "test/course-cover/course/upload.jpg";
        draft.coverMediaType = "image/jpeg";
        when(repo.course(courseId, false)).thenReturn(Optional.of(course));
        when(repo.isMaintainer(courseId, teacher.accountId())).thenReturn(true);
        when(repo.openRequest(courseId)).thenReturn(Optional.empty());
        when(repo.draftContent(courseId)).thenReturn(Optional.of(draft));
        when(repo.chapters(draftId)).thenReturn(List.of());
        when(repo.sections(draftId)).thenReturn(List.of());
        when(repo.bindings(draftId)).thenReturn(List.of());
        when(repo.references(draftId)).thenReturn(List.of());
        when(repo.contentTags(draftId)).thenReturn(List.of());
        when(repo.categoryRenames(draftId)).thenReturn(List.of());
        when(repo.tagRenames(draftId)).thenReturn(List.of());

        service.submit(teacher, courseId, new CourseReviewService.Submission("FIRST_PUBLISH", 1, "待审"));

        ArgumentCaptor<Object> persisted = ArgumentCaptor.forClass(Object.class);
        verify(repo, atLeastOnce()).persist(persisted.capture());
        CourseContentEntity candidate = persisted.getAllValues().stream()
                .filter(CourseContentEntity.class::isInstance)
                .map(CourseContentEntity.class::cast)
                .filter(value -> !value.id.equals(draftId)).findFirst().orElseThrow();
        assertThat(candidate.coverObjectKey).isEqualTo(draft.coverObjectKey);
        assertThat(candidate.coverMediaType).isEqualTo("image/jpeg");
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
    void approvalWritesTheCourseSearchIntentToOutbox() {
        UUID requestId = UUID.randomUUID();
        UUID courseId = UUID.randomUUID();
        UUID draftId = UUID.randomUUID();
        CourseReviewRequestEntity request = new CourseReviewRequestEntity();
        request.id = requestId;
        request.courseId = courseId;
        request.type = "FIRST_PUBLISH";
        request.status = "OPEN";
        request.targetRevision = 1;
        request.applicantId = teacher.accountId();
        request.candidateContentId = draftId;
        CourseEntity course = new CourseEntity();
        course.id = courseId;
        course.draftRevision = 1;
        course.publicationEpoch = 2;
        CourseContentEntity candidate = new CourseContentEntity();
        candidate.id = draftId;
        candidate.courseId = courseId;
        candidate.kind = "PUBLISHED";
        candidate.revision = 1;
        candidate.name = "课程";
        candidate.intro = "介绍";
        when(repo.request(requestId, true)).thenReturn(Optional.of(request));
        when(repo.course(courseId, true)).thenReturn(Optional.of(course));
        when(repo.content(draftId)).thenReturn(Optional.of(candidate));
        when(repo.maintenanceItemByRequest(requestId)).thenReturn(Optional.empty());
        var approval = CourseTestSupport.reviews(repo, CourseTestSupport.accountNames(), mock(MaterialPorts.class),
                mock(PublicationPort.class), indexOutbox);

        approval.decide(admin, requestId, new CourseReviewService.Decision("APPROVE", null, null, false, null));

        ArgumentCaptor<Object> persisted = ArgumentCaptor.forClass(Object.class);
        verify(repo, atLeastOnce()).persist(persisted.capture());
        CoursePublicationEntity publication = persisted.getAllValues().stream()
                .filter(CoursePublicationEntity.class::isInstance)
                .map(CoursePublicationEntity.class::cast).findFirst().orElseThrow();
        ArgumentCaptor<PublicationPort.Intent> intent = ArgumentCaptor.forClass(PublicationPort.Intent.class);
        verify(indexOutbox).recordIntent(intent.capture(), any(Instant.class));
        assertThat(publication.status).isEqualTo("PENDING");
        assertThat(publication.publicationEpoch).isEqualTo(2);
        assertThat(publication.expectedPublishedContentId).isNull();
        assertThat(publication.inputDigest).isEqualTo(intent.getValue().candidate().inputDigest());
        assertThat(intent.getValue().candidate().subjectId()).isEqualTo(courseId);
        assertThat(intent.getValue().candidate().candidateId()).isEqualTo(publication.contentId);
        assertThat(intent.getValue().candidate().publicationEpoch()).isEqualTo(2);
        assertThat(intent.getValue().expectedPublishedContentId()).isNull();
    }

    @Test
    void offlineRetiresThePublishedScopeAndSupersedesPendingCandidates() {
        UUID requestId = UUID.randomUUID();
        UUID courseId = UUID.randomUUID();
        UUID publishedId = UUID.randomUUID();
        CourseReviewRequestEntity request = new CourseReviewRequestEntity();
        request.id = requestId;
        request.courseId = courseId;
        request.type = "OFFLINE";
        request.status = "OPEN";
        request.targetRevision = 1;
        request.applicantId = teacher.accountId();
        CourseEntity course = new CourseEntity();
        course.id = courseId;
        course.currentPublishedContentId = publishedId;
        course.publicationEpoch = 4;
        CoursePublicationEntity published = new CoursePublicationEntity();
        published.contentId = publishedId;
        published.courseId = courseId;
        published.publicationEpoch = 3;
        published.status = "VERIFIED";
        published.inputDigest = "sha256:published";
        published.indexScope = "scope-published";
        CoursePublicationEntity pending = new CoursePublicationEntity();
        pending.contentId = UUID.randomUUID();
        pending.courseId = courseId;
        pending.status = "PENDING";
        pending.updatedAt = Instant.EPOCH;
        when(repo.request(requestId, true)).thenReturn(Optional.of(request));
        when(repo.course(courseId, true)).thenReturn(Optional.of(course));
        when(repo.publications(courseId)).thenReturn(List.of(published, pending));
        when(repo.publication(publishedId)).thenReturn(Optional.of(published));
        when(repo.bindings(publishedId)).thenReturn(List.of());
        when(repo.maintenanceItemByRequest(requestId)).thenReturn(Optional.empty());
        PublicationPort searchPort = mock(PublicationPort.class);
        var offline = CourseTestSupport.reviews(repo, CourseTestSupport.accountNames(), mock(MaterialPorts.class),
                searchPort, indexOutbox);

        offline.decide(admin, requestId, new CourseReviewService.Decision("APPROVE", null, null, false, null));

        assertThat(pending.status).isEqualTo("SUPERSEDED");
        assertThat(published.status).isEqualTo("VERIFIED");
        assertThat(course.currentPublishedContentId).isNull();
        assertThat(course.publicationEpoch).isEqualTo(5);
        verify(indexOutbox).recordPublishedCleanup(org.mockito.ArgumentMatchers.eq(published), any(Instant.class));
        verify(searchPort).visibilityChanged();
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
        assertThat(view.modificationRequirement()).isEqualTo("请补充资料");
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
        request.candidateContentId = candidateId;
        request.publicationContentId = candidateId;
        CourseContentEntity candidate = new CourseContentEntity();
        candidate.id = candidateId;
        candidate.courseId = request.courseId;
        candidate.kind = "PUBLISHED";
        candidate.revision = 2;
        CoursePublicationEntity publication = new CoursePublicationEntity();
        publication.contentId = candidateId;
        publication.status = "FAILED";
        publication.failureCode = "INDEX_FAILED";
        when(repo.request(requestId, false)).thenReturn(Optional.of(request));
        when(repo.content(candidateId)).thenReturn(Optional.of(candidate));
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
        for (String status : List.of("PENDING", "INVALIDATED", "SUPERSEDED", "FAILED")) {
            publication.status = status;
            if ("FAILED".equals(status) || "INVALIDATED".equals(status)) {
                publication.failureCode = null;
            }
            List<CourseViews.Precheck> checks = service.detail(requestId).request().precheck();
            assertThat(checks).extracting(CourseViews.Precheck::code).contains("PUBLICATION_" + status);
            assertThat(checks).allSatisfy(precheck -> {
                assertThat(precheck.failureCode()).isNull();
                assertThat(precheck.message()).isNotBlank().doesNotContain("INDEX_FAILED", "null");
            });
        }
        publication.status = "INVALIDATED";
        publication.failureCode = "BINDING_MATERIAL_NOT_AVAILABLE";
        List<CourseViews.Precheck> invalidated = service.detail(requestId).request().precheck();
        assertThat(invalidated).filteredOn(precheck -> "PUBLICATION_INVALIDATED".equals(precheck.code()))
                .singleElement()
                .satisfies(precheck -> {
                    assertThat(precheck.failureCode()).isEqualTo("BINDING_MATERIAL_NOT_AVAILABLE");
                    assertThat(precheck.message()).isNotBlank().doesNotContain("BINDING_MATERIAL_NOT_AVAILABLE");
                });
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
        publication.status = "INVALIDATED";
        assertThatThrownBy(() -> service.retry(admin, contentId, "key"))
                .isInstanceOfSatisfying(CourseFailure.class,
                        failure -> assertThat(failure.code()).isEqualTo("CANDIDATE_INVALIDATED"));
    }

    @Test
    void publishReviewRequiresFrozenCandidateForDetailAndApproval() {
        UUID requestId = UUID.randomUUID();
        UUID courseId = UUID.randomUUID();
        CourseReviewRequestEntity request = new CourseReviewRequestEntity();
        request.id = requestId;
        request.courseId = courseId;
        request.type = "FIRST_PUBLISH";
        request.status = "OPEN";
        request.targetRevision = 1;
        request.applicantId = teacher.accountId();
        request.submittedAt = Instant.now();
        when(repo.request(requestId, false)).thenReturn(Optional.of(request));
        assertThatThrownBy(() -> service.detail(requestId))
                .isInstanceOfSatisfying(CourseFailure.class,
                        failure -> assertThat(failure.code()).isEqualTo("REVIEW_CANDIDATE_MISSING"));
        CourseEntity course = new CourseEntity();
        course.id = courseId;
        course.draftRevision = 1;
        when(repo.request(requestId, true)).thenReturn(Optional.of(request));
        when(repo.course(courseId, true)).thenReturn(Optional.of(course));
        assertThatThrownBy(() -> service.decide(admin, requestId,
                new CourseReviewService.Decision("APPROVE", null, null, false, null)))
                .isInstanceOfSatisfying(CourseFailure.class,
                        failure -> assertThat(failure.code()).isEqualTo("REVIEW_CANDIDATE_MISSING"));
        assertThat(request.status).isEqualTo("OPEN");
    }

    @Test
    void offlineReviewDetailDoesNotRequireFrozenCandidate() {
        UUID requestId = UUID.randomUUID();
        CourseReviewRequestEntity request = new CourseReviewRequestEntity();
        request.id = requestId;
        request.courseId = UUID.randomUUID();
        request.type = "OFFLINE";
        request.status = "OPEN";
        request.targetRevision = 3;
        request.applicantId = teacher.accountId();
        when(repo.request(requestId, false)).thenReturn(Optional.of(request));
        when(repo.latestSnapshot(request.courseId)).thenReturn(Optional.empty());
        var detail = service.detail(requestId);
        assertThat(detail.candidate()).isNull();
        assertThat(detail.taxonomy()).isNull();
        assertThat(detail.request().precheck()).isEmpty();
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
