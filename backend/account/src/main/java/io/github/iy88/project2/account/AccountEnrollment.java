package io.github.iy88.project2.account;

import java.time.Duration;
import java.time.Instant;
import java.util.UUID;

import io.github.iy88.project2.account.AccountEmailCodes.Purpose;
import io.github.iy88.project2.account.AccountLifecycleViews.Invitation;
import io.github.iy88.project2.account.AccountLifecycleViews.Summary;
import io.github.iy88.project2.account.AccountSessionIdentity.Role;
import io.github.iy88.project2.account.AccountSessionIdentity.TeacherQualificationStatus;
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

@Service
public class AccountEnrollment {
    private static final Duration INVITATION_LIFETIME = Duration.ofDays(1);
    private final AccountLifecycleRepository accounts;
    private final TeacherApplications teachers;
    private final ObjectProvider<AccountEmailCodes> codes;

    AccountEnrollment(AccountLifecycleRepository accounts, TeacherApplications teachers,
            ObjectProvider<AccountEmailCodes> codes) {
        this.accounts = accounts;
        this.teachers = teachers;
        this.codes = codes;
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
    public Invitation inviteTeacher(UUID actor, String address) {
        String email = AccountLifecycleRules.email(address);
        Instant now = Instant.now();
        accounts.lockEmail(email);
        AccountAdministration.requireAdmin(accounts.requireAccount(actor, true));
        requireUnoccupied(email);
        var previous = accounts.openInvitation(email, true).orElse(null);
        if (previous != null && previous.expiresAt().isAfter(now)) {
            if (previous.role() != Role.TEACHER) {
                throw AccountLifecycleRules.conflict("INVITATION_CONFLICT", "An invitation already exists.");
            }
            return previous.view();
        }
        if (previous != null) {
            previous.expire();
        }
        var invitation = new AccountInvitationEntity(email, Role.TEACHER, actor, now, now.plus(INVITATION_LIFETIME));
        accounts.create(invitation);
        codes().initialInvitation(email, Purpose.INVITE_TEACHER, invitation.id(), invitation.expiresAt());
        invitation.markInitialDeliveryQueued(now);
        return invitation.view();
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

    public record EntryContext(String token, String csrf, String clientIp) {}
}
