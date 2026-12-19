package io.github.iy88.project2.course;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

import com.fasterxml.jackson.databind.ObjectMapper;
import io.github.iy88.project2.contracts.course.MaterialPorts;
import java.util.List;
import java.util.Optional;
import java.util.UUID;
import org.junit.jupiter.api.Test;

class CourseReadServiceTest {
    private final CourseRepository repo = mock(CourseRepository.class);
    private final MaterialPorts materials = mock(MaterialPorts.class);
    private final CourseReadService service = CourseTestSupport.reads(repo, CourseTestSupport.accountNames(),
            materials);

    @Test
    void sectionReadHonoursPrefetchBudgetAndValidateOnly() {
        UUID courseId = UUID.randomUUID();
        UUID contentId = UUID.randomUUID();
        UUID chapterId = UUID.randomUUID();
        UUID sectionId = UUID.randomUUID();
        UUID referenceId = UUID.randomUUID();
        UUID logicalFileId = UUID.randomUUID();
        UUID materialVersionId = UUID.randomUUID();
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
        when(materials.activeProjection(List.of(reference.materialId))).thenReturn(List.of(
                new MaterialPorts.ActiveMaterial(reference.materialId, materialVersionId, 1, 1, "fp", "观察数据表")));

        Object body = service.getSection(courseId, sectionId, null, 1000, false);
        assertThat(body).isInstanceOf(CourseViews.SectionBody.class);
        assertThat(((CourseViews.SectionBody) body).references())
                .extracting(CourseViews.SectionReferenceView::materialName)
                .containsExactly("观察数据表");
        assertThat(((CourseViews.SectionBody) body).references())
                .extracting(CourseViews.SectionReferenceView::materialVersionId)
                .containsExactly(materialVersionId);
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

    @Test
    void sectionReferenceSerializesTheActiveVersionOnlyWhenPresent() throws Exception {
        UUID referenceId = UUID.randomUUID();
        UUID logicalFileId = UUID.randomUUID();
        UUID versionId = UUID.randomUUID();
        ObjectMapper mapper = new ObjectMapper();

        String draft = mapper.writeValueAsString(
                new CourseViews.SectionReferenceView(referenceId, logicalFileId, "PDF", "资料"));
        String reading = mapper.writeValueAsString(new CourseViews.SectionReferenceView(referenceId, logicalFileId,
                "PDF", "资料", versionId));

        assertThat(draft).doesNotContain("materialVersionId");
        assertThat(reading).contains("\"materialVersionId\":\"" + versionId + "\"");
    }

}
