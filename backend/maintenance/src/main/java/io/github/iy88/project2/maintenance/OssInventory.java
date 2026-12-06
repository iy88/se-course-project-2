package io.github.iy88.project2.maintenance;

import java.util.ArrayList;

import com.aliyun.sdk.service.oss2.OSSClient;
import com.aliyun.sdk.service.oss2.models.DeleteObjectRequest;
import com.aliyun.sdk.service.oss2.models.GetBucketAclRequest;
import com.aliyun.sdk.service.oss2.models.GetBucketVersioningRequest;
import com.aliyun.sdk.service.oss2.models.ListObjectVersionsRequest;
import com.aliyun.sdk.service.oss2.models.ListObjectsV2Request;

final class OssInventory implements OssPurge.Inventory {
    private final OSSClient client;
    private final String bucket;
    private final boolean versioned;

    OssInventory(OSSClient client, String bucket) {
        this.client = client;
        this.bucket = bucket;
        var acl = client.getBucketAcl(GetBucketAclRequest.newBuilder().bucket(bucket).build()).accessControlPolicy();
        if (acl == null || acl.accessControlList() == null || !"private".equals(acl.accessControlList().grant())) {
            throw new IllegalStateException("The SK-04 bucket must be private");
        }
        var versioning = client.getBucketVersioning(GetBucketVersioningRequest.newBuilder()
                .bucket(bucket).build()).versioningConfiguration();
        String status = versioning == null ? null : versioning.status();
        this.versioned = switch (status == null ? "" : status) {
            case "", "Off" -> false;
            case "Enabled", "Suspended" -> true;
            default -> throw new IllegalStateException("Unrecognized OSS versioning status");
        };
    }

    boolean versioned() {
        return versioned;
    }

    @Override
    public OssPurge.Page list(OssPurge.Cursor cursor) {
        var entries = new ArrayList<OssPurge.Entry>();
        if (versioned) {
            var request = ListObjectVersionsRequest.newBuilder().bucket(bucket).maxKeys(999L);
            if (cursor != null) {
                request.keyMarker(cursor.keyOrToken()).versionIdMarker(cursor.version());
            }
            var page = client.listObjectVersions(request.build());
            if (page.versions() != null) {
                page.versions().forEach(item -> entries.add(version(item.key(), item.versionId(), false)));
            }
            if (page.deleteMarkers() != null) {
                page.deleteMarkers().forEach(item -> entries.add(version(item.key(), item.versionId(), true)));
            }
            return new OssPurge.Page(entries, next(page.isTruncated(), page.nextKeyMarker(), page.nextVersionIdMarker()));
        }
        var request = ListObjectsV2Request.newBuilder().bucket(bucket).maxKeys(1000L);
        if (cursor != null) {
            request.continuationToken(cursor.keyOrToken());
        }
        var page = client.listObjectsV2(request.build());
        if (page.contents() != null) {
            page.contents().forEach(item -> entries.add(new OssPurge.Entry(require(item.key()), null, false)));
        }
        return new OssPurge.Page(entries, next(page.isTruncated(), page.nextContinuationToken(), null));
    }

    @Override
    public void delete(OssPurge.Entry entry) {
        var request = DeleteObjectRequest.newBuilder().bucket(bucket).key(require(entry.key()));
        if (versioned) {
            request.versionId(require(entry.version()));
        }
        client.deleteObject(request.build());
    }

    private static OssPurge.Cursor next(Boolean truncated, String token, String version) {
        return Boolean.TRUE.equals(truncated) ? new OssPurge.Cursor(require(token), version) : null;
    }

    private static OssPurge.Entry version(String key, String id, boolean marker) {
        return new OssPurge.Entry(require(key), require(id), marker);
    }

    private static String require(String value) {
        if (value == null || value.isEmpty()) {
            throw new IllegalStateException("OSS returned a missing key, version or cursor");
        }
        return value;
    }
}
