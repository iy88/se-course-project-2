package io.github.iy88.project2.search.query;

import io.lettuce.core.ScriptOutputType;
import io.lettuce.core.api.sync.RedisCommands;
import java.util.List;
import java.util.Objects;
import java.util.Optional;
import java.util.UUID;
import tools.jackson.databind.json.JsonMapper;

/**
 * Redis-backed shared ranking snapshot.
 *
 * <p>Each fingerprint scope owns two keys in one cluster slot: a {@code :latest} pointer holding
 * the winning {@code searchId}, and one immutable record per {@code searchId}. The record stores the
 * index revision and generation together with the bounded ranking. Records of superseded
 * publications are left untouched, so old ids remain readable until their original absolute TTL
 * expires but can never displace a newer ranking.
 *
 * <p>Publishing reads the pointer and the pointed-to record, decides the winner, then applies the
 * write through a Lua compare-and-set that rechecks both values. Concurrent publishers therefore
 * observe one winner: the first publication for a scope, the highest revision, or a refreshed
 * generation for the same revision. A lost record is rebuilt by the next first search instead of
 * being served as an empty page.
 *
 * <p>The fingerprint must be an opaque digest supplied by the caller; raw query text never enters
 * a key.
 */
public final class RedisSearchSnapshotStore implements SearchSnapshotStore {
    /** Agreed Top N bound shared by the keyword search contract. */
    public static final int MAX_ITEMS = 100;
    static final int TTL_SECONDS = 300;
    static final String NIL = "\u0000";
    static final String PUBLISH = """
            local nilValue = '\\0'
            local latest = redis.call('GET', KEYS[1])
            if not latest then latest = nilValue end
            if latest ~= ARGV[1] then return 'X' end
            local current = redis.call('GET', KEYS[3])
            if not current then current = nilValue end
            if current ~= ARGV[2] then return 'X' end
            if KEYS[2] ~= KEYS[3] then
              local candidate = redis.call('GET', KEYS[2])
              if not candidate then candidate = nilValue end
              if candidate ~= ARGV[3] then return 'X' end
            end
            if ARGV[4] == 'return' then
              return 'R' .. current
            end
            if ARGV[4] == 'restore' then
              redis.call('SET', KEYS[1], ARGV[7], 'EX', ARGV[6])
              return 'R' .. ARGV[3]
            end
            redis.call('SET', KEYS[2], ARGV[5], 'EX', ARGV[6])
            redis.call('SET', KEYS[1], ARGV[7], 'EX', ARGV[6])
            return 'W' .. ARGV[5]
            """;
    static final String INVALIDATE = """
            local removed = 0
            local latest = redis.call('GET', KEYS[1])
            if latest and latest == ARGV[1] then
              removed = removed + redis.call('DEL', KEYS[1])
            end
            removed = removed + redis.call('DEL', KEYS[2])
            return removed
            """;
    private static final int PUBLISH_ATTEMPTS = 5;
    private static final String KEY_PREFIX = ":search:ranking:v1:";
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
        String latestKey = latestKey(fingerprint);
        try {
            String latest = redis.get(latestKey);
            if (latest == null) {
                return Optional.empty();
            }
            UUID searchId = parseId(latest);
            String stored = redis.get(recordKey(fingerprint, searchId));
            if (stored == null) {
                return Optional.empty();
            }
            Snapshot snapshot = decode(stored);
            if (!snapshot.searchId().equals(searchId)) {
                throw new IllegalArgumentException("Stored latest pointer does not match its record");
            }
            return Optional.of(snapshot);
        } catch (RuntimeException unavailable) {
            throw new SearchExceptions.SearchUnavailable(unavailable);
        }
    }

    @Override
    public Optional<Snapshot> findById(String fingerprint, UUID searchId) {
        String key = recordKey(fingerprint, searchId);
        try {
            String stored = redis.get(key);
            if (stored == null) {
                return Optional.empty();
            }
            Snapshot snapshot = decode(stored);
            if (!snapshot.searchId().equals(searchId)) {
                throw new IllegalArgumentException("Stored snapshot does not match its key");
            }
            return Optional.of(snapshot);
        } catch (RuntimeException unavailable) {
            throw new SearchExceptions.SearchUnavailable(unavailable);
        }
    }

    @Override
    public Snapshot publish(String fingerprint, Snapshot candidate) {
        String latestKey = latestKey(fingerprint);
        Snapshot snapshot = bounded(candidate);
        String candidateKey = recordKey(fingerprint, snapshot.searchId());
        try {
            String encoded = encode(snapshot);
            for (int attempt = 0; attempt < PUBLISH_ATTEMPTS; attempt++) {
                String latest = redis.get(latestKey);
                String currentKey = candidateKey;
                String currentValue;
                if (latest == null) {
                    currentValue = redis.get(candidateKey);
                } else {
                    currentKey = recordKey(fingerprint, parseId(latest));
                    currentValue = redis.get(currentKey);
                }
                String candidateValue = currentKey.equals(candidateKey) ? currentValue
                        : redis.get(candidateKey);
                Snapshot current = latest != null && currentValue != null ? decode(currentValue) : null;
                Snapshot existingCandidate = candidateValue == null ? null : decode(candidateValue);
                String action = action(snapshot, current, existingCandidate);
                String outcome = redis.eval(PUBLISH, ScriptOutputType.VALUE,
                        new String[] {latestKey, candidateKey, currentKey},
                        nil(latest), nil(currentValue), nil(candidateValue), action, encoded,
                        Integer.toString(TTL_SECONDS), snapshot.searchId().toString());
                if (outcome == null || outcome.isEmpty()) {
                    throw new SearchExceptions.SearchUnavailable();
                }
                char kind = outcome.charAt(0);
                if (kind == 'X') {
                    continue;
                }
                if (kind == 'R' || kind == 'W') {
                    return decode(outcome.substring(1));
                }
                throw new SearchExceptions.SearchUnavailable();
            }
        } catch (RuntimeException unavailable) {
            throw new SearchExceptions.SearchUnavailable(unavailable);
        }
        throw new SearchExceptions.SearchUnavailable();
    }

    @Override
    public void invalidate(String fingerprint, UUID searchId) {
        String latestKey = latestKey(fingerprint);
        String recordKey = recordKey(fingerprint, searchId);
        try {
            redis.eval(INVALIDATE, ScriptOutputType.INTEGER, new String[] {latestKey, recordKey},
                    searchId.toString());
        } catch (RuntimeException unavailable) {
            throw new SearchExceptions.SearchUnavailable(unavailable);
        }
    }

    private static String action(Snapshot candidate, Snapshot current, Snapshot existingCandidate) {
        if (current != null) {
            boolean currentWins = candidate.revision() < current.revision()
                    || (candidate.revision() == current.revision()
                            && candidate.generation().equals(current.generation()));
            return currentWins ? "return" : "write";
        }
        if (existingCandidate != null) {
            boolean existingWins = existingCandidate.revision() > candidate.revision()
                    || (existingCandidate.revision() == candidate.revision()
                            && existingCandidate.generation().equals(candidate.generation()));
            return existingWins ? "restore" : "write";
        }
        return "write";
    }

    private String latestKey(String fingerprint) {
        return namespace + KEY_PREFIX + "{" + fingerprint(fingerprint) + "}:latest";
    }

    private String recordKey(String fingerprint, UUID searchId) {
        if (searchId == null) {
            throw new IllegalArgumentException("searchId is required");
        }
        return namespace + KEY_PREFIX + "{" + fingerprint(fingerprint) + "}:" + searchId;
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

    private static String nil(String value) {
        return value == null ? NIL : value;
    }

    private static Snapshot bounded(Snapshot candidate) {
        if (candidate == null) {
            throw new IllegalArgumentException("snapshot candidate is required");
        }
        List<SearchCandidate> items = candidate.items();
        if (items.size() <= MAX_ITEMS) {
            return candidate;
        }
        return new Snapshot(candidate.searchId(), items.subList(0, MAX_ITEMS), candidate.revision(),
                candidate.generation());
    }

    static String encode(Snapshot snapshot) {
        return snapshot.searchId() + "\n" + snapshot.revision() + "\n" + snapshot.generation() + "\n"
                + JSON.writeValueAsString(snapshot.items());
    }

    static Snapshot decode(String stored) {
        if (stored == null) {
            throw new IllegalArgumentException("Stored ranking snapshot is missing");
        }
        int idEnd = stored.indexOf('\n');
        int revisionEnd = idEnd < 0 ? -1 : stored.indexOf('\n', idEnd + 1);
        int generationEnd = revisionEnd < 0 ? -1 : stored.indexOf('\n', revisionEnd + 1);
        if (idEnd <= 0 || revisionEnd <= idEnd + 1 || generationEnd <= revisionEnd + 1
                || generationEnd == stored.length() - 1) {
            throw new IllegalArgumentException("Stored ranking snapshot is malformed");
        }
        UUID searchId;
        long revision;
        try {
            searchId = UUID.fromString(stored.substring(0, idEnd));
        } catch (IllegalArgumentException invalid) {
            throw new IllegalArgumentException("Stored ranking snapshot has an invalid id", invalid);
        }
        try {
            revision = Long.parseLong(stored.substring(idEnd + 1, revisionEnd));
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
        return new Snapshot(searchId, List.of(items), revision, generation);
    }

    private static UUID parseId(String stored) {
        try {
            return UUID.fromString(stored);
        } catch (IllegalArgumentException invalid) {
            throw new IllegalArgumentException("Stored latest pointer is invalid", invalid);
        }
    }
}
