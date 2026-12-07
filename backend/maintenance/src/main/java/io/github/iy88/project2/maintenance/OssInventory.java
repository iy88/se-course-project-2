package io.github.iy88.project2.maintenance;

import java.util.List;

import com.aliyun.sdk.service.oss2.OSSClient;
import com.aliyun.sdk.service.oss2.models.DeleteObjectRequest;
import com.aliyun.sdk.service.oss2.models.GetBucketAclRequest;
import com.aliyun.sdk.service.oss2.models.GetBucketVersioningRequest;
import com.aliyun.sdk.service.oss2.models.ListObjectsV2Request;

final class OssInventory implements OssPurge.Inventory {
    private final OSSClient client;
    private final String bucket;

    OssInventory(OSSClient client, String bucket) {
        this.client = client;
        this.bucket = bucket;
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
        var request = ListObjectsV2Request.newBuilder().bucket(bucket).maxKeys(1000L);
        if (continuationToken != null) {
            request.continuationToken(continuationToken);
        }
        var page = client.listObjectsV2(request.build());
        List<String> keys = page.contents() == null ? List.of()
                : page.contents().stream().map(item -> require(item.key())).toList();
        String next = Boolean.TRUE.equals(page.isTruncated()) ? require(page.nextContinuationToken()) : null;
        return new OssPurge.Page(keys, next);
    }

    @Override
    public void delete(String key) {
        client.deleteObject(DeleteObjectRequest.newBuilder().bucket(bucket).key(require(key)).build());
    }

    private static String require(String value) {
        if (value == null || value.isEmpty()) {
            throw new IllegalStateException("OSS returned a missing object key or continuation token");
        }
        return value;
    }
}
