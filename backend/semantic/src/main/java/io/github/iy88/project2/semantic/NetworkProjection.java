package io.github.iy88.project2.semantic;

import io.github.iy88.project2.contracts.semantic.SemanticSourcePort;
import io.github.iy88.project2.semantic.NetworkPlan.Edge;
import io.github.iy88.project2.semantic.async.PageResult;
import io.github.iy88.project2.semantic.async.PreparedPage;
import java.util.List;
import java.util.UUID;
import org.springframework.stereotype.Service;
import tools.jackson.databind.json.JsonMapper;

@Service
record NetworkProjection(Corpora corpora, SemanticSettings settings, SemanticSourcePort source,
        JsonMapper json, NetworkBuildStore store, MatrixNeighbors matrix) {
    record Progress(long revision, String after, double threshold, int courseK, int localK, int crossK,
            int sourceCap) { }

    PreparedPage prepare(String gen, long revision, UUID batch, String checkpoint, int pageAttempt) {
        if (!gen.equals(source.currentGeneration())) {
            return PageResult::complete;
        }
        if (checkpoint == null && pageAttempt == 1) {
            var snapshot = store.load(gen, revision);
            if (snapshot.isPresent()) {
                var data = snapshot.get();
                var edges = new NetworkPlan(matrix, settings).build(data.current(), data.vectors(),
                        data.previous(), data.prior());
                return staged(gen, revision, batch, edges, null);
            }
        }
        var progress = checkpoint == null ? progress(revision, "", NetworkBuildStore.MAX_PAGE_SIZE)
                : json.readValue(checkpoint, Progress.class);
        if (progress.sourceCap() < 1 || progress.sourceCap() > NetworkBuildStore.MAX_PAGE_SIZE
                || !progress.equals(progress(revision, progress.after(), progress.sourceCap()))) {
            return PageResult::discard;
        }
        return paged(gen, revision, batch, progress, pageAttempt);
    }

    private PreparedPage paged(String gen, long revision, UUID batch, Progress progress, int pageAttempt) {
        int limit = store.pageSize(gen, revision);
        int cap = progress.sourceCap();
        if (pageAttempt > 1) {
            // A snapshot can fit in memory yet exceed the execution deadline. Shrink only the source work.
            cap = Math.min(settings.blockSize, Math.min(limit, cap));
            for (int retry = 1; retry < pageAttempt && cap > 1; retry++) {
                cap /= 2;
            }
        }
        int sourceSize = Math.min(limit, cap);
        var sources = store.page(gen, revision, progress.after(), sourceSize);
        var page = new NetworkPage(sources, settings);
        String cursor = "";
        while (!sources.isEmpty()) {
            var candidates = sourceSize == limit && cursor.equals(progress.after())
                    ? sources : store.page(gen, revision, cursor, limit);
            if (candidates.isEmpty()) {
                break;
            }
            page.merge(matrix, candidates);
            if (candidates.size() < limit) {
                break;
            }
            cursor = candidates.getLast().node().key();
        }
        var next = sources.size() == sourceSize
                ? progress(revision, sources.getLast().node().key(), cap) : null;
        return staged(gen, revision, batch, page.edges(), next);
    }

    private PreparedPage staged(String gen, long revision, UUID batch, List<Edge> edges, Progress next) {
        return () -> {
            if (!gen.equals(source.currentGeneration())) {
                return PageResult.complete();
            }
            store.write(batch, edges);
            if (next != null) {
                return PageResult.next(json.writeValueAsString(next));
            }
            corpora.lock(gen).publish(batch, revision, settings, NetworkBuildStore.ALGORITHM);
            return PageResult.complete();
        };
    }

    private Progress progress(long revision, String key, int sourceCap) {
        return new Progress(revision, key, settings.threshold, settings.courseK, settings.localK,
                settings.crossK, sourceCap);
    }
}
