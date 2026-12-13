package io.github.iy88.project2.account.enrollment;

import io.github.iy88.project2.account.kernel.AccountEntity;
import io.github.iy88.project2.account.kernel.AccountInvitationEntity;
import io.github.iy88.project2.account.kernel.AccountLifecycleFailure;
import io.github.iy88.project2.account.kernel.AccountLifecycleRepository;
import io.github.iy88.project2.account.kernel.AccountLifecycleRules;
import io.github.iy88.project2.account.kernel.AccountLifecycleViews.Summary;
import io.github.iy88.project2.account.kernel.AccountLifecycleViews.TeacherInvitation;
import io.github.iy88.project2.account.kernel.AccountSessionIdentity.Role;
import io.github.iy88.project2.account.kernel.AccountSessionIdentity.TeacherQualificationStatus;
import io.github.iy88.project2.account.teacher.TeacherApplications;
import io.github.iy88.project2.account.verification.AccountEmailCodes.Purpose;
import io.github.iy88.project2.account.verification.AccountEmailCodes;
import io.github.iy88.project2.account.verification.AccountVerificationSettings;

import java.time.Instant;
import java.util.UUID;

import org.springframework.beans.factory.ObjectProvider;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

@Service
public class AccountEnrollment {
    private static final InvitationStatus INVALID_INVITATION = new InvitationStatus("INVALID", null);
    private final AccountLifecycleRepository accounts;
    private final TeacherApplications teachers;
    private final ObjectProvider<AccountEmailCodes> codes;
    private final AccountVerificationSettings settings;

    AccountEnrollment(AccountLifecycleRepository accounts, TeacherApplications teachers,
            ObjectProvider<AccountEmailCodes> codes, AccountVerificationSettings settings) {
        this.accounts = accounts;
        this.teachers = teachers;
        this.codes = codes;
        this.settings = settings;
    }

    @Transactional
    public Summary register(CreationRequest request, EntryContext entry) {
        String email = AccountLifecycleRules.email(request.email());
        String displayName = AccountLifecycleRules.name(request.displayName());
        AccountLifecycleRules.requireCode(request.verificationCode());
        String entryNonce = limitingNonce(entry, email);
        String encodedPassword = AccountLifecycleRules.encodePassword(request.password());
        accounts.lockEmail(email);
        requireUnoccupied(email);
        Instant now = Instant.now();
        if (accounts.activeInvitation(email, true, now).isPresent()) {
            throw AccountLifecycleRules.conflict("INVITATION_CONFLICT", "Use the invitation for this address.");
        }
        consume(email, Purpose.REGISTER, null, entryNonce, request.verificationCode());
        return createAccount(email, displayName, encodedPassword, Role.STUDENT, now).summary();
    }

    @Transactional
    public TeacherInvitation inviteTeacher(UUID actor, String address) {
        String email = AccountLifecycleRules.email(address);
        accounts.lockEmail(email);
        AccountLifecycleRules.requireAdmin(accounts.requireAccount(actor, true));
        requireUnoccupied(email);
        // Sampled once the email lock is held: waiting for it may cross the previous expiry.
        Instant now = Instant.now();
        var previous = accounts.openInvitation(email, true).orElse(null);
        if (previous != null && previous.expiresAt().isAfter(now)) {
            if (previous.role() != Role.TEACHER) {
                throw AccountLifecycleRules.conflict("INVITATION_CONFLICT", "An invitation already exists.");
            }
            return previous.view(now);
        }
        if (previous != null) {
            accounts.expireBeforeReplacement(previous);
        }
        var expiresAt = now.plus(settings.invitationTtl());
        var invitation = new AccountInvitationEntity(email, Role.TEACHER, actor, now, expiresAt);
        accounts.create(invitation);
        codes().initialInvitation(email, Purpose.INVITE_TEACHER, invitation.id(), invitation.expiresAt());
        invitation.markInitialDeliveryQueued(now);
        return invitation.view(now);
    }

    @Transactional(readOnly = true)
    public InvitationStatus invitationStatus(String token) {
        return codes().invitationState(token)
                .map(state -> new InvitationStatus(state.expired() ? "EXPIRED" : "ACTIVE",
                        invitationRole(state.purpose())))
                .orElse(INVALID_INVITATION);
    }

    @Transactional
    public ResendCooldown resendInvitation(String token, String email, EntryContext entry) {
        AccountEmailCodes port = codes();
        String nonce = port.entryNonce(entry.token(), entry.csrf());
        long seconds = port.resendExpiredInvitation(token, email, nonce, entry.clientIp());
        if (seconds == 0) {
            throw AccountLifecycleRules.invitationInvalid();
        }
        return new ResendCooldown(seconds);
    }

    @Transactional
    public Summary activate(ActivationRequest request, EntryContext entry) {
        AccountEmailCodes port = codes();
        String nonce = port.entryNonce(entry.token(), entry.csrf());
        port.checkInvitationEntryLimit(nonce, entry.clientIp());
        Purpose expected = invitationPurpose(request.inviteRole());
        var credential = port.findInvitation(request.token())
                .orElseThrow(AccountLifecycleRules::invitationInvalid);
        String email = credential.email();
        port.checkInvitationEmailLimit(email);
        if (credential.purpose() != expected) {
            throw AccountLifecycleRules.invitationInvalid();
        }
        String name = AccountLifecycleRules.name(request.displayName());
        String password = AccountLifecycleRules.encodePassword(request.password());
        if (credential.purpose() == Purpose.INVITE_ADMIN) {
            accounts.lockAdminSet();
        }
        accounts.lockEmail(email);
        Instant now = Instant.now();
        // The email lock serializes invitation changes while the inviter account is locked first.
        var observed = accounts.activeInvitation(email, false, now)
                .filter(invite -> invite.id().equals(credential.invitationId()) && invite.role() == request.inviteRole())
                .orElseThrow(AccountLifecycleRules::invitationInvalid);
        Role role = observed.role();
        AccountEntity inviter = lockInviter(observed, role);
        var invitation = accounts.activeInvitation(email, true, now).filter(i -> i.id().equals(observed.id()))
                .orElseThrow(AccountLifecycleRules::invitationInvalid);
        requireUnoccupied(email);
        if (!port.consumeInvitation(credential, nonce, request.token())) {
            throw AccountLifecycleRules.invitationInvalid();
        }
        AccountEntity account = createAccount(email, name, password, invitation.role(), now);
        invitation.accept(account.id(), now);
        if (invitation.role() == Role.TEACHER) {
            teachers.recordTeacherInvitation(account, inviter, now);
        }
        return account.summary();
    }

    private static Purpose invitationPurpose(Role role) {
        if (role == Role.TEACHER) {
            return Purpose.INVITE_TEACHER;
        }
        if (role == Role.ADMIN) {
            return Purpose.INVITE_ADMIN;
        }
        throw AccountLifecycleFailure.input("inviteRole");
    }

    private static Role invitationRole(Purpose purpose) {
        return switch (purpose) {
            case INVITE_TEACHER -> Role.TEACHER;
            case INVITE_ADMIN -> Role.ADMIN;
            default -> null;
        };
    }

    private AccountEntity lockInviter(AccountInvitationEntity invitation, Role role) {
        if (role != Role.TEACHER) {
            return null;
        }
        return accounts.account(invitation.inviterAccountId(), true).filter(AccountEntity::enabled)
                .filter(account -> account.role() == Role.ADMIN)
                .orElseThrow(AccountLifecycleRules::invitationInvalid);
    }

    private AccountEntity createAccount(String email, String name, String password, Role role, Instant now) {
        var qualification = role == Role.STUDENT ? TeacherQualificationStatus.NONE : TeacherQualificationStatus.APPROVED;
        var account = new AccountEntity(UUID.randomUUID(), email, name, password, role, qualification, now);
        accounts.create(account);
        return account;
    }

    private void requireUnoccupied(String email) {
        if (accounts.accountByEmail(email, false).isPresent()) {
            throw AccountLifecycleRules.conflict("EMAIL_IN_USE", "This address is already registered.");
        }
    }

    private String limitingNonce(EntryContext entry, String email) {
        AccountEmailCodes port = codes();
        String nonce = port.entryNonce(entry.token(), entry.csrf());
        port.checkEntryMutationLimit(nonce, entry.clientIp(), email);
        return nonce;
    }

    private void consume(String email, Purpose purpose, UUID invitationId, String entryNonce, String code) {
        AccountEmailCodes port = codes();
        if (!port.consumeEntry(email, purpose, invitationId, entryNonce, code)) {
            throw AccountLifecycleRules.verificationInvalid();
        }
    }

    private AccountEmailCodes codes() {
        AccountEmailCodes port = codes.getIfAvailable();
        if (port == null) {
            throw AccountLifecycleFailure.unavailable();
        }
        return port;
    }

    public record CreationRequest(String email, String verificationCode, String displayName, String password) {}

    public record ActivationRequest(String token, Role inviteRole, String displayName, String password) {}

    public record InvitationStatus(String status, Role inviteRole) { }

    public record ResendCooldown(long resendAfterSeconds) { }

    public record EntryContext(String token, String csrf, String clientIp) {}
}
