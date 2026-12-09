package io.github.iy88.project2.account.kernel;

/**
 * An account row selected with a row lock for credential verification.
 */
public record LockedAccount(AccountRecord identity, String passwordHash, boolean emailVerified) {}
