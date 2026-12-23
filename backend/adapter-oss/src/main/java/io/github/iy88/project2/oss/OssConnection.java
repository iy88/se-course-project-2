package io.github.iy88.project2.oss;

import java.time.Duration;
import java.util.List;
import java.util.Objects;
import java.util.function.Function;

import com.aliyun.sdk.service.oss2.OSSClient;
import com.aliyun.sdk.service.oss2.credentials.StaticCredentialsProvider;

public final class OssConnection {
    private OssConnection() {}

    public static OSSClient open(String region, String endpoint, String id, String secret) {
        return open(region, endpoint, id, secret, List.of());
    }

    public static OSSClient open(String region, String endpoint, String id, String secret,
            List<String> additionalHeaders) {
        return open(region, endpoint, id, secret, additionalHeaders, Timeouts.DEFAULT);
    }

    public static OSSClient open(String region, String endpoint, String id, String secret,
            List<String> additionalHeaders, Timeouts timeouts) {
        if (region == null || !region.matches("cn-[a-z0-9-]+|[a-z]{2}-[a-z0-9-]+")
                || endpoint == null
                || !(endpoint.equals("https://oss-" + region + ".aliyuncs.com")
                || endpoint.equals("https://oss-" + region + "-internal.aliyuncs.com"))
                || id == null || id.isBlank() || secret == null || secret.isBlank()) {
            throw new IllegalArgumentException(
                    "OSS requires a valid region, matching endpoint, and non-blank credentials");
        }
        Objects.requireNonNull(timeouts);
        return OSSClient.newBuilder().region(region).endpoint(endpoint)
                .signatureVersion("v4").additionalHeaders(Objects.requireNonNull(additionalHeaders))
                .credentialsProvider(new StaticCredentialsProvider(id, secret))
                .connectTimeout(Duration.ofMillis(timeouts.connectTimeoutMs()))
                .readWriteTimeout(Duration.ofMillis(timeouts.readWriteTimeoutMs())).build();
    }

    public record Timeouts(int connectTimeoutMs, int readWriteTimeoutMs) {
        private static final String CONNECT_TIMEOUT = "OSS_CONNECT_TIMEOUT_MS";
        private static final String READ_WRITE_TIMEOUT = "OSS_READ_WRITE_TIMEOUT_MS";
        private static final Timeouts DEFAULT = new Timeouts(10_000, 30_000);

        public Timeouts {
            if (connectTimeoutMs < 1) {
                throw invalidTimeout(CONNECT_TIMEOUT);
            }
            if (readWriteTimeoutMs < 1) {
                throw invalidTimeout(READ_WRITE_TIMEOUT);
            }
        }

        public static Timeouts fromProperties(Function<String, String> property) {
            return new Timeouts(
                    milliseconds(property, CONNECT_TIMEOUT, DEFAULT.connectTimeoutMs()),
                    milliseconds(property, READ_WRITE_TIMEOUT, DEFAULT.readWriteTimeoutMs()));
        }

        private static int milliseconds(Function<String, String> property, String key, int fallback) {
            String value = property.apply(key);
            if (value == null) {
                return fallback;
            }
            try {
                return Integer.parseInt(value.trim());
            } catch (NumberFormatException invalid) {
                throw invalidTimeout(key);
            }
        }

        private static IllegalArgumentException invalidTimeout(String key) {
            return new IllegalArgumentException(key + " must be a positive integer in milliseconds");
        }
    }
}
