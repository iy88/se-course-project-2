package io.github.iy88.project2.runtime.ledger;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import io.github.iy88.project2.runtime.ledger.RecoveryJournalIT.AdminSettings;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import java.util.Properties;
import java.util.UUID;
import org.flywaydb.core.Flyway;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.condition.EnabledIfSystemProperty;
import org.springframework.jdbc.core.JdbcTemplate;

@EnabledIfSystemProperty(named = "it.recoveryLive", matches = "true")
class RecoveryLiveIT {
    @Test
    void replayFromOssWithOlderDatabaseAndStaleIndex() throws Exception {
        var admin = AdminSettings.load(Path.of(System.getProperty("it.dbInitEnvFile")));
        if (!admin.url().matches("jdbc:postgresql://127[.]0[.]0[.]1:[0-9]+/postgres")) {
            throw new IllegalArgumentException("A dedicated loopback PostgreSQL cluster is required");
        }
        var control = new JdbcTemplate(admin.source(admin.database()));
        var settings = developmentSettings();
        String db = "recovery_live_" + UUID.randomUUID().toString().replace("-", "");
        String copy = db + "_copy";
        control.execute("CREATE DATABASE " + db);
        try (var bucket = new LiveBucket(settings); var index = new LiveRecall(settings, LiveDomain.VERSION)) {
            var source = admin.source(db);
            Flyway.configure().dataSource(source).load().migrate();
            var jdbc = new JdbcTemplate(source);
            jdbc.update("""
                    INSERT INTO async_runtime_state(singleton, gate_state, recovery_epoch, topology_version)
                    VALUES(true,'FENCED',?,'ledger-it')
                    """, UUID.randomUUID());
            var ledger = new RecoveryLedger(bucket);
            var journal = new RecoveryJournal(jdbc, ledger);
            assertThat(ledger.head()).isZero();
            try (var seed = new LiveDomain(source)) {
                seed.seed();
                seed.verify(true);
            }
            var pos = journal.position();
            control.execute("CREATE DATABASE " + copy + " TEMPLATE " + db);
            index.open();
            String proof;
            var sourceEpoch = jdbc.queryForObject("SELECT recovery_epoch FROM async_runtime_state", UUID.class);
            var coordinate = ":" + pos.system() + ":" + pos.timeline() + ":" + pos.lsn() + ":";
            try (var origin = new LiveDomain(source)) {
                var restore = new RecoveryRestore(journal, ledger, jdbc, origin.sessions, origin.accounts, origin.materials);
                var ops = new RecoveryCommands(jdbc, journal, restore, ledger);
                proof = origin.tx.execute(status -> ops.execute("checkpoint:" + sourceEpoch + coordinate + pos.lsn()));
                for (var change : origin.changes()) {
                    origin.tx.executeWithoutResult(status -> {
                        journal.register(change);
                        origin.apply(change);
                    });
                }
                origin.verify(false);
                origin.tx.executeWithoutResult(status -> journal.confirmPending());
                assertThat(ledger.head()).isEqualTo(4);
                for (long i = 1; i <= 4; i++) {
                    var item = ledger.entry(i);
                    assertThat(journal.included(item)).isTrue();
                    var result = ledger.outcome(item);
                    assertThat(result.committed()).isTrue();
                    assertThat(result.upper().contains(item.origin())).isTrue();
                    assertThat(pos.contains(result.upper())).isFalse();
                }
                System.out.println("LIVE_PROOF committed=4 later_than_backup=4");
            }
            var recovered = admin.source(copy);
            var restored = new JdbcTemplate(recovered);
            try (var target = new LiveDomain(recovered)) {
                target.verify(true);
                index.assertVisible(target.visible(), true);
                var restoredJournal = new RecoveryJournal(restored, ledger);
                var successful = new RecoveryRestore(restoredJournal, ledger, restored,
                        target.sessions, target.accounts, target.materials);
                var ops = new RecoveryCommands(restored, restoredJournal, successful, ledger);
                var next = target.tx.execute(status -> ops.execute("fence:" + sourceEpoch + coordinate + proof));
                var open = "replay-open:" + next + coordinate + proof;
                for (String fault : List.of("missingHead", "inaccessible", "pending", "chain")) {
                    var damaged = new RecoveryLedger(faulty(bucket, fault));
                    var service = new RecoveryRestore(new RecoveryJournal(restored, damaged), damaged, restored,
                            target.sessions, target.accounts, target.materials);
                    var broken = new RecoveryCommands(restored, restoredJournal, service, damaged);
                    assertThatThrownBy(() -> target.tx.executeWithoutResult(status -> broken.execute(open)))
                            .isInstanceOf(IllegalStateException.class);
                    assertThat(restored.queryForObject("SELECT count(*) FROM qa_recovery_tombstone", Integer.class)).isZero();
                    assertThat(restored.queryForObject("SELECT gate_state FROM async_runtime_state", String.class)).isEqualTo("FENCED");
                    target.verify(true);
                    System.out.println("LIVE_FENCED " + fault);
                }
                for (int i = 1; i <= 2; i++) {
                    if (i == 1) {
                        target.tx.executeWithoutResult(status -> ops.execute(open));
                    } else {
                        assertThatThrownBy(() -> target.tx.executeWithoutResult(status -> ops.execute(open)))
                                .isInstanceOf(IllegalStateException.class);
                    }
                    assertThat(restored.queryForObject("SELECT gate_state FROM async_runtime_state", String.class))
                            .isEqualTo("OPEN");
                    target.verify(false);
                    index.assertVisible(target.visible(), false);
                    assertThat(restored.queryForObject("SELECT count(*) FROM qa_recovery_tombstone", Integer.class)).isEqualTo(4);
                    System.out.println("LIVE_REPLAY pass=" + i + " receipts=4 history=0 account=disabled bm25=0 knn=0 control=1");
                }
            }
        } finally {
            control.execute("DROP DATABASE IF EXISTS " + copy + " WITH (FORCE)");
            control.execute("DROP DATABASE IF EXISTS " + db + " WITH (FORCE)");
            System.out.println("LIVE_DATABASE cleaned");
        }
    }

    private static Properties developmentSettings() throws java.io.IOException {
        var settings = new Properties();
        try (var in = Files.newBufferedReader(Path.of(System.getProperty("it.ossEnvFile")))) {
            settings.load(in);
        }
        assertThat(settings.getProperty("APP_ENV")).isEqualTo("dev");
        return settings;
    }

    private static LedgerObjects faulty(LiveBucket bucket, String fault) {
        return new LedgerObjects() {
            @Override
            public void create(String key, byte[] bytes) {
                throw new AssertionError("Replay must not write to the source ledger");
            }

            @Override
            public List<String> keys(String prefix, int limit) {
                if (fault.equals("missingHead") && prefix.equals("heads/")) {
                    return List.of();
                }
                if (fault.equals("pending") && prefix.equals("resolved/4")) {
                    return List.of();
                }
                return bucket.keys(prefix, limit);
            }

            @Override
            public byte[] read(String key) {
                if (fault.equals("inaccessible")) {
                    throw new IllegalStateException("injected read failure");
                }
                if (fault.equals("chain") && key.equals("heads/" + (Long.MAX_VALUE - 3))) {
                    return bucket.read("heads/" + (Long.MAX_VALUE - 2));
                }
                return bucket.read(key);
            }
        };
    }
}
