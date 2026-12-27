package io.github.iy88.project2.statistics;

import io.github.iy88.project2.contracts.course.LearningPorts;

import java.time.Instant;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.UUID;

import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

/** Recent visible courses for continue learning, resolved from a bounded candidate batch. */
@Service
public class RecentCourses {
    static final int MAX_ITEMS = 4;
    private static final int CANDIDATE_BATCH = 16;
    private static final int MAX_SCANNED = 128;

    private final LearningRepository repository;
    private final LearningPorts.CourseRecordTitles courseTitles;
    private final LearningPorts.MaterialRecordTitles materialTitles;

    public RecentCourses(LearningRepository repository, LearningPorts.CourseRecordTitles courseTitles,
            LearningPorts.MaterialRecordTitles materialTitles) {
        this.repository = repository;
        this.courseTitles = courseTitles;
        this.materialTitles = materialTitles;
    }

    @Transactional(readOnly = true)
    public LearningViews.RecentCourses read(UUID accountId) {
        return read(accountId, Instant.now());
    }

    @Transactional(readOnly = true)
    LearningViews.RecentCourses read(UUID accountId, Instant asOf) {
        try {
            return new LearningViews.RecentCourses(readItems(accountId, asOf));
        } catch (LearningFailure failure) {
            throw failure;
        } catch (RuntimeException unavailable) {
            throw new LearningFailure(503, "STATISTICS_UNAVAILABLE",
                    "Recent learning is temporarily unavailable.");
        }
    }

    private List<LearningViews.RecentCourse> readItems(UUID accountId, Instant asOf) {
        List<LearningViews.RecentCourse> selected = new ArrayList<>();
        Instant afterAt = null;
        UUID afterCourseId = null;
        int scanned = 0;
        while (selected.size() < MAX_ITEMS && scanned < MAX_SCANNED) {
            int batchLimit = Math.min(CANDIDATE_BATCH, MAX_SCANNED - scanned);
            List<LearningRepository.RecentCourseCandidate> batch = repository.recentCourseCandidates(
                    accountId, asOf, afterAt, afterCourseId, batchLimit);
            if (batch.isEmpty()) {
                break;
            }
            LearningPorts.CourseTitles titles = courseTitles.readCurrentTitles(accountId,
                    batch.stream().map(LearningRepository.RecentCourseCandidate::courseId).toList(), List.of());
            int index = 0;
            while (selected.size() < MAX_ITEMS && index < batch.size()) {
                List<LearningRepository.RecentCourseCandidate> chosen = new ArrayList<>();
                while (index < batch.size() && chosen.size() < MAX_ITEMS - selected.size()) {
                    LearningRepository.RecentCourseCandidate candidate = batch.get(index++);
                    scanned++;
                    afterAt = candidate.lastAt();
                    afterCourseId = candidate.courseId();
                    if (titles.courses().containsKey(candidate.courseId())) {
                        chosen.add(candidate);
                    }
                }
                if (!chosen.isEmpty()) {
                    selected.addAll(resolveChosen(accountId, asOf, chosen, titles));
                }
            }
        }
        return selected.stream()
                .sorted(Comparator.comparing(LearningViews.RecentCourse::visitedAt).reversed()
                        .thenComparing(course -> course.courseId().toString()))
                .limit(MAX_ITEMS).toList();
    }

    private List<LearningViews.RecentCourse> resolveChosen(UUID accountId, Instant asOf,
            List<LearningRepository.RecentCourseCandidate> chosen, LearningPorts.CourseTitles batchTitles) {
        List<UUID> courseIds = chosen.stream().map(LearningRepository.RecentCourseCandidate::courseId).toList();
        Instant to = asOf.plusSeconds(1);
        Map<UUID, List<LearningFact>> learning = collectLearning(accountId, courseIds, asOf, to);
        Map<UUID, List<MaterialFact>> materials = collectMaterials(accountId, courseIds, asOf, to);
        Set<UUID> materialIds = new LinkedHashSet<>();
        materials.values().forEach(rows -> rows.forEach(row -> materialIds.add(row.materialId())));
        Map<UUID, String> materialTitlesById = materialIds.isEmpty() ? Map.of()
                : materialTitles.readCurrentTitles(accountId, List.copyOf(materialIds));
        Set<LearningPorts.SectionKey> sectionKeys = new LinkedHashSet<>();
        for (List<LearningFact> rows : learning.values()) {
            for (LearningFact row : rows) {
                if (row.sectionId() != null) {
                    sectionKeys.add(new LearningPorts.SectionKey(row.courseId(), row.sectionId()));
                }
            }
        }
        for (List<MaterialFact> rows : materials.values()) {
            for (MaterialFact row : rows) {
                if (materialTitlesById.containsKey(row.materialId()) && row.sectionId() != null) {
                    sectionKeys.add(new LearningPorts.SectionKey(row.courseId(), row.sectionId()));
                }
            }
        }
        LearningPorts.CourseTitles titles = sectionKeys.isEmpty() ? batchTitles
                : courseTitles.readCurrentTitles(accountId, courseIds, List.copyOf(sectionKeys));
        var practices = repository.recentPractices(accountId, courseIds, Instant.EPOCH, to, asOf);
        List<LearningViews.RecentCourse> result = new ArrayList<>();
        for (LearningRepository.RecentCourseCandidate candidate : chosen) {
            LearningViews.RecentCourse view = resolveCourse(candidate.courseId(), batchTitles,
                    titles.sections(), materialTitlesById, learning.getOrDefault(candidate.courseId(), List.of()),
                    materials.getOrDefault(candidate.courseId(), List.of()), practices.get(candidate.courseId()));
            if (view != null) {
                result.add(view);
            }
        }
        return result;
    }

    private Map<UUID, List<LearningFact>> collectLearning(UUID accountId, List<UUID> courseIds, Instant asOf,
            Instant to) {
        Map<UUID, List<LearningFact>> result = new LinkedHashMap<>();
        for (Object[] row : repository.recentLearningFacts(accountId, courseIds, Instant.EPOCH, to, asOf)) {
            UUID courseId = (UUID) row[0];
            result.computeIfAbsent(courseId, key -> new ArrayList<>())
                    .add(new LearningFact(courseId, (UUID) row[1], (Instant) row[2]));
        }
        return result;
    }

    private Map<UUID, List<MaterialFact>> collectMaterials(UUID accountId, List<UUID> courseIds, Instant asOf,
            Instant to) {
        Map<UUID, List<MaterialFact>> result = new LinkedHashMap<>();
        for (Object[] row : repository.recentCourseMaterialFacts(accountId, courseIds, Instant.EPOCH, to, asOf)) {
            UUID courseId = (UUID) row[0];
            result.computeIfAbsent(courseId, key -> new ArrayList<>())
                    .add(new MaterialFact(courseId, (UUID) row[1], (UUID) row[2], (Instant) row[3]));
        }
        return result;
    }

    private static LearningViews.RecentCourse resolveCourse(UUID courseId, LearningPorts.CourseTitles titles,
            Map<LearningPorts.SectionKey, String> sectionTitles, Map<UUID, String> materialTitlesById,
            List<LearningFact> learning, List<MaterialFact> materials, LearningViews.RecentPractice practice) {
        String title = titles.courses().get(courseId);
        if (title == null) {
            return null;
        }
        List<MaterialFact> visibleMaterials = materials.stream()
                .filter(row -> materialTitlesById.containsKey(row.materialId())).toList();
        if (learning.isEmpty() && visibleMaterials.isEmpty()) {
            return null;
        }
        Instant visitedAt = later(maxOf(learning, LearningFact::occurredAt),
                maxOf(visibleMaterials, MaterialFact::occurredAt));
        Set<UUID> visitedSectionIds = new LinkedHashSet<>();
        List<ResumeCandidate> resumeCandidates = new ArrayList<>();
        for (LearningFact row : learning) {
            LearningPorts.SectionKey key = new LearningPorts.SectionKey(courseId, row.sectionId());
            if (row.sectionId() != null && sectionTitles.containsKey(key)) {
                visitedSectionIds.add(row.sectionId());
                resumeCandidates.add(new ResumeCandidate(row.sectionId(), sectionTitles.get(key),
                        row.occurredAt(), 0));
            }
        }
        for (MaterialFact row : visibleMaterials) {
            if (row.sectionId() == null) {
                continue;
            }
            LearningPorts.SectionKey key = new LearningPorts.SectionKey(courseId, row.sectionId());
            if (sectionTitles.containsKey(key)) {
                resumeCandidates.add(new ResumeCandidate(row.sectionId(), sectionTitles.get(key),
                        row.occurredAt(), 1));
            }
        }
        ResumeCandidate resume = resumeCandidates.stream()
                .sorted(Comparator.comparing(ResumeCandidate::visitedAt).reversed()
                        .thenComparingInt(ResumeCandidate::sourceOrder)
                        .thenComparing(candidate -> candidate.sectionId().toString()))
                .findFirst().orElse(null);
        List<UUID> visited = visitedSectionIds.stream()
                .sorted(Comparator.comparing(UUID::toString)).toList();
        return new LearningViews.RecentCourse(courseId, title, titles.covers().get(courseId), visitedAt,
                resume == null ? null : new LearningViews.RecentResumeSection(resume.sectionId(), resume.title(),
                        resume.visitedAt()), visited, practice);
    }

    private static <T> Instant maxOf(List<T> rows, java.util.function.Function<T, Instant> time) {
        return rows.stream().map(time).max(Instant::compareTo).orElse(null);
    }

    private static Instant later(Instant left, Instant right) {
        if (left == null) {
            return right;
        }
        if (right == null) {
            return left;
        }
        return left.isAfter(right) ? left : right;
    }

    private record LearningFact(UUID courseId, UUID sectionId, Instant occurredAt) { }

    private record MaterialFact(UUID courseId, UUID materialId, UUID sectionId, Instant occurredAt) { }

    private record ResumeCandidate(UUID sectionId, String title, Instant visitedAt, int sourceOrder) { }
}
