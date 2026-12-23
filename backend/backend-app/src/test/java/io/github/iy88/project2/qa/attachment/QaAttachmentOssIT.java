package io.github.iy88.project2.qa.attachment;

import static org.junit.jupiter.api.Assertions.assertArrayEquals;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.junit.jupiter.api.Assumptions.assumeTrue;

import io.github.iy88.project2.qa.attachment.oss.OssQaAttachmentStorage;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.security.MessageDigest;
import java.time.Duration;
import java.time.Instant;
import java.util.ArrayList;
import java.util.HexFormat;
import java.util.List;
import java.util.Properties;
import java.util.UUID;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.condition.EnabledIfSystemProperty;
import org.springframework.mock.env.MockEnvironment;

/** Opt-in real OSS smoke test for the configured private QA attachment bucket. */
@EnabledIfSystemProperty(named = "it.ossEnvFile", matches = ".+")
class QaAttachmentOssIT {
    @Test
    void putStatReadDeleteWithConfiguredQaBucket() throws Exception {
        Path envFile = Path.of(System.getProperty("it.ossEnvFile"));
        assumeTrue(Files.isRegularFile(envFile), "QA OSS env file is not present");
        Properties properties = new Properties();
        try (var reader = Files.newBufferedReader(envFile)) {
            properties.load(reader);
        }
        MockEnvironment environment = new MockEnvironment();
        properties.forEach((key, value) -> environment.setProperty((String) key, (String) value));
        List<String> missing = new ArrayList<>();
        for (String key : List.of("OSS_QA_BUCKET", "OSS_PREFIX", "OSS_ACCESS_KEY_ID",
                "OSS_ACCESS_KEY_SECRET")) {
            if (!hasText(environment, key)) {
                missing.add(key);
            }
        }
        boolean qaRegion = hasText(environment, "OSS_QA_REGION") || hasText(environment, "OSS_QA_ENDPOINT");
        if (qaRegion) {
            if (!hasText(environment, "OSS_QA_REGION")) {
                missing.add("OSS_QA_REGION");
            }
            if (!hasText(environment, "OSS_QA_ENDPOINT")) {
                missing.add("OSS_QA_ENDPOINT");
            }
        } else {
            if (!hasText(environment, "OSS_REGION")) {
                missing.add("OSS_REGION");
            }
            if (!hasText(environment, "OSS_ENDPOINT")) {
                missing.add("OSS_ENDPOINT");
            }
        }
        assertTrue(missing.isEmpty(), "QA OSS configuration missing keys: " + missing);
        byte[] content = ("i03-02 qa oss smoke " + UUID.randomUUID()).getBytes(StandardCharsets.UTF_8);
        byte[] derived = ("i03-02 qa derived smoke " + UUID.randomUUID()).getBytes(StandardCharsets.UTF_8);
        try (OssQaAttachmentStorage storage = new OssQaAttachmentStorage(environment)) {
            String key = storage.allocateKey(UUID.randomUUID());
            String derivedKey = storage.allocateDerivedKey(UUID.randomUUID());
            try {
                QaAttachmentStorage.SignedUpload upload = storage.signPut(key, "text/plain", content.length,
                        Instant.now().plusSeconds(120));
                HttpRequest.Builder request = HttpRequest.newBuilder(URI.create(upload.url()))
                        .timeout(Duration.ofSeconds(30))
                        .PUT(HttpRequest.BodyPublishers.ofByteArray(content));
                upload.requiredHeaders().forEach((name, value) -> {
                    if (!name.equalsIgnoreCase("content-length")) {
                        request.header(name, value);
                    }
                });
                HttpResponse<String> response = HttpClient.newHttpClient().send(request.build(),
                        HttpResponse.BodyHandlers.ofString());
                assertEquals(200, response.statusCode());
                QaAttachmentStorage.ObjectStat stat = storage.stat(key).orElseThrow();
                assertEquals(content.length, stat.sizeBytes());
                assertEquals(HexFormat.of().formatHex(MessageDigest.getInstance("SHA-256").digest(content)),
                        stat.checksum());
                assertTrue(stat.lastModified() != null, "OSS write time must be available");
                QaAttachmentStorage.ObjectMeta meta = storage.probe(key).orElseThrow();
                assertEquals(content.length, meta.sizeBytes());
                assertTrue(meta.lastModified() != null, "OSS head write time must be available");
                QaAttachmentStorage.ObjectStat inspected = storage.inspect(key, content.length).orElseThrow();
                assertArrayEquals(content, inspected.content());
                assertEquals(meta.expiresAt(), inspected.expiresAt());
                assertTrue(storage.probe(key).isPresent());
                assertArrayEquals(content, storage.read(key, content.length).orElseThrow());

                storage.put(derivedKey, "image/png", derived);
                assertArrayEquals(derived, storage.read(derivedKey, derived.length).orElseThrow());
            } finally {
                storage.delete(derivedKey);
                storage.delete(key);
            }
            assertTrue(storage.stat(derivedKey).isEmpty());
            assertTrue(storage.stat(key).isEmpty());
            assertTrue(storage.probe(derivedKey).isEmpty());
            assertTrue(storage.probe(key).isEmpty());
        }
    }

    private static boolean hasText(MockEnvironment environment, String key) {
        String value = environment.getProperty(key);
        return value != null && !value.isBlank();
    }
}
