package io.github.iy88.project2.qa.web;

import io.github.iy88.project2.http.ApiAccess;
import io.github.iy88.project2.qa.QaGenerationOptions;
import io.github.iy88.project2.qa.QaViews;
import io.github.iy88.project2.qa.attachment.QaAttachmentPorts;
import io.github.iy88.project2.qa.attachment.QaAttachmentService;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.util.HexFormat;
import org.springframework.core.env.Environment;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.RestController;

/** Settings for the composer, available without creating a conversation. */
@RestController
@ApiAccess(ApiAccess.Mode.SESSION)
public class QaCapabilitiesController {
    private final Capabilities capabilities;

    public QaCapabilitiesController(QaGenerationOptions.Policy policy, QaAttachmentPorts attachments,
            QaAttachmentService uploads, Environment environment) {
        var options = QaGenerationOptions.capabilities(policy);
        var limits = new AttachmentLimits(attachments.maxCount(), uploads.maxBytes());
        capabilities = new Capabilities(version(options, limits, environment.getProperty("SECRET_REFERENCE_VERSION")),
                options, limits);
    }

    private static String version(QaViews.GenerationCapabilitiesView options, AttachmentLimits limits,
            String referenceVersion) {
        // Hash the effective composer policy and reference revision only, never credential values.
        String projection = options + "\n" + limits + "\n" + (referenceVersion == null ? "" : referenceVersion);
        try {
            return HexFormat.of().formatHex(MessageDigest.getInstance("SHA-256")
                    .digest(projection.getBytes(StandardCharsets.UTF_8)));
        } catch (NoSuchAlgorithmException missing) {
            throw new IllegalStateException("SHA-256 is unavailable", missing);
        }
    }

    @GetMapping("/api/v1/qa/capabilities")
    Capabilities capabilities() {
        return capabilities;
    }

    record Capabilities(String configVersion, QaViews.GenerationCapabilitiesView generationOptionsCapabilities,
            AttachmentLimits attachmentLimits) { }

    record AttachmentLimits(int maxCount, long maxBytes) { }
}
