package io.github.iy88.project2.course;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

import io.github.iy88.project2.contracts.course.CoursePorts;
import io.github.iy88.project2.contracts.course.MaterialPorts;
import java.util.List;
import java.util.Optional;
import java.util.UUID;
import java.time.Instant;
import java.util.Map;
import org.junit.jupiter.api.Test;
import org.mockito.ArgumentCaptor;

class CourseAuthoringServiceTest {
    private final CourseRepository repo = mock(CourseRepository.class);
    private final MaterialPorts materials = mock(MaterialPorts.class);
    private final CourseAuthoringService service = CourseTestSupport.authoring(repo,
            CourseTestSupport.accountNames(), materials);
    private final CourseSupport.Actor teacher = new CourseSupport.Actor(UUID.randomUUID(), "TEACHER", false);

    private CourseEntity editableCourse(UUID courseId, long revision) {
        CourseEntity course = new CourseEntity();
        course.id = courseId;
        course.draftRevision = revision;
        course.createdBy = teacher.accountId();
        when(repo.course(courseId, false)).thenReturn(Optional.of(course));
        when(repo.isMaintainer(courseId, teacher.accountId())).thenReturn(true);
        return course;
    }

    @Test
    void staleDraftRevisionReturnsCurrentRevisionWithoutWriting() {
        UUID courseId = UUID.randomUUID();
        editableCourse(courseId, 5);
        when(repo.bumpDraftRevision(eq(courseId), eq(3L), any())).thenReturn(0);
        assertThatThrownBy(() -> service.saveMetadata(teacher, courseId,
                new CourseAuthoringService.MetadataRequest("新名称", "介绍", 3)))
                .isInstanceOfSatisfying(CourseFailure.class, failure -> {
                    assertThat(failure.code()).isEqualTo("DRAFT_REVISION_CONFLICT");
                    assertThat(failure.details()).containsEntry("draftRevision", 5L);
                });
    }

    @Test
    void saveMetadataAdvancesRevisionAndUpdatesDraftContent() {
        UUID courseId = UUID.randomUUID();
        editableCourse(courseId, 1);
        CourseContentEntity draft = new CourseContentEntity();
        draft.id = UUID.randomUUID();
        draft.courseId = courseId;
        draft.name = "旧名称";
        when(repo.bumpDraftRevision(eq(courseId), eq(1L), any())).thenReturn(1);
        when(repo.draftContent(courseId)).thenReturn(Optional.of(draft));
        CourseViews.DraftRevision result = service.saveMetadata(teacher, courseId,
                new CourseAuthoringService.MetadataRequest("新名称", "新介绍", 1));
        assertThat(result.draftRevision()).isEqualTo(2);
        assertThat(draft.name).isEqualTo("新名称");
        assertThat(draft.intro).isEqualTo("新介绍");
        verify(repo).updateCourseName(eq(courseId), eq("新名称"), any());
    }

    @Test
    void removingBindingStillUsedBySectionReferenceIsRejected() {
        UUID courseId = UUID.randomUUID();
        editableCourse(courseId, 1);
        CourseContentEntity draft = new CourseContentEntity();
        draft.id = UUID.randomUUID();
        draft.courseId = courseId;
        UUID sectionId = UUID.randomUUID();
        CourseSectionEntity section = new CourseSectionEntity();
        section.id = UUID.randomUUID();
        section.sectionId = sectionId;
        section.contentId = draft.id;
        CourseBindingEntity binding = new CourseBindingEntity();
        binding.id = UUID.randomUUID();
        binding.contentId = draft.id;
        binding.targetType = "SECTION";
        binding.targetId = sectionId;
        binding.materialId = UUID.randomUUID();
        when(repo.bumpDraftRevision(eq(courseId), eq(1L), any())).thenReturn(1);
        when(repo.draftContent(courseId)).thenReturn(Optional.of(draft));
        when(repo.sections(draft.id)).thenReturn(List.of(section));
        when(repo.bindings(draft.id)).thenReturn(List.of(binding));
        CourseSectionReferenceEntity reference = new CourseSectionReferenceEntity();
        reference.materialId = binding.materialId;
        when(repo.references(draft.id, sectionId)).thenReturn(List.of(reference));
        assertThatThrownBy(() -> service.saveBindings(teacher, courseId,
                new CourseAuthoringService.BindingsRequest(1, List.of())))
                .isInstanceOfSatisfying(CourseFailure.class,
                        failure -> assertThat(failure.code()).isEqualTo("BINDING_STILL_REFERENCED"));
    }

    @Test
    void removingOneOfTwoBindingsPreservesTheReferencedMaterial() {
        UUID courseId = UUID.randomUUID();
        editableCourse(courseId, 1);
        var draft = new CourseContentEntity();
        draft.id = UUID.randomUUID();
        draft.courseId = courseId;
        var section = new CourseSectionEntity();
        section.sectionId = UUID.randomUUID();
        var kept = new CourseBindingEntity();
        var removed = new CourseBindingEntity();
        for (var binding : List.of(kept, removed)) {
            binding.targetType = "SECTION";
            binding.targetId = section.sectionId;
            binding.materialId = UUID.randomUUID();
        }
        var reference = new CourseSectionReferenceEntity();
        reference.materialId = kept.materialId;
        when(repo.bumpDraftRevision(eq(courseId), eq(1L), any())).thenReturn(1);
        when(repo.draftContent(courseId)).thenReturn(Optional.of(draft));
        when(repo.sections(draft.id)).thenReturn(List.of(section));
        when(repo.bindings(draft.id)).thenReturn(List.of(kept, removed));
        when(repo.references(draft.id, section.sectionId)).thenReturn(List.of(reference));
        var input = new CourseAuthoringService.BindingInput("SECTION", section.sectionId, kept.materialId);
        service.saveBindings(teacher, courseId, new CourseAuthoringService.BindingsRequest(1, List.of(input)));
        verify(repo).remove(removed);
        verify(repo, org.mockito.Mockito.never()).remove(kept);
    }

    @Test
    void sectionBodyValidatesMarkersAndPassesIncrementedDraftRevision() {
        UUID courseId = UUID.randomUUID();
        editableCourse(courseId, 4);
        CourseContentEntity draft = new CourseContentEntity();
        draft.id = UUID.randomUUID();
        draft.courseId = courseId;
        UUID sectionId = UUID.randomUUID();
        CourseSectionEntity section = new CourseSectionEntity();
        section.id = UUID.randomUUID();
        section.sectionId = sectionId;
        section.contentId = draft.id;
        CourseBindingEntity binding = new CourseBindingEntity();
        binding.id = UUID.randomUUID();
        binding.contentId = draft.id;
        binding.targetType = "SECTION";
        binding.targetId = sectionId;
        binding.materialId = UUID.randomUUID();
        when(repo.bumpDraftRevision(eq(courseId), eq(4L), any())).thenReturn(1);
        when(repo.draftContent(courseId)).thenReturn(Optional.of(draft));
        when(repo.section(draft.id, sectionId)).thenReturn(Optional.of(section));
        when(repo.bindings(draft.id, "SECTION", sectionId)).thenReturn(List.of(binding));
        UUID referenceId = UUID.randomUUID();
        UUID logicalFileId = UUID.randomUUID();
        when(materials.resolveForDraft(any(CoursePorts.Subject.class), any(MaterialPorts.DraftContext.class),
                eq(logicalFileId)))
                .thenReturn(new MaterialPorts.LogicalFile(binding.materialId, logicalFileId, "a.pdf", "application/pdf"));

        assertThatThrownBy(() -> service.saveSectionBody(teacher, courseId, sectionId,
                new CourseAuthoringService.BodyRequest(4, "<script>alert(1)</script>", List.of())))
                .isInstanceOfSatisfying(CourseFailure.class, failure -> {
                    assertThat(failure.status()).isEqualTo(422);
                    assertThat(failure.code()).isEqualTo("INVALID_MARKDOWN");
                });
        assertThatThrownBy(() -> service.saveSectionBody(teacher, courseId, sectionId,
                new CourseAuthoringService.BodyRequest(4, "正文 ::material{ref=\"" + referenceId + "\"}",
                        List.of())))
                .isInstanceOfSatisfying(CourseFailure.class,
                        failure -> assertThat(failure.code()).isEqualTo("INVALID_REFERENCE"));
        assertThatThrownBy(() -> service.saveSectionBody(teacher, courseId, sectionId,
                new CourseAuthoringService.BodyRequest(4, "无标记",
                        List.of(new CourseAuthoringService.ReferenceInput(referenceId, logicalFileId, "PDF")))))
                .isInstanceOfSatisfying(CourseFailure.class,
                        failure -> assertThat(failure.code()).isEqualTo("INVALID_REFERENCE"));

        String example = "<img src=\"data:image/png;base64,…\">";
        String markdown = "`" + example + "`\n\n```html\n" + example + "\n```\n\n::material{ref=\"" + referenceId + "\"}";
        CourseViews.DraftSectionBody saved = service.saveSectionBody(teacher, courseId, sectionId,
                new CourseAuthoringService.BodyRequest(4, markdown,
                        List.of(new CourseAuthoringService.ReferenceInput(referenceId, logicalFileId, "PDF"))));
        assertThat(saved.bodyMarkdown()).isEqualTo(markdown);
        assertThat(saved.draftRevision()).isEqualTo(5);
        ArgumentCaptor<MaterialPorts.DraftContext> context = ArgumentCaptor.forClass(MaterialPorts.DraftContext.class);
        verify(materials).resolveForDraft(any(), context.capture(), eq(logicalFileId));
        assertThat(context.getValue().draftRevision()).isEqualTo(5);
    }

    @Test
    void draftViewExposesContentIdAndOnlyUnsettledPublication() {
        UUID courseId = UUID.randomUUID();
        CourseEntity course = editableCourse(courseId, 2);
        CourseContentEntity draft = new CourseContentEntity();
        draft.id = UUID.randomUUID();
        draft.courseId = courseId;
        draft.name = "课程";
        draft.intro = "介绍";
        when(repo.draftContent(courseId)).thenReturn(Optional.of(draft));
        CoursePublicationEntity failed = new CoursePublicationEntity();
        failed.contentId = UUID.randomUUID();
        failed.status = "FAILED";
        failed.failureCode = "INDEX_FAILED";
        failed.attempt = 2;
        when(repo.latestPublication(courseId)).thenReturn(Optional.of(failed));
        var view = service.getDraft(teacher, courseId);
        assertThat(view.contentId()).isEqualTo(draft.id);
        assertThat(view.previouslyPublished()).isFalse();
        course.firstPublishedAt = Instant.now();
        var offline = service.getDraft(teacher, courseId);
        assertThat(offline.published()).isNull();
        assertThat(offline.previouslyPublished()).isTrue();
        assertThat(view.publication()).isNotNull();
        assertThat(view.publication().status()).isEqualTo("FAILED");
        assertThat(view.publication().failureCode()).isEqualTo("INDEX_FAILED");
        failed.status = "VERIFIED";
        assertThat(service.getDraft(teacher, courseId).publication()).isNull();
    }

    @Test
    void draftMaterialCreationUsesMaterialContractAndKeepsDraftRevision() {
        UUID courseId = UUID.randomUUID();
        editableCourse(courseId, 3);
        UUID materialId = UUID.randomUUID();
        UUID versionId = UUID.randomUUID();
        UUID fileId = UUID.randomUUID();
        UUID uploadId = UUID.randomUUID();
        UUID requestId = UUID.randomUUID();
        when(materials.createForDraft(eq(teacher.accountId()), eq(false), eq("新资料"), eq("说明"),
                any(MaterialPorts.FileInput.class), eq(requestId), any(Instant.class)))
                .thenReturn(new MaterialPorts.CreatedForDraft(materialId, versionId, fileId, uploadId, "a.pdf",
                        "https://example.invalid/put", Map.of("Content-Type", "application/pdf"),
                        Instant.parse("2026-12-11T04:00:00Z")));

        CourseViews.CreatedDraftMaterial created = service.createDraftMaterial(teacher, courseId,
                new CourseAuthoringService.DraftMaterialRequest("新资料", "说明",
                        new CourseAuthoringService.MaterialFileInput("a.pdf", "application/pdf", 12, "SHA-256",
                                "checksum")),
                requestId);

        assertThat(created.materialId()).isEqualTo(materialId);
        assertThat(created.versionId()).isEqualTo(versionId);
        assertThat(created.upload().fileId()).isEqualTo(fileId);
        assertThat(created.upload().uploadId()).isEqualTo(uploadId);
        verify(repo, org.mockito.Mockito.never()).bumpDraftRevision(any(), org.mockito.ArgumentMatchers.anyLong(),
                any());
    }

    @Test
    void draftViewShowsSharedMaterialWaitingForTargetVersion() {
        UUID courseId = UUID.randomUUID();
        editableCourse(courseId, 2);
        CourseContentEntity draft = new CourseContentEntity();
        draft.id = UUID.randomUUID();
        draft.courseId = courseId;
        draft.name = "课程";
        draft.intro = "介绍";
        UUID materialId = UUID.randomUUID();
        UUID versionId = UUID.randomUUID();
        CourseBindingEntity binding = new CourseBindingEntity();
        binding.id = UUID.randomUUID();
        binding.contentId = draft.id;
        binding.targetType = "COURSE";
        binding.materialId = materialId;
        when(repo.draftContent(courseId)).thenReturn(Optional.of(draft));
        when(repo.bindings(draft.id)).thenReturn(List.of(binding));
        when(repo.activeBindingCourseCount(materialId)).thenReturn(2L);
        when(materials.inspectDraftMaterials(eq(teacher.accountId()), eq(false), eq(List.of(materialId))))
                .thenReturn(List.of(new MaterialPorts.DraftMaterial(materialId, "共享资料", materialId,
                        "a.pdf", "application/pdf", UUID.randomUUID(), 1, versionId, 2, "APPROVED_PENDING_PUBLICATION",
                        UUID.randomUUID(), "CONFIRMED", "READY", false, true)));

        var view = service.getDraft(teacher, courseId);

        assertThat(view.materials()).singleElement().satisfies(material -> {
            assertThat(material.materialId()).isEqualTo(materialId);
            assertThat(material.shared()).isTrue();
            assertThat(material.waitingForTargetVersion()).isTrue();
            assertThat(material.targetVersionStatus()).isEqualTo("APPROVED_PENDING_PUBLICATION");
            assertThat(material.inCurrentReview()).isFalse();
        });
        var open = new CourseReviewRequestEntity();
        open.id = UUID.randomUUID();
        open.type = "UPDATE_PUBLISH";
        open.targetRevision = 2L;
        var attachment = new CourseReviewMaterialEntity();
        attachment.materialId = materialId;
        attachment.materialVersionId = versionId;
        when(repo.openRequest(courseId)).thenReturn(Optional.of(open));
        when(repo.reviewMaterials(open.id)).thenReturn(List.of(attachment));
        assertThat(service.getDraft(teacher, courseId).materials().getFirst().inCurrentReview()).isTrue();
        attachment.materialVersionId = UUID.randomUUID();
        assertThat(service.getDraft(teacher, courseId).materials().getFirst().inCurrentReview()).isFalse();
    }

}
