package io.github.iy88.project2.maintenance.database;

import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;

import io.github.iy88.project2.maintenance.config.DatabaseSettings;
import io.github.iy88.project2.maintenance.config.ExternalSettings;
import io.github.iy88.project2.material.extraction.DefaultMaterialTextExtractor;
import io.github.iy88.project2.material.extraction.MaterialExtractionLimits;
import java.io.ByteArrayInputStream;
import java.time.Duration;
import java.util.List;
import java.util.Properties;
import java.util.UUID;
import java.util.regex.Pattern;
import javax.imageio.ImageIO;
import org.junit.jupiter.api.Test;

class DemoQaSeedTest {
    @Test
    void bundledReplayExcludesDeploymentLinksAndCredentials() throws Exception {
        var capture = DemoModelCapture.load();
        var deploymentData = Pattern.compile("https?://|oss://|base64,|Bearer\\s+|provider_permit_ref",
                Pattern.CASE_INSENSITIVE);
        // Do not print the capture in assertion failures.
        assertFalse(deploymentData.matcher(capture.records()).find());
        assertFalse(deploymentData.matcher(capture.vectors()).find());
    }

    @Test
    void uploadedAttachmentsAreReadableByTheirConsumers() throws Exception {
        var properties = new Properties();
        properties.setProperty("OSS_PREFIX", "test/demo");
        var settings = new DatabaseSettings("jdbc:postgresql://127.0.0.1:1/demo", "seed", "unused", "dev",
                "owner", "unused-owner", "topology", Duration.ofDays(1));
        var ctx = new DemoContext(settings, new ExternalSettings(properties), UUID.randomUUID());
        var extractor = new DefaultMaterialTextExtractor(
                new MaterialExtractionLimits(104_857_600L, 268_435_456L, List.of()));
        var uploads = DemoQaSeed.prepare(ctx).uploads();
        assertFalse(uploads.isEmpty());
        for (var upload : uploads) {
            if (upload.mediaType().startsWith("image/")) {
                assertNotNull(ImageIO.read(new ByteArrayInputStream(upload.content())));
            } else if (upload.mediaType().equals("application/pdf")) {
                assertFalse(extractor.extract("attachment.pdf", upload.mediaType(), upload.content()).units().isEmpty());
            }
        }
    }
}
