package io.github.iy88.project2.search.query;

import io.lettuce.core.ScriptOutputType;
import io.lettuce.core.api.sync.RedisCommands;
import java.time.Duration;
import java.util.List;
import java.util.Objects;
import java.util.Optional;
import java.util.UUID;
import java.util.concurrent.TimeUnit;
import tools.jackson.databind.json.JsonMapper;

/**
 * A single bounded ranking per opaque scope digest. Lua checks both version fields before renewing
 * a hit, and compares revisions on publication so a late writer cannot replace a newer revision.
 */
public final class RedisSearchSnapshotStore implements SearchSnapshotStore {
    static final int TTL_SECONDS = 300;
    static final int BUILD_LEASE_TTL_SECONDS = 300;
    static final long BUILD_WAIT_POLL_MILLIS = 25L;
    // The record starts with revision and generation so the script can compare versions atomically.
    static final String PUBLISH = """
            local function validRevision(value)
              return value ~= nil and string.match(value, '^%d+$') ~= nil
            end
            -- Compare decimal revisions as strings so values beyond double precision stay ordered.
            local function revisionLess(left, right)
              if #left ~= #right then return #left < #right end
              return left < right
            end
            local current = redis.call('GET', KEYS[1])
            if not current then
              redis.call('SET', KEYS[1], ARGV[1], 'EX', ARGV[2])
              return 'W' .. ARGV[1]
            end
            if current == ARGV[1] then return 'R' .. current end
            local revision, generation = string.match(current, '^(%d+)\\n([^\\n]*)\\n')
            if not validRevision(revision) or not validRevision(ARGV[3]) then return 'E' end
            if revisionLess(ARGV[3], revision)
                or (ARGV[3] == revision and generation == ARGV[4]) then
              return 'R' .. current
            end
            redis.call('SET', KEYS[1], ARGV[1], 'EX', ARGV[2])
            return 'W' .. ARGV[1]
            """;
    static final String FIND_AND_REFRESH = """
            local current = redis.call('GET', KEYS[1])
            if not current then return nil end
            local revision, generation = string.match(current, '^(%d+)\\n([^\\n]+)\\n')
            if not revision then return redis.error_reply('Malformed ranking version') end
            if revision ~= ARGV[1] or generation ~= ARGV[2] then return nil end
            redis.call('EXPIRE', KEYS[1], ARGV[3])
            return current
            """;
    static final String ACQUIRE_BUILD = """
            if redis.call('SET', KEYS[1], ARGV[1], 'NX', 'PX', ARGV[2]) then
              return 'A'
            end
            return 'B'
            """;
    static final String RELEASE_BUILD = """
            if redis.call('GET', KEYS[1]) == ARGV[1] then
              redis.call('DEL', KEYS[1])
              return 'R'
            end
            return 'N'
            """;
    static final String FAIL_BUILD = """
            if redis.call('GET', KEYS[1]) ~= ARGV[1] then return 'N' end
            redis.call('SET', KEYS[1], 'FAILED', 'PX', 2000)
            return 'R'
            """;
    static final String AWAIT_BUILD = """
            local current = redis.call('GET', KEYS[1])
            if current then
              local revision, generation = string.match(current, '^(%d+)\\n([^\\n]+)\\n')
              if not revision then return redis.error_reply('Malformed ranking version') end
              if revision == ARGV[1] and generation == ARGV[2] then
                redis.call('EXPIRE', KEYS[1], ARGV[3])
                return 'S' .. current
              end
            end
            local lease = redis.call('GET', KEYS[2])
            if lease == 'FAILED' then return 'E' end
            if lease then return 'W' end
            return 'F'
            """;
    private static final String KEY_PREFIX = ":search:ranking:v2:";
    private static final JsonMapper JSON = JsonMapper.builder().build();
    private final RedisCommands<String, String> redis;
    private final String namespace;
    private final Duration buildLeaseTtl;
    private final Duration buildWaitTimeout;
    private final Duration buildWaitPoll;

    public RedisSearchSnapshotStore(RedisCommands<String, String> redis, String namespace) {
        this(redis, namespace, Duration.ofSeconds(BUILD_LEASE_TTL_SECONDS),
                Duration.ofSeconds(BUILD_LEASE_TTL_SECONDS), Duration.ofMillis(BUILD_WAIT_POLL_MILLIS));
    }

    RedisSearchSnapshotStore(RedisCommands<String, String> redis, String namespace, Duration buildLeaseTtl,
            Duration buildWaitTimeout, Duration buildWaitPoll) {
        this.redis = Objects.requireNonNull(redis, "redis");
        if (namespace == null || namespace.isBlank()) {
            throw new IllegalArgumentException("namespace is required");
        }
        this.namespace = namespace;
        if (buildLeaseTtl == null || buildLeaseTtl.isNegative() || buildLeaseTtl.isZero()
                || buildWaitTimeout == null || buildWaitTimeout.isNegative() || buildWaitTimeout.isZero()
                || buildWaitPoll == null || buildWaitPoll.isNegative() || buildWaitPoll.isZero()) {
            throw new IllegalArgumentException("build lease and wait durations must be positive");
        }
        this.buildLeaseTtl = buildLeaseTtl;
        this.buildWaitTimeout = buildWaitTimeout;
        this.buildWaitPoll = buildWaitPoll;
    }

    @Override
    public Optional<Snapshot> findAndRefresh(String fingerprint, long revision, String generation) {
        String key = key(fingerprint);
        try {
            String stored = redis.eval(FIND_AND_REFRESH, ScriptOutputType.VALUE, new String[] {key},
                    Long.toString(revision), generation, Integer.toString(TTL_SECONDS));
            return stored == null ? Optional.empty() : Optional.of(decode(stored));
        } catch (SearchExceptions.SearchUnavailable unavailable) {
            throw unavailable;
        } catch (RuntimeException unavailable) {
            throw new SearchExceptions.SearchUnavailable(unavailable);
        }
    }

    @Override
    public Snapshot publish(String fingerprint, Snapshot candidate) {
        String key = key(fingerprint);
        Snapshot snapshot = bounded(candidate);
        try {
            String encoded = encode(snapshot);
            String outcome = redis.eval(PUBLISH, ScriptOutputType.VALUE, new String[] {key}, encoded,
                    Integer.toString(TTL_SECONDS), Long.toString(snapshot.revision()), snapshot.generation());
            if (outcome == null || outcome.isEmpty()) {
                throw new SearchExceptions.SearchUnavailable();
            }
            char kind = outcome.charAt(0);
            if (kind == 'R' || kind == 'W') {
                return decode(outcome.substring(1));
            }
            throw new SearchExceptions.SearchUnavailable();
        } catch (SearchExceptions.SearchUnavailable unavailable) {
            throw unavailable;
        } catch (RuntimeException unavailable) {
            throw new SearchExceptions.SearchUnavailable(unavailable);
        }
    }

    @Override
    public Optional<BuildLease> tryAcquireBuild(String fingerprint, long revision, String generation) {
        BuildLease lease = new BuildLease(fingerprint, revision, generation, UUID.randomUUID().toString());
        String leaseKey = leaseKey(fingerprint);
        try {
            String outcome = redis.eval(ACQUIRE_BUILD, ScriptOutputType.VALUE, new String[] {leaseKey}, lease.owner(),
                    Long.toString(buildLeaseTtl.toMillis()));
            if ("A".equals(outcome)) {
                return Optional.of(lease);
            }
            if ("B".equals(outcome)) {
                return Optional.empty();
            }
            throw new SearchExceptions.SearchUnavailable();
        } catch (SearchExceptions.SearchUnavailable unavailable) {
            throw unavailable;
        } catch (RuntimeException unavailable) {
            throw new SearchExceptions.SearchUnavailable(unavailable);
        }
    }

    @Override
    public Optional<Snapshot> awaitBuild(String fingerprint, long revision, String generation) {
        return awaitBuild(fingerprint, revision, generation, System.nanoTime() + buildWaitTimeout.toNanos());
    }

    @Override
    public Optional<Snapshot> awaitBuild(String fingerprint, long revision, String generation,
            long searchDeadlineNanos) {
        String key = key(fingerprint);
        String leaseKey = leaseKey(fingerprint);
        long deadline = System.nanoTime() + Math.min(buildWaitTimeout.toNanos(),
                searchDeadlineNanos - System.nanoTime());
        long pollNanos = buildWaitPoll.toNanos();
        try {
            while (true) {
                String outcome = redis.eval(AWAIT_BUILD, ScriptOutputType.VALUE, new String[] {key, leaseKey},
                        Long.toString(revision), generation, Integer.toString(TTL_SECONDS));
                if (outcome == null || outcome.isEmpty()) {
                    throw new SearchExceptions.SearchUnavailable();
                }
                char kind = outcome.charAt(0);
                if (kind == 'S') {
                    return Optional.of(decode(outcome.substring(1)));
                }
                if (kind == 'F') {
                    return Optional.empty();
                }
                if (kind != 'W') {
                    throw new SearchExceptions.SearchUnavailable();
                }
                long remaining = deadline - System.nanoTime();
                if (remaining <= 0) {
                    throw new SearchExceptions.RankingBuildTimeout();
                }
                TimeUnit.NANOSECONDS.sleep(Math.min(pollNanos, remaining));
            }
        } catch (SearchExceptions.SearchUnavailable unavailable) {
            throw unavailable;
        } catch (InterruptedException interrupted) {
            Thread.currentThread().interrupt();
            throw new SearchExceptions.SearchUnavailable(interrupted);
        } catch (RuntimeException unavailable) {
            throw new SearchExceptions.SearchUnavailable(unavailable);
        }
    }

    @Override
    public void failBuild(BuildLease lease) {
        redis.eval(FAIL_BUILD, ScriptOutputType.VALUE, new String[] {leaseKey(lease.fingerprint())}, lease.owner());
    }

    @Override
    public void releaseBuild(BuildLease lease) {
        if (lease == null) {
            throw new IllegalArgumentException("build lease is required");
        }
        String leaseKey = leaseKey(lease.fingerprint());
        try {
            redis.eval(RELEASE_BUILD, ScriptOutputType.VALUE, new String[] {leaseKey}, lease.owner());
        } catch (SearchExceptions.SearchUnavailable unavailable) {
            throw unavailable;
        } catch (RuntimeException unavailable) {
            throw new SearchExceptions.SearchUnavailable(unavailable);
        }
    }

    private String key(String fingerprint) {
        return namespace + KEY_PREFIX + "{" + fingerprint(fingerprint) + "}";
    }

    private String leaseKey(String fingerprint) {
        return key(fingerprint) + ":build";
    }

    private static String fingerprint(String fingerprint) {
        if (fingerprint == null || fingerprint.isBlank()) {
            throw new IllegalArgumentException("fingerprint is required");
        }
        if (fingerprint.indexOf('{') >= 0 || fingerprint.indexOf('}') >= 0) {
            throw new IllegalArgumentException("fingerprint must not contain hash-tag braces");
        }
        return fingerprint;
    }

    private static Snapshot bounded(Snapshot candidate) {
        if (candidate == null) {
            throw new IllegalArgumentException("snapshot candidate is required");
        }
        List<SearchCandidate> items = candidate.items();
        if (items.size() <= MAX_ITEMS) {
            return candidate;
        }
        return new Snapshot(items.subList(0, MAX_ITEMS), candidate.revision(), candidate.generation());
    }

    static String encode(Snapshot snapshot) {
        return snapshot.revision() + "\n" + snapshot.generation() + "\n"
                + JSON.writeValueAsString(snapshot.items());
    }

    static Snapshot decode(String stored) {
        if (stored == null) {
            throw new IllegalArgumentException("Stored ranking snapshot is missing");
        }
        int revisionEnd = stored.indexOf('\n');
        int generationEnd = revisionEnd < 0 ? -1 : stored.indexOf('\n', revisionEnd + 1);
        if (revisionEnd <= 0 || generationEnd <= revisionEnd + 1
                || generationEnd == stored.length() - 1) {
            throw new IllegalArgumentException("Stored ranking snapshot is malformed");
        }
        long revision;
        try {
            revision = Long.parseLong(stored.substring(0, revisionEnd));
        } catch (NumberFormatException invalid) {
            throw new IllegalArgumentException("Stored ranking snapshot has an invalid revision", invalid);
        }
        String generation = stored.substring(revisionEnd + 1, generationEnd);
        SearchCandidate[] items = JSON.readValue(stored.substring(generationEnd + 1), SearchCandidate[].class);
        if (items == null || items.length > MAX_ITEMS) {
            throw new IllegalArgumentException("Stored ranking snapshot is outside the ranking bound");
        }
        for (SearchCandidate item : items) {
            if (item == null) {
                throw new IllegalArgumentException("Stored ranking snapshot contains no candidate");
            }
        }
        return new Snapshot(List.of(items), revision, generation);
    }
}
