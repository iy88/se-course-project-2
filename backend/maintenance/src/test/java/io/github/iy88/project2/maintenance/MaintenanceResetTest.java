package io.github.iy88.project2.maintenance;

import static org.junit.jupiter.api.Assertions.assertDoesNotThrow;
import static org.junit.jupiter.api.Assertions.assertSame;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.mockito.Mockito.doThrow;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.mockStatic;
import static org.mockito.Mockito.inOrder;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.times;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.verifyNoMoreInteractions;
import static org.mockito.Mockito.when;

import java.util.List;

import io.lettuce.core.KeyScanCursor;
import io.lettuce.core.ScanArgs;
import io.lettuce.core.ScanCursor;
import io.lettuce.core.api.sync.RedisCommands;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.EnumSource;

class MaintenanceResetTest {

    @Test
    void requiresEnvironmentSpecificConfirmation() {
        String dev = MaintenanceReset.confirmationFor("dev", "targets");
        String prod = MaintenanceReset.confirmationFor("prod", "targets");
        assertDoesNotThrow(() -> MaintenanceReset.requireConfirmation(dev, dev));
        assertDoesNotThrow(() -> MaintenanceReset.requireConfirmation(prod, prod));
        assertThrows(IllegalArgumentException.class, () -> MaintenanceReset.requireConfirmation(dev, prod));
        assertThrows(IllegalArgumentException.class, () -> MaintenanceReset.requireConfirmation(prod, "RESET_PROD"));
        assertThrows(IllegalArgumentException.class, () ->
                MaintenanceReset.requireConfirmation(MaintenanceReset.confirmationFor("prod", "other targets"), prod));
    }

    @ParameterizedTest
    @EnumSource(Dependency.class)
    void preflightFailureStopsBeforeAnyMutation(Dependency failed) throws Exception {
        var postgres = mock(PostgresMaintenance.class);
        var rabbit = mock(RabbitMqProvisioner.class);
        @SuppressWarnings("unchecked")
        RedisCommands<String, String> redis = mock(RedisCommands.class);
        var material = mock(OssPurge.Inventory.class);
        var qa = mock(OssPurge.Inventory.class);
        var failure = new IllegalStateException("Preflight failed");
        if (failed == Dependency.MATERIAL || failed == Dependency.QA) {
            when(redis.ping()).thenReturn("PONG");
        }
        switch (failed) {
            case POSTGRES -> doThrow(failure).when(postgres).checkResetTarget();
            case RABBITMQ -> doThrow(failure).when(rabbit).checkResetTarget();
            case REDIS -> when(redis.ping()).thenThrow(failure);
            case MATERIAL -> when(material.list(null)).thenThrow(failure);
            case QA -> {
                when(material.list(null)).thenReturn(new OssPurge.Page(List.of(), null));
                when(qa.list(null)).thenThrow(failure);
            }
        }

        assertSame(failure, assertThrows(IllegalStateException.class,
                () -> MaintenanceReset.preflight(postgres, rabbit, redis, material, qa)));

        verify(postgres).checkResetTarget();
        if (failed != Dependency.POSTGRES) {
            verify(rabbit).checkResetTarget();
        }
        if (failed == Dependency.REDIS || failed == Dependency.MATERIAL || failed == Dependency.QA) {
            verify(redis).ping();
        }
        if (failed == Dependency.MATERIAL || failed == Dependency.QA) {
            verify(material).list(null);
        }
        if (failed == Dependency.QA) {
            verify(qa).list(null);
        }
        verifyNoMoreInteractions(postgres, rabbit, redis, material, qa);
    }

    @Test
    void confirmationManifestShowsManagementHostPostgresPortsAndRedisDatabase() {
        var database = new DatabaseSettings("jdbc:postgresql://db.internal:5544/kejian", "app",
                "secret-db", "prod", "owner", "secret-owner", "v1");
        var messaging = new MessagingSettings("amqp.internal", 5672, "/kejian",
                java.net.URI.create("https://mgmt.internal:15671"), "admin", "secret-mq",
                "publisher", "secret-publisher", "consumer", "secret-consumer");
        var props = new java.util.Properties();
        props.setProperty("OSS_QA_BUCKET", "qa");
        props.setProperty("OSS_REGION", "cn-hangzhou");
        props.setProperty("OSS_ENDPOINT", "https://oss-cn-hangzhou.aliyuncs.com");
        var oss = new ExternalSettings(props, "prod");
        var redis = new ResetSettings("prod", "redis://:secret-redis@cache.internal:6380/4", "kejian");
        String manifest = MaintenanceReset.targetManifest(database, messaging, redis, oss, "material", "qa");
        org.junit.jupiter.api.Assertions.assertTrue(manifest.contains("ports=[5544]"));
        org.junit.jupiter.api.Assertions.assertTrue(manifest.contains("Management=https://mgmt.internal:15671"));
        org.junit.jupiter.api.Assertions.assertTrue(manifest.contains("cache.internal:6380 db=4"));
        org.junit.jupiter.api.Assertions.assertFalse(manifest.contains("secret-"));
    }

    @Test
    void resetsEveryComponentAndSeedsOnlyAfterBothBucketsAreEmpty() throws Exception {
        var database = mock(DatabaseSettings.class);
        when(database.environment()).thenReturn("prod");
        var messaging = mock(MessagingSettings.class);
        var postgres = mock(PostgresMaintenance.class);
        var rabbit = mock(RabbitMqProvisioner.class);
        @SuppressWarnings("unchecked")
        RedisCommands<String, String> redis = mock(RedisCommands.class);
        var scan = new KeyScanCursor<String>();
        scan.setFinished(true);
        when(redis.scan(any(ScanCursor.class), any(ScanArgs.class))).thenReturn(scan);
        var material = mock(OssPurge.Inventory.class);
        var qa = mock(OssPurge.Inventory.class);
        var object = new OssPurge.Entry("object", "version", false);
        var marker = new OssPurge.Entry("object", "marker", true);
        var empty = new OssPurge.Page(List.of(), null);
        when(material.list(null)).thenReturn(new OssPurge.Page(List.of(object), null), empty);
        when(qa.list(null)).thenReturn(new OssPurge.Page(List.of(marker), null), empty);

        try (var probe = mockStatic(MessagingProbe.class); var seed = mockStatic(Maintenance.class)) {
            seed.when(() -> Maintenance.seedAsyncState(database)).thenAnswer(ignored -> {
                verify(qa).delete(marker);
                return true;
            });
            MaintenanceReset.reset(database, messaging, "test", postgres, rabbit, redis, material, qa);
            var order = inOrder(postgres, rabbit, redis, material, qa);
            order.verify(postgres).resetData();
            order.verify(rabbit).resetAndProvision();
            order.verify(redis).scan(any(ScanCursor.class), any(ScanArgs.class));
            order.verify(material).delete(object);
            order.verify(qa).delete(marker);
            probe.verify(() -> MessagingProbe.verify(messaging));
            seed.verify(() -> Maintenance.seedAsyncState(database));
        }
    }

    @Test
    void stopsOnFailureAndCanRetryTheSameTargets() throws Exception {
        var postgres = mock(PostgresMaintenance.class);
        var rabbit = mock(RabbitMqProvisioner.class);
        @SuppressWarnings("unchecked")
        RedisCommands<String, String> redis = mock(RedisCommands.class);
        var material = mock(OssPurge.Inventory.class);
        var qa = mock(OssPurge.Inventory.class);
        var database = mock(DatabaseSettings.class);
        when(database.environment()).thenReturn("prod");
        var messaging = mock(MessagingSettings.class);
        doThrow(new java.io.IOException("transport failed")).doNothing().when(rabbit).resetAndProvision();
        try (var probe = mockStatic(MessagingProbe.class); var seed = mockStatic(Maintenance.class)) {
            assertEquals("Reset failed during RabbitMQ reconstruction. Earlier steps may have changed data. Keep the application stopped.",
                    assertThrows(IllegalStateException.class,
                            () -> MaintenanceReset.reset(database, messaging, "test", postgres, rabbit, redis, material, qa))
                            .getMessage());
            verify(postgres).resetData();
            verifyNoInteractions(redis, material, qa);
            probe.verifyNoInteractions();
            seed.verifyNoInteractions();

            var scan = new KeyScanCursor<String>();
            scan.setFinished(true);
            when(redis.scan(any(ScanCursor.class), any(ScanArgs.class))).thenReturn(scan);
            var empty = new OssPurge.Page(List.of(), null);
            when(material.list(null)).thenReturn(empty);
            when(qa.list(null)).thenReturn(empty);

            assertDoesNotThrow(() -> MaintenanceReset.reset(database, messaging, "test", postgres, rabbit, redis, material, qa));
            verify(postgres, times(2)).resetData();
            verify(rabbit, times(2)).resetAndProvision();
            seed.verify(() -> Maintenance.seedAsyncState(database));
        }
    }

    private enum Dependency {
        POSTGRES, RABBITMQ, REDIS, MATERIAL, QA
    }
}
