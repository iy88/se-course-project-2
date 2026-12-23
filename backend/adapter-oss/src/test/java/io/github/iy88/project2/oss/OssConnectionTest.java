package io.github.iy88.project2.oss;

import java.time.Duration;
import java.util.List;
import java.util.Map;

import com.aliyun.sdk.service.oss2.OSSClient;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertSame;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.Mockito.doReturn;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.mockStatic;
import static org.mockito.Mockito.spy;
import static org.mockito.Mockito.verify;

class OssConnectionTest {
    private static final String CONNECT_TIMEOUT = "OSS_CONNECT_TIMEOUT_MS";
    private static final String READ_WRITE_TIMEOUT = "OSS_READ_WRITE_TIMEOUT_MS";
    private static final String REGION = "cn-hangzhou";
    private static final String ENDPOINT = "https://oss-cn-hangzhou.aliyuncs.com";

    @Test
    void usesIndependentDefaultsForMissingProperties() {
        assertEquals(new OssConnection.Timeouts(10_000, 30_000),
                OssConnection.Timeouts.fromProperties(ignored -> null));
        assertEquals(new OssConnection.Timeouts(4_000, 30_000),
                OssConnection.Timeouts.fromProperties(Map.of(CONNECT_TIMEOUT, "4000")::get));
        assertEquals(new OssConnection.Timeouts(10_000, 62_000),
                OssConnection.Timeouts.fromProperties(Map.of(READ_WRITE_TIMEOUT, "62000")::get));
    }

    @ParameterizedTest
    @ValueSource(strings = {"", "  ", "0", "-1", "1.5", "100ms", "2147483648"})
    void rejectsInvalidValuesForEitherProperty(String invalid) {
        for (String key : List.of(CONNECT_TIMEOUT, READ_WRITE_TIMEOUT)) {
            IllegalArgumentException error = assertThrows(IllegalArgumentException.class,
                    () -> OssConnection.Timeouts.fromProperties(Map.of(key, invalid)::get));
            assertTrue(error.getMessage().startsWith(key + " "));
        }
    }

    @Test
    void passesConfiguredMillisecondValuesToTheSdk() {
        var builder = spy(OSSClient.newBuilder());
        var client = mock(OSSClient.class);
        doReturn(client).when(builder).build();
        var timeouts = OssConnection.Timeouts.fromProperties(
                Map.of(CONNECT_TIMEOUT, "1723", READ_WRITE_TIMEOUT, "19456")::get);
        try (var factory = mockStatic(OSSClient.class)) {
            factory.when(OSSClient::newBuilder).thenReturn(builder);
            assertSame(client, OssConnection.open(REGION, ENDPOINT, "id", "secret", List.of(), timeouts));
            verify(builder).connectTimeout(Duration.ofMillis(1723));
            verify(builder).readWriteTimeout(Duration.ofMillis(19456));
        }
    }

    @Test
    void retainsTheOriginalSdkTimeoutsForExistingCallers() {
        var builder = spy(OSSClient.newBuilder());
        var client = mock(OSSClient.class);
        doReturn(client).when(builder).build();
        try (var factory = mockStatic(OSSClient.class)) {
            factory.when(OSSClient::newBuilder).thenReturn(builder);
            assertSame(client, OssConnection.open(REGION, ENDPOINT, "id", "secret"));
            verify(builder).connectTimeout(Duration.ofSeconds(10));
            verify(builder).readWriteTimeout(Duration.ofSeconds(30));
        }
    }
}
