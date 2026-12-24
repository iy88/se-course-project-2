package io.github.iy88.project2.course;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyBoolean;
import static org.mockito.ArgumentMatchers.anyCollection;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.atLeastOnce;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

import io.github.iy88.project2.contracts.course.MaterialPorts;
import java.time.Instant;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.UUID;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.mockito.ArgumentCaptor;
import org.springframework.context.ApplicationEventPublisher;

class CourseTaxonomyMaintainerTest {
    private final CourseRepository repo = mock(CourseRepository.class);
    private final CourseAccountNames names = mock(CourseAccountNames.class);
    private final MaterialPorts materials = mock(MaterialPorts.class);
    private final CourseAuthoringService service = CourseTestSupport.authoring(repo, names, materials);
    private final CourseSupport.Actor teacher = new CourseSupport.Actor(UUID.randomUUID(), "TEACHER", false);
    private final CourseSupport.Actor admin = new CourseSupport.Actor(UUID.randomUUID(), "ADMIN", true);
    private final UUID courseId = UUID.randomUUID();
    private final CourseContentEntity draft = new CourseContentEntity();
    private final CourseEntity course = new CourseEntity();

    @BeforeEach
    void setUp() {
        course.id = courseId;
        course.name = "课程";
        course.createdBy = teacher.accountId();
        course.draftRevision = 1;
        course.updatedAt = Instant.now();
        draft.id = UUID.randomUUID();
        draft.courseId = courseId;
        draft.name = "课程";
        draft.intro = "介绍";
        when(names.displayNames(anyCollection())).thenAnswer(invocation -> {
            Map<UUID, String> result = new HashMap<>();
            for (Object id : invocation.getArgument(0, java.util.Collection.class)) {
                result.put((UUID) id, "用户");
            }
            return result;
        });
        when(names.eligibleMaintainer(any())).thenReturn(true);
        when(repo.course(courseId, false)).thenReturn(Optional.of(course));
        when(repo.isMaintainer(courseId, teacher.accountId())).thenReturn(true);
        when(repo.bumpDraftRevision(eq(courseId), eq(1L), any())).thenReturn(1);
        when(repo.draftContent(courseId)).thenReturn(Optional.of(draft));
        when(repo.chapters(draft.id)).thenReturn(List.of());
        when(repo.sections(draft.id)).thenReturn(List.of());
        when(repo.bindings(draft.id)).thenReturn(List.of());
        when(repo.contentTags(draft.id)).thenReturn(List.of());
        when(repo.categoryRenames(draft.id)).thenReturn(List.of());
        when(repo.tagRenames(draft.id)).thenReturn(List.of());
        when(repo.maintainers(courseId)).thenReturn(List.of());
    }

    @Test
    void createValidatesNameAndCreatesDraftWithOwnerMaintainer() {
        assertFailure(() -> service.create(teacher, new CourseAuthoringService.CreateRequest(" ", null)),
                "INVALID_COURSE_NAME");
        assertFailure(() -> service.create(teacher,
                new CourseAuthoringService.CreateRequest("x".repeat(121), null)), "INVALID_COURSE_NAME");
        var created = service.create(teacher, new CourseAuthoringService.CreateRequest(" 新课程 ", null));
        assertThat(created.draftRevision()).isZero();
        verify(repo, atLeastOnce()).persist(any());
        verify(repo).flush();
    }

    @Test
    void listMineAndDraftViewCoverPublishedOpenAndOfflineStates() {
        CourseEntity other = new CourseEntity();
        other.id = UUID.randomUUID();
        other.name = "另一门";
        other.draftRevision = 2;
        other.updatedAt = Instant.now();
        CourseReviewRequestEntity open = new CourseReviewRequestEntity();
        open.id = UUID.randomUUID();
        open.type = "UPDATE_PUBLISH";
        open.targetRevision = 1;
        open.submittedAt = Instant.now();
        when(repo.maintainedCourses(teacher.accountId(), "课")).thenReturn(List.of(course, other));
        when(repo.openRequest(courseId)).thenReturn(Optional.of(open));
        var page = service.listMine(teacher, "课", 1, 10);
        assertThat(page.total()).isEqualTo(2);
        assertThat(page.items()).hasSize(2);
        assertThat(page.items().getFirst().openReviewRequestId()).isEqualTo(open.id);

        UUID publishedId = UUID.randomUUID();
        course.currentPublishedContentId = publishedId;
        CourseContentEntity published = new CourseContentEntity();
        published.id = publishedId;
        published.createdAt = Instant.now();
        when(repo.content(publishedId)).thenReturn(Optional.of(published));
        UUID categoryId = UUID.randomUUID();
        draft.categoryId = categoryId;
        CourseCategoryEntity category = category(categoryId, "分类", "ACTIVE");
        CourseTagEntity tag = tag(UUID.randomUUID(), "标签", "ACTIVE");
        CourseContentTagEntity tagRow = new CourseContentTagEntity();
        tagRow.id = UUID.randomUUID();
        tagRow.contentId = draft.id;
        tagRow.tagId = tag.id;
        CourseSectionEntity section = section(draft.id, UUID.randomUUID());
        CourseChapterEntity chapter = new CourseChapterEntity();
        chapter.id = UUID.randomUUID();
        chapter.chapterId = UUID.randomUUID();
        chapter.contentId = draft.id;
        chapter.seq = 0;
        chapter.title = "章";
        section.chapterId = chapter.chapterId;
        CourseBindingEntity binding = new CourseBindingEntity();
        binding.id = UUID.randomUUID();
        binding.contentId = draft.id;
        binding.targetType = "SECTION";
        binding.targetId = section.sectionId;
        binding.materialId = UUID.randomUUID();
        when(repo.contentTags(draft.id)).thenReturn(List.of(tagRow));
        when(repo.category(categoryId, false)).thenReturn(Optional.of(category));
        when(repo.tag(tag.id, false)).thenReturn(Optional.of(tag));
        when(repo.chapters(draft.id)).thenReturn(List.of(chapter));
        when(repo.sections(draft.id)).thenReturn(List.of(section));
        when(repo.bindings(draft.id)).thenReturn(List.of(binding));
        when(materials.activeProjection(any())).thenReturn(List.of(new MaterialPorts.ActiveMaterial(
                binding.materialId, UUID.randomUUID(), 1, 1, "fp", "资料名")));
        when(repo.maintainers(courseId)).thenReturn(List.of(maintainer(teacher.accountId())));
        var view = service.getDraft(teacher, courseId);
        assertThat(view.published()).isNotNull();
        assertThat(view.bindings()).singleElement().satisfies(item -> {
            assertThat(item.materialName()).isEqualTo("资料名");
            assertThat(item.materialOpenable()).isTrue();
        });
        assertThat(view.chapters()).singleElement().satisfies(item ->
                assertThat(item.sections()).singleElement().satisfies(sec ->
                        assertThat(sec.bindingCount()).isEqualTo(1)));
        assertThat(view.openReviewRequest().requestId()).isEqualTo(open.id);

        open.type = "OFFLINE";
        course.currentPublishedContentId = null;
        when(repo.contentTags(draft.id)).thenReturn(List.of());
        when(repo.bindings(draft.id)).thenReturn(List.of());
        when(repo.maintainers(courseId)).thenReturn(List.of());
        draft.categoryId = null;
        var offlineView = service.getDraft(teacher, courseId);
        assertThat(offlineView.openReviewRequest()).isNull();
        assertThat(offlineView.pendingOfflineRequest().requestId()).isEqualTo(open.id);
        assertThat(offlineView.published()).isNull();
    }

    @Test
    void saveTaxonomyCreatesSelectsAndRenamesEntries() {
        UUID newCategoryRef = UUID.randomUUID();
        UUID newTagRef = UUID.randomUUID();
        UUID existingTagId = UUID.randomUUID();
        UUID categoryId = UUID.randomUUID();
        UUID renameTagId = UUID.randomUUID();
        when(repo.directoryNameExists(any(), any(), any())).thenReturn(false);
        CourseCategoryEntity existingCategory = category(categoryId, "旧分类", "ACTIVE");
        CourseTagEntity existingTag = tag(existingTagId, "标签", "ACTIVE");
        CourseTagEntity renameTag = tag(renameTagId, "旧标签", "ACTIVE");
        when(repo.category(categoryId, false)).thenReturn(Optional.of(existingCategory));
        when(repo.tag(existingTagId, false)).thenReturn(Optional.of(existingTag));
        when(repo.tag(renameTagId, false)).thenReturn(Optional.of(renameTag));
        var request = new CourseAuthoringService.TaxonomyRequest(1,
                new CourseAuthoringService.TargetInput(categoryId, null),
                List.of(new CourseAuthoringService.TargetInput(existingTagId, null)),
                new CourseAuthoringService.CreateDirectoryInput(newCategoryRef, "新分类"),
                List.of(new CourseAuthoringService.CreateDirectoryInput(newTagRef, "新标签")),
                new CourseAuthoringService.RenameDirectoryInput(categoryId, 1, "改名分类"),
                List.of(new CourseAuthoringService.RenameDirectoryInput(renameTagId, 1, "改名标签")));
        var view = service.saveTaxonomy(teacher, courseId, request);
        assertThat(view.draftRevision()).isEqualTo(2);
        assertThat(draft.categoryId).isEqualTo(categoryId);
        verify(repo).deleteContentTags(draft.id);
        verify(repo).persist(any(CourseContentTagEntity.class));
        verify(repo).persist(any(CourseCategoryRenameProposalEntity.class));
        verify(repo).persist(any(CourseTagRenameProposalEntity.class));
        verify(repo, atLeastOnce()).flush();
    }

    @Test
    void saveTaxonomyRejectsUnavailableTargetsAndDuplicates() {
        UUID categoryId = UUID.randomUUID();
        UUID tagId = UUID.randomUUID();
        CourseCategoryEntity disabledCategory = category(categoryId, "停用", "DISABLED");
        when(repo.category(categoryId, false)).thenReturn(Optional.of(disabledCategory));
        assertFailure(() -> saveTaxonomy(new CourseAuthoringService.TaxonomyRequest(1,
                new CourseAuthoringService.TargetInput(categoryId, null), List.of(), null, null, null, null)),
                "DIRECTORY_UNAVAILABLE");
        CourseTagEntity tag = tag(tagId, "标签", "DISABLED");
        when(repo.tag(tagId, false)).thenReturn(Optional.of(tag));
        assertFailure(() -> saveTaxonomy(new CourseAuthoringService.TaxonomyRequest(1, null,
                List.of(new CourseAuthoringService.TargetInput(tagId, null)), null, null, null, null)),
                "DIRECTORY_UNAVAILABLE");
        assertFailure(() -> saveTaxonomy(new CourseAuthoringService.TaxonomyRequest(1,
                new CourseAuthoringService.TargetInput(null, UUID.randomUUID()), null, null, null, null, null)),
                "DIRECTORY_NOT_FOUND");
        assertFailure(() -> saveTaxonomy(new CourseAuthoringService.TaxonomyRequest(1, null,
                List.of(new CourseAuthoringService.TargetInput(null, UUID.randomUUID())), null, null, null, null)),
                "DIRECTORY_NOT_FOUND");
        CourseCategoryEntity active = category(categoryId, "已有", "ACTIVE");
        when(repo.category(categoryId, false)).thenReturn(Optional.of(active));
        when(repo.directoryNameExists(any(), any(), any())).thenReturn(true);
        assertFailure(() -> saveTaxonomy(new CourseAuthoringService.TaxonomyRequest(1, null, null,
                new CourseAuthoringService.CreateDirectoryInput(UUID.randomUUID(), "新分类"), null, null, null)),
                "DIRECTORY_NAME_EXISTS");
        assertFailure(() -> saveTaxonomy(new CourseAuthoringService.TaxonomyRequest(1, null, null, null,
                List.of(new CourseAuthoringService.CreateDirectoryInput(UUID.randomUUID(), "新标签")), null, null)),
                "DIRECTORY_NAME_EXISTS");
        when(repo.directoryNameExists(any(), any(), any())).thenReturn(false);
        assertFailure(() -> saveTaxonomy(new CourseAuthoringService.TaxonomyRequest(1, null, null, null, null,
                new CourseAuthoringService.RenameDirectoryInput(UUID.randomUUID(), 1, "名"), null)),
                "DIRECTORY_NOT_FOUND");
        assertFailure(() -> saveTaxonomy(new CourseAuthoringService.TaxonomyRequest(1, null, null, null, null, null,
                List.of(new CourseAuthoringService.RenameDirectoryInput(UUID.randomUUID(), 1, "名")))),
                "DIRECTORY_NOT_FOUND");
    }

    @Test
    void getTaxonomyListTaxonomyAndManageDirectoryBranches() {
        UUID categoryId = UUID.randomUUID();
        UUID tagId = UUID.randomUUID();
        draft.categoryId = categoryId;
        CourseCategoryEntity activeCategory = category(categoryId, "分类", "ACTIVE");
        activeCategory.directoryRevision = 2;
        CourseTagEntity activeTag = tag(tagId, "标签", "ACTIVE");
        activeTag.directoryRevision = 0;
        CourseContentTagEntity contentTag = new CourseContentTagEntity();
        contentTag.id = UUID.randomUUID();
        contentTag.contentId = draft.id;
        contentTag.tagId = tagId;
        CourseContentTagEntity missingTag = new CourseContentTagEntity();
        missingTag.id = UUID.randomUUID();
        missingTag.contentId = draft.id;
        missingTag.tagId = UUID.randomUUID();
        CourseCategoryRenameProposalEntity categoryRename = new CourseCategoryRenameProposalEntity();
        categoryRename.id = UUID.randomUUID();
        categoryRename.contentId = draft.id;
        categoryRename.directoryId = categoryId;
        categoryRename.expectedDirectoryRevision = 2;
        categoryRename.proposedName = "新分类";
        CourseTagRenameProposalEntity tagRename = new CourseTagRenameProposalEntity();
        tagRename.id = UUID.randomUUID();
        tagRename.contentId = draft.id;
        tagRename.directoryId = tagId;
        tagRename.expectedDirectoryRevision = 0;
        tagRename.proposedName = "新标签";
        when(repo.category(categoryId, false)).thenReturn(Optional.of(activeCategory));
        when(repo.tag(tagId, false)).thenReturn(Optional.of(activeTag));
        when(repo.contentTags(draft.id)).thenReturn(List.of(contentTag, missingTag));
        when(repo.categoryRenames(draft.id)).thenReturn(List.of(categoryRename));
        when(repo.tagRenames(draft.id)).thenReturn(List.of(tagRename));
        var view = service.getTaxonomy(teacher, courseId);
        assertThat(view.category().name()).isEqualTo("分类");
        assertThat(view.tags()).singleElement().satisfies(tag -> assertThat(tag.name()).isEqualTo("标签"));
        assertThat(view.renameCategory().name()).isEqualTo("新分类");
        assertThat(view.renameTags()).singleElement();

        activeCategory.sortOrder = 41;
        activeTag.sortOrder = 23;
        when(repo.categories("k", true)).thenReturn(List.of(activeCategory));
        assertThat(service.listTaxonomy("category", "k", 1, 10).items().getFirst().sortOrder()).isEqualTo(41);
        when(repo.tags("k", true)).thenReturn(List.of(activeTag));
        assertThat(service.listTaxonomy("tag", "k", 1, 10).items().getFirst().sortOrder()).isEqualTo(23);

        when(repo.category(categoryId, true)).thenReturn(Optional.of(activeCategory));
        assertFailure(() -> service.manageDirectory(teacher, "category", categoryId,
                new CourseAuthoringService.AdminDirectoryRequest(2, false, 1)), "FORBIDDEN");
        assertFailure(() -> service.manageDirectory(admin, "category", UUID.randomUUID(),
                new CourseAuthoringService.AdminDirectoryRequest(2, false, 1)), "DIRECTORY_NOT_FOUND");
        assertFailure(() -> service.manageDirectory(admin, "category", categoryId,
                new CourseAuthoringService.AdminDirectoryRequest(1, false, 1)), "DIRECTORY_REVISION_CONFLICT");
        when(repo.publishedCourses()).thenReturn(List.of(row(categoryId)));
        assertFailure(() -> service.manageDirectory(admin, "category", categoryId,
                new CourseAuthoringService.AdminDirectoryRequest(2, true, null)), "DIRECTORY_IN_USE");
        var updated = service.manageDirectory(admin, "category", categoryId,
                new CourseAuthoringService.AdminDirectoryRequest(2, false, 7));
        assertThat(updated.status()).isEqualTo("ACTIVE");
        assertThat(updated.sortOrder()).isEqualTo(7);
        assertThat(activeCategory.sortOrder).isEqualTo(7);
        assertThat(activeCategory.directoryRevision).isEqualTo(3);

        when(repo.tag(tagId, true)).thenReturn(Optional.of(activeTag));
        assertFailure(() -> service.manageDirectory(admin, "tag", UUID.randomUUID(),
                new CourseAuthoringService.AdminDirectoryRequest(0, false, 1)), "DIRECTORY_NOT_FOUND");
        var updatedTag = service.manageDirectory(admin, "tag", tagId,
                new CourseAuthoringService.AdminDirectoryRequest(0, true, 3));
        assertThat(updatedTag.status()).isEqualTo("DISABLED");
        assertThat(updatedTag.sortOrder()).isEqualTo(3);
        var reordered = service.manageDirectory(admin, "tag", tagId,
                new CourseAuthoringService.AdminDirectoryRequest(1, null, 11));
        assertThat(reordered.status()).isEqualTo("DISABLED");
        assertThat(reordered.sortOrder()).isEqualTo(11);
        activeTag.status = "PROPOSED";
        var pending = service.manageDirectory(admin, "tag", tagId,
                new CourseAuthoringService.AdminDirectoryRequest(2, null, 0));
        assertThat(pending.status()).isEqualTo("PROPOSED");
        assertThat(pending.sortOrder()).isZero();
        assertFailure(() -> service.manageDirectory(admin, "tag", tagId,
                new CourseAuthoringService.AdminDirectoryRequest(3, null, -1)), "INVALID_REQUEST");
    }

    @Test
    void changeMaintainersValidatesAndAppliesAddsAndRemovals() {
        UUID other = UUID.randomUUID();
        assertFailure(() -> service.changeMaintainers(teacher, courseId,
                new CourseAuthoringService.MaintainerRequest(List.of(other), List.of(other))),
                "INVALID_MAINTAINER_CHANGE");
        assertFailure(() -> service.changeMaintainers(teacher, courseId,
                new CourseAuthoringService.MaintainerRequest(List.of(), List.of(other))), "FORBIDDEN");

        CourseMaintainerEntity own = maintainer(teacher.accountId());
        CourseMaintainerEntity otherRow = maintainer(other);
        when(repo.maintainers(courseId)).thenReturn(List.of(own, otherRow), List.of());
        var removed = service.changeMaintainers(admin, courseId,
                new CourseAuthoringService.MaintainerRequest(List.of(), List.of(other, teacher.accountId())));
        assertThat(removed.maintainers()).isEmpty();
        verify(repo).remove(otherRow);
        verify(repo).remove(own);

        when(repo.maintainers(courseId)).thenReturn(List.of());
        UUID candidate = UUID.randomUUID();
        when(names.eligibleMaintainer(candidate)).thenReturn(false);
        assertFailure(() -> service.changeMaintainers(admin, courseId,
                new CourseAuthoringService.MaintainerRequest(List.of(candidate), List.of())),
                "MAINTAINER_NOT_ELIGIBLE");
        when(names.eligibleMaintainer(candidate)).thenReturn(true);
        when(repo.maintainers(courseId)).thenReturn(List.of(), List.of(maintainer(candidate), maintainer(teacher.accountId())));
        var added = service.changeMaintainers(admin, courseId,
                new CourseAuthoringService.MaintainerRequest(List.of(candidate, teacher.accountId()),
                        List.of()));
        assertThat(added.maintainers()).hasSize(2);
        verify(repo, atLeastOnce()).persist(any(CourseMaintainerEntity.class));
    }

    @Test
    void changeMaintainersPublishesTypedFactForFeedbackRecheck() {
        ApplicationEventPublisher events = mock(ApplicationEventPublisher.class);
        CourseAuthoringService publishing = new CourseAuthoringService(repo, names, materials,
                CourseTestSupport.workflow(repo, names), events);
        CourseMaintainerEntity own = maintainer(teacher.accountId());
        when(repo.maintainers(courseId)).thenReturn(List.of(own), List.of());
        when(repo.openMaintenanceItemsForCourse(courseId)).thenReturn(List.of());

        publishing.changeMaintainers(admin, courseId,
                new CourseAuthoringService.MaintainerRequest(List.of(), List.of(teacher.accountId())));

        ArgumentCaptor<Object> published = ArgumentCaptor.forClass(Object.class);
        verify(events).publishEvent(published.capture());
        assertThat(published.getValue()).isInstanceOfSatisfying(CourseMaintainersChanged.class, event -> {
            assertThat(event.courseId()).isEqualTo(courseId);
            assertThat(event.actorId()).isEqualTo(admin.accountId());
            assertThat(event.removed()).containsExactly(teacher.accountId());
            assertThat(event.added()).isEmpty();
        });
    }

    private CourseViews.TaxonomyView saveTaxonomy(CourseAuthoringService.TaxonomyRequest request) {
        return service.saveTaxonomy(teacher, courseId, request);
    }

    private static void assertFailure(org.assertj.core.api.ThrowableAssert.ThrowingCallable action, String code) {
        assertThatThrownBy(action).isInstanceOfSatisfying(CourseFailure.class,
                failure -> assertThat(failure.code()).isEqualTo(code));
    }

    private static CourseCategoryEntity category(UUID id, String name, String status) {
        CourseCategoryEntity category = new CourseCategoryEntity();
        category.id = id;
        category.name = name;
        category.normalizedName = name;
        category.status = status;
        category.updatedAt = Instant.now();
        return category;
    }

    private static CourseTagEntity tag(UUID id, String name, String status) {
        CourseTagEntity tag = new CourseTagEntity();
        tag.id = id;
        tag.name = name;
        tag.normalizedName = name;
        tag.status = status;
        tag.updatedAt = Instant.now();
        return tag;
    }

    private static CourseSectionEntity section(UUID contentId, UUID sectionId) {
        CourseSectionEntity section = new CourseSectionEntity();
        section.id = UUID.randomUUID();
        section.sectionId = sectionId;
        section.contentId = contentId;
        section.seq = 0;
        section.title = "节";
        section.bodyMarkdown = "";
        return section;
    }

    private static CourseMaintainerEntity maintainer(UUID accountId) {
        CourseMaintainerEntity entity = new CourseMaintainerEntity();
        entity.id = UUID.randomUUID();
        entity.courseId = UUID.randomUUID();
        entity.accountId = accountId;
        return entity;
    }

    private static CoursePublicRow row(UUID categoryId) {
        return new CoursePublicRow(UUID.randomUUID(), UUID.randomUUID(), 0, Instant.now(), "课程", "介绍",
                categoryId, null);
    }
}
