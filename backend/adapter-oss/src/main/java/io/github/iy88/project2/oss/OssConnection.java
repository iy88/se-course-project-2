package io.github.iy88.project2.oss;

import java.time.Duration;
import java.util.List;
import java.util.Objects;

import com.aliyun.sdk.service.oss2.OSSClient;
import com.aliyun.sdk.service.oss2.credentials.StaticCredentialsProvider;

public final class OssConnection {
    private OssConnection() {}

    public static OSSClient open(String region, String endpoint, String id, String secret) {
        return open(region, endpoint, id, secret, List.of());
    }

    public static OSSClient open(String region, String endpoint, String id, String secret,
            List<String> additionalHeaders) {
        if (region == null || !region.matches("cn-[a-z0-9-]+|[a-z]{2}-[a-z0-9-]+")
                || endpoint == null
                || !(endpoint.equals("https://oss-" + region + ".aliyuncs.com")
                || endpoint.equals("https://oss-" + region + "-internal.aliyuncs.com"))
                || id == null || id.isBlank() || secret == null || secret.isBlank()) {
            throw new IllegalArgumentException(
                    "OSS requires a valid region, matching endpoint, and non-blank credentials");
        }
        return OSSClient.newBuilder().region(region).endpoint(endpoint)
                .signatureVersion("v4").additionalHeaders(Objects.requireNonNull(additionalHeaders))
                .credentialsProvider(new StaticCredentialsProvider(id, secret))
                .connectTimeout(Duration.ofSeconds(10)).readWriteTimeout(Duration.ofSeconds(30)).build();
    }
}
