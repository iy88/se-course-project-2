package io.github.iy88.project2.maintenance.storage;

import java.util.HashSet;
import java.util.List;

import com.aliyun.sdk.service.oss2.OSSClient;
import com.aliyun.sdk.service.oss2.models.Delete;
import com.aliyun.sdk.service.oss2.models.DeleteMultipleObjectsRequest;
import com.aliyun.sdk.service.oss2.models.DeletedInfo;
import com.aliyun.sdk.service.oss2.models.GetBucketAclRequest;
import com.aliyun.sdk.service.oss2.models.GetBucketVersioningRequest;
import com.aliyun.sdk.service.oss2.models.ListObjectsV2Request;
import com.aliyun.sdk.service.oss2.models.ObjectIdentifier;

public final class OssInventory implements OssPurge.Inventory {
    private static final int MAX_OBJECTS_PER_BATCH = 1000;

    private final OSSClient client;
    private final String bucket;
    private final String prefix;

    public OssInventory(OSSClient client, String bucket) {
        this(client, bucket, null);
    }

    public OssInventory(OSSClient client, String bucket, String prefix) {
        this.client = client;
        this.bucket = bucket;
        this.prefix = prefix;
        var acl = client.getBucketAcl(GetBucketAclRequest.newBuilder().bucket(bucket).build()).accessControlPolicy();
        if (acl == null || acl.accessControlList() == null || !"private".equals(acl.accessControlList().grant())) {
            throw new IllegalStateException("OSS reset bucket must be private: " + bucket);
        }
        var versioning = client.getBucketVersioning(GetBucketVersioningRequest.newBuilder()
                .bucket(bucket).build()).versioningConfiguration();
        // OSS omits Status for a bucket that has never had versioning enabled.
        String status = versioning == null ? null : versioning.status();
        if (status != null && !status.isEmpty()) {
            throw new IllegalStateException("OSS reset requires a bucket that has never enabled versioning: "
                    + bucket + " (status: " + status + ")");
        }
    }

    @Override
    public OssPurge.Page list(String continuationToken) {
        var request = ListObjectsV2Request.newBuilder().bucket(bucket).maxKeys((long) MAX_OBJECTS_PER_BATCH);
        if (prefix != null) {
            request.prefix(prefix);
        }
        if (continuationToken != null) {
            request.continuationToken(continuationToken);
        }
        var page = client.listObjectsV2(request.build());
        List<String> keys = page.contents() == null ? List.of()
                : page.contents().stream().map(item -> scopedKey(item.key())).toList();
        String next = Boolean.TRUE.equals(page.isTruncated()) ? require(page.nextContinuationToken()) : null;
        return new OssPurge.Page(keys, next);
    }

    @Override
    public void deleteBatch(List<String> keys) {
        if (keys.isEmpty() || keys.size() > MAX_OBJECTS_PER_BATCH) {
            throw new IllegalArgumentException("OSS deletion batch must contain between 1 and 1000 keys");
        }
        var objects = keys.stream().map(key -> ObjectIdentifier.newBuilder().key(scopedKey(key)).build()).toList();
        var result = client.deleteMultipleObjects(DeleteMultipleObjectsRequest.newBuilder().bucket(bucket)
                .delete(Delete.newBuilder().quiet(false).objects(objects).build()).build());
        verifyDeletion(keys, result.deletedObjects());
    }

    private void verifyDeletion(List<String> keys, List<DeletedInfo> deleted) {
        var remaining = new HashSet<>(keys);
        if (deleted != null) {
            for (var item : deleted) {
                if (Boolean.TRUE.equals(item.deleteMarker()) || !remaining.remove(item.key())) {
                    throw new IllegalStateException("Unexpected OSS batch deletion result for bucket " + bucket);
                }
            }
        }
        if (!remaining.isEmpty()) {
            throw new IllegalStateException("OSS batch deletion incomplete for bucket " + bucket + ": "
                    + remaining.size() + " of " + keys.size() + " objects not confirmed");
        }
    }

    private String scopedKey(String key) {
        String value = require(key);
        if (prefix != null && !value.startsWith(prefix)) {
            throw new IllegalStateException("OSS returned an object outside the reset prefix for bucket " + bucket);
        }
        return value;
    }

    private static String require(String value) {
        if (value == null || value.isEmpty()) {
            throw new IllegalStateException("OSS returned a missing object key or continuation token");
        }
        return value;
    }
}
