package io.github.iy88.project2.semantic;

import io.github.iy88.project2.semantic.async.SemanticTaskType;
import java.time.Duration;
import java.util.EnumMap;
import org.springframework.core.env.Environment;
import org.springframework.stereotype.Component;

@Component
public final class SemanticSettings {
    private final EnumMap<SemanticTaskType, Duration> windows = new EnumMap<>(SemanticTaskType.class);
    private final EnumMap<SemanticTaskType, Duration> deadlines = new EnumMap<>(SemanticTaskType.class);
    private final Environment env;
    final double alpha;
    final double threshold;
    final int history, bucket, courseK, localK, crossK, recommendK, cacheTtl, batch, timeoutMs, scanSize;
    final int computeThreads, blockSize, networkMemoryMb;
    final int cacheKeys, cacheBytes, retentionDays;
    private final int concurrency, attempts, mqConnectionTimeoutMs;
    private final Duration executionLimit, taskLimit;

    public SemanticSettings(Environment env) {
        this.env = env;
        alpha = fraction("EMA_ALPHA", 0.2);
        threshold = fraction("MIN_COSINE", 0.65);
        history = limit("HISTORY_LIMIT", 100, 1000);
        bucket = limit("VISIT_BUCKET_SECONDS", 1800, 86400);
        courseK = limit("COURSE_K", 10, 64);
        localK = limit("LOCAL_K", 5, 64);
        crossK = limit("CROSS_K", 5, 64);
        recommendK = limit("RECOMMEND_K", 20, 20);
        retentionDays = limit("RETENTION_DAYS", 7, 365);
        cacheTtl = limit("QUERY_CACHE_TTL_SECONDS", 3600, 86400);
        cacheKeys = limit("QUERY_CACHE_MAX_KEYS", 10000, 1000000);
        cacheBytes = limit("QUERY_CACHE_MAX_BYTES", 67108864, 1073741824);
        batch = limit("QUERY_BATCH_SIZE", 64, 512);
        computeThreads = limit("NETWORK_COMPUTE_THREADS", 2, 8);
        blockSize = limit("NETWORK_BLOCK_SIZE", 128, 512);
        networkMemoryMb = limit("NETWORK_MEMORY_MB", 512, 1024);
        timeoutMs = limit("STATEMENT_TIMEOUT_MS", 10000, 120000);
        scanSize = limit("LEARNER_SCAN_PAGE_SIZE", 100, 500);
        concurrency = limit("WORKER_CONCURRENCY", 1, 4);
        mqConnectionTimeoutMs = limit("MQ_CONNECTION_TIMEOUT_MS", 3000, Integer.MAX_VALUE);
        attempts = limit("EXECUTION_MAX_ATTEMPTS", 4, 16);
        executionLimit = seconds("EXECUTION_ATTEMPT_TIMEOUT_SECONDS", 120);
        taskLimit = seconds("TASK_TIMEOUT_SECONDS", 3600);
        if (executionLimit.compareTo(taskLimit) > 0 || timeoutMs >= executionLimit.toMillis()) {
            throw new IllegalArgumentException("Require statement timeout < execution limit <= semantic task limit");
        }
        window(SemanticTaskType.VECTOR, 120, 600);
        window(SemanticTaskType.NETWORK, 600, 1800);
        window(SemanticTaskType.PERSONAL, 300, 900);
        window(SemanticTaskType.CORPUS, 900, 3600);
    }

    private void window(SemanticTaskType type, int quiet, int hard) {
        windows.put(type, seconds(type + "_WINDOW_SECONDS", quiet));
        deadlines.put(type, seconds(type + "_MAX_WAIT_SECONDS", hard));
        if (window(type).compareTo(maxWait(type)) > 0) {
            throw new IllegalArgumentException("Semantic window exceeds maximum wait for " + type);
        }
    }

    private double fraction(String name, double fallback) {
        double value = env.getProperty("SEMANTIC_" + name, Double.class, fallback);
        if (!(value > 0 && value <= 1)) {
            throw new IllegalArgumentException(name + " must be in (0,1]");
        }
        return value;
    }

    private Duration seconds(String name, int fallback) {
        return Duration.ofSeconds(limit(name, fallback, 86400));
    }

    private int limit(String name, int fallback, int maximum) {
        int value = env.getProperty("SEMANTIC_" + name, Integer.class, fallback);
        if (value < 1 || value > maximum) {
            throw new IllegalArgumentException("Invalid SEMANTIC_" + name);
        }
        return value;
    }

    public Duration window(SemanticTaskType type) { return windows.get(type); }
    public Duration maxWait(SemanticTaskType type) { return deadlines.get(type); }
    public Duration executionAttemptTimeout() { return executionLimit; }
    public Duration taskTimeout() { return taskLimit; }
    public int executionMaxAttempts() { return attempts; }
    public int mqConnectionTimeoutMs() { return mqConnectionTimeoutMs; }
    public int workerConcurrency() { return concurrency; }
}
