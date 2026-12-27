package io.github.iy88.project2.course;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyBoolean;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.atLeastOnce;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

import io.github.iy88.project2.contracts.course.MaterialPorts;
import io.github.iy88.project2.contracts.course.PublicationPort;
import java.time.Instant;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.UUID;
import java.util.concurrent.atomic.AtomicReference;
import org.mockito.Mockito;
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
        when(repo.course(eq(courseId), anyBoolean())).thenReturn(Optional.of(course));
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
        when(repo.course(eq(courseId), anyBoolean())).thenReturn(Optional.of(course));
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
    void submitUpdateFreezesLatestPublishedSnapshot() {
        UUID courseId = UUID.randomUUID();
        UUID draftId = UUID.randomUUID();
        CourseEntity course = new CourseEntity();
        course.id = courseId;
        course.draftRevision = 1;
        course.currentPublishedContentId = UUID.randomUUID();
        course.firstPublishedAt = Instant.now();
        CourseContentEntity draft = new CourseContentEntity();
        draft.id = draftId;
        draft.courseId = courseId;
        draft.kind = "DRAFT";
        draft.revision = 0;
        draft.name = "课程";
        draft.intro = "简介";
        CourseSnapshotEntity published = new CourseSnapshotEntity();
        published.id = UUID.randomUUID();
        when(repo.course(eq(courseId), anyBoolean())).thenReturn(Optional.of(course));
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
        when(repo.latestPublishedSnapshot(courseId)).thenReturn(Optional.of(published));
        AtomicReference<CourseReviewRequestEntity> saved = new AtomicReference<>();
        Mockito.doAnswer(call -> {
            if (call.getArgument(0) instanceof CourseReviewRequestEntity request) {
                saved.set(request);
            }
            return null;
        }).when(repo).persist(any());

        service.submit(teacher, courseId, new CourseReviewService.Submission("UPDATE_PUBLISH", 1, "更新"));
        assertThat(saved.get().previousSnapshotId).isEqualTo(published.id);
    }

    @Test
    void firstPublishSubmitKeepsPreviousSnapshotEmpty() {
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
        draft.name = "课程";
        draft.intro = "简介";
        CourseSnapshotEntity published = new CourseSnapshotEntity();
        published.id = UUID.randomUUID();
        when(repo.course(eq(courseId), anyBoolean())).thenReturn(Optional.of(course));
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
        when(repo.latestPublishedSnapshot(courseId)).thenReturn(Optional.of(published));
        AtomicReference<CourseReviewRequestEntity> saved = new AtomicReference<>();
        Mockito.doAnswer(call -> {
            if (call.getArgument(0) instanceof CourseReviewRequestEntity request) {
                saved.set(request);
            }
            return null;
        }).when(repo).persist(any());

        service.submit(teacher, courseId, new CourseReviewService.Submission("FIRST_PUBLISH", 1, "首发"));
        assertThat(saved.get().previousSnapshotId).isNull();
        verify(repo, never()).latestPublishedSnapshot(courseId);
    }

    @Test
    void submitOfflineFreezesCurrentPublishedSnapshot() {
        UUID courseId = UUID.randomUUID();
        CourseEntity course = new CourseEntity();
        course.id = courseId;
        course.currentPublishedContentId = UUID.randomUUID();
        CourseSnapshotEntity published = new CourseSnapshotEntity();
        published.id = UUID.randomUUID();
        when(repo.course(courseId, false)).thenReturn(Optional.of(course));
        when(repo.isMaintainer(courseId, teacher.accountId())).thenReturn(true);
        when(repo.openRequest(courseId)).thenReturn(Optional.empty());
        when(repo.latestPublishedSnapshot(courseId)).thenReturn(Optional.of(published));
        AtomicReference<CourseReviewRequestEntity> saved = new AtomicReference<>();
        Mockito.doAnswer(call -> {
            if (call.getArgument(0) instanceof CourseReviewRequestEntity request) {
                saved.set(request);
            }
            return null;
        }).when(repo).persist(any());

        service.submitOffline(teacher, courseId, new CourseReviewService.OfflineSubmission("维护下线"));
        assertThat(saved.get().type).isEqualTo("OFFLINE");
        assertThat(saved.get().previousSnapshotId).isEqualTo(published.id);
    }

    @Test
    void detailUsesPersistedPreviousSnapshotInsteadOfLatestSnapshot() {
        UUID requestId = UUID.randomUUID();
        UUID courseId = UUID.randomUUID();
        UUID candidateId = UUID.randomUUID();
        UUID previousContentId = UUID.randomUUID();
        UUID previousSnapshotId = UUID.randomUUID();
        CourseReviewRequestEntity request = new CourseReviewRequestEntity();
        request.id = requestId;
        request.courseId = courseId;
        request.type = "UPDATE_PUBLISH";
        request.status = "APPROVED";
        request.targetRevision = 2;
        request.applicantId = teacher.accountId();
        request.candidateContentId = candidateId;
        request.previousSnapshotId = previousSnapshotId;
        CourseEntity course = new CourseEntity();
        course.id = courseId;
        course.name = "课程";
        CourseContentEntity candidate = new CourseContentEntity();
        candidate.id = candidateId;
        candidate.courseId = courseId;
        candidate.kind = "PUBLISHED";
        candidate.revision = 2;
        candidate.name = "新版本";
        candidate.intro = "新简介";
        CourseContentEntity previousContent = new CourseContentEntity();
        previousContent.id = previousContentId;
        previousContent.courseId = courseId;
        previousContent.kind = "PUBLISHED";
        previousContent.revision = 1;
        previousContent.name = "旧版本";
        previousContent.intro = "旧简介";
        CourseSnapshotEntity previousSnapshot = new CourseSnapshotEntity();
        previousSnapshot.id = previousSnapshotId;
        previousSnapshot.courseId = courseId;
        previousSnapshot.event = "FIRST_PUBLISH";
        previousSnapshot.contentId = previousContentId;
        previousSnapshot.publishedFlag = true;
        previousSnapshot.takenAt = Instant.now();
        CourseSnapshotEntity latestSnapshot = new CourseSnapshotEntity();
        latestSnapshot.id = UUID.randomUUID();
        latestSnapshot.courseId = courseId;
        when(repo.request(requestId, false)).thenReturn(Optional.of(request));
        when(repo.course(courseId, false)).thenReturn(Optional.of(course));
        when(repo.snapshot(previousSnapshotId)).thenReturn(Optional.of(previousSnapshot));
        when(repo.latestSnapshot(courseId)).thenReturn(Optional.of(latestSnapshot));
        when(repo.content(candidateId)).thenReturn(Optional.of(candidate));
        when(repo.content(previousContentId)).thenReturn(Optional.of(previousContent));
        when(repo.chapters(any())).thenReturn(List.of());
        when(repo.sections(any())).thenReturn(List.of());
        when(repo.references(any())).thenReturn(List.of());
        when(repo.bindings(any())).thenReturn(List.of());
        when(repo.snapshotBindings(any())).thenReturn(List.of());
        when(repo.contentTags(any())).thenReturn(List.of());
        when(repo.categoryRenames(any())).thenReturn(List.of());
        when(repo.tagRenames(any())).thenReturn(List.of());
        when(repo.reviewMaterials(any())).thenReturn(List.of());
        when(repo.maintenanceItemByRequest(requestId)).thenReturn(Optional.empty());

        var detail = service.detail(requestId);

        assertThat(detail.previous()).isNotNull();
        assertThat(detail.previous().snapshotId()).isEqualTo(previousSnapshotId);
        assertThat(detail.previous().content().name()).isEqualTo("旧版本");
        verify(repo, never()).latestSnapshot(courseId);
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
        assertThat(view.precheck()).isEmpty();
        assertThat(view.modificationRequirement()).isEqualTo("请补充资料");
        assertThat(adminId).isNotNull();
    }

    @Test
    void firstPublishWithoutBindingsHasNoReviewWarnings() {
        CourseReviewRequestEntity request = new CourseReviewRequestEntity();
        request.id = UUID.randomUUID();
        request.courseId = UUID.randomUUID();
        request.type = "FIRST_PUBLISH";
        request.status = "OPEN";
        request.targetRevision = 1;
        request.applicantId = teacher.accountId();
        CourseContentEntity candidate = new CourseContentEntity();
        candidate.id = UUID.randomUUID();
        candidate.courseId = request.courseId;
        candidate.revision = 1;
        request.candidateContentId = candidate.id;
        when(repo.request(request.id, false)).thenReturn(Optional.of(request));
        when(repo.content(candidate.id)).thenReturn(Optional.of(candidate));
        when(repo.bindings(candidate.id)).thenReturn(List.of());

        assertThat(service.detail(request.id).request().precheck()).isEmpty();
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
        assertThat(failedPrechecks).singleElement().satisfies(precheck -> {
            assertThat(precheck.code()).isEqualTo("PUBLICATION_FAILED");
            assertThat(precheck.message()).isNotBlank().doesNotContain("INDEX_FAILED");
            assertThat(precheck.failureCode()).isEqualTo("INDEX_FAILED");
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

    @Test
    void submitFreezesJointMaterialsAndDetailExposesFrozenPreview() {
        UUID courseId = UUID.randomUUID();
        UUID draftId = UUID.randomUUID();
        UUID materialId = UUID.randomUUID();
        UUID versionId = UUID.randomUUID();
        UUID fileId = UUID.randomUUID();
        CourseEntity course = new CourseEntity();
        course.id = courseId;
        course.draftRevision = 2;
        CourseContentEntity draft = new CourseContentEntity();
        draft.id = draftId;
        draft.courseId = courseId;
        draft.kind = "DRAFT";
        draft.revision = 0;
        draft.name = "联合课程";
        draft.intro = "简介";
        CourseBindingEntity binding = new CourseBindingEntity();
        binding.id = UUID.randomUUID();
        binding.contentId = draftId;
        binding.targetType = "COURSE";
        binding.materialId = materialId;
        MaterialPorts jointMaterials = mock(MaterialPorts.class);
        when(jointMaterials.inspectDraftMaterials(any(), anyBoolean(), any())).thenReturn(List.of(
                new MaterialPorts.DraftMaterial(materialId, "资料", materialId, "a.pdf", "application/pdf",
                        null, null, versionId, 1, "EDITING", fileId, "CONFIRMED", "RUNNING", true, true)));
        when(jointMaterials.freezeForJointReview(any(), anyBoolean(), any(), any(), any())).thenAnswer(call -> {
            MaterialPorts.JointMaterialRef ref = call.getArgument(3);
            return new MaterialPorts.FrozenJointMaterial(ref.materialId(), ref.materialVersionId(),
                    ref.materialFileId(), 1, "资料", "a.pdf", "application/pdf", 12, "CONFIRMED", "RUNNING");
        });
        AtomicReference<CourseReviewRequestEntity> savedRequest = new AtomicReference<>();
        List<CourseReviewMaterialEntity> savedAttachments = new ArrayList<>();
        org.mockito.Mockito.doAnswer(call -> {
            Object entity = call.getArgument(0);
            if (entity instanceof CourseReviewRequestEntity request) {
                savedRequest.set(request);
            } else if (entity instanceof CourseReviewMaterialEntity attachment) {
                savedAttachments.add(attachment);
            }
            return null;
        }).when(repo).persist(any());
        when(repo.course(eq(courseId), anyBoolean())).thenReturn(Optional.of(course));
        when(repo.isMaintainer(courseId, teacher.accountId())).thenReturn(true);
        when(repo.openRequest(courseId)).thenReturn(Optional.empty());
        when(repo.draftContent(courseId)).thenReturn(Optional.of(draft));
        when(repo.bindings(draftId)).thenReturn(List.of(binding));
        when(repo.activeBindingCourseCount(materialId)).thenReturn(1L);
        when(repo.chapters(any())).thenReturn(List.of());
        when(repo.sections(any())).thenReturn(List.of());
        when(repo.references(any())).thenReturn(List.of());
        when(repo.contentTags(any())).thenReturn(List.of());
        when(repo.categoryRenames(any())).thenReturn(List.of());
        when(repo.tagRenames(any())).thenReturn(List.of());
        when(repo.reviewMaterials(any())).thenAnswer(call -> savedAttachments);
        when(repo.maintenanceItemByRequest(any())).thenReturn(Optional.empty());
        when(repo.latestSnapshot(courseId)).thenReturn(Optional.empty());
        var joint = CourseTestSupport.reviews(repo, CourseTestSupport.accountNames(), jointMaterials,
                mock(PublicationPort.class), indexOutbox);

        CourseViews.ReviewRequestView submitted = joint.submit(teacher, courseId,
                new CourseReviewService.Submission("FIRST_PUBLISH", 2, "联合送审"));

        assertThat(submitted.jointReview()).isTrue();
        assertThat(submitted.publicationProgress()).isEqualTo("NOT_STARTED");
        assertThat(savedAttachments).singleElement().satisfies(attachment -> {
            assertThat(attachment.materialVersionId).isEqualTo(versionId);
            assertThat(attachment.materialFileId).isEqualTo(fileId);
            assertThat(attachment.materialExtractionState).isEqualTo("RUNNING");
        });
        CourseReviewRequestEntity request = savedRequest.get();
        when(repo.request(request.id, false)).thenReturn(Optional.of(request));
        when(repo.content(request.candidateContentId)).thenReturn(Optional.of(draft));
        when(repo.content(draftId)).thenReturn(Optional.of(draft));
        when(jointMaterials.inspectJointMaterials(eq(request.id), any())).thenReturn(List.of(
                new MaterialPorts.JointMaterialState(materialId, versionId, fileId, 1, "资料", "a.pdf",
                        "application/pdf", 12, "CONFIRMED", "READY", "PENDING_REVIEW", 0L, null)));

        var detail = joint.detail(request.id);

        assertThat(detail.attachedMaterials()).singleElement().satisfies(material -> {
            assertThat(material.materialVersionId()).isEqualTo(versionId);
            assertThat(material.materialFileId()).isEqualTo(fileId);
            assertThat(material.materialExtractionState()).isEqualTo("READY");
            assertThat(material.previewPath()).isEqualTo(
                    "/api/v1/material-versions/" + versionId + "/preview?fileId=" + fileId);
        });
        assertThat(detail.request().jointReview()).isTrue();
    }

    @Test
    void submitRejectsSharedMaterialPendingUpdateAndOccupiedIndependentCandidate() {
        UUID courseId = UUID.randomUUID();
        UUID draftId = UUID.randomUUID();
        UUID materialId = UUID.randomUUID();
        UUID versionId = UUID.randomUUID();
        CourseEntity course = new CourseEntity();
        course.id = courseId;
        course.draftRevision = 1;
        course.currentPublishedContentId = UUID.randomUUID();
        CourseContentEntity draft = new CourseContentEntity();
        draft.id = draftId;
        draft.courseId = courseId;
        draft.kind = "DRAFT";
        CourseBindingEntity binding = new CourseBindingEntity();
        binding.id = UUID.randomUUID();
        binding.contentId = draftId;
        binding.targetType = "COURSE";
        binding.materialId = materialId;
        MaterialPorts jointMaterials = mock(MaterialPorts.class);
        when(repo.course(eq(courseId), anyBoolean())).thenReturn(Optional.of(course));
        when(repo.isMaintainer(courseId, teacher.accountId())).thenReturn(true);
        when(repo.openRequest(courseId)).thenReturn(Optional.empty());
        when(repo.draftContent(courseId)).thenReturn(Optional.of(draft));
        when(repo.bindings(draftId)).thenReturn(List.of(binding));
        when(jointMaterials.inspectDraftMaterials(any(), anyBoolean(), any())).thenReturn(List.of(
                new MaterialPorts.DraftMaterial(materialId, "共享资料", materialId, "a.pdf", "application/pdf",
                        versionId, 1, versionId, 2, "PENDING_REVIEW", UUID.randomUUID(), "CONFIRMED", "READY",
                        true, true)));
        when(repo.activeBindingCourseCount(materialId)).thenReturn(2L);
        var joint = CourseTestSupport.reviews(repo, CourseTestSupport.accountNames(), jointMaterials,
                mock(PublicationPort.class), indexOutbox);

        assertThatThrownBy(() -> joint.submit(teacher, courseId,
                new CourseReviewService.Submission("UPDATE_PUBLISH", 1, "待审")))
                .isInstanceOfSatisfying(CourseFailure.class, failure -> {
                    assertThat(failure.code()).isEqualTo("SHARED_MATERIAL_UPDATE_PENDING");
                    assertThat(failure.details()).containsEntry("materialVersionId", versionId);
                });

        when(repo.activeBindingCourseCount(materialId)).thenReturn(1L);
        assertThatThrownBy(() -> joint.submit(teacher, courseId,
                new CourseReviewService.Submission("UPDATE_PUBLISH", 1, "待审")))
                .isInstanceOfSatisfying(CourseFailure.class,
                        failure -> assertThat(failure.code()).isEqualTo("MATERIAL_CANDIDATE_IN_REVIEW"));
    }

    @Test
    void jointDecisionUsesOneActionForCoursesAndMaterials() {
        UUID requestId = UUID.randomUUID();
        UUID courseId = UUID.randomUUID();
        UUID candidateId = UUID.randomUUID();
        CourseReviewRequestEntity request = new CourseReviewRequestEntity();
        request.id = requestId;
        request.courseId = courseId;
        request.type = "FIRST_PUBLISH";
        request.status = "OPEN";
        request.targetRevision = 1;
        request.applicantId = teacher.accountId();
        request.candidateContentId = candidateId;
        CourseReviewMaterialEntity attachment = new CourseReviewMaterialEntity();
        attachment.id = UUID.randomUUID();
        attachment.reviewRequestId = requestId;
        attachment.materialId = UUID.randomUUID();
        attachment.materialVersionId = UUID.randomUUID();
        attachment.materialFileId = UUID.randomUUID();
        CourseEntity course = new CourseEntity();
        course.id = courseId;
        course.draftRevision = 1;
        course.publicationEpoch = 0;
        CourseContentEntity candidate = new CourseContentEntity();
        candidate.id = candidateId;
        candidate.courseId = courseId;
        candidate.kind = "PUBLISHED";
        candidate.revision = 1;
        candidate.name = "课程";
        candidate.intro = "介绍";
        MaterialPorts jointMaterials = mock(MaterialPorts.class);
        when(repo.request(requestId, true)).thenReturn(Optional.of(request));
        when(repo.reviewMaterials(requestId)).thenReturn(List.of(attachment));
        when(repo.course(courseId, true)).thenReturn(Optional.of(course));
        when(repo.content(candidateId)).thenReturn(Optional.of(candidate));
        when(repo.maintenanceItemByRequest(requestId)).thenReturn(Optional.empty());
        when(jointMaterials.inspectJointMaterials(eq(requestId), any())).thenReturn(List.of());
        AtomicReference<CoursePublicationEntity> savedPublication = new AtomicReference<>();
        Mockito.doAnswer(call -> {
            if (call.getArgument(0) instanceof CoursePublicationEntity value) {
                savedPublication.set(value);
            }
            return null;
        }).when(repo).persist(any());
        when(repo.publication(any())).thenAnswer(call -> Optional.ofNullable(savedPublication.get()));
        var joint = CourseTestSupport.reviews(repo, CourseTestSupport.accountNames(), jointMaterials,
                mock(PublicationPort.class), indexOutbox);

        CourseViews.ReviewRequestView approved = joint.decide(admin, requestId,
                new CourseReviewService.Decision("APPROVE", 1L, null, false, null));
        assertThat(approved.status()).isEqualTo("APPROVED");
        assertThat(approved.publicationProgress()).isEqualTo("PENDING");
        verify(jointMaterials).approveJointMaterials(eq(requestId), any(), eq(admin.accountId()), eq("ADMIN"),
                any(Instant.class));

        CourseReviewRequestEntity rejectRequest = new CourseReviewRequestEntity();
        rejectRequest.id = UUID.randomUUID();
        rejectRequest.courseId = courseId;
        rejectRequest.type = "FIRST_PUBLISH";
        rejectRequest.status = "OPEN";
        rejectRequest.targetRevision = 1;
        rejectRequest.applicantId = teacher.accountId();
        when(repo.request(rejectRequest.id, true)).thenReturn(Optional.of(rejectRequest));
        when(repo.reviewMaterials(rejectRequest.id)).thenReturn(List.of(attachment));
        when(repo.maintainers(courseId)).thenReturn(List.of());
        when(repo.maintenanceItemByRequest(rejectRequest.id)).thenReturn(Optional.empty());
        when(repo.reviewMaterials(any())).thenReturn(List.of(attachment));
        when(jointMaterials.inspectJointMaterials(eq(rejectRequest.id), any())).thenReturn(List.of());
        joint.decide(admin, rejectRequest.id,
                new CourseReviewService.Decision("REJECT", null, "请补充说明", false, null));
        verify(jointMaterials).rejectJointMaterials(eq(rejectRequest.id), any(), eq(admin.accountId()),
                eq("ADMIN"), eq("请补充说明"), any(Instant.class));

        CourseReviewRequestEntity withdrawRequest = new CourseReviewRequestEntity();
        withdrawRequest.id = UUID.randomUUID();
        withdrawRequest.courseId = courseId;
        withdrawRequest.type = "UPDATE_PUBLISH";
        withdrawRequest.status = "OPEN";
        withdrawRequest.applicantId = teacher.accountId();
        when(repo.request(withdrawRequest.id, true)).thenReturn(Optional.of(withdrawRequest));
        when(repo.reviewMaterials(withdrawRequest.id)).thenReturn(List.of(attachment));
        when(repo.maintenanceItemByRequest(withdrawRequest.id)).thenReturn(Optional.empty());
        joint.withdraw(teacher, withdrawRequest.id);
        verify(jointMaterials).withdrawJointMaterials(eq(withdrawRequest.id), any(), any(), any(Instant.class));
    }
}
