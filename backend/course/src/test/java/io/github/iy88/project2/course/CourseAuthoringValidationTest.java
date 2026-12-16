package io.github.iy88.project2.course;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyCollection;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

import io.github.iy88.project2.contracts.course.MaterialPorts;
import java.util.Arrays;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.UUID;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.ObjectProvider;

class CourseAuthoringValidationTest {
    private final CourseRepository repo = mock(CourseRepository.class);
    private final CourseAccountNames names = mock(CourseAccountNames.class);
    private final MaterialPorts materials = mock(MaterialPorts.class);
    private final CourseAuthoringService service =
            new CourseAuthoringService(repo, provider(names), provider(materials));
    private final CourseSupport.Actor teacher = new CourseSupport.Actor(UUID.randomUUID(), "TEACHER", false);
    private final UUID courseId = UUID.randomUUID();
    private final UUID contentId = UUID.randomUUID();
    private final UUID sectionId = UUID.randomUUID();

    @SuppressWarnings("unchecked")
    private static <T> ObjectProvider<T> provider(T value) {
        ObjectProvider<T> provider = mock(ObjectProvider.class);
        when(provider.getIfAvailable()).thenReturn(value);
        return provider;
    }

    @BeforeEach
    void setUp() {
        CourseEntity course = new CourseEntity();
        course.id = courseId;
        course.createdBy = teacher.accountId();
        course.draftRevision = 1;
        CourseContentEntity draft = new CourseContentEntity();
        draft.id = contentId;
        draft.courseId = courseId;
        draft.name = "课程";
        CourseSectionEntity section = new CourseSectionEntity();
        section.id = UUID.randomUUID();
        section.sectionId = sectionId;
        section.contentId = contentId;
        section.title = "节";
        when(names.displayNames(anyCollection())).thenReturn(Map.of());
        when(names.eligibleMaintainer(any())).thenReturn(true);
        when(repo.course(courseId, false)).thenReturn(Optional.of(course));
        when(repo.isMaintainer(courseId, teacher.accountId())).thenReturn(true);
        when(repo.bumpDraftRevision(eq(courseId), eq(1L), any())).thenReturn(1);
        when(repo.draftContent(courseId)).thenReturn(Optional.of(draft));
        when(repo.chapters(contentId)).thenReturn(List.of());
        when(repo.sections(contentId)).thenReturn(List.of(section));
        when(repo.section(contentId, sectionId)).thenReturn(Optional.of(section));
    }

    @Test
    void saveStructureRejectsInvalidShapes() {
        assertStructureFailure(Arrays.asList((CourseAuthoringService.ChapterInput) null), "INVALID_STRUCTURE");
        CourseAuthoringService.ChapterInput unknown = new CourseAuthoringService.ChapterInput(
                UUID.randomUUID(), 0, "章", List.of());
        assertStructureFailure(List.of(unknown), "INVALID_STRUCTURE");
        CourseAuthoringService.ChapterInput duplicateSeqA = new CourseAuthoringService.ChapterInput(
                null, 0, "章A", List.of());
        CourseAuthoringService.ChapterInput duplicateSeqB = new CourseAuthoringService.ChapterInput(
                null, 0, "章B", List.of());
        assertStructureFailure(List.of(duplicateSeqA, duplicateSeqB), "INVALID_STRUCTURE");
        assertStructureFailure(List.of(new CourseAuthoringService.ChapterInput(null, -1, "章", List.of())),
                "INVALID_STRUCTURE");
        assertStructureFailure(List.of(new CourseAuthoringService.ChapterInput(null, 0, " ", List.of())),
                "INVALID_STRUCTURE");
        assertStructureFailure(List.of(new CourseAuthoringService.ChapterInput(null, 0, "章",
                Arrays.asList((CourseAuthoringService.SectionInput) null))), "INVALID_STRUCTURE");
        CourseAuthoringService.ChapterInput unknownSection = new CourseAuthoringService.ChapterInput(null, 0, "章",
                List.of(new CourseAuthoringService.SectionInput(UUID.randomUUID(), 0, "节")));
        assertStructureFailure(List.of(unknownSection), "INVALID_STRUCTURE");
        CourseAuthoringService.ChapterInput duplicateSection = new CourseAuthoringService.ChapterInput(null, 0, "章",
                List.of(new CourseAuthoringService.SectionInput(null, 0, "节A"),
                        new CourseAuthoringService.SectionInput(null, 0, "节B")));
        assertStructureFailure(List.of(duplicateSection), "INVALID_STRUCTURE");
        CourseAuthoringService.ChapterInput blankSection = new CourseAuthoringService.ChapterInput(null, 0, "章",
                List.of(new CourseAuthoringService.SectionInput(null, 0, "")));
        assertStructureFailure(List.of(blankSection), "INVALID_STRUCTURE");
    }

    @Test
    void saveStructureCreatesMovesAndDeletesStableIds() {
        CourseChapterEntity oldChapter = chapter(courseId, contentId, UUID.randomUUID());
        CourseSectionEntity oldSection = new CourseSectionEntity();
        oldSection.id = UUID.randomUUID();
        oldSection.sectionId = sectionId;
        oldSection.contentId = contentId;
        oldSection.chapterId = oldChapter.chapterId;
        oldSection.seq = 0;
        oldSection.title = "旧节";
        oldSection.bodyMarkdown = "保留正文";
        when(repo.chapters(contentId)).thenReturn(List.of(oldChapter));
        when(repo.sections(contentId)).thenReturn(List.of(oldSection));
        when(repo.bindings(contentId, "SECTION", sectionId)).thenReturn(List.of());
        CourseChapterEntity removedChapter = chapter(courseId, contentId, UUID.randomUUID());
        when(repo.chapters(contentId)).thenReturn(List.of(oldChapter, removedChapter));
        var result = service.saveStructure(teacher, courseId, new CourseAuthoringService.StructureRequest(1,
                List.of(new CourseAuthoringService.ChapterInput(oldChapter.chapterId, 1, "新标题",
                        List.of(new CourseAuthoringService.SectionInput(sectionId, 2, "新节标题"))),
                        new CourseAuthoringService.ChapterInput(null, 3, "新章", List.of()))));
        assertThat(result.draftRevision()).isEqualTo(2);
        assertThat(oldSection.title).isEqualTo("新节标题");
        assertThat(oldSection.bodyMarkdown).isEqualTo("保留正文");
        assertThat(oldChapter.seq).isEqualTo(1);
        assertThat(result.chapters()).hasSize(2);
        verify(repo).remove(removedChapter);
    }

    @Test
    void saveBindingsValidatesTargetsAndRemovesOnlyUnusedBindings() {
        assertBindingFailure(List.of(new CourseAuthoringService.BindingInput("BAD", null, UUID.randomUUID())));
        assertBindingFailure(List.of(new CourseAuthoringService.BindingInput("COURSE", sectionId, UUID.randomUUID())));
        assertBindingFailure(List.of(new CourseAuthoringService.BindingInput("SECTION", UUID.randomUUID(),
                UUID.randomUUID())));
        assertBindingFailure(List.of(new CourseAuthoringService.BindingInput("COURSE", null, null)));
        CourseAuthoringService.BindingInput input = new CourseAuthoringService.BindingInput("SECTION", sectionId,
                UUID.randomUUID());
        assertBindingFailure(List.of(input, input));

        CourseBindingEntity courseBinding = binding(contentId, "COURSE", null, UUID.randomUUID());
        CourseBindingEntity removed = binding(contentId, "COURSE", null, UUID.randomUUID());
        when(repo.bindings(contentId)).thenReturn(List.of(courseBinding, removed));
        when(repo.hasSectionReferences(contentId, sectionId)).thenReturn(false);
        var result = service.saveBindings(teacher, courseId, new CourseAuthoringService.BindingsRequest(1,
                List.of(input)));
        assertThat(result.draftRevision()).isEqualTo(2);
        verify(repo).remove(removed);
        verify(repo).persist(any(CourseBindingEntity.class));
    }

    @Test
    void saveSectionBodyRejectsInvalidReferencesAndUnsafeMarkdown() {
        UUID refId = UUID.randomUUID();
        UUID fileId = UUID.randomUUID();
        when(repo.bindings(contentId, "SECTION", sectionId)).thenReturn(List.of());
        assertBodyFailure("x ::material{ref=\"" + refId + "\"}", List.of(ref(refId, fileId, "PDF")),
                "REFERENCE_WITHOUT_BINDING");
        CourseBindingEntity binding = binding(contentId, "SECTION", sectionId, UUID.randomUUID());
        when(repo.bindings(contentId, "SECTION", sectionId)).thenReturn(List.of(binding));
        when(materials.resolveForDraft(any(), any(), eq(fileId))).thenReturn(new MaterialPorts.LogicalFile(
                binding.materialId, fileId, "a.pdf", "application/pdf"));
        assertBodyFailure("", List.of(ref(refId, fileId, "BAD")), "INVALID_REFERENCE");
        assertBodyFailure("", List.of(ref(refId, fileId, "PDF"), ref(refId, fileId, "PDF")), "INVALID_REFERENCE");
        assertBodyFailure("body", List.of(ref(refId, fileId, "PDF")), "INVALID_REFERENCE");
        assertBodyFailure("::material{ref=\"" + refId + "\"}", List.of(), "INVALID_REFERENCE");
        assertBodyFailure("::material{ref=\"bad\"}", List.of(ref(refId, fileId, "PDF")), "INVALID_REFERENCE");
        assertBodyFailure("::material{ref=\"" + refId + "\"} ::material{ref=\"" + refId + "\"}",
                List.of(ref(refId, fileId, "PDF")), "INVALID_REFERENCE");
        for (String unsafe : List.of("<iframe src=x>", "<script>x</script>", "[link](javascript:alert(1))",
                "[link](vbscript:x)", "![image](data:text/html,x)",
                "x".repeat(210), "X-Amz-Signature=abcdefghijklmnopqrstuvwxyz",
                "<div>x</div>")) {
            assertBodyFailure(unsafe, List.of(), "INVALID_MARKDOWN");
        }
        assertBodyFailure("::material{ref=\"" + refId + "\"}", List.of(ref(refId, fileId, "PDF")),
                null, null, 1_000_001);
    }

    @Test
    void saveSectionBodyRequiresMaterialPortAndMatchingBinding() {
        UUID refId = UUID.randomUUID();
        UUID fileId = UUID.randomUUID();
        CourseBindingEntity binding = binding(contentId, "SECTION", sectionId, UUID.randomUUID());
        when(repo.bindings(contentId, "SECTION", sectionId)).thenReturn(List.of(binding));
        String body = "::material{ref=\"" + refId + "\"}";
        List<CourseAuthoringService.ReferenceInput> references = List.of(ref(refId, fileId, "PDF"));
        assertThatThrownBy(() -> new CourseAuthoringService(repo, provider(names), provider(null))
                .saveSectionBody(teacher, courseId, sectionId,
                        new CourseAuthoringService.BodyRequest(1, body, references)))
                .isInstanceOfSatisfying(CourseFailure.class,
                        failure -> assertThat(failure.code()).isEqualTo("DEPENDENCY_UNAVAILABLE"));
        when(materials.resolveForDraft(any(), any(), eq(fileId))).thenReturn(new MaterialPorts.LogicalFile(
                UUID.randomUUID(), fileId, "a.pdf", "application/pdf"));
        assertBodyFailure(body, references, "REFERENCE_BINDING_MISMATCH");
        when(materials.resolveForDraft(any(), any(), eq(fileId))).thenReturn(new MaterialPorts.LogicalFile(
                binding.materialId, fileId, "a.pdf", "application/pdf"));
        var saved = service.saveSectionBody(teacher, courseId, sectionId,
                new CourseAuthoringService.BodyRequest(1, body, references));
        assertThat(saved.draftRevision()).isEqualTo(2);
        assertThat(saved.bodyMarkdown()).isEqualTo(body);
    }

    private void assertStructureFailure(List<CourseAuthoringService.ChapterInput> chapters, String code) {
        assertFailure(() -> service.saveStructure(teacher, courseId,
                new CourseAuthoringService.StructureRequest(1, chapters)), code);
    }

    private void assertBindingFailure(List<CourseAuthoringService.BindingInput> bindings) {
        assertFailure(() -> service.saveBindings(teacher, courseId,
                new CourseAuthoringService.BindingsRequest(1, bindings)), "INVALID_BINDING");
    }

    private void assertBodyFailure(String body, List<CourseAuthoringService.ReferenceInput> references,
            String code) {
        assertBodyFailure(body, references, code, null, 1);
    }

    private void assertBodyFailure(String body, List<CourseAuthoringService.ReferenceInput> references,
            String code, Object ignored, int revision) {
        assertFailure(() -> service.saveSectionBody(teacher, courseId, sectionId,
                new CourseAuthoringService.BodyRequest(revision, body, references)), code);
    }

    private static void assertFailure(org.assertj.core.api.ThrowableAssert.ThrowingCallable action, String code) {
        assertThatThrownBy(action).isInstanceOfSatisfying(CourseFailure.class, failure -> {
            if (code != null) {
                assertThat(failure.code()).isEqualTo(code);
            }
        });
    }

    private static CourseAuthoringService.ReferenceInput ref(UUID referenceId, UUID fileId, String mode) {
        return new CourseAuthoringService.ReferenceInput(referenceId, fileId, mode);
    }

    private static CourseChapterEntity chapter(UUID courseId, UUID contentId, UUID chapterId) {
        CourseChapterEntity chapter = new CourseChapterEntity();
        chapter.id = UUID.randomUUID();
        chapter.chapterId = chapterId;
        chapter.contentId = contentId;
        chapter.title = "章";
        return chapter;
    }

    private static CourseBindingEntity binding(UUID contentId, String type, UUID targetId, UUID materialId) {
        CourseBindingEntity binding = new CourseBindingEntity();
        binding.id = UUID.randomUUID();
        binding.contentId = contentId;
        binding.targetType = type;
        binding.targetId = targetId;
        binding.materialId = materialId;
        return binding;
    }
}
