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
    void committedAdministrativeChangesReportPendingUntilResolution() {
        var journal = mock(RecoveryJournal.class);
        var response = new RecoveryResponse(journal, tools.jackson.databind.json.JsonMapper.builder().build());
        for (var action : java.util.List.of(Action.DISABLE, Action.ENABLE, Action.TAKE_DOWN)) {
            var request = new org.springframework.mock.web.MockHttpServletRequest();
            var attrs = new org.springframework.web.context.request.ServletRequestAttributes(request);
            org.springframework.web.context.request.RequestContextHolder.setRequestAttributes(attrs);
            try {
                var change = change(action);
                RecoveryResponse.record(change);
                org.mockito.Mockito.when(journal.confirmation(change.operationId())).thenReturn("PENDING", "CONFIRMED");
                for (var expected : java.util.List.of("PENDING", "CONFIRMED")) {
                    var body = (tools.jackson.databind.node.ObjectNode) response.beforeBodyWrite(
                            java.util.Map.of("result", "ok"), null, null, null,
                            new org.springframework.http.server.ServletServerHttpRequest(request), null);
                    assertThat(body.get("recoveryOperationId").asString()).isEqualTo(change.operationId().toString());
                    assertThat(body.get("recoveryConfirmation").asString()).isEqualTo(expected);
                    assertThat(body.get("result").asString()).isEqualTo("ok");
                }
            } finally {
                org.springframework.web.context.request.RequestContextHolder.resetRequestAttributes();
            }
        }
    }

    @Test
    void maintenanceCommandsReconcileOnlyKnownOutcomesAndGuardTheNewEpoch() throws Exception {
        var admin = AdminSettings.load(Path.of(System.getProperty("it.dbInitEnvFile")));
        var control = new JdbcTemplate(admin.source(admin.database()));
        String db = "ops_it_" + UUID.randomUUID().toString().replace("-", "");
        control.execute("CREATE DATABASE " + db);
        try {
            var source = admin.source(db);
            Flyway.configure().dataSource(source).load().migrate();
            var jdbc = new JdbcTemplate(source);
            var epoch = UUID.randomUUID();
            jdbc.update("INSERT INTO async_runtime_state VALUES (true,'OPEN',?,'ops-it')", epoch);
            var tx = new TransactionTemplate(new DataSourceTransactionManager(source));
            var journal = new RecoveryJournal(jdbc, ledger);
            var restore = new RecoveryRestore(journal, ledger, jdbc, sessions, accounts, materials);
            var commands = new RecoveryCommands(jdbc, journal, restore, ledger);
            java.util.function.Function<String, String> run = input -> tx.execute(status -> commands.execute(input));
            String repair = "reconcile:" + epoch;
            objects.rejectHead = true;
            assertThatThrownBy(() -> tx.executeWithoutResult(status -> journal.register(change(Action.DISABLE))))
                    .isInstanceOf(io.github.iy88.project2.http.ApiFailure.class);
            objects.rejectHead = false;
            assertThatThrownBy(ledger::head).isInstanceOf(IllegalStateException.class);
            assertThatThrownBy(() -> ledger.reconcile(journal.position(), item -> null))
                    .isInstanceOf(IllegalStateException.class);
            assertThat(run.apply(repair)).isEqualTo("Reconciled 1");
            assertThat(ledger.outcome(ledger.entry(1)).committed()).isFalse();
            objects.rejectResolution = true;
            tx.executeWithoutResult(status -> {
                journal.register(change(Action.ENABLE));
                status.setRollbackOnly();
            });
            objects.rejectResolution = false;
            assertThat(run.apply(repair)).isEqualTo("Reconciled 2");
            assertThat(ledger.outcome(ledger.entry(2)).committed()).isFalse();
            var pos = journal.position();
            var target = ":" + pos.system() + ":" + pos.timeline() + ":" + pos.lsn() + ":";
            String proof = run.apply("checkpoint:" + epoch + target + pos.lsn());
            objects.rejectResolution = true;
            var pending = change(Action.DELETE_SESSION);
            tx.executeWithoutResult(status -> journal.register(pending));
            objects.rejectResolution = false;
            assertThatThrownBy(() -> run.apply("fence:" + epoch + target + "bad"))
                    .isInstanceOf(IllegalStateException.class);
            var next = run.apply("fence:" + epoch + target + proof);
            String open = "replay-open:" + next + target + proof;
            assertThatThrownBy(() -> run.apply(open)).isInstanceOf(IllegalStateException.class);
            assertThatThrownBy(() -> jdbc.update("UPDATE async_runtime_state SET gate_state='OPEN'"))
                    .isInstanceOf(org.springframework.dao.DataAccessException.class);
            assertThat(jdbc.queryForObject("SELECT gate_state FROM async_runtime_state", String.class))
                    .isEqualTo("FENCED");
            tx.executeWithoutResult(status -> journal.confirmPending());
            assertThatThrownBy(() -> run.apply("replay-open:" + epoch + target + proof))
                    .isInstanceOf(org.springframework.dao.DataAccessException.class);
            assertThatThrownBy(() -> run.apply(open.replace(pos.lsn(), "0/0")))
                    .isInstanceOf(IllegalStateException.class);
            assertThat(run.apply(open)).contains("Opened " + next);
            assertThat(jdbc.queryForObject("""
                    SELECT applied_head FROM project2_maintenance.recovery_session
                    WHERE completed_at IS NOT NULL AND proof=? AND previous_epoch=?
                    """, Long.class, proof, epoch)).isEqualTo(3);
            assertThatThrownBy(() -> run.apply(open)).isInstanceOf(IllegalStateException.class);
        } finally {
            control.execute("DROP DATABASE IF EXISTS " + db + " WITH (FORCE)");
        }
    }

    @Test
    void decisionReplayClosesTheRequestAndWritesAccountAuditAndHandoff() throws Exception {
        var admin = AdminSettings.load(Path.of(System.getProperty("it.dbInitEnvFile")));
        var control = new JdbcTemplate(admin.source(admin.database()));
        String db = "decision_it_" + UUID.randomUUID().toString().replace("-", "");
        control.execute("CREATE DATABASE " + db);
        try {
            var source = admin.source(db);
            Flyway.configure().dataSource(source).load().migrate();
            try (var domain = new LiveDomain(source)) {
                domain.seed();
                domain.verify(true);
                var changes = domain.changes();
                for (var change : changes) {
                    domain.tx.executeWithoutResult(status -> domain.apply(change));
                }
                domain.verify(false);
                var disable = changes.getLast();
                var enable = new RecoveryChange(UUID.randomUUID(), Action.ENABLE, disable.actor(), disable.target(),
                        null, 2, Instant.now(), new RecoveryChange.Decision(null, "ADMIN", "enable", null, null));
                domain.tx.executeWithoutResult(status -> domain.apply(enable));
                var jdbc = new JdbcTemplate(source);
                assertThat(jdbc.queryForObject("SELECT count(*) FROM account_status_change", Integer.class))
                        .isEqualTo(2);
                assertThat(jdbc.queryForObject("SELECT count(DISTINCT change_id) FROM identity_change_delivery",
                        Integer.class)).isEqualTo(2);
            }
        } finally {
            control.execute("DROP DATABASE IF EXISTS " + db + " WITH (FORCE)");
        }
    }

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

    record AdminSettings(String url, String username, String password) {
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
