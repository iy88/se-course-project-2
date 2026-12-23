package io.github.iy88.project2.feedback;

import java.util.Optional;
import java.util.UUID;

/**
 * Display projection of an account that handles feedback. The account module owns the identity
 * data; the application module adapts its public identity port to this interface.
 */
public interface FeedbackActors {
    Optional<Actor> find(UUID accountId);

    record Actor(UUID accountId, String name, String role, String email) { }
}
