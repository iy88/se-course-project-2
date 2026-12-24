package io.github.iy88.project2.semantic;

import io.github.iy88.project2.contracts.semantic.SemanticCourseCatalogPort.CourseEntry;
import io.github.iy88.project2.semantic.SemanticViews.Availability;
import io.github.iy88.project2.semantic.SemanticViews.Edge;
import io.github.iy88.project2.semantic.SemanticViews.Graph;
import io.github.iy88.project2.semantic.SemanticViews.Node;
import io.github.iy88.project2.semantic.SemanticViews.NodePage;
import io.github.iy88.project2.semantic.SemanticViews.Scope;
import io.github.iy88.project2.semantic.async.SemanticDirty;
import io.github.iy88.project2.semantic.async.SemanticDirty.NetworkState;
import java.util.ArrayList;
import java.util.HashSet;
import java.util.List;
import java.util.UUID;
import java.util.function.Function;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Isolation;
import org.springframework.transaction.annotation.Transactional;

@Service
@Transactional(readOnly = true, isolation = Isolation.REPEATABLE_READ)
class NetworkReader implements SemanticNetworkReadPort {
    private static final int PAGE = 100;
    private final ReadPolicy policy;
    private final SemanticDirty dirty;
    private final NetworkRows rows;
    private final NetworkCursor cursors;

    NetworkReader(ReadPolicy policy, SemanticDirty dirty, NetworkRows rows, NetworkCursor cursors) {
        this.policy = policy;
        this.dirty = dirty;
        this.rows = rows;
        this.cursors = cursors;
    }

    @Override
    public Graph graph(UUID account, Scope scope, UUID projection, String cursor, int limit) {
        var head = policy.current(account);
        policy.require(account, scope.course() == null ? scope.focusCourse() : scope.course(), scope.section());
        UUID active = head == null ? null : head.networkProjectionId;
        if (projection != null && !projection.equals(active)) {
            throw new SemanticViews.Changed();
        }
        String filters = account + ":graph:" + scope + ":" + limit;
        String after = cursors.decode(cursor, filters, active);
        var state = dirty.networkState(head == null ? policy.source().currentGeneration() : head.modelGeneration);
        if (active == null) {
            return new Graph(availability(state, true), null, null, List.of(), List.of(), null,
                    policy.settings().threshold);
        }
        var result = collect(account, active, filters, after, limit, key -> {
            var page = rows.page(head, scope, key, PAGE);
            return new Batch(page, page.stream().map(VectorNode::key).toList());
        });
        Availability availability = availability(state, result.items().isEmpty());
        return new Graph(availability, active, head.computedAt, result.items(), edges(active, result.items()),
                result.nextCursor(), head.minimumSimilarity);
    }

    private static Availability availability(NetworkState state, boolean empty) {
        if (empty && state == NetworkState.FAILED) {
            throw new SemanticViews.Unavailable();
        }
        if (state == NetworkState.UPDATING) {
            return Availability.UPDATING;
        }
        return empty ? Availability.EMPTY : Availability.READY;
    }

    @Override
    public NodePage search(UUID account, String query, UUID course, String cursor, int limit) {
        var head = policy.current(account);
        policy.require(account, course, null);
        UUID active = head == null ? null : head.networkProjectionId;
        String filters = account + ":search:" + course + ":" + limit + ":" + query;
        String after = cursors.decode(cursor, filters, active);
        if (active == null) {
            return new NodePage(List.of(), null);
        }
        return collect(account, active, filters, after, limit, key -> {
            var keys = policy.catalog().searchTitles(account, query, course, key, PAGE);
            return new Batch(rows.byKeys(head, keys), keys);
        });
    }

    private record Batch(List<VectorNode> nodes, List<String> keys) { }

    private NodePage collect(UUID account, UUID projection, String filters, String after, int limit,
            Function<String, Batch> read) {
        List<Node> result = new ArrayList<>();
        while (true) {
            var page = read.apply(after);
            var visible = policy.visible(account, page.nodes().stream().map(VectorNode::course).distinct().toList());
            for (var row : page.nodes()) {
                var node = resolve(row, visible.get(row.course()));
                if (node != null) {
                    result.add(node);
                }
            }
            if (result.size() > limit) {
                return new NodePage(result.subList(0, limit), cursors.encode(filters, projection,
                        result.get(limit - 1).nodeKey()));
            }
            if (page.keys().size() < PAGE) {
                return new NodePage(result, null);
            }
            after = page.keys().getLast();
        }
    }

    private static Node resolve(VectorNode row, CourseEntry course) {
        if (course == null || !row.content().equals(course.contentId()) || row.epoch() != course.publicationEpoch()) {
            return null;
        }
        var category = SemanticViews.Category.from(course);
        if (row.section() == null) {
            return new Node(row.key(), "COURSE", row.course(), null, null, row.content(), course.title(),
                    course.title(), null, category);
        }
        return course.sections().stream().filter(section -> section.sectionId().equals(row.section())
                && section.chapterId().equals(row.chapter())).findFirst().map(section ->
                new Node(row.key(), "SECTION", row.course(), row.section(), row.chapter(), row.content(),
                        section.title(), course.title(), section.chapterTitle(), category)).orElse(null);
    }

    private List<Edge> edges(UUID projection, List<Node> nodes) {
        var keys = new HashSet<>(nodes.stream().map(Node::nodeKey).toList());
        List<Edge> result = new ArrayList<>();
        for (var node : nodes) {
            String parent = VectorNode.key(node.courseId(), null);
            if (node.sectionId() != null && keys.contains(parent)) {
                result.add(new Edge(parent, node.nodeKey(), "COURSE_MEMBERSHIP", null));
            }
        }
        result.addAll(rows.edges(projection, keys, 500 - result.size()));
        return result;
    }
}
