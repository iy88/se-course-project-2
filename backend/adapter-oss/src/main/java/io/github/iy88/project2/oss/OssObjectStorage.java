package io.github.iy88.project2.oss;

import java.io.IOException;

import com.aliyun.sdk.service.oss2.OSSClient;
import com.aliyun.sdk.service.oss2.models.DeleteObjectRequest;
import com.aliyun.sdk.service.oss2.models.GetObjectRequest;
import com.aliyun.sdk.service.oss2.models.PutObjectRequest;
import com.aliyun.sdk.service.oss2.transport.BinaryData;

public final class OssObjectStorage implements ObjectStorage {
    private final OSSClient client;
    private final String bucket;

    public OssObjectStorage(OSSClient client, String bucket) {
        this.client = client;
        this.bucket = bucket;
    }

    @Override
    public void put(String key, byte[] content) {
        client.putObject(PutObjectRequest.newBuilder().bucket(bucket).key(key)
                .forbidOverwrite(true).body(BinaryData.fromBytes(content)).build());
    }

    @Override
    public void read(String key, Reader reader) throws IOException {
        try (var result = client.getObject(GetObjectRequest.newBuilder().bucket(bucket).key(key).build())) {
            reader.read(result.body());
        } catch (IOException failure) {
            throw failure;
        } catch (InterruptedException interrupted) {
            Thread.currentThread().interrupt();
            throw new IOException("OSS read interrupted");
        } catch (Exception failure) {
            throw new IOException("OSS read failed");
        }
    }

    @Override
    public void delete(String key) {
        client.deleteObject(DeleteObjectRequest.newBuilder().bucket(bucket).key(key).build());
    }
}
