package io.github.iy88.project2.runtime.ledger;

import io.github.iy88.project2.http.ApiFailure;
import org.springframework.http.HttpStatus;
import io.github.iy88.project2.core.recovery.RecoveryChange;
import io.github.iy88.project2.runtime.ledger.RecoveryLedger.Entry;
import io.github.iy88.project2.runtime.ledger.RecoveryLedger.Position;
import java.util.UUID;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.context.event.EventListener;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Component;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.transaction.support.TransactionSynchronization;
import org.springframework.transaction.support.TransactionSynchronizationManager;

@Component
public class RecoveryJournal {
    private static final Logger LOG = LoggerFactory.getLogger(RecoveryJournal.class);
    private final JdbcTemplate jdbc;
    private final RecoveryLedger ledger;

    RecoveryJournal(JdbcTemplate jdbc, RecoveryLedger ledger) {
        this.jdbc = jdbc;
        this.ledger = ledger;
    }

    void lock() {
        jdbc.query("SELECT pg_advisory_xact_lock(hashtextextended('project2.recovery-ledger', 0))", row -> null);
    }

    Position position() {
        return jdbc.queryForObject("""
                SELECT public.recovery_system_id(),
                    ('x' || left(pg_walfile_name(lsn), 8))::bit(32)::int, lsn::text
                FROM pg_current_wal_flush_lsn() AS lsn
                """, (row, index) -> new Position(row.getString(1), row.getInt(2), row.getString(3)));
    }

    boolean includesTarget(Position target) {
        var current = position();
        if (current.timeline() == target.timeline()) {
            return current.contains(target);
        }
        return current.inherited(target, jdbc.queryForObject(
                "SELECT project2_maintenance.timeline_history()", String.class));
    }

    @EventListener
    public void register(RecoveryChange change) {
        RecoveryLedger.require(TransactionSynchronizationManager.isActualTransactionActive());
        if (TransactionSynchronizationManager.hasResource(RecoveryRestore.class)) {
            return;
        }
        lock();
        jdbc.execute("SET LOCAL synchronous_commit = on");
        long floor = jdbc.queryForObject("SELECT coalesce(max(ledger_seq),0) FROM qa_recovery_tombstone", Long.class);
        var txid = jdbc.queryForObject("SELECT pg_current_xact_id()::text", String.class);
        Entry entry;
        try {
            entry = ledger.prepare(change, txid, position(), floor);
        } catch (RuntimeException unavailable) {
            LOG.warn("Recovery registration failed for operation {}", change.operationId());
            throw new ApiFailure(HttpStatus.SERVICE_UNAVAILABLE, "RECOVERY_LEDGER_UNAVAILABLE",
                    "恢复记录暂时不可用，请稍后重试。");
        }
        TransactionSynchronizationManager.registerSynchronization(new TransactionSynchronization() {
            @Override
            public void afterCompletion(int completion) {
                if (completion != STATUS_UNKNOWN) {
                    finish(entry, completion == STATUS_COMMITTED);
                }
            }
        });
        insert(entry, false);
        RecoveryResponse.record(change);
    }

    void insert(Entry entry, boolean confirmed) {
        jdbc.update("""
                INSERT INTO qa_recovery_tombstone(ledger_seq, operation_id, entry_digest, confirmed)
                VALUES (?, ?, ?, ?)
                """, entry.seq(), entry.change().operationId(), RecoveryLedger.digest(entry), confirmed);
    }

    private void finish(Entry entry, boolean committed) {
        try {
            ledger.resolve(entry, committed, committed ? position() : null);
        } catch (RuntimeException failure) {
            LOG.warn("Recovery confirmation pending for sequence {}", entry.seq());
        }
    }

    boolean included(Entry entry) {
        return Boolean.TRUE.equals(jdbc.queryForObject("""
                SELECT EXISTS (SELECT FROM qa_recovery_tombstone
                    WHERE ledger_seq = ? AND entry_digest = ? AND pg_txid8 = ?::xid8)
                """, Boolean.class, entry.seq(), RecoveryLedger.digest(entry), entry.txid()));
    }

    void reconcile() {
        lock();
        ledger.reconcile(position(), entry -> {
            if (included(entry)) {
                return true;
            }
            String status = jdbc.queryForObject("""
                    SELECT pg_xact_status(?::xid8) WHERE NOT pg_is_in_recovery()
                    AND NOT EXISTS (SELECT FROM qa_recovery_tombstone WHERE ledger_seq=? OR operation_id=?)
                    """, String.class, entry.txid(), entry.seq(), entry.change().operationId());
            RecoveryLedger.require("aborted".equals(status));
            return false;
        });
    }

    public String confirmation(UUID operation) {
        try {
            return jdbc.query("SELECT ledger_seq, confirmed FROM qa_recovery_tombstone WHERE operation_id = ?",
                    rows -> {
                        if (!rows.next()) {
                            return "PENDING";
                        }
                        if (rows.getBoolean(2)) {
                            return "CONFIRMED";
                        }
                        var result = ledger.outcome(ledger.entry(rows.getLong(1)));
                        return result != null && result.committed() ? "CONFIRMED" : "PENDING";
                    }, operation);
        } catch (RuntimeException unavailable) {
            return "PENDING";
        }
    }

    @Scheduled(fixedDelayString = "${RUNTIME_RECOVERY_INTERVAL_MS:30000}")
    @Transactional
    public void confirmPending() {
        var pending = jdbc.queryForList("""
                SELECT ledger_seq FROM qa_recovery_tombstone WHERE NOT confirmed
                ORDER BY ledger_seq LIMIT 100 FOR UPDATE SKIP LOCKED
                """, Long.class);
        if (!pending.isEmpty()) {
            RecoveryLedger.require(ledger.head() >= pending.getLast());
        }
        for (long seq : pending) {
            var entry = ledger.entry(seq);
            RecoveryLedger.require(included(entry));
            ledger.resolve(entry, true, position());
            jdbc.update("UPDATE qa_recovery_tombstone SET confirmed = true WHERE ledger_seq = ?", seq);
        }
    }
}
