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
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

class OssInventoryTest {
    @Test
    void listsAndDeletesObjectsFromEveryPrefixInTheBucket() {
        var client = mock(OSSClient.class);
        var acl = mock(GetBucketAclResult.class);
        when(acl.accessControlPolicy()).thenReturn(AccessControlPolicy.newBuilder()
                .accessControlList(AccessControlList.newBuilder().grant("private").build()).build());
        when(client.getBucketAcl(any(GetBucketAclRequest.class))).thenReturn(acl);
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
                entries.stream().map(OssPurge.Entry::key).toList());
        entries.forEach(inventory::delete);

        var request = ArgumentCaptor.forClass(ListObjectsV2Request.class);
        verify(client).listObjectsV2(request.capture());
        assertNull(request.getValue().prefix());
        var deletion = ArgumentCaptor.forClass(DeleteObjectRequest.class);
        verify(client, org.mockito.Mockito.times(3)).deleteObject(deletion.capture());
        assertEquals(List.of("project2/dev/key", "project2/dev2/key", "root-key"),
                deletion.getAllValues().stream().map(DeleteObjectRequest::key).toList());
    }
}
