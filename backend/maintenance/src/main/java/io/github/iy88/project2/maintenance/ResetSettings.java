package io.github.iy88.project2.maintenance;

import io.github.iy88.project2.search.ElasticsearchRest;
import java.io.IOException;
import java.net.URI;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.Map;
import java.util.Properties;

record ResetSettings(String environment, String redisUrl, String redisNamespace, SearchTarget search) {

    static ResetSettings load(Path file, Map<String, String> environment) throws IOException {
        var properties = loadProperties(file, environment);
        return new ResetSettings(properties.getProperty("APP_ENV"), required(properties, "REDIS_URL"),
                required(properties, "REDIS_NAMESPACE"), SearchTarget.load(properties));
    }

    static Properties loadProperties(Path file, Map<String, String> environment) throws IOException {
        var properties = new Properties();
        try (var reader = Files.newBufferedReader(file)) {
            properties.load(reader);
        }
        String mode = properties.getProperty("APP_ENV");
        if (!"dev".equals(mode) && !"prod".equals(mode)) {
            throw new IllegalArgumentException("Set APP_ENV=dev or APP_ENV=prod for maintenance");
        }
        String processMode = environment.get("APP_ENV");
        if (processMode != null && !mode.equals(processMode)) {
            throw new IllegalArgumentException("APP_ENV conflicts with the environment file");
        }
        environment.forEach(properties::setProperty);
        return properties;
    }

    record SearchTarget(URI endpoint, int timeoutMillis, String prefix) {
        static SearchTarget load(Properties properties) {
            URI endpoint;
            int timeout;
            try {
                endpoint = URI.create(required(properties, "ELASTICSEARCH_URL"));
            } catch (IllegalArgumentException failure) {
                throw new IllegalArgumentException("ELASTICSEARCH_URL must be a valid HTTP(S) origin for reset");
            }
            try {
                timeout = Integer.parseInt(required(properties, "ELASTICSEARCH_TIMEOUT_MS"));
            } catch (NumberFormatException failure) {
                throw new IllegalArgumentException("ELASTICSEARCH_TIMEOUT_MS must be an integer for reset");
            }
            String prefix = required(properties, "ELASTICSEARCH_RESET_INDEX_PREFIX");
            if (!prefix.matches("rag-chunks-g[a-z0-9][a-z0-9_-]{0,62}-")) {
                throw new IllegalArgumentException("ELASTICSEARCH_RESET_INDEX_PREFIX requires a deployment-specific "
                        + "rag-chunks-g prefix ending in '-'");
            }
            return new SearchTarget(endpoint, timeout, prefix);
        }

        ElasticsearchRest connect(String username, String password) {
            return new ElasticsearchRest(endpoint, username, password, timeoutMillis);
        }

        String manifest(String clusterUuid, String username) {
            return "Elasticsearch endpoint=" + endpoint + " cluster=" + clusterUuid
                    + " index prefix=" + prefix + " administrator=" + username;
        }

        @Override
        public String toString() {
            return "Elasticsearch reset target for prefix " + prefix;
        }
    }

    static String required(Properties properties, String key) {
        String value = properties.getProperty(key);
        if (value == null || value.isBlank()) {
            throw new IllegalArgumentException(key + " is required for maintenance");
        }
        return value;
    }
}
