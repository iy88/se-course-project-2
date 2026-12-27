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
    void publicAndAllMaterialsAreFilteredAndDeduplicatedBeforePagination() {
        var course = new CourseEntity();
        course.id = UUID.randomUUID();
        var content = new CourseContentEntity();
        content.id = UUID.randomUUID();
        course.currentPublishedContentId = content.id;
        when(repo.course(course.id, false)).thenReturn(Optional.of(course));
        when(repo.content(content.id)).thenReturn(Optional.of(content));
        var first = binding(UUID.randomUUID(), null);
        var second = binding(UUID.randomUUID(), null);
        var section = binding(UUID.randomUUID(), UUID.randomUUID());
        when(repo.bindings(content.id)).thenReturn(List.of(section, first,
                binding(first.materialId, UUID.randomUUID()), second));
        when(materials.activeProjection(List.of(section.materialId, first.materialId, second.materialId)))
                .thenReturn(List.of(active(first, "image/png"), active(second, "application/pdf"),
                        active(section, "image/png")));
        when(materials.activeProjection(List.of(first.materialId, second.materialId)))
                .thenReturn(List.of(active(first, "image/png"), active(second, "application/pdf")));
        var common = service.getCourse(course.id, 2, 1, CourseViews.MaterialScope.PUBLIC, null, null);
        assertThat(common.materialTotal()).isEqualTo(2);
        assertThat(common.materials()).singleElement().satisfies(row -> {
            assertThat(row.materialId()).isEqualTo(second.materialId);
            assertThat(row.materialVersionId()).isNotNull();
        });
        var all = service.getCourse(course.id, 2, 2, CourseViews.MaterialScope.ALL, null, null);
        assertThat(all.materialTotal()).isEqualTo(3);
        assertThat(all.materials()).singleElement().extracting(CourseViews.CourseMaterial::materialId)
                .isEqualTo(second.materialId);
        var images = service.getCourse(course.id, 2, 1, CourseViews.MaterialScope.ALL, "image/png", null);
        var requested = all.materials().getFirst().materialVersionId();
        var result = service.getCourse(course.id, 1, 1, CourseViews.MaterialScope.ALL, null, requested);
        assertThat(result.materials()).containsExactlyElementsOf(all.materials());
        assertThat(images.materialTotal()).isEqualTo(2);
        assertThat(images.materials().getFirst().materialId()).isEqualTo(first.materialId);
    }

    private static CourseBindingEntity binding(UUID id, UUID section) {
        var row = new CourseBindingEntity();
        row.targetType = section == null ? "COURSE" : "SECTION";
        row.materialId = id;
        row.targetId = section;
        return row;
    }

    private static MaterialPorts.ActiveMaterial active(CourseBindingEntity row, String type) {
        return new MaterialPorts.ActiveMaterial(row.materialId, UUID.randomUUID(), 1, 1, "fp", "示例", type);
    }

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
        when(repo.section(contentId, sectionId)).thenReturn(Optional.of(section));
        UUID previous = UUID.randomUUID();
        UUID next = UUID.randomUUID();
        when(repo.outline(contentId)).thenReturn(List.of(
                new CourseCatalogRepository.OutlineRow(UUID.randomUUID(), "上一章", 0, previous, "上节", 0),
                new CourseCatalogRepository.OutlineRow(chapterId, "章", 1, sectionId, "一节", 0),
                new CourseCatalogRepository.OutlineRow(UUID.randomUUID(), "空章", 2, null, null, null),
                new CourseCatalogRepository.OutlineRow(UUID.randomUUID(), "下一章", 3, next, "下节", 0)));
        when(repo.references(contentId, sectionId)).thenReturn(List.of(reference));
        when(materials.activeProjection(List.of(reference.materialId))).thenReturn(List.of(
                new MaterialPorts.ActiveMaterial(reference.materialId, materialVersionId, 1, 1, "fp", "观察数据表")));

        Object body = service.getSection(courseId, sectionId, null, 1000, false);
        assertThat(body).isInstanceOf(CourseViews.SectionBody.class);
        assertThat(service.getToc(courseId).chapters().get(2).sections()).isEmpty();
        assertThat(((CourseViews.SectionBody) body).chapterTitle()).isEqualTo("章");
        assertThat(((CourseViews.SectionBody) body).prev()).isEqualTo(new CourseViews.Neighbor(previous, "上节"));
        assertThat(((CourseViews.SectionBody) body).next()).isEqualTo(new CourseViews.Neighbor(next, "下节"));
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
