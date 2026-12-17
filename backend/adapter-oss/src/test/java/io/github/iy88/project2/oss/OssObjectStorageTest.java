package io.github.iy88.project2.oss;

import java.io.ByteArrayInputStream;
import java.io.IOException;

import com.aliyun.sdk.service.oss2.OSSClient;
import com.aliyun.sdk.service.oss2.models.DeleteObjectRequest;
import com.aliyun.sdk.service.oss2.models.GetObjectRequest;
import com.aliyun.sdk.service.oss2.models.GetObjectResult;
import com.aliyun.sdk.service.oss2.models.PutObjectRequest;
import org.junit.jupiter.api.Test;
import org.mockito.ArgumentCaptor;

import static org.junit.jupiter.api.Assertions.assertArrayEquals;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

class OssObjectStorageTest {
    @Test
    void deletesFromTheConfiguredBucket() {
        var client = mock(OSSClient.class);
        new OssObjectStorage(client, "probe-bucket").delete("probe/key");

        var captor = ArgumentCaptor.forClass(DeleteObjectRequest.class);
        verify(client).deleteObject(captor.capture());
        assertEquals("probe-bucket", captor.getValue().bucket());
        assertEquals("probe/key", captor.getValue().key());
    }

    @Test
    void wrapsAnSdkReadFailure() {
        var client = mock(OSSClient.class);
        when(client.getObject(any(GetObjectRequest.class))).thenThrow(new IllegalStateException("provider detail"));
        var storage = new OssObjectStorage(client, "probe-bucket");
        assertEquals("OSS read failed",
                assertThrows(IOException.class, () -> storage.read("probe/key", ignored -> {})).getMessage());
    }

    @Test
    void preservesTheInterruptWhenTheSdkClosesTheResponse() throws Exception {
        var client = mock(OSSClient.class);
        var response = mock(GetObjectResult.class);
        when(client.getObject(any(GetObjectRequest.class))).thenReturn(response);
        org.mockito.Mockito.doThrow(new InterruptedException()).when(response).close();
        var storage = new OssObjectStorage(client, "probe-bucket");
        try {
            assertEquals("OSS read interrupted",
                    assertThrows(IOException.class, () -> storage.read("probe/key", ignored -> {})).getMessage());
            assertTrue(Thread.currentThread().isInterrupted());
        } finally {
            Thread.interrupted();
        }
    }

    @Test
    void rejectsNonRegionalEndpointsBeforeConstructingTheClient() {
        assertThrows(IllegalArgumentException.class,
                () -> OssConnection.open("invalid", "https://example.org", "id", "secret"));
        assertThrows(IllegalArgumentException.class,
                () -> OssConnection.open("cn-hangzhou", "https://oss-cn-beijing.aliyuncs.com", "id", "secret"));
        assertThrows(IllegalArgumentException.class,
                () -> OssConnection.open("cn-hangzhou", "https://oss-cn-hangzhou.aliyuncs.com", "", "secret"));
        assertThrows(IllegalArgumentException.class,
                () -> OssConnection.open("cn-hangzhou", "https://oss-cn-hangzhou.aliyuncs.com", "id", " "));
    }

    @Test
    void sendsTheObjectToItsBucketWithOverwriteForbidden() {
        var client = mock(OSSClient.class);
        byte[] bytes = {1, 2, 3};
        new OssObjectStorage(client, "probe-bucket").put("probe/key", bytes);

        var captor = ArgumentCaptor.forClass(PutObjectRequest.class);
        verify(client).putObject(captor.capture());
        var request = captor.getValue();
        assertEquals("probe-bucket", request.bucket());
        assertEquals("probe/key", request.key());
        assertEquals(Boolean.TRUE, request.forbidOverwrite());
        assertArrayEquals(bytes, request.body().toBytes());
    }

    @Test
    void closesTheResponseEvenWhenReadingFails() throws Exception {
        var client = mock(OSSClient.class);
        var response = mock(GetObjectResult.class);
        when(response.body()).thenReturn(new ByteArrayInputStream(new byte[]{1}));
        when(client.getObject(any(GetObjectRequest.class))).thenReturn(response);

        var storage = new OssObjectStorage(client, "probe-bucket");
        assertThrows(IOException.class, () -> storage.read("probe/key", body -> {
            assertEquals(1, body.read());
            throw new IOException("test");
        }));
        verify(response).close();
    }
}
