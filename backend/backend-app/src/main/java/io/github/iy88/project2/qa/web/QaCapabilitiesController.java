package io.github.iy88.project2.qa.web;

import io.github.iy88.project2.http.ApiAccess;
import io.github.iy88.project2.qa.QaGenerationOptions;
import io.github.iy88.project2.qa.QaViews;
import io.github.iy88.project2.qa.attachment.QaAttachmentPorts;
import io.github.iy88.project2.qa.attachment.QaAttachmentService;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.RestController;

/** Settings for the composer, available without creating a conversation. */
@RestController
@ApiAccess(ApiAccess.Mode.SESSION)
public class QaCapabilitiesController {
    private final Capabilities capabilities;

    public QaCapabilitiesController(QaGenerationOptions.Policy policy, QaAttachmentPorts attachments,
            QaAttachmentService uploads) {
        capabilities = new Capabilities(QaGenerationOptions.capabilities(policy),
                new AttachmentLimits(attachments.maxCount(), uploads.maxBytes()));
    }

    @GetMapping("/api/v1/qa/capabilities")
    Capabilities capabilities() {
        return capabilities;
    }

    record Capabilities(QaViews.GenerationCapabilitiesView generationOptionsCapabilities,
            AttachmentLimits attachmentLimits) { }

    record AttachmentLimits(int maxCount, long maxBytes) { }
}
