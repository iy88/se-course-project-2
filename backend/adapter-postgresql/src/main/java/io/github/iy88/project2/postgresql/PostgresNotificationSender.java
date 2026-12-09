package io.github.iy88.project2.postgresql;

import org.springframework.jdbc.core.JdbcTemplate;

public final class PostgresNotificationSender {

    private PostgresNotificationSender() {}

    public static void send(JdbcTemplate jdbc, String channel) {
        if (!PostgresNotificationListener.validChannel(channel)) {
            throw new IllegalArgumentException("Invalid PostgreSQL notification channel");
        }
        jdbc.query("SELECT pg_notify(?, '')", result -> null, channel);
    }
}
