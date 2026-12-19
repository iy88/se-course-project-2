package io.github.iy88.project2.material.web;

import io.github.iy88.project2.core.security.access.AccessLevel;
import io.github.iy88.project2.core.security.session.SessionAccess;
import io.github.iy88.project2.http.ApiAccess;
import io.github.iy88.project2.http.ApiFailure;
import io.github.iy88.project2.material.access.MaterialAccess;
import io.github.iy88.project2.material.version.MaterialVersions;

import java.time.Clock;
import java.time.Instant;
import java.util.Set;
import java.util.UUID;
import org.springframework.http.HttpStatus;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.RequestAttribute;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

/** Authorized material opening, draft preview and their committed access facts. */
@RestController
@RequestMapping("/api/v1")
@ApiAccess(minimum = AccessLevel.STUDENT)
@MaterialApi
public class MaterialOpenController {
    private static final Set<String> SOURCES = Set.of("COURSE_PAGE", "SECTION_PAGE", "REFERENCE", "DIRECT_LINK");

    private final MaterialAccess access;
    private final MaterialVersions versions;
    private final Clock clock;

    public MaterialOpenController(MaterialAccess access, MaterialVersions versions, Clock clock) {
        this.access = access;
        this.versions = versions;
        this.clock = clock;
    }

    @GetMapping("/materials/{materialId}/open")
    @ApiAccess(minimum = AccessLevel.STUDENT)
    public ResponseEntity<Void> open(@RequestAttribute(ApiAccess.IDENTITY) SessionAccess.Identity identity,
            @PathVariable UUID materialId, @RequestParam(required = false) UUID versionId,
            @RequestParam(required = false) UUID fileId, @RequestParam(required = false) String unitRef,
            @RequestParam(required = false) String source, @RequestParam(required = false) UUID courseId,
            @RequestParam(required = false) UUID sectionId, @RequestParam(required = false) UUID visitId) {
        String resolvedSource = source == null ? "DIRECT_LINK" : source;
        if (!SOURCES.contains(resolvedSource)) {
            throw new ApiFailure(HttpStatus.BAD_REQUEST, "INVALID_SOURCE", "Unknown open source.");
        }
        String url = access.open(identity.accountId(), identity.accessLevel(), materialId, versionId, fileId,
                resolvedSource, courseId, sectionId, visitId, now());
        return MaterialAuthoringController.redirect(url);
    }

    @GetMapping("/courses/{courseId}/sections/{sectionId}/references/{referenceId}/open")
    @ApiAccess(minimum = AccessLevel.STUDENT)
    public ResponseEntity<Void> openReference(
            @RequestAttribute(ApiAccess.IDENTITY) SessionAccess.Identity identity,
            @PathVariable UUID courseId, @PathVariable UUID sectionId, @PathVariable UUID referenceId,
            @RequestParam UUID contentId, @RequestParam(required = false) UUID versionId,
            @RequestParam(required = false) UUID visitId) {
        String url = access.openReference(identity.accountId(), identity.accessLevel(), courseId, contentId,
                sectionId, referenceId, versionId, visitId, now());
        return MaterialAuthoringController.redirect(url);
    }

    @GetMapping("/courses/{courseId}/draft/sections/{sectionId}/references/{referenceId}/preview")
    public ResponseEntity<Void> previewDraftReference(
            @RequestAttribute(ApiAccess.IDENTITY) SessionAccess.Identity identity,
            @PathVariable UUID courseId, @PathVariable UUID sectionId, @PathVariable UUID referenceId,
            @RequestParam UUID contentId, @RequestParam long draftRevision) {
        String url = access.previewDraftReference(identity.accountId(),
                identity.accessLevel() == AccessLevel.ADMIN, courseId, contentId, draftRevision, sectionId,
                referenceId, now());
        return MaterialAuthoringController.redirect(url);
    }

    private Instant now() {
        return clock.instant();
    }
}
