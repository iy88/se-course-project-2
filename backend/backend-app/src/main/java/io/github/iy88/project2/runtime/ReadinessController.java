package io.github.iy88.project2.runtime;

import io.lettuce.core.api.StatefulRedisConnection;
import java.sql.Connection;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.sql.Statement;
import java.util.Map;
import javax.sql.DataSource;
import org.springframework.http.HttpStatus;
import org.springframework.http.MediaType;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.RestController;

@RestController
class ReadinessController {
    private static final String MIGRATION_STATE_SQL =
            "SELECT EXISTS (SELECT 1 FROM public.async_runtime_state WHERE gate_state = 'OPEN')";

    private final RuntimeReadiness readiness;
    private final DataSource dataSource;
    private final StatefulRedisConnection<String, String> redisConnection;

    ReadinessController(RuntimeReadiness readiness, DataSource dataSource,
            StatefulRedisConnection<String, String> redisConnection) {
        this.readiness = readiness;
        this.dataSource = dataSource;
        this.redisConnection = redisConnection;
    }

    @GetMapping(path = "/readyz", produces = MediaType.APPLICATION_JSON_VALUE)
    ResponseEntity<Map<String, String>> readiness() {
        boolean ready = readiness.acceptingTraffic() && databaseReady() && redisReady();
        HttpStatus status = ready ? HttpStatus.OK : HttpStatus.SERVICE_UNAVAILABLE;
        return ResponseEntity.status(status)
                .header("Cache-Control", "no-store")
                .body(Map.of("status", ready ? "UP" : "DOWN"));
    }

    private boolean databaseReady() {
        try (Connection connection = dataSource.getConnection()) {
            if (connection == null || !connection.isValid(2)) {
                return false;
            }
            try (Statement statement = connection.createStatement();
                    ResultSet result = statement.executeQuery(MIGRATION_STATE_SQL)) {
                return result.next() && result.getBoolean(1);
            }
        } catch (SQLException | RuntimeException failure) {
            return false;
        }
    }

    private boolean redisReady() {
        try {
            return "PONG".equals(redisConnection.sync().ping());
        } catch (RuntimeException failure) {
            return false;
        }
    }
}
