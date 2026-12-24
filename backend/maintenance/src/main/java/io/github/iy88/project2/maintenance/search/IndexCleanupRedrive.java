package io.github.iy88.project2.maintenance.search;

import io.github.iy88.project2.maintenance.config.DatabaseSettings;
import java.sql.SQLException;
import java.util.UUID;

public final class IndexCleanupRedrive {
    private IndexCleanupRedrive() {}

    public static long request(DatabaseSettings settings, String scope, long attempt, UUID epoch,
            String operator, String reason) throws SQLException {
        if (scope.isBlank() || attempt <= 0 || operator.isBlank() || operator.length() > 128
                || reason.isBlank() || reason.length() > 500) {
            throw new IllegalArgumentException("Invalid task key, failed attempt, operator or reason");
        }
        try (var connection = settings.ownerDataSource().getConnection();
                var statement = connection.prepareStatement(
                        "SELECT project2_maintenance.redrive_index_cleanup(?, ?, ?, ?, ?)")) {
            statement.setString(1, scope);
            statement.setLong(2, attempt);
            statement.setObject(3, epoch);
            statement.setString(4, operator.strip());
            statement.setString(5, reason.strip());
            try (var rows = statement.executeQuery()) {
                rows.next();
                long next = rows.getLong(1);
                if (rows.wasNull()) {
                    throw new IllegalStateException("No eligible failed task in the requested recovery epoch");
                }
                return next;
            }
        }
    }
}
