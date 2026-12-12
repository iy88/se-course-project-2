package io.github.iy88.project2.account.profile;

import io.github.iy88.project2.account.testsupport.RuntimeTestProperties;

import static org.assertj.core.api.Assertions.assertThat;

import java.net.URI;
import java.time.Instant;

import org.junit.jupiter.api.Test;
import org.springframework.mock.env.MockEnvironment;

class OssAccountAvatarStorageTest {
    @Test
    void rejectsMissingOrBlankConfigurationAtConstruction() {
        org.assertj.core.api.Assertions.assertThatThrownBy(() -> new OssAccountAvatarStorage(new MockEnvironment()))
                .isInstanceOf(IllegalArgumentException.class).hasMessageContaining("OSS_REGION");
        org.assertj.core.api.Assertions.assertThatThrownBy(() -> new OssAccountAvatarStorage(
                RuntimeTestProperties.environment()
                        .withProperty("OSS_PREFIX", "")))
                .isInstanceOf(IllegalArgumentException.class).hasMessageContaining("OSS_PREFIX");
    }

    @Test
    void signsUploadSizeMediaTypeAndForbiddenOverwriteForPublicEndpoint() throws Exception {
        var env = new MockEnvironment().withProperty("OSS_REGION", "cn-hangzhou")
                .withProperty("OSS_ENDPOINT", "https://oss-cn-hangzhou-internal.aliyuncs.com")
                .withProperty("OSS_MATERIAL_BUCKET", "synthetic-test-bucket")
                .withProperty("OSS_PREFIX", "test/avatar")
                .withProperty("OSS_ACCESS_KEY_ID", "synthetic-test-id")
                .withProperty("OSS_ACCESS_KEY_SECRET", "synthetic-test-secret");
        Instant expiresAt = Instant.now().plusSeconds(90);
        try (var storage = new OssAccountAvatarStorage(env)) {
            var put = storage.signUpload("account/avatar/staging/upload", "image/png", 193, expiresAt);
            var signed = URI.create(put.url());
            assertThat(signed.getHost()).isEqualTo("synthetic-test-bucket.oss-cn-hangzhou.aliyuncs.com");
            assertThat(signed.getPath()).isEqualTo("/test/avatar/account/avatar/staging/upload");
            assertThat(signed.getQuery()).contains("x-oss-additional-headers=content-length");
            assertThat(put.headers()).containsEntry("Content-Type", "image/png")
                    .containsEntry("x-oss-forbid-overwrite", "true").doesNotContainKey("Content-Length");
            var get = URI.create(storage.signRead("account/avatar/processed/object.png", expiresAt));
            assertThat(get.getQuery()).doesNotContain("x-oss-additional-headers=content-length");
        }
    }
}
