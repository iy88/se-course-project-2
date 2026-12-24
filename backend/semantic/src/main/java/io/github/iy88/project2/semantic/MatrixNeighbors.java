package io.github.iy88.project2.semantic;

import jakarta.annotation.PreDestroy;
import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collections;
import java.util.List;
import java.util.concurrent.ArrayBlockingQueue;
import java.util.concurrent.CancellationException;
import java.util.concurrent.ExecutionException;
import java.util.concurrent.Future;
import java.util.concurrent.RejectedExecutionException;
import java.util.concurrent.ThreadPoolExecutor;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.locks.ReentrantLock;
import java.util.function.Consumer;
import java.util.stream.IntStream;
import org.ejml.data.FMatrixRMaj;
import org.ejml.dense.row.CommonOps_FDRM;
import org.springframework.stereotype.Component;

@Component
final class MatrixNeighbors implements AutoCloseable {
    private final int blockSize;
    private final int threads;
    private final ThreadPoolExecutor workers;
    // One caller owns the bounded tile pipeline and its scratch buffers at a time.
    private final ReentrantLock admission = new ReentrantLock(true);

    MatrixNeighbors(SemanticSettings settings) {
        blockSize = settings.blockSize;
        threads = settings.computeThreads;
        workers = new ThreadPoolExecutor(threads, threads, 0, TimeUnit.SECONDS,
                new ArrayBlockingQueue<>(threads), Thread.ofPlatform().daemon().name("semantic-matrix-", 0).factory());
    }

    // Node key order is also the tie-break order. Retained edges refer to unchanged targets.
    List<List<Neighbor>> compute(List<VectorNode> nodes, float[][] vectors, int[] changed, boolean[] refill,
            List<List<Neighbor>> retained, int k, double threshold, boolean crossCourse) {
        return exclusive(() -> {
            if (nodes.size() < 2 || k < 1) {
                return Collections.nCopies(nodes.size(), List.of());
            }
            return rank(nodes, vectors, changed, refill, retained, k, threshold, crossCourse);
        });
    }

    @FunctionalInterface
    interface Products {
        void merge(int[] sources, int[] candidates, float[] scores);
    }

    void multiply(float[][] sources, float[][] candidates, Products products) {
        exclusive(() -> {
            int[] indices = IntStream.range(0, candidates.length).toArray();
            var targets = blocks(candidates, indices, 0, candidates.length);
            try (var work = new Multiplications(tile ->
                    products.merge(tile.left(), tile.right().indices(), tile.scores().data))) {
                for (int i = 0; i < sources.length; i += blockSize) {
                    int[] left = IntStream.range(i, Math.min(i + blockSize, sources.length)).toArray();
                    var rows = pack(sources, left);
                    for (var right : targets) {
                        work.add(left, rows, right, false);
                    }
                }
                work.finish();
            }
            return null;
        });
    }

    @FunctionalInterface
    private interface Computation<T> {
        T run() throws InterruptedException, ExecutionException;
    }

    private <T> T exclusive(Computation<T> computation) {
        try {
            admission.lockInterruptibly();
            try {
                if (workers.isShutdown()) {
                    throw new RejectedExecutionException("Semantic matrix workers are closed");
                }
                return computation.run();
            } finally {
                admission.unlock();
            }
        } catch (InterruptedException interrupted) {
            Thread.currentThread().interrupt();
            var failure = new CancellationException("Semantic matrix computation interrupted");
            failure.initCause(interrupted);
            throw failure;
        } catch (ExecutionException failure) {
            if (failure.getCause() instanceof RuntimeException runtime) {
                throw runtime;
            }
            if (failure.getCause() instanceof Error error) {
                throw error;
            }
            throw new IllegalStateException("Semantic matrix computation failed", failure.getCause());
        }
    }

    private List<List<Neighbor>> rank(List<VectorNode> nodes, float[][] vectors, int[] changed, boolean[] refill,
            List<List<Neighbor>> retained, int k, double threshold, boolean crossCourse)
            throws InterruptedException, ExecutionException {
        var rankings = new Rankings(nodes, changed, Math.min(k, nodes.size() - 1), threshold, crossCourse);
        var order = new int[vectors.length];
        int refills = 0;
        int stable = vectors.length;
        for (int i = 0; i < order.length; i++) {
            if (refill[i]) {
                order[refills++] = i;
            } else {
                order[--stable] = i;
            }
        }
        if (refills < order.length) {
            rankings.retain(retained, refill);
        }
        if (refills > 0) {
            rankBlocks(vectors, order, refills, rankings);
        }
        checkInterrupted();
        return rankings.results();
    }

    private void rankBlocks(float[][] vectors, int[] order, int refills, Rankings rankings)
            throws InterruptedException, ExecutionException {
        var refillBlocks = blocks(vectors, order, 0, refills);
        var stableBlocks = blocks(vectors, order, refills, order.length);
        try (var multiplications = new Multiplications(rankings::merge)) {
            for (int i = 0; i < refillBlocks.size(); i++) {
                var left = refillBlocks.get(i);
                var rows = pack(vectors, left.indices());
                // The symmetric refill pairs are consumed once; stable sources can only gain changed targets.
                for (int j = i; j < refillBlocks.size(); j++) {
                    multiplications.add(left.indices(), rows, refillBlocks.get(j), true);
                }
                for (var right : stableBlocks) {
                    multiplications.add(left.indices(), rows, right, false);
                }
            }
            multiplications.finish();
        }
    }

    private List<Block> blocks(float[][] vectors, int[] order, int start, int end) {
        var result = new ArrayList<Block>();
        for (int from = start; from < end; from += blockSize) {
            checkInterrupted();
            var indices = Arrays.copyOfRange(order, from, Math.min(from + blockSize, end));
            result.add(new Block(indices, CommonOps_FDRM.transpose(pack(vectors, indices), null)));
        }
        return result;
    }

    private static FMatrixRMaj pack(float[][] vectors, int[] indices) {
        int dimensions = vectors[0].length;
        var rows = new FMatrixRMaj(indices.length, dimensions);
        for (int row = 0; row < indices.length; row++) {
            System.arraycopy(vectors[indices[row]], 0, rows.data, row * dimensions, dimensions);
        }
        return rows;
    }

    private static void checkInterrupted() {
        if (Thread.currentThread().isInterrupted()) {
            throw new CancellationException("Semantic matrix computation interrupted");
        }
    }

    @Override
    @PreDestroy
    public void close() {
        workers.shutdownNow().forEach(task -> ((Future<?>) task).cancel(false));
    }

    private record Block(int[] indices, FMatrixRMaj transpose) { }

    private record Tile(int[] left, Block right, boolean refillTarget, FMatrixRMaj scores, Future<?> ready) { }

    private final class Multiplications implements AutoCloseable {
        private final Consumer<Tile> merge;
        private final ArrayDeque<Tile> pending = new ArrayDeque<>();

        Multiplications(Consumer<Tile> merge) {
            this.merge = merge;
        }

        void add(int[] left, FMatrixRMaj rows, Block right, boolean refillTarget)
                throws InterruptedException, ExecutionException {
            checkInterrupted();
            var scores = pending.size() == threads ? consume()
                    : new FMatrixRMaj(rows.numRows, right.indices().length);
            var ready = workers.submit(() -> {
                checkInterrupted();
                CommonOps_FDRM.mult(rows, right.transpose(), scores);
                checkInterrupted();
            });
            pending.addLast(new Tile(left, right, refillTarget, scores, ready));
        }

        private FMatrixRMaj consume() throws InterruptedException, ExecutionException {
            var tile = pending.getFirst();
            tile.ready().get();
            checkInterrupted();
            // Only the caller merges into the rankings. Workers write exclusively to their own score tile.
            merge.accept(tile);
            pending.removeFirst();
            return tile.scores();
        }

        void finish() throws InterruptedException, ExecutionException {
            while (!pending.isEmpty()) {
                consume();
            }
        }

        @Override
        public void close() {
            if (!pending.isEmpty()) {
                pending.forEach(tile -> tile.ready().cancel(true));
                workers.purge();
            }
        }
    }

    private static final class Rankings {
        private final VectorNode[] nodes;
        private final boolean[] changed;
        private final TopK[] best;
        private final double threshold;
        private final boolean crossCourse;
        Rankings(List<VectorNode> nodes, int[] changed, int k, double threshold, boolean crossCourse) {
            this.nodes = nodes.toArray(VectorNode[]::new);
            this.changed = new boolean[nodes.size()];
            for (int index : changed) {
                this.changed[index] = true;
            }
            best = IntStream.range(0, nodes.size()).mapToObj(i -> new TopK(k)).toArray(TopK[]::new);
            this.threshold = threshold;
            this.crossCourse = crossCourse;
        }

        void retain(List<List<Neighbor>> retained, boolean[] refill) {
            for (int i = 0; i < nodes.length; i++) {
                if (!refill[i]) {
                    retained.get(i).forEach(best[i]::offer);
                }
            }
        }

        void merge(Tile tile) {
            var left = tile.left();
            var right = tile.right().indices();
            var products = tile.scores().data;
            for (int row = 0; row < left.length; row++) {
                int source = left[row];
                int firstTarget = left == right ? row + 1 : 0;
                for (int column = firstTarget; column < right.length; column++) {
                    int target = right[column];
                    double score = Math.clamp(products[row * right.length + column], -1f, 1f);
                    if (score >= threshold && (!crossCourse || !nodes[source].course().equals(nodes[target].course()))) {
                        best[source].offer(nodes[target], score);
                        if (tile.refillTarget() || changed[source]) {
                            best[target].offer(nodes[source], score);
                        }
                    }
                }
            }
        }

        List<List<Neighbor>> results() {
            return Arrays.stream(best).map(TopK::results).toList();
        }
    }
}
