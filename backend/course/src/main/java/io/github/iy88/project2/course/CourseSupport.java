package io.github.iy88.project2.course;

import io.github.iy88.project2.contracts.course.MaterialPorts;
import io.github.iy88.project2.course.CourseViews.AccountSummary;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.util.ArrayList;
import java.util.Collection;
import java.util.HashMap;
import java.util.HexFormat;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.UUID;

/** Shared course-slice checks, account projections and hashing helpers. */
public abstract class CourseSupport {
    static final String DRAFT = "DRAFT";
    static final String PUBLISHED = "PUBLISHED";
    static final String OPEN = "OPEN";

    final CourseRepository repo;
    final CourseAccountNames accountNames;
    final MaterialPorts materials;

    CourseSupport(CourseRepository repo, CourseAccountNames accountNames, MaterialPorts materials) {
        this.repo = Objects.requireNonNull(repo, "repo");
        this.accountNames = Objects.requireNonNull(accountNames, "accountNames");
        this.materials = Objects.requireNonNull(materials, "materials");
    }

    public record Actor(UUID accountId, String role, boolean admin) {
    }

    boolean eligibleMaintainer(UUID accountId) {
        return accountNames.eligibleMaintainer(accountId);
    }

    boolean administrator(UUID accountId) {
        return accountNames.administrator(accountId);
    }

    Map<UUID, String> displayNames(Collection<UUID> ids) {
        if (ids.isEmpty()) {
            return Map.of();
        }
        return accountNames.displayNames(ids);
    }

    AccountSummary account(UUID accountId) {
        if (accountId == null) {
            return null;
        }
        return new AccountSummary(accountId,
                displayNames(List.of(accountId)).getOrDefault(accountId, accountId.toString()));
    }

    Map<UUID, List<CourseViews.MaintainerContact>> contactsByCourse(List<CourseMaintainerEntity> rows) {
        var contacts = accountNames.maintainerContacts(rows.stream().map(row -> row.accountId).distinct().toList());
        Map<UUID, List<CourseViews.MaintainerContact>> result = new HashMap<>();
        for (var row : rows) {
            result.computeIfAbsent(row.courseId, ignored -> new ArrayList<>()).add(contacts.getOrDefault(
                    row.accountId, new CourseViews.MaintainerContact(row.accountId, row.accountId.toString(), null)));
        }
        return result;
    }

    List<AccountSummary> accounts(List<CourseMaintainerEntity> rows) {
        List<UUID> ids = rows.stream().map(row -> row.accountId).toList();
        Map<UUID, String> names = displayNames(ids);
        List<AccountSummary> result = new ArrayList<>();
        for (CourseMaintainerEntity row : rows) {
            result.add(new AccountSummary(row.accountId, names.getOrDefault(row.accountId, row.accountId.toString())));
        }
        return result;
    }

    Map<UUID, String> materialNames(Collection<UUID> materialIds) {
        if (materialIds.isEmpty()) {
            return Map.of();
        }
        Map<UUID, String> result = new HashMap<>();
        for (MaterialPorts.ActiveMaterial material : materials.activeProjection(List.copyOf(materialIds))) {
            result.put(material.materialId(), material.name());
        }
        return result;
    }

    CourseEntity requireCourse(UUID courseId) {
        return repo.course(courseId, false).orElseThrow(() ->
                CourseFailure.notFound("COURSE_NOT_FOUND", "Course not found."));
    }

    CourseEntity requireEditor(UUID courseId, Actor actor) {
        CourseEntity course = repo.course(courseId, false).orElseThrow(() ->
                CourseFailure.notFound("COURSE_NOT_FOUND", "Course not found."));
        requireEditor(course, actor);
        return course;
    }

    void requireEditor(CourseEntity course, Actor actor) {
        if (!actor.admin() && !repo.isMaintainer(course.id, actor.accountId())) {
            throw CourseFailure.forbidden();
        }
    }

    void requireMaintainerOrAdmin(UUID courseId, Actor actor) {
        requireEditor(courseId, actor);
    }

    List<PracticeViews.Draft> practiceDrafts(UUID contentId) {
        return repo.practices(contentId).stream()
                .map(row -> new PracticeViews.Draft(row.sectionId, PracticeRules.items(row))).toList();
    }

    CourseContentEntity draft(UUID courseId) {
        return repo.draftContent(courseId).orElseThrow(() -> CourseFailure.notFound(
                "COURSE_DRAFT_NOT_FOUND", "Course draft not found."));
    }

    CourseContentEntity published(CourseEntity course) {
        if (course.currentPublishedContentId == null) {
            throw CourseFailure.notFound("COURSE_NOT_PUBLISHED", "Course is not published.");
        }
        return repo.content(course.currentPublishedContentId).orElseThrow(() ->
                CourseFailure.notFound("COURSE_CONTENT_NOT_FOUND", "Course content not found."));
    }

    void bumpRevision(UUID courseId, long expected, CourseEntity course) {
        int updated = repo.bumpDraftRevision(courseId, expected, java.time.Instant.now());
        if (updated == 0) {
            long current = repo.course(courseId, false).map(value -> value.draftRevision).orElse(expected);
            throw CourseFailure.conflict("DRAFT_REVISION_CONFLICT", "The draft changed; reload before saving.",
                    Map.of("draftRevision", current));
        }
    }

    List<CoursePublicationEntity> supersedePublications(UUID courseId, UUID exceptContentId,
            java.time.Instant now) {
        List<CoursePublicationEntity> superseded = new ArrayList<>();
        for (CoursePublicationEntity publication : repo.publications(courseId)) {
            if (publication.contentId.equals(exceptContentId)) {
                continue;
            }
            if ("PENDING".equals(publication.status) || "FAILED".equals(publication.status)) {
                publication.status = "SUPERSEDED";
                publication.updatedAt = now;
                superseded.add(publication);
            }
        }
        return superseded;
    }

    static String requiredText(String value, int max, String code, String field) {
        if (value == null || value.isBlank()) {
            throw CourseFailure.badRequest(code, field + " is required.");
        }
        String trimmed = value.trim();
        if (trimmed.length() > max) {
            throw CourseFailure.badRequest(code, field + " is too long.");
        }
        return trimmed;
    }

    static String normalize(String value) {
        return value == null ? "" : value.trim().replaceAll("\\s+", " ").toLowerCase(java.util.Locale.ROOT);
    }

    static String digest(List<String> parts) {
        try {
            MessageDigest sha = MessageDigest.getInstance("SHA-256");
            for (String part : parts) {
                sha.update(part.getBytes(StandardCharsets.UTF_8));
                sha.update((byte) 0);
            }
            return "sha256:" + HexFormat.of().formatHex(sha.digest());
        } catch (NoSuchAlgorithmException failure) {
            throw new IllegalStateException(failure);
        }
    }

    /** Single deterministic digest for the frozen course input shared by approval and index reads. */
    String freezeDigest(CourseContentEntity content) {
        List<String> parts = new ArrayList<>();
        parts.add(content.courseId.toString());
        parts.add(content.name);
        parts.add(content.intro == null ? "" : content.intro);
        parts.add(content.coverObjectKey == null ? "" : content.coverObjectKey);
        parts.add(content.coverMediaType == null ? "" : content.coverMediaType);
        parts.add(content.categoryId == null ? "" : content.categoryId.toString());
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
        for (CourseContentTagEntity tag : repo.contentTags(content.id)) {
            parts.add("t:" + tag.tagId);
        }
        return digest(parts);
    }

    static long pageOffset(int page, int size) {
        return (long) (page - 1) * size;
    }
}
