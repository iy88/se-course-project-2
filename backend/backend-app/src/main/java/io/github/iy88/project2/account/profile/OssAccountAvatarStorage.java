package io.github.iy88.project2.account.profile;

import io.github.iy88.project2.account.kernel.AccountLifecycleFailure;
import io.github.iy88.project2.oss.OssConnection;

import java.io.FileNotFoundException;
import java.io.IOException;
import java.time.Instant;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

import com.aliyun.sdk.service.oss2.OSSClient;
import com.aliyun.sdk.service.oss2.PresignOptions;
import com.aliyun.sdk.service.oss2.exceptions.ServiceException;
import com.aliyun.sdk.service.oss2.models.DeleteObjectRequest;
import com.aliyun.sdk.service.oss2.models.GetObjectRequest;
import com.aliyun.sdk.service.oss2.models.PutObjectRequest;
import com.aliyun.sdk.service.oss2.transport.BinaryData;
import org.springframework.core.env.Environment;

public final class OssAccountAvatarStorage implements AccountAvatarStorage, AutoCloseable {
    private final OSSClient client;
    private final OSSClient signer;
    private final String bucket;
    private final String prefix;

    public OssAccountAvatarStorage(Environment environment) {
        String region = required(environment, "OSS_REGION");
        String endpoint = required(environment, "OSS_ENDPOINT");
        String id = required(environment, "OSS_ACCESS_KEY_ID");
        String secret = required(environment, "OSS_ACCESS_KEY_SECRET");
        bucket = required(environment, "OSS_MATERIAL_BUCKET");
        prefix = required(environment, "OSS_PREFIX");
        var timeouts = OssConnection.Timeouts.fromProperties(environment::getProperty);
        String browserEndpoint = "https://oss-" + region + ".aliyuncs.com";
        signer = OssConnection.open(region, browserEndpoint, id, secret, List.of("content-length"), timeouts);
        try {
            client = OssConnection.open(region, endpoint, id, secret, List.of(), timeouts);
        } catch (RuntimeException failure) {
            try {
                signer.close();
            } catch (Exception closeFailure) {
                failure.addSuppressed(closeFailure);
            }
            throw failure;
        }
    }

    private static String required(Environment environment, String key) {
        String value = environment.getProperty(key);
        if (value == null || value.isBlank()) {
            throw new IllegalArgumentException(key + " must be configured");
        }
        return value;
    }

    @Override
    public SignedUpload signUpload(String object, String mediaType, int sizeBytes, Instant expiresAt) {
        try {
            var request = PutObjectRequest.newBuilder().bucket(bucket).key(key(object)).contentType(mediaType)
                    .contentLength(sizeBytes).header("Content-Length", Integer.toString(sizeBytes)).forbidOverwrite(true)
                    .build();
            var signed = signer.presign(request, expiry(expiresAt));
            var headers = new LinkedHashMap<String, String>();
            signed.signedHeaders().orElse(Map.of()).forEach((name, value) -> {
                // The browser supplies these two request headers.
                if (!name.equalsIgnoreCase("host") && !name.equalsIgnoreCase("content-length")) {
                    headers.put(name, value);
                }
            });
            headers.putIfAbsent("Content-Type", mediaType);
            headers.putIfAbsent("x-oss-forbid-overwrite", "true");
            return new SignedUpload(signed.url(), Map.copyOf(headers));
        } catch (RuntimeException failure) {
            throw AccountLifecycleFailure.unavailable();
        }
    }

    @Override
    public String signRead(String object, Instant expiresAt) {
        try {
            return signer.presign(download(object), expiry(expiresAt)).url();
        } catch (RuntimeException unavailable) {
            throw AccountLifecycleFailure.unavailable();
        }
    }

    @Override
    public byte[] readBounded(String object, int limit) throws IOException {
        try (var result = client.getObject(download(object))) {
            return result.body().readNBytes(limit);
        } catch (InterruptedException interrupted) {
            Thread.currentThread().interrupt();
            throw new IOException("Avatar read interrupted");
        } catch (Exception failure) {
            var service = ServiceException.asCause(failure);
            if (service != null && service.statusCode() == 404) {
                throw new FileNotFoundException("Avatar upload is missing");
            }
            throw new IOException("Avatar read unavailable");
        }
    }

    @Override
    public void putPng(String object, byte[] content) {
        try {
            client.putObject(PutObjectRequest.newBuilder().bucket(bucket).key(key(object)).contentType("image/png")
                    .cacheControl("private, no-store").body(BinaryData.fromBytes(content)).build());
        } catch (RuntimeException unavailable) {
            throw AccountLifecycleFailure.unavailable();
        }
    }

    @Override
    public void delete(String object) {
        try {
            client.deleteObject(DeleteObjectRequest.newBuilder().bucket(bucket).key(key(object)).build());
        } catch (RuntimeException unavailable) {
            throw AccountLifecycleFailure.unavailable();
        }
    }

    private static PresignOptions expiry(Instant expiresAt) {
        return PresignOptions.newBuilder().expiration(expiresAt).build();
    }

    private GetObjectRequest download(String object) {
        return GetObjectRequest.newBuilder().bucket(bucket).key(key(object)).build();
    }

    private String key(String object) {
        return prefix + "/" + object;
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
