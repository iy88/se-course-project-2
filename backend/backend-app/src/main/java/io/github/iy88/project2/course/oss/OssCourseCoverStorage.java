package io.github.iy88.project2.course.oss;

import com.aliyun.sdk.service.oss2.OSSClient;
import com.aliyun.sdk.service.oss2.PresignOptions;
import com.aliyun.sdk.service.oss2.exceptions.ServiceException;
import com.aliyun.sdk.service.oss2.models.GetObjectRequest;
import com.aliyun.sdk.service.oss2.models.PutObjectRequest;
import io.github.iy88.project2.course.CourseCoverStorage;
import io.github.iy88.project2.oss.OssConnection;
import java.io.IOException;
import java.time.Instant;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.UUID;
import org.springframework.core.env.Environment;

/** Aliyun OSS adapter for immutable course cover uploads in the private media bucket. */
public final class OssCourseCoverStorage implements CourseCoverStorage, AutoCloseable {
    private final OSSClient client;
    private final OSSClient signer;
    private final String bucket;
    private final String prefix;

    public OssCourseCoverStorage(Environment environment) {
        String region = required(environment, "OSS_REGION");
        String endpoint = required(environment, "OSS_ENDPOINT");
        String id = required(environment, "OSS_ACCESS_KEY_ID");
        String secret = required(environment, "OSS_ACCESS_KEY_SECRET");
        bucket = required(environment, "OSS_MATERIAL_BUCKET");
        prefix = required(environment, "OSS_PREFIX");
        var timeouts = OssConnection.Timeouts.fromProperties(environment::getProperty);
        client = OssConnection.open(region, endpoint, id, secret, List.of(), timeouts);
        String browserEndpoint = "https://oss-" + region + ".aliyuncs.com";
        signer = OssConnection.open(region, browserEndpoint, id, secret, List.of("content-length"), timeouts);
    }

    private static String required(Environment environment, String key) {
        String value = environment.getProperty(key);
        if (value == null || value.isBlank()) {
            throw new IllegalArgumentException(key + " must be configured");
        }
        return value;
    }

    @Override
    public String objectKey(UUID courseId, UUID uploadId, String mediaType) {
        return prefix + "/course-cover/" + courseId + "/" + uploadId
                + ("image/png".equals(mediaType) ? ".png" : ".jpg");
    }

    @Override
    public SignedUpload signUpload(String objectKey, String mediaType, long sizeBytes, Instant expiresAt)
            throws IOException {
        try {
            var request = PutObjectRequest.newBuilder().bucket(bucket).key(objectKey).contentType(mediaType)
                    .contentLength((int) sizeBytes).header("Content-Length", Long.toString(sizeBytes))
                    .forbidOverwrite(true).build();
            var signed = signer.presign(request, PresignOptions.newBuilder().expiration(expiresAt).build());
            Map<String, String> headers = new LinkedHashMap<>();
            signed.signedHeaders().orElse(Map.of()).forEach((name, value) -> {
                // The browser supplies these request headers itself.
                if (!name.equalsIgnoreCase("host") && !name.equalsIgnoreCase("content-length")) {
                    headers.put(name, value);
                }
            });
            headers.putIfAbsent("Content-Type", mediaType);
            headers.putIfAbsent("x-oss-forbid-overwrite", "true");
            return new SignedUpload(signed.url(), Map.copyOf(headers));
        } catch (RuntimeException unavailable) {
            throw new IOException("Course cover storage signing failed.", unavailable);
        }
    }

    @Override
    public Optional<byte[]> readBounded(String objectKey, int maxBytes) throws IOException {
        try (var result = client.getObject(GetObjectRequest.newBuilder().bucket(bucket).key(objectKey).build())) {
            return Optional.of(result.body().readNBytes(maxBytes));
        } catch (InterruptedException interrupted) {
            Thread.currentThread().interrupt();
            throw new IOException("Course cover read interrupted.", interrupted);
        } catch (Exception failure) {
            ServiceException service = ServiceException.asCause(failure);
            if (service != null && service.statusCode() == 404) {
                return Optional.empty();
            }
            throw new IOException("Course cover read failed.", failure);
        }
    }

    @Override
    public String signRead(String objectKey, Instant expiresAt) throws IOException {
        try {
            var request = GetObjectRequest.newBuilder().bucket(bucket).key(objectKey).build();
            return signer.presign(request, PresignOptions.newBuilder().expiration(expiresAt).build()).url();
        } catch (RuntimeException unavailable) {
            throw new IOException("Course cover storage signing failed.", unavailable);
        }
    }

    @Override
    public void close() throws Exception {
        try {
            client.close();
        } finally {
            signer.close();
        }
    }
}
