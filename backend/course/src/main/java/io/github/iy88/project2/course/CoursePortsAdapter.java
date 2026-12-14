package io.github.iy88.project2.course;

import io.github.iy88.project2.contracts.course.CoursePorts;
import io.github.iy88.project2.contracts.course.FeedbackPorts;
import io.github.iy88.project2.contracts.course.FeedbackPorts.Evidence;
import io.github.iy88.project2.contracts.course.FeedbackPorts.RelatedMaterial;
import io.github.iy88.project2.contracts.course.FeedbackPorts.Target;
import io.github.iy88.project2.contracts.course.FeedbackPorts.TargetType;
import io.github.iy88.project2.contracts.course.LearningPorts;
import io.github.iy88.project2.contracts.course.LearningPorts.CourseTitles;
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
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.TreeMap;
import java.util.UUID;
import java.util.function.Function;
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.stereotype.Component;
import org.springframework.transaction.annotation.Transactional;

/** Contract ports consumed by material, learning, feedback and index slices. */
@Component
public class CoursePortsAdapter extends CourseSupport
        implements CoursePorts, PublicCourseTagPort, LearningPorts.CourseRecordTitles, FeedbackPorts.TargetEvidence {

    public CoursePortsAdapter(CourseRepository repo, ObjectProvider<CourseAccountNames> accountNames,
            ObjectProvider<MaterialPorts> materials) {
        super(repo, accountNames, materials);
    }

    @Override
    @Transactional(readOnly = true)
    public FrozenCourse frozenForIndex(PublicationPort.ExecutionKey execution) {
        PublicationPort.Candidate candidate = execution.candidate();
        CourseContentEntity content = repo.content(candidate.candidateId()).orElseThrow(() ->
                CourseFailure.notFound("PUBLICATION_NOT_FOUND", "Publication candidate not found."));
        CourseEntity course = repo.course(content.courseId, false).orElseThrow(() ->
                CourseFailure.notFound("COURSE_NOT_FOUND", "Course not found."));
        UUID expected = repo.publication(content.id)
                .map(value -> value.expectedPublishedContentId).orElse(course.currentPublishedContentId);
        List<IndexSection> sections = new ArrayList<>();
        for (CourseChapterEntity chapter : repo.chapters(content.id)) {
            for (CourseSectionEntity section : repo.sections(content.id)) {
                if (section.chapterId.equals(chapter.chapterId)) {
                    sections.add(new IndexSection(chapter.chapterId, chapter.title, section.sectionId,
                            section.title, section.bodyMarkdown));
                }
            }
        }
        String digest = contentDigest(content);
        ActiveCourseIdentity identity = new ActiveCourseIdentity(course.id, content.id,
                candidate.publicationEpoch());
        return new FrozenCourse(identity, content.name, content.intro, content.revision, digest, expected, sections);
    }

    @Override
    @Transactional(readOnly = true)
    public ActiveProjection activeProjection(List<UUID> courseIds, List<UUID> materialIds) {
        List<UUID> requestedCourses = courseIds == null ? List.of() : courseIds;
        if (requestedCourses.isEmpty()) {
            return new ActiveProjection(List.of(), List.of(), List.of(), List.of());
        }
        Set<UUID> requestedMaterials = materialIds == null ? Set.of() : new HashSet<>(materialIds);
        List<CoursePublicRow> rows = repo.publishedCourses(requestedCourses);
        if (!requestedMaterials.isEmpty()) {
            rows = rows.stream().filter(row -> repo.bindings(row.contentId()).stream()
                    .anyMatch(binding -> requestedMaterials.contains(binding.materialId))).toList();
        }
        List<ActiveCourse> active = new ArrayList<>();
        List<Binding> sectionBindings = new ArrayList<>();
        Map<UUID, UUID> contentToCourse = new HashMap<>();
        Map<UUID, List<UUID>> tagsByContent = new HashMap<>();
        for (CoursePublicRow row : rows) {
            contentToCourse.put(row.contentId(), row.courseId());
            List<UUID> tagIds = repo.contentTags(row.contentId()).stream().map(value -> value.tagId).toList();
            tagsByContent.put(row.contentId(), tagIds);
            active.add(new ActiveCourse(row.courseId(), row.contentId(), row.publicationEpoch(),
                    row.firstPublishedAt(), row.categoryId(), tagIds));
        }
        if (rows.isEmpty()) {
            return new ActiveProjection(List.of(), List.of(), List.of(), List.of());
        }
        for (CourseBindingEntity binding : repo.bindingsForContents(contentToCourse.keySet())) {
            if ("SECTION".equals(binding.targetType)
                    && (requestedMaterials.isEmpty() || requestedMaterials.contains(binding.materialId))) {
                sectionBindings.add(new Binding(binding.id, new SectionContext(contentToCourse.get(binding.contentId),
                        binding.contentId, binding.targetId), binding.materialId));
            }
        }
        List<DirectoryEntry> categories = repo.activeCategories().stream()
                .map(value -> new DirectoryEntry(value.id, value.name)).toList();
        List<DirectoryEntry> tags = repo.activeTags().stream()
                .map(value -> new DirectoryEntry(value.id, value.name)).toList();
        return new ActiveProjection(active, sectionBindings, categories, tags);
    }

    @Override
    @Transactional(readOnly = true)
    public BrowsePage browse(BrowseFilter filter) {
        List<CoursePublicRow> rows = repo.publishedCourses();
        List<BrowseCourse> all = new ArrayList<>();
        for (CoursePublicRow row : rows) {
            if (filter.categoryId() != null && !filter.categoryId().equals(row.categoryId())) {
                continue;
            }
            List<UUID> tagIds = repo.contentTags(row.contentId()).stream().map(value -> value.tagId).toList();
            if (filter.tagIds() != null && !filter.tagIds().isEmpty()
                    && tagIds.stream().noneMatch(filter.tagIds()::contains)) {
                continue;
            }
            ActiveCourse active = new ActiveCourse(row.courseId(), row.contentId(), row.publicationEpoch(),
                    row.firstPublishedAt(), row.categoryId(), tagIds);
            all.add(new BrowseCourse(active, row.name(), row.intro(), null));
        }
        int offset = decodeCursor(filter.cursor());
        if (filter.limit() < 1) {
            throw CourseFailure.badRequest("INVALID_REQUEST", "Invalid limit.");
        }
        int limit = filter.limit();
        if (offset < 0 || offset > all.size()) {
            throw CourseFailure.badRequest("INVALID_REQUEST", "Invalid cursor.");
        }
        int to = Math.min(offset + limit, all.size());
        List<BrowseCourse> items = List.copyOf(all.subList(offset, to));
        String next = to < all.size() ? encodeCursor(to) : null;
        return new BrowsePage(items, next);
    }

    @Override
    @Transactional(readOnly = true)
    public SectionReference resolveReference(Subject viewer, SectionContext section, UUID referenceId) {
        CourseEntity course = repo.course(section.courseId(), false).orElseThrow(() ->
                CourseFailure.notFound("COURSE_NOT_FOUND", "Course not found."));
        if (!section.contentId().equals(course.currentPublishedContentId)) {
            throw CourseFailure.conflict("COURSE_CONTENT_CHANGED", "The course content changed; reload.");
        }
        CourseSectionReferenceEntity reference = repo.reference(section.contentId(), section.sectionId(), referenceId)
                .orElseThrow(() -> CourseFailure.notFound("REFERENCE_NOT_FOUND", "Reference not found."));
        CourseBindingEntity binding = repo.bindings(section.contentId(), "SECTION", section.sectionId()).stream()
                .filter(value -> value.materialId.equals(reference.materialId)).findFirst()
                .orElseThrow(() -> CourseFailure.notFound("REFERENCE_NOT_FOUND", "Reference binding not found."));
        return new SectionReference(binding(binding, section), reference.logicalFileId,
                DisplayMode.valueOf(reference.displayMode));
    }

    @Override
    @Transactional(readOnly = true)
    public void requireDraftAccess(Subject viewer, DraftAccessContext draft) {
        CourseEntity course = repo.course(draft.courseId(), false).orElseThrow(() ->
                CourseFailure.notFound("COURSE_NOT_FOUND", "Course not found."));
        if (!administrator(viewer.accountId()) && !repo.isMaintainer(course.id, viewer.accountId())) {
            throw CourseFailure.forbidden();
        }
        CourseContentEntity content = repo.draftContent(course.id).orElseThrow(() ->
                CourseFailure.notFound("COURSE_DRAFT_NOT_FOUND", "Course draft not found."));
        if (!content.id.equals(draft.contentId()) || course.draftRevision != draft.draftRevision()) {
            throw CourseFailure.conflict("DRAFT_REVISION_CONFLICT", "The draft changed; reload.",
                    Map.of("draftRevision", course.draftRevision));
        }
    }

    @Override
    @Transactional(readOnly = true)
    public SectionReference resolveDraftReference(Subject viewer, DraftAccessContext draft, UUID sectionId,
            UUID referenceId) {
        requireDraftAccess(viewer, draft);
        CourseContentEntity content = repo.draftContent(draft.courseId()).orElseThrow(() ->
                CourseFailure.notFound("COURSE_DRAFT_NOT_FOUND", "Course draft not found."));
        CourseSectionReferenceEntity reference = repo.reference(content.id, sectionId, referenceId)
                .orElseThrow(() -> CourseFailure.notFound("REFERENCE_NOT_FOUND", "Reference not found."));
        CourseBindingEntity binding = repo.bindings(content.id, "SECTION", sectionId).stream()
                .filter(value -> value.materialId.equals(reference.materialId)).findFirst()
                .orElseThrow(() -> CourseFailure.notFound("REFERENCE_NOT_FOUND", "Reference binding not found."));
        SectionContext context = new SectionContext(content.courseId, content.id, sectionId);
        return new SectionReference(binding(binding, context), reference.logicalFileId,
                DisplayMode.valueOf(reference.displayMode));
    }

    @Override
    @Transactional(readOnly = true)
    public TakedownImpact takedownImpact(UUID materialId, UUID materialVersionId) {
        return impact(materialId);
    }

    @Override
    @Transactional
    public TakedownImpact recheckAndApplyTakedown(UUID materialId, UUID materialVersionId,
            String expectedFingerprint) {
        TakedownImpact current = impact(materialId);
        if (expectedFingerprint != null && !expectedFingerprint.equals(current.fingerprint())) {
            throw CourseFailure.conflict("TAKEDOWN_IMPACT_CHANGED", "The takedown impact changed; recompute.",
                    Map.of("fingerprint", current.fingerprint()));
        }
        List<ActiveCourseIdentity> ordered = current.courses().stream()
                .sorted(java.util.Comparator.comparing(ActiveCourseIdentity::courseId)).toList();
        for (ActiveCourseIdentity affected : ordered) {
            CourseEntity course = repo.course(affected.courseId(), true).orElse(null);
            if (course == null || !affected.contentId().equals(course.currentPublishedContentId)) {
                continue;
            }
            Instant now = Instant.now();
            CourseSnapshotEntity snapshot = new CourseSnapshotEntity();
            snapshot.id = UUID.randomUUID();
            snapshot.courseId = course.id;
            snapshot.event = "CASCADE_OFFLINE";
            snapshot.contentId = course.currentPublishedContentId;
            snapshot.publishedFlag = false;
            snapshot.reviewRequestId = null;
            snapshot.takenAt = now;
            snapshot.takenBy = materialId;
            repo.persist(snapshot);
            for (CourseBindingEntity binding : repo.bindings(course.currentPublishedContentId)) {
                CourseSnapshotBindingEntity row = new CourseSnapshotBindingEntity();
                row.id = UUID.randomUUID();
                row.snapshotId = snapshot.id;
                row.targetType = binding.targetType;
                row.targetId = binding.targetId;
                row.materialId = binding.materialId;
                row.materialNameSnapshot = binding.materialId.toString();
                row.materialVersionLabelSnapshot = null;
                row.materialVersionIdSnapshot = null;
                repo.persist(row);
            }
            course.currentPublishedContentId = null;
            course.publicationEpoch++;
            course.publicationStatus = "OFFLINE";
            course.updatedAt = now;
            for (CoursePublicationEntity publication : repo.publications(course.id)) {
                if ("PENDING".equals(publication.status) || "FAILED".equals(publication.status)) {
                    publication.status = "SUPERSEDED";
                    publication.updatedAt = now;
                }
            }
        }
        repo.flush();
        return current;
    }

    @Override
    @Transactional(readOnly = true)
    public Page list(Filter filter) {
        if (filter.categoryId() != null) {
            boolean activeCategory = repo.category(filter.categoryId(), false)
                    .map(value -> "ACTIVE".equals(value.status)).orElse(false);
            if (!activeCategory) {
                throw CourseFailure.badRequest("INVALID_REQUEST", "Unknown category.");
            }
        }
        if (filter.limit() < 1) {
            throw CourseFailure.badRequest("INVALID_REQUEST", "Invalid limit.");
        }
        List<CoursePublicRow> rows = repo.publishedCourses().stream()
                .filter(row -> filter.categoryId() == null || filter.categoryId().equals(row.categoryId()))
                .toList();
        Set<UUID> used = new HashSet<>();
        for (CoursePublicRow row : rows) {
            for (CourseContentTagEntity tag : repo.contentTags(row.contentId())) {
                used.add(tag.tagId);
            }
        }
        String scope = filter.categoryId() == null ? "-" : filter.categoryId().toString();
        UUID after = null;
        if (filter.cursor() != null && !filter.cursor().isBlank()) {
            try {
                String decoded = new String(Base64.getUrlDecoder().decode(filter.cursor()), StandardCharsets.UTF_8);
                int separator = decoded.indexOf(':');
                if (separator <= 0 || !scope.equals(decoded.substring(0, separator))) {
                    throw new IllegalArgumentException("Cursor scope mismatch");
                }
                after = UUID.fromString(decoded.substring(separator + 1));
            } catch (IllegalArgumentException failure) {
                throw CourseFailure.badRequest("INVALID_REQUEST", "Invalid cursor.");
            }
        }
        UUID cursor = after;
        List<CourseTagEntity> tags = repo.activeTags().stream()
                .filter(tag -> used.contains(tag.id) && (cursor == null || tag.id.compareTo(cursor) > 0))
                .sorted(java.util.Comparator.comparing(tag -> tag.id))
                .toList();
        int limit = filter.limit();
        boolean more = tags.size() > limit;
        List<DirectoryEntry> items = tags.stream().limit(limit)
                .map(tag -> new DirectoryEntry(tag.id, tag.name)).toList();
        String next = more && !items.isEmpty()
                ? Base64.getUrlEncoder().withoutPadding().encodeToString(
                        (scope + ":" + items.getLast().id()).getBytes(StandardCharsets.UTF_8))
                : null;
        return new Page(items, next);
    }

    @Override
    @Transactional(readOnly = true)
    public CourseTitles readCurrentTitles(UUID viewerAccountId, List<UUID> courseIds, List<SectionKey> sections) {
        Map<UUID, String> courses = new LinkedHashMap<>();
        if (courseIds != null && !courseIds.isEmpty()) {
            for (CoursePublicRow row : repo.publishedCourses(courseIds)) {
                courses.put(row.courseId(), row.name());
            }
        }
        Map<SectionKey, String> sectionTitles = new LinkedHashMap<>();
        if (sections != null && !sections.isEmpty()) {
            Map<UUID, CoursePublicRow> byCourse = new HashMap<>();
            for (CoursePublicRow row : repo.publishedCourses(
                    sections.stream().map(SectionKey::courseId).distinct().toList())) {
                byCourse.put(row.courseId(), row);
            }
            for (SectionKey key : sections) {
                CoursePublicRow row = byCourse.get(key.courseId());
                if (row == null) {
                    continue;
                }
                repo.section(row.contentId(), key.sectionId())
                        .ifPresent(section -> sectionTitles.put(key, section.title));
            }
        }
        return new CourseTitles(courses, sectionTitles);
    }

    @Override
    @Transactional(readOnly = true)
    public Evidence resolve(Subject actor, Target target, List<RelatedMaterial> requestedMaterials) {
        CourseEntity course = requireFeedbackCourse(target);
        CourseContentEntity content = requireFeedbackContent(course, target);
        Map<UUID, List<RelatedMaterial>> related = new HashMap<>();
        Set<UUID> authorized = new HashSet<>();
        String label = resolveTargetLabel(content, target, related, authorized);
        List<RelatedMaterial> materials = requestedMaterials(requestedMaterials, authorized);
        List<UUID> maintainers = repo.maintainers(course.id).stream().map(value -> value.accountId).toList();
        return new Evidence(target, label, null, materials, maintainers);
    }

    private CourseEntity requireFeedbackCourse(Target target) {
        if (target.courseId() == null || target.type() == TargetType.MATERIAL) {
            throw CourseFailure.notFound("FEEDBACK_TARGET_NOT_FOUND", "Feedback target not found.");
        }
        CourseEntity course = repo.course(target.courseId(), false).orElseThrow(() ->
                CourseFailure.notFound("FEEDBACK_TARGET_NOT_FOUND", "Feedback target not found."));
        if (course.currentPublishedContentId == null) {
            throw CourseFailure.notFound("FEEDBACK_TARGET_NOT_FOUND", "Feedback target not found.");
        }
        return course;
    }

    private CourseContentEntity requireFeedbackContent(CourseEntity course, Target target) {
        UUID contentId = target.contentId() == null ? course.currentPublishedContentId : target.contentId();
        if (!contentId.equals(course.currentPublishedContentId)) {
            throw CourseFailure.notFound("FEEDBACK_TARGET_NOT_FOUND", "Feedback target not found.");
        }
        return repo.content(contentId).orElseThrow(() ->
                CourseFailure.notFound("FEEDBACK_TARGET_NOT_FOUND", "Feedback target not found."));
    }

    private String resolveTargetLabel(CourseContentEntity content, Target target,
            Map<UUID, List<RelatedMaterial>> related, Set<UUID> authorized) {
        return switch (target.type()) {
            case COURSE -> courseLabel(content, related, authorized);
            case CHAPTER -> chapterLabel(content, target.targetId(), related, authorized);
            case SECTION -> sectionLabel(content, target.targetId(), related, authorized);
            default -> throw CourseFailure.notFound("FEEDBACK_TARGET_NOT_FOUND", "Feedback target not found.");
        };
    }

    private String courseLabel(CourseContentEntity content, Map<UUID, List<RelatedMaterial>> related,
            Set<UUID> authorized) {
        for (CourseBindingEntity binding : repo.bindings(content.id, "COURSE", null)) {
            addRelated(related, binding.materialId, null);
            authorized.add(binding.materialId);
        }
        return content.name;
    }

    private String chapterLabel(CourseContentEntity content, UUID chapterId,
            Map<UUID, List<RelatedMaterial>> related, Set<UUID> authorized) {
        CourseChapterEntity chapter = repo.chapters(content.id).stream()
                .filter(value -> value.chapterId.equals(chapterId)).findFirst()
                .orElseThrow(() -> CourseFailure.notFound("FEEDBACK_TARGET_NOT_FOUND",
                        "Feedback target not found."));
        for (CourseSectionEntity section : repo.sections(content.id)) {
            if (!section.chapterId.equals(chapter.chapterId)) {
                continue;
            }
            for (CourseBindingEntity binding : repo.bindings(content.id, "SECTION", section.sectionId)) {
                addRelated(related, binding.materialId, null);
                authorized.add(binding.materialId);
            }
        }
        return chapter.title;
    }

    private String sectionLabel(CourseContentEntity content, UUID sectionId,
            Map<UUID, List<RelatedMaterial>> related, Set<UUID> authorized) {
        CourseSectionEntity section = repo.section(content.id, sectionId).orElseThrow(() ->
                CourseFailure.notFound("FEEDBACK_TARGET_NOT_FOUND", "Feedback target not found."));
        for (CourseBindingEntity binding : repo.bindings(content.id, "SECTION", section.sectionId)) {
            addRelated(related, binding.materialId, null);
            authorized.add(binding.materialId);
        }
        return section.title;
    }

    private static List<RelatedMaterial> requestedMaterials(List<RelatedMaterial> requestedMaterials,
            Set<UUID> authorized) {
        List<RelatedMaterial> materials = new ArrayList<>();
        if (requestedMaterials != null) {
            for (RelatedMaterial requested : requestedMaterials) {
                if (requested != null && authorized.contains(requested.materialId())) {
                    materials.add(new RelatedMaterial(requested.materialId(), null));
                }
            }
        }
        return materials;
    }

    private static void addRelated(Map<UUID, List<RelatedMaterial>> related, UUID materialId, UUID versionId) {
        related.computeIfAbsent(materialId, key -> new ArrayList<>()).add(new RelatedMaterial(materialId, versionId));
    }

    private TakedownImpact impact(UUID materialId) {
        Map<UUID, ActiveCourseIdentity> courses = new TreeMap<>();
        for (CourseBindingEntity binding : repo.publishedBindingsForMaterial(materialId)) {
            CourseContentEntity content = repo.content(binding.contentId).orElse(null);
            if (content == null) {
                continue;
            }
            repo.course(content.courseId, false).ifPresent(course -> {
                if (binding.contentId.equals(course.currentPublishedContentId)) {
                    courses.putIfAbsent(course.id, new ActiveCourseIdentity(course.id, course.currentPublishedContentId,
                            course.publicationEpoch));
                }
            });
        }
        List<String> parts = new ArrayList<>();
        for (ActiveCourseIdentity identity : courses.values()) {
            parts.add(identity.courseId() + ":" + identity.contentId());
        }
        return new TakedownImpact(List.copyOf(courses.values()), digest(parts));
    }

    private String contentDigest(CourseContentEntity content) {
        List<String> parts = new ArrayList<>();
        parts.add(content.courseId.toString());
        parts.add(content.name);
        parts.add(content.intro == null ? "" : content.intro);
        for (CourseChapterEntity chapter : repo.chapters(content.id)) {
            parts.add("c:" + chapter.chapterId + ":" + chapter.seq + ":" + chapter.title);
        }
        for (CourseSectionEntity section : repo.sections(content.id)) {
            parts.add("s:" + section.sectionId + ":" + section.chapterId + ":" + section.seq + ":"
                    + section.title + ":" + section.bodyMarkdown);
        }
        for (CourseBindingEntity binding : repo.bindings(content.id)) {
            parts.add("b:" + binding.targetType + ":" + binding.targetId + ":" + binding.materialId);
        }
        return digest(parts);
    }

    private static CoursePorts.Binding binding(CourseBindingEntity binding, SectionContext section) {
        return new Binding(binding.id, new SectionContext(section.courseId(), section.contentId(), section.sectionId()),
                binding.materialId);
    }

    private static String encodeCursor(int offset) {
        return Base64.getUrlEncoder().withoutPadding().encodeToString(
                Integer.toString(offset).getBytes(StandardCharsets.UTF_8));
    }

    private static int decodeCursor(String cursor) {
        if (cursor == null || cursor.isBlank()) {
            return 0;
        }
        try {
            return Integer.parseInt(new String(Base64.getUrlDecoder().decode(cursor), StandardCharsets.UTF_8));
        } catch (IllegalArgumentException failure) {
            throw CourseFailure.badRequest("INVALID_REQUEST", "Invalid cursor.");
        }
    }
}
