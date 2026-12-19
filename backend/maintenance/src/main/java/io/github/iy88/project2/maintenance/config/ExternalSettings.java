package io.github.iy88.project2.maintenance.config;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.Map;
import java.util.Properties;

import com.aliyun.sdk.service.oss2.OSSClient;
import io.github.iy88.project2.oss.OssConnection;

public record ExternalSettings(Properties values) {
    public static ExternalSettings load(Path file, Map<String, String> environment) throws IOException {
        var values = new Properties();
        try (var reader = Files.newBufferedReader(file)) {
            values.load(reader);
        }
        String mode = values.getProperty("APP_ENV");
        if (!"dev".equals(mode) && !"prod".equals(mode)) {
            throw new IllegalArgumentException("OSS maintenance requires APP_ENV=dev or prod");
        }
        if (!mode.equals(environment.getOrDefault("APP_ENV", mode))) {
            throw new IllegalArgumentException("APP_ENV conflicts with the environment file");
        }
        // Destructive targets must come from the explicitly selected file.
        environment.forEach((key, value) -> {
            if ((!key.startsWith("OSS_") && !key.equals("DATABASE_URL"))
                    || key.equals("OSS_ACCESS_KEY_ID") || key.equals("OSS_ACCESS_KEY_SECRET")) {
                values.setProperty(key, value);
            }
        });
        return new ExternalSettings(values);
    }

    public String required(String key) {
        String value = values.getProperty(key);
        if (value == null || value.isBlank()) {
            throw new IllegalArgumentException(key + " is required");
        }
        return value;
    }

    public record OssTarget(String region, String endpoint) {}

    public OssTarget ossTarget(String bucket) {
        if (bucket.equals(required("OSS_QA_BUCKET"))
                && (values.containsKey("OSS_QA_REGION") || values.containsKey("OSS_QA_ENDPOINT"))) {
            return new OssTarget(required("OSS_QA_REGION"), required("OSS_QA_ENDPOINT"));
        }
        return new OssTarget(required("OSS_REGION"), required("OSS_ENDPOINT"));
    }

    public OSSClient openOss(String bucket) {
        var target = ossTarget(bucket);
        return OssConnection.open(target.region(), target.endpoint(),
                required("OSS_ACCESS_KEY_ID"), required("OSS_ACCESS_KEY_SECRET"));
    }

    public String verifiedBucket(String bucket) {
        if (!bucket.matches("[a-z0-9][a-z0-9-]{1,61}[a-z0-9]")) {
            throw new IllegalArgumentException("Invalid OSS bucket name");
        }
        String material = required("OSS_MATERIAL_BUCKET");
        String qa = required("OSS_QA_BUCKET");
        if (material.equals(qa) || (!bucket.equals(material) && !bucket.equals(qa))) {
            throw new IllegalArgumentException("Select the configured material or QA bucket. The two buckets must differ.");
        }
        return bucket;
    }
}
