package io.github.iy88.project2.maintenance;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.Map;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;

class ExternalCommandsTest {
    @TempDir
    private Path temp;

    @Test
    void smtpRequiresAnExplicitSingleRecipientBeforeConnecting() throws IOException {
        Path dev = Files.writeString(temp.resolve("dev.env"), "APP_ENV=dev\n");
        String file = "--env-file=" + dev;
        assertEquals("SMTP probe requires --to=<test-address>", assertThrows(IllegalArgumentException.class,
                () -> Maintenance.run(new String[]{"probe", "smtp", file}, Map.of())).getMessage());
        assertEquals("SMTP probe requires one valid email address", assertThrows(IllegalArgumentException.class,
                () -> Maintenance.run(new String[]{"probe", "smtp", file, "--to=a@example.org,b@example.org"},
                        Map.of())).getMessage());
        assertEquals("SMTP_HOST is required", assertThrows(IllegalArgumentException.class,
                () -> Maintenance.run(new String[]{"probe", "smtp", file, "--to=a@example.org"},
                        Map.of())).getMessage());
    }

    @Test
    void ossProbeAcceptsOnlyTheTwoConfiguredBusinessBuckets() throws IOException {
        Path dev = Files.writeString(temp.resolve("dev.env"), """
                APP_ENV=dev
                OSS_PREFIX=project2/dev
                OSS_MATERIAL_BUCKET=kejian-material-example
                OSS_QA_BUCKET=kejian-qa-example
                """);
        String file = "--env-file=" + dev;
        assertThrows(IllegalArgumentException.class, () -> Maintenance.run(
                new String[]{"probe", "oss", file}, Map.of()));
        for (String bucket : new String[]{"kejian-material-example", "kejian-qa-example"}) {
            assertEquals("OSS_REGION is required", assertThrows(IllegalArgumentException.class,
                    () -> Maintenance.run(new String[]{"probe", "oss", file, "--bucket=" + bucket},
                            Map.of())).getMessage());
        }
        assertThrows(IllegalArgumentException.class, () -> Maintenance.run(
                new String[]{"probe", "oss", file, "--bucket=project2-dev-other-example"}, Map.of()));
    }

    @Test
    void routesQaBucketToItsConfiguredRegion() throws IOException {
        Path dev = Files.writeString(temp.resolve("regions.env"), """
                APP_ENV=dev
                OSS_QA_BUCKET=kejian-qa-example
                OSS_REGION=cn-hangzhou
                OSS_ENDPOINT=https://oss-cn-hangzhou.aliyuncs.com
                OSS_QA_REGION=cn-beijing
                OSS_QA_ENDPOINT=https://oss-cn-beijing.aliyuncs.com
                """);
        var config = ExternalSettings.load(dev, Map.of());
        assertEquals("cn-hangzhou", config.ossTarget("kejian-material-example").region());
        assertEquals(new ExternalSettings.OssTarget("cn-beijing", "https://oss-cn-beijing.aliyuncs.com"),
                config.ossTarget("kejian-qa-example"));
    }

    @Test
    void requiresConfiguredProductionBucketAndExactConfirmationBeforeConnecting() throws IOException {
        Path prod = Files.writeString(temp.resolve("prod.env"), """
                APP_ENV=prod
                OSS_PREFIX=project2/prod
                OSS_MATERIAL_BUCKET=project2-prod-material-example
                OSS_QA_BUCKET=project2-prod-qa-example
                """);
        var config = ExternalSettings.load(prod,
                Map.of("OSS_MATERIAL_BUCKET", "project2-prod-other-example", "OSS_PREFIX", "wrong"));
        assertEquals("project2-prod-material-example", config.verifiedBucket("project2-prod-material-example"));
        assertEquals("project2/prod/", config.ossPrefix());
        assertEquals("project2-prod-qa-example", config.verifiedBucket("project2-prod-qa-example"));
        assertThrows(IllegalArgumentException.class, () -> config.verifiedBucket("project2-prod-other-example"));
        assertThrows(IllegalArgumentException.class, () -> config.verifiedBucket("project2-dev-sk04-example"));
        assertThrows(IllegalArgumentException.class, () -> ExternalSettings.load(prod, Map.of("APP_ENV", "dev")));

        var error = assertThrows(IllegalArgumentException.class, () -> Maintenance.run(
                new String[]{"oss", "purge", "--env-file=" + prod, "--bucket=project2-prod-material-example",
                    "--confirm=yes"}, Map.of()));
        assertEquals("Confirmation must match the entire bucket name", error.getMessage());
        assertEquals("OSS_REGION is required", assertThrows(IllegalArgumentException.class, () -> Maintenance.run(
                new String[]{"oss", "purge", "--env-file=" + prod, "--bucket=project2-prod-material-example",
                    "--confirm=project2-prod-material-example"}, Map.of())).getMessage());
        assertThrows(IllegalArgumentException.class, () -> Maintenance.run(
                new String[]{"probe", "oss", "--env-file=" + prod}, Map.of()));
    }
}
