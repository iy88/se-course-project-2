package io.github.iy88.project2.semantic;

import io.github.iy88.project2.semantic.NetworkBuildStore.Row;
import io.github.iy88.project2.semantic.NetworkPlan.Edge;
import io.github.iy88.project2.semantic.NetworkPlan.Family;
import java.util.ArrayList;
import java.util.List;

/** Accumulates one source page across all candidate pages of the same revision. */
final class NetworkPage {
    private final List<Row> sources;
    private final float[][] vectors;
    private final double threshold;
    private final TopK[] local;
    private final TopK[] cross;

    NetworkPage(List<Row> sources, SemanticSettings settings) {
        this.sources = sources;
        vectors = sources.stream().map(Row::vector).toArray(float[][]::new);
        threshold = settings.threshold;
        local = new TopK[sources.size()];
        cross = new TopK[sources.size()];
        for (int i = 0; i < sources.size(); i++) {
            if (sources.get(i).node().section() == null) {
                local[i] = new TopK(settings.courseK);
            } else {
                local[i] = new TopK(settings.localK);
                cross[i] = new TopK(settings.crossK);
            }
        }
    }

    void merge(MatrixNeighbors matrix, List<Row> candidates) {
        var targets = candidates.stream().map(Row::node).toArray(VectorNode[]::new);
        var right = candidates.stream().map(Row::vector).toArray(float[][]::new);
        matrix.multiply(vectors, right, (rows, columns, scores) -> {
            int offset = 0;
            for (int i : rows) {
                for (int j : columns) {
                    double score = Math.clamp(scores[offset++], -1f, 1f);
                    if (score >= threshold) {
                        offer(i, targets[j], score);
                    }
                }
            }
        });
    }

    private void offer(int i, VectorNode target, double score) {
        var source = sources.get(i).node();
        if ((source.section() == null) != (target.section() == null) || source.key().equals(target.key())) {
            return;
        }
        var best = source.section() == null || source.course().equals(target.course()) ? local[i] : cross[i];
        best.offer(target, score);
    }

    List<Edge> edges() {
        var result = new ArrayList<Edge>();
        for (int i = 0; i < sources.size(); i++) {
            String key = sources.get(i).node().key();
            if (cross[i] == null) {
                append(result, Family.COURSE, key, local[i]);
            } else {
                append(result, Family.SECTION_LOCAL, key, local[i]);
                append(result, Family.SECTION_CROSS, key, cross[i]);
            }
        }
        return result;
    }

    private static void append(List<Edge> result, Family family, String source, TopK best) {
        int rank = 0;
        for (var hit : best.results()) {
            result.add(new Edge(family, source, hit.target(), ++rank, hit.similarity()));
        }
    }
}
