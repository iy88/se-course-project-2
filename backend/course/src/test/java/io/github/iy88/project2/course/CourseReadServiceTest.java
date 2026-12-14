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

class CourseReadServiceTest {
    private final CourseRepository repo = mock(CourseRepository.class);
    private final CourseReadService service = new CourseReadService(repo, provider(null), provider(null));

    @SuppressWarnings("unchecked")
    private static <T> ObjectProvider<T> provider(T value) {
        ObjectProvider<T> provider = mock(ObjectProvider.class);
        when(provider.getIfAvailable()).thenReturn(value);
        return provider;
    }

    @Test
    void prefetchBytesMatchesSharedCompactJsonFixture() {
        UUID bodyRef = UUID.fromString("00000000-0000-4000-8000-000000000006");
        List<CourseViews.SectionReferenceView> references = List.of(new CourseViews.SectionReferenceView(bodyRef,
                UUID.fromString("00000000-0000-4000-8000-000000000005"), "PDF"));
        long bytes = CourseReadService.prefetchBytes(
                "::material{ref=\"00000000-0000-4000-8000-000000000006\"}", references);
        assertThat(bytes).isEqualTo(220);
    }

    @Test
    void sectionReadHonoursPrefetchBudgetAndValidateOnly() {
        UUID courseId = UUID.randomUUID();
        UUID contentId = UUID.randomUUID();
        UUID chapterId = UUID.randomUUID();
        UUID sectionId = UUID.randomUUID();
        UUID referenceId = UUID.randomUUID();
        UUID logicalFileId = UUID.randomUUID();
        CourseEntity course = new CourseEntity();
        course.id = courseId;
        course.currentPublishedContentId = contentId;
        CourseContentEntity content = new CourseContentEntity();
        content.id = contentId;
        content.courseId = courseId;
        CourseChapterEntity chapter = new CourseChapterEntity();
        chapter.id = UUID.randomUUID();
        chapter.chapterId = chapterId;
        chapter.contentId = contentId;
        chapter.seq = 0;
        chapter.title = "章";
        CourseSectionEntity section = new CourseSectionEntity();
        section.id = UUID.randomUUID();
        section.sectionId = sectionId;
        section.contentId = contentId;
        section.chapterId = chapterId;
        section.seq = 0;
        section.title = "一节";
        section.bodyMarkdown = "::material{ref=\"" + referenceId + "\"}";
        CourseSectionReferenceEntity reference = new CourseSectionReferenceEntity();
        reference.id = UUID.randomUUID();
        reference.contentId = contentId;
        reference.sectionId = sectionId;
        reference.referenceId = referenceId;
        reference.logicalFileId = logicalFileId;
        reference.materialId = UUID.randomUUID();
        reference.displayMode = "PDF";
        when(repo.course(courseId, false)).thenReturn(Optional.of(course));
        when(repo.content(contentId)).thenReturn(Optional.of(content));
        when(repo.chapters(contentId)).thenReturn(List.of(chapter));
        when(repo.sections(contentId)).thenReturn(List.of(section));
        when(repo.references(contentId, sectionId)).thenReturn(List.of(reference));

        Object body = service.getSection(courseId, sectionId, null, 1000, false);
        assertThat(body).isInstanceOf(CourseViews.SectionBody.class);
        long required = ((CourseViews.SectionBody) body).prefetchBytes();
        assertThat(required).isPositive();
        assertThat(((CourseViews.SectionBody) body).bodyMarkdown()).startsWith("::material");
        assertThat(service.getSection(courseId, sectionId, null, (int) required, false))
                .isInstanceOf(CourseViews.SectionBody.class);
        Object tooLarge = service.getSection(courseId, sectionId, null, (int) required - 1, false);
        assertThat(tooLarge).isInstanceOfSatisfying(CourseViews.PrefetchTooLarge.class, value -> {
            assertThat(value.prefetchOutcome()).isEqualTo("TOO_LARGE");
            assertThat(value.requiredBytes()).isEqualTo(required);
            assertThat(value.contentId()).isEqualTo(contentId);
        });

        assertThat(service.getSection(courseId, sectionId, contentId, null, true)).isNull();
        assertThatThrownBy(() -> service.getSection(courseId, sectionId, UUID.randomUUID(), null, true))
                .isInstanceOfSatisfying(CourseFailure.class,
                        failure -> assertThat(failure.code()).isEqualTo("COURSE_CONTENT_CHANGED"));
        assertThatThrownBy(() -> service.getSection(courseId, sectionId, null, null, true))
                .isInstanceOfSatisfying(CourseFailure.class,
                        failure -> assertThat(failure.code()).isEqualTo("INVALID_REQUEST"));
        assertThatThrownBy(() -> service.getSection(courseId, sectionId, contentId, 100, true))
                .isInstanceOfSatisfying(CourseFailure.class,
                        failure -> assertThat(failure.code()).isEqualTo("INVALID_REQUEST"));
    }

    @Test
    void unreadableSectionHidesMissingPublishedCourse() {
        UUID courseId = UUID.randomUUID();
        CourseEntity course = new CourseEntity();
        course.id = courseId;
        when(repo.course(courseId, false)).thenReturn(Optional.of(course));
        assertThatThrownBy(() -> service.getSection(courseId, UUID.randomUUID(), null, null, false))
                .isInstanceOfSatisfying(CourseFailure.class,
                        failure -> assertThat(failure.status()).isEqualTo(404));
    }

}
