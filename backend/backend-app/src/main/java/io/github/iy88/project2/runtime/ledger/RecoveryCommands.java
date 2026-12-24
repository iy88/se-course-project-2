package io.github.iy88.project2.runtime.ledger;

import static io.github.iy88.project2.runtime.ledger.RecoveryLedger.require;

import java.util.UUID;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

/** Local maintenance process only. The application database role has no maintenance schema access. */
@Service
public class RecoveryCommands {
    private final JdbcTemplate jdbc;
    private final RecoveryJournal journal;
    private final RecoveryRestore restore;
    private final RecoveryLedger ledger;

    RecoveryCommands(JdbcTemplate jdbc, RecoveryJournal journal, RecoveryRestore restore, RecoveryLedger ledger) {
        this.jdbc = jdbc;
        this.journal = journal;
        this.restore = restore;
        this.ledger = ledger;
    }

    @Transactional
    public String execute(String command) {
        String[] args = command.split(":", -1);
        require(args.length >= 2);
        require(Boolean.TRUE.equals(jdbc.queryForObject(
                "SELECT has_schema_privilege(current_user, 'project2_maintenance', 'USAGE')", Boolean.class)));
        UUID epoch = UUID.fromString(args[1]);
        journal.lock();
        var gate = jdbc.queryForObject("""
                SELECT gate_state FROM public.async_runtime_state WHERE singleton AND recovery_epoch=? FOR UPDATE
                """, String.class, epoch);
        return switch (args[0]) {
            case "checkpoint" -> {
                require(args.length == 6);
                String proof = restore.checkpoint(args[2], Integer.parseInt(args[3]), args[4], args[5]);
                ledger.bind(proof, epoch);
                yield proof;
            }
            case "reconcile" -> {
                require(args.length == 2 && "OPEN".equals(gate));
                journal.reconcile();
                yield "Reconciled " + ledger.head();
            }
            case "fence", "replay-open" -> {
                require(args.length == 6);
                var target = new RecoveryLedger.Position(args[2], Integer.parseInt(args[3]), args[4]);
                require(ledger.target(args[5]).equals(target) && journal.position().contains(target));
                if ("fence".equals(args[0])) {
                    ledger.requireSource(args[5], epoch);
                    yield fence(epoch, target, args[5]).toString();
                }
                require("FENCED".equals(gate));
                yield replay(epoch, target, args[5]);
            }
            default -> throw new IllegalArgumentException("Unknown recovery operation");
        };
    }

    private UUID fence(UUID previous, RecoveryLedger.Position target, String proof) {
        UUID epoch = UUID.randomUUID();
        jdbc.update("""
                INSERT INTO project2_maintenance.recovery_session
                (epoch,previous_epoch,proof,target,system_id,timeline) VALUES (?,?,?,?::pg_lsn,?,?)
                """, epoch, previous, proof, target.lsn(), target.system(), target.timeline());
        require(jdbc.update("""
                UPDATE public.async_runtime_state SET gate_state='FENCED', recovery_epoch=?
                WHERE singleton AND recovery_epoch=?
                """, epoch, previous) == 1);
        return epoch;
    }

    private String replay(UUID epoch, RecoveryLedger.Position target, String proof) {
        require(Boolean.TRUE.equals(jdbc.queryForObject("""
                SELECT EXISTS (SELECT FROM project2_maintenance.recovery_session WHERE epoch=? AND proof=?
                    AND target=?::pg_lsn AND system_id=? AND timeline=? AND completed_at IS NULL FOR UPDATE)
                """, Boolean.class, epoch, proof, target.lsn(), target.system(), target.timeline())));
        long head = ledger.head();
        // Domain writers need the new epoch for outbox entries. Other connections still see FENCED
        // until both the replay and its deferred database guard have succeeded.
        require(jdbc.update("""
                UPDATE public.async_runtime_state SET gate_state='OPEN'
                WHERE singleton AND recovery_epoch=? AND gate_state='FENCED'
                """, epoch) == 1);
        restore.applyProof(proof);
        require(ledger.head() == head);
        require(jdbc.update("""
                UPDATE project2_maintenance.recovery_session SET applied_head=?, completed_at=clock_timestamp()
                WHERE epoch=? AND proof=? AND completed_at IS NULL
                """, head, epoch, proof) == 1);
        return "Opened " + epoch + " at " + head;
    }
}
