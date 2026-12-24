package io.github.iy88.project2.runtime.ledger;

import io.github.iy88.project2.account.admin.AccountAdministration;
import io.github.iy88.project2.material.takedown.MaterialTakedowns;
import io.github.iy88.project2.qa.QaSessionService;
import io.github.iy88.project2.runtime.ledger.RecoveryLedger.Entry;
import io.github.iy88.project2.runtime.ledger.RecoveryLedger.Position;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.transaction.support.TransactionSynchronizationManager;
import tools.jackson.databind.json.JsonMapper;

@Service
public class RecoveryRestore {
    private final RecoveryJournal journal;
    private final RecoveryLedger ledger;
    private final JdbcTemplate jdbc;
    private final QaSessionService sessions;
    private final AccountAdministration accounts;
    private final MaterialTakedowns materials;

    RecoveryRestore(RecoveryJournal journal, RecoveryLedger ledger, JdbcTemplate jdbc,
            QaSessionService sessions, AccountAdministration accounts, MaterialTakedowns materials) {
        this.journal = journal;
        this.ledger = ledger;
        this.jdbc = jdbc;
        this.sessions = sessions;
        this.accounts = accounts;
        this.materials = materials;
    }

    @Transactional
    public String checkpoint(String system, int timeline, String startLsn, String targetLsn) {
        journal.lock();
        var target = new Position(system, timeline, targetLsn);
        RecoveryLedger.require(journal.position().contains(target));
        var backup = ledger.checkpoint(new Position(system, timeline, startLsn), target, journal::included);
        jdbc.update("INSERT INTO qa_recovery_checkpoint(proof_digest,manifest) VALUES (?,?::jsonb)",
                backup.proofDigest(), JsonMapper.builder().build().writeValueAsString(backup.checkpoint()));
        return backup.proofDigest();
    }

    @Transactional
    public void replay(String proofDigest) {
        journal.lock();
        RecoveryLedger.require(Boolean.TRUE.equals(jdbc.queryForObject(
                "SELECT gate_state <> 'OPEN' FROM async_runtime_state WHERE singleton FOR UPDATE", Boolean.class)));
        applyProof(proofDigest);
    }

    void applyProof(String proofDigest) {
        TransactionSynchronizationManager.bindResource(RecoveryRestore.class, proofDigest);
        try {
            var target = ledger.target(proofDigest);
            RecoveryLedger.require(journal.includesTarget(target));
            ledger.replay(proofDigest, target, journal::included, this::apply);
        } finally {
            TransactionSynchronizationManager.unbindResource(RecoveryRestore.class);
        }
    }

    private void apply(Entry entry) {
        var receipts = jdbc.queryForList("SELECT entry_digest FROM qa_recovery_tombstone WHERE ledger_seq = ?",
                String.class, entry.seq());
        if (!receipts.isEmpty()) {
            RecoveryLedger.require(receipts.getFirst().equals(RecoveryLedger.digest(entry)));
            return;
        }
        var change = entry.change();
        switch (change.action()) {
            case DELETE_SESSION -> sessions.deleteSession(change.actor(), change.target());
            case DELETE_MESSAGE -> sessions.deleteMessage(change.actor(), change.target(), change.child(),
                    Long.toString(change.revision()));
            case TAKE_DOWN -> materials.restoreTakedown(change);
            case DISABLE, ENABLE -> accounts.restoreStatus(change);
        }
        journal.insert(entry, true);
    }
}
