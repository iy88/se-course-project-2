package io.github.iy88.project2.search.query;

import io.lettuce.core.ScriptOutputType;
import io.lettuce.core.api.sync.RedisCommands;
import java.util.List;
import java.util.Objects;
import java.util.Optional;
import tools.jackson.databind.json.JsonMapper;

/**
 * Redis-backed shared ranking snapshot.
 *
 * <p>One fingerprint scope owns one immutable record key. The record stores the index revision and
 * generation together with the bounded ranking. A newer revision replaces the record; an equal
 * revision keeps the published generation unless a rollover publishes another generation. The
 * absolute TTL is applied only when a winning candidate is written, so reads and lost publication
 * races never extend the lifetime of a ranking.
 *
 * <p>Publishing and invalidation are single-key Lua operations. Publishing compares the candidate
 * version with the record inside the script, so concurrent publishers observe one winner even when
 * an older request arrives late. Invalidation compares the whole expected record before deleting,
 * so a stale page recheck cannot remove the snapshot that replaced it.
 *
 * <p>The fingerprint must be an opaque digest supplied by the caller; raw query text never enters
 * a key.
 */
public final class RedisSearchSnapshotStore implements SearchSnapshotStore {
    /** Agreed Top N bound shared by the keyword search contract. */
    public static final int MAX_ITEMS = 100;
    static final int TTL_SECONDS = 300;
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
    static final String INVALIDATE = """
            local current = redis.call('GET', KEYS[1])
            if not current then return 0 end
            if current ~= ARGV[1] then return 0 end
            return redis.call('DEL', KEYS[1])
            """;
    private static final String KEY_PREFIX = ":search:ranking:v2:";
    private static final JsonMapper JSON = JsonMapper.builder().build();
    private final RedisCommands<String, String> redis;
    private final String namespace;

    public RedisSearchSnapshotStore(RedisCommands<String, String> redis, String namespace) {
        this.redis = Objects.requireNonNull(redis, "redis");
        if (namespace == null || namespace.isBlank()) {
            throw new IllegalArgumentException("namespace is required");
        }
        this.namespace = namespace;
    }

    @Override
    public Optional<Snapshot> find(String fingerprint) {
        String key = key(fingerprint);
        try {
            String stored = redis.get(key);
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
    public void invalidate(String fingerprint, Snapshot expected) {
        String key = key(fingerprint);
        String encoded = encode(bounded(expected));
        try {
            redis.eval(INVALIDATE, ScriptOutputType.INTEGER, new String[] {key}, encoded);
        } catch (SearchExceptions.SearchUnavailable unavailable) {
            throw unavailable;
        } catch (RuntimeException unavailable) {
            throw new SearchExceptions.SearchUnavailable(unavailable);
        }
    }

    private String key(String fingerprint) {
        return namespace + KEY_PREFIX + "{" + fingerprint(fingerprint) + "}";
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
