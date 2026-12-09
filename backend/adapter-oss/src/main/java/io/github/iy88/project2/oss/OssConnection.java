package io.github.iy88.project2.oss;

import java.time.Duration;
import java.util.List;

import com.aliyun.sdk.service.oss2.OSSClient;
import com.aliyun.sdk.service.oss2.credentials.StaticCredentialsProvider;

public final class OssConnection {
    private OssConnection() {}

    public static OSSClient open(String region, String endpoint, String id, String secret) {
        return open(region, endpoint, id, secret, List.of());
    }

    public static OSSClient open(String region, String endpoint, String id, String secret,
            List<String> additionalHeaders) {
        if (!region.matches("cn-[a-z0-9-]+|[a-z]{2}-[a-z0-9-]+")
                || !(endpoint.equals("https://oss-" + region + ".aliyuncs.com")
                || endpoint.equals("https://oss-" + region + "-internal.aliyuncs.com"))) {
            throw new IllegalArgumentException("OSS endpoint must match the configured Alibaba Cloud region");
        }
        return OSSClient.newBuilder().region(region).endpoint(endpoint)
                .signatureVersion("v4").additionalHeaders(additionalHeaders).credentialsProvider(new StaticCredentialsProvider(id, secret))
                .connectTimeout(Duration.ofSeconds(10)).readWriteTimeout(Duration.ofSeconds(30)).build();
    }
}
