package io.github.iy88.project2.course;

import io.github.iy88.project2.contracts.course.CourseDirectoryRequestException;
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
import io.github.iy88.project2.core.cache.ProjectionCache;
import java.util.ArrayList;
import java.util.Base64;
import java.util.Collection;
import java.util.HashMap;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.TreeMap;
import java.util.UUID;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.stereotype.Component;
import org.springframework.transaction.annotation.Transactional;

/** Contract ports consumed by material, learning, feedback and index slices. */
@Component
public class CoursePortsAdapter extends CourseSupport
        implements CoursePorts, CoursePorts.HistoryAccess, PublicCourseTagPort, LearningPorts.CourseRecordTitles, LearningPorts.PublishedSections,
        FeedbackPorts.TargetEvidence {
    @Autowired(required = false)
    private ProjectionCache cache = ProjectionCache.DIRECT;

    private final PublicationPort publications;
    private final CourseIndexOutbox indexOutbox;

    public CoursePortsAdapter(CourseRepository repo, CourseAccountNames accountNames, MaterialPorts materials,
            PublicationPort publications, CourseIndexOutbox indexOutbox) {
        super(repo, accountNames, materials);
        this.publications = publications;
        this.indexOutbox = indexOutbox;
    }

    @Override
    @Transactional(readOnly = true)
    public FrozenCourse frozenForIndex(PublicationPort.ExecutionKey execution) {
        PublicationPort.Candidate candidate = execution.candidate();
        CourseContentEntity content = repo.content(candidate.candidateId()).orElseThrow(() ->
                CourseFailure.notFound("PUBLICATION_NOT_FOUND", "Publication candidate not found."));
        CourseEntity course = repo.course(content.courseId, false).orElseThrow(() ->
                CourseFailure.notFound("COURSE_NOT_FOUND", "Course not found."));
        CoursePublicationEntity publication = repo.publication(content.id).orElseThrow(() ->
                CourseFailure.notFound("PUBLICATION_NOT_FOUND", "Publication candidate not found."));
        UUID expected = publication.expectedPublishedContentId;
        List<IndexSection> sections = new ArrayList<>();
        List<CourseSectionEntity> contentSections = repo.sections(content.id);
        for (CourseChapterEntity chapter : repo.chapters(content.id)) {
            for (CourseSectionEntity section : contentSections) {
                if (section.chapterId.equals(chapter.chapterId)) {
                    sections.add(new IndexSection(chapter.chapterId, chapter.title, section.sectionId,
                            section.title, section.bodyMarkdown));
                }
            }
        }
        String digest = freezeDigest(content);
        ActiveCourseIdentity identity = new ActiveCourseIdentity(course.id, content.id,
                candidate.publicationEpoch());
        return new FrozenCourse(identity, content.name, content.intro, content.revision, digest, expected, sections);
    }

    @Override
    @Transactional(propagation = org.springframework.transaction.annotation.Propagation.MANDATORY)
    public boolean lockAndCheckPublications(Set<ActiveCourseIdentity> expected) {
        List<UUID> ids = expected.stream().map(ActiveCourseIdentity::courseId).distinct().sorted().toList();
        for (UUID id : ids) {
            if (repo.course(id, true).isEmpty()) {
                return false;
            }
        }
        return repo.publishedCourses(ids).stream()
                .map(row -> new ActiveCourseIdentity(row.courseId(), row.contentId(), row.publicationEpoch()))
                .collect(java.util.stream.Collectors.toSet()).equals(expected);
    }

    @Override
    @Transactional(readOnly = true)
    public ActiveProjection activeProjection(List<UUID> courseIds, List<UUID> materialIds) {
        List<UUID> requestedCourses = courseIds == null ? List.of() : courseIds;
        Set<UUID> requestedMaterials = materialIds == null ? Set.of() : new HashSet<>(materialIds);
        if (requestedCourses.isEmpty() && requestedMaterials.isEmpty()) {
            return new ActiveProjection(List.of(), List.of(), List.of(), List.of());
        }
        List<CoursePublicRow> rows = requestedCourses.isEmpty()
                ? repo.publishedCoursesByMaterials(requestedMaterials)
                : repo.publishedCourses(requestedCourses);
        List<Binding> bindings = projectedBindings(rows, requestedMaterials);
        if (!requestedCourses.isEmpty() && !requestedMaterials.isEmpty()) {
            Set<UUID> matched = new HashSet<>();
            bindings.forEach(binding -> matched.add(binding.section().contentId()));
            rows = rows.stream().filter(row -> matched.contains(row.contentId())).toList();
        }
        if (rows.isEmpty()) {
            return new ActiveProjection(List.of(), List.of(), List.of(), List.of());
        }
        var tagsByContent = CourseCatalogRepository.publishedTags(repo, cache, rows);
        List<ActiveCourse> active = rows.stream().map(row -> new ActiveCourse(row.courseId(), row.contentId(),
                row.publicationEpoch(), row.firstPublishedAt(), row.categoryId(),
                tagsByContent.getOrDefault(row.contentId(), List.of()))).toList();
        List<DirectoryEntry> categories = repo.activeCategories().stream()
                .map(value -> new DirectoryEntry(value.id, value.name)).toList();
        List<DirectoryEntry> tags = repo.activeTags().stream()
                .map(value -> new DirectoryEntry(value.id, value.name)).toList();
        return new ActiveProjection(active, bindings, categories, tags);
    }

    private List<Binding> projectedBindings(List<CoursePublicRow> rows, Set<UUID> requestedMaterials) {
        Map<UUID, UUID> contentToCourse = new HashMap<>();
        rows.forEach(row -> contentToCourse.put(row.contentId(), row.courseId()));
        List<Binding> bindings = new ArrayList<>();
        for (CourseBindingEntity binding : repo.bindingsForContents(contentToCourse.keySet())) {
            if (requestedMaterials.isEmpty() || requestedMaterials.contains(binding.materialId)) {
                bindings.add(new Binding(binding.id, new SectionContext(contentToCourse.get(binding.contentId),
                        binding.contentId, binding.targetId), binding.materialId));
            }
        }
        return bindings;
    }

    @Override
    @Transactional(readOnly = true)
    public List<Binding> publishedBindings(int courseLimit) {
        Set<UUID> courses = new HashSet<>();
        List<Binding> result = new ArrayList<>();
        for (Object[] row : repo.publishedBindingRows()) {
            UUID course = (UUID) row[0];
            courses.add(course);
            if (courses.size() > courseLimit) {
                throw new IllegalStateException("Published course scan limit exceeded");
            }
            if (row[2] != null) {
                result.add(new Binding((UUID) row[2], new SectionContext(course, (UUID) row[1], (UUID) row[3]),
                        (UUID) row[4]));
            }
        }
        return List.copyOf(result);
    }

    @Override
    @Transactional(readOnly = true)
    public Set<UUID> publiclyBoundMaterials(Collection<UUID> materialIds) {
        return materialIds.isEmpty() ? Set.of() : Set.copyOf(repo.publiclyBoundMaterials(materialIds));
    }

    @Override
    @Transactional(readOnly = true)
    public boolean isPublished(UUID sectionId) {
        return repo.isPublishedSection(sectionId);
    }

    @Override
    @Transactional(readOnly = true)
    public BrowsePage browse(BrowseFilter filter) {
        int offset = decodeCursor(filter.cursor());
        int limit = filter.limit();
        if (limit < 1) {
            throw new CourseDirectoryRequestException("Invalid limit.");
        }
        if (offset < 0) {
            throw new CourseDirectoryRequestException("Invalid cursor.");
        }
        List<CoursePublicRow> rows = repo.publishedCourses().stream()
                .filter(row -> filter.categoryId() == null || filter.categoryId().equals(row.categoryId())).toList();
        var tagsByContent = CourseCatalogRepository.publishedTags(repo, cache, rows);
        List<BrowseCourse> all = new ArrayList<>();
        for (CoursePublicRow row : rows) {
            List<UUID> tagIds = tagsByContent.getOrDefault(row.contentId(), List.of());
            if (filter.tagIds() != null && !filter.tagIds().isEmpty()
                    && tagIds.stream().noneMatch(filter.tagIds()::contains)) {
                continue;
            }
            ActiveCourse active = new ActiveCourse(row.courseId(), row.contentId(), row.publicationEpoch(),
                    row.firstPublishedAt(), row.categoryId(), tagIds);
            all.add(new BrowseCourse(active, row.name(), row.intro(),
                    CourseCoverUrls.publicUrl(row.courseId(), row.coverObjectKey())));
        }
        if (offset > all.size()) {
            throw new CourseDirectoryRequestException("Invalid cursor.");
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
        boolean changed = false;
        for (ActiveCourseIdentity affected : ordered) {
            CourseEntity course = repo.course(affected.courseId(), true).orElse(null);
            if (course == null || !affected.contentId().equals(course.currentPublishedContentId)) {
                continue;
            }
            changed = true;
            Instant now = Instant.now();
            UUID retiredContentId = course.currentPublishedContentId;
            CourseSnapshotEntity snapshot = new CourseSnapshotEntity();
            snapshot.id = UUID.randomUUID();
            snapshot.courseId = course.id;
            snapshot.event = "CASCADE_OFFLINE";
            snapshot.contentId = retiredContentId;
            snapshot.publishedFlag = false;
            snapshot.reviewRequestId = null;
            snapshot.takenAt = now;
            snapshot.takenBy = materialId;
            repo.persist(snapshot);
            for (CourseBindingEntity binding : repo.bindings(retiredContentId)) {
                CourseSnapshotBindingEntity row = new CourseSnapshotBindingEntity();
                row.id = UUID.randomUUID();
                row.snapshotId = snapshot.id;
                row.targetType = binding.targetType;
                row.targetId = binding.targetId;
                row.materialId = binding.materialId;
                row.materialNameSnapshot = binding.materialId.toString();
                row.materialVersionLabelSnapshot = null;
                repo.persist(row);
            }
            supersedePublications(course.id, null, now)
                    .forEach(value -> indexOutbox.recordPublishedCleanup(value, now));
            repo.publication(retiredContentId).ifPresent(value -> indexOutbox.recordPublishedCleanup(value, now));
            course.currentPublishedContentId = null;
            course.publicationEpoch++;
            course.publicationStatus = "OFFLINE";
            course.updatedAt = now;
            indexOutbox.recordVisibilityChange(course.id, snapshot.id, now);
        }
        repo.flush();
        if (changed) {
            publications.visibilityChanged();
        }
        return current;
    }

    @Override
    @Transactional(readOnly = true)
    public Page list(Filter filter) {
        if (filter.categoryId() != null) {
            boolean activeCategory = repo.category(filter.categoryId(), false)
                    .map(value -> "ACTIVE".equals(value.status)).orElse(false);
            if (!activeCategory) {
                throw new CourseDirectoryRequestException("Unknown category.");
            }
        }
        if (filter.limit() < 1) {
            throw new CourseDirectoryRequestException("Invalid limit.");
        }
        List<CoursePublicRow> rows = repo.publishedCourses().stream()
                .filter(row -> filter.categoryId() == null || filter.categoryId().equals(row.categoryId()))
                .toList();
        Set<UUID> used = new HashSet<>();
        CourseCatalogRepository.publishedTags(repo, cache, rows).values().forEach(used::addAll);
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
                throw new CourseDirectoryRequestException("Invalid cursor.");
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
        Map<UUID, String> covers = new LinkedHashMap<>();
        if (courseIds != null && !courseIds.isEmpty()) {
            for (CoursePublicRow row : repo.publishedCourses(courseIds)) {
                courses.put(row.courseId(), row.name());
                String cover = CourseCoverUrls.publicUrl(row.courseId(), row.coverObjectKey());
                if (cover != null) {
                    covers.put(row.courseId(), cover);
                }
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
        return new CourseTitles(courses, sectionTitles, covers);
    }

    @Override
    @Transactional(readOnly = true)
    public Evidence resolve(Subject actor, Target target, List<RelatedMaterial> requestedMaterials) {
        CourseEntity course = requireFeedbackCourse(target);
        CourseContentEntity content = requireFeedbackContent(course, target);
        Set<UUID> authorized = new HashSet<>();
        String label = resolveTargetLabel(content, target, authorized);
        List<RelatedMaterial> materials = requestedMaterials(requestedMaterials, authorized);
        List<UUID> maintainers = repo.maintainers(course.id).stream()
                .map(value -> value.accountId)
                .filter(accountId -> eligibleMaintainer(accountId))
                .toList();
        return new Evidence(target, label, null, materials, maintainers);
    }

    /** Only use the published revision that the student actually reported. */
    @Transactional(readOnly = true)
    public List<String> feedbackPath(Target target, List<UUID> materialIds) {
        if (target.type() == TargetType.COURSE || target.contentId() == null) {
            return List.of();
        }
        var content = repo.content(target.contentId())
                .filter(row -> row.courseId.equals(target.courseId()) && PUBLISHED.equals(row.kind));
        if (content.isEmpty()) {
            return List.of();
        }
        List<String> path = new ArrayList<>();
        path.add(content.get().name);
        if (target.type() == TargetType.CHAPTER) {
            return path;
        }
        UUID sectionId = target.targetId();
        if (target.type() == TargetType.MATERIAL) {
            var sections = repo.references(target.contentId()).stream()
                    .filter(ref -> materialIds.contains(ref.materialId))
                    .map(ref -> ref.sectionId).distinct().toList();
            // A reused file does not identify the section from which it was opened.
            if (sections.size() != 1) {
                return path;
            }
            sectionId = sections.getFirst();
        }
        repo.section(target.contentId(), sectionId).ifPresent(section -> {
            repo.chapters(target.contentId()).stream()
                    .filter(chapter -> chapter.chapterId.equals(section.chapterId)).findFirst()
                    .ifPresent(chapter -> path.add(chapter.title));
            if (target.type() == TargetType.MATERIAL) {
                path.add(section.title);
            }
        });
        return List.copyOf(path);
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
            Set<UUID> authorized) {
        return switch (target.type()) {
            case COURSE -> courseLabel(content, authorized);
            case CHAPTER -> chapterLabel(content, target.targetId(), authorized);
            case SECTION -> sectionLabel(content, target.targetId(), authorized);
            default -> throw CourseFailure.notFound("FEEDBACK_TARGET_NOT_FOUND", "Feedback target not found.");
        };
    }

    private String courseLabel(CourseContentEntity content, Set<UUID> authorized) {
        for (CourseBindingEntity binding : repo.bindings(content.id, "COURSE", null)) {
            authorized.add(binding.materialId);
        }
        return content.name;
    }

    private String chapterLabel(CourseContentEntity content, UUID chapterId,
            Set<UUID> authorized) {
        CourseChapterEntity chapter = repo.chapters(content.id).stream()
                .filter(value -> value.chapterId.equals(chapterId)).findFirst()
                .orElseThrow(() -> CourseFailure.notFound("FEEDBACK_TARGET_NOT_FOUND",
                        "Feedback target not found."));
        for (CourseSectionEntity section : repo.sections(content.id)) {
            if (!section.chapterId.equals(chapter.chapterId)) {
                continue;
            }
            for (CourseBindingEntity binding : repo.bindings(content.id, "SECTION", section.sectionId)) {
                authorized.add(binding.materialId);
            }
        }
        return chapter.title;
    }

    private String sectionLabel(CourseContentEntity content, UUID sectionId,
            Set<UUID> authorized) {
        CourseSectionEntity section = repo.section(content.id, sectionId).orElseThrow(() ->
                CourseFailure.notFound("FEEDBACK_TARGET_NOT_FOUND", "Feedback target not found."));
        for (CourseBindingEntity binding : repo.bindings(content.id, "SECTION", section.sectionId)) {
            authorized.add(binding.materialId);
        }
        return section.title;
    }

    private List<RelatedMaterial> requestedMaterials(List<RelatedMaterial> requestedMaterials,
            Set<UUID> authorized) {
        if (requestedMaterials == null || requestedMaterials.isEmpty()) {
            return List.of();
        }
        List<UUID> requestedIds = requestedMaterials.stream().filter(java.util.Objects::nonNull)
                .map(RelatedMaterial::materialId).filter(authorized::contains).distinct().toList();
        // Only the material owner can identify the available version of a bound file.
        return materials.activeProjection(requestedIds).stream()
                .map(active -> new RelatedMaterial(active.materialId(), active.materialVersionId())).toList();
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
            throw new CourseDirectoryRequestException("Invalid cursor.");
        }
    }
}
