package loadtest.env;

import static loadtest.env.RunConfiguration.require;

import io.lettuce.core.RedisClient;
import io.lettuce.core.RedisURI;
import io.lettuce.core.ScanArgs;
import io.lettuce.core.ScanCursor;
import io.lettuce.core.api.sync.RedisCommands;
import java.time.Duration;
import java.util.Properties;

final class RedisResources {
    static final String COMPONENT = "Redis";
    private final RedisURI endpoint;
    private final String namespace;
    private final String marker;

    RedisResources(Properties runtime) {
        endpoint = RedisURI.create(RunConfiguration.required(runtime, "REDIS_URL"));
        endpoint.setTimeout(Duration.ofSeconds(5));
        namespace = RunConfiguration.required(runtime, "REDIS_NAMESPACE");
        marker = namespace + ":loadtest:owner";
    }

    String preflight() {
        return connect(commands -> {
            require(!hasKeys(commands), "Redis run namespace already contains keys");
            require("noeviction".equals(commands.configGet("maxmemory-policy").get("maxmemory-policy")),
                    "Redis load testing requires the noeviction memory policy");
            return identify(commands);
        });
    }

    void reserve(String expected, Ownership ownership) throws Exception {
        require(expected.equals(preflight()), "Redis server changed before initialization");
        String token = RunConfiguration.newSecret();
        ownership.record(COMPONENT, token);
        connect(commands -> {
            require(expected.equals(identify(commands)) && !hasKeys(commands),
                    "Redis target changed before namespace reservation");
            require(commands.setnx(marker, token), "Redis run namespace is already reserved");
            return null;
        });
    }

    void cleanup(Ownership ownership) {
        connect(commands -> {
            if (!hasKeys(commands)) {
                return null;
            }
            String expected = ownership.identity(COMPONENT);
            require(expected.equals(commands.get(marker)), "Redis run ownership marker does not match");
            scan(commands, true);
            require(!scan(commands, false), "Redis run namespace still contains runtime keys");
            require(expected.equals(commands.get(marker)), "Redis run ownership changed during cleanup");
            commands.unlink(marker);
            require(!hasKeys(commands), "Redis run namespace still contains keys");
            return null;
        });
    }

    private static String identify(RedisCommands<String, String> commands) {
        require("PONG".equals(commands.ping()), "Redis PING failed");
        return commands.info("server").lines().filter(line -> line.matches("run_id:[0-9a-f]{40}"))
                .map(line -> line.substring("run_id:".length())).findFirst()
                .orElseThrow(() -> new RunConfiguration.ValidationFailure("Redis server identifier unavailable"));
    }

    private boolean hasKeys(RedisCommands<String, String> commands) {
        return commands.get(marker) != null || scan(commands, false);
    }

    private boolean scan(RedisCommands<String, String> commands, boolean delete) {
        var args = ScanArgs.Builder.matches(namespace + ":*").limit(500);
        ScanCursor cursor = ScanCursor.INITIAL;
        do {
            var batch = commands.scan(cursor, args);
            var keys = batch.getKeys().stream()
                    .filter(key -> key.startsWith(namespace + ":") && !key.equals(marker)).toArray(String[]::new);
            if (keys.length != 0) {
                if (!delete) {
                    return true;
                }
                commands.unlink(keys);
            }
            cursor = batch;
        } while (!cursor.isFinished());
        return false;
    }

    private <T> T connect(java.util.function.Function<RedisCommands<String, String>, T> action) {
        var client = RedisClient.create(endpoint);
        try (var connection = client.connect()) {
            return action.apply(connection.sync());
        } finally {
            client.shutdown();
        }
    }
}
