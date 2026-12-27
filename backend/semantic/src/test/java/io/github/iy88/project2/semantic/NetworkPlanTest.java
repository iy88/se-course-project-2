package io.github.iy88.project2.semantic;

import static io.github.iy88.project2.semantic.NetworkPlan.Family.COURSE;
import static io.github.iy88.project2.semantic.NetworkPlan.Family.SECTION_CROSS;
import static io.github.iy88.project2.semantic.NetworkPlan.Family.SECTION_LOCAL;
import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.verifyNoInteractions;

import io.github.iy88.project2.semantic.NetworkPlan.Family;
import io.github.iy88.project2.semantic.NetworkPlan.Edge;
import java.util.Arrays;
import java.util.Comparator;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import org.junit.jupiter.api.Test;
import org.springframework.mock.env.MockEnvironment;

class NetworkPlanTest {
    private static final Map<String, float[]> VECTORS = Map.of(
            "x", new float[] {1, 0, 0},
            "y", new float[] {0, 1, 0},
            "z", new float[] {0, 0, 1},
            "-x", new float[] {-1, 0, 0},
            "xy", new float[] {.8f, .6f, 0});

    @Test
    void firstNetworkPageUsesTheDecodedEmptyCursorAndProjectionVersion() {
        var jdbc = mock(org.springframework.jdbc.core.JdbcTemplate.class);
        var cache = mock(io.github.iy88.project2.core.cache.ProjectionCache.class);
        var rows = new NetworkRows(jdbc, java.util.Optional.of(cache));
        var scope = new SemanticViews.Scope(null, null, false, null);
        var head = new Corpus();
        head.networkRevision = 9L;
        head.networkProjectionId = UUID.randomUUID();
        var cursors = new NetworkCursor("AAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAA");
        String first = cursors.decode(null, "scope", head.networkProjectionId);
        rows.page(head, scope, first, 100);
        org.mockito.Mockito.verify(cache).list(org.mockito.ArgumentMatchers.startsWith("network-first:9:"),
                org.mockito.ArgumentMatchers.eq(head.networkProjectionId), org.mockito.ArgumentMatchers.eq(VectorNode.class),
                org.mockito.ArgumentMatchers.any());
        verifyNoInteractions(jdbc);
    }

    @Test
    void mergesLateHitsAndEqualScoresAcrossCandidatePages() {
        var settings = new SemanticSettings(new MockEnvironment()
                .withProperty("SEMANTIC_NETWORK_BLOCK_SIZE", "2")
                .withProperty("SEMANTIC_COURSE_K", "1")
                .withProperty("SEMANTIC_LOCAL_K", "1")
                .withProperty("SEMANTIC_CROSS_K", "1"));
        var nodes = sorted(node(1, 0, "x"), node(2, 0, "x"), node(3, 0, "xy"),
                node(1, 1, "x"), node(1, 2, "x"), node(1, 3, "x"), node(2, 4, "x"),
                node(3, 5, "xy"), node(3, 6, "-x"));
        var rows = nodes.stream().map(n -> new NetworkBuildStore.Row(n, VECTORS.get(n.digest()))).toList();
        try (var matrix = new MatrixNeighbors(settings)) {
            var expected = new NetworkPlan(matrix, settings).build(nodes, VECTORS, List.of(), List.of());
            var page = new NetworkPage(rows, settings);
            page.merge(matrix, rows.subList(5, rows.size()));
            page.merge(matrix, rows.subList(2, 5));
            page.merge(matrix, rows.subList(0, 2));
            assertThat(page.edges()).containsExactlyInAnyOrderElementsOf(expected);
        }
    }

    @Test
    void mixedChangesMatchFullRebuildAcrossAllFamilies() {
        var settings = new SemanticSettings(new MockEnvironment()
                .withProperty("SEMANTIC_NETWORK_BLOCK_SIZE", "2")
                .withProperty("SEMANTIC_COURSE_K", "1")
                .withProperty("SEMANTIC_LOCAL_K", "1")
                .withProperty("SEMANTIC_CROSS_K", "1")
                .withProperty("SEMANTIC_MIN_COSINE", ".5"));
        var firstCourse = node(1, 0, "x");
        var stableCourse = node(4, 0, "xy");
        var isolatedCourse = node(6, 0, "-x");
        var newNeighbor = node(7, 0, "-x");
        var firstSection = node(1, 11, "x");
        var isolatedSection = node(1, 15, "-x");
        var deletedNeighborSource = node(3, 31, "y");
        var deletedNeighborFallback = node(3, 33, "xy");
        var movingSection = node(2, 20, "z");
        var movedSection = node(4, 20, "z");
        var incomingCrossSource = node(3, 35, "z");
        var newLocal = node(1, 14, "x");
        var newCross = node(3, 34, "-x");
        var before = sorted(firstCourse, node(2, 0, "x"), node(3, 0, "xy"), stableCourse, isolatedCourse,
                firstSection, node(1, 12, "xy"), node(1, 13, "y"), isolatedSection, movingSection,
                deletedNeighborSource, node(3, 32, "y"), deletedNeighborFallback, incomingCrossSource, node(4, 42, "z"));
        var after = sorted(firstCourse, node(3, 0, "y"), stableCourse, node(5, 0, "x"), isolatedCourse, newNeighbor,
                firstSection, node(1, 12, "xy"), node(1, 13, "y"), newLocal, isolatedSection, deletedNeighborSource,
                deletedNeighborFallback, newCross, incomingCrossSource, movedSection, node(4, 42, "z"));

        try (var matrix = new MatrixNeighbors(settings)) {
            var plan = new NetworkPlan(matrix, settings);
            var prior = plan.build(before, VECTORS, List.of(), List.of());
            var incremental = plan.build(after, VECTORS, before, prior.reversed());
            var full = plan.build(after, VECTORS, List.of(), List.of());

            assertThat(incremental).containsExactlyElementsOf(full);
            assertThat(targets(prior, COURSE, isolatedCourse)).isEmpty();
            assertThat(targets(incremental, COURSE, isolatedCourse)).containsExactly(newNeighbor.key());
            assertThat(targets(prior, COURSE, stableCourse)).containsExactly(node(3, 0, "xy").key());
            assertThat(targets(incremental, COURSE, stableCourse)).containsExactly(firstCourse.key());
            assertThat(targets(incremental, SECTION_LOCAL, firstSection)).containsExactly(newLocal.key());
            assertThat(targets(incremental, SECTION_LOCAL, deletedNeighborSource))
                    .containsExactly(deletedNeighborFallback.key());
            assertThat(targets(prior, SECTION_CROSS, isolatedSection)).isEmpty();
            assertThat(targets(incremental, SECTION_CROSS, isolatedSection)).containsExactly(newCross.key());
            assertThat(targets(prior, SECTION_CROSS, incomingCrossSource)).containsExactly(movingSection.key());
            assertThat(targets(incremental, SECTION_CROSS, incomingCrossSource)).containsExactly(movedSection.key());
        }
    }

    @Test
    void copiesStableFamiliesAndDropsEdgesOfAnEmptyFamilyWithoutMatrixWork() {
        var matrix = mock(MatrixNeighbors.class);
        var settings = new SemanticSettings(new MockEnvironment());
        var first = node(1, 0, "x");
        var second = node(2, 0, "x");
        var third = node(3, 0, "xy");
        var removed = node(4, 0, "-x");
        var revised = new VectorNode(first.key(), first.course(), new UUID(0, 10), 2, null, null, first.digest());
        var local = node(1, 11, "z");
        var other = node(2, 21, "z");
        var courseEdges = List.of(new Edge(COURSE, first.key(), second.key(), 1, 1),
                new Edge(COURSE, first.key(), third.key(), 2, .8),
                new Edge(COURSE, second.key(), first.key(), 1, 1),
                new Edge(COURSE, second.key(), third.key(), 2, .8),
                new Edge(COURSE, third.key(), first.key(), 1, .8),
                new Edge(COURSE, third.key(), second.key(), 2, .8));
        var prior = new java.util.ArrayList<>(courseEdges.reversed());
        prior.add(new Edge(SECTION_CROSS, local.key(), other.key(), 1, 1));
        prior.add(new Edge(SECTION_CROSS, other.key(), local.key(), 1, 1));
        var before = sorted(first, second, third, removed, local, other);
        var after = sorted(revised, second, third, local);

        assertThat(new NetworkPlan(matrix, settings).build(after, VECTORS, before, prior))
                .containsExactlyElementsOf(courseEdges);
        verifyNoInteractions(matrix);
    }

    private static VectorNode node(int courseId, int sectionId, String digest) {
        var course = new UUID(0, courseId);
        var section = sectionId == 0 ? null : new UUID(0, sectionId);
        return new VectorNode(VectorNode.key(course, section), course, null, 1, section, null, digest);
    }

    private static List<VectorNode> sorted(VectorNode... nodes) {
        return Arrays.stream(nodes).sorted(Comparator.comparing(VectorNode::key)).toList();
    }

    private static List<String> targets(List<Edge> edges, Family family, VectorNode node) {
        return edges.stream().filter(edge -> edge.family() == family && edge.source().equals(node.key()))
                .map(Edge::target).toList();
    }
}
