package io.github.iy88.project2.maintenance.config;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;

import java.nio.file.Files;
import java.nio.file.Path;
import java.util.Map;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

class ResetSettingsTest {

    private static final String SEARCH = """
            ELASTICSEARCH_URL=http://127.0.0.1:19287
            ELASTICSEARCH_TIMEOUT_MS=3000
            ELASTICSEARCH_RESET_INDEX_PREFIX=rag-chunks-gdev-
            """;

    @TempDir
    Path directory;

    @Test
    void loadsRedisAndElasticsearchTargetsForDevelopmentReset() throws Exception {
        var settings = ResetSettings.load(write("""
                APP_ENV=dev
                REDIS_URL=redis://127.0.0.1:6379/0
                REDIS_NAMESPACE=kejian_cache:test
                """ + SEARCH), Map.of());

        assertEquals("dev", settings.environment());
        assertEquals("redis://127.0.0.1:6379/0", settings.redisUrl());
        assertEquals("kejian_cache:test", settings.redisNamespace());
        assertEquals("rag-chunks-gdev-", settings.search().prefix());
    }

    @Test
    void loadsProductionTargetsAndRejectsUnknownModes() throws Exception {
        var file = write("""
                APP_ENV=prod
                REDIS_URL=redis://127.0.0.1:6379/0
                REDIS_NAMESPACE=kejian_cache:test
                """ + SEARCH);

        assertEquals("prod", ResetSettings.load(file, Map.of()).environment());
        var invalid = write("""
                APP_ENV=staging
                REDIS_URL=redis://127.0.0.1:6379/0
                REDIS_NAMESPACE=kejian_cache:test
                """);
        assertThrows(IllegalArgumentException.class, () -> ResetSettings.load(invalid, Map.of()));
    }

    @Test
    void rejectsMissingAndOverbroadElasticsearchResetScope() throws Exception {
        String redis = """
                APP_ENV=dev
                REDIS_URL=redis://127.0.0.1:6379/0
                REDIS_NAMESPACE=kejian_cache:test
                """;
        assertThrows(IllegalArgumentException.class, () -> ResetSettings.load(write(redis), Map.of()));
        assertThrows(IllegalArgumentException.class,
                () -> ResetSettings.load(write(redis + SEARCH.replace("rag-chunks-gdev-", "rag-chunks-g*")), Map.of()));
    }

    private Path write(String content) throws Exception {
        return Files.writeString(directory.resolve(".env"), content);
    }
}
