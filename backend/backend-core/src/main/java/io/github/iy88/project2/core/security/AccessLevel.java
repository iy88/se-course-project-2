package io.github.iy88.project2.core.security;

public enum AccessLevel {
    PENDING_TEACHER,
    STUDENT,
    TEACHER,
    ADMIN;

    public boolean grants(AccessLevel required) {
        return compareTo(required) >= 0;
    }
}
