package io.github.iy88.project2.notification.runtime;

import io.github.iy88.project2.course.CourseAccountNames;
import io.github.iy88.project2.feedback.FeedbackActors;
import io.github.iy88.project2.feedback.FeedbackEligibility;
import io.github.iy88.project2.notification.ActiveAdministratorReader;
import java.util.Collection;
import java.util.Collections;
import java.util.HashMap;
import java.util.HashSet;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.TreeSet;
import java.util.UUID;

/** Explicit account port fixture for real course and feedback service integration scenarios. */
final class NotificationAccountFixture implements CourseAccountNames, ActiveAdministratorReader,
        FeedbackActors, FeedbackEligibility {
    private final Map<UUID, String> names = new HashMap<>();
    private final Map<UUID, String> roles = new HashMap<>();
    private final Set<UUID> eligibleHandlers = new HashSet<>();
    private final Set<UUID> administrators = new TreeSet<>();

    UUID teacher(String name) {
        return register(name, "teacher", true, false);
    }

    UUID student(String name) {
        return register(name, "student", false, false);
    }

    UUID administrator(String name) {
        return register(name, "admin", true, true);
    }

    void eligibleHandler(UUID accountId, boolean eligible) {
        if (eligible) {
            eligibleHandlers.add(accountId);
        } else {
            eligibleHandlers.remove(accountId);
        }
    }

    @Override
    public Map<UUID, String> displayNames(Collection<UUID> accountIds) {
        Map<UUID, String> visible = new HashMap<>();
        for (UUID accountId : accountIds) {
            if (names.containsKey(accountId)) {
                visible.put(accountId, names.get(accountId));
            }
        }
        return visible;
    }

    @Override
    public boolean eligibleMaintainer(UUID accountId) {
        return eligibleHandlers.contains(accountId) || administrators.contains(accountId);
    }

    @Override
    public boolean administrator(UUID accountId) {
        return administrators.contains(accountId);
    }

    @Override
    public Set<UUID> listActiveAdministratorIds() {
        return Collections.unmodifiableSet(new TreeSet<>(administrators));
    }

    @Override
    public Optional<Actor> find(UUID accountId) {
        if (!roles.containsKey(accountId)) {
            return Optional.empty();
        }
        return Optional.of(new Actor(accountId, names.get(accountId), roles.get(accountId),
                accountId + "@example.test"));
    }

    @Override
    public boolean eligibleHandler(UUID accountId) {
        return eligibleHandlers.contains(accountId) || administrators.contains(accountId);
    }

    private UUID register(String name, String role, boolean eligible, boolean administrator) {
        UUID accountId = UUID.randomUUID();
        names.put(accountId, name);
        roles.put(accountId, role);
        if (eligible) {
            eligibleHandlers.add(accountId);
        }
        if (administrator) {
            administrators.add(accountId);
        }
        return accountId;
    }
}
