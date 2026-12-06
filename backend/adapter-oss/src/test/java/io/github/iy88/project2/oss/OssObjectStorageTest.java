package io.github.iy88.project2.oss;

import java.io.ByteArrayInputStream;
import java.io.IOException;

import com.aliyun.sdk.service.oss2.OSSClient;
import com.aliyun.sdk.service.oss2.models.GetObjectRequest;
import com.aliyun.sdk.service.oss2.models.GetObjectResult;
import com.aliyun.sdk.service.oss2.models.PutObjectRequest;
import org.junit.jupiter.api.Test;
import org.mockito.ArgumentCaptor;

import static org.junit.jupiter.api.Assertions.assertArrayEquals;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

class OssObjectStorageTest {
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
