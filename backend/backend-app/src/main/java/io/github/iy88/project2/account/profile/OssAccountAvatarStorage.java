package io.github.iy88.project2.account.profile;

import io.github.iy88.project2.account.kernel.AccountLifecycleFailure;
import io.github.iy88.project2.account.profile.AccountAvatarStorage;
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
        String region = environment.getProperty("OSS_REGION");
        String endpoint = environment.getProperty("OSS_ENDPOINT");
        String id = environment.getProperty("OSS_ACCESS_KEY_ID");
        String secret = environment.getProperty("OSS_ACCESS_KEY_SECRET");
        bucket = environment.getProperty("OSS_MATERIAL_BUCKET");
        prefix = environment.getProperty("OSS_PREFIX");
        if (region == null || endpoint == null || empty(id) || empty(secret) || empty(bucket) || empty(prefix)) {
            client = null;
            signer = null;
        } else {
            client = OssConnection.open(region, endpoint, id, secret);
            String browserEndpoint = "https://oss-" + region + ".aliyuncs.com";
            signer = OssConnection.open(region, browserEndpoint, id, secret, List.of("content-length"));
        }
    }

    private static boolean empty(String value) {
        return value == null || value.isBlank();
    }

    @Override
    public SignedUpload signUpload(String object, String mediaType, int sizeBytes, Instant expiresAt) {
        available();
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
        available();
        try {
            return signer.presign(download(object), expiry(expiresAt)).url();
        } catch (RuntimeException unavailable) {
            throw AccountLifecycleFailure.unavailable();
        }
    }

    @Override
    public byte[] readBounded(String object, int limit) throws IOException {
        available();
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
        available();
        try {
            client.putObject(PutObjectRequest.newBuilder().bucket(bucket).key(key(object)).contentType("image/png")
                    .cacheControl("private, no-store").body(BinaryData.fromBytes(content)).build());
        } catch (RuntimeException unavailable) {
            throw AccountLifecycleFailure.unavailable();
        }
    }

    @Override
    public void delete(String object) {
        available();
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

    private void available() {
        if (client == null) {
            throw AccountLifecycleFailure.unavailable();
        }
    }

    @Override
    public void close() throws Exception {
        if (client != null) {
            try {
                client.close();
            } finally {
                if (signer != client) {
                    signer.close();
                }
            }
        }
    }
}
