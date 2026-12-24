package io.github.iy88.project2.semantic;

import io.github.iy88.project2.contracts.semantic.SemanticAccountPort;
import io.github.iy88.project2.contracts.semantic.SemanticCourseCatalogPort;
import io.github.iy88.project2.contracts.semantic.SemanticCourseCatalogPort.NodeKey;
import io.github.iy88.project2.contracts.semantic.SemanticLearningPort;
import io.github.iy88.project2.contracts.semantic.SemanticLearningPort.SectionVisit;
import io.github.iy88.project2.contracts.semantic.SemanticLearningPort.VisitCursor;
import io.github.iy88.project2.contracts.semantic.SemanticSourcePort;
import io.github.iy88.project2.semantic.async.PageResult;
import io.github.iy88.project2.semantic.async.PreparedPage;
import io.github.iy88.project2.semantic.async.SemanticDirty;
import io.github.iy88.project2.semantic.async.SemanticTaskType;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.UUID;
import java.util.function.Function;
import java.util.stream.Collectors;
import org.springframework.stereotype.Service;
import tools.jackson.databind.json.JsonMapper;

@Service
record PersonalProjection(SemanticLearningPort learning, SemanticAccountPort accounts,
        SemanticCourseCatalogPort catalog, SemanticSourcePort source, Corpora corpora,
        VectorIndex index, PersonalRecommendationQuery query, ProfileStore store, SemanticSettings settings,
        SemanticDirty dirty, JsonMapper json) {
    record Signal(SectionVisit visit, NodeKey key, String digest) { }
    record Window(String gen, long revision, VisitCursor cursor, List<Signal> signals) { }
    record Ranked(VectorNode node, double score) { }
    private static final Comparator<Signal> ORDER = Comparator.comparing((Signal s) -> s.visit().occurredAt())
            .thenComparing(s -> s.visit().visitId().toString());

    PreparedPage prepare(UUID account, String checkpoint) {
        String gen = source.currentGeneration();
        if (!eligible(account)) {
            return () -> clear(account);
        }
        var head = gen == null ? null : corpora.findById(gen).orElse(null);
        if (head == null) {
            return PageResult::complete;
        }
        var state = checkpoint == null ? new Window(gen, head.corpusRevision, null, List.of())
                : json.readValue(checkpoint, Window.class);
        if (!gen.equals(state.gen())) {
            return PageResult::discard;
        }
        var visits = learning.readRecentSectionVisits(account, state.cursor(), settings.scanSize);
        var signals = merge(state.signals(), validSignals(state, account, visits));
        if (more(visits, signals)) {
            var last = visits.getLast();
            var next = new Window(gen, state.revision(), new VisitCursor(last.occurredAt(), last.visitId()), signals);
            return () -> PageResult.next(json.writeValueAsString(next));
        }
        var board = score(state, account, signals);
        return () -> publish(state, account, board);
    }

    private boolean eligible(UUID account) {
        return accounts.eligibleAccounts(List.of(account)).contains(account);
    }

    private PageResult clear(UUID account) {
        store.clear(account);
        return PageResult.complete();
    }

    private PageResult publish(Window state, UUID account, ProfileStore.Publication board) {
        if (!eligible(account)) {
            return clear(account);
        }
        if (!state.gen().equals(source.currentGeneration())) {
            return PageResult.discard();
        }
        long current = corpora.findById(state.gen()).orElseThrow().corpusRevision;
        if (current > state.revision()) {
            dirty.mark(SemanticTaskType.PERSONAL, account.toString(), state.gen(), current);
        }
        if (board == null) {
            return clear(account);
        }
        store.publish(account, board);
        return PageResult.complete();
    }

    private List<Signal> validSignals(Window state, UUID account, List<SectionVisit> visits) {
        var courses = visits.stream().map(SectionVisit::courseId).distinct().toList();
        var nodes = index.byCourses(state.gen(), state.revision(), courses).stream()
                .filter(n -> n.section() != null && n.digest() != null)
                .collect(Collectors.toMap(VectorNode::key, Function.identity()));
        var permitted = catalog.readCurrent(account, courses).stream().collect(Collectors.toMap(
                SemanticCourseCatalogPort.CourseEntry::courseId, SemanticCourseCatalogPort.CourseEntry::contentId));
        var result = new ArrayList<Signal>();
        for (var visit : visits) {
            var node = nodes.get(VectorNode.key(visit.courseId(), visit.sectionId()));
            if (node != null && node.content().equals(permitted.get(node.course()))) {
                result.add(new Signal(visit, new NodeKey(node.course(), node.section(), node.content()), node.digest()));
            }
        }
        return result;
    }

    private long bucket(SectionVisit visit) {
        return Math.floorDiv(visit.occurredAt().getEpochSecond(), settings.bucket);
    }

    // The oldest retained bucket must be read to its beginning before truncating the window.
    private boolean more(List<SectionVisit> page, List<Signal> signals) {
        return page.size() == settings.scanSize && (signals.size() < settings.history
                || bucket(page.getLast()) >= bucket(signals.getFirst().visit()));
    }

    List<Signal> merge(List<Signal> previous, List<Signal> next) {
        record Bucket(UUID course, UUID section, long interval) { }
        Map<Bucket, Signal> first = new HashMap<>();
        java.util.stream.Stream.concat(previous.stream(), next.stream()).forEach(s -> first.merge(
                new Bucket(s.key().courseId(), s.key().sectionId(), bucket(s.visit())), s,
                java.util.function.BinaryOperator.minBy(ORDER)));
        var ordered = first.values().stream().sorted(ORDER).toList();
        return ordered.subList(Math.max(0, ordered.size() - settings.history), ordered.size());
    }

    private ProfileStore.Publication score(Window state, UUID account, List<Signal> signals) {
        if (signals.isEmpty()) {
            return null;
        }
        var data = index.load(signals.stream().map(Signal::digest).distinct().toList());
        var ema = VectorMath.replay(signals.stream().map(s -> data.get(s.digest())).toList(), settings.alpha);
        var unit = VectorMath.normalized(ema);
        if (unit == null) {
            return null;
        }
        var ranked = candidates(state, account, unit);
        var targets = index.load(ranked.stream().map(r -> r.node().digest()).toList());
        var items = new ArrayList<ProfileStore.Item>();
        for (var hit : ranked) {
            var node = hit.node();
            var best = signals.stream().max(Comparator.comparingDouble((Signal s) ->
                    VectorMath.cosine(targets.get(node.digest()), data.get(s.digest()))).thenComparing(ORDER))
                    .orElseThrow();
            items.add(new ProfileStore.Item(items.size() + 1, node.course(), node.content(), node.digest(),
                    hit.score(), best.key()));
        }
        String digest = VectorMath.digest("ema-v1:" + settings.alpha + ":" + signals);
        return new ProfileStore.Publication(state.gen(), state.revision(), digest, ema,
                signals.getLast().visit().occurredAt(), signals.stream().map(Signal::key).distinct().toList(), items);
    }

    private List<Ranked> candidates(Window state, UUID account, double[] unit) {
        String after = "";
        var best = new ArrayList<Ranked>();
        while (true) {
            var page = index.courses(state.gen(), state.revision(), after, settings.batch);
            if (page.isEmpty()) {
                return best;
            }
            var ids = page.stream().map(VectorNode::course).toList();
            var visited = learning.readVisitedCourseIds(account, ids);
            var current = catalog.readCurrent(account, ids).stream().collect(Collectors.toMap(
                    SemanticCourseCatalogPort.CourseEntry::courseId, SemanticCourseCatalogPort.CourseEntry::contentId));
            var nodes = page.stream().filter(n -> n.digest() != null && !visited.contains(n.course())
                    && n.content().equals(current.get(n.course()))).collect(Collectors.toMap(
                            VectorNode::key, Function.identity()));
            var keys = nodes.keySet().stream().sorted().toList();
            var neighbors = query.recommend(state.gen(), state.revision(), account, unit, keys);
            for (var hit : neighbors) {
                var node = nodes.get(hit.target());
                if (node != null && Objects.equals(node.digest(), hit.digest())) {
                    best.add(new Ranked(node, hit.similarity()));
                }
            }
            best.sort(Comparator.comparingDouble(Ranked::score).reversed().thenComparing(r -> r.node().key()));
            if (best.size() > settings.recommendK) {
                best.subList(settings.recommendK, best.size()).clear();
            }
            after = page.getLast().key();
        }
    }
}
