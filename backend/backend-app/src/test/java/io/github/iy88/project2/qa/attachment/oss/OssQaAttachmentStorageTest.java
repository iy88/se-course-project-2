package io.github.iy88.project2.qa.attachment.oss;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.doReturn;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

import com.aliyun.sdk.service.oss2.OSSClient;
import com.aliyun.sdk.service.oss2.exceptions.ServiceException;
import com.aliyun.sdk.service.oss2.models.DeleteObjectRequest;
import com.aliyun.sdk.service.oss2.models.GetObjectRequest;
import com.aliyun.sdk.service.oss2.models.GetObjectResult;
import com.aliyun.sdk.service.oss2.models.HeadObjectRequest;
import com.aliyun.sdk.service.oss2.models.HeadObjectResult;
import io.github.iy88.project2.qa.attachment.QaAttachmentFailure;
import io.github.iy88.project2.qa.attachment.QaAttachmentStorage;
import java.io.ByteArrayInputStream;
import java.io.IOException;
import java.lang.reflect.Method;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.time.Instant;
import java.util.HexFormat;
import java.util.UUID;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.NullSource;
import org.junit.jupiter.params.provider.ValueSource;
import org.springframework.mock.env.MockEnvironment;

class OssQaAttachmentStorageTest {
    private static final Instant WRITE_TIME = Instant.parse("2026-12-21T04:00:00Z");
    private static final String EXPIRATION_HEADER = "expiry-date=\"Sat, 23 Jan 2027 00:00:00 GMT\", rule-id=\"qa\"";
    private static final Instant LIFECYCLE_EXPIRY = Instant.parse("2027-01-23T00:00:00Z");
    private static final byte[] PAYLOAD = "hello oss".getBytes(StandardCharsets.UTF_8);

    @Test
    void slashOnlyPrefixIsRejectedOnEveryCallWithoutCachingPartialClient() {
        for (String badPrefix : new String[] {"/", "///", "   "}) {
            MockEnvironment env = baseEnv().withProperty("OSS_PREFIX", badPrefix);
            OssQaAttachmentStorage storage = new OssQaAttachmentStorage(env);
            for (int attempt = 0; attempt < 3; attempt++) {
                assertThatThrownBy(() -> storage.allocateKey(UUID.randomUUID()))
                        .isInstanceOf(QaAttachmentFailure.class);
                assertThatThrownBy(() -> storage.allocateDerivedKey(UUID.randomUUID()))
                        .isInstanceOf(QaAttachmentFailure.class);
            }
            storage.close();
        }
    }

    @Test
    void normalPrefixWithSlashesIsNormalizedForOriginalAndDerivedKeys() {
        MockEnvironment env = baseEnv().withProperty("OSS_PREFIX", "//team/dev/qa-prefix/");
        try (OssQaAttachmentStorage storage = new OssQaAttachmentStorage(env)) {
            UUID objectId = UUID.randomUUID();
            String original = storage.allocateKey(objectId);
            String derived = storage.allocateDerivedKey(objectId);
            assertThat(original).isEqualTo("team/dev/qa-prefix/qa/attachment/original/" + objectId);
            assertThat(derived).isEqualTo("team/dev/qa-prefix/qa/attachment/derived/" + objectId);
        }
    }

    @Test
    void blankCredentialsAreRejectedBeforeOpeningClients() {
        MockEnvironment env = baseEnv().withProperty("OSS_PREFIX", "/ok/");
        env.setProperty("OSS_ACCESS_KEY_ID", " ");
        try (OssQaAttachmentStorage storage = new OssQaAttachmentStorage(env)) {
            for (int i = 0; i < 2; i++) {
                assertThatThrownBy(() -> storage.allocateKey(UUID.randomUUID()))
                        .isInstanceOf(QaAttachmentFailure.class);
            }
        }
    }

    @Test
    void probeUsesHeadObjectAndReturnsWriteTimeAndExpiryWithoutDownloadingBody() throws Exception {
        OSSClient client = mock(OSSClient.class);
        HeadObjectResult head = mock(HeadObjectResult.class);
        when(client.headObject(any(HeadObjectRequest.class))).thenReturn(head);
        when(head.contentLength()).thenReturn((long) PAYLOAD.length);
        when(head.contentType()).thenReturn("text/plain");
        when(head.expiration()).thenReturn(EXPIRATION_HEADER);
        stubHeadInstant(head, WRITE_TIME);
        OssQaAttachmentStorage storage = storage(client);

        var meta = storage.probe("prefix/key").orElseThrow();

        assertThat(meta.sizeBytes()).isEqualTo(PAYLOAD.length);
        assertThat(meta.contentType()).isEqualTo("text/plain");
        assertThat(meta.lastModified()).isEqualTo(WRITE_TIME);
        assertThat(meta.expiresAt()).isEqualTo(LIFECYCLE_EXPIRY);
        verify(client).headObject(any(HeadObjectRequest.class));
        verify(client, never()).getObject(any(GetObjectRequest.class));
    }

    @Test
    void probeMapsMissingToEmptyAndOtherStorageErrorsToUnknown() throws Exception {
        OSSClient client = mock(OSSClient.class);
        ServiceException missing = mock(ServiceException.class);
        when(missing.statusCode()).thenReturn(404);
        when(missing.errorCode()).thenReturn("NoSuchKey");
        when(client.headObject(any(HeadObjectRequest.class))).thenThrow(missing);
        OssQaAttachmentStorage storage = storage(client);

        assertThat(storage.probe("prefix/missing")).isEmpty();

        ServiceException denied = mock(ServiceException.class);
        when(denied.statusCode()).thenReturn(403);
        when(denied.errorCode()).thenReturn("AccessDenied");
        when(client.headObject(any(HeadObjectRequest.class))).thenThrow(denied);
        assertThatThrownBy(() -> storage.probe("prefix/denied")).isInstanceOf(IOException.class);
    }

    @Test
    void inspectReadsOnceWithinBoundAndReturnsContentWriteTimeAndExpiry() throws Exception {
        OSSClient client = mock(OSSClient.class);
        GetObjectResult result = getResult(PAYLOAD, "text/plain", WRITE_TIME);
        when(result.expiration()).thenReturn(EXPIRATION_HEADER);
        when(client.getObject(any(GetObjectRequest.class))).thenReturn(result);
        OssQaAttachmentStorage storage = storage(client);
        String expectedChecksum = HexFormat.of().formatHex(
                MessageDigest.getInstance("SHA-256").digest(PAYLOAD));

        var stat = storage.inspect("prefix/key", PAYLOAD.length).orElseThrow();

        assertThat(stat.sizeBytes()).isEqualTo(PAYLOAD.length);
        assertThat(stat.content()).containsExactly(PAYLOAD);
        assertThat(stat.checksum()).isEqualTo(expectedChecksum);
        assertThat(stat.contentType()).isEqualTo("text/plain");
        assertThat(stat.lastModified()).isEqualTo(WRITE_TIME);
        assertThat(stat.expiresAt()).isEqualTo(LIFECYCLE_EXPIRY);
        verify(client).getObject(any(GetObjectRequest.class));
        verify(client, never()).headObject(any(HeadObjectRequest.class));
    }

    @Test
    void inspectStopsAtBoundAndReportsOversizeWithoutConsumingWholeObject() throws Exception {
        OSSClient client = mock(OSSClient.class);
        byte[] larger = "123456789".getBytes(StandardCharsets.UTF_8);
        GetObjectResult result = getResult(larger, "text/plain", WRITE_TIME);
        when(result.expiration()).thenReturn(EXPIRATION_HEADER);
        when(client.getObject(any(GetObjectRequest.class))).thenReturn(result);
        OssQaAttachmentStorage storage = storage(client);

        var stat = storage.inspect("prefix/key", 4).orElseThrow();

        assertThat(stat.sizeBytes()).isEqualTo(5);
        assertThat(stat.checksum()).isNull();
        assertThat(stat.content()).isEmpty();
        assertThat(stat.expiresAt()).isEqualTo(LIFECYCLE_EXPIRY);
    }

    @ParameterizedTest
    @NullSource
    @ValueSource(strings = {"", "rule-id=\"qa\"", "expiry-date=\"invalid\", rule-id=\"qa\""})
    void missingOrMalformedExpirationStaysUnknownForPdfGetAndHead(String expiration) throws Exception {
        OSSClient client = mock(OSSClient.class);
        GetObjectResult result = getResult(PAYLOAD, "application/pdf", WRITE_TIME);
        when(result.expiration()).thenReturn(expiration);
        when(client.getObject(any(GetObjectRequest.class))).thenReturn(result);
        HeadObjectResult head = mock(HeadObjectResult.class);
        when(head.contentLength()).thenReturn((long) PAYLOAD.length);
        when(head.contentType()).thenReturn("application/pdf");
        when(head.expiration()).thenReturn(expiration);
        stubHeadInstant(head, WRITE_TIME);
        when(client.headObject(any(HeadObjectRequest.class))).thenReturn(head);
        OssQaAttachmentStorage storage = storage(client);

        assertThat(storage.inspect("prefix/file.pdf", PAYLOAD.length).orElseThrow().expiresAt()).isNull();
        assertThat(storage.probe("prefix/file.pdf").orElseThrow().expiresAt()).isNull();
        verify(client).getObject(any(GetObjectRequest.class));
        verify(client).headObject(any(HeadObjectRequest.class));
    }

    @Test
    void inspectAndReadMapMissingObjectsToEmpty() throws Exception {
        OSSClient client = mock(OSSClient.class);
        ServiceException missing = mock(ServiceException.class);
        when(missing.statusCode()).thenReturn(404);
        when(missing.errorCode()).thenReturn("NoSuchKey");
        when(client.getObject(any(GetObjectRequest.class))).thenThrow(missing);
        OssQaAttachmentStorage storage = storage(client);

        assertThat(storage.inspect("prefix/missing", 10)).isEmpty();
        assertThat(storage.read("prefix/missing", 10)).isEmpty();
    }

    @Test
    void readRequiresExactLengthAndDeleteTreatsMissingAsDone() throws Exception {
        OSSClient client = mock(OSSClient.class);
        GetObjectResult result = getResult(PAYLOAD, "text/plain", WRITE_TIME);
        when(client.getObject(any(GetObjectRequest.class))).thenReturn(result);
        ServiceException missing = mock(ServiceException.class);
        when(missing.statusCode()).thenReturn(404);
        when(client.deleteObject(any(DeleteObjectRequest.class))).thenThrow(missing);
        OssQaAttachmentStorage storage = storage(client);

        assertThat(storage.read("prefix/key", PAYLOAD.length)).contains(PAYLOAD);
        assertThatThrownBy(() -> storage.read("prefix/key", PAYLOAD.length - 1)).isInstanceOf(IOException.class);
        storage.delete("prefix/key");
    }

    private static OssQaAttachmentStorage storage(OSSClient client) {
        return new OssQaAttachmentStorage(new MockEnvironment(), client, client, "qa-private-test", "prefix");
    }

    private static GetObjectResult getResult(byte[] content, String contentType, Instant writeTime) {
        GetObjectResult result = mock(GetObjectResult.class);
        when(result.body()).thenReturn(new ByteArrayInputStream(content));
        when(result.contentType()).thenReturn(contentType);
        stubGetInstant(result, writeTime);
        return result;
    }

    private static void stubHeadInstant(HeadObjectResult result, Instant value) {
        try {
            Method method = HeadObjectResult.class.getMethod("lastModified");
            doReturn(stubValue(method.getReturnType(), value)).when(result).lastModified();
        } catch (Exception failure) {
            throw new IllegalStateException(failure);
        }
    }

    private static void stubGetInstant(GetObjectResult result, Instant value) {
        try {
            Method method = GetObjectResult.class.getMethod("lastModified");
            doReturn(stubValue(method.getReturnType(), value)).when(result).lastModified();
        } catch (Exception failure) {
            throw new IllegalStateException(failure);
        }
    }

    private static Object stubValue(Class<?> type, Instant value) {
        if (type == long.class || type == Long.class) {
            return value.toEpochMilli();
        }
        if (type == int.class || type == Integer.class) {
            return (int) value.getEpochSecond();
        }
        if (type == String.class) {
            return value.toString();
        }
        return value;
    }

    private static MockEnvironment baseEnv() {
        return new MockEnvironment()
                .withProperty("OSS_REGION", "cn-hangzhou")
                .withProperty("OSS_ENDPOINT", "https://oss-cn-hangzhou.aliyuncs.com")
                .withProperty("OSS_QA_BUCKET", "qa-private-test")
                .withProperty("OSS_ACCESS_KEY_ID", "test-access-key")
                .withProperty("OSS_ACCESS_KEY_SECRET", "test-access-secret");
    }
}
