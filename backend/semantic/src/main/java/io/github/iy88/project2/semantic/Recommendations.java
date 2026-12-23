package io.github.iy88.project2.semantic;

import io.github.iy88.project2.contracts.course.LearningPorts;
import io.github.iy88.project2.contracts.semantic.SemanticCourseCatalogPort.CourseEntry;
import io.github.iy88.project2.contracts.semantic.SemanticCourseCatalogPort.Node;
import io.github.iy88.project2.contracts.semantic.SemanticCourseCatalogPort.NodeKey;
import io.github.iy88.project2.contracts.semantic.SemanticLearningPort;
import io.github.iy88.project2.semantic.SemanticViews.Availability;
import io.github.iy88.project2.semantic.SemanticViews.Item;
import io.github.iy88.project2.semantic.SemanticViews.Reason;
import io.github.iy88.project2.semantic.async.SemanticDirty;
import io.github.iy88.project2.semantic.async.SemanticTaskType;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.stream.Collectors;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Isolation;
import org.springframework.transaction.annotation.Transactional;

@Service
class Recommendations implements RecommendationReadPort {
    private final ProfileStore store;
    private final ReadPolicy policy;
    private final SemanticLearningPort learning;
    private final LearningPorts.CourseCounts counts;
    private final SemanticDirty dirty;

    Recommendations(ProfileStore store, ReadPolicy policy, SemanticLearningPort learning,
            LearningPorts.CourseCounts counts, SemanticDirty dirty) {
        this.store = store;
        this.policy = policy;
        this.learning = learning;
        this.counts = counts;
        this.dirty = dirty;
    }

    @Override
    @Transactional(readOnly = true, isolation = Isolation.REPEATABLE_READ)
    public SemanticViews.Recommendations read(UUID account, int limit) {
        var head = policy.current(account);
        var profile = store.read(account);
        boolean updating = dirty.updating(SemanticTaskType.PERSONAL, account.toString());
        if (head == null || profile == null || !head.modelGeneration.equals(profile.generation())) {
            return new SemanticViews.Recommendations(updating ? Availability.UPDATING : Availability.EMPTY, null, List.of());
        }
        var sources = policy.catalog().validateNodes(account, profile.sources()).stream()
                .collect(Collectors.toMap(Node::key, Node::title));
        var items = sources.isEmpty() ? List.<Item>of() : visible(account, limit, sources);
        var availability = updating || profile.revision() < head.corpusRevision ? Availability.UPDATING
                : items.isEmpty() ? Availability.EMPTY : Availability.READY;
        return new SemanticViews.Recommendations(availability, profile.updated(), items);
    }

    private List<Item> visible(UUID account, int limit, Map<NodeKey, String> sources) {
        var candidates = store.items(account);
        var ids = candidates.stream().map(ProfileStore.Item::course).toList();
        var visited = learning.readVisitedCourseIds(account, ids);
        var courses = policy.visible(account, ids);
        var allowed = candidates.stream().filter(i -> !visited.contains(i.course()) && courses.containsKey(i.course())
                && courses.get(i.course()).contentId().equals(i.content())).limit(limit).toList();
        if (allowed.isEmpty()) {
            return List.of();
        }
        var numbers = counts.getCourseCounts(allowed.stream().map(ProfileStore.Item::course).toList()).items()
                .stream().collect(Collectors.toMap(LearningPorts.Count::courseId, LearningPorts.Count::studentCount));
        return allowed.stream().map(i -> card(i, courses.get(i.course()), numbers.getOrDefault(i.course(), 0L),
                sources.get(i.reason()))).toList();
    }

    private static Item card(ProfileStore.Item row, CourseEntry course, long students, String title) {
        Reason reason = title == null ? null : new Reason("RELATED_RECENT_SECTION", row.reason().courseId(),
                row.reason().sectionId(), title);
        var category = course.categoryName() == null ? null
                : new SemanticViews.Category(course.categoryId(), course.categoryName());
        return new Item(course.courseId(), course.title(), course.intro(), category, course.tagIds(), course.coverUrl(),
                new SemanticViews.AccessSummary(students), row.rank(), reason);
    }
}
