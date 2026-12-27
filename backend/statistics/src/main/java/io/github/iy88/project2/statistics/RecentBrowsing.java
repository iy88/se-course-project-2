package io.github.iy88.project2.statistics;

import io.github.iy88.project2.contracts.course.LearningPorts;

import java.time.Instant;
import java.time.LocalDate;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.UUID;

import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

/** Recent browsing grouped into Asia/Shanghai natural days with stable candidate-key pagination. */
@Service
public class RecentBrowsing {
    private static final int CANDIDATE_CHUNK = 32;
    private static final int MIN_SCAN = 64;
    private static final int MAX_SCAN = 400;
    private static final int SCAN_MULTIPLIER = 4;
    private static final int WINDOW_DAYS = 7;

    private final LearningRepository repository;
    private final LearningPorts.CourseRecordTitles courseTitles;
    private final LearningPorts.MaterialRecordTitles materialTitles;

    public RecentBrowsing(LearningRepository repository, LearningPorts.CourseRecordTitles courseTitles,
            LearningPorts.MaterialRecordTitles materialTitles) {
        this.repository = repository;
        this.courseTitles = courseTitles;
        this.materialTitles = materialTitles;
    }

    @Transactional(readOnly = true)
    public LearningViews.RecentBrowsing read(UUID accountId, int limit, String cursor) {
        return read(accountId, limit, cursor, Instant.now());
    }

    @Transactional(readOnly = true)
    LearningViews.RecentBrowsing read(UUID accountId, int limit, String cursor, Instant now) {
        RecentBrowsingCursor.Parsed parsed;
        try {
            parsed = RecentBrowsingCursor.decode(cursor);
        } catch (IllegalArgumentException invalid) {
            throw invalidCursor();
        }
        validateCursor(parsed, now);
        Instant asOf = parsed == null ? now : parsed.asOf();
        try {
            return readBrowsing(accountId, limit, asOf, parsed);
        } catch (LearningFailure failure) {
            throw failure;
        } catch (RuntimeException unavailable) {
            throw new LearningFailure(503, "STATISTICS_UNAVAILABLE",
                    "Recent browsing is temporarily unavailable.");
        }
    }

    private static void validateCursor(RecentBrowsingCursor.Parsed parsed, Instant now) {
        if (parsed == null) {
            return;
        }
        if (parsed.asOf().isBefore(Instant.EPOCH) || parsed.asOf().isAfter(now)) {
            throw invalidCursor();
        }
        LocalDate today = DayBuckets.localDate(parsed.asOf());
        LocalDate oldest = today.minusDays(WINDOW_DAYS - 1L);
        if (parsed.day().isBefore(oldest) || parsed.day().isAfter(today)) {
            throw invalidCursor();
        }
        RecentBrowsingCursor.Position after = parsed.after();
        if (after == null) {
            return;
        }
        Instant dayStart = DayBuckets.startOfDay(parsed.day());
        Instant dayEnd = DayBuckets.endOfDay(parsed.day());
        if (after.id() == null || after.maxAt().isAfter(parsed.asOf())
                || after.maxAt().isBefore(dayStart) || !after.maxAt().isBefore(dayEnd)) {
            throw invalidCursor();
        }
    }

    private LearningViews.RecentBrowsing readBrowsing(UUID accountId, int limit, Instant asOf,
            RecentBrowsingCursor.Parsed parsed) {
        LocalDate today = DayBuckets.localDate(asOf);
        LocalDate oldest = today.minusDays(WINDOW_DAYS - 1L);
        LocalDate cursorDay = parsed == null ? today : parsed.day();
        RecentBrowsingCursor.Position cursorAfter = parsed == null ? null : parsed.after();
        int scanBudget = Math.min(MAX_SCAN, Math.max(MIN_SCAN, Math.min(limit, MAX_SCAN) * SCAN_MULTIPLIER));
        List<LearningViews.BrowseDay> days = new ArrayList<>();
        int scanned = 0;
        int emitted = 0;
        while (!cursorDay.isBefore(oldest) && emitted < limit && scanned < scanBudget) {
            LocalDate day = cursorDay;
            int chunkSize = Math.min(CANDIDATE_CHUNK, scanBudget - scanned);
            List<LearningRepository.RecentBrowsingCandidate> candidates = candidates(
                    accountId, asOf, day, cursorAfter, chunkSize);
            if (candidates.isEmpty()) {
                cursorDay = day.minusDays(1);
                cursorAfter = null;
                continue;
            }
            var resolved = resolveChunk(accountId, asOf, day, candidates);
            for (LearningRepository.RecentBrowsingCandidate candidate : candidates) {
                scanned++;
                LearningViews.BrowseCourseItem item = resolved.get(candidate.id());
                if (item != null) {
                    appendItem(days, day, today, item);
                    emitted++;
                }
                cursorDay = day;
                cursorAfter = new RecentBrowsingCursor.Position(candidate.lastAt(), candidate.id());
                if (emitted >= limit || scanned >= scanBudget) {
                    break;
                }
            }
        }
        String nextCursor = null;
        if (hasMoreCandidates(accountId, asOf, oldest, cursorDay, cursorAfter)) {
            nextCursor = RecentBrowsingCursor.encode(asOf, cursorDay, cursorAfter);
        }
        return new LearningViews.RecentBrowsing(asOf, List.copyOf(days), nextCursor);
    }

    private Map<UUID, LearningViews.BrowseCourseItem> resolveChunk(UUID accountId, Instant asOf, LocalDate day,
            List<LearningRepository.RecentBrowsingCandidate> candidates) {
        Instant from = DayBuckets.startOfDay(day);
        Instant to = DayBuckets.endOfDay(day);
        List<UUID> courseIds = candidates.stream()
                .map(LearningRepository.RecentBrowsingCandidate::id).toList();
        Map<UUID, CourseFacts> facts = collectCourseFacts(
                repository.recentLearningFacts(accountId, courseIds, from, to, asOf),
                repository.recentBrowsingCourseMaterialFacts(accountId, courseIds, from, to, asOf));
        List<LearningPorts.SectionKey> sectionKeys = new ArrayList<>();
        for (UUID courseId : courseIds) {
            CourseFacts courseFacts = facts.get(courseId);
            if (courseFacts != null) {
                courseFacts.sections().stream()
                        .forEach(section -> sectionKeys.add(
                                new LearningPorts.SectionKey(courseId, section.sectionId())));
            }
        }
        LearningPorts.CourseTitles titles = courseTitles.readCurrentTitles(accountId, courseIds, sectionKeys);
        Set<UUID> allMaterialIds = new LinkedHashSet<>();
        for (UUID courseId : courseIds) {
            CourseFacts courseFacts = facts.get(courseId);
            if (courseFacts != null) {
                courseFacts.materials().stream()
                        .forEach(material -> allMaterialIds.add(material.materialId()));
            }
        }
        Map<UUID, String> materialTitlesById = allMaterialIds.isEmpty() ? Map.of()
                : materialTitles.readCurrentTitles(accountId, List.copyOf(allMaterialIds));
        var practices = repository.recentPractices(accountId, courseIds, from, to, asOf);
        Map<UUID, LearningViews.BrowseCourseItem> items = new HashMap<>();
        for (UUID courseId : courseIds) {
            var item = resolveCourse(courseId, facts.get(courseId), titles, materialTitlesById, practices.get(courseId));
            if (item != null) {
                items.put(courseId, item);
            }
        }
        return items;
    }

    private static LearningViews.BrowseCourseItem resolveCourse(UUID courseId, CourseFacts facts,
            LearningPorts.CourseTitles titles, Map<UUID, String> materialTitlesById,
            LearningViews.RecentPractice practice) {
        String title = titles.courses().get(courseId);
        if (title == null || facts == null) {
            return null;
        }
        LearningViews.BrowseSectionVisit section = null;
        for (SectionCandidate candidate : facts.sections()) {
            LearningPorts.SectionKey key = new LearningPorts.SectionKey(courseId, candidate.sectionId());
            if (titles.sections().containsKey(key)) {
                section = new LearningViews.BrowseSectionVisit(candidate.sectionId(), titles.sections().get(key),
                        candidate.visitedAt());
                break;
            }
        }
        LearningViews.BrowseMaterialVisit material = null;
        for (MaterialCandidate candidate : facts.materials()) {
            String materialTitle = materialTitlesById.get(candidate.materialId());
            if (materialTitle != null) {
                material = new LearningViews.BrowseMaterialVisit(candidate.materialId(), materialTitle,
                        candidate.visitedAt());
                break;
            }
        }
        if (!facts.hasLearning() && material == null) {
            return null;
        }
        Instant visitedAt = later(facts.learningMax(), material == null ? null : material.visitedAt());
        return new LearningViews.BrowseCourseItem(courseId, title, titles.covers().get(courseId), visitedAt,
                section, material, practice);
    }

    private static Map<UUID, CourseFacts> collectCourseFacts(List<Object[]> learningRows,
            List<Object[]> materialRows) {
        Map<UUID, FactsBuilder> builders = new LinkedHashMap<>();
        for (Object[] row : learningRows) {
            UUID courseId = (UUID) row[0];
            UUID sectionId = (UUID) row[1];
            Instant occurredAt = (Instant) row[2];
            FactsBuilder builder = builders.computeIfAbsent(courseId, key -> new FactsBuilder());
            builder.hasLearning = true;
            builder.learningMax = later(builder.learningMax, occurredAt);
            if (sectionId != null) {
                builder.sections.add(new SectionCandidate(sectionId, occurredAt));
            }
        }
        for (Object[] row : materialRows) {
            UUID courseId = (UUID) row[0];
            builders.computeIfAbsent(courseId, key -> new FactsBuilder())
                    .materials.add(new MaterialCandidate((UUID) row[1], (Instant) row[2]));
        }
        Map<UUID, CourseFacts> result = new HashMap<>();
        builders.forEach((courseId, builder) -> {
            builder.sections.sort(Comparator.comparing(SectionCandidate::visitedAt).reversed()
                    .thenComparing(candidate -> candidate.sectionId().toString()));
            builder.materials.sort(Comparator.comparing(MaterialCandidate::visitedAt).reversed()
                    .thenComparing(candidate -> candidate.materialId().toString()));
            result.put(courseId, new CourseFacts(builder.learningMax, builder.hasLearning,
                    List.copyOf(builder.sections), List.copyOf(builder.materials)));
        });
        return result;
    }

    private boolean hasMoreCandidates(UUID accountId, Instant asOf, LocalDate oldest, LocalDate day,
            RecentBrowsingCursor.Position after) {
        if (day.isBefore(oldest)) {
            return false;
        }
        if (!candidates(accountId, asOf, day, after, 1).isEmpty()) {
            return true;
        }
        for (LocalDate older = day.minusDays(1); !older.isBefore(oldest); older = older.minusDays(1)) {
            if (!candidates(accountId, asOf, older, null, 1).isEmpty()) {
                return true;
            }
        }
        return false;
    }

    private List<LearningRepository.RecentBrowsingCandidate> candidates(UUID accountId, Instant asOf,
            LocalDate day, RecentBrowsingCursor.Position after, int limit) {
        return repository.recentBrowsingCandidates(accountId, DayBuckets.startOfDay(day), DayBuckets.endOfDay(day),
                asOf, after == null ? null : after.maxAt(),
                after == null ? null : after.id(), limit);
    }

    private static void appendItem(List<LearningViews.BrowseDay> days, LocalDate day, LocalDate today,
            LearningViews.BrowseCourseItem item) {
        if (!days.isEmpty() && days.getLast().date().equals(day)) {
            LearningViews.BrowseDay last = days.getLast();
            List<LearningViews.BrowseCourseItem> items = new ArrayList<>(last.items());
            items.add(item);
            days.set(days.size() - 1, new LearningViews.BrowseDay(day, last.period(), List.copyOf(items)));
            return;
        }
        LocalDate yesterday = today.minusDays(1);
        LearningViews.BrowsePeriod period = day.equals(today) ? LearningViews.BrowsePeriod.TODAY
                : day.equals(yesterday) ? LearningViews.BrowsePeriod.YESTERDAY
                        : LearningViews.BrowsePeriod.LAST_WEEK;
        days.add(new LearningViews.BrowseDay(day, period, List.of(item)));
    }

    private static LearningFailure invalidCursor() {
        return new LearningFailure(400, "INVALID_REQUEST", "Invalid cursor.");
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

    private record SectionCandidate(UUID sectionId, Instant visitedAt) { }

    private record MaterialCandidate(UUID materialId, Instant visitedAt) { }

    private record CourseFacts(Instant learningMax, boolean hasLearning, List<SectionCandidate> sections,
            List<MaterialCandidate> materials) { }

    private static final class FactsBuilder {
        private Instant learningMax;
        private boolean hasLearning;
        private final List<SectionCandidate> sections = new ArrayList<>();
        private final List<MaterialCandidate> materials = new ArrayList<>();
    }
}
