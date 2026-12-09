package io.github.iy88.project2.maintenance.reset;

import io.github.iy88.project2.maintenance.cli.Maintenance;
import io.github.iy88.project2.maintenance.config.DatabaseSettings;
import io.github.iy88.project2.maintenance.config.ExternalSettings;
import io.github.iy88.project2.maintenance.config.MessagingSettings;
import io.github.iy88.project2.maintenance.config.ResetSettings;
import io.github.iy88.project2.maintenance.database.AsyncRuntimeInitializer;
import io.github.iy88.project2.maintenance.database.PostgresMaintenance;
import io.github.iy88.project2.maintenance.messaging.MessagingProbe;
import io.github.iy88.project2.maintenance.messaging.RabbitMqProvisioner;
import io.github.iy88.project2.maintenance.search.ElasticsearchReset;
import io.github.iy88.project2.maintenance.storage.OssPurge;

import static org.junit.jupiter.api.Assertions.assertDoesNotThrow;
import static org.junit.jupiter.api.Assertions.assertSame;
import static org.junit.jupiter.api.Assertions.assertNull;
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

import com.rabbitmq.client.AuthenticationFailureException;
import java.net.URI;
import java.util.List;
import java.util.Map;
import java.util.Properties;

import io.lettuce.core.KeyScanCursor;
import io.lettuce.core.ScanArgs;
import io.lettuce.core.ScanCursor;
import io.lettuce.core.api.sync.RedisCommands;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.EnumSource;
import org.junit.jupiter.params.provider.ValueSource;

class MaintenanceResetTest {

    @Test
    void requiresExplicitOssModeBeforePromptingForCredentials() {
        assertThrows(IllegalArgumentException.class, () -> Maintenance.run(
                new String[]{"reset", "--env-file=unused", "--interactive"}, Map.of()));
        assertThrows(IllegalArgumentException.class, () -> Maintenance.run(
                new String[]{"reset", "--env-file=unused", "--oss-mode=unknown", "--interactive"}, Map.of()));
    }

    @Test
    void onlyPrefixModeRequiresAnExplicitObjectPrefix() {
        var properties = new Properties();
        var oss = new ExternalSettings(properties);
        assertNull(MaintenanceReset.OssMode.BUCKET.prefix(oss));
        assertThrows(IllegalArgumentException.class, () -> MaintenanceReset.OssMode.PREFIX.prefix(oss));
        properties.setProperty("OSS_PREFIX", "project2/shared");
        assertEquals("project2/shared/", MaintenanceReset.OssMode.PREFIX.prefix(oss));
        properties.setProperty("OSS_PREFIX", "/");
        assertThrows(IllegalArgumentException.class, () -> MaintenanceReset.OssMode.PREFIX.prefix(oss));
    }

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

        var messaging = mock(MessagingSettings.class);
        try (var probe = mockStatic(MessagingProbe.class)) {
            probe.when(() -> MessagingProbe.verify(messaging)).thenAnswer(ignored -> null);
            assertSame(failure, assertThrows(IllegalStateException.class,
                    () -> MaintenanceReset.preflight(postgres, rabbit, messaging, redis, material, qa)));
        }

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

    @ParameterizedTest
    @ValueSource(booleans = {false, true})
    void staleRabbitMqPasswordPreventsPreviewAndConfirmedReset(boolean confirmed) throws Exception {
        var database = mock(DatabaseSettings.class);
        var postgres = mock(PostgresMaintenance.class);
        var rabbit = mock(RabbitMqProvisioner.class);
        var messaging = mock(MessagingSettings.class);
        @SuppressWarnings("unchecked")
        RedisCommands<String, String> redis = mock(RedisCommands.class);
        var material = mock(OssPurge.Inventory.class);
        var qa = mock(OssPurge.Inventory.class);
        var elasticsearch = mock(ElasticsearchReset.class);
        var searchPreview = new ElasticsearchReset.Preview("cluster", List.of());
        var request = new MaintenanceReset.ResetRequest("targets", "confirmation", confirmed, "material", "qa");

        try (var probe = mockStatic(MessagingProbe.class); var runtime = mockStatic(AsyncRuntimeInitializer.class)) {
            probe.when(() -> MessagingProbe.verify(messaging))
                    .thenThrow(new AuthenticationFailureException("synthetic stale password"));
            var failure = assertThrows(IllegalStateException.class, () -> MaintenanceReset.execute(
                    database, messaging, "test", postgres, rabbit, redis, material, qa, elasticsearch, searchPreview, request));
            org.junit.jupiter.api.Assertions.assertTrue(failure.getMessage().contains("runtime login to the target vhost failed"));
            org.junit.jupiter.api.Assertions.assertFalse(failure.getMessage().contains("synthetic stale password"));

            verify(postgres).checkResetTarget();
            verify(rabbit).checkResetTarget();
            probe.verify(() -> MessagingProbe.verify(messaging));
            verifyNoMoreInteractions(postgres, rabbit);
            verifyNoInteractions(redis, material, qa, elasticsearch);
            runtime.verifyNoInteractions();
        }
    }

    @Test
    void confirmationManifestShowsManagementHostPostgresPortsAndRedisDatabase() {
        var database = new DatabaseSettings("jdbc:postgresql://db.internal:5544/kejian", "app",
                "secret-db", "prod", "owner", "secret-owner", "v1", java.time.Duration.ofDays(1));
        var messaging = new MessagingSettings("amqp.internal", 5672, "/kejian",
                java.net.URI.create("https://mgmt.internal:15671"), "admin", "secret-mq",
                "publisher", "secret-publisher", "consumer", "secret-consumer");
        var props = new java.util.Properties();
        props.setProperty("OSS_QA_BUCKET", "qa");
        props.setProperty("OSS_REGION", "cn-hangzhou");
        props.setProperty("OSS_ENDPOINT", "https://oss-cn-hangzhou.aliyuncs.com");
        var oss = new ExternalSettings(props);
        var search = new ResetSettings.SearchTarget(URI.create("https://search.internal:9200"), 1000, "rag-chunks-gprod-");
        var redis = new ResetSettings("prod", "redis://:secret-redis@cache.internal:6380/4", "kejian", search);
        String manifest = MaintenanceReset.targetManifest(database, messaging, redis, oss, "material", "qa")
                + "\n" + search.manifest("cluster-1", "es-admin");
        org.junit.jupiter.api.Assertions.assertTrue(manifest.contains("ports=[5544]"));
        org.junit.jupiter.api.Assertions.assertTrue(manifest.contains("Management=https://mgmt.internal:15671"));
        org.junit.jupiter.api.Assertions.assertTrue(manifest.contains("cache.internal:6380 db=4"));
        org.junit.jupiter.api.Assertions.assertTrue(manifest.contains("cluster=cluster-1 index prefix=rag-chunks-gprod-"));
        org.junit.jupiter.api.Assertions.assertFalse(manifest.contains("secret-"));
        String otherCluster = manifest.replace("cluster=cluster-1", "cluster=cluster-2");
        assertThrows(IllegalArgumentException.class, () -> MaintenanceReset.requireConfirmation(
                MaintenanceReset.confirmationFor("prod", otherCluster), MaintenanceReset.confirmationFor("prod", manifest)));
    }

    @Test
    void resetsEveryComponentAndSeedsOnlyAfterElasticsearchIsEmpty() throws Exception {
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
        var elasticsearch = mock(ElasticsearchReset.class);
        var searchPreview = new ElasticsearchReset.Preview("cluster", List.of("rag-chunks-gprod-first"));
        String materialKey = "material-key";
        String attachmentKey = "attachment-key";
        var empty = new OssPurge.Page(List.of(), null);
        when(material.list(null)).thenReturn(new OssPurge.Page(List.of(materialKey), null), empty);
        when(qa.list(null)).thenReturn(new OssPurge.Page(List.of(attachmentKey), null), empty);

        try (var probe = mockStatic(MessagingProbe.class); var runtime = mockStatic(AsyncRuntimeInitializer.class)) {
            runtime.when(() -> AsyncRuntimeInitializer.initialize(database)).thenAnswer(ignored -> {
                verify(elasticsearch).clear(searchPreview);
                return true;
            });
            MaintenanceReset.reset(database, messaging, "test", postgres, rabbit, redis, material, qa, elasticsearch, searchPreview);
            var order = inOrder(postgres, rabbit, redis, material, qa, elasticsearch);
            order.verify(postgres).resetData();
            order.verify(rabbit).resetAndProvision();
            order.verify(redis).scan(any(ScanCursor.class), any(ScanArgs.class));
            order.verify(material).deleteBatch(List.of(materialKey));
            order.verify(qa).deleteBatch(List.of(attachmentKey));
            order.verify(elasticsearch).clear(searchPreview);
            probe.verify(() -> MessagingProbe.verify(messaging));
            runtime.verify(() -> AsyncRuntimeInitializer.initialize(database));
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
        var elasticsearch = mock(ElasticsearchReset.class);
        var searchPreview = new ElasticsearchReset.Preview("cluster", List.of("rag-chunks-gprod-first"));
        var database = mock(DatabaseSettings.class);
        when(database.environment()).thenReturn("prod");
        var messaging = mock(MessagingSettings.class);
        doThrow(new java.io.IOException("transport failed")).doNothing().when(rabbit).resetAndProvision();
        try (var probe = mockStatic(MessagingProbe.class); var runtime = mockStatic(AsyncRuntimeInitializer.class)) {
            assertEquals("Reset failed during RabbitMQ reconstruction. Earlier steps may have changed data. Keep the application stopped.",
                    assertThrows(IllegalStateException.class,
                            () -> MaintenanceReset.reset(database, messaging, "test", postgres, rabbit, redis, material, qa,
                                    elasticsearch, searchPreview)).getMessage());
            verify(postgres).resetData();
            verifyNoInteractions(redis, material, qa, elasticsearch);
            probe.verifyNoInteractions();
            runtime.verifyNoInteractions();

            var scan = new KeyScanCursor<String>();
            scan.setFinished(true);
            when(redis.scan(any(ScanCursor.class), any(ScanArgs.class))).thenReturn(scan);
            var empty = new OssPurge.Page(List.of(), null);
            when(material.list(null)).thenReturn(empty);
            when(qa.list(null)).thenReturn(empty);

            when(elasticsearch.clear(searchPreview)).thenThrow(new IllegalStateException("test delete failure")).thenReturn(1);
            assertEquals("Reset failed during Elasticsearch index cleanup. Earlier steps may have changed data. Keep the application stopped.",
                    assertThrows(IllegalStateException.class, () -> MaintenanceReset.reset(database, messaging, "test",
                            postgres, rabbit, redis, material, qa, elasticsearch, searchPreview)).getMessage());
            runtime.verifyNoInteractions();

            assertDoesNotThrow(() -> MaintenanceReset.reset(database, messaging, "test", postgres, rabbit, redis,
                    material, qa, elasticsearch, searchPreview));
            verify(postgres, times(3)).resetData();
            verify(rabbit, times(3)).resetAndProvision();
            runtime.verify(() -> AsyncRuntimeInitializer.initialize(database));
        }
    }

    private enum Dependency {
        POSTGRES, RABBITMQ, REDIS, MATERIAL, QA
    }
}
