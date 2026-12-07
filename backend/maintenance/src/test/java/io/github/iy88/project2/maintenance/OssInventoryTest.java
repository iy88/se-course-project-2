package io.github.iy88.project2.maintenance;

import java.util.List;

import com.aliyun.sdk.service.oss2.OSSClient;
import com.aliyun.sdk.service.oss2.models.AccessControlList;
import com.aliyun.sdk.service.oss2.models.AccessControlPolicy;
import com.aliyun.sdk.service.oss2.models.DeleteObjectRequest;
import com.aliyun.sdk.service.oss2.models.GetBucketAclRequest;
import com.aliyun.sdk.service.oss2.models.GetBucketAclResult;
import com.aliyun.sdk.service.oss2.models.GetBucketVersioningRequest;
import com.aliyun.sdk.service.oss2.models.GetBucketVersioningResult;
import com.aliyun.sdk.service.oss2.models.ListObjectsV2Request;
import com.aliyun.sdk.service.oss2.models.ListObjectsV2Result;
import com.aliyun.sdk.service.oss2.models.ObjectSummary;
import org.junit.jupiter.api.Test;
import org.mockito.ArgumentCaptor;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.RETURNS_DEEP_STUBS;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.times;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

class OssInventoryTest {
    @Test
    void listsAndDeletesObjectsFromEveryPrefixInTheBucket() {
        var client = privateBucket();
        when(client.getBucketVersioning(any(GetBucketVersioningRequest.class)))
                .thenReturn(mock(GetBucketVersioningResult.class));
        var result = mock(ListObjectsV2Result.class);
        when(result.contents()).thenReturn(List.of(
                ObjectSummary.newBuilder().key("project2/dev/key").build(),
                ObjectSummary.newBuilder().key("project2/dev2/key").build(),
                ObjectSummary.newBuilder().key("root-key").build()));
        when(client.listObjectsV2(any(ListObjectsV2Request.class))).thenReturn(result);

        var inventory = new OssInventory(client, "test-bucket");
        var entries = inventory.list(null).items();
        assertEquals(List.of("project2/dev/key", "project2/dev2/key", "root-key"),
                entries);
        entries.forEach(inventory::delete);

        var request = ArgumentCaptor.forClass(ListObjectsV2Request.class);
        verify(client).listObjectsV2(request.capture());
        assertNull(request.getValue().prefix());
        var deletion = ArgumentCaptor.forClass(DeleteObjectRequest.class);
        verify(client, times(3)).deleteObject(deletion.capture());
        assertEquals(List.of("project2/dev/key", "project2/dev2/key", "root-key"),
                deletion.getAllValues().stream().map(DeleteObjectRequest::key).toList());
        deletion.getAllValues().forEach(requestValue -> assertNull(requestValue.versionId()));
    }

    @Test
    void rejectsEnabledSuspendedAndUnknownVersioningBeforeAnyListingOrDeletion() {
        for (String status : List.of("Enabled", "Suspended", "Unexpected")) {
            var client = privateBucket();
            var versioning = mock(GetBucketVersioningResult.class, RETURNS_DEEP_STUBS);
            when(versioning.versioningConfiguration().status()).thenReturn(status);
            when(client.getBucketVersioning(any(GetBucketVersioningRequest.class))).thenReturn(versioning);

            var refusal = assertThrows(IllegalStateException.class, () -> new OssInventory(client, "test-bucket"));
            assertEquals("OSS reset requires a bucket that has never enabled versioning: test-bucket (status: "
                    + status + ")", refusal.getMessage());
            verify(client, never()).listObjectsV2(any(ListObjectsV2Request.class));
            verify(client, never()).deleteObject(any(DeleteObjectRequest.class));
        }
    }

    private static OSSClient privateBucket() {
        var client = mock(OSSClient.class);
        var acl = mock(GetBucketAclResult.class);
        when(acl.accessControlPolicy()).thenReturn(AccessControlPolicy.newBuilder()
                .accessControlList(AccessControlList.newBuilder().grant("private").build()).build());
        when(client.getBucketAcl(any(GetBucketAclRequest.class))).thenReturn(acl);
        return client;
    }
}
