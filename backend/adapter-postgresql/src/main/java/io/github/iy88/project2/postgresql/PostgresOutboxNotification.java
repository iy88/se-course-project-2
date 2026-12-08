package io.github.iy88.project2.postgresql;

import java.sql.PreparedStatement;

import jakarta.persistence.EntityManager;
import org.hibernate.Session;

/**
 * Dedicated database-notification boundary. PostgreSQL LISTEN/NOTIFY has no JPQL equivalent;
 * the notify statement is parameterless and runs on the current transaction's connection.
 */
public final class PostgresOutboxNotification {
    private final EntityManager entities;

    public PostgresOutboxNotification(EntityManager entities) {
        this.entities = entities;
    }

    public void outboxChanged() {
        entities.unwrap(Session.class).doWork(connection -> {
            try (PreparedStatement statement = connection.prepareStatement(
                    "SELECT pg_notify(?, '')")) {
                statement.setString(1, PostgresNotificationChannels.OUTBOX);
                statement.execute();
            }
        });
    }
}
