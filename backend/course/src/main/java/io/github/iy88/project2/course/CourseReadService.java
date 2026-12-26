package io.github.iy88.project2.course;

import com.fasterxml.jackson.databind.ObjectMapper;
import io.github.iy88.project2.contracts.course.MaterialPorts;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.UUID;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

/** C-03, online TOC and C-04 reads. No access facts are written here. */
@Service
public class CourseReadService extends CourseSupport {

    public CourseReadService(CourseRepository repo, CourseAccountNames accountNames, MaterialPorts materials) {
        super(repo, accountNames, materials);
    }

    @Transactional(readOnly = true)
    public CourseViews.CourseDetail getCourse(UUID courseId, int page, int size) {
        return getCourse(courseId, page, size, null, null, null);
    }

    @Transactional(readOnly = true)
    public CourseViews.CourseDetail getCourse(UUID courseId, int page, int size, CourseViews.MaterialScope scope,
            String mediaType, UUID materialVersionId) {
        CourseEntity course = requireCourse(courseId);
        CourseContentEntity content = published(course);
        var bindings = repo.bindings(content.id).stream()
                .filter(binding -> scope != CourseViews.MaterialScope.PUBLIC || "COURSE".equals(binding.targetType)).toList();
        var ids = bindings.stream().map(binding -> binding.materialId).distinct().toList();
        Map<UUID, MaterialPorts.ActiveMaterial> active = activeMaterials(ids);
        List<CourseViews.CourseMaterial> items = new ArrayList<>();
        var seen = new HashSet<UUID>();
        for (CourseBindingEntity binding : bindings) {
            var material = active.get(binding.materialId);
            if (scope != null && (material == null || !seen.add(binding.materialId))) {
                continue;
            }
            if (materialVersionId != null
                    && (material == null || !materialVersionId.equals(material.materialVersionId()))) {
                continue;
            }
            if (mediaType == null || material != null && mediaType.equals(material.mediaType())) {
                items.add(new CourseViews.CourseMaterial(binding.materialId,
                        material == null ? binding.materialId.toString() : material.name(),
                        binding.targetType, binding.targetId,
                        material == null ? null : material.materialVersionId(),
                        material == null ? null : material.mediaType()));
            }
        }
        int from = Math.toIntExact(Math.min(pageOffset(page, size), items.size()));
        int to = Math.min(from + size, items.size());
        var types = active.values().stream().map(MaterialPorts.ActiveMaterial::mediaType)
                .filter(Objects::nonNull).distinct().sorted().toList();
        return new CourseViews.CourseDetail(course.id, content.id, content.name, content.intro,
                chapterViews(content.id), List.copyOf(items.subList(from, to)), null, items.size(), types,
                repo.hasPractice(content.id, null));
    }

    private Map<UUID, MaterialPorts.ActiveMaterial> activeMaterials(List<UUID> ids) {
        Map<UUID, MaterialPorts.ActiveMaterial> result = new HashMap<>();
        if (!ids.isEmpty()) {
            for (var material : materials.activeProjection(ids)) {
                result.put(material.materialId(), material);
            }
        }
        return result;
    }

    @Transactional(readOnly = true)
    public CourseViews.CourseOutline getToc(UUID courseId) {
        CourseEntity course = requireCourse(courseId);
        CourseContentEntity content = published(course);
        return new CourseViews.CourseOutline(course.id, content.id, chapterViews(content.id));
    }

    @Transactional(readOnly = true)
    public Object getSection(UUID courseId, UUID sectionId, UUID contentId, Integer maxBytes,
            boolean validateOnly) {
        if (validateOnly) {
            if (contentId == null) {
                throw CourseFailure.badRequest("INVALID_REQUEST", "validateOnly requires contentId.");
            }
            if (maxBytes != null) {
                throw CourseFailure.badRequest("INVALID_REQUEST", "validateOnly cannot be combined with maxBytes.");
            }
        }
        CourseEntity course = requireCourse(courseId);
        if (course.currentPublishedContentId == null) {
            throw CourseFailure.notFound("COURSE_NOT_PUBLISHED", "Course is not published.");
        }
        if (contentId != null && !contentId.equals(course.currentPublishedContentId)) {
            throw CourseFailure.conflict("COURSE_CONTENT_CHANGED", "The course content changed; reload.");
        }
        CourseContentEntity content = repo.content(course.currentPublishedContentId).orElseThrow(() ->
                CourseFailure.notFound("COURSE_CONTENT_NOT_FOUND", "Course content not found."));
        FlatSection target = flatSections(content.id).stream()
                .filter(value -> value.section.sectionId.equals(sectionId)).findFirst()
                .orElseThrow(() -> CourseFailure.notFound("SECTION_NOT_FOUND", "Section not found."));
        if (validateOnly) {
            return null;
        }
        List<CourseSectionReferenceEntity> referenceRows = repo.references(content.id, sectionId);
        List<UUID> materialIds = referenceRows.stream().map(value -> value.materialId)
                .filter(Objects::nonNull).distinct().toList();
        var activeMaterials = activeMaterials(materialIds);
        List<CourseViews.SectionReferenceView> references = referenceRows.stream()
                .map(value -> {
                    MaterialPorts.ActiveMaterial material = activeMaterials.get(value.materialId);
                    return new CourseViews.SectionReferenceView(value.referenceId, value.logicalFileId,
                            value.displayMode, material == null ? "" : material.name(),
                            material == null ? null : material.materialVersionId());
                })
                .toList();
        long required = prefetchBytes(target.section.bodyMarkdown, references);
        if (maxBytes != null && required > maxBytes) {
            return new CourseViews.PrefetchTooLarge("TOO_LARGE", Math.max(1, required), content.id);
        }
        CourseViews.Neighbor prev = target.previous == null ? null
                : new CourseViews.Neighbor(target.previous.section.sectionId, target.previous.section.title);
        CourseViews.Neighbor next = target.next == null ? null
                : new CourseViews.Neighbor(target.next.section.sectionId, target.next.section.title);
        return new CourseViews.SectionBody(course.id, content.id, sectionId, target.section.title,
                target.chapter.title, target.section.bodyMarkdown, references, required, prev, next,
                repo.hasPractice(content.id, sectionId));
    }

    static long prefetchBytes(String body, List<CourseViews.SectionReferenceView> references) {
        try {
            return MAPPER.writeValueAsBytes(new PrefetchPayload(body == null ? "" : body, references)).length;
        } catch (com.fasterxml.jackson.core.JsonProcessingException failure) {
            throw new IllegalStateException(failure);
        }
    }

    private record PrefetchPayload(String bodyMarkdown, List<CourseViews.SectionReferenceView> references) { }

    private static final ObjectMapper MAPPER = new ObjectMapper();

    List<CourseViews.CourseChapter> chapterViews(UUID contentId) {
        List<CourseViews.CourseChapter> chapters = new ArrayList<>();
        List<CourseSectionEntity> sections = repo.sections(contentId);
        for (CourseChapterEntity chapter : repo.chapters(contentId)) {
            List<CourseViews.CourseSectionRef> refs = sections.stream()
                    .filter(section -> section.chapterId.equals(chapter.chapterId))
                    .map(section -> new CourseViews.CourseSectionRef(section.sectionId, section.title, section.seq))
                    .toList();
            chapters.add(new CourseViews.CourseChapter(chapter.chapterId, chapter.title, chapter.seq, refs));
        }
        return chapters;
    }

    List<FlatSection> flatSections(UUID contentId) {
        List<CourseChapterEntity> chapters = repo.chapters(contentId);
        List<CourseSectionEntity> sections = repo.sections(contentId);
        Map<UUID, List<CourseSectionEntity>> byChapter = new HashMap<>();
        for (CourseSectionEntity section : sections) {
            byChapter.computeIfAbsent(section.chapterId, key -> new ArrayList<>()).add(section);
        }
        List<FlatSection> flat = new ArrayList<>();
        for (CourseChapterEntity chapter : chapters) {
            for (CourseSectionEntity section : byChapter.getOrDefault(chapter.chapterId, List.of())) {
                flat.add(new FlatSection(chapter, section));
            }
        }
        for (int index = 0; index < flat.size(); index++) {
            if (index > 0) {
                flat.get(index).previous = flat.get(index - 1);
                flat.get(index - 1).next = flat.get(index);
            }
        }
        return flat;
    }

    static final class FlatSection {
        final CourseChapterEntity chapter;
        final CourseSectionEntity section;
        FlatSection previous;
        FlatSection next;

        FlatSection(CourseChapterEntity chapter, CourseSectionEntity section) {
            this.chapter = chapter;
            this.section = section;
        }
    }
}
