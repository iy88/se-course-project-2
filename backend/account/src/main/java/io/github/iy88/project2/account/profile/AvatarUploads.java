package io.github.iy88.project2.account.profile;

import io.github.iy88.project2.account.kernel.AccountEntity;
import io.github.iy88.project2.account.kernel.AccountLifecycleFailure;
import io.github.iy88.project2.account.kernel.AccountLifecycleRules;
import io.github.iy88.project2.account.kernel.AccountLifecycleViews.Profile;

import java.io.IOException;
import java.time.Duration;
import java.time.Instant;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.UUID;

import jakarta.persistence.EntityManager;
import jakarta.persistence.LockModeType;
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

@Service
public class AvatarUploads {
    private static final Duration TICKET_LIFE = Duration.ofMinutes(10);
    private static final Duration READ_LIFE = Duration.ofMinutes(5);
    private static final int MAX_BYTES = 5 * 1024 * 1024;
    private static final Set<String> MEDIA_TYPES = Set.of("image/png", "image/jpeg", "image/webp");
    private final OwnAccountProfile profiles;
    private final EntityManager em;
    private final AccountAvatarCleanupRepository cleanupRows;
    private final AccountAvatarCleanupTasks cleanupTasks;
    private final ObjectProvider<AccountAvatarStorage> storage;

    AvatarUploads(OwnAccountProfile profiles, EntityManager em, AccountAvatarCleanupRepository cleanupRows,
            AccountAvatarCleanupTasks cleanupTasks, ObjectProvider<AccountAvatarStorage> storage) {
        this.profiles = profiles;
        this.em = em;
        this.cleanupRows = cleanupRows;
        this.cleanupTasks = cleanupTasks;
        this.storage = storage;
    }

    @Transactional
    public Ticket begin(UUID actor, UploadRequest request) {
        String checksum = validate(request);
        currentAccount(actor, LockModeType.PESSIMISTIC_WRITE);
        Instant now = Instant.now();
        var upload = em.createQuery("""
                FROM AvatarUploadEntity u WHERE u.accountId = :actor AND u.requestId = :requestId
                """, AvatarUploadEntity.class).setParameter("actor", actor).setParameter("requestId", request.requestId())
                .getResultList().stream().findFirst().orElseGet(() -> create(actor, request, checksum, now));
        if (!upload.matches(request, checksum)) {
            throw AccountLifecycleRules.conflict("IDEMPOTENCY_CONFLICT", "Use a new request for a different image.");
        }
        if (!upload.expiresAt().isAfter(now) || upload.receiptId() != null) {
            throw AccountLifecycleRules.conflict("AVATAR_UPLOAD_EXPIRED", "Start a new upload.");
        }
        var signed = storage().signUpload(AvatarObjectKeys.staging(upload.id()), upload.mediaType(),
                upload.size(), upload.expiresAt());
        return new Ticket(upload.id(), signed.url(), signed.headers(), upload.expiresAt());
    }

    private AvatarUploadEntity create(UUID actor, UploadRequest request, String checksum, Instant now) {
        var created = new AvatarUploadEntity(actor, request, checksum, now.plus(TICKET_LIFE));
        em.persist(created);
        cleanupRows.enqueue(AvatarObjectKeys.staging(created.id()), created.expiresAt().plusSeconds(30));
        return created;
    }

    @Transactional
    public Receipt confirm(UUID actor, UUID uploadId) {
        currentAccount(actor, LockModeType.PESSIMISTIC_WRITE);
        var upload = em.find(AvatarUploadEntity.class, uploadId, LockModeType.PESSIMISTIC_WRITE);
        if (upload == null || !upload.owns(actor)) {
            throw notFound();
        }
        if (upload.receiptId() != null) {
            return new Receipt(upload.receiptId());
        }
        Instant now = Instant.now();
        if (!upload.expiresAt().isAfter(now)) {
            throw AccountLifecycleRules.conflict("AVATAR_UPLOAD_EXPIRED", "Start a new upload.");
        }
        AccountAvatarStorage avatarStorage = storage();
        byte[] bytes = read(avatarStorage, upload);
        byte[] clean = AvatarContent.normalize(bytes, upload.mediaType(), upload.size(), upload.sha256());
        cleanupRows.enqueueIndependently(AvatarObjectKeys.processed(upload.id()),
                upload.expiresAt().plusSeconds(30));
        avatarStorage.putPng(AvatarObjectKeys.processed(upload.id()), clean);
        upload.confirm(now);
        return new Receipt(upload.id());
    }

    @Transactional
    public Profile bind(UUID actor, UUID receiptId, Long revision) {
        if (receiptId == null) {
            throw AccountLifecycleFailure.input("uploadReceiptId");
        }
        var account = profiles.lockCurrent(actor, revision);
        var upload = em.createQuery("""
                FROM AvatarUploadEntity u WHERE u.id = :receipt AND u.accountId = :actor
                """, AvatarUploadEntity.class).setParameter("receipt", receiptId).setParameter("actor", actor)
                .setLockMode(LockModeType.PESSIMISTIC_WRITE).getResultList().stream().findFirst()
                .orElseThrow(() -> AccountLifecycleFailure.input("uploadReceiptId"));
        Instant now = Instant.now();
        if (!upload.canBind(now)) {
            throw AccountLifecycleRules.conflict("AVATAR_UPLOAD_EXPIRED", "Start a new upload.");
        }
        if (account.avatarObjectId() != null) {
            scheduleRemovedAvatar(account.avatarObjectId(), now);
        }
        cleanupRows.deleteByObjectKey(AvatarObjectKeys.processed(upload.id()));
        account.changeAvatar(upload.id(), now);
        upload.bind(now);
        return account.profile();
    }

    @Transactional
    public void delete(UUID actor, long revision) {
        var account = profiles.lockCurrent(actor, revision);
        if (account.avatarObjectId() != null) {
            Instant now = Instant.now();
            scheduleRemovedAvatar(account.avatarObjectId(), now);
            account.changeAvatar(null, now);
        }
    }

    @Transactional(readOnly = true)
    public ReadUrl read(UUID actor) {
        var account = currentAccount(actor, LockModeType.NONE);
        return read(account);
    }

    @Transactional(readOnly = true)
    public ReadUrl readForAdministration(UUID accountId) {
        var account = em.find(AccountEntity.class, accountId, LockModeType.NONE);
        if (account == null) {
            throw new AccountLifecycleFailure(404, "ACCOUNT_NOT_FOUND", "Account not found.");
        }
        return read(account);
    }

    private ReadUrl read(AccountEntity account) {
        if (account.avatarObjectId() == null) {
            throw notFound();
        }
        Instant expiresAt = Instant.now().plus(READ_LIFE);
        return new ReadUrl(storage().signRead(AvatarObjectKeys.processed(account.avatarObjectId()), expiresAt),
                expiresAt);
    }

    private AccountEntity currentAccount(UUID actor, LockModeType lock) {
        var account = em.find(AccountEntity.class, actor, lock);
        if (account == null) {
            throw new AccountLifecycleFailure(401, "AUTHENTICATION_REQUIRED", "Sign in to continue.");
        }
        AccountLifecycleRules.requireEnabled(account);
        return account;
    }

    private static byte[] read(AccountAvatarStorage storage, AvatarUploadEntity upload) {
        try {
            return storage.readBounded(AvatarObjectKeys.staging(upload.id()), MAX_BYTES + 1);
        } catch (java.io.FileNotFoundException missing) {
            throw new AccountLifecycleFailure(422, "INPUT_INVALID", "Upload the image before confirming.");
        } catch (IOException unavailable) {
            throw AccountLifecycleFailure.unavailable();
        }
    }

    private void scheduleRemovedAvatar(UUID avatarObjectId, Instant now) {
        String objectKey = AvatarObjectKeys.processed(avatarObjectId);
        var cleanup = cleanupRows.enqueue(objectKey, now);
        cleanupTasks.schedule(cleanup.id(), objectKey, cleanup.attempts() + 1, cleanup.availableAt());
    }

    private AccountAvatarStorage storage() {
        var adapter = storage.getIfAvailable();
        if (adapter == null) {
            throw AccountLifecycleFailure.unavailable();
        }
        return adapter;
    }

    private static String validate(UploadRequest request) {
        if (request.requestId() == null) {
            throw AccountLifecycleFailure.input("requestId");
        }
        if (request.sizeBytes() < 1 || request.sizeBytes() > MAX_BYTES) {
            throw AccountLifecycleFailure.input("sizeBytes");
        }
        if (request.mediaType() == null || !MEDIA_TYPES.contains(request.mediaType())) {
            throw AccountLifecycleFailure.input("mediaType");
        }
        if (!"SHA-256".equalsIgnoreCase(request.checksumAlgorithm()) || request.checksum() == null
                || !request.checksum().matches("[0-9A-Fa-f]{64}")) {
            throw AccountLifecycleFailure.input("checksum");
        }
        return request.checksum().toLowerCase(Locale.ROOT);
    }

    private static AccountLifecycleFailure notFound() {
        return new AccountLifecycleFailure(404, "AVATAR_NOT_FOUND", "Avatar not found.");
    }

    public record UploadRequest(UUID requestId, int sizeBytes, String mediaType, String checksumAlgorithm,
            String checksum) {}

    public record Ticket(UUID uploadId, String putUrl, Map<String, String> requiredHeaders, Instant expiresAt) {}

    public record Receipt(UUID uploadReceiptId) {}

    public record ReadUrl(String url, Instant expiresAt) {}
}
