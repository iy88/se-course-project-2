package io.github.iy88.project2.runtime;

/** Additional role-specific readiness required before a process receives traffic or publishes. */
interface RoleReadiness {
    boolean ready();
}
