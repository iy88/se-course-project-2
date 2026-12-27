package io.github.iy88.project2;

import java.net.URI;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.Arrays;
import java.util.List;
import java.util.regex.Pattern;
import org.springframework.context.ApplicationContextInitializer;
import org.springframework.context.ConfigurableApplicationContext;

// TODO(#78, #79): Replace this acceptance-only environment setup when both provider slices can
// expose the same frozen candidates through their production application lifecycle.
/** Test-only initializer. The environment file is handled only by the project loader. */
public final class AcceptanceEnvironmentInitializer
        implements ApplicationContextInitializer<ConfigurableApplicationContext> {
    @Override
    public void initialize(ConfigurableApplicationContext context) {
        String path = System.getProperty("i0203.envFile");
        if (path == null || path.isBlank()) {
            throw new IllegalStateException("Set -Di0203.envFile to the authorized dev environment file");
        }
        try {
            var file = ApplicationEnvFile.load(new String[] {"--env-file=" + path});
            file.applyTo(context.getEnvironment());
            var environment = context.getEnvironment();
            if (!"dev".equals(file.mode())) {
                throw new IllegalStateException("Acceptance requires APP_ENV=dev");
            }
            requireLoopback(environment.getRequiredProperty("DATABASE_URL"),
                    Pattern.compile("jdbc:postgresql://(?:127\\.0\\.0\\.1|\\[::1\\]):[0-9]+/[^/?#\\s]+"));
            URI elasticsearch = URI.create(environment.getRequiredProperty("ELASTICSEARCH_URL"));
            if (!List.of("127.0.0.1", "[::1]").contains(elasticsearch.getHost())) {
                throw new IllegalStateException("Acceptance requires a loopback Elasticsearch endpoint");
            }
            URI redis = URI.create(environment.getRequiredProperty("REDIS_URL"));
            if (!List.of("127.0.0.1", "[::1]").contains(redis.getHost())) {
                throw new IllegalStateException("Acceptance requires a loopback Redis endpoint");
            }
            String namespace = System.getenv("I0203_ACCEPTANCE_NAMESPACE");
            if (!"i0203-search-acceptance".equals(namespace)) {
                throw new IllegalStateException("Set I0203_ACCEPTANCE_NAMESPACE=i0203-search-acceptance");
            }
            io.github.iy88.project2.search.ElasticsearchIndexNames.requirePrefix(
                    environment.getRequiredProperty("ELASTICSEARCH_INDEX_PREFIX"));
            String directory = System.getenv("I0203_ACCEPTANCE_DIR");
            if (directory == null || !Files.isDirectory(Path.of(directory, "extracted"))) {
                throw new IllegalStateException("Set I0203_ACCEPTANCE_DIR to the prepared acceptance directory");
            }
            for (String key : List.of("DASHSCOPE_BASE_URL", "DASHSCOPE_API_KEY", "DASHSCOPE_EMBEDDING_MODEL",
                    "EMBEDDING_DIMENSIONS", "EMBEDDING_QUOTA_GROUP", "EMBEDDING_REQUESTS_PER_MINUTE",
                    "EMBEDDING_INPUT_UNITS_PER_MINUTE", "EMBEDDING_MAX_IN_FLIGHT", "EMBEDDING_SEND_WINDOW_MS", "EMBEDDING_CALL_TIMEOUT_MS",
                    "OSS_REGION", "OSS_ENDPOINT", "OSS_MATERIAL_BUCKET", "OSS_ACCESS_KEY_ID",
                    "OSS_ACCESS_KEY_SECRET")) {
                if (environment.getProperty(key) == null || environment.getProperty(key).isBlank()) {
                    throw new IllegalStateException("Acceptance dependency configuration is incomplete");
                }
            }
            String[] active = environment.getActiveProfiles();
            var profiles = new java.util.ArrayList<>(Arrays.asList(active));
            if (!profiles.contains("acceptance")) {
                profiles.add("acceptance");
            }
            if (!profiles.contains(file.mode())) {
                profiles.add(file.mode());
            }
            context.getEnvironment().setActiveProfiles(profiles.toArray(String[]::new));
        } catch (java.io.IOException failure) {
            throw new IllegalStateException("Could not load the authorized acceptance environment file", failure);
        }
    }

    private static void requireLoopback(String value, Pattern pattern) {
        if (value == null || !pattern.matcher(value).matches()) {
            throw new IllegalStateException("Acceptance requires a loopback PostgreSQL endpoint");
        }
    }
}
