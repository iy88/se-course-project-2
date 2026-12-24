package io.github.iy88.project2.runtime.ledger;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.Mockito.inOrder;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.verifyNoMoreInteractions;

import io.github.iy88.project2.account.admin.AccountAdministration;
import io.github.iy88.project2.core.recovery.RecoveryChange;
import io.github.iy88.project2.core.recovery.RecoveryChange.Action;
import io.github.iy88.project2.material.takedown.MaterialTakedowns;
import io.github.iy88.project2.qa.QaSessionService;
import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Instant;
import java.util.Properties;
import java.util.UUID;
import org.flywaydb.core.Flyway;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.condition.EnabledIfSystemProperty;
import org.postgresql.ds.PGSimpleDataSource;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.datasource.DataSourceTransactionManager;
import org.springframework.transaction.support.TransactionTemplate;

@EnabledIfSystemProperty(named = "it.dbInitEnvFile", matches = ".+")
class RecoveryJournalIT {
    private final RecoveryLedgerTest.MemoryObjects objects = new RecoveryLedgerTest.MemoryObjects();
    private final RecoveryLedger ledger = new RecoveryLedger(objects);
    private final QaSessionService sessions = mock(QaSessionService.class);
    private final AccountAdministration accounts = mock(AccountAdministration.class);
    private final MaterialTakedowns materials = mock(MaterialTakedowns.class);

    @Test
    void rollbackPendingRepairAndReplayIntoEarlierDatabase() throws Exception {
        var admin = AdminSettings.load(Path.of(System.getProperty("it.dbInitEnvFile")));
        var control = new JdbcTemplate(admin.source(admin.database()));
        String db = "ledger_it_" + UUID.randomUUID().toString().replace("-", "");
        String copy = db + "_copy";
        control.execute("CREATE DATABASE " + db);
        try {
            var source = admin.source(db);
            Flyway.configure().dataSource(source).load().migrate();
            var jdbc = new JdbcTemplate(source);
            jdbc.update("""
                    INSERT INTO async_runtime_state(singleton, gate_state, recovery_epoch, topology_version)
                    VALUES(true,'FENCED',?,'ledger-it')
                    """, UUID.randomUUID());
            var tx = new TransactionTemplate(new DataSourceTransactionManager(source));
            var journal = new RecoveryJournal(jdbc, ledger);
            var restore = new RecoveryRestore(journal, ledger, jdbc, sessions, accounts, materials);
            objects.rejectRegistration = true;
            assertThatThrownBy(() -> tx.executeWithoutResult(status -> {
                jdbc.update("UPDATE async_runtime_state SET gate_state = 'OPEN'");
                journal.register(change(Action.DELETE_SESSION));
            })).isInstanceOf(io.github.iy88.project2.http.ApiFailure.class);
            assertThat(jdbc.queryForObject("SELECT gate_state FROM async_runtime_state", String.class))
                    .isEqualTo("FENCED");
            objects.rejectRegistration = false;
            var pos = journal.position();
            control.execute("CREATE DATABASE " + copy + " TEMPLATE " + db);
            tx.executeWithoutResult(status -> {
                journal.register(change(Action.DISABLE));
                status.setRollbackOnly();
            });
            assertThat(ledger.outcome(ledger.entry(1)).committed()).isFalse();
            var message = change(Action.DELETE_MESSAGE);
            objects.rejectResolution = true;
            tx.executeWithoutResult(status -> journal.register(message));
            assertThat(journal.confirmation(message.operationId())).isEqualTo("PENDING");
            objects.rejectResolution = false;
            tx.executeWithoutResult(status -> journal.confirmPending());
            assertThat(journal.confirmation(message.operationId())).isEqualTo("CONFIRMED");
            assertThat(ledger.outcome(ledger.entry(2)).upper().contains(pos)).isTrue();
            var proof = tx.execute(status -> restore.checkpoint(pos.system(), pos.timeline(), pos.lsn(), pos.lsn()));
            var session = change(Action.DELETE_SESSION);
            var taken = change(Action.TAKE_DOWN);
            var disabled = change(Action.DISABLE);
            var enabled = new RecoveryChange(UUID.randomUUID(), Action.ENABLE, disabled.actor(),
                    disabled.target(), null, 2, Instant.now());
            for (var value : java.util.List.of(session, taken, disabled, enabled)) {
                tx.executeWithoutResult(status -> journal.register(value));
            }
            var recovered = admin.source(copy);
            var recoveredJdbc = new JdbcTemplate(recovered);
            var recoveredTx = new TransactionTemplate(new DataSourceTransactionManager(recovered));
            var target = new RecoveryRestore(new RecoveryJournal(recoveredJdbc, ledger), ledger,
                    recoveredJdbc, sessions, accounts, materials);
            recoveredTx.executeWithoutResult(status -> target.replay(proof));
            recoveredTx.executeWithoutResult(status -> target.replay(proof));
            var ordered = inOrder(sessions, materials, accounts);
            ordered.verify(sessions).deleteMessage(message.actor(), message.target(), message.child(), "1");
            ordered.verify(sessions).deleteSession(session.actor(), session.target());
            ordered.verify(materials).restoreTakedown(taken);
            ordered.verify(accounts).restoreStatus(disabled);
            ordered.verify(accounts).restoreStatus(enabled);
            verifyNoMoreInteractions(sessions, materials, accounts);
            recoveredJdbc.update("UPDATE async_runtime_state SET gate_state = 'OPEN'");
            assertThatThrownBy(() -> recoveredTx.executeWithoutResult(status -> target.replay(proof)))
                    .isInstanceOf(IllegalStateException.class);
        } finally {
            control.execute("DROP DATABASE IF EXISTS " + copy + " WITH (FORCE)");
            control.execute("DROP DATABASE IF EXISTS " + db + " WITH (FORCE)");
        }
    }

    private static RecoveryChange change(Action action) {
        return new RecoveryChange(UUID.randomUUID(), action, UUID.randomUUID(), UUID.randomUUID(),
                UUID.randomUUID(), 1, Instant.now());
    }

    private record AdminSettings(String url, String username, String password) {
        static AdminSettings load(Path file) throws IOException {
            var properties = new Properties();
            try (var reader = Files.newBufferedReader(file)) {
                properties.load(reader);
            }
            if (!"dev".equals(properties.getProperty("APP_ENV"))) {
                throw new IllegalArgumentException("The PostgreSQL integration file must set APP_ENV=dev");
            }
            return new AdminSettings(required(properties, "DATABASE_URL"),
                    required(properties, "DATABASE_USERNAME"),
                    required(properties, "DATABASE_PASSWORD"));
        }

        String database() {
            return url.substring(url.lastIndexOf('/') + 1);
        }

        PGSimpleDataSource source(String targetDatabase) {
            int slash = url.lastIndexOf('/');
            var source = new PGSimpleDataSource();
            source.setUrl(url.substring(0, slash + 1) + targetDatabase);
            source.setUser(username);
            source.setPassword(password);
            return source;
        }

        private static String required(Properties properties, String key) {
            String value = properties.getProperty(key);
            if (value == null || value.isBlank()) {
                throw new IllegalArgumentException(key + " is required");
            }
            return value;
        }
    }
}
