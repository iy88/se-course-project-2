package io.github.iy88.project2.qa.attachment.web;

import io.github.iy88.project2.core.security.access.AccessLevel;
import io.github.iy88.project2.core.security.session.SessionAccess;
import io.github.iy88.project2.http.ApiAccess;
import io.github.iy88.project2.qa.QaViews;
import io.github.iy88.project2.qa.attachment.QaAttachmentFailure;
import io.github.iy88.project2.qa.attachment.QaAttachmentService;
import java.net.URI;
import java.util.UUID;
import org.springframework.http.HttpStatus;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestAttribute;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.ResponseStatus;
import org.springframework.web.bind.annotation.RestController;

/** QA-10, QA-11 and QA-12 temporary attachment endpoints. */
@RestController
@RequestMapping("/api/v1")
@ApiAccess(minimum = AccessLevel.STUDENT)
@QaAttachmentApi
public class QaAttachmentController {
    private final QaAttachmentService attachments;

    public QaAttachmentController(QaAttachmentService attachments) {
        this.attachments = attachments;
    }

    @PostMapping("/qa/sessions/{sessionId}/attachments/uploads")
    @ResponseStatus(HttpStatus.CREATED)
    public QaAttachmentService.UploadTicket begin(
            @RequestAttribute(ApiAccess.IDENTITY) SessionAccess.Identity identity,
            @PathVariable UUID sessionId, @RequestBody BeginUploadRequest request) {
        if (request == null || request.fileSpec() == null) {
            throw QaAttachmentFailure.invalidRequest("The upload request is incomplete.");
        }
        var spec = request.fileSpec();
        var fileSpec = new QaAttachmentService.FileSpec(spec.mediaType(), spec.sizeBytes(),
                spec.checksumAlgorithm(), spec.checksum());
        return attachments.beginUpload(identity.accountId(), sessionId,
                new QaAttachmentService.BeginUpload(request.requestId(), request.filename(), fileSpec));
    }

    @PostMapping("/qa/sessions/{sessionId}/attachments/uploads/{uploadId}/confirm")
    public QaViews.AttachmentView confirm(
            @RequestAttribute(ApiAccess.IDENTITY) SessionAccess.Identity identity,
            @PathVariable UUID sessionId, @PathVariable UUID uploadId) {
        return attachments.confirmUpload(identity.accountId(), sessionId, uploadId);
    }

    @GetMapping("/qa/sessions/{sessionId}/attachments/{attachmentId}/open")
    public ResponseEntity<Void> open(@RequestAttribute(ApiAccess.IDENTITY) SessionAccess.Identity identity,
            @PathVariable UUID sessionId, @PathVariable UUID attachmentId) {
        String url = attachments.openAttachment(identity.accountId(), sessionId, attachmentId);
        return ResponseEntity.status(HttpStatus.FOUND).location(URI.create(url))
                .header("Cache-Control", "private, no-store").build();
    }

    public record BeginUploadRequest(UUID requestId, String filename, FileSpecRequest fileSpec) { }

    public record FileSpecRequest(String mediaType, long sizeBytes, String checksumAlgorithm, String checksum) { }
}
