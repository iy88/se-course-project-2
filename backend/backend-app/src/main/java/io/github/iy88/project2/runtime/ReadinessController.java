package io.github.iy88.project2.runtime;

import io.lettuce.core.api.StatefulRedisConnection;
import java.sql.Connection;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.sql.Statement;
import java.util.List;
import java.util.Map;
import javax.sql.DataSource;
import org.springframework.beans.factory.annotation.Autowired;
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
    private final List<RoleReadiness> roleReadiness;

    ReadinessController(RuntimeReadiness readiness, DataSource dataSource,
            StatefulRedisConnection<String, String> redisConnection) {
        this(readiness, dataSource, redisConnection, List.of());
    }

    @Autowired
    ReadinessController(RuntimeReadiness readiness, DataSource dataSource,
            StatefulRedisConnection<String, String> redisConnection, List<RoleReadiness> roleReadiness) {
        this.readiness = readiness;
        this.dataSource = dataSource;
        this.redisConnection = redisConnection;
        this.roleReadiness = List.copyOf(roleReadiness);
    }

    @GetMapping(path = "/readyz", produces = MediaType.APPLICATION_JSON_VALUE)
    ResponseEntity<Map<String, String>> readiness() {
        boolean ready = readiness.acceptingTraffic() && databaseReady() && redisReady() && roleReady();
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

    private boolean roleReady() {
        for (RoleReadiness check : roleReadiness) {
            try {
                if (!check.ready()) {
                    return false;
                }
            } catch (RuntimeException failure) {
                return false;
            }
        }
        return true;
    }
}
