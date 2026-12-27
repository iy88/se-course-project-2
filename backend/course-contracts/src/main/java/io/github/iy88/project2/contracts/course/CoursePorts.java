package io.github.iy88.project2.contracts.course;

import java.time.Instant;
import java.util.Collection;
import java.util.List;
import java.util.Set;
import java.util.UUID;
import java.util.stream.Collectors;

public interface CoursePorts {
    record Subject(UUID accountId) { }

    record DraftAccessContext(UUID courseId, UUID contentId, long draftRevision) { }

    record SectionContext(UUID courseId, UUID contentId, UUID sectionId) { }

    record Binding(UUID bindingId, SectionContext section, UUID materialId) { }

    record ActiveCourse(UUID courseId, UUID contentId, long publicationEpoch, Instant firstPublishedAt,
            UUID categoryId, List<UUID> tagIds) { }

    record DirectoryEntry(UUID id, String name) { }

    record ActiveProjection(List<ActiveCourse> courses, List<Binding> bindings,
            List<DirectoryEntry> categories, List<DirectoryEntry> tags) {
        public List<Binding> sectionBindings() {
            return bindings.stream().filter(binding -> binding.section().sectionId() != null).toList();
        }
    }

    record BrowseFilter(UUID categoryId, List<UUID> tagIds, String cursor, int limit) { }

    record BrowseCourse(ActiveCourse active, String name, String intro, String cover) { }

    record BrowsePage(List<BrowseCourse> items, String nextCursor) { }

    record IndexSection(UUID chapterId, String chapterTitle, UUID sectionId, String sectionTitle, String bodyMarkdown) { }

    record FrozenCourse(ActiveCourseIdentity identity, String name, String intro, long taxonomyRevision,
            String inputDigest, UUID expectedPublishedContentId, List<IndexSection> sections) { }

    record ActiveCourseIdentity(UUID courseId, UUID contentId, long publicationEpoch) { }

    enum DisplayMode { IMAGE, PDF, DOWNLOAD }

    record SectionReference(Binding binding, UUID logicalFileId, DisplayMode displayMode) { }

    interface HistoryAccess {
        /** Validate immutable publications under course locks after locking any material dependencies. */
        boolean lockAndCheckPublications(Set<ActiveCourseIdentity> expected);
    }

    record TakedownImpact(List<ActiveCourseIdentity> courses, String fingerprint) { }

    FrozenCourse frozenForIndex(PublicationPort.ExecutionKey execution);

    ActiveProjection activeProjection(List<UUID> courseIds, List<UUID> materialIds);

    /** All bindings for currently published content, without taxonomy or presentation metadata. */
    default List<Binding> publishedBindings(int courseLimit) {
        var page = browse(new BrowseFilter(null, List.of(), null, courseLimit));
        if (page.nextCursor() != null || page.items().size() > courseLimit) {
            throw new IllegalStateException("Published course scan limit exceeded");
        }
        var contents = page.items().stream().map(BrowseCourse::active)
                .collect(Collectors.toMap(ActiveCourse::courseId, ActiveCourse::contentId));
        if (contents.isEmpty()) {
            return List.of();
        }
        return activeProjection(List.copyOf(contents.keySet()), List.of()).bindings().stream()
                .filter(binding -> binding.section().contentId().equals(contents.get(binding.section().courseId())))
                .toList();
    }

    /** Material IDs bound to sections of current published course content. */
    default Set<UUID> publiclyBoundMaterials(Collection<UUID> materialIds) {
        if (materialIds.isEmpty()) {
            return Set.of();
        }
        return activeProjection(List.of(), List.copyOf(materialIds)).bindings().stream()
                .map(Binding::materialId).filter(materialIds::contains).collect(Collectors.toUnmodifiableSet());
    }

    /** @throws CourseDirectoryRequestException if the filter or cursor cannot be used */
    BrowsePage browse(BrowseFilter filter);

    SectionReference resolveReference(Subject viewer, SectionContext section, UUID referenceId);

    // Verify current editor and draft version before a material picker query can read choices.
    void requireDraftAccess(Subject viewer, DraftAccessContext draft);

    // Draft preview only; never grants access through the published reference route.
    SectionReference resolveDraftReference(Subject viewer, DraftAccessContext draft, UUID sectionId, UUID referenceId);

    TakedownImpact takedownImpact(UUID materialId, UUID materialVersionId);

    // Called within the material takedown transaction, with material locks already held.
    TakedownImpact recheckAndApplyTakedown(UUID materialId, UUID materialVersionId, String expectedFingerprint);
}
