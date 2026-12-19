package io.github.iy88.project2.course.oss;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import java.net.URI;
import java.time.Instant;
import java.util.UUID;
import org.junit.jupiter.api.Test;
import org.springframework.mock.env.MockEnvironment;

class OssCourseCoverStorageTest {
    @Test
    void rejectsMissingConfigurationAtConstruction() {
        assertThatThrownBy(() -> new OssCourseCoverStorage(new MockEnvironment()))
                .isInstanceOf(IllegalArgumentException.class).hasMessageContaining("OSS_REGION");
    }

    @Test
    void allocatesCoverKeyAndSignsUploadForPublicEndpoint() throws Exception {
        var env = new MockEnvironment().withProperty("OSS_REGION", "cn-hangzhou")
                .withProperty("OSS_ENDPOINT", "https://oss-cn-hangzhou-internal.aliyuncs.com")
                .withProperty("OSS_MATERIAL_BUCKET", "synthetic-test-bucket")
                .withProperty("OSS_PREFIX", "test/cover")
                .withProperty("OSS_ACCESS_KEY_ID", "synthetic-test-id")
                .withProperty("OSS_ACCESS_KEY_SECRET", "synthetic-test-secret");
        UUID courseId = UUID.randomUUID();
        UUID uploadId = UUID.randomUUID();
        Instant expiresAt = Instant.now().plusSeconds(90);
        String key = "test/cover/course-cover/" + courseId + "/" + uploadId + ".png";
        try (var storage = new OssCourseCoverStorage(env)) {
            assertThat(storage.objectKey(courseId, uploadId, "image/png")).isEqualTo(key);
            var put = storage.signUpload(key, "image/png", 193, expiresAt);
            var signed = URI.create(put.url());
            assertThat(signed.getHost()).isEqualTo("synthetic-test-bucket.oss-cn-hangzhou.aliyuncs.com");
            assertThat(signed.getPath()).isEqualTo("/" + key);
            assertThat(signed.getQuery()).contains("x-oss-additional-headers=content-length");
            assertThat(put.headers()).containsEntry("Content-Type", "image/png")
                    .containsEntry("x-oss-forbid-overwrite", "true").doesNotContainKey("Content-Length");
            var get = URI.create(storage.signRead(key, expiresAt));
            assertThat(get.getQuery()).doesNotContain("x-oss-additional-headers=content-length");
        }
    }
}
