package io.github.iy88.project2.course;

import io.github.iy88.project2.contracts.course.MaterialPorts;
import java.time.Instant;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Set;
import java.util.UUID;
import org.springframework.context.ApplicationEventPublisher;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

/** C-01 and C-05 to C-08 plus taxonomy and maintainer authoring writes. */
@Service
public class CourseAuthoringService extends CourseSupport {
    private static final int MAX_NAME = 120;

    private final CourseStructureWriter structureWriter;
    private final CourseBindingWriter bindingWriter;
    private final CourseMaintenanceWorkflow maintenanceWorkflow;
    private final ApplicationEventPublisher events;

    public CourseAuthoringService(CourseRepository repo, CourseAccountNames accountNames, MaterialPorts materials,
            CourseMaintenanceWorkflow maintenanceWorkflow, ApplicationEventPublisher events) {
        super(repo, accountNames, materials);
        this.structureWriter = new CourseStructureWriter(repo);
        this.bindingWriter = new CourseBindingWriter(repo);
        this.maintenanceWorkflow = maintenanceWorkflow;
        this.events = events;
    }

    public record CreateRequest(String name, String intro) { }

    public record MaterialFileInput(String fileName, String mediaType, long sizeBytes, String checksumAlgorithm,
            String checksum) { }

    public record DraftMaterialRequest(String name, String versionNote, MaterialFileInput file) { }

    public record MetadataRequest(String name, String intro, long draftRevision) { }

    public record ChapterInput(UUID chapterId, int seq, String title, List<SectionInput> sections) { }

    public record SectionInput(UUID sectionId, int seq, String title) { }

    public record StructureRequest(long draftRevision, List<ChapterInput> chapters) { }

    public record BindingInput(String targetType, UUID targetId, UUID materialId) { }

    public record BindingsRequest(long draftRevision, List<BindingInput> bindings) { }

    public record ReferenceInput(UUID referenceId, UUID logicalFileId, String displayMode) { }

    public record BodyRequest(long draftRevision, String bodyMarkdown, List<ReferenceInput> references) { }

    public record TargetInput(UUID directoryId, UUID clientRef) { }

    public record CreateDirectoryInput(UUID clientRef, String name) { }

    public record RenameDirectoryInput(UUID directoryId, long expectedDirectoryRevision, String name) { }

    public record TaxonomyRequest(long draftRevision, TargetInput category, List<TargetInput> tags,
            CreateDirectoryInput newCategory, List<CreateDirectoryInput> newTags, RenameDirectoryInput renameCategory,
            List<RenameDirectoryInput> renameTags) { }

    public record AdminDirectoryRequest(long expectedDirectoryRevision, Boolean disabled, Integer sortOrder) { }

    public record MaintainerRequest(List<UUID> add, List<UUID> remove) { }

    @Transactional
    public CourseViews.CreatedCourseDraft create(Actor actor, CreateRequest request) {
        String name = requiredText(request.name(), MAX_NAME, "INVALID_COURSE_NAME", "Course name");
        Instant now = Instant.now();
        UUID courseId = UUID.randomUUID();
        CourseEntity course = new CourseEntity();
        course.id = courseId;
        course.name = name;
        course.createdBy = actor.accountId();
        course.createdAt = now;
        course.draftRevision = 0;
        course.rowVersion = 0;
        course.publicationEpoch = 0;
        course.publicationStatus = "NOT_PUBLISHED";
        course.updatedAt = now;
        repo.persist(course);

        CourseMaintainerEntity maintainer = new CourseMaintainerEntity();
        maintainer.id = UUID.randomUUID();
        maintainer.courseId = courseId;
        maintainer.accountId = actor.accountId();
        maintainer.grantedBy = actor.accountId();
        maintainer.grantedAt = now;
        repo.persist(maintainer);
        maintainerEvent(courseId, actor.accountId(), "ADDED", actor, now);

        CourseContentEntity content = new CourseContentEntity();
        content.id = UUID.randomUUID();
        content.courseId = courseId;
        content.kind = DRAFT;
        content.revision = 0;
        content.name = name;
        content.intro = request.intro() == null ? "" : request.intro();
        content.createdAt = now;
        repo.persist(content);
        repo.flush();
        return new CourseViews.CreatedCourseDraft(courseId, 0);
    }

    @Transactional(readOnly = true)
    public CourseViews.CourseAuthoringPage listMine(Actor actor, String keyword, int page, int size) {
        List<CourseEntity> courses = repo.maintainedCourses(actor.accountId(), keyword);
        int from = Math.toIntExact(Math.min(pageOffset(page, size), courses.size()));
        int to = Math.min(from + size, courses.size());
        List<CourseViews.CourseAuthoringRow> rows = new ArrayList<>();
        for (CourseEntity course : courses.subList(from, to)) {
            UUID open = repo.openRequest(course.id).map(request -> request.id).orElse(null);
            rows.add(new CourseViews.CourseAuthoringRow(course.id, course.name, course.draftRevision,
                    course.currentPublishedContentId, open, course.updatedAt));
        }
        return new CourseViews.CourseAuthoringPage(rows, page, size, courses.size());
    }

    @Transactional(readOnly = true)
    public CourseViews.AdminCoursePage listAll(Actor actor, String keyword, int page, int size) {
        if (!actor.admin()) {
            throw CourseFailure.forbidden();
        }
        String term = keyword == null ? "" : keyword.strip();
        long total = repo.adminCourseCount(term);
        long offset = pageOffset(page, size);
        if (offset >= total || offset > Integer.MAX_VALUE) {
            return new CourseViews.AdminCoursePage(List.of(), page, size, total);
        }
        var courses = repo.adminCourses(term, (int) offset, size);
        var ids = courses.stream().map(course -> course.id).toList();
        var statuses = repo.latestReviewStatuses(ids);
        var maintainers = repo.courseMaintainers(ids);
        var names = displayNames(maintainers.stream().map(row -> row.accountId).distinct().toList());
        Map<UUID, List<CourseViews.AccountSummary>> byCourse = new HashMap<>();
        for (var row : maintainers) {
            byCourse.computeIfAbsent(row.courseId, ignored -> new ArrayList<>()).add(
                    new CourseViews.AccountSummary(row.accountId, names.getOrDefault(row.accountId, row.accountId.toString())));
        }
        var rows = courses.stream().map(course -> new CourseViews.AdminCourseRow(course.id, course.name,
                byCourse.getOrDefault(course.id, List.of()),
                course.currentPublishedContentId != null ? PUBLISHED : course.firstPublishedAt == null ? DRAFT : "OFFLINE",
                statuses.getOrDefault(course.id, "NOT_SUBMITTED"), course.updatedAt)).toList();
        return new CourseViews.AdminCoursePage(rows, page, size, total);
    }

    @Transactional(readOnly = true)
    public CourseViews.CourseDraftView getDraft(Actor actor, UUID courseId) {
        CourseEntity course = requireEditor(courseId, actor);
        CourseContentEntity draft = draft(courseId);
        return draftView(actor, course, draft);
    }

    @Transactional
    public CourseViews.CreatedDraftMaterial createDraftMaterial(Actor actor, UUID courseId,
            DraftMaterialRequest request, UUID requestId) {
        requireEditor(courseId, actor);
        if (request == null || request.file() == null) {
            throw CourseFailure.badRequest("INVALID_REQUEST", "A material file is required.");
        }
        MaterialFileInput file = request.file();
        MaterialPorts.CreatedForDraft created = materials.createForDraft(actor.accountId(), actor.admin(),
                request.name(), request.versionNote(),
                new MaterialPorts.FileInput(file.fileName(), file.mediaType(), file.sizeBytes(),
                        file.checksumAlgorithm(), file.checksum()),
                requestId, Instant.now());
        return new CourseViews.CreatedDraftMaterial(created.materialId(), created.versionId(),
                new CourseViews.MaterialUploadTicket(created.fileId(), created.fileName(), created.uploadId(),
                        created.putUrl(), created.requiredHeaders(), created.expiresAt()));
    }

    @Transactional
    public CourseViews.DraftRevision saveMetadata(Actor actor, UUID courseId, MetadataRequest request) {
        CourseEntity course = requireEditor(courseId, actor);
        String name = requiredText(request.name(), MAX_NAME, "INVALID_COURSE_NAME", "Course name");
        String intro = request.intro() == null ? "" : request.intro();
        bumpRevision(courseId, request.draftRevision(), course);
        CourseContentEntity draft = draft(courseId);
        draft.name = name;
        draft.intro = intro;
        repo.updateCourseName(courseId, name, java.time.Instant.now());
        repo.flush();
        return new CourseViews.DraftRevision(request.draftRevision() + 1);
    }

    @Transactional
    public CourseViews.DraftStructureView saveStructure(Actor actor, UUID courseId, StructureRequest request) {
        CourseEntity course = requireEditor(courseId, actor);
        bumpRevision(courseId, request.draftRevision(), course);
        CourseContentEntity draft = draft(courseId);
        List<ChapterInput> chapters = request.chapters() == null ? List.of() : request.chapters();
        structureWriter.apply(draft, chapters);
        return new CourseViews.DraftStructureView(request.draftRevision() + 1, structureView(draft.id));
    }

    @Transactional
    public CourseViews.DraftBindingsView saveBindings(Actor actor, UUID courseId, BindingsRequest request) {
        CourseEntity course = requireEditor(courseId, actor);
        bumpRevision(courseId, request.draftRevision(), course);
        CourseContentEntity draft = draft(courseId);
        List<BindingInput> inputs = request.bindings() == null ? List.of() : request.bindings();
        bindingWriter.apply(draft, actor.accountId(), inputs);
        List<CourseViews.DraftBindingInput> view = inputs.stream()
                .map(value -> new CourseViews.DraftBindingInput(value.targetType(), value.targetId(), value.materialId()))
                .toList();
        return new CourseViews.DraftBindingsView(request.draftRevision() + 1, view);
    }

    @Transactional
    public CourseViews.DraftSectionBody saveSectionBody(Actor actor, UUID courseId, UUID sectionId, BodyRequest request) {
        CourseEntity course = requireEditor(courseId, actor);
        bumpRevision(courseId, request.draftRevision(), course);
        CourseContentEntity draft = draft(courseId);
        CourseSectionEntity section = repo.section(draft.id, sectionId).orElseThrow(() ->
                CourseFailure.notFound("SECTION_NOT_FOUND", "Section not found in this draft."));
        String body = request.bodyMarkdown() == null ? "" : request.bodyMarkdown();
        if (body.length() > 1_000_000) {
            throw CourseFailure.badRequest("BODY_TOO_LARGE", "Section body is too large.");
        }
        CourseBodyRules.validateMarkdown(body);
        List<ReferenceInput> references = request.references() == null ? List.of() : request.references();
        Set<UUID> referenceIds = new HashSet<>();
        Map<UUID, UUID> referenceMaterials = new HashMap<>();
        List<CourseBindingEntity> sectionBindings = repo.bindings(draft.id, "SECTION", sectionId);
        for (ReferenceInput reference : references) {
            if (reference.referenceId() == null || reference.logicalFileId() == null) {
                throw CourseFailure.badRequest("INVALID_REFERENCE", "Reference identity is required.");
            }
            if (!Set.of("IMAGE", "PDF", "DOWNLOAD").contains(reference.displayMode())) {
                throw CourseFailure.badRequest("INVALID_REFERENCE", "Unsupported display mode.");
            }
            if (!referenceIds.add(reference.referenceId())) {
                throw CourseFailure.badRequest("INVALID_REFERENCE", "Duplicate reference id.");
            }
        }
        CourseBodyRules.validateReferenceMarkers(body, referenceIds);
        for (ReferenceInput reference : references) {
            referenceMaterials.put(reference.referenceId(),
                    requireReferenceBinding(actor, draft, request.draftRevision() + 1, sectionBindings, reference));
        }
        repo.deleteReferences(draft.id, sectionId);
        repo.flush();
        int ordinal = 0;
        for (ReferenceInput reference : references) {
            CourseSectionReferenceEntity row = new CourseSectionReferenceEntity();
            row.id = UUID.randomUUID();
            row.contentId = draft.id;
            row.sectionId = sectionId;
            row.referenceId = reference.referenceId();
            row.logicalFileId = reference.logicalFileId();
            row.materialId = referenceMaterials.get(reference.referenceId());
            row.displayMode = reference.displayMode();
            row.ordinal = ordinal++;
            repo.persist(row);
        }
        section.bodyMarkdown = body;
        repo.flush();
        Map<UUID, String> names = draftMaterialNames(actor,
                referenceMaterials.values().stream().filter(Objects::nonNull).distinct().toList());
        return new CourseViews.DraftSectionBody(request.draftRevision() + 1, body,
                referenceViews(references, referenceMaterials, names));
    }

    @Transactional(readOnly = true)
    public CourseViews.DraftSectionBody getDraftSectionBody(Actor actor, UUID courseId, UUID sectionId) {
        CourseEntity course = requireEditor(courseId, actor);
        CourseContentEntity draft = draft(courseId);
        CourseSectionEntity section = repo.section(draft.id, sectionId).orElseThrow(() ->
                CourseFailure.notFound("SECTION_NOT_FOUND", "Section not found in this draft."));
        List<CourseSectionReferenceEntity> rows = repo.references(draft.id, sectionId);
        Map<UUID, String> names = draftMaterialNames(actor, rows.stream().map(value -> value.materialId)
                .filter(Objects::nonNull).distinct().toList());
        List<CourseViews.SectionReferenceView> references = rows.stream()
                .map(value -> new CourseViews.SectionReferenceView(value.referenceId, value.logicalFileId,
                        value.displayMode, names.getOrDefault(value.materialId, "")))
                .toList();
        return new CourseViews.DraftSectionBody(course.draftRevision, section.bodyMarkdown, references);
    }

    @Transactional
    public CourseViews.TaxonomyView saveTaxonomy(Actor actor, UUID courseId, TaxonomyRequest request) {
        CourseEntity course = requireEditor(courseId, actor);
        bumpRevision(courseId, request.draftRevision(), course);
        CourseContentEntity draft = draft(courseId);
        Map<UUID, CourseCategoryEntity> createdCategories = new LinkedHashMap<>();
        Map<UUID, CourseTagEntity> createdTags = new LinkedHashMap<>();
        if (request.newCategory() != null) {
            CourseCategoryEntity created = createCategory(courseId, request.newCategory());
            createdCategories.put(request.newCategory().clientRef(), created);
        }
        if (request.newTags() != null) {
            for (CreateDirectoryInput input : request.newTags()) {
                createdTags.put(input.clientRef(), createTag(courseId, input));
            }
        }
        if (!createdCategories.isEmpty() || !createdTags.isEmpty()) {
            repo.flush();
        }
        UUID categoryId = resolveCategoryTarget(courseId, request.category(), createdCategories);
        draft.categoryId = categoryId;
        Set<UUID> tagIds = new LinkedHashSet<>();
        if (request.tags() != null) {
            for (TargetInput input : request.tags()) {
                tagIds.add(resolveTagTarget(courseId, input, createdTags));
            }
        }
        repo.deleteContentTags(draft.id);
        repo.flush();
        for (UUID tagId : tagIds) {
            CourseContentTagEntity row = new CourseContentTagEntity();
            row.id = UUID.randomUUID();
            row.contentId = draft.id;
            row.tagId = tagId;
            repo.persist(row);
        }
        repo.deleteCategoryRenames(draft.id);
        repo.deleteTagRenames(draft.id);
        repo.flush();
        if (request.renameCategory() != null) {
            saveCategoryRename(draft.id, request.renameCategory());
        }
        if (request.renameTags() != null) {
            for (RenameDirectoryInput input : request.renameTags()) {
                saveTagRename(draft.id, input);
            }
        }
        repo.flush();
        return taxonomyView(draft, request.draftRevision() + 1);
    }

    @Transactional(readOnly = true)
    public CourseViews.TaxonomyView getTaxonomy(Actor actor, UUID courseId) {
        CourseEntity course = requireEditor(courseId, actor);
        CourseContentEntity draft = draft(courseId);
        return taxonomyView(draft, course.draftRevision);
    }

    @Transactional(readOnly = true)
    public CourseViews.TaxonomyPage listTaxonomy(String kind, String keyword, int page, int size) {
        if ("category".equals(kind)) {
            List<CourseCategoryEntity> rows = repo.categories(keyword, true);
            int from = Math.toIntExact(Math.min(pageOffset(page, size), rows.size()));
            int to = Math.min(from + size, rows.size());
            List<CourseViews.TaxonomyEntry> items = rows.subList(from, to).stream()
                    .map(value -> new CourseViews.TaxonomyEntry(value.id, value.name, value.status,
                            value.directoryRevision, value.sortOrder))
                    .toList();
            return new CourseViews.TaxonomyPage(items, page, size, rows.size());
        }
        List<CourseTagEntity> rows = repo.tags(keyword, true);
        int from = Math.toIntExact(Math.min(pageOffset(page, size), rows.size()));
        int to = Math.min(from + size, rows.size());
        List<CourseViews.TaxonomyEntry> items = rows.subList(from, to).stream()
                .map(value -> new CourseViews.TaxonomyEntry(value.id, value.name, value.status,
                        value.directoryRevision, value.sortOrder))
                .toList();
        return new CourseViews.TaxonomyPage(items, page, size, rows.size());
    }

    @Transactional
    public CourseViews.TaxonomyEntry manageDirectory(Actor actor, String kind, UUID directoryId,
            AdminDirectoryRequest request) {
        if (!actor.admin()) {
            throw CourseFailure.forbidden();
        }
        if (request.sortOrder() != null && request.sortOrder() < 0) {
            throw CourseFailure.badRequest("INVALID_REQUEST", "Sort order must be non-negative.");
        }
        if ("category".equals(kind)) {
            CourseCategoryEntity entry = repo.category(directoryId, true).orElseThrow(() ->
                    CourseFailure.notFound("DIRECTORY_NOT_FOUND", "Category not found."));
            requireDirectoryRevision(entry.directoryRevision, request.expectedDirectoryRevision());
            applyDirectoryChange(entry.status, entry.id, request, true, entry.name);
            if (request.disabled() != null) {
                entry.status = request.disabled() ? "DISABLED" : "ACTIVE";
            }
            if (request.sortOrder() != null) {
                entry.sortOrder = request.sortOrder();
            }
            entry.directoryRevision++;
            entry.updatedAt = Instant.now();
            repo.flush();
            return new CourseViews.TaxonomyEntry(entry.id, entry.name, entry.status, entry.directoryRevision,
                    entry.sortOrder);
        }
        CourseTagEntity entry = repo.tag(directoryId, true).orElseThrow(() ->
                CourseFailure.notFound("DIRECTORY_NOT_FOUND", "Tag not found."));
        requireDirectoryRevision(entry.directoryRevision, request.expectedDirectoryRevision());
        applyDirectoryChange(entry.status, entry.id, request, false, entry.name);
        if (request.disabled() != null) {
            entry.status = request.disabled() ? "DISABLED" : "ACTIVE";
        }
        if (request.sortOrder() != null) {
            entry.sortOrder = request.sortOrder();
        }
        entry.directoryRevision++;
        entry.updatedAt = Instant.now();
        repo.flush();
        return new CourseViews.TaxonomyEntry(entry.id, entry.name, entry.status, entry.directoryRevision,
                entry.sortOrder);
    }

    @Transactional
    public CourseViews.MaintainersView changeMaintainers(Actor actor, UUID courseId, MaintainerRequest request) {
        requireEditor(courseId, actor);
        repo.course(courseId, true);
        List<UUID> add = request.add() == null ? List.of() : request.add();
        List<UUID> remove = request.remove() == null ? List.of() : request.remove();
        validateMaintainerChange(actor, add, remove);
        Map<UUID, CourseMaintainerEntity> current = new HashMap<>();
        for (CourseMaintainerEntity maintainer : repo.maintainers(courseId)) {
            current.put(maintainer.accountId, maintainer);
        }
        Instant now = Instant.now();
        Set<UUID> removed = removeMaintainers(courseId, remove, current, actor, now);
        repo.flush();
        Set<UUID> added = addMaintainers(courseId, add, current, actor, now);
        repo.flush();
        maintenanceWorkflow.reevaluateAfterMaintainerChange(courseId, actor, added, removed, now);
        repo.flush();
        if (!added.isEmpty() || !removed.isEmpty()) {
            events.publishEvent(new CourseMaintainersChanged(courseId, actor.accountId(), added, removed, now));
        }
        return new CourseViews.MaintainersView(accounts(repo.maintainers(courseId)));
    }

    private void validateMaintainerChange(Actor actor, List<UUID> add, List<UUID> remove) {
        Set<UUID> overlap = new HashSet<>(add);
        overlap.retainAll(remove);
        if (!overlap.isEmpty()) {
            throw CourseFailure.badRequest("INVALID_MAINTAINER_CHANGE", "An account cannot be added and removed.");
        }
        if (!actor.admin() && remove.stream().anyMatch(id -> !id.equals(actor.accountId()))) {
            throw CourseFailure.forbidden();
        }
    }

    private Set<UUID> removeMaintainers(UUID courseId, List<UUID> remove,
            Map<UUID, CourseMaintainerEntity> current, Actor actor, Instant now) {
        Set<UUID> removed = new LinkedHashSet<>();
        for (UUID accountId : remove) {
            CourseMaintainerEntity maintainer = current.get(accountId);
            if (maintainer == null) {
                continue;
            }
            repo.remove(maintainer);
            maintainerEvent(courseId, accountId, removalChangeType(actor, accountId), actor, now);
            removed.add(accountId);
        }
        return removed;
    }

    private static String removalChangeType(Actor actor, UUID accountId) {
        if (actor.admin() && !accountId.equals(actor.accountId())) {
            return "ADMIN_REVOKED";
        }
        return accountId.equals(actor.accountId()) ? "SELF_EXIT" : "REMOVED";
    }

    private Set<UUID> addMaintainers(UUID courseId, List<UUID> add, Map<UUID, CourseMaintainerEntity> current,
            Actor actor, Instant now) {
        Set<UUID> added = new LinkedHashSet<>();
        for (UUID accountId : add) {
            if (current.containsKey(accountId)) {
                continue;
            }
            if (!eligibleMaintainer(accountId)) {
                throw CourseFailure.badRequest("MAINTAINER_NOT_ELIGIBLE", "The account cannot maintain courses.");
            }
            CourseMaintainerEntity maintainer = new CourseMaintainerEntity();
            maintainer.id = UUID.randomUUID();
            maintainer.courseId = courseId;
            maintainer.accountId = accountId;
            maintainer.grantedBy = actor.accountId();
            maintainer.grantedAt = now;
            repo.persist(maintainer);
            maintainerEvent(courseId, accountId, actor.admin() ? "ADMIN_ASSIGNED" : "ADDED", actor, now);
            added.add(accountId);
        }
        return added;
    }

    private UUID requireReferenceBinding(Actor actor, CourseContentEntity draft, long draftRevision,
            List<CourseBindingEntity> sectionBindings, ReferenceInput reference) {
        if (sectionBindings.isEmpty()) {
            throw CourseFailure.badRequest("REFERENCE_WITHOUT_BINDING",
                    "A section reference requires a section material binding.");
        }
        MaterialPorts.LogicalFile file = materials.resolveForDraft(new io.github.iy88.project2.contracts.course
                .CoursePorts.Subject(actor.accountId()),
                new MaterialPorts.DraftContext(draft.courseId, draft.id, draftRevision),
                reference.logicalFileId());
        boolean matches = sectionBindings.stream().anyMatch(binding -> binding.materialId.equals(file.materialId()));
        if (!matches) {
            throw CourseFailure.badRequest("REFERENCE_BINDING_MISMATCH",
                    "The logical file is not bound to this section.");
        }
        return file.materialId();
    }

    private CourseViews.CourseDraftView draftView(Actor actor, CourseEntity course, CourseContentEntity draft) {
        List<CourseSectionEntity> sections = repo.sections(draft.id);
        Map<UUID, List<CourseSectionEntity>> byChapter = new HashMap<>();
        for (CourseSectionEntity section : sections) {
            byChapter.computeIfAbsent(section.chapterId, key -> new ArrayList<>()).add(section);
        }
        Map<String, Integer> bindingCounts = new HashMap<>();
        Map<UUID, String> names = materialNames(repo.bindings(draft.id).stream().map(value -> value.materialId)
                .distinct().toList());
        for (CourseBindingEntity binding : repo.bindings(draft.id)) {
            bindingCounts.merge(binding.targetType + "|" + binding.targetId, 1, Integer::sum);
        }
        List<CourseViews.DraftChapterView> chapters = repo.chapters(draft.id).stream()
                .map(chapter -> new CourseViews.DraftChapterView(chapter.chapterId, chapter.seq, chapter.title,
                        byChapter.getOrDefault(chapter.chapterId, List.of()).stream()
                                .map(section -> new CourseViews.DraftSectionView(section.sectionId, section.seq,
                                        section.title, bindingCounts.getOrDefault("SECTION|" + section.sectionId, 0)))
                                .toList()))
                .toList();
        List<CourseViews.DraftBindingView> bindings = repo.bindings(draft.id).stream()
                .map(binding -> new CourseViews.DraftBindingView(binding.id, binding.targetType, binding.targetId,
                        binding.materialId,
                        names.getOrDefault(binding.materialId, binding.materialId.toString()),
                        names.containsKey(binding.materialId)))
                .toList();
        CourseViews.PublishedInfo published = null;
        if (course.currentPublishedContentId != null) {
            CourseContentEntity content = repo.content(course.currentPublishedContentId).orElse(null);
            published = new CourseViews.PublishedInfo(course.currentPublishedContentId,
                    content == null ? null : content.createdAt);
        }
        CourseReviewRequestEntity open = repo.openRequest(course.id).orElse(null);
        CourseViews.OpenReviewInfo openInfo = open == null || "OFFLINE".equals(open.type) ? null
                : new CourseViews.OpenReviewInfo(open.id, open.type, open.targetRevision, open.submittedAt);
        Set<UUID> submitted = new HashSet<>();
        if (openInfo != null) {
            for (var row : repo.reviewMaterials(open.id)) {
                submitted.add(row.materialVersionId);
            }
        }
        List<CourseViews.DraftMaterialView> materials = draftMaterials(actor, draft, submitted);
        CourseViews.PendingOfflineInfo offline = open != null && "OFFLINE".equals(open.type)
                ? new CourseViews.PendingOfflineInfo(open.id, open.submittedAt) : null;
        CourseViews.PublicationInfo publication = repo.latestPublication(course.id)
                .filter(value -> !"VERIFIED".equals(value.status))
                .map(value -> new CourseViews.PublicationInfo(value.contentId, value.status, value.failureCode,
                        value.attempt))
                .orElse(null);
        return new CourseViews.CourseDraftView(course.id, draft.id, draft.name, draft.intro,
                CourseCoverUrls.authorizedUrl(course.id, draft.id, draft.coverObjectKey), course.draftRevision,
                accounts(repo.maintainers(course.id)), chapters, bindings, materials, published,
                course.firstPublishedAt != null, openInfo, offline, publication);
    }

    private List<CourseViews.DraftMaterialView> draftMaterials(Actor actor, CourseContentEntity draft,
            Set<UUID> submitted) {
        List<UUID> materialIds = repo.bindings(draft.id).stream().map(binding -> binding.materialId).distinct()
                .toList();
        if (materialIds.isEmpty()) {
            return List.of();
        }
        List<MaterialPorts.DraftMaterial> inspected = materials.inspectDraftMaterials(actor.accountId(),
                actor.admin(), materialIds);
        Map<UUID, MaterialPorts.DraftMaterial> byId = new HashMap<>();
        for (MaterialPorts.DraftMaterial material : inspected == null ? List.<MaterialPorts.DraftMaterial>of() : inspected) {
            byId.put(material.materialId(), material);
        }
        List<CourseViews.DraftMaterialView> result = new ArrayList<>();
        for (UUID materialId : materialIds) {
            MaterialPorts.DraftMaterial material = byId.get(materialId);
            if (material == null) {
                continue;
            }
            boolean shared = repo.activeBindingCourseCount(materialId) > 1;
            boolean waiting = shared && isWaitingVersionStatus(material.targetVersionStatus());
            result.add(new CourseViews.DraftMaterialView(material.materialId(), material.materialName(),
                    material.logicalFileId(), material.fileName(), material.mediaType(), material.availableVersionId(),
                    material.availableVersionNo(), material.targetVersionId(), material.targetVersionNo(),
                    material.targetVersionStatus(), material.targetFileId(), material.targetFileUploadState(),
                    material.targetFileExtractionState(), material.bindable(), material.maintainedByActor(), shared,
                    waiting, material.targetVersionId() != null && submitted.contains(material.targetVersionId())));
        }
        return result;
    }

    private static boolean isWaitingVersionStatus(String status) {
        return "EDITING".equals(status) || "PENDING_REVIEW".equals(status)
                || "APPROVED_PENDING_PUBLICATION".equals(status) || "PUBLICATION_FAILED".equals(status);
    }

    private List<CourseViews.DraftChapterNode> structureView(UUID contentId) {
        List<CourseSectionEntity> sections = repo.sections(contentId);
        Map<UUID, List<CourseSectionEntity>> byChapter = new HashMap<>();
        for (CourseSectionEntity section : sections) {
            byChapter.computeIfAbsent(section.chapterId, key -> new ArrayList<>()).add(section);
        }
        return repo.chapters(contentId).stream()
                .map(chapter -> new CourseViews.DraftChapterNode(chapter.chapterId, chapter.seq, chapter.title,
                        byChapter.getOrDefault(chapter.chapterId, List.of()).stream()
                                .map(section -> new CourseViews.DraftSectionNode(section.sectionId, section.seq,
                                        section.title))
                                .toList()))
                .toList();
    }

    private CourseViews.TaxonomyView taxonomyView(CourseContentEntity draft, long revision) {
        CourseViews.TaxonomyEntry category = null;
        if (draft.categoryId != null) {
            category = categoryEntry(draft.categoryId);
        }
        List<CourseViews.TaxonomyEntry> tags = new ArrayList<>();
        for (CourseContentTagEntity tag : repo.contentTags(draft.id)) {
            CourseViews.TaxonomyEntry entry = tagEntry(tag.tagId);
            if (entry != null) {
                tags.add(entry);
            }
        }
        CourseViews.RenameInput renameCategory = null;
        List<CourseViews.RenameInput> renameTags = new ArrayList<>();
        for (CourseCategoryRenameProposalEntity rename : repo.categoryRenames(draft.id)) {
            renameCategory = new CourseViews.RenameInput(rename.directoryId, rename.expectedDirectoryRevision,
                    rename.proposedName);
        }
        for (CourseTagRenameProposalEntity rename : repo.tagRenames(draft.id)) {
            renameTags.add(new CourseViews.RenameInput(rename.directoryId, rename.expectedDirectoryRevision,
                    rename.proposedName));
        }
        return new CourseViews.TaxonomyView(revision, category, tags, renameCategory, renameTags);
    }

    private CourseViews.TaxonomyEntry categoryEntry(UUID id) {
        return repo.category(id, false)
                .map(value -> new CourseViews.TaxonomyEntry(value.id, value.name, value.status,
                        value.directoryRevision, value.sortOrder))
                .orElse(null);
    }

    private CourseViews.TaxonomyEntry tagEntry(UUID id) {
        return repo.tag(id, false)
                .map(value -> new CourseViews.TaxonomyEntry(value.id, value.name, value.status,
                        value.directoryRevision, value.sortOrder))
                .orElse(null);
    }

    private CourseCategoryEntity createCategory(UUID courseId, CreateDirectoryInput input) {
        String name = requiredText(input.name(), MAX_NAME, "INVALID_DIRECTORY_NAME", "Category name");
        String normalized = normalize(name);
        if (repo.directoryNameExists("category", normalized, null)) {
            throw CourseFailure.conflict("DIRECTORY_NAME_EXISTS", "The category name already exists.");
        }
        CourseCategoryEntity entity = new CourseCategoryEntity();
        entity.id = UUID.randomUUID();
        entity.name = name;
        entity.normalizedName = normalized;
        entity.status = "PROPOSED";
        entity.directoryRevision = 0;
        entity.proposedForCourseId = courseId;
        entity.sortOrder = 0;
        entity.updatedAt = Instant.now();
        repo.persist(entity);
        return entity;
    }

    private CourseTagEntity createTag(UUID courseId, CreateDirectoryInput input) {
        String name = requiredText(input.name(), MAX_NAME, "INVALID_DIRECTORY_NAME", "Tag name");
        String normalized = normalize(name);
        if (repo.directoryNameExists("tag", normalized, null)) {
            throw CourseFailure.conflict("DIRECTORY_NAME_EXISTS", "The tag name already exists.");
        }
        CourseTagEntity entity = new CourseTagEntity();
        entity.id = UUID.randomUUID();
        entity.name = name;
        entity.normalizedName = normalized;
        entity.status = "PROPOSED";
        entity.directoryRevision = 0;
        entity.proposedForCourseId = courseId;
        entity.sortOrder = 0;
        entity.updatedAt = Instant.now();
        repo.persist(entity);
        return entity;
    }

    private UUID resolveCategoryTarget(UUID courseId, TargetInput target, Map<UUID, CourseCategoryEntity> created) {
        if (target == null) {
            return null;
        }
        if (target.directoryId() != null) {
            CourseCategoryEntity entry = repo.category(target.directoryId(), false).orElseThrow(() ->
                    CourseFailure.badRequest("DIRECTORY_NOT_FOUND", "Category not found."));
            if ("DISABLED".equals(entry.status)
                    || "PROPOSED".equals(entry.status) && !courseId.equals(entry.proposedForCourseId)) {
                throw CourseFailure.badRequest("DIRECTORY_UNAVAILABLE", "Category is not available.");
            }
            return entry.id;
        }
        CourseCategoryEntity createdEntry = created.get(target.clientRef());
        if (createdEntry == null) {
            throw CourseFailure.badRequest("DIRECTORY_NOT_FOUND", "New category reference is missing.");
        }
        return createdEntry.id;
    }

    private UUID resolveTagTarget(UUID courseId, TargetInput target, Map<UUID, CourseTagEntity> created) {
        if (target == null) {
            throw CourseFailure.badRequest("DIRECTORY_NOT_FOUND", "Tag is required.");
        }
        if (target.directoryId() != null) {
            CourseTagEntity entry = repo.tag(target.directoryId(), false).orElseThrow(() ->
                    CourseFailure.badRequest("DIRECTORY_NOT_FOUND", "Tag not found."));
            if ("DISABLED".equals(entry.status)
                    || "PROPOSED".equals(entry.status) && !courseId.equals(entry.proposedForCourseId)) {
                throw CourseFailure.badRequest("DIRECTORY_UNAVAILABLE", "Tag is not available.");
            }
            return entry.id;
        }
        CourseTagEntity createdEntry = created.get(target.clientRef());
        if (createdEntry == null) {
            throw CourseFailure.badRequest("DIRECTORY_NOT_FOUND", "New tag reference is missing.");
        }
        return createdEntry.id;
    }

    private void saveCategoryRename(UUID contentId, RenameDirectoryInput input) {
        CourseCategoryEntity directory = repo.category(input.directoryId(), false).orElseThrow(() ->
                CourseFailure.badRequest("DIRECTORY_NOT_FOUND", "Category not found."));
        String name = requiredText(input.name(), MAX_NAME, "INVALID_DIRECTORY_NAME", "Category name");
        CourseCategoryRenameProposalEntity row = new CourseCategoryRenameProposalEntity();
        row.id = UUID.randomUUID();
        row.contentId = contentId;
        row.directoryId = directory.id;
        row.expectedDirectoryRevision = input.expectedDirectoryRevision();
        row.originalName = directory.name;
        row.proposedName = name;
        row.proposedNormalizedName = normalize(name);
        repo.persist(row);
    }

    private void saveTagRename(UUID contentId, RenameDirectoryInput input) {
        CourseTagEntity directory = repo.tag(input.directoryId(), false).orElseThrow(() ->
                CourseFailure.badRequest("DIRECTORY_NOT_FOUND", "Tag not found."));
        String name = requiredText(input.name(), MAX_NAME, "INVALID_DIRECTORY_NAME", "Tag name");
        CourseTagRenameProposalEntity row = new CourseTagRenameProposalEntity();
        row.id = UUID.randomUUID();
        row.contentId = contentId;
        row.directoryId = directory.id;
        row.expectedDirectoryRevision = input.expectedDirectoryRevision();
        row.originalName = directory.name;
        row.proposedName = name;
        row.proposedNormalizedName = normalize(name);
        repo.persist(row);
    }

    private void requireDirectoryRevision(long current, long expected) {
        if (current != expected) {
            throw CourseFailure.conflict("DIRECTORY_REVISION_CONFLICT", "The directory changed; reload.",
                    Map.of("directoryRevision", current));
        }
    }

    private void applyDirectoryChange(String status, UUID directoryId, AdminDirectoryRequest request,
            boolean category, String name) {
        if (request.disabled() != null && request.disabled()) {
            boolean used = category
                    ? repo.publishedCourses().stream().anyMatch(row -> directoryId.equals(row.categoryId()))
                    : repo.publishedCourses().stream().anyMatch(row -> repo.contentTags(row.contentId()).stream()
                            .anyMatch(tag -> tag.tagId.equals(directoryId)));
            if (used) {
                throw CourseFailure.conflict("DIRECTORY_IN_USE", "The directory entry is still used by a public course.");
            }
        }
        if (Boolean.FALSE.equals(request.disabled()) && !"ACTIVE".equals(status)) {
            if (repo.directoryNameExists(category ? "category" : "tag", normalize(name), directoryId)) {
                throw CourseFailure.conflict("DIRECTORY_NAME_EXISTS", "The directory name already exists.");
            }
        }
    }

    private void maintainerEvent(UUID courseId, UUID accountId, String changeType, Actor actor, Instant now) {
        CourseMaintainerEventEntity event = new CourseMaintainerEventEntity();
        event.id = UUID.randomUUID();
        event.courseId = courseId;
        event.accountId = accountId;
        event.changeType = changeType;
        event.actorId = actor.accountId();
        event.actorRole = actor.role();
        event.occurredAt = now;
        repo.persist(event);
    }

    private Map<UUID, String> draftMaterialNames(Actor actor, List<UUID> materialIds) {
        if (materialIds.isEmpty()) {
            return Map.of();
        }
        List<MaterialPorts.DraftMaterial> inspected = materials.inspectDraftMaterials(actor.accountId(),
                actor.admin(), materialIds);
        if (inspected == null) {
            return Map.of();
        }
        Map<UUID, String> names = new HashMap<>();
        for (MaterialPorts.DraftMaterial material : inspected) {
            names.put(material.materialId(), material.materialName());
        }
        return names;
    }

    private static List<CourseViews.SectionReferenceView> referenceViews(List<ReferenceInput> references,
            Map<UUID, UUID> referenceMaterials, Map<UUID, String> names) {
        return references.stream().map(value -> new CourseViews.SectionReferenceView(value.referenceId(),
                value.logicalFileId(), value.displayMode(),
                names.getOrDefault(referenceMaterials.get(value.referenceId()), ""))).toList();
    }
}
