package io.github.iy88.project2.semantic;

import java.util.ArrayList;
import java.util.Arrays;
import java.util.Comparator;
import java.util.EnumMap;
import java.util.HashMap;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.UUID;

/** Plans each family against one immutable vector revision. */
final class NetworkPlan {
    enum Family { COURSE, SECTION_LOCAL, SECTION_CROSS }

    record Edge(Family family, String source, String target, int rank, double score) { }

    private record Changes(Set<String> changed, Set<String> removed) {
        static Changes between(List<VectorNode> current, List<VectorNode> previous) {
            var oldDigests = new HashMap<String, String>();
            previous.forEach(node -> oldDigests.put(node.key(), node.digest()));
            var changed = new HashSet<String>();
            for (var node : current) {
                if (!node.digest().equals(oldDigests.remove(node.key()))) {
                    changed.add(node.key());
                }
            }
            return new Changes(changed, oldDigests.keySet());
        }

        boolean invalidates(Edge edge) {
            return changed.contains(edge.target()) || removed.contains(edge.target());
        }
    }

    private record Inputs(Map<String, float[]> vectors, Map<String, String> digests, Changes changes) { }

    private final MatrixNeighbors matrix;
    private final SemanticSettings settings;

    NetworkPlan(MatrixNeighbors matrix, SemanticSettings settings) {
        this.matrix = matrix;
        this.settings = settings;
    }

    List<Edge> build(List<VectorNode> current, Map<String, float[]> vectors, List<VectorNode> previous,
            List<Edge> prior) {
        var courses = new ArrayList<VectorNode>();
        var sections = new ArrayList<VectorNode>();
        var sectionsByCourse = new LinkedHashMap<UUID, List<VectorNode>>();
        var digests = new HashMap<String, String>();
        for (var node : current) {
            digests.put(node.key(), node.digest());
            if (node.section() == null) {
                courses.add(node);
            } else {
                sections.add(node);
                sectionsByCourse.computeIfAbsent(node.course(), key -> new ArrayList<>()).add(node);
            }
        }

        var inputs = new Inputs(vectors, digests, Changes.between(current, previous));
        var priorByFamily = priorBySource(prior);
        var result = new ArrayList<Edge>();
        append(Family.COURSE, courses, priorByFamily.getOrDefault(Family.COURSE, Map.of()), inputs, result);
        var priorLocal = priorByFamily.getOrDefault(Family.SECTION_LOCAL, Map.of());
        for (var group : sectionsByCourse.values()) {
            append(Family.SECTION_LOCAL, group, priorLocal, inputs, result);
        }
        if (sectionsByCourse.size() > 1) {
            append(Family.SECTION_CROSS, sections, priorByFamily.getOrDefault(Family.SECTION_CROSS, Map.of()),
                    inputs, result);
        }
        return result;
    }

    private void append(Family family, List<VectorNode> nodes, Map<String, List<Edge>> prior,
            Inputs inputs, List<Edge> result) {
        if (nodes.size() < 2) {
            return;
        }
        int[] changed = new int[nodes.size()];
        int changedCount = 0;
        boolean[] refill = new boolean[nodes.size()];
        boolean recompute = false;
        for (int i = 0; i < nodes.size(); i++) {
            String key = nodes.get(i).key();
            boolean sourceChanged = inputs.changes().changed().contains(key);
            if (sourceChanged) {
                changed[changedCount++] = i;
            }
            // Losing any previous hit may promote an unchanged node outside the old top-K.
            refill[i] = sourceChanged || prior.getOrDefault(key, List.of()).stream()
                    .anyMatch(inputs.changes()::invalidates);
            recompute |= refill[i];
        }
        if (!recompute) {
            nodes.forEach(node -> result.addAll(prior.getOrDefault(node.key(), List.of())));
            return;
        }

        float[][] groupVectors = new float[nodes.size()][];
        var retained = new ArrayList<List<Neighbor>>(nodes.size());
        for (int i = 0; i < nodes.size(); i++) {
            var node = nodes.get(i);
            groupVectors[i] = inputs.vectors().get(node.digest());
            retained.add(refill[i] ? List.of() : retainedHits(prior.getOrDefault(node.key(), List.of()), inputs.digests()));
        }
        var neighbors = matrix.compute(nodes, groupVectors, Arrays.copyOf(changed, changedCount), refill, retained,
                limit(family), settings.threshold, family == Family.SECTION_CROSS);
        for (int i = 0; i < nodes.size(); i++) {
            String source = nodes.get(i).key();
            int rank = 0;
            for (var hit : neighbors.get(i)) {
                result.add(new Edge(family, source, hit.target(), ++rank, hit.similarity()));
            }
        }
    }

    private static List<Neighbor> retainedHits(List<Edge> edges, Map<String, String> digests) {
        return edges.stream()
                .map(edge -> new Neighbor(edge.target(), digests.get(edge.target()), edge.score()))
                .toList();
    }

    private int limit(Family family) {
        return switch (family) {
            case COURSE -> settings.courseK;
            case SECTION_LOCAL -> settings.localK;
            case SECTION_CROSS -> settings.crossK;
        };
    }

    private static Map<Family, Map<String, List<Edge>>> priorBySource(List<Edge> prior) {
        var indexed = new EnumMap<Family, Map<String, List<Edge>>>(Family.class);
        for (var edge : prior) {
            indexed.computeIfAbsent(edge.family(), family -> new HashMap<>())
                    .computeIfAbsent(edge.source(), source -> new ArrayList<>()).add(edge);
        }
        indexed.values().forEach(sources -> sources.values().forEach(edges ->
                edges.sort(Comparator.comparingInt(Edge::rank))));
        return indexed;
    }
}
