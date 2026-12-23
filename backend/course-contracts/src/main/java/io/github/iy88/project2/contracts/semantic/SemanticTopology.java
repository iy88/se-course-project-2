package io.github.iy88.project2.contracts.semantic;

import io.github.iy88.project2.core.async.outbox.OutboxRoute;

import java.util.ArrayList;
import java.util.List;

public final class SemanticTopology {
    public static final String EVENT_EXCHANGE = "project2.event";
    public static final String TASK_EXCHANGE = "project2.task";
    public static final String EVENT_QUEUE = "project2.event.semantic";
    public static final String DEAD_EXCHANGE = "project2.dead";
    public static final String DEAD_QUEUE = "project2.dead.semantic";
    public static final String DEAD_ROUTE = "semantic.failed";
    public static final String COURSE_CHANGED = "semantic.course.changed";
    public static final String LEARNING_CONFIRMED = "semantic.learning.confirmed";
    public static final String GENERATION_CHANGED = "semantic.generation.changed";
    public static final String ACCOUNT_INVALIDATED = "semantic.account.invalidated";
    public static final List<String> EVENTS = List.of(COURSE_CHANGED, LEARNING_CONFIRMED,
            GENERATION_CHANGED, ACCOUNT_INVALIDATED);
    public static final String VECTOR = "semantic.vector.project";
    public static final String NETWORK = "semantic.network.refresh";
    public static final String PERSONAL = "semantic.personal.refresh";
    public static final String CORPUS = "semantic.corpus.recommend.refresh";
    public static final List<String> TASKS = List.of(VECTOR, NETWORK, PERSONAL, CORPUS);

    // Sharding is part of the wire protocol, independent of worker concurrency.
    public static final int SHARDS = 4;

    private SemanticTopology() { }

    public static String taskQueue(int shard) {
        return "project2.task.semantic." + shard;
    }

    public static int shard(String scopeKey) {
        return Math.floorMod(scopeKey.hashCode(), SHARDS);
    }

    public static String taskKey(String route, int shard) {
        return route + "." + shard;
    }

    public static List<OutboxRoute> outboxRoutes() {
        var routes = new ArrayList<OutboxRoute>();
        EVENTS.forEach(event -> routes.add(new OutboxRoute(EVENT_EXCHANGE, event)));
        for (int shard = 0; shard < SHARDS; shard++) {
            for (String task : TASKS) {
                routes.add(new OutboxRoute(TASK_EXCHANGE, taskKey(task, shard)));
            }
        }
        routes.add(new OutboxRoute(DEAD_EXCHANGE, DEAD_ROUTE));
        return List.copyOf(routes);
    }
}
