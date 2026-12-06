package io.github.iy88.project2.maintenance;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.Map;
import java.util.Properties;

record ResetSettings(String environment, String redisUrl, String redisNamespace) {

    static ResetSettings load(Path file, Map<String, String> environment) throws IOException {
        var properties = new Properties();
        try (var reader = Files.newBufferedReader(file)) {
            properties.load(reader);
        }
        String mode = properties.getProperty("APP_ENV");
        if (!"dev".equals(mode) && !"prod".equals(mode)) {
            throw new IllegalArgumentException("Set APP_ENV=dev or APP_ENV=prod for reset");
        }
        String processMode = environment.get("APP_ENV");
        if (processMode != null && !mode.equals(processMode)) {
            throw new IllegalArgumentException("APP_ENV conflicts with the environment file");
        }
        environment.forEach(properties::setProperty);
        return new ResetSettings(mode, required(properties, "REDIS_URL"),
                required(properties, "REDIS_NAMESPACE"));
    }

    private static String required(Properties properties, String key) {
        String value = properties.getProperty(key);
        if (value == null || value.isBlank()) {
            throw new IllegalArgumentException(key + " is required for reset");
        }
        return value;
    }
}
