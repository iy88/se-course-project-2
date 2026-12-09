package io.github.iy88.project2.core.security.access;

public enum AccessLevel {
    PENDING_TEACHER,
    STUDENT,
    TEACHER,
    ADMIN;

    public boolean grants(AccessLevel required) {
        if (this == PENDING_TEACHER && required == STUDENT) {
            return true;
        }
        return compareTo(required) >= 0;
    }
}
