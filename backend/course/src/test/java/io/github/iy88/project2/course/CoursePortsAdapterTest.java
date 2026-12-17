package io.github.iy88.project2.course;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.atLeastOnce;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.mockito.Mockito.when;

import io.github.iy88.project2.contracts.course.CoursePorts;
import io.github.iy88.project2.contracts.course.CoursePorts.ActiveCourseIdentity;
import io.github.iy88.project2.contracts.course.CoursePorts.BrowseFilter;
import io.github.iy88.project2.contracts.course.CoursePorts.BrowsePage;
import io.github.iy88.project2.contracts.course.CoursePorts.DraftAccessContext;
import io.github.iy88.project2.contracts.course.CoursePorts.SectionContext;
import io.github.iy88.project2.contracts.course.CoursePorts.Subject;
import io.github.iy88.project2.contracts.course.FeedbackPorts;
import io.github.iy88.project2.contracts.course.FeedbackPorts.RelatedMaterial;
import io.github.iy88.project2.contracts.course.FeedbackPorts.Target;
import io.github.iy88.project2.contracts.course.FeedbackPorts.TargetType;
import io.github.iy88.project2.contracts.course.LearningPorts;
import io.github.iy88.project2.contracts.course.LearningPorts.SectionKey;
import io.github.iy88.project2.contracts.course.MaterialPorts;
import io.github.iy88.project2.contracts.course.PublicCourseTagPort;
import io.github.iy88.project2.contracts.course.PublicationPort;
import java.nio.charset.StandardCharsets;
import java.time.Instant;
import java.util.ArrayList;
import java.util.Base64;
import java.util.Collection;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.UUID;
import org.assertj.core.api.ThrowableAssert.ThrowingCallable;
import org.junit.jupiter.api.Test;
import org.mockito.ArgumentCaptor;
import org.springframework.beans.factory.ObjectProvider;

class CoursePortsAdapterTest {
    private static final UUID ADMIN = id(900);
    private static final UUID TEACHER = id(901);
    private static final Instant NOW = Instant.parse("2026-12-01T00:00:00Z");

    private final CourseRepository repo = mock(CourseRepository.class);
    private final MaterialPorts materials = mock(MaterialPorts.class);
    private final CourseIndexOutbox indexOutbox = mock(CourseIndexOutbox.class);
    private final TestNames names = new TestNames();

    @SuppressWarnings("unchecked")
    private static <T> ObjectProvider<T> provider(T value) {
        ObjectProvider<T> provider = mock(ObjectProvider.class);
        when(provider.getIfAvailable()).thenReturn(value);
        return provider;
    }

    private CoursePortsAdapter adapter() {
        return new CoursePortsAdapter(repo, provider(names), provider(materials), provider(null), indexOutbox);
    }

    private CoursePortsAdapter adapterWithoutAccounts() {
        return new CoursePortsAdapter(repo, provider(null), provider(materials), provider(null), indexOutbox);
    }

    private static UUID id(int suffix) {
        return UUID.fromString(String.format("00000000-0000-4000-8000-%012d", suffix));
    }

    private static String urlBase64(String value) {
        return Base64.getUrlEncoder().withoutPadding()
                .encodeToString(value.getBytes(StandardCharsets.UTF_8));
    }

    private static String offsetCursor(int offset) {
        return urlBase64(Integer.toString(offset));
    }

    private static CourseEntity course(UUID courseId, UUID publishedContentId) {
        CourseEntity course = new CourseEntity();
        course.id = courseId;
        course.name = "课程";
        course.currentPublishedContentId = publishedContentId;
        course.draftRevision = 3;
        course.publicationEpoch = 2;
        course.createdBy = TEACHER;
        return course;
    }

    private static CourseContentEntity content(UUID contentId, UUID courseId, String name, String intro) {
        CourseContentEntity content = new CourseContentEntity();
        content.id = contentId;
        content.courseId = courseId;
        content.kind = "PUBLISHED";
        content.revision = 4;
        content.name = name;
        content.intro = intro;
        return content;
    }

    private static CourseChapterEntity chapter(UUID contentId, UUID chapterId, int seq, String title) {
        CourseChapterEntity chapter = new CourseChapterEntity();
        chapter.id = UUID.randomUUID();
        chapter.contentId = contentId;
        chapter.chapterId = chapterId;
        chapter.seq = seq;
        chapter.title = title;
        return chapter;
    }

    private static CourseSectionEntity section(UUID contentId, UUID chapterId, UUID sectionId, int seq,
            String title, String body) {
        CourseSectionEntity section = new CourseSectionEntity();
        section.id = UUID.randomUUID();
        section.contentId = contentId;
        section.chapterId = chapterId;
        section.sectionId = sectionId;
        section.seq = seq;
        section.title = title;
        section.bodyMarkdown = body;
        return section;
    }

    private static CourseBindingEntity binding(UUID contentId, String targetType, UUID targetId, UUID materialId) {
        CourseBindingEntity binding = new CourseBindingEntity();
        binding.id = UUID.randomUUID();
        binding.contentId = contentId;
        binding.targetType = targetType;
        binding.targetId = targetId;
        binding.materialId = materialId;
        binding.createdBy = TEACHER;
        binding.createdAt = NOW;
        return binding;
    }

    private static CourseSectionReferenceEntity reference(UUID contentId, UUID sectionId, UUID referenceId,
            UUID logicalFileId, UUID materialId, String displayMode) {
        CourseSectionReferenceEntity reference = new CourseSectionReferenceEntity();
        reference.id = UUID.randomUUID();
        reference.contentId = contentId;
        reference.sectionId = sectionId;
        reference.referenceId = referenceId;
        reference.logicalFileId = logicalFileId;
        reference.materialId = materialId;
        reference.displayMode = displayMode;
        return reference;
    }

    private static CoursePublicRow row(UUID courseId, UUID contentId, UUID categoryId, String name, String intro) {
        return new CoursePublicRow(courseId, contentId, 2L, NOW, name, intro, categoryId);
    }

    private static CourseCategoryEntity category(UUID id, String name, String status) {
        CourseCategoryEntity category = new CourseCategoryEntity();
        category.id = id;
        category.name = name;
        category.normalizedName = name.toLowerCase();
        category.status = status;
        return category;
    }

    private static CourseTagEntity tag(UUID id, String name, String status) {
        CourseTagEntity tag = new CourseTagEntity();
        tag.id = id;
        tag.name = name;
        tag.normalizedName = name.toLowerCase();
        tag.status = status;
        return tag;
    }

    private static CourseContentTagEntity contentTag(UUID contentId, UUID tagId) {
        CourseContentTagEntity row = new CourseContentTagEntity();
        row.id = UUID.randomUUID();
        row.contentId = contentId;
        row.tagId = tagId;
        return row;
    }

    private static CourseMaintainerEntity maintainer(UUID courseId, UUID accountId) {
        CourseMaintainerEntity maintainer = new CourseMaintainerEntity();
        maintainer.id = UUID.randomUUID();
        maintainer.courseId = courseId;
        maintainer.accountId = accountId;
        return maintainer;
    }

    private static CoursePublicationEntity publication(UUID contentId, UUID courseId, long epoch, UUID expected,
            String status, long attempt) {
        CoursePublicationEntity publication = new CoursePublicationEntity();
        publication.contentId = contentId;
        publication.courseId = courseId;
        publication.candidateRevision = 1;
        publication.expectedPublishedContentId = expected;
        publication.publicationEpoch = epoch;
        publication.status = status;
        publication.attempt = attempt;
        publication.createdAt = NOW;
        publication.updatedAt = NOW;
        return publication;
    }

    private static PublicationPort.ExecutionKey execution(UUID courseId, UUID contentId, long epoch) {
        return new PublicationPort.ExecutionKey(new PublicationPort.Candidate(PublicationPort.Kind.COURSE,
                courseId, contentId, epoch, "digest"), 1L);
    }

    private static void assertFailure(ThrowingCallable call, int status, String code) {
        assertThatThrownBy(call).isInstanceOfSatisfying(CourseFailure.class, failure -> {
            assertThat(failure.status()).isEqualTo(status);
            assertThat(failure.code()).isEqualTo(code);
        });
    }

    private List<Object> persisted() {
        ArgumentCaptor<Object> captor = ArgumentCaptor.forClass(Object.class);
        verify(repo, atLeastOnce()).persist(captor.capture());
        return captor.getAllValues();
    }

    @SuppressWarnings("unchecked")
    private <T> List<T> persisted(Class<T> type) {
        List<T> values = new ArrayList<>();
        for (Object value : persisted()) {
            if (type.isInstance(value)) {
                values.add((T) value);
            }
        }
        return values;
    }

    @Test
    void frozenForIndexRejectsMissingContentAndCourse() {
        UUID courseId = id(1);
        UUID contentId = id(2);
        when(repo.content(contentId)).thenReturn(Optional.empty());
        assertFailure(() -> adapter().frozenForIndex(execution(courseId, contentId, 7)), 404,
                "PUBLICATION_NOT_FOUND");

        when(repo.content(contentId)).thenReturn(Optional.of(content(contentId, courseId, "课程", null)));
        when(repo.course(courseId, false)).thenReturn(Optional.empty());
        assertFailure(() -> adapter().frozenForIndex(execution(courseId, contentId, 7)), 404, "COURSE_NOT_FOUND");
    }

    @Test
    void frozenForIndexBuildsSectionsDigestAndExpectedPointer() {
        UUID courseId = id(1);
        UUID contentId = id(2);
        UUID chapterOne = id(3);
        UUID chapterTwo = id(4);
        UUID sectionOne = id(5);
        UUID sectionTwo = id(6);
        UUID expected = id(7);
        CourseContentEntity content = content(contentId, courseId, "课程", null);
        content.revision = 9;
        when(repo.content(contentId)).thenReturn(Optional.of(content));
        when(repo.course(courseId, false)).thenReturn(Optional.of(course(courseId, id(90))));
        when(repo.publication(contentId))
                .thenReturn(Optional.of(publication(contentId, courseId, 2, expected, "PENDING", 1)));
        when(repo.chapters(contentId)).thenReturn(List.of(chapter(contentId, chapterOne, 0, "第一章"),
                chapter(contentId, chapterTwo, 1, "第二章")));
        when(repo.sections(contentId)).thenReturn(
                List.of(section(contentId, chapterOne, sectionOne, 0, "第一节", "正文一"),
                        section(contentId, chapterTwo, sectionTwo, 0, "第二节", "正文二")));
        when(repo.bindings(contentId)).thenReturn(List.of(binding(contentId, "SECTION", sectionOne, id(50))));

        CoursePorts.FrozenCourse frozen = adapter().frozenForIndex(execution(courseId, contentId, 7));

        assertThat(frozen.identity()).isEqualTo(new ActiveCourseIdentity(courseId, contentId, 7L));
        assertThat(frozen.name()).isEqualTo("课程");
        assertThat(frozen.intro()).isNull();
        assertThat(frozen.taxonomyRevision()).isEqualTo(9);
        assertThat(frozen.inputDigest()).startsWith("sha256:");
        assertThat(frozen.expectedPublishedContentId()).isEqualTo(expected);
        assertThat(frozen.sections()).extracting(CoursePorts.IndexSection::sectionId)
                .containsExactly(sectionOne, sectionTwo);
        assertThat(frozen.sections().getFirst())
                .isEqualTo(new CoursePorts.IndexSection(chapterOne, "第一章", sectionOne, "第一节", "正文一"));
    }

    @Test
    void frozenForIndexFallsBackToCourseExpectedPointer() {
        UUID courseId = id(1);
        UUID contentId = id(2);
        UUID expected = id(3);
        when(repo.content(contentId)).thenReturn(Optional.of(content(contentId, courseId, "课程", "介绍")));
        when(repo.course(courseId, false)).thenReturn(Optional.of(course(courseId, expected)));
        when(repo.publication(contentId)).thenReturn(Optional.empty());
        when(repo.chapters(contentId)).thenReturn(List.of());
        when(repo.sections(contentId)).thenReturn(List.of());
        when(repo.bindings(contentId)).thenReturn(List.of(binding(contentId, "COURSE", null, id(50))));

        CoursePorts.FrozenCourse frozen = adapter().frozenForIndex(execution(courseId, contentId, 7));

        assertThat(frozen.intro()).isEqualTo("介绍");
        assertThat(frozen.expectedPublishedContentId()).isEqualTo(expected);
        assertThat(frozen.sections()).isEmpty();
        assertThat(frozen.inputDigest()).startsWith("sha256:");
    }

    @Test
    void activeProjectionReturnsEmptyWhenBothLookupsAreEmpty() {
        CoursePorts.ActiveProjection expected = new CoursePorts.ActiveProjection(List.of(), List.of(), List.of(),
                List.of());
        assertThat(adapter().activeProjection(null, null)).isEqualTo(expected);
        assertThat(adapter().activeProjection(List.of(), null)).isEqualTo(expected);
        assertThat(adapter().activeProjection(null, List.of())).isEqualTo(expected);
        assertThat(adapter().activeProjection(List.of(), List.of())).isEqualTo(expected);
        verifyNoInteractions(repo);
    }

    @Test
    void activeProjectionFindsPublishedCoursesAndBindingsByMaterialWhenCourseIdsAreEmpty() {
        UUID courseOne = id(1);
        UUID contentOne = id(11);
        UUID sectionOne = id(41);
        UUID materialOne = id(31);
        UUID materialTwo = id(32);
        when(repo.publishedCoursesByMaterials(Set.of(materialOne)))
                .thenReturn(List.of(row(courseOne, contentOne, null, "课程一", null)));
        when(repo.contentTags(contentOne)).thenReturn(List.of());
        when(repo.bindingsForContents(Set.of(contentOne))).thenReturn(List.of(
                binding(contentOne, "SECTION", sectionOne, materialOne),
                binding(contentOne, "SECTION", id(42), materialTwo)));
        when(repo.activeCategories()).thenReturn(List.of());
        when(repo.activeTags()).thenReturn(List.of());

        CoursePorts.ActiveProjection projection = adapter().activeProjection(List.of(), List.of(materialOne));

        assertThat(projection.courses()).extracting(CoursePorts.ActiveCourse::courseId)
                .containsExactly(courseOne);
        assertThat(projection.sectionBindings()).singleElement().satisfies(binding -> {
            assertThat(binding.materialId()).isEqualTo(materialOne);
            assertThat(binding.section()).isEqualTo(new SectionContext(courseOne, contentOne, sectionOne));
        });
        verify(repo, never()).publishedCourses(any());
    }

    @Test
    void activeProjectionProjectsCoursesTagsBindingsAndDirectories() {
        UUID courseOne = id(1);
        UUID courseTwo = id(2);
        UUID contentOne = id(11);
        UUID contentTwo = id(12);
        UUID tagOne = id(21);
        UUID tagTwo = id(22);
        UUID material = id(31);
        UUID section = id(41);
        when(repo.publishedCourses(List.of(courseOne, courseTwo)))
                .thenReturn(List.of(row(courseOne, contentOne, id(60), "课程一", "介绍一"),
                        row(courseTwo, contentTwo, id(61), "课程二", "介绍二")));
        when(repo.contentTags(contentOne)).thenReturn(List.of(contentTag(contentOne, tagOne),
                contentTag(contentOne, tagTwo)));
        when(repo.contentTags(contentTwo)).thenReturn(List.of());
        CourseBindingEntity sectionBinding = binding(contentOne, "SECTION", section, material);
        when(repo.bindingsForContents(any())).thenReturn(List.of(sectionBinding,
                binding(contentOne, "COURSE", null, id(32)), binding(contentTwo, "SECTION", id(42), id(33))));
        when(repo.activeCategories()).thenReturn(List.of(category(id(60), "分类", "ACTIVE")));
        when(repo.activeTags()).thenReturn(List.of(tag(tagOne, "标签一", "ACTIVE")));

        CoursePorts.ActiveProjection projection = adapter().activeProjection(List.of(courseOne, courseTwo), null);

        assertThat(projection.courses()).hasSize(2);
        assertThat(projection.courses().getFirst()).isEqualTo(new CoursePorts.ActiveCourse(courseOne, contentOne,
                2L, NOW, id(60), List.of(tagOne, tagTwo)));
        assertThat(projection.sectionBindings()).hasSize(2);
        assertThat(projection.sectionBindings().getFirst()).isEqualTo(new CoursePorts.Binding(sectionBinding.id,
                new SectionContext(courseOne, contentOne, section), material));
        assertThat(projection.categories()).containsExactly(new CoursePorts.DirectoryEntry(id(60), "分类"));
        assertThat(projection.tags()).containsExactly(new CoursePorts.DirectoryEntry(tagOne, "标签一"));
    }

    @Test
    void activeProjectionFiltersRowsAndBindingsByMaterial() {
        UUID courseOne = id(1);
        UUID courseTwo = id(2);
        UUID contentOne = id(11);
        UUID contentTwo = id(12);
        UUID materialOne = id(31);
        UUID materialTwo = id(32);
        uuidRowStubs(courseOne, contentOne, courseTwo, contentTwo);
        when(repo.bindings(contentOne)).thenReturn(List.of(binding(contentOne, "SECTION", id(41), materialOne)));
        when(repo.bindings(contentTwo)).thenReturn(List.of(binding(contentTwo, "SECTION", id(42), materialTwo)));
        when(repo.bindingsForContents(any())).thenReturn(List.of(
                binding(contentOne, "SECTION", id(41), materialOne),
                binding(contentOne, "SECTION", id(43), materialTwo)));
        when(repo.activeCategories()).thenReturn(List.of());
        when(repo.activeTags()).thenReturn(List.of());

        CoursePorts.ActiveProjection projection = adapter().activeProjection(List.of(courseOne, courseTwo),
                List.of(materialOne));

        assertThat(projection.courses()).extracting(CoursePorts.ActiveCourse::courseId).containsExactly(courseOne);
        assertThat(projection.sectionBindings()).singleElement()
                .satisfies(value -> assertThat(value.materialId()).isEqualTo(materialOne));
    }

    @Test
    void activeProjectionReturnsEmptyWhenNoPublishedRowsMatch() {
        UUID courseOne = id(1);
        UUID contentOne = id(11);
        when(repo.publishedCourses(List.of(courseOne))).thenReturn(List.of());
        assertThat(adapter().activeProjection(List.of(courseOne), null))
                .isEqualTo(new CoursePorts.ActiveProjection(List.of(), List.of(), List.of(), List.of()));
        verify(repo, never()).activeCategories();

        when(repo.publishedCourses(List.of(courseOne)))
                .thenReturn(List.of(row(courseOne, contentOne, null, "课程", null)));
        when(repo.bindings(contentOne)).thenReturn(List.of());
        assertThat(adapter().activeProjection(List.of(courseOne), List.of(id(31))))
                .isEqualTo(new CoursePorts.ActiveProjection(List.of(), List.of(), List.of(), List.of()));
    }

    private void uuidRowStubs(UUID courseOne, UUID contentOne, UUID courseTwo, UUID contentTwo) {
        when(repo.publishedCourses(List.of(courseOne, courseTwo)))
                .thenReturn(List.of(row(courseOne, contentOne, null, "课程一", null),
                        row(courseTwo, contentTwo, null, "课程二", null)));
        when(repo.contentTags(contentOne)).thenReturn(List.of());
        when(repo.contentTags(contentTwo)).thenReturn(List.of());
    }

    @Test
    void browseFiltersByCategoryTagAndPaginatesWithCursor() {
        UUID courseOne = id(1);
        UUID courseTwo = id(2);
        UUID courseThree = id(3);
        UUID contentOne = id(11);
        UUID contentTwo = id(12);
        UUID contentThree = id(13);
        UUID categoryOne = id(60);
        UUID categoryTwo = id(61);
        UUID tagOne = id(71);
        UUID tagTwo = id(72);
        when(repo.publishedCourses()).thenReturn(List.of(
                row(courseOne, contentOne, categoryOne, "课程一", "介绍一"),
                row(courseTwo, contentTwo, categoryOne, "课程二", "介绍二"),
                row(courseThree, contentThree, categoryTwo, "课程三", "介绍三")));
        when(repo.contentTags(contentOne)).thenReturn(List.of(contentTag(contentOne, tagOne)));
        when(repo.contentTags(contentTwo)).thenReturn(List.of(contentTag(contentTwo, tagTwo)));
        when(repo.contentTags(contentThree)).thenReturn(List.of(contentTag(contentThree, tagOne)));

        BrowsePage filtered = adapter().browse(new BrowseFilter(categoryOne, List.of(tagOne), null, 1));
        assertThat(filtered.items()).singleElement().satisfies(item -> {
            assertThat(item.name()).isEqualTo("课程一");
            assertThat(item.intro()).isEqualTo("介绍一");
            assertThat(item.cover()).isNull();
            assertThat(item.active().categoryId()).isEqualTo(categoryOne);
            assertThat(item.active().tagIds()).containsExactly(tagOne);
        });
        assertThat(filtered.nextCursor()).isNull();

        BrowsePage firstPage = adapter().browse(new BrowseFilter(null, null, null, 2));
        assertThat(firstPage.items()).extracting(CoursePorts.BrowseCourse::name)
                .containsExactly("课程一", "课程二");
        assertThat(firstPage.nextCursor()).isEqualTo(offsetCursor(2));
        BrowsePage secondPage = adapter().browse(new BrowseFilter(null, List.of(), firstPage.nextCursor(), 2));
        assertThat(secondPage.items()).extracting(CoursePorts.BrowseCourse::name).containsExactly("课程三");
        assertThat(secondPage.nextCursor()).isNull();

        assertThat(adapter().browse(new BrowseFilter(categoryTwo, null, null, 10)).items()).extracting(
                CoursePorts.BrowseCourse::name).containsExactly("课程三");
        assertThat(adapter().browse(new BrowseFilter(null, List.of(tagTwo), null, 10)).items()).extracting(
                CoursePorts.BrowseCourse::name).containsExactly("课程二");
        assertThat(adapter().browse(new BrowseFilter(null, List.of(id(99)), null, 10)).items()).isEmpty();
    }

    @Test
    void browseRejectsInvalidLimitAndCursors() {
        UUID courseOne = id(1);
        when(repo.publishedCourses()).thenReturn(List.of(
                row(courseOne, id(11), null, "课程一", null),
                row(id(2), id(12), null, "课程二", null)));
        assertFailure(() -> adapter().browse(new BrowseFilter(null, null, null, 0)), 400, "INVALID_REQUEST");
        assertFailure(() -> adapter().browse(new BrowseFilter(null, null, "%%%", 10)), 400, "INVALID_REQUEST");
        assertFailure(() -> adapter().browse(new BrowseFilter(null, null, urlBase64("abc"), 10)), 400,
                "INVALID_REQUEST");
        assertFailure(() -> adapter().browse(new BrowseFilter(null, null, offsetCursor(-1), 10)), 400,
                "INVALID_REQUEST");
        assertFailure(() -> adapter().browse(new BrowseFilter(null, null, offsetCursor(9), 10)), 400,
                "INVALID_REQUEST");
        BrowsePage atEnd = adapter().browse(new BrowseFilter(null, null, offsetCursor(2), 10));
        assertThat(atEnd.items()).isEmpty();
        assertThat(atEnd.nextCursor()).isNull();
    }

    @Test
    void resolveReferenceRejectsMissingCourseChangedContentAndMissingBinding() {
        UUID courseId = id(1);
        UUID contentId = id(2);
        UUID sectionId = id(3);
        UUID referenceId = id(4);
        SectionContext section = new SectionContext(courseId, contentId, sectionId);
        Subject viewer = new Subject(ADMIN);
        when(repo.course(courseId, false)).thenReturn(Optional.empty());
        assertFailure(() -> adapter().resolveReference(viewer, section, referenceId), 404, "COURSE_NOT_FOUND");

        when(repo.course(courseId, false)).thenReturn(Optional.of(course(courseId, id(99))));
        assertFailure(() -> adapter().resolveReference(viewer, section, referenceId), 409, "COURSE_CONTENT_CHANGED");

        when(repo.course(courseId, false)).thenReturn(Optional.of(course(courseId, contentId)));
        when(repo.reference(contentId, sectionId, referenceId)).thenReturn(Optional.empty());
        assertFailure(() -> adapter().resolveReference(viewer, section, referenceId), 404, "REFERENCE_NOT_FOUND");

        CourseSectionReferenceEntity reference = reference(contentId, sectionId, referenceId, id(5), id(6), "PDF");
        when(repo.reference(contentId, sectionId, referenceId)).thenReturn(Optional.of(reference));
        when(repo.bindings(contentId, "SECTION", sectionId))
                .thenReturn(List.of(binding(contentId, "SECTION", sectionId, id(7))));
        assertFailure(() -> adapter().resolveReference(viewer, section, referenceId), 404, "REFERENCE_NOT_FOUND");
    }

    @Test
    void resolveReferenceReturnsMatchingBindingLogicalFileAndDisplayMode() {
        UUID courseId = id(1);
        UUID contentId = id(2);
        UUID sectionId = id(3);
        UUID referenceId = id(4);
        UUID materialId = id(6);
        UUID logicalFileId = id(5);
        SectionContext section = new SectionContext(courseId, contentId, sectionId);
        when(repo.course(courseId, false)).thenReturn(Optional.of(course(courseId, contentId)));
        when(repo.reference(contentId, sectionId, referenceId))
                .thenReturn(Optional.of(reference(contentId, sectionId, referenceId, logicalFileId, materialId,
                        "PDF")));
        CourseBindingEntity match = binding(contentId, "SECTION", sectionId, materialId);
        when(repo.bindings(contentId, "SECTION", sectionId))
                .thenReturn(List.of(binding(contentId, "SECTION", sectionId, id(7)), match));

        CoursePorts.SectionReference resolved = adapter().resolveReference(new Subject(ADMIN), section, referenceId);

        assertThat(resolved.binding().bindingId()).isEqualTo(match.id);
        assertThat(resolved.binding().section()).isEqualTo(section);
        assertThat(resolved.binding().materialId()).isEqualTo(materialId);
        assertThat(resolved.logicalFileId()).isEqualTo(logicalFileId);
        assertThat(resolved.displayMode()).isEqualTo(CoursePorts.DisplayMode.PDF);
    }

    @Test
    void requireDraftAccessEnforcesCourseEditorDraftAndRevision() {
        UUID courseId = id(1);
        UUID contentId = id(2);
        Subject viewer = new Subject(TEACHER);
        DraftAccessContext draft = new DraftAccessContext(courseId, contentId, 3);
        when(repo.course(courseId, false)).thenReturn(Optional.empty());
        assertFailure(() -> adapter().requireDraftAccess(viewer, draft), 404, "COURSE_NOT_FOUND");

        CourseEntity course = course(courseId, id(99));
        when(repo.course(courseId, false)).thenReturn(Optional.of(course));
        when(repo.isMaintainer(courseId, TEACHER)).thenReturn(false);
        assertFailure(() -> adapter().requireDraftAccess(viewer, draft), 403, "FORBIDDEN");
        assertFailure(() -> adapterWithoutAccounts().requireDraftAccess(viewer, draft), 403, "FORBIDDEN");

        when(repo.isMaintainer(courseId, TEACHER)).thenReturn(true);
        when(repo.draftContent(courseId)).thenReturn(Optional.empty());
        assertFailure(() -> adapter().requireDraftAccess(viewer, draft), 404, "COURSE_DRAFT_NOT_FOUND");

        CourseContentEntity content = content(contentId, courseId, "课程", null);
        when(repo.draftContent(courseId)).thenReturn(Optional.of(content));
        assertFailure(() -> adapter().requireDraftAccess(viewer, new DraftAccessContext(courseId, id(88), 3)),
                409, "DRAFT_REVISION_CONFLICT");
        assertThatThrownBy(() -> adapter().requireDraftAccess(viewer, new DraftAccessContext(courseId, contentId,
                2))).isInstanceOfSatisfying(CourseFailure.class, failure -> {
                    assertThat(failure.code()).isEqualTo("DRAFT_REVISION_CONFLICT");
                    assertThat(failure.details()).containsEntry("draftRevision", 3L);
                });

        names.admins.add(ADMIN);
        adapter().requireDraftAccess(new Subject(ADMIN), draft);
        adapter().requireDraftAccess(viewer, draft);
    }

    @Test
    void resolveDraftReferenceRejectsMissingDraftReferenceAndBinding() {
        UUID courseId = id(1);
        UUID contentId = id(2);
        UUID sectionId = id(3);
        UUID referenceId = id(4);
        Subject viewer = new Subject(ADMIN);
        names.admins.add(ADMIN);
        CourseEntity course = course(courseId, contentId);
        CourseContentEntity content = content(contentId, courseId, "课程", null);
        DraftAccessContext draft = new DraftAccessContext(courseId, contentId, 3);
        when(repo.course(courseId, false)).thenReturn(Optional.of(course));
        when(repo.isMaintainer(courseId, ADMIN)).thenReturn(false);
        when(repo.draftContent(courseId)).thenReturn(Optional.of(content), Optional.empty());
        assertFailure(() -> adapter().resolveDraftReference(viewer, draft, sectionId, referenceId), 404,
                "COURSE_DRAFT_NOT_FOUND");

        when(repo.draftContent(courseId)).thenReturn(Optional.of(content));
        when(repo.reference(contentId, sectionId, referenceId)).thenReturn(Optional.empty());
        assertFailure(() -> adapter().resolveDraftReference(viewer, draft, sectionId, referenceId), 404,
                "REFERENCE_NOT_FOUND");

        when(repo.reference(contentId, sectionId, referenceId)).thenReturn(
                Optional.of(reference(contentId, sectionId, referenceId, id(5), id(6), "PDF")));
        when(repo.bindings(contentId, "SECTION", sectionId)).thenReturn(List.of());
        assertFailure(() -> adapter().resolveDraftReference(viewer, draft, sectionId, referenceId), 404,
                "REFERENCE_NOT_FOUND");
    }

    @Test
    void resolveDraftReferenceReturnsMatchingDraftBinding() {
        UUID courseId = id(1);
        UUID contentId = id(2);
        UUID sectionId = id(3);
        UUID referenceId = id(4);
        UUID materialId = id(6);
        UUID logicalFileId = id(5);
        Subject viewer = new Subject(TEACHER);
        CourseEntity course = course(courseId, contentId);
        CourseContentEntity content = content(contentId, courseId, "课程", null);
        DraftAccessContext draft = new DraftAccessContext(courseId, contentId, 3);
        when(repo.course(courseId, false)).thenReturn(Optional.of(course));
        when(repo.isMaintainer(courseId, TEACHER)).thenReturn(true);
        when(repo.draftContent(courseId)).thenReturn(Optional.of(content));
        when(repo.reference(contentId, sectionId, referenceId)).thenReturn(
                Optional.of(reference(contentId, sectionId, referenceId, logicalFileId, materialId, "IMAGE")));
        CourseBindingEntity match = binding(contentId, "SECTION", sectionId, materialId);
        when(repo.bindings(contentId, "SECTION", sectionId))
                .thenReturn(List.of(binding(contentId, "SECTION", sectionId, id(7)), match));

        CoursePorts.SectionReference resolved = adapter().resolveDraftReference(viewer, draft, sectionId,
                referenceId);

        assertThat(resolved.binding().bindingId()).isEqualTo(match.id);
        assertThat(resolved.binding().section()).isEqualTo(new SectionContext(courseId, contentId, sectionId));
        assertThat(resolved.logicalFileId()).isEqualTo(logicalFileId);
        assertThat(resolved.displayMode()).isEqualTo(CoursePorts.DisplayMode.IMAGE);
    }

    @Test
    void takedownImpactCollectsMatchingPublishedCoursesOnce() {
        UUID materialId = id(30);
        UUID courseOne = id(1);
        UUID courseTwo = id(2);
        UUID courseThree = id(3);
        UUID courseFour = id(4);
        UUID contentOne = id(11);
        UUID contentTwo = id(12);
        UUID contentThree = id(13);
        UUID contentFour = id(14);
        UUID missingContent = id(15);
        CourseEntity courseOneEntity = course(courseOne, contentOne);
        courseOneEntity.publicationEpoch = 5;
        CourseEntity courseThreeEntity = course(courseThree, id(99));
        when(repo.publishedBindingsForMaterial(materialId)).thenReturn(List.of(
                binding(contentOne, "SECTION", id(50), materialId),
                binding(missingContent, "SECTION", id(50), materialId),
                binding(contentTwo, "SECTION", id(50), materialId),
                binding(contentThree, "SECTION", id(50), materialId),
                binding(contentOne, "COURSE", null, materialId),
                binding(contentFour, "SECTION", id(50), materialId)));
        when(repo.content(contentOne)).thenReturn(Optional.of(content(contentOne, courseOne, "一", null)));
        when(repo.content(missingContent)).thenReturn(Optional.empty());
        when(repo.content(contentTwo)).thenReturn(Optional.of(content(contentTwo, courseTwo, "二", null)));
        when(repo.content(contentThree)).thenReturn(Optional.of(content(contentThree, courseThree, "三", null)));
        when(repo.content(contentFour)).thenReturn(Optional.of(content(contentFour, courseFour, "四", null)));
        when(repo.course(courseOne, false)).thenReturn(Optional.of(courseOneEntity));
        when(repo.course(courseTwo, false)).thenReturn(Optional.empty());
        when(repo.course(courseThree, false)).thenReturn(Optional.of(courseThreeEntity));
        when(repo.course(courseFour, false)).thenReturn(Optional.of(course(courseFour, contentFour)));

        CoursePorts.TakedownImpact impact = adapter().takedownImpact(materialId, id(40));

        assertThat(impact.courses()).containsExactly(new ActiveCourseIdentity(courseOne, contentOne, 5L),
                new ActiveCourseIdentity(courseFour, contentFour, 2L));
        assertThat(impact.fingerprint()).isEqualTo(CourseSupport.digest(List.of(
                courseOne + ":" + contentOne, courseFour + ":" + contentFour)));
    }

    @Test
    void takedownImpactWithNoBindingsReturnsEmptyFingerprint() {
        UUID materialId = id(30);
        when(repo.publishedBindingsForMaterial(materialId)).thenReturn(List.of());
        CoursePorts.TakedownImpact impact = adapter().takedownImpact(materialId, null);
        assertThat(impact.courses()).isEmpty();
        assertThat(impact.fingerprint()).isEqualTo(CourseSupport.digest(List.of()));
    }

    @Test
    void recheckAndApplyTakedownRejectsChangedFingerprint() {
        UUID materialId = id(30);
        UUID courseId = id(1);
        UUID contentId = id(11);
        when(repo.publishedBindingsForMaterial(materialId))
                .thenReturn(List.of(binding(contentId, "SECTION", id(50), materialId)));
        when(repo.content(contentId)).thenReturn(Optional.of(content(contentId, courseId, "一", null)));
        when(repo.course(courseId, false)).thenReturn(Optional.of(course(courseId, contentId)));

        assertThatThrownBy(() -> adapter().recheckAndApplyTakedown(materialId, null, "wrong"))
                .isInstanceOfSatisfying(CourseFailure.class, failure -> {
                    assertThat(failure.code()).isEqualTo("TAKEDOWN_IMPACT_CHANGED");
                    assertThat(failure.details()).containsKey("fingerprint");
                });
        verify(repo, never()).flush();
    }

    @Test
    void recheckAndApplyTakedownAcceptsMatchingFingerprintWithNoAffectedCourses() {
        UUID materialId = id(30);
        when(repo.publishedBindingsForMaterial(materialId)).thenReturn(List.of());
        String fingerprint = CourseSupport.digest(List.of());

        CoursePorts.TakedownImpact impact = adapter().recheckAndApplyTakedown(materialId, id(40), fingerprint);

        assertThat(impact.courses()).isEmpty();
        assertThat(impact.fingerprint()).isEqualTo(fingerprint);
        verify(repo).flush();
    }

    @Test
    void recheckAndApplyTakedownCascadesOfflineSnapshotsAndSupersedesPublications() {
        UUID materialId = id(30);
        UUID bindingMaterial = id(31);
        UUID courseA = id(1);
        UUID courseB = id(2);
        UUID courseC = id(3);
        UUID contentA = id(11);
        UUID contentB = id(12);
        UUID contentC = id(13);
        CourseEntity entityA = course(courseA, contentA);
        CourseEntity entityB = course(courseB, contentB);
        CourseEntity entityC = course(courseC, contentC);
        CourseEntity entityCNow = course(courseC, id(99));
        stubTakedownImpact(materialId, courseA, contentA, entityA, courseB, contentB, entityB,
                courseC, contentC, entityC);
        when(repo.course(courseA, true)).thenReturn(Optional.of(entityA));
        when(repo.course(courseB, true)).thenReturn(Optional.empty());
        when(repo.course(courseC, true)).thenReturn(Optional.of(entityCNow));
        CourseBindingEntity firstBinding = binding(contentA, "SECTION", id(51), bindingMaterial);
        CourseBindingEntity secondBinding = binding(contentA, "COURSE", null, id(32));
        when(repo.bindings(contentA)).thenReturn(List.of(firstBinding, secondBinding));
        CoursePublicationEntity pending = publication(contentA, courseA, 2, null, "PENDING", 1);
        CoursePublicationEntity failed = publication(contentA, courseA, 2, null, "FAILED", 1);
        CoursePublicationEntity verified = publication(contentA, courseA, 2, null, "VERIFIED", 1);
        when(repo.publications(courseA)).thenReturn(List.of(pending, failed, verified));
        when(repo.publication(contentA)).thenReturn(Optional.of(verified));

        CoursePorts.TakedownImpact impact = adapter().recheckAndApplyTakedown(materialId, null, null);

        assertThat(impact.courses()).hasSize(3);
        assertThat(entityA.currentPublishedContentId).isNull();
        assertThat(entityA.publicationEpoch).isEqualTo(3);
        assertThat(entityA.publicationStatus).isEqualTo("OFFLINE");
        assertThat(entityA.updatedAt).isNotNull();
        assertThat(entityB.currentPublishedContentId).isEqualTo(contentB);
        assertThat(entityCNow.currentPublishedContentId).isEqualTo(id(99));
        assertThat(pending.status).isEqualTo("SUPERSEDED");
        assertThat(failed.status).isEqualTo("SUPERSEDED");
        assertThat(pending.updatedAt).isAfter(NOW);
        assertThat(verified.status).isEqualTo("VERIFIED");
        assertThat(verified.updatedAt).isEqualTo(NOW);
        verify(indexOutbox).recordPublishedCleanup(org.mockito.ArgumentMatchers.eq(verified), any(Instant.class));
        List<CourseSnapshotEntity> snapshots = persisted(CourseSnapshotEntity.class);
        assertThat(snapshots).singleElement().satisfies(snapshot -> {
            assertThat(snapshot.courseId).isEqualTo(courseA);
            assertThat(snapshot.event).isEqualTo("CASCADE_OFFLINE");
            assertThat(snapshot.contentId).isEqualTo(contentA);
            assertThat(snapshot.publishedFlag).isFalse();
            assertThat(snapshot.reviewRequestId).isNull();
            assertThat(snapshot.takenBy).isEqualTo(materialId);
            assertThat(snapshot.takenAt).isNotNull();
        });
        List<CourseSnapshotBindingEntity> rows = persisted(CourseSnapshotBindingEntity.class);
        assertThat(rows).hasSize(2);
        assertThat(rows.getFirst().snapshotId).isEqualTo(snapshots.getFirst().id);
        assertThat(rows.getFirst().targetType).isEqualTo("SECTION");
        assertThat(rows.getFirst().materialNameSnapshot).isEqualTo(bindingMaterial.toString());
        assertThat(rows.getFirst().materialVersionIdSnapshot).isNull();
        verify(repo).flush();
    }

    private void stubTakedownImpact(UUID materialId, UUID courseA, UUID contentA, CourseEntity entityA,
            UUID courseB, UUID contentB, CourseEntity entityB, UUID courseC, UUID contentC, CourseEntity entityC) {
        when(repo.publishedBindingsForMaterial(materialId)).thenReturn(List.of(
                binding(contentA, "SECTION", id(51), materialId),
                binding(contentB, "SECTION", id(52), materialId),
                binding(contentC, "SECTION", id(53), materialId)));
        when(repo.content(contentA)).thenReturn(Optional.of(content(contentA, courseA, "甲", null)));
        when(repo.content(contentB)).thenReturn(Optional.of(content(contentB, courseB, "乙", null)));
        when(repo.content(contentC)).thenReturn(Optional.of(content(contentC, courseC, "丙", null)));
        when(repo.course(courseA, false)).thenReturn(Optional.of(entityA));
        when(repo.course(courseB, false)).thenReturn(Optional.of(entityB));
        when(repo.course(courseC, false)).thenReturn(Optional.of(entityC));
    }

    @Test
    void publicTagListValidatesCategoryAndLimit() {
        UUID categoryId = id(60);
        when(repo.category(categoryId, false)).thenReturn(Optional.empty());
        assertFailure(() -> adapter().list(new PublicCourseTagPort.Filter(categoryId, null, 10)), 400,
                "INVALID_REQUEST");

        when(repo.category(categoryId, false)).thenReturn(Optional.of(category(categoryId, "分类", "PROPOSED")));
        assertFailure(() -> adapter().list(new PublicCourseTagPort.Filter(categoryId, null, 10)), 400,
                "INVALID_REQUEST");

        when(repo.category(categoryId, false)).thenReturn(Optional.of(category(categoryId, "分类", "ACTIVE")));
        assertFailure(() -> adapter().list(new PublicCourseTagPort.Filter(categoryId, null, 0)), 400,
                "INVALID_REQUEST");
        assertFailure(() -> adapter().list(new PublicCourseTagPort.Filter(null, null, 0)), 400, "INVALID_REQUEST");
        assertThat(adapter().list(new PublicCourseTagPort.Filter(categoryId, null, 10)).items()).isEmpty();
    }

    @Test
    void publicTagListFiltersUsedTagsAndPaginatesWithinCategoryScope() {
        UUID categoryId = id(60);
        UUID otherCategory = id(61);
        UUID contentOne = id(11);
        UUID contentTwo = id(12);
        UUID tagOne = id(1);
        UUID tagTwo = id(2);
        UUID tagThree = id(3);
        UUID unused = id(4);
        when(repo.category(categoryId, false)).thenReturn(Optional.of(category(categoryId, "分类", "ACTIVE")));
        when(repo.publishedCourses()).thenReturn(List.of(
                row(id(100), contentOne, categoryId, "课程一", null),
                row(id(101), contentTwo, otherCategory, "课程二", null)));
        when(repo.contentTags(contentOne)).thenReturn(List.of(contentTag(contentOne, tagThree),
                contentTag(contentOne, tagOne)));
        when(repo.contentTags(contentTwo)).thenReturn(List.of(contentTag(contentTwo, tagTwo)));
        when(repo.activeTags()).thenReturn(List.of(tag(tagThree, "标签三", "ACTIVE"),
                tag(unused, "未用", "ACTIVE"), tag(tagOne, "标签一", "ACTIVE"),
                tag(tagTwo, "标签二", "ACTIVE")));

        PublicCourseTagPort.Page page = adapter().list(new PublicCourseTagPort.Filter(categoryId, null, 1));

        assertThat(page.items()).containsExactly(new CoursePorts.DirectoryEntry(tagOne, "标签一"));
        assertThat(page.nextCursor()).isEqualTo(urlBase64(categoryId + ":" + tagOne));
        PublicCourseTagPort.Page second = adapter().list(
                new PublicCourseTagPort.Filter(categoryId, page.nextCursor(), 1));
        assertThat(second.items()).containsExactly(new CoursePorts.DirectoryEntry(tagThree, "标签三"));
        assertThat(second.nextCursor()).isNull();
        PublicCourseTagPort.Page both = adapter().list(new PublicCourseTagPort.Filter(categoryId, null, 2));
        assertThat(both.items()).hasSize(2);
        assertThat(both.nextCursor()).isNull();
    }

    @Test
    void publicTagListUsesGlobalScopeAndTreatsBlankCursorAsFirstPage() {
        UUID contentOne = id(11);
        UUID tagOne = id(1);
        UUID tagTwo = id(2);
        UUID unused = id(4);
        when(repo.publishedCourses())
                .thenReturn(List.of(row(id(100), contentOne, null, "课程一", null)));
        when(repo.contentTags(contentOne)).thenReturn(List.of(contentTag(contentOne, tagTwo),
                contentTag(contentOne, tagOne)));
        when(repo.activeTags()).thenReturn(List.of(tag(unused, "未用", "ACTIVE"),
                tag(tagTwo, "标签二", "ACTIVE"), tag(tagOne, "标签一", "ACTIVE")));

        PublicCourseTagPort.Page first = adapter().list(new PublicCourseTagPort.Filter(null, "   ", 1));

        assertThat(first.items()).containsExactly(new CoursePorts.DirectoryEntry(tagOne, "标签一"));
        assertThat(first.nextCursor()).isEqualTo(urlBase64("-:" + tagOne));
        PublicCourseTagPort.Page second = adapter().list(new PublicCourseTagPort.Filter(null, first.nextCursor(), 1));
        assertThat(second.items()).containsExactly(new CoursePorts.DirectoryEntry(tagTwo, "标签二"));
        assertThat(second.nextCursor()).isNull();
    }

    @Test
    void publicTagListRejectsInvalidCursors() {
        List<String> cursors = List.of(
                "%%%",
                urlBase64("abc"),
                urlBase64(":-"),
                urlBase64("other:" + id(1)),
                urlBase64("-:not-a-uuid"));
        for (String cursor : cursors) {
            assertFailure(() -> adapter().list(new PublicCourseTagPort.Filter(null, cursor, 10)), 400,
                    "INVALID_REQUEST");
        }
    }

    @Test
    void readCurrentTitlesHandlesNullEmptyAndMissingRows() {
        assertThat(adapter().readCurrentTitles(TEACHER, null, null))
                .isEqualTo(new LearningPorts.CourseTitles(Map.of(), Map.of()));
        assertThat(adapter().readCurrentTitles(TEACHER, List.of(), List.of()))
                .isEqualTo(new LearningPorts.CourseTitles(Map.of(), Map.of()));

        UUID courseOne = id(1);
        UUID contentOne = id(11);
        UUID sectionOne = id(21);
        UUID sectionTwo = id(22);
        UUID missingCourse = id(2);
        when(repo.publishedCourses(List.of(courseOne)))
                .thenReturn(List.of(row(courseOne, contentOne, null, "课程一", null)));
        when(repo.section(contentOne, sectionOne))
                .thenReturn(Optional.of(section(contentOne, id(31), sectionOne, 0, "第一节", "正文")));
        when(repo.section(contentOne, sectionTwo)).thenReturn(Optional.empty());
        when(repo.publishedCourses(List.of(courseOne, missingCourse)))
                .thenReturn(List.of(row(courseOne, contentOne, null, "课程一", null)));

        LearningPorts.CourseTitles titles = adapter().readCurrentTitles(TEACHER, List.of(courseOne),
                List.of(new SectionKey(courseOne, sectionOne), new SectionKey(missingCourse, sectionOne),
                        new SectionKey(courseOne, sectionTwo)));

        assertThat(titles.courses()).containsExactlyEntriesOf(Map.of(courseOne, "课程一"));
        assertThat(titles.sections()).containsExactlyEntriesOf(
                Map.of(new SectionKey(courseOne, sectionOne), "第一节"));
    }

    @Test
    void feedbackResolveRejectsMissingCourseMaterialTargetAndContent() {
        UUID courseId = id(1);
        UUID contentId = id(2);
        Subject actor = new Subject(ADMIN);
        assertFailure(() -> adapter().resolve(actor, new Target(TargetType.COURSE, null, null, null), List.of()),
                404, "FEEDBACK_TARGET_NOT_FOUND");
        assertFailure(() -> adapter().resolve(actor,
                new Target(TargetType.MATERIAL, id(9), courseId, contentId), List.of()), 404,
                "FEEDBACK_TARGET_NOT_FOUND");

        when(repo.course(courseId, false)).thenReturn(Optional.empty());
        assertFailure(() -> adapter().resolve(actor, new Target(TargetType.COURSE, null, courseId, null),
                List.of()), 404, "FEEDBACK_TARGET_NOT_FOUND");

        when(repo.course(courseId, false)).thenReturn(Optional.of(course(courseId, null)));
        assertFailure(() -> adapter().resolve(actor, new Target(TargetType.COURSE, null, courseId, null),
                List.of()), 404, "FEEDBACK_TARGET_NOT_FOUND");

        when(repo.course(courseId, false)).thenReturn(Optional.of(course(courseId, contentId)));
        when(repo.content(contentId)).thenReturn(Optional.empty());
        assertFailure(() -> adapter().resolve(actor, new Target(TargetType.COURSE, null, courseId, null),
                List.of()), 404, "FEEDBACK_TARGET_NOT_FOUND");

        when(repo.content(contentId)).thenReturn(Optional.of(content(contentId, courseId, "课程", null)));
        assertFailure(() -> adapter().resolve(actor,
                new Target(TargetType.COURSE, null, courseId, id(99)), List.of()), 404,
                "FEEDBACK_TARGET_NOT_FOUND");
    }

    @Test
    void feedbackResolveRejectsMissingChapterAndSectionTargets() {
        UUID courseId = id(1);
        UUID contentId = id(2);
        UUID chapterId = id(3);
        Subject actor = new Subject(ADMIN);
        when(repo.course(courseId, false)).thenReturn(Optional.of(course(courseId, contentId)));
        when(repo.content(contentId)).thenReturn(Optional.of(content(contentId, courseId, "课程", null)));
        when(repo.chapters(contentId)).thenReturn(List.of(chapter(contentId, chapterId, 0, "第一章")));
        when(repo.section(contentId, id(4))).thenReturn(Optional.empty());

        assertFailure(() -> adapter().resolve(actor, new Target(TargetType.CHAPTER, id(99), courseId, contentId),
                List.of()), 404, "FEEDBACK_TARGET_NOT_FOUND");
        assertFailure(() -> adapter().resolve(actor, new Target(TargetType.SECTION, id(4), courseId, contentId),
                List.of()), 404, "FEEDBACK_TARGET_NOT_FOUND");
    }

    @Test
    void feedbackResolveCourseTargetReturnsAuthorizedMaterialsAndMaintainers() {
        UUID courseId = id(1);
        UUID contentId = id(2);
        UUID materialOne = id(31);
        UUID materialTwo = id(32);
        Target target = new Target(TargetType.COURSE, null, courseId, null);
        when(repo.course(courseId, false)).thenReturn(Optional.of(course(courseId, contentId)));
        when(repo.content(contentId)).thenReturn(Optional.of(content(contentId, courseId, "课程名", null)));
        when(repo.bindings(contentId, "COURSE", null)).thenReturn(List.of(
                binding(contentId, "COURSE", null, materialOne), binding(contentId, "COURSE", null, materialTwo)));
        when(repo.maintainers(courseId)).thenReturn(List.of(maintainer(courseId, TEACHER)));

        FeedbackPorts.Evidence evidence = adapter().resolve(new Subject(ADMIN), target, java.util.Arrays.asList(
                new RelatedMaterial(materialOne, id(40)), null, new RelatedMaterial(id(99), null),
                new RelatedMaterial(materialTwo, null)));

        assertThat(evidence.target()).isEqualTo(target);
        assertThat(evidence.label()).isEqualTo("课程名");
        assertThat(evidence.fileId()).isNull();
        assertThat(evidence.authorizedMaterials()).containsExactly(
                new RelatedMaterial(materialOne, null), new RelatedMaterial(materialTwo, null));
        assertThat(evidence.currentMaintainerIds()).containsExactly(TEACHER);

        FeedbackPorts.Evidence withoutRequested = adapter().resolve(new Subject(ADMIN), target, null);
        assertThat(withoutRequested.authorizedMaterials()).isEmpty();
    }

    @Test
    void feedbackResolveExcludesMaintainerWhoseEligibilityWasLost() {
        UUID courseId = id(1);
        UUID contentId = id(2);
        when(repo.course(courseId, false)).thenReturn(Optional.of(course(courseId, contentId)));
        when(repo.content(contentId)).thenReturn(Optional.of(content(contentId, courseId, "课程名", null)));
        when(repo.maintainers(courseId)).thenReturn(List.of(maintainer(courseId, TEACHER)));
        CourseAccountNames accountNames = mock(CourseAccountNames.class);
        when(accountNames.eligibleMaintainer(TEACHER)).thenReturn(false);
        CoursePortsAdapter filtered = new CoursePortsAdapter(repo, provider(accountNames), provider(materials),
                provider(null), indexOutbox);

        FeedbackPorts.Evidence evidence = filtered.resolve(new Subject(ADMIN),
                new Target(TargetType.COURSE, null, courseId, null), List.of());

        assertThat(evidence.currentMaintainerIds()).isEmpty();
    }

    @Test
    void feedbackResolveChapterTargetCollectsSectionBindingsOnlyFromChapter() {
        UUID courseId = id(1);
        UUID contentId = id(2);
        UUID chapterOne = id(3);
        UUID chapterTwo = id(4);
        UUID sectionOne = id(5);
        UUID sectionTwo = id(6);
        UUID sectionThree = id(7);
        UUID materialOne = id(31);
        UUID materialTwo = id(32);
        UUID materialThree = id(33);
        Target target = new Target(TargetType.CHAPTER, chapterOne, courseId, contentId);
        when(repo.course(courseId, false)).thenReturn(Optional.of(course(courseId, contentId)));
        when(repo.content(contentId)).thenReturn(Optional.of(content(contentId, courseId, "课程", null)));
        when(repo.chapters(contentId)).thenReturn(List.of(chapter(contentId, chapterOne, 0, "第一章"),
                chapter(contentId, chapterTwo, 1, "第二章")));
        when(repo.sections(contentId)).thenReturn(
                List.of(section(contentId, chapterOne, sectionOne, 0, "第一节", ""),
                        section(contentId, chapterOne, sectionTwo, 1, "第二节", ""),
                        section(contentId, chapterTwo, sectionThree, 0, "第三节", "")));
        when(repo.bindings(contentId, "SECTION", sectionOne))
                .thenReturn(List.of(binding(contentId, "SECTION", sectionOne, materialOne)));
        when(repo.bindings(contentId, "SECTION", sectionTwo))
                .thenReturn(List.of(binding(contentId, "SECTION", sectionTwo, materialTwo)));
        when(repo.bindings(contentId, "SECTION", sectionThree))
                .thenReturn(List.of(binding(contentId, "SECTION", sectionThree, materialThree)));

        FeedbackPorts.Evidence evidence = adapter().resolve(new Subject(ADMIN), target, List.of(
                new RelatedMaterial(materialOne, null), new RelatedMaterial(materialThree, null),
                new RelatedMaterial(materialTwo, null)));

        assertThat(evidence.label()).isEqualTo("第一章");
        assertThat(evidence.authorizedMaterials()).containsExactly(
                new RelatedMaterial(materialOne, null), new RelatedMaterial(materialTwo, null));
    }

    @Test
    void feedbackResolveSectionTargetCollectsSectionBindings() {
        UUID courseId = id(1);
        UUID contentId = id(2);
        UUID sectionId = id(5);
        UUID materialId = id(31);
        Target target = new Target(TargetType.SECTION, sectionId, courseId, contentId);
        when(repo.course(courseId, false)).thenReturn(Optional.of(course(courseId, contentId)));
        when(repo.content(contentId)).thenReturn(Optional.of(content(contentId, courseId, "课程", null)));
        when(repo.section(contentId, sectionId))
                .thenReturn(Optional.of(section(contentId, id(3), sectionId, 0, "第一节", "正文")));
        when(repo.bindings(contentId, "SECTION", sectionId))
                .thenReturn(List.of(binding(contentId, "SECTION", sectionId, materialId)));
        when(repo.maintainers(courseId)).thenReturn(List.of());

        FeedbackPorts.Evidence evidence = adapter().resolve(new Subject(TEACHER), target,
                List.of(new RelatedMaterial(materialId, id(40))));

        assertThat(evidence.label()).isEqualTo("第一节");
        assertThat(evidence.authorizedMaterials()).containsExactly(new RelatedMaterial(materialId, null));
        assertThat(evidence.currentMaintainerIds()).isEmpty();
    }

    private static final class TestNames implements CourseAccountNames {
        private final Set<UUID> admins = new HashSet<>();
        private final Map<UUID, String> display = new HashMap<>();

        @Override
        public Map<UUID, String> displayNames(Collection<UUID> accountIds) {
            Map<UUID, String> result = new HashMap<>();
            for (UUID id : accountIds) {
                if (display.containsKey(id)) {
                    result.put(id, display.get(id));
                }
            }
            return result;
        }

        @Override
        public boolean eligibleMaintainer(UUID accountId) {
            return true;
        }

        @Override
        public boolean administrator(UUID accountId) {
            return admins.contains(accountId);
        }
    }
}
