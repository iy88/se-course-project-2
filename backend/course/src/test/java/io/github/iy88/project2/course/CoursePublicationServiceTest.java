package io.github.iy88.project2.course;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyBoolean;
import static org.mockito.ArgumentMatchers.anyCollection;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.mockito.Mockito.when;

import io.github.iy88.project2.contracts.course.MaterialPorts;
import io.github.iy88.project2.contracts.course.PublicationPort;
import java.time.Instant;
import java.util.List;
import java.util.Optional;
import java.util.UUID;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.mockito.ArgumentCaptor;
import org.springframework.beans.factory.ObjectProvider;

class CoursePublicationServiceTest {
    private final CourseRepository repo = mock(CourseRepository.class);
    private final PublicationPort publications = mock(PublicationPort.class);
    private final MaterialPorts.CourseActivation activation = mock(MaterialPorts.CourseActivation.class);
    private final CourseIndexOutbox indexOutbox = mock(CourseIndexOutbox.class);
    private final CoursePublicationService service =
            new CoursePublicationService(repo, provider(null), provider(null), provider(publications),
                    provider(activation), indexOutbox);
    private final UUID courseId = UUID.randomUUID();
    private final UUID contentId = UUID.randomUUID();
    private final PublicationPort.Candidate candidate = new PublicationPort.Candidate(
            PublicationPort.Kind.COURSE, courseId, contentId, 0L, "sha256:input");
    private final PublicationPort.ExecutionKey execution = new PublicationPort.ExecutionKey(candidate, 1L);
    private CourseContentEntity content;
    private CourseEntity course;
    private CoursePublicationEntity publication;

    @SuppressWarnings("unchecked")
    private static <T> ObjectProvider<T> provider(T value) {
        ObjectProvider<T> provider = mock(ObjectProvider.class);
        when(provider.getIfAvailable()).thenReturn(value);
        return provider;
    }

    @BeforeEach
    void setUp() {
        content = new CourseContentEntity();
        content.id = contentId;
        content.courseId = courseId;
        content.kind = "PUBLISHED";
        content.name = "课程";
        content.intro = "介绍";
        content.revision = 3;
        content.createdAt = Instant.now();
        course = new CourseEntity();
        course.id = courseId;
        course.createdBy = UUID.randomUUID();
        course.draftRevision = 3;
        course.publicationEpoch = 0;
        course.publicationStatus = "PENDING_PUBLICATION";
        course.updatedAt = Instant.now();
        publication = new CoursePublicationEntity();
        publication.contentId = contentId;
        publication.courseId = courseId;
        publication.candidateRevision = 3;
        publication.publicationEpoch = 0;
        publication.status = "PENDING";
        publication.attempt = 1;
        publication.createdAt = Instant.now();
        publication.updatedAt = Instant.now();
        when(repo.content(contentId)).thenReturn(Optional.of(content));
        when(repo.publication(contentId)).thenReturn(Optional.of(publication));
        when(repo.course(courseId, true)).thenReturn(Optional.of(course));
        when(repo.references(contentId)).thenReturn(List.of());
        when(repo.bindings(contentId)).thenReturn(List.of());
        when(repo.contentTags(contentId)).thenReturn(List.of());
        when(repo.categoryRenames(contentId)).thenReturn(List.of());
        when(repo.tagRenames(contentId)).thenReturn(List.of());
        when(activation.lockAndValidate(any())).thenReturn(Optional.of(List.of()));
        when(repo.requestByPublicationContent(contentId)).thenReturn(Optional.empty());
    }

    private Optional<PublicationPort.Receipt> publication(PublicationPort.Outcome outcome, String code) {
        return Optional.of(receipt(new PublicationPort.ExecutionKey(
                new PublicationPort.Candidate(PublicationPort.Kind.COURSE, courseId, contentId, 0L, "sha256:input"), 1L),
                outcome, code));
    }

    private PublicationPort.Receipt receipt(PublicationPort.ExecutionKey key, PublicationPort.Outcome outcome,
            String code) {
        return new PublicationPort.Receipt(key, outcome,
                outcome == PublicationPort.Outcome.VERIFIED
                        ? new PublicationPort.Verification("gen", 1024, "scope", 2, 2, "digest") : null, code);
    }

    @Test
    void applyReceiptActivatesVerifiedCandidateAndSwitchesPointer() {
        when(publications.lockCurrentReceipt(execution)).thenReturn(publication(PublicationPort.Outcome.VERIFIED, null));
        service.applyReceipt(execution);
        assertThat(course.currentPublishedContentId).isEqualTo(contentId);
        assertThat(course.firstPublishedAt).isNotNull();
        assertThat(course.publicationEpoch).isEqualTo(1L);
        assertThat(course.publicationStatus).isEqualTo("PUBLISHED");
        assertThat(publication.status).isEqualTo("VERIFIED");
        verify(repo).persist(any(CourseSnapshotEntity.class));
        verify(repo).flush();
    }

    @Test
    void applyReceiptIgnoresOtherKindsAndRetryableFailures() {
        PublicationPort.ExecutionKey material = new PublicationPort.ExecutionKey(
                new PublicationPort.Candidate(PublicationPort.Kind.MATERIAL, courseId, contentId, 0L, "d"), 1L);
        service.applyReceipt(material);
        verifyNoInteractions(publications);
        when(publications.lockCurrentReceipt(execution))
                .thenReturn(publication(PublicationPort.Outcome.RETRYABLE_FAILURE, "INDEX_RETRY"));
        service.applyReceipt(execution);
        assertThat(publication.status).isEqualTo("PENDING");
    }

    @Test
    void applyReceiptMarksExhaustedCandidateFailedAndOnlyClearsMatchingCurrent() {
        when(publications.lockCurrentReceipt(execution))
                .thenReturn(publication(PublicationPort.Outcome.RETRIES_EXHAUSTED, "INDEX_DOWN"));
        service.applyReceipt(execution);
        assertThat(publication.status).isEqualTo("FAILED");
        assertThat(publication.failureCode).isEqualTo("INDEX_DOWN");
        assertThat(course.publicationStatus).isEqualTo("FAILED");
        assertThat(course.lastPublicationError).isEqualTo("INDEX_DOWN");

        publication.status = "PENDING";
        course.publicationEpoch = 9;
        course.publicationStatus = "OFFLINE";
        service.applyReceipt(execution);
        assertThat(course.publicationStatus).isEqualTo("OFFLINE");
        assertThat(publication.status).isEqualTo("FAILED");
    }

    @Test
    void applyReceiptHandlesSupersededAndStaleAttempts() {
        when(publications.lockCurrentReceipt(execution))
                .thenReturn(publication(PublicationPort.Outcome.SUPERSEDED, "STALE"));
        service.applyReceipt(execution);
        assertThat(publication.status).isEqualTo("SUPERSEDED");

        publication.status = "PENDING";
        CoursePublicationEntity stale = publication;
        stale.attempt = 5;
        when(publications.lockCurrentReceipt(execution))
                .thenReturn(Optional.of(receipt(execution, PublicationPort.Outcome.RETRIES_EXHAUSTED, "X")));
        service.applyReceipt(execution);
        assertThat(stale.status).isEqualTo("PENDING");
    }

    @Test
    void activateVerifiedRejectsInvalidCandidateState() {
        PublicationPort.ExecutionKey material = new PublicationPort.ExecutionKey(
                new PublicationPort.Candidate(PublicationPort.Kind.MATERIAL, courseId, contentId, 0L, "d"), 1L);
        assertFailure(() -> service.activateVerified(material), "INVALID_PUBLICATION");
        content.kind = "DRAFT";
        assertFailure(() -> service.activateVerified(execution), "CANDIDATE_SUPERSEDED");
        content.kind = "PUBLISHED";
        publication.status = "SUPERSEDED";
        assertFailure(() -> service.activateVerified(execution), "CANDIDATE_SUPERSEDED");
        publication.status = "PENDING";
        publication.publicationEpoch = 1;
        assertFailure(() -> service.activateVerified(execution), "CANDIDATE_SUPERSEDED");
        publication.publicationEpoch = 0;
        publication.attempt = 2;
        assertFailure(() -> service.activateVerified(execution), "CANDIDATE_SUPERSEDED");
        publication.attempt = 1;
        publication.status = "FAILED";
        assertFailure(() -> service.activateVerified(execution), "PUBLICATION_NOT_PENDING");
    }

    @Test
    void activateVerifiedRejectsMissingPortsAndUnverifiedReceipt() {
        var noPort = new CoursePublicationService(repo, provider(null), provider(null), provider(null),
                provider(activation), indexOutbox);
        assertFailure(() -> noPort.activateVerified(execution), "DEPENDENCY_UNAVAILABLE");
        when(publications.lockCurrentReceipt(execution)).thenReturn(Optional.empty());
        assertFailure(() -> service.activateVerified(execution), "CANDIDATE_SUPERSEDED");
        when(publications.lockCurrentReceipt(execution))
                .thenReturn(publication(PublicationPort.Outcome.RETRYABLE_FAILURE, "RETRY"));
        assertFailure(() -> service.activateVerified(execution), "PUBLICATION_NOT_VERIFIED");
        when(publications.lockCurrentReceipt(execution))
                .thenReturn(publication(PublicationPort.Outcome.VERIFIED, null));
        var noActivation = new CoursePublicationService(repo, provider(null), provider(null), provider(publications),
                provider(null), indexOutbox);
        assertFailure(() -> noActivation.activateVerified(execution), "DEPENDENCY_UNAVAILABLE");
        when(activation.lockAndValidate(any())).thenReturn(Optional.empty());
        assertFailure(() -> service.activateVerified(execution), "BINDING_MATERIAL_NOT_AVAILABLE");
    }

    @Test
    void activateVerifiedRejectsStaleCourseAfterMaterialValidation() {
        when(publications.lockCurrentReceipt(execution)).thenReturn(publication(PublicationPort.Outcome.VERIFIED, null));
        when(activation.lockAndValidate(any())).thenReturn(Optional.of(List.of()));
        course.publicationEpoch = 4;
        assertFailure(() -> service.activateVerified(execution), "PUBLICATION_STALE");
        publication.status = "PENDING";
        course.publicationEpoch = 0;
        course.currentPublishedContentId = UUID.randomUUID();
        assertFailure(() -> service.activateVerified(execution), "PUBLICATION_STALE");
        publication.status = "PENDING";
        course.currentPublishedContentId = null;
        when(repo.course(courseId, true)).thenReturn(Optional.empty());
        assertFailure(() -> service.activateVerified(execution), "COURSE_NOT_FOUND");
    }

    @Test
    void activationValidatesReferencesAndDirectoryProposalsBeforeSwitching() {
        UUID categoryId = UUID.randomUUID();
        UUID tagId = UUID.randomUUID();
        UUID sectionId = UUID.randomUUID();
        UUID fileId = UUID.randomUUID();
        UUID materialId = UUID.randomUUID();
        content.categoryId = categoryId;
        CourseCategoryEntity category = new CourseCategoryEntity();
        category.id = categoryId;
        category.name = "旧分类";
        category.normalizedName = "旧分类";
        category.status = "ACTIVE";
        course.currentPublishedContentId = UUID.randomUUID();
        publication.expectedPublishedContentId = course.currentPublishedContentId;
        course.firstPublishedAt = Instant.now();
        CourseTagEntity tag = new CourseTagEntity();
        tag.id = tagId;
        tag.name = "标签";
        tag.normalizedName = "标签";
        tag.status = "ACTIVE";
        tag.directoryRevision = 1;
        CourseContentTagEntity contentTag = new CourseContentTagEntity();
        contentTag.id = UUID.randomUUID();
        contentTag.contentId = contentId;
        contentTag.tagId = tagId;
        CourseSectionReferenceEntity reference = new CourseSectionReferenceEntity();
        reference.id = UUID.randomUUID();
        reference.contentId = contentId;
        reference.sectionId = sectionId;
        reference.referenceId = UUID.randomUUID();
        reference.logicalFileId = fileId;
        reference.materialId = materialId;
        reference.displayMode = "PDF";
        reference.ordinal = 0;
        CourseBindingEntity binding = new CourseBindingEntity();
        binding.id = UUID.randomUUID();
        binding.contentId = contentId;
        binding.targetType = "SECTION";
        binding.targetId = sectionId;
        binding.materialId = materialId;
        binding.createdBy = course.createdBy;
        binding.createdAt = Instant.now();
        CourseCategoryRenameProposalEntity rename = new CourseCategoryRenameProposalEntity();
        rename.id = UUID.randomUUID();
        rename.contentId = contentId;
        rename.directoryId = categoryId;
        rename.expectedDirectoryRevision = 0;
        rename.originalName = "旧分类";
        rename.proposedName = "新分类";
        rename.proposedNormalizedName = "新分类";
        when(repo.category(categoryId, true)).thenReturn(Optional.of(category));
        when(repo.tag(tagId, true)).thenReturn(Optional.of(tag));
        when(repo.contentTags(contentId)).thenReturn(List.of(contentTag));
        when(repo.categoryRenames(contentId)).thenReturn(List.of(rename));
        when(repo.references(contentId)).thenReturn(List.of(reference));
        when(repo.bindings(contentId)).thenReturn(List.of(binding));
        when(repo.directoryNameExists(eq("category"), eq("新分类"), eq(categoryId))).thenReturn(false);
        when(publications.lockCurrentReceipt(execution)).thenReturn(publication(PublicationPort.Outcome.VERIFIED, null));
        var evidence = new MaterialPorts.ActivationEvidence(
                new MaterialPorts.ActivationTarget(materialId, fileId, io.github.iy88.project2.contracts.course.CoursePorts.DisplayMode.PDF),
                new MaterialPorts.ActiveMaterial(materialId, UUID.randomUUID(), 1, 1, "fp", "资料"), UUID.randomUUID());
        when(activation.lockAndValidate(any())).thenReturn(Optional.of(List.of(evidence)));
        var result = service.activateVerified(execution);
        assertThat(result.event()).isEqualTo("UPDATE_PUBLISH");
        assertThat(category.status).isEqualTo("ACTIVE");
        assertThat(category.name).isEqualTo("新分类");
        assertThat(category.directoryRevision).isEqualTo(1);
        assertThat(course.publicationEpoch).isEqualTo(1L);
        @SuppressWarnings("unchecked")
        ArgumentCaptor<List<MaterialPorts.ActivationTarget>> targets = ArgumentCaptor.forClass(List.class);
        verify(activation).lockAndValidate(targets.capture());
        assertThat(targets.getValue()).singleElement().satisfies(target -> {
            assertThat(target.materialId()).isEqualTo(materialId);
            assertThat(target.logicalFileId()).isEqualTo(fileId);
        });
        assertThat(course.publicationStatus).isEqualTo("PUBLISHED");
    }

    @Test
    void activateVerifiedRejectsDirectoryConflictsAndIneligibleMaterial() {
        UUID categoryId = UUID.randomUUID();
        UUID tagId = UUID.randomUUID();
        content.categoryId = categoryId;
        CourseCategoryEntity category = new CourseCategoryEntity();
        category.id = categoryId;
        category.name = "分类";
        category.normalizedName = "分类";
        category.status = "DISABLED";
        when(repo.category(categoryId, true)).thenReturn(Optional.of(category));
        when(publications.lockCurrentReceipt(execution)).thenReturn(publication(PublicationPort.Outcome.VERIFIED, null));
        assertFailure(() -> service.activateVerified(execution), "DIRECTORY_UNAVAILABLE");
        category.status = "PROPOSED";
        category.proposedForCourseId = UUID.randomUUID();
        assertFailure(() -> service.activateVerified(execution), "DIRECTORY_NOT_FOUND");
        category.proposedForCourseId = courseId;
        when(repo.directoryNameExists(eq("category"), eq("分类"), eq(categoryId))).thenReturn(true);
        assertFailure(() -> service.activateVerified(execution), "DIRECTORY_NAME_EXISTS");
        content.categoryId = null;
        CourseContentTagEntity contentTag = new CourseContentTagEntity();
        contentTag.id = UUID.randomUUID();
        contentTag.contentId = contentId;
        contentTag.tagId = tagId;
        when(repo.contentTags(contentId)).thenReturn(List.of(contentTag));
        CourseTagEntity tag = new CourseTagEntity();
        tag.id = tagId;
        tag.name = "标签";
        tag.normalizedName = "标签";
        tag.status = "PROPOSED";
        tag.proposedForCourseId = UUID.randomUUID();
        when(repo.tag(tagId, true)).thenReturn(Optional.of(tag));
        assertFailure(() -> service.activateVerified(execution), "DIRECTORY_NOT_FOUND");
        tag.proposedForCourseId = courseId;
        when(repo.directoryNameExists(eq("tag"), eq("标签"), eq(tagId))).thenReturn(true);
        assertFailure(() -> service.activateVerified(execution), "DIRECTORY_NAME_EXISTS");
        when(repo.directoryNameExists(any(), any(), any())).thenReturn(false);
        when(activation.lockAndValidate(any())).thenReturn(Optional.empty());
        assertFailure(() -> service.activateVerified(execution), "BINDING_MATERIAL_NOT_AVAILABLE");
    }

    @Test
    void activateVerifiedAcceptsNewerLockedAttemptReceipt() {
        PublicationPort.ExecutionKey second = new PublicationPort.ExecutionKey(candidate, 2L);
        when(publications.lockCurrentReceipt(second))
                .thenReturn(Optional.of(receipt(second, PublicationPort.Outcome.VERIFIED, null)));
        var activation = service.activateVerified(second);
        assertThat(activation.contentId()).isEqualTo(contentId);
        assertThat(publication.attempt).isEqualTo(2L);
        assertThat(publication.status).isEqualTo("VERIFIED");
        assertThat(course.currentPublishedContentId).isEqualTo(contentId);
        verify(publications).visibilityChanged();
    }

    @Test
    void applyLatestReceiptActivatesAfterAutomaticRetryAdvancesAttempt() {
        when(publications.lockLatestReceipt(candidate)).thenReturn(
                Optional.of(receipt(execution, PublicationPort.Outcome.RETRYABLE_FAILURE, "INDEX_RETRY")));
        assertThat(service.applyLatestReceipt(candidate)).isTrue();
        assertThat(publication.status).isEqualTo("PENDING");
        assertThat(course.currentPublishedContentId).isNull();

        PublicationPort.ExecutionKey second = new PublicationPort.ExecutionKey(candidate, 2L);
        when(publications.lockLatestReceipt(candidate))
                .thenReturn(Optional.of(receipt(second, PublicationPort.Outcome.VERIFIED, null)));
        assertThat(service.applyLatestReceipt(candidate)).isTrue();
        assertThat(publication.attempt).isEqualTo(2L);
        assertThat(publication.status).isEqualTo("VERIFIED");
        assertThat(course.currentPublishedContentId).isEqualTo(contentId);
        assertThat(course.publicationEpoch).isEqualTo(1L);
        verify(publications).visibilityChanged();
    }

    @Test
    void applyReceiptWithOldKeyAppliesLatestVerifiedAttemptAfterAutomaticRetry() {
        when(publications.lockCurrentReceipt(execution)).thenReturn(Optional.empty());
        PublicationPort.ExecutionKey second = new PublicationPort.ExecutionKey(candidate, 2L);
        when(publications.lockLatestReceipt(candidate))
                .thenReturn(Optional.of(receipt(second, PublicationPort.Outcome.VERIFIED, null)));
        service.applyReceipt(execution);
        assertThat(publication.attempt).isEqualTo(2L);
        assertThat(publication.status).isEqualTo("VERIFIED");
        assertThat(course.currentPublishedContentId).isEqualTo(contentId);
    }

    @Test
    void applyReceiptWithStaleKeyAndNoLatestReceiptLeavesStateUnchanged() {
        when(publications.lockCurrentReceipt(execution)).thenReturn(Optional.empty());
        when(publications.lockLatestReceipt(candidate)).thenReturn(Optional.empty());
        service.applyReceipt(execution);
        assertThat(publication.status).isEqualTo("PENDING");
        assertThat(publication.attempt).isEqualTo(1L);
        assertThat(course.currentPublishedContentId).isNull();
    }

    @Test
    void applyLatestReceiptByContentIdBuildsFrozenCandidateAndActivates() {
        when(publications.lockLatestReceipt(any())).thenAnswer(call -> {
            PublicationPort.Candidate locked = call.getArgument(0);
            return Optional.of(receipt(new PublicationPort.ExecutionKey(locked, 2L),
                    PublicationPort.Outcome.VERIFIED, null));
        });
        assertThat(service.applyLatestReceipt(contentId)).isTrue();
        assertThat(publication.status).isEqualTo("VERIFIED");
        assertThat(course.currentPublishedContentId).isEqualTo(contentId);
    }

    @Test
    void applyLatestReceiptMarksExhaustedAndAllowsManualRetry() {
        publication.attempt = 3;
        PublicationPort.ExecutionKey exhaustedKey = new PublicationPort.ExecutionKey(candidate, 4L);
        when(publications.lockLatestReceipt(candidate)).thenReturn(
                Optional.of(receipt(exhaustedKey, PublicationPort.Outcome.RETRIES_EXHAUSTED, "INDEX_DOWN")));
        assertThat(service.applyLatestReceipt(candidate)).isTrue();
        assertThat(publication.attempt).isEqualTo(4L);
        assertThat(publication.status).isEqualTo("FAILED");
        assertThat(publication.failureCode).isEqualTo("INDEX_DOWN");
        assertThat(course.publicationStatus).isEqualTo("FAILED");
        assertThat(course.lastPublicationError).isEqualTo("INDEX_DOWN");

        PublicationPort.ExecutionKey manualKey = new PublicationPort.ExecutionKey(candidate, 5L);
        when(publications.requestRetry(any(), eq("manual-retry"))).thenReturn(manualKey);
        var reviews = new CourseReviewService(repo, provider(null), provider(null), provider(publications),
                indexOutbox);
        var admin = new CourseSupport.Actor(UUID.randomUUID(), "ADMIN", true);
        var accepted = reviews.retry(admin, contentId, "manual-retry");
        assertThat(accepted.attempt()).isEqualTo(5L);
        assertThat(publication.status).isEqualTo("PENDING");
        assertThat(publication.attempt).isEqualTo(5L);
        assertThat(publication.failureCode).isNull();
    }

    @Test
    void staleOldReceiptDoesNotChangePendingOrVerifiedState() {
        PublicationPort.ExecutionKey late = execution;
        publication.attempt = 2;
        publication.status = "VERIFIED";
        course.currentPublishedContentId = contentId;
        course.publicationEpoch = 1;
        when(publications.lockCurrentReceipt(late))
                .thenReturn(Optional.of(receipt(late, PublicationPort.Outcome.VERIFIED, null)));
        service.applyReceipt(late);
        assertThat(publication.status).isEqualTo("VERIFIED");
        assertThat(publication.attempt).isEqualTo(2L);
        assertThat(course.currentPublishedContentId).isEqualTo(contentId);
        verify(publications, org.mockito.Mockito.never()).visibilityChanged();

        publication.status = "PENDING";
        course.currentPublishedContentId = null;
        course.publicationEpoch = 0;
        when(publications.lockCurrentReceipt(late))
                .thenReturn(Optional.of(receipt(late, PublicationPort.Outcome.RETRIES_EXHAUSTED, "OLD")));
        service.applyReceipt(late);
        assertThat(publication.status).isEqualTo("PENDING");
        assertThat(publication.attempt).isEqualTo(2L);
        assertThat(course.publicationStatus).isEqualTo("PENDING_PUBLICATION");
    }

    @Test
    void applyLatestReceiptReturnsFalseWhenNoCurrentReceiptExists() {
        publication.status = "PENDING";
        when(publications.lockLatestReceipt(candidate)).thenReturn(Optional.empty());
        assertThat(service.applyLatestReceipt(candidate)).isFalse();
        assertThat(publication.status).isEqualTo("PENDING");
        assertThat(publication.receiptCheckedAt).isNotNull();
    }

    @Test
    void verifiedReceiptPersistsScopeAndRetiresThePreviousPublishedScope() {
        UUID oldContentId = UUID.randomUUID();
        course.currentPublishedContentId = oldContentId;
        course.firstPublishedAt = Instant.now();
        publication.expectedPublishedContentId = oldContentId;
        CoursePublicationEntity previous = new CoursePublicationEntity();
        previous.contentId = oldContentId;
        previous.courseId = courseId;
        previous.publicationEpoch = 0;
        previous.status = "VERIFIED";
        previous.inputDigest = "sha256:old";
        previous.indexScope = "scope-old";
        when(repo.publication(oldContentId)).thenReturn(Optional.of(previous));
        when(publications.lockCurrentReceipt(execution)).thenReturn(publication(PublicationPort.Outcome.VERIFIED, null));

        service.applyReceipt(execution);

        assertThat(publication.indexScope).isEqualTo("scope");
        assertThat(publication.inputDigest).isEqualTo("sha256:input");
        assertThat(course.currentPublishedContentId).isEqualTo(contentId);
        verify(indexOutbox).recordPublishedCleanup(org.mockito.ArgumentMatchers.eq(previous), any(Instant.class));
        verify(publications).visibilityChanged();
    }

    @Test
    void legacyVerifiedPublicationWithoutPersistedScopeIsNotGuessed() {
        UUID oldContentId = UUID.randomUUID();
        course.currentPublishedContentId = oldContentId;
        course.firstPublishedAt = Instant.now();
        publication.expectedPublishedContentId = oldContentId;
        CoursePublicationEntity legacy = new CoursePublicationEntity();
        legacy.contentId = oldContentId;
        legacy.courseId = courseId;
        legacy.publicationEpoch = 0;
        legacy.status = "VERIFIED";
        when(repo.publication(oldContentId)).thenReturn(Optional.of(legacy));
        when(publications.lockCurrentReceipt(execution)).thenReturn(publication(PublicationPort.Outcome.VERIFIED, null));

        service.applyReceipt(execution);

        assertThat(course.currentPublishedContentId).isEqualTo(contentId);
        verify(indexOutbox, org.mockito.Mockito.never()).recordCleanup(any(), any());
    }

    @Test
    void settleActivationConflictInvalidatesTheCandidateAndRetiresTheUnactivatedVerifiedScope() {
        publication.inputDigest = "sha256:input";
        when(publications.lockLatestReceipt(candidate)).thenReturn(
                publication(PublicationPort.Outcome.VERIFIED, null));

        assertThat(service.settleActivationConflict(candidate, "BINDING_MATERIAL_NOT_AVAILABLE")).isTrue();

        assertThat(publication.status).isEqualTo("INVALIDATED");
        assertThat(publication.failureCode).isEqualTo("BINDING_MATERIAL_NOT_AVAILABLE");
        assertThat(publication.receiptCheckedAt).isNotNull();
        assertThat(course.publicationStatus).isEqualTo("FAILED");
        assertThat(course.lastPublicationError).isEqualTo("BINDING_MATERIAL_NOT_AVAILABLE");
        verify(indexOutbox).recordCleanup(
                org.mockito.ArgumentMatchers.eq(new PublicationPort.RetiredScope(candidate, "scope")),
                any(Instant.class));
    }

    @Test
    void settleActivationConflictMarksStaleCandidateSupersededAndStillRetiresItsScope() {
        publication.inputDigest = "sha256:input";
        when(publications.lockLatestReceipt(candidate)).thenReturn(
                publication(PublicationPort.Outcome.VERIFIED, null));

        assertThat(service.settleActivationConflict(candidate, "PUBLICATION_STALE")).isTrue();

        assertThat(publication.status).isEqualTo("SUPERSEDED");
        assertThat(publication.failureCode).isNull();
        org.mockito.Mockito.verify(indexOutbox).recordCleanup(
                org.mockito.ArgumentMatchers.eq(new PublicationPort.RetiredScope(candidate, "scope")), any(Instant.class));
        assertThat(course.publicationStatus).isEqualTo("PENDING_PUBLICATION");
    }

    @Test
    void applyLatestReceiptStalePointerNeverActivatesAndReplayIsIgnored() {
        publication.inputDigest = "sha256:input";
        course.currentPublishedContentId = UUID.randomUUID();
        when(publications.lockLatestReceipt(candidate)).thenReturn(
                publication(PublicationPort.Outcome.VERIFIED, null));
        assertFailure(() -> service.applyLatestReceipt(candidate), "PUBLICATION_STALE");
        assertThat(publication.status).isEqualTo("SUPERSEDED");
        assertThat(course.currentPublishedContentId).isNotNull();
        verify(publications, org.mockito.Mockito.never()).visibilityChanged();

        CoursePublicationService verified = new CoursePublicationService(repo, provider(null), provider(null),
                provider(publications), provider(activation), indexOutbox);
        publication.status = "VERIFIED";
        assertThat(verified.applyLatestReceipt(candidate)).isFalse();
    }

    @Test
    void pendingReceiptCandidatesUsePersistedDigestAndBoundedSelection() {
        publication.inputDigest = "sha256:stored";
        when(repo.pendingPublicationsForReceipt(5)).thenReturn(List.of(publication));

        List<PublicationPort.Candidate> candidates = service.pendingReceiptCandidates(5);

        assertThat(candidates).singleElement().satisfies(value -> {
            assertThat(value.subjectId()).isEqualTo(courseId);
            assertThat(value.candidateId()).isEqualTo(contentId);
            assertThat(value.publicationEpoch()).isZero();
            assertThat(value.inputDigest()).isEqualTo("sha256:stored");
        });
        assertThatThrownBy(() -> service.pendingReceiptCandidates(0))
                .isInstanceOf(IllegalArgumentException.class);
    }

    @Test
    void applyLatestReceiptRejectsAMismatchedPublicationDigest() {
        publication.inputDigest = "another-digest";
        assertThat(service.applyLatestReceipt(candidate)).isFalse();
        verifyNoInteractions(publications);
    }

    private static void assertFailure(org.assertj.core.api.ThrowableAssert.ThrowingCallable action, String code) {
        assertThatThrownBy(action).isInstanceOfSatisfying(CourseFailure.class,
                failure -> assertThat(failure.code()).isEqualTo(code));
    }
}
