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

import org.springframework.beans.factory.ObjectProvider;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

/**
 * ST-01 personal records. Titles are read from the owning modules in one batch each; nothing is
 * stored on the access facts and invisible objects are skipped instead of fabricated.
 */
@Service
public class PersonalLearningRecords {
    private static final Instant FLOOR = Instant.EPOCH;

    private final LearningRepository repository;
    private final ObjectProvider<LearningPorts.CourseRecordTitles> courseTitles;
    private final ObjectProvider<LearningPorts.MaterialRecordTitles> materialTitles;

    public PersonalLearningRecords(LearningRepository repository,
            ObjectProvider<LearningPorts.CourseRecordTitles> courseTitles,
            ObjectProvider<LearningPorts.MaterialRecordTitles> materialTitles) {
        this.repository = repository;
        this.courseTitles = courseTitles;
        this.materialTitles = materialTitles;
    }

    @Transactional(readOnly = true)
    public LearningViews.PersonalRecords read(UUID accountId, Instant from, Instant to) {
        Instant start = from == null ? FLOOR : from;
        Instant end = to == null ? Instant.now() : to;
        if (!start.isBefore(end)) {
            throw new LearningFailure(400, "INVALID_REQUEST", "Invalid time window.");
        }
        try {
            return readRecords(accountId, start, end);
        } catch (LearningFailure failure) {
            throw failure;
        } catch (RuntimeException unavailable) {
            throw new LearningFailure(503, "STATISTICS_UNAVAILABLE", "Learning records are temporarily unavailable.");
        }
    }

    private LearningViews.PersonalRecords readRecords(UUID accountId, Instant start, Instant end) {
        Facts facts = collect(repository.ownCourseSections(accountId, start, end),
                repository.ownMaterialOpens(accountId, start, end));
        if (facts.isEmpty()) {
            return new LearningViews.PersonalRecords(List.of(), List.of(), List.of());
        }
        LearningPorts.CourseTitles titles = resolveCourseTitles(accountId, facts);
        Map<UUID, String> materialTitlesById = resolveMaterialTitles(accountId, facts.materialIds);
        return assemble(facts, titles, materialTitlesById);
    }

    private static Facts collect(List<Object[]> visits, List<Object[]> materials) {
        Facts facts = new Facts();
        for (Object[] row : visits) {
            UUID courseId = (UUID) row[0];
            Instant occurredAt = (Instant) row[2];
            facts.courseTimes.merge(courseId, occurredAt, PersonalLearningRecords::latest);
            if (row[1] != null) {
                var section = new LearningPorts.SectionKey(courseId, (UUID) row[1]);
                facts.sectionTimes.merge(section, occurredAt, PersonalLearningRecords::latest);
                facts.sectionKeys.add(section);
            }
        }
        for (Object[] row : materials) {
            facts.materialIds.add((UUID) row[0]);
            if (row[1] != null) {
                facts.courseTimes.merge((UUID) row[1], (Instant) row[4], PersonalLearningRecords::latest);
                if (row[2] != null) {
                    // A material-only visit needs section visibility without creating a section visit.
                    facts.sectionKeys.add(new LearningPorts.SectionKey((UUID) row[1], (UUID) row[2]));
                }
            }
        }
        facts.materialRows = materials;
        return facts;
    }

    private LearningViews.PersonalRecords assemble(Facts facts, LearningPorts.CourseTitles titles,
            Map<UUID, String> materialTitlesById) {
        Map<UUID, CourseAccumulator> byCourse = new LinkedHashMap<>();
        facts.courseTimes.forEach((courseId, visitedAt) -> {
            String title = titles.courses().get(courseId);
            if (title != null) {
                byCourse.put(courseId, new CourseAccumulator(courseId, title, visitedAt));
            }
        });
        addSections(facts, titles, byCourse);
        List<LearningViews.PersonalMaterial> uncategorized = new ArrayList<>();
        addMaterials(facts.materialRows, titles, materialTitlesById, byCourse, uncategorized);

        List<LearningViews.PersonalCourse> courses = byCourse.values().stream()
                .map(CourseAccumulator::view)
                .sorted(Comparator.comparing(LearningViews.PersonalCourse::visitedAt).reversed()
                        .thenComparing(LearningViews.PersonalCourse::courseId))
                .toList();
        uncategorized.sort(Comparator.comparing(LearningViews.PersonalMaterial::visitedAt).reversed()
                .thenComparing(LearningViews.PersonalMaterial::materialId));
        return new LearningViews.PersonalRecords(courses, uncategorized, List.of());
    }

    private static void addSections(Facts facts, LearningPorts.CourseTitles titles,
            Map<UUID, CourseAccumulator> byCourse) {
        facts.sectionTimes.forEach((section, occurredAt) -> {
            CourseAccumulator course = byCourse.get(section.courseId());
            String title = titles.sections().get(section);
            if (course != null && title != null) {
                course.sections.add(new LearningViews.PersonalSection(section.sectionId(), title, occurredAt));
            }
        });
    }

    private static void addMaterials(List<Object[]> materials, LearningPorts.CourseTitles titles,
            Map<UUID, String> materialTitlesById, Map<UUID, CourseAccumulator> byCourse,
            List<LearningViews.PersonalMaterial> uncategorized) {
        for (Object[] row : materials) {
            UUID materialId = (UUID) row[0];
            UUID courseId = (UUID) row[1];
            String title = materialTitlesById.get(materialId);
            if (title == null) {
                continue;
            }
            CourseAccumulator course = courseId == null ? null : byCourse.get(courseId);
            if (course == null) {
                uncategorized.add(new LearningViews.PersonalMaterial(materialId, title, (Instant) row[4],
                        ((LearningPorts.MaterialSource) row[3]) == LearningPorts.MaterialSource.DIRECT_LINK
                                ? "PUBLIC_LINK" : "UNKNOWN"));
                continue;
            }
            UUID sectionId = (UUID) row[2];
            UUID visibleSection = sectionId != null
                    && titles.sections().containsKey(new LearningPorts.SectionKey(courseId, sectionId))
                            ? sectionId : null;
            course.materials.add(new LearningViews.PersonalMaterialVisit(materialId, title, visibleSection,
                    (Instant) row[4]));
            course.visitedAt = latest(course.visitedAt, (Instant) row[4]);
        }
    }

    private LearningPorts.CourseTitles resolveCourseTitles(UUID accountId, Facts facts) {
        if (facts.courseTimes.isEmpty() && facts.sectionTimes.isEmpty()) {
            return new LearningPorts.CourseTitles(Map.of(), Map.of());
        }
        LearningPorts.CourseRecordTitles port = courseTitles.getIfAvailable();
        if (port == null) {
            throw new LearningFailure(503, "STATISTICS_UNAVAILABLE", "Learning records are temporarily unavailable.");
        }
        return port.readCurrentTitles(accountId, List.copyOf(facts.courseTimes.keySet()),
                List.copyOf(facts.sectionKeys));
    }

    private Map<UUID, String> resolveMaterialTitles(UUID accountId, Set<UUID> materialIds) {
        if (materialIds.isEmpty()) {
            return Map.of();
        }
        LearningPorts.MaterialRecordTitles port = materialTitles.getIfAvailable();
        if (port == null) {
            throw new LearningFailure(503, "STATISTICS_UNAVAILABLE", "Learning records are temporarily unavailable.");
        }
        return port.readCurrentTitles(accountId, List.copyOf(materialIds));
    }

    private static Instant latest(Instant left, Instant right) {
        return left.isAfter(right) ? left : right;
    }

    private static final class Facts {
        private final Map<UUID, Instant> courseTimes = new LinkedHashMap<>();
        private final Map<LearningPorts.SectionKey, Instant> sectionTimes = new LinkedHashMap<>();
        private final Set<LearningPorts.SectionKey> sectionKeys = new LinkedHashSet<>();
        private final Set<UUID> materialIds = new LinkedHashSet<>();
        private List<Object[]> materialRows = List.of();

        private boolean isEmpty() {
            return courseTimes.isEmpty() && materialIds.isEmpty();
        }
    }

    private static final class CourseAccumulator {
        private final UUID courseId;
        private final String title;
        private Instant visitedAt;
        private final List<LearningViews.PersonalSection> sections = new ArrayList<>();
        private final List<LearningViews.PersonalMaterialVisit> materials = new ArrayList<>();

        private CourseAccumulator(UUID courseId, String title, Instant visitedAt) {
            this.courseId = courseId;
            this.title = title;
            this.visitedAt = visitedAt;
        }

        private LearningViews.PersonalCourse view() {
            sections.sort(Comparator.comparing(LearningViews.PersonalSection::visitedAt).reversed()
                    .thenComparing(LearningViews.PersonalSection::sectionId));
            materials.sort(Comparator.comparing(LearningViews.PersonalMaterialVisit::visitedAt).reversed()
                    .thenComparing(LearningViews.PersonalMaterialVisit::materialId));
            return new LearningViews.PersonalCourse(courseId, title, visitedAt, List.copyOf(sections),
                    List.copyOf(materials), List.of());
        }
    }
}
