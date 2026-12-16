package io.github.iy88.project2.search.domain;

import java.util.ArrayList;
import java.util.Comparator;
import java.util.HashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.function.Function;

/** Rank-only fusion so a slice-rich course cannot accumulate raw BM25 or vector scores. */
public final class ReciprocalRankFusion {
    public static final int DEFAULT_K = 60;

    private ReciprocalRankFusion() {
    }

    public static <T> List<Fused<T>> fuse(List<List<T>> rankedLists, Function<T, String> key,
            Comparator<T> tieBreak, int k) {
        if (k < 1) {
            throw new IllegalArgumentException("RRF k must be positive");
        }
        Map<String, Accumulator<T>> accumulators = new HashMap<>();
        for (int listIndex = 0; listIndex < rankedLists.size(); listIndex++) {
            int currentList = listIndex;
            Set<String> seen = new LinkedHashSet<>();
            List<T> list = rankedLists.get(listIndex);
            for (int position = 0; position < list.size(); position++) {
                T item = list.get(position);
                String itemKey = key.apply(item);
                if (!seen.add(itemKey)) {
                    continue;
                }
                int rank = position + 1;
                var accumulator = accumulators.computeIfAbsent(itemKey,
                        ignored -> new Accumulator<>(item, currentList, rank));
                accumulator.item = accumulator.better(item, currentList, rank);
                accumulator.score += 1.0 / (k + rank);
            }
        }
        List<Fused<T>> result = new ArrayList<>();
        for (var accumulator : accumulators.values()) {
            result.add(new Fused<>(accumulator.item, accumulator.score));
        }
        result.sort(Comparator.comparingDouble(Fused<T>::score).reversed()
                .thenComparing(Fused::item, tieBreak));
        return result;
    }

    private static final class Accumulator<T> {
        private T item;
        private int listIndex;
        private int rank;
        private double score;

        private Accumulator(T item, int listIndex, int rank) {
            this.item = item;
            this.listIndex = listIndex;
            this.rank = rank;
        }

        private T better(T candidate, int candidateList, int candidateRank) {
            if (candidateList < listIndex || candidateList == listIndex && candidateRank < rank) {
                listIndex = candidateList;
                rank = candidateRank;
                return candidate;
            }
            return item;
        }
    }

    public record Fused<T>(T item, double score) { }
}
