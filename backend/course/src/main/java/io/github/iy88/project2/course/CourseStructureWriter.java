package io.github.iy88.project2.course;

import io.github.iy88.project2.course.CourseAuthoringService.ChapterInput;
import io.github.iy88.project2.course.CourseAuthoringService.SectionInput;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.UUID;
import java.util.function.Function;

/** Applies validated chapter and section structure edits to a draft content row. */
final class CourseStructureWriter {
    private static final int MAX_NAME = 120;

    private final CourseRepository repo;

    CourseStructureWriter(CourseRepository repo) {
        this.repo = repo;
    }

    void apply(CourseContentEntity draft, List<ChapterInput> chapters) {
        List<CourseChapterEntity> existingChapters = repo.chapters(draft.id);
        List<CourseSectionEntity> existingSections = repo.sections(draft.id);
        Map<UUID, CourseChapterEntity> chapterById = index(existingChapters, value -> value.chapterId);
        Map<UUID, CourseSectionEntity> sectionById = index(existingSections, value -> value.sectionId);
        validateStructure(chapters, chapterById, sectionById);
        detachSequences(existingChapters, existingSections);
        repo.flush();

        Set<UUID> keptChapters = new HashSet<>();
        Set<UUID> keptSections = new HashSet<>();
        collectKeptIds(chapters, keptChapters, keptSections);
        removeUnusedSections(draft.id, existingSections, keptSections);
        repo.flush();
        removeUnusedChapters(existingChapters, keptChapters);
        repo.flush();
        Map<ChapterInput, UUID> chapterIds = upsertChapters(draft, chapters, chapterById);
        repo.flush();
        upsertSections(draft, chapters, chapterIds, sectionById);
        repo.flush();
    }

    private static void detachSequences(List<CourseChapterEntity> chapters, List<CourseSectionEntity> sections) {
        for (CourseChapterEntity chapter : chapters) {
            chapter.seq += 100000;
        }
        for (CourseSectionEntity section : sections) {
            section.seq += 100000;
        }
    }

    private static void collectKeptIds(List<ChapterInput> chapters, Set<UUID> keptChapters,
            Set<UUID> keptSections) {
        for (ChapterInput input : chapters) {
            if (input.chapterId() != null) {
                keptChapters.add(input.chapterId());
            }
            for (SectionInput section : input.sections()) {
                if (section.sectionId() != null) {
                    keptSections.add(section.sectionId());
                }
            }
        }
    }

    private void removeUnusedSections(UUID contentId, List<CourseSectionEntity> sections,
            Set<UUID> keptSections) {
        for (CourseSectionEntity section : sections) {
            if (keptSections.contains(section.sectionId)) {
                continue;
            }
            repo.deleteReferences(contentId, section.sectionId);
            for (CourseBindingEntity binding : repo.bindings(contentId, "SECTION", section.sectionId)) {
                repo.remove(binding);
            }
            repo.remove(section);
        }
    }

    private void removeUnusedChapters(List<CourseChapterEntity> chapters, Set<UUID> keptChapters) {
        for (CourseChapterEntity chapter : chapters) {
            if (!keptChapters.contains(chapter.chapterId)) {
                repo.remove(chapter);
            }
        }
    }

    private Map<ChapterInput, UUID> upsertChapters(CourseContentEntity draft, List<ChapterInput> chapters,
            Map<UUID, CourseChapterEntity> chapterById) {
        Map<ChapterInput, UUID> chapterIds = new HashMap<>();
        for (ChapterInput input : chapters) {
            CourseChapterEntity chapter = input.chapterId() == null ? null : chapterById.get(input.chapterId());
            boolean created = chapter == null;
            if (created) {
                chapter = new CourseChapterEntity();
                chapter.id = UUID.randomUUID();
                chapter.chapterId = input.chapterId() == null ? UUID.randomUUID() : input.chapterId();
                chapter.contentId = draft.id;
            }
            chapter.seq = input.seq();
            chapter.title = input.title().trim();
            if (created) {
                repo.persist(chapter);
            }
            chapterIds.put(input, chapter.chapterId);
        }
        return chapterIds;
    }

    private void upsertSections(CourseContentEntity draft, List<ChapterInput> chapters,
            Map<ChapterInput, UUID> chapterIds, Map<UUID, CourseSectionEntity> sectionById) {
        for (ChapterInput input : chapters) {
            UUID chapterId = chapterIds.get(input);
            for (SectionInput sectionInput : input.sections()) {
                CourseSectionEntity section = sectionInput.sectionId() == null ? null
                        : sectionById.get(sectionInput.sectionId());
                boolean created = section == null;
                if (created) {
                    section = new CourseSectionEntity();
                    section.id = UUID.randomUUID();
                    section.sectionId = sectionInput.sectionId() == null ? UUID.randomUUID()
                            : sectionInput.sectionId();
                    section.contentId = draft.id;
                    section.bodyMarkdown = "";
                }
                section.chapterId = chapterId;
                section.seq = sectionInput.seq();
                section.title = sectionInput.title().trim();
                if (created) {
                    repo.persist(section);
                }
            }
        }
    }

    private void validateStructure(List<ChapterInput> chapters, Map<UUID, CourseChapterEntity> chapterById,
            Map<UUID, CourseSectionEntity> sectionById) {
        Set<UUID> chapterIds = new HashSet<>();
        Set<Integer> chapterSeqs = new HashSet<>();
        Set<UUID> sectionIds = new HashSet<>();
        for (ChapterInput chapter : chapters) {
            if (chapter == null) {
                throw CourseFailure.badRequest("INVALID_STRUCTURE", "Chapter is required.");
            }
            if (chapter.chapterId() != null && (!chapterIds.add(chapter.chapterId())
                    || !chapterById.containsKey(chapter.chapterId()))) {
                throw CourseFailure.badRequest("INVALID_STRUCTURE", "Unknown or duplicate chapter.");
            }
            if (!chapterSeqs.add(chapter.seq()) || chapter.seq() < 0) {
                throw CourseFailure.badRequest("INVALID_STRUCTURE",
                        "Chapter sequence must be unique and non-negative.");
            }
            CourseSupport.requiredText(chapter.title(), MAX_NAME, "INVALID_STRUCTURE", "Chapter title");
            Set<Integer> sectionSeqs = new HashSet<>();
            for (SectionInput section : chapter.sections()) {
                if (section == null) {
                    throw CourseFailure.badRequest("INVALID_STRUCTURE", "Section is required.");
                }
                if (section.sectionId() != null && (!sectionIds.add(section.sectionId())
                        || !sectionById.containsKey(section.sectionId()))) {
                    throw CourseFailure.badRequest("INVALID_STRUCTURE", "Unknown or duplicate section.");
                }
                if (!sectionSeqs.add(section.seq()) || section.seq() < 0) {
                    throw CourseFailure.badRequest("INVALID_STRUCTURE",
                            "Section sequence must be unique within a chapter and non-negative.");
                }
                CourseSupport.requiredText(section.title(), MAX_NAME, "INVALID_STRUCTURE", "Section title");
            }
        }
    }

    private static <T> Map<UUID, T> index(List<T> values, Function<T, UUID> key) {
        Map<UUID, T> result = new HashMap<>();
        for (T value : values) {
            result.put(key.apply(value), value);
        }
        return result;
    }
}
