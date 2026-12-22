package io.github.iy88.project2.runtime;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

import io.lettuce.core.api.StatefulRedisConnection;
import io.lettuce.core.api.sync.RedisCommands;
import java.sql.Connection;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.sql.Statement;
import java.util.List;
import javax.sql.DataSource;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.boot.test.context.runner.ApplicationContextRunner;
import org.springframework.http.HttpStatus;

class ReadinessControllerTest {
    private RuntimeReadiness readiness;
    private DataSource dataSource;
    private Connection connection;
    private Statement statement;
    private ResultSet migrationState;
    private StatefulRedisConnection<String, String> redisConnection;
    private RedisCommands<String, String> redisCommands;
    private ReadinessController controller;

    @BeforeEach
    @SuppressWarnings("unchecked")
    void setUp() throws Exception {
        readiness = new RuntimeReadiness();
        readiness.markReady();
        dataSource = mock(DataSource.class);
        connection = mock(Connection.class);
        statement = mock(Statement.class);
        migrationState = mock(ResultSet.class);
        redisConnection = mock(StatefulRedisConnection.class);
        redisCommands = mock(RedisCommands.class);
        when(dataSource.getConnection()).thenReturn(connection);
        when(connection.isValid(2)).thenReturn(true);
        when(connection.createStatement()).thenReturn(statement);
        when(statement.executeQuery(anyString())).thenReturn(migrationState);
        when(migrationState.next()).thenReturn(true);
        when(migrationState.getBoolean(1)).thenReturn(true);
        when(redisConnection.sync()).thenReturn(redisCommands);
        when(redisCommands.ping()).thenReturn("PONG");
        controller = new ReadinessController(readiness, dataSource, redisConnection, List.of());
    }

    @Test
    void isUpWhenLifecycleDatabaseMigrationsAndRedisAreReady() {
        var response = controller.readiness();
        assertThat(response.getStatusCode()).isEqualTo(HttpStatus.OK);
        assertThat(response.getBody()).containsEntry("status", "UP");
        assertThat(response.getHeaders().getCacheControl()).contains("no-store");
    }

    @Test
    void isDownBeforeApplicationReadyAndWhileShuttingDown() throws Exception {
        readiness.markStopping();
        var response = controller.readiness();
        assertThat(response.getStatusCode()).isEqualTo(HttpStatus.SERVICE_UNAVAILABLE);
        assertThat(response.getBody()).containsEntry("status", "DOWN");
        verify(dataSource, never()).getConnection();
        verify(redisConnection, never()).sync();
    }

    @Test
    void isDownWhenDatabaseValidationFails() throws Exception {
        when(connection.isValid(2)).thenReturn(false);
        assertDown();
    }

    @Test
    void isDownWhenDatabaseConnectionFails() throws Exception {
        when(dataSource.getConnection()).thenThrow(new SQLException("unavailable"));
        assertDown();
    }

    @Test
    void isDownWhenMigrationStateIsMissing() throws Exception {
        when(migrationState.getBoolean(1)).thenReturn(false);
        assertDown();
    }

    @Test
    void isDownWhenMigrationQueryFails() throws Exception {
        when(statement.executeQuery(anyString())).thenThrow(new SQLException("missing table"));
        assertDown();
    }

    @Test
    void isDownWhenRedisPingFailsOrDoesNotReturnPong() {
        when(redisCommands.ping()).thenReturn("NOPE");
        assertDown();
        when(redisCommands.ping()).thenThrow(new IllegalStateException("redis unavailable"));
        assertDown();
        when(redisConnection.sync()).thenThrow(new IllegalStateException("connection closed"));
        assertDown();
    }

    @Test
    void isDownWhenWorkerOrSchedulerRoleReadinessFails() {
        var workerController = new ReadinessController(readiness, dataSource, redisConnection,
                List.of(() -> false));
        assertDown(workerController);
        var schedulerController = new ReadinessController(readiness, dataSource, redisConnection,
                List.of(() -> false));
        assertDown(schedulerController);
        var failingCheck = new ReadinessController(readiness, dataSource, redisConnection,
                List.of(() -> {
                    throw new IllegalStateException("messaging unavailable");
                }));
        assertDown(failingCheck);
    }

    @Test
    void isUpOnlyWhenAllRoleReadinessChecksPass() {
        var allReady = new ReadinessController(readiness, dataSource, redisConnection, List.of(() -> true, () -> true));
        var response = allReady.readiness();
        assertThat(response.getStatusCode()).isEqualTo(HttpStatus.OK);
        assertThat(response.getBody()).containsEntry("status", "UP");

        var partiallyReady = new ReadinessController(readiness, dataSource, redisConnection,
                List.of(() -> true, () -> false));
        assertThat(partiallyReady.readiness().getStatusCode()).isEqualTo(HttpStatus.SERVICE_UNAVAILABLE);
    }

    @Test
    void startsAndReportsReadyWhenTheApiRoleHasNoRoleReadinessBeans() {
        new ApplicationContextRunner()
                .withUserConfiguration(ReadinessController.class)
                .withBean(RuntimeReadiness.class, () -> {
                    var ready = new RuntimeReadiness();
                    ready.markReady();
                    return ready;
                })
                .withBean(DataSource.class, () -> dataSource)
                .withBean(StatefulRedisConnection.class, () -> redisConnection)
                .run(context -> {
                    assertThat(context).hasNotFailed();
                    assertThat(context.getBean(ReadinessController.class).readiness().getStatusCode())
                            .isEqualTo(HttpStatus.OK);
                });
    }

    private void assertDown() {
        assertDown(controller);
    }

    private static void assertDown(ReadinessController controller) {
        var response = controller.readiness();
        assertThat(response.getStatusCode()).isEqualTo(HttpStatus.SERVICE_UNAVAILABLE);
        assertThat(response.getBody()).containsEntry("status", "DOWN");
    }
}
