package io.github.iy88.project2.material.web;

import io.github.iy88.project2.core.security.access.AccessLevel;
import io.github.iy88.project2.core.security.session.SessionAccess;
import io.github.iy88.project2.http.ApiAccess;
import io.github.iy88.project2.material.kernel.MaterialViews;
import io.github.iy88.project2.material.takedown.MaterialTakedowns;

import java.time.Clock;
import java.time.Instant;
import java.util.UUID;
import org.springframework.http.HttpStatus;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestAttribute;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.ResponseStatus;
import org.springframework.web.bind.annotation.RestController;

/** Takedown request, impact, confirmation, decision and withdrawal. */
@RestController
@RequestMapping("/api/v1")
@ApiAccess(minimum = AccessLevel.TEACHER)
@MaterialApi
public class MaterialTakedownController {
    private final MaterialTakedowns takedowns;
    private final Clock clock;

    public MaterialTakedownController(MaterialTakedowns takedowns, Clock clock) {
        this.takedowns = takedowns;
        this.clock = clock;
    }

    @PostMapping("/materials/{materialId}/takedown-requests")
    @ResponseStatus(HttpStatus.CREATED)
    public MaterialViews.TakedownAccepted request(
            @RequestAttribute(ApiAccess.IDENTITY) SessionAccess.Identity identity,
            @PathVariable UUID materialId, @RequestBody Submission request) {
        return takedowns.request(identity.accountId(), admin(identity), materialId, request.reason(), now());
    }

    @GetMapping("/materials/{materialId}/takedown-requests/{requestId}/impact")
    public MaterialViews.TakedownImpact impact(
            @RequestAttribute(ApiAccess.IDENTITY) SessionAccess.Identity identity,
            @PathVariable UUID materialId, @PathVariable UUID requestId) {
        return takedowns.impact(identity.accountId(), admin(identity), materialId, requestId);
    }

    @PostMapping("/takedown-requests/{requestId}/confirmation")
    public MaterialViews.Takedown confirm(@RequestAttribute(ApiAccess.IDENTITY) SessionAccess.Identity identity,
            @PathVariable UUID requestId, @RequestBody Confirmation request) {
        return takedowns.confirm(identity.accountId(), admin(identity), requestId, request.fingerprint(), now());
    }

    @PostMapping("/takedown-requests/{requestId}/decisions")
    @ApiAccess(minimum = AccessLevel.ADMIN)
    public MaterialViews.TakedownDecided decide(
            @RequestAttribute(ApiAccess.IDENTITY) SessionAccess.Identity identity,
            @PathVariable UUID requestId, @RequestBody Decision request) {
        return takedowns.decide(identity.accountId(), "ADMIN", requestId, request.decision(), request.reason(),
                request.fingerprint(), now());
    }

    @PostMapping("/takedown-requests/{requestId}/withdraw")
    public MaterialViews.Takedown withdraw(@RequestAttribute(ApiAccess.IDENTITY) SessionAccess.Identity identity,
            @PathVariable UUID requestId) {
        return takedowns.withdraw(identity.accountId(), admin(identity), requestId, now());
    }

    private static boolean admin(SessionAccess.Identity identity) {
        return identity.accessLevel() == AccessLevel.ADMIN;
    }

    private Instant now() {
        return clock.instant();
    }

    public record Submission(String reason) { }

    public record Confirmation(String fingerprint) { }

    public record Decision(String decision, String reason, String fingerprint) { }
}
