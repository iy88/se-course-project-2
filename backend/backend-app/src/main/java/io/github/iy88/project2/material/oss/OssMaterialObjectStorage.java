package io.github.iy88.project2.material.oss;

import io.github.iy88.project2.material.extraction.PermanentExtractionException;
import io.github.iy88.project2.material.kernel.MaterialFailure;
import io.github.iy88.project2.material.upload.MaterialObjectStorage;
import io.github.iy88.project2.oss.OssConnection;

import java.io.IOException;
import java.io.InputStream;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.time.Instant;
import java.util.HexFormat;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.function.Consumer;
import com.aliyun.sdk.service.oss2.OSSClient;
import com.aliyun.sdk.service.oss2.PresignOptions;
import com.aliyun.sdk.service.oss2.exceptions.ServiceException;
import com.aliyun.sdk.service.oss2.models.DeleteObjectRequest;
import com.aliyun.sdk.service.oss2.models.GetObjectRequest;
import com.aliyun.sdk.service.oss2.models.PutObjectRequest;
import org.springframework.core.env.Environment;

/**
 * Aliyun OSS implementation of the private material object port. The signing client targets the
 * browser-facing endpoint so presigned URLs are usable by a browser.
 */
public final class OssMaterialObjectStorage implements MaterialObjectStorage, AutoCloseable {
    private final OSSClient client;
    private final OSSClient signer;
    private final String bucket;
    private final String prefix;

    public OssMaterialObjectStorage(Environment environment) {
        String region = environment.getProperty("OSS_REGION");
        String endpoint = environment.getProperty("OSS_ENDPOINT");
        String id = environment.getProperty("OSS_ACCESS_KEY_ID");
        String secret = environment.getProperty("OSS_ACCESS_KEY_SECRET");
        bucket = environment.getProperty("OSS_MATERIAL_BUCKET");
        prefix = environment.getProperty("OSS_PREFIX");
        if (region == null || endpoint == null || blank(id) || blank(secret) || blank(bucket) || blank(prefix)) {
            client = null;
            signer = null;
        } else {
            client = OssConnection.open(region, endpoint, id, secret);
            String browserEndpoint = "https://oss-" + region + ".aliyuncs.com";
            signer = OssConnection.open(region, browserEndpoint, id, secret, List.of("content-length"));
        }
    }

    private static boolean blank(String value) {
        return value == null || value.isBlank();
    }

    @Override
    public String allocateKey(UUID objectId) {
        return prefix + "/material/original/" + objectId;
    }

    @Override
    public SignedUpload signPut(String objectKey, String mediaType, long sizeBytes, Instant expiresAt) {
        available();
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
            throw MaterialFailure.unavailable("Material storage is temporarily unavailable.");
        }
    }

    @Override
    public String signGet(String objectKey, Instant expiresAt) {
        available();
        try {
            var request = GetObjectRequest.newBuilder().bucket(bucket).key(objectKey).build();
            return signer.presign(request, PresignOptions.newBuilder().expiration(expiresAt).build()).url();
        } catch (RuntimeException unavailable) {
            throw MaterialFailure.unavailable("Material storage is temporarily unavailable.");
        }
    }

    @Override
    public ObjectStat stat(String objectKey) throws IOException {
        available();
        try (var result = client.getObject(GetObjectRequest.newBuilder().bucket(bucket).key(objectKey).build())) {
            MessageDigest digest = MessageDigest.getInstance("SHA-256");
            copy(result.body(), digest);
            long size = result.contentLength() == null ? 0 : result.contentLength();
            return new ObjectStat(size, result.contentType(), HexFormat.of().formatHex(digest.digest()));
        } catch (InterruptedException interrupted) {
            Thread.currentThread().interrupt();
            throw new IOException("Material storage read interrupted.");
        } catch (NoSuchAlgorithmException missing) {
            throw new IllegalStateException("SHA-256 is unavailable.", missing);
        } catch (ServiceException failure) {
            throw new IOException("Material object is unavailable.");
        } catch (Exception failure) {
            throw new IOException("Material storage read failed.");
        }
    }

    @Override
    public void read(String objectKey, long confirmedSize, Consumer<byte[]> consumer) throws IOException {
        available();
        try (var result = client.getObject(GetObjectRequest.newBuilder().bucket(bucket).key(objectKey).build())) {
            consumer.accept(readOriginal(result.body(), confirmedSize));
        } catch (PermanentExtractionException permanent) {
            throw permanent;
        } catch (InterruptedException interrupted) {
            Thread.currentThread().interrupt();
            throw new IOException("Material storage read interrupted.");
        } catch (RuntimeException unavailable) {
            throw new IOException("Material storage read failed.");
        } catch (Exception failure) {
            throw new IOException("Material storage read failed.");
        }
    }

    static byte[] readOriginal(InputStream body, long confirmedSize) throws IOException {
        byte[] data = new byte[Math.toIntExact(confirmedSize)];
        if (body.readNBytes(data, 0, data.length) != data.length || body.read() != -1) {
            throw new PermanentExtractionException("The original object size does not match the confirmed size.");
        }
        return data;
    }

    @Override
    public void delete(String objectKey) throws IOException {
        available();
        try {
            client.deleteObject(DeleteObjectRequest.newBuilder().bucket(bucket).key(objectKey).build());
        } catch (RuntimeException unavailable) {
            throw new IOException("Material storage delete failed.");
        }
    }

    private static void copy(InputStream stream, MessageDigest digest) throws IOException {
        byte[] buffer = new byte[8192];
        int read;
        while ((read = stream.read(buffer)) >= 0) {
            if (read > 0) {
                digest.update(buffer, 0, read);
            }
        }
    }

    private void available() {
        if (client == null) {
            throw MaterialFailure.unavailable("Material storage is temporarily unavailable.");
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
