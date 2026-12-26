package io.github.iy88.project2.qa.generation;

import io.github.iy88.project2.core.async.outbox.OutboxRoute;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.util.ArrayList;
import java.util.List;
import java.util.Objects;
import java.util.UUID;

/**
 * Owns the registered QA generation and model task routes. Shard selection uses the canonical
 * UUID text, SHA-256 first four unsigned bytes, modulo the configured shard count.
 */
public final class QaGenerationTopology {
    public static final String TASK_EXCHANGE = "project2.task";
    public static final String EVENT_EXCHANGE = "project2.event";
    public static final String PRODUCER = "qa";
    public static final String SCHEMA_VERSION = "1";

    public static final String QA_GENERATION = "qa.generation";
    public static final String QA_DEADLINE = "qa.deadline";
    public static final String QA_TITLE = "qa.title";
    public static final String MODEL_QUERY_EMBEDDING = "model.query-embedding";
    public static final String MODEL_RERANK = "model.rerank";
    public static final String MODEL_GENERATE = "model.generate";
    public static final String MODEL_COMPLETED_QA = "model.completed.qa";
    public static final String QUESTION_ACCEPTED_STATISTICS = "qa.question-accepted.statistics";

    public static final List<String> MODEL_TASK_ROUTES = List.of(
            MODEL_QUERY_EMBEDDING, MODEL_RERANK, MODEL_GENERATE);
    public static final List<String> TASK_ROUTES = List.of(
            QA_GENERATION, QA_DEADLINE, QA_TITLE, MODEL_QUERY_EMBEDDING, MODEL_RERANK, MODEL_GENERATE,
            MODEL_COMPLETED_QA);

    public static final String QA_GENERATION_TYPE = "qa_generation";
    public static final String QA_DEADLINE_TYPE = "qa_deadline";
    public static final String QA_TITLE_TYPE = "qa_title";
    public static final String MODEL_TASK_TYPE = "qa_model_task";
    public static final String MODEL_COMPLETED_TYPE = "qa_model_completed";
    public static final String QUESTION_ACCEPTED_TYPE = "qa.question-accepted";

    private final int shardCount;

    public QaGenerationTopology(int shardCount) {
        if (shardCount < 1 || shardCount > 256) {
            throw new IllegalArgumentException("shardCount must be between 1 and 256");
        }
        this.shardCount = shardCount;
    }

    public int shardCount() {
        return shardCount;
    }

    public int shard(UUID businessId) {
        Objects.requireNonNull(businessId, "businessId");
        try {
            byte[] digest = MessageDigest.getInstance("SHA-256")
                    .digest(businessId.toString().getBytes(StandardCharsets.UTF_8));
            long value = ((long) (digest[0] & 0xff) << 24)
                    | ((long) (digest[1] & 0xff) << 16)
                    | ((long) (digest[2] & 0xff) << 8)
                    | (long) (digest[3] & 0xff);
            return (int) (value % shardCount);
        } catch (NoSuchAlgorithmException missing) {
            throw new IllegalStateException("SHA-256 is unavailable", missing);
        }
    }

    public String taskRoutingKey(String logicalRoute, UUID businessId) {
        requireLogicalRoute(logicalRoute);
        return logicalRoute + "." + shard(businessId);
    }

    public String eventRoutingKey(String logicalRoute, UUID businessId) {
        return taskRoutingKey(logicalRoute, businessId);
    }

    public String taskQueue(String logicalRoute, int shard) {
        requireLogicalRoute(logicalRoute);
        requireShard(shard);
        return TASK_EXCHANGE + "." + logicalRoute + "." + shard;
    }

    public String eventQueue(String logicalRoute, int shard) {
        requireLogicalRoute(logicalRoute);
        requireShard(shard);
        return EVENT_EXCHANGE + "." + logicalRoute + "." + shard;
    }

    public OutboxRoute taskRoute(String logicalRoute, UUID businessId) {
        return new OutboxRoute(TASK_EXCHANGE, taskRoutingKey(logicalRoute, businessId));
    }

    public List<OutboxRoute> taskRoutes(String logicalRoute) {
        requireLogicalRoute(logicalRoute);
        List<OutboxRoute> routes = new ArrayList<>(shardCount);
        for (int shard = 0; shard < shardCount; shard++) {
            routes.add(new OutboxRoute(TASK_EXCHANGE, logicalRoute + "." + shard));
        }
        return List.copyOf(routes);
    }

    public List<OutboxRoute> ownedTaskRoutes() {
        List<OutboxRoute> routes = new ArrayList<>();
        for (String logicalRoute : TASK_ROUTES) {
            routes.addAll(taskRoutes(logicalRoute));
        }
        return List.copyOf(routes);
    }

    public List<OutboxRoute> eventRoutes(String logicalRoute) {
        requireLogicalRoute(logicalRoute);
        List<OutboxRoute> routes = new ArrayList<>(shardCount);
        for (int shard = 0; shard < shardCount; shard++) {
            routes.add(new OutboxRoute(EVENT_EXCHANGE, logicalRoute + "." + shard));
        }
        return List.copyOf(routes);
    }

    public List<OutboxRoute> ownedEventRoutes() {
        return eventRoutes(QUESTION_ACCEPTED_STATISTICS);
    }

    public List<Binding> taskBindings() {
        List<Binding> bindings = new ArrayList<>();
        for (String logicalRoute : TASK_ROUTES) {
            for (int shard = 0; shard < shardCount; shard++) {
                bindings.add(new Binding(TASK_EXCHANGE, taskQueue(logicalRoute, shard),
                        logicalRoute + "." + shard));
            }
        }
        return List.copyOf(bindings);
    }

    public List<Binding> eventBindings() {
        List<Binding> bindings = new ArrayList<>();
        for (int shard = 0; shard < shardCount; shard++) {
            bindings.add(new Binding(EVENT_EXCHANGE,
                    eventQueue(QUESTION_ACCEPTED_STATISTICS, shard),
                    QUESTION_ACCEPTED_STATISTICS + "." + shard));
        }
        return List.copyOf(bindings);
    }

    public record Binding(String exchange, String queue, String routingKey) {
        public Binding {
            requireLogicalRoute(exchange);
            requireLogicalRoute(queue);
            requireLogicalRoute(routingKey);
        }
    }

    private void requireShard(int shard) {
        if (shard < 0 || shard >= shardCount) {
            throw new IllegalArgumentException("shard must be within the configured shard count");
        }
    }

    private static void requireLogicalRoute(String logicalRoute) {
        if (logicalRoute == null || logicalRoute.isBlank()) {
            throw new IllegalArgumentException("logicalRoute must not be blank");
        }
    }
}
