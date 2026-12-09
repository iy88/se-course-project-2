package io.github.iy88.project2.account.profile;

import io.github.iy88.project2.account.support.AccountLifecycleApi;

import io.github.iy88.project2.account.kernel.AccountLifecycleViews.Profile;
import io.github.iy88.project2.account.profile.AvatarUploads.ReadUrl;
import io.github.iy88.project2.account.profile.AvatarUploads.Receipt;
import io.github.iy88.project2.account.profile.AvatarUploads.Ticket;
import io.github.iy88.project2.account.profile.AvatarUploads.UploadRequest;
import io.github.iy88.project2.account.profile.AvatarUploads;
import io.github.iy88.project2.account.profile.OwnAccountProfile;
import io.github.iy88.project2.account.support.AccountLifecycleRequests;
import io.github.iy88.project2.core.security.session.SessionAccess.Identity;
import io.github.iy88.project2.http.ApiAccess;

import java.util.UUID;

import org.springframework.http.HttpStatus;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.DeleteMapping;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PatchMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.PutMapping;
import org.springframework.web.bind.annotation.RequestAttribute;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestHeader;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.ResponseStatus;
import org.springframework.web.bind.annotation.RestController;

@RestController
@AccountLifecycleApi
@RequestMapping("/api/v1/account/profile")
public class OwnAccountProfileController {
    private final OwnAccountProfile profiles;
    private final AvatarUploads avatars;

    public OwnAccountProfileController(OwnAccountProfile profiles, AvatarUploads avatars) {
        this.profiles = profiles;
        this.avatars = avatars;
    }

    @GetMapping
    ResponseEntity<Profile> get(@RequestAttribute(ApiAccess.IDENTITY) Identity identity) {
        return etag(profiles.get(identity.accountId()));
    }

    @PatchMapping
    ResponseEntity<Profile> edit(@RequestAttribute(ApiAccess.IDENTITY) Identity identity,
            @RequestBody DisplayName input) {
        return etag(profiles.update(identity.accountId(), input.displayName(), input.expectedRevision()));
    }

    @PutMapping("/avatar")
    ResponseEntity<Profile> setAvatar(@RequestAttribute(ApiAccess.IDENTITY) Identity identity,
            @RequestBody Binding input) {
        return etag(avatars.bind(identity.accountId(), input.uploadReceiptId(), input.expectedRevision()));
    }

    @DeleteMapping("/avatar")
    @ResponseStatus(HttpStatus.NO_CONTENT)
    void removeAvatar(@RequestAttribute(ApiAccess.IDENTITY) Identity identity,
            @RequestHeader(value = "If-Match", required = false) String match) {
        avatars.delete(identity.accountId(), AccountLifecycleRequests.readRevision(match));
    }

    @GetMapping("/avatar")
    ReadUrl avatar(@RequestAttribute(ApiAccess.IDENTITY) Identity identity) {
        return avatars.read(identity.accountId());
    }

    @PostMapping("/avatar-uploads")
    @ResponseStatus(HttpStatus.CREATED)
    Ticket issue(@RequestAttribute(ApiAccess.IDENTITY) Identity identity, @RequestBody UploadRequest input) {
        return avatars.begin(identity.accountId(), input);
    }

    @PostMapping("/avatar-uploads/{uploadId}/confirm")
    Receipt confirm(@RequestAttribute(ApiAccess.IDENTITY) Identity identity, @PathVariable UUID uploadId) {
        return avatars.confirm(identity.accountId(), uploadId);
    }

    private static ResponseEntity<Profile> etag(Profile profile) {
        return ResponseEntity.ok().eTag(Long.toString(profile.revision())).body(profile);
    }

    record DisplayName(String displayName, Long expectedRevision) {}

    record Binding(UUID uploadReceiptId, Long expectedRevision) {}
}
