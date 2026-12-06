package io.github.iy88.project2.maintenance;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.Map;
import java.util.Properties;

import org.postgresql.ds.PGSimpleDataSource;

record DatabaseSettings(String url, String username, String password, String environment) {

    static DatabaseSettings load(Path file, Map<String, String> environment) throws IOException {
        var properties = new Properties();
        try (var reader = Files.newBufferedReader(file)) {
            properties.load(reader);
        }
        environment.forEach(properties::setProperty);
        return new DatabaseSettings(required(properties, "DATABASE_URL"),
                required(properties, "DATABASE_USERNAME"), properties.getProperty("DATABASE_PASSWORD", ""),
                properties.getProperty("PROJECT2_ENV", ""));
    }

    PGSimpleDataSource dataSource() {
        var source = new PGSimpleDataSource();
        source.setUrl(url);
        source.setUser(username);
        source.setPassword(password);
        return source;
    }

    void requireLocalFixtureDatabase() {
        if (!environment.equals("dev") && !environment.equals("test")) {
            throw new IllegalArgumentException("Fixture operations require PROJECT2_ENV=dev or test");
        }
        if (!url.matches("jdbc:postgresql://(?:127\\.0\\.0\\.1|\\[::1\\]):[0-9]+/project2_"
                + environment + "(?:_[a-z0-9_]+)?")) {
            throw new IllegalArgumentException("Fixture operations require a local project2_" + environment
                    + " database with an explicit port and no JDBC URL options");
        }
    }

    private static String required(Properties properties, String key) {
        String value = properties.getProperty(key);
        if (value == null || value.isBlank()) {
            throw new IllegalArgumentException(key + " is required");
        }
        return value;
    }
}
