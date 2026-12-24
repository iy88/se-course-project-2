package io.github.iy88.project2.semantic;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.assertj.core.api.Assertions.within;

import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collections;
import java.util.Comparator;
import java.util.List;
import java.util.Locale;
import java.util.Random;
import java.util.UUID;
import java.util.concurrent.CancellationException;
import java.util.concurrent.Executors;
import java.util.concurrent.TimeUnit;
import java.util.stream.IntStream;
import org.junit.jupiter.api.Test;
import org.springframework.mock.env.MockEnvironment;

class MatrixNeighborsTest {
    @Test
    void filtersSameCourseAndSelfAndOrdersTiedClampedScores() {
        var nodes = nodes(5, 2);
        float v = .7071068f;
        float[][] vectors = {{v, v}, {v, v}, {v, v}, {-v, -v}, {0, 1}};
        try (var kernel = kernel(2, 2)) {
            var sameCourseAllowed = full(kernel, nodes, vectors, 2, 1, false);
            assertThat(sameCourseAllowed.getFirst()).containsExactly(
                    neighbor(nodes.get(1), 1), neighbor(nodes.get(2), 1));
            var crossCourse = full(kernel, nodes, vectors, 2, 1, true);
            assertThat(crossCourse.getFirst()).containsExactly(neighbor(nodes.get(2), 1));
            assertThat(crossCourse.get(2)).containsExactly(neighbor(nodes.get(0), 1), neighbor(nodes.get(1), 1));
            assertThat(crossCourse.get(3)).isEmpty();
            assertThat(full(kernel, nodes, vectors, 4, -1, false).getFirst().getLast())
                    .isEqualTo(neighbor(nodes.get(3), -1));
        }
    }

    @Test
    void incrementallyAddsIncomingEdgesAndRefillsDisplacedTopK() {
        var nodes = nodes(6, 1);
        float[][] before = {{0, 1}, {1, 0}, {.8f, .6f}, {0, 1}, {.6f, .8f}, {0, -1}};
        var after = before.clone();
        after[0] = new float[] {1, 0};
        try (var kernel = kernel(2, 2)) {
            var old = full(kernel, nodes, before, 2, .5, true);
            var refill = new boolean[] {true, false, false, true, true, false};
            var retained = IntStream.range(0, nodes.size())
                    .mapToObj(i -> refill[i] ? List.<Neighbor>of() : old.get(i))
                    .toList();
            var delta = kernel.compute(nodes, after, new int[] {0}, refill, retained, 2, .5, true);
            assertThat(delta).isEqualTo(full(kernel, nodes, after, 2, .5, true));
            assertThat(delta.get(1)).containsExactly(neighbor(nodes.get(0), 1), old.get(1).getFirst());
            assertThat(delta.get(3)).extracting(Neighbor::target)
                    .containsExactly(nodes.get(4).key(), nodes.get(2).key());
            assertThat(kernel.compute(nodes, after, new int[0], new boolean[nodes.size()], delta, 2, .5, true))
                    .isEqualTo(delta);
        }
    }

    @Test
    void sharedWorkersProduceStableResultsAndHandleInterruption() throws Exception {
        var nodes = nodes(37, 3);
        var vectors = vectors(nodes.size(), 31, 3);
        try (var kernel = kernel(5, 2);
                var callers = Executors.newVirtualThreadPerTaskExecutor()) {
            var first = callers.submit(() -> full(kernel, nodes, vectors, 5, .1, true));
            var second = callers.submit(() -> full(kernel, nodes, vectors, 5, .1, true));
            var expected = first.get(5, TimeUnit.SECONDS);
            assertThat(second.get(5, TimeUnit.SECONDS)).isEqualTo(expected);
            compareScalar(nodes, vectors, expected, 5, .1, 1);
            try {
                Thread.currentThread().interrupt();
                assertThatThrownBy(() -> full(kernel, nodes, vectors, 5, .1, true))
                        .isInstanceOf(CancellationException.class);
                assertThat(Thread.currentThread().isInterrupted()).isTrue();
            } finally {
                Thread.interrupted();
            }
            assertThat(full(kernel, nodes, vectors, 5, .1, true)).isEqualTo(expected);
        }
    }

    @Test
    void comparesFullRebuildAcrossConfigurations() {
        boolean benchmark = Boolean.getBoolean("semantic.matrix.benchmark");
        int sectionsPerCourse = benchmark ? 50 : 40;
        var nodes = nodes(benchmark ? 5000 : 120, sectionsPerCourse);
        var vectors = vectors(nodes.size(), benchmark ? 1024 : 64, sectionsPerCourse);
        int[] blockSizes = benchmark ? benchmarkValues("semantic.matrix.blockSizes", "128") : new int[] {32};
        int[] workerCounts = benchmark ? benchmarkValues("semantic.matrix.threads", "1,2") : new int[] {1, 2};
        List<List<Neighbor>> reference = null;
        for (int blockSize : blockSizes) {
            for (int workers : workerCounts) {
                var result = measuredFull(nodes, vectors, blockSize, workers, benchmark);
                if (reference == null) {
                    compareScalar(nodes, vectors, result, 20, .65, benchmark ? 157 : 1);
                    reference = result;
                } else {
                    assertThat(result).isEqualTo(reference);
                }
            }
        }
    }

    private static int[] benchmarkValues(String name, String defaults) {
        return Arrays.stream(System.getProperty(name, defaults).split(","))
                .map(String::strip).mapToInt(Integer::parseInt).toArray();
    }

    private static List<List<Neighbor>> measuredFull(List<VectorNode> nodes, float[][] vectors,
            int blockSize, int threads, boolean benchmark) {
        try (var kernel = kernel(blockSize, threads)) {
            if (benchmark) {
                full(kernel, nodes, vectors, 20, .65, true);
            }
            long started = System.nanoTime();
            var result = full(kernel, nodes, vectors, 20, .65, true);
            if (benchmark) {
                System.out.printf(Locale.ROOT, "%d nodes x %d dimensions, %d workers, block %d: %.3f s%n",
                        nodes.size(), vectors[0].length, threads, blockSize, (System.nanoTime() - started) / 1e9);
            }
            return result;
        }
    }

    private static void compareScalar(List<VectorNode> nodes, float[][] vectors, List<List<Neighbor>> actual,
            int k, double threshold, int step) {
        for (int source = 0; source < nodes.size(); source += step) {
            var expected = new ArrayList<Neighbor>();
            for (int target = 0; target < nodes.size(); target++) {
                if (nodes.get(source).course().equals(nodes.get(target).course())) {
                    continue;
                }
                float score = 0;
                for (int d = 0; d < vectors[source].length; d++) {
                    score += vectors[source][d] * vectors[target][d];
                }
                if (score >= threshold) {
                    expected.add(neighbor(nodes.get(target), Math.clamp(score, -1, 1)));
                }
            }
            expected.sort(Comparator.comparingDouble(Neighbor::similarity).reversed().thenComparing(Neighbor::target));
            var best = expected.subList(0, Math.min(k, expected.size()));
            var result = actual.get(source);
            assertThat(result).extracting(Neighbor::target).containsExactlyElementsOf(
                    best.stream().map(Neighbor::target).toList());
            for (int rank = 0; rank < best.size(); rank++) {
                assertThat(result.get(rank).similarity()).isCloseTo(best.get(rank).similarity(), within(2e-6));
            }
        }
    }

    private static List<List<Neighbor>> full(MatrixNeighbors kernel, List<VectorNode> nodes,
            float[][] vectors, int k, double threshold, boolean crossCourse) {
        var refill = new boolean[nodes.size()];
        Arrays.fill(refill, true);
        return kernel.compute(nodes, vectors, IntStream.range(0, nodes.size()).toArray(), refill,
                Collections.nCopies(nodes.size(), List.of()), k, threshold, crossCourse);
    }

    private static float[][] vectors(int count, int dimensions, int sectionsPerCourse) {
        var random = new Random(130);
        var vectors = new float[count][dimensions];
        for (int row = 0; row < count; row++) {
            double squareSum = 0;
            int group = (row % sectionsPerCourse + row / sectionsPerCourse + 2) % 10;
            var vector = vectors[row];
            for (int d = 0; d < dimensions; d++) {
                vector[d] = random.nextFloat() - .5f + (d % 10 == group ? 2 : 0);
                squareSum += (double) vector[d] * vector[d];
            }
            double norm = Math.sqrt(squareSum);
            for (int d = 0; d < dimensions; d++) {
                vector[d] /= (float) norm;
            }
        }
        return vectors;
    }

    private static List<VectorNode> nodes(int count, int sectionsPerCourse) {
        return IntStream.range(0, count)
                .mapToObj(i -> new VectorNode("n" + (1_000_000 + i), new UUID(0, i / sectionsPerCourse),
                        null, 1, null, null, "d" + i))
                .toList();
    }

    private static Neighbor neighbor(VectorNode target, double score) {
        return new Neighbor(target.key(), target.digest(), score);
    }

    private static MatrixNeighbors kernel(int blockSize, int threads) {
        return new MatrixNeighbors(new SemanticSettings(new MockEnvironment()
                .withProperty("SEMANTIC_NETWORK_BLOCK_SIZE", String.valueOf(blockSize))
                .withProperty("SEMANTIC_NETWORK_COMPUTE_THREADS", String.valueOf(threads))));
    }
}
