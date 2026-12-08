package io.github.iy88.project2.core.security.access;

import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import org.junit.jupiter.api.Test;

class AccessLevelTest {

    @Test
    void pendingTeacherRetainsStudentAccessWithoutGrantingTeacherAccess() {
        assertTrue(AccessLevel.PENDING_TEACHER.grants(AccessLevel.PENDING_TEACHER));
        assertTrue(AccessLevel.PENDING_TEACHER.grants(AccessLevel.STUDENT));
        assertFalse(AccessLevel.PENDING_TEACHER.grants(AccessLevel.TEACHER));
        assertFalse(AccessLevel.PENDING_TEACHER.grants(AccessLevel.ADMIN));
    }
}
