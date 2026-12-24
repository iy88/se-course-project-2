package io.github.iy88.project2.semantic;

import java.util.Arrays;
import java.util.List;

/** Keeps only winning keys and scores. No reference to a candidate vector survives a page. */
final class TopK {
    private final Neighbor[] hits;
    private int size;

    TopK(int k) {
        hits = new Neighbor[k];
    }

    void offer(VectorNode node, double score) {
        if (size < hits.length || precedes(node.key(), score, hits[size - 1])) {
            insert(new Neighbor(node.key(), node.digest(), score));
        }
    }

    void offer(Neighbor hit) {
        if (size < hits.length || precedes(hit.target(), hit.similarity(), hits[size - 1])) {
            insert(hit);
        }
    }

    private void insert(Neighbor hit) {
        int position = Math.min(size, hits.length - 1);
        while (position > 0 && precedes(hit.target(), hit.similarity(), hits[position - 1])) {
            hits[position] = hits[position - 1];
            position--;
        }
        hits[position] = hit;
        size = Math.min(size + 1, hits.length);
    }

    private static boolean precedes(String key, double score, Neighbor other) {
        return score > other.similarity() || (score == other.similarity() && key.compareTo(other.target()) < 0);
    }

    List<Neighbor> results() {
        return List.of(Arrays.copyOf(hits, size));
    }
}
