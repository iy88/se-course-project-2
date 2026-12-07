package io.github.iy88.project2.account;

/**
 * An account row selected with a row lock for credential verification.
 */
record LockedAccount(AccountRecord identity, String passwordHash, boolean emailVerified) {}
