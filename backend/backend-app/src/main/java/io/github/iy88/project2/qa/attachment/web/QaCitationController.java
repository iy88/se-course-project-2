package io.github.iy88.project2.qa.attachment.web;

import io.github.iy88.project2.core.security.access.AccessLevel;
import io.github.iy88.project2.core.security.session.SessionAccess;
import io.github.iy88.project2.http.ApiAccess;
import io.github.iy88.project2.qa.access.QaCitationService;
import java.net.URI;
import java.util.UUID;
import org.springframework.http.HttpStatus;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.RequestAttribute;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

/** QA-08 exact historical citation open. */
@RestController
@RequestMapping("/api/v1")
@ApiAccess(minimum = AccessLevel.STUDENT)
@QaAttachmentApi
public class QaCitationController {
    private final QaCitationService citations;

    public QaCitationController(QaCitationService citations) {
        this.citations = citations;
    }

    @GetMapping("/qa/sessions/{sessionId}/answers/{answerVersionId}/citations/{citationId}/open")
    public ResponseEntity<Void> open(
            @RequestAttribute(ApiAccess.IDENTITY) SessionAccess.Identity identity,
            @PathVariable UUID sessionId, @PathVariable UUID answerVersionId, @PathVariable UUID citationId,
            @RequestParam(required = false) UUID visitId) {
        String url = citations.open(identity.accountId(), identity.accessLevel(), sessionId,
                answerVersionId, citationId, visitId);
        return ResponseEntity.status(HttpStatus.FOUND).location(URI.create(url))
                .header("Cache-Control", "private, no-store").build();
    }
}
