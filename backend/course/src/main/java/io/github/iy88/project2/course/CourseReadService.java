package io.github.iy88.project2.course;

import com.fasterxml.jackson.databind.ObjectMapper;
import io.github.iy88.project2.contracts.course.MaterialPorts;
import io.github.iy88.project2.core.cache.ProjectionCache;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.UUID;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

/** C-03, online TOC and C-04 reads. No access facts are written here. */
@Service
public class CourseReadService extends CourseSupport {

    @Autowired(required = false)
    private ProjectionCache cache = ProjectionCache.DIRECT;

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
        var section = repo.section(content.id, sectionId)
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
        long required = prefetchBytes(section.bodyMarkdown, references);
        if (maxBytes != null && required > maxBytes) {
            return new CourseViews.PrefetchTooLarge("TOO_LARGE", Math.max(1, required), content.id);
        }
        var navigation = navigation(chapterViews(content.id), section);
        return new CourseViews.SectionBody(course.id, content.id, sectionId, section.title,
                navigation.chapterTitle(), section.bodyMarkdown, references, required, navigation.previous(),
                navigation.next(), repo.hasPractice(content.id, sectionId));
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

    private List<CourseViews.CourseChapter> chapterViews(UUID contentId) {
        return cache.list("course-outline", contentId, CourseViews.CourseChapter.class,
                () -> readChapters(contentId));
    }

    private List<CourseViews.CourseChapter> readChapters(UUID contentId) {
        Map<UUID, CourseViews.CourseChapter> chapters = new LinkedHashMap<>();
        for (var row : repo.outline(contentId)) {
            var chapter = chapters.computeIfAbsent(row.chapterId(), id ->
                    new CourseViews.CourseChapter(id, row.chapterTitle(), row.chapterSeq(), new ArrayList<>()));
            if (row.sectionId() != null) {
                chapter.sections().add(new CourseViews.CourseSectionRef(row.sectionId(), row.sectionTitle(),
                        row.sectionSeq()));
            }
        }
        return List.copyOf(chapters.values());
    }

    private record Navigation(String chapterTitle, CourseViews.Neighbor previous, CourseViews.Neighbor next) { }

    private static Navigation navigation(List<CourseViews.CourseChapter> chapters, CourseSectionEntity target) {
        CourseViews.Neighbor previous = null;
        String chapterTitle = null;
        for (var chapter : chapters) {
            for (var section : chapter.sections()) {
                if (chapterTitle != null) {
                    return new Navigation(chapterTitle, previous, new CourseViews.Neighbor(section.sectionId(),
                            section.title()));
                }
                if (target.sectionId.equals(section.sectionId()) && target.chapterId.equals(chapter.chapterId())) {
                    chapterTitle = chapter.title();
                } else {
                    previous = new CourseViews.Neighbor(section.sectionId(), section.title());
                }
            }
        }
        if (chapterTitle == null) {
            throw CourseFailure.notFound("SECTION_NOT_FOUND", "Section not found.");
        }
        return new Navigation(chapterTitle, previous, null);
    }
}
