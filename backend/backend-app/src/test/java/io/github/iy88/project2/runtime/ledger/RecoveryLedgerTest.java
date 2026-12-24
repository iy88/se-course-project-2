package io.github.iy88.project2.runtime.ledger;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import io.github.iy88.project2.core.recovery.RecoveryChange;
import io.github.iy88.project2.core.recovery.RecoveryChange.Action;
import io.github.iy88.project2.runtime.ledger.RecoveryLedger.Entry;
import io.github.iy88.project2.runtime.ledger.RecoveryLedger.Position;
import java.time.Instant;
import java.util.ArrayList;
import java.util.List;
import java.util.TreeMap;
import java.util.UUID;
import org.junit.jupiter.api.Test;

class RecoveryLedgerTest {
    private static final Position START = new Position("cluster", 1, "0/10");
    private static final Position TARGET = new Position("cluster", 1, "0/FF");
    private static final Position LATE = new Position("cluster", 1, "0/100");
    private final MemoryObjects objects = new MemoryObjects();
    private final RecoveryLedger ledger = new RecoveryLedger(objects);

    @Test
    void promotedTimelineRequiresAProvenAncestorAndItsWalInterval() {
        var promoted = new Position("cluster", 5, "0/500");
        String history = "1\t0/FF\tfirst fork\n3\t0/300\tsecond fork\n";
        assertThat(promoted.contains(TARGET)).isFalse();
        assertThat(promoted.inherited(TARGET, history)).isTrue();
        assertThat(promoted.inherited(LATE, history)).isFalse();
        assertThat(promoted.inherited(new Position("other", 1, "0/FF"), history)).isFalse();
        assertThat(promoted.inherited(new Position("cluster", 2, "0/100"), history)).isFalse();
        assertThat(promoted.inherited(new Position("cluster", 3, "0/10"), history)).isFalse();
        assertThat(promoted.inherited(new Position("cluster", 3, "0/100"), history)).isTrue();
        assertThat(promoted.inherited(TARGET, "1 0/600")).isFalse();
        assertThatThrownBy(() -> promoted.inherited(TARGET, "1 0/FF\n3 0/10"))
                .isInstanceOf(IllegalStateException.class);
    }

    @Test
    void lateConfirmationNeverMovesTheBackupPastOneHundred() {
        for (int i = 1; i <= 100; i++) {
            ledger.resolve(prepare(Action.DELETE_SESSION, String.valueOf(i)), true, TARGET);
        }
        var late = prepare(Action.DELETE_MESSAGE, "101");
        ledger.resolve(late, true, LATE);
        var saved = ledger.checkpoint(START, TARGET, entry -> true);
        assertThat(saved.checkpoint().confirmed()).isEqualTo(100);
        assertThat(saved.checkpoint().registered()).isEqualTo(101);
        List<Entry> replayed = new ArrayList<>();
        ledger.replay(saved.proofDigest(), TARGET, entry -> true, replayed::add);
        assertThat(replayed).containsExactly(late);
        assertThatThrownBy(() -> ledger.replay(saved.proofDigest(), START, e -> true, replayed::add))
                .isInstanceOf(IllegalStateException.class);
    }

    @Test
    void pendingStopsThePrefixAndAbortAllowsReplayThroughTheCurrentHead() {
        var pending = prepare(Action.DISABLE, "1");
        var saved = ledger.checkpoint(START, TARGET, entry -> true);
        assertThat(saved.checkpoint().confirmed()).isZero();
        var disabled = prepare(Action.DISABLE, "2");
        ledger.resolve(disabled, true, LATE);
        var enabled = prepare(Action.ENABLE, "3");
        ledger.resolve(enabled, true, LATE);
        List<Entry> replayed = new ArrayList<>();
        assertThatThrownBy(() -> ledger.replay(saved.proofDigest(), TARGET, e -> true, replayed::add))
                .isInstanceOf(IllegalStateException.class);
        ledger.resolve(pending, false, null);
        ledger.replay(saved.proofDigest(), TARGET, e -> true, replayed::add);
        assertThat(replayed).containsExactly(disabled, enabled);
    }

    @Test
    void missingWalTransactionAndMismatchedTimelineRetainCommittedFacts() {
        var missing = prepare(Action.TAKE_DOWN, null);
        ledger.resolve(missing, true, TARGET);
        var noWal = prepare(Action.DELETE_SESSION, "2");
        ledger.resolve(noWal, true, null);
        var mismatch = prepare(Action.DELETE_MESSAGE, "3");
        ledger.resolve(mismatch, true, new Position("cluster", 2, "0/20"));
        var saved = ledger.checkpoint(START, TARGET, e -> true);
        assertThat(saved.checkpoint().confirmed()).isZero();
        List<Entry> replayed = new ArrayList<>();
        ledger.replay(saved.proofDigest(), TARGET, e -> true, replayed::add);
        assertThat(replayed).containsExactly(missing, noWal, mismatch);
    }

    @Test
    void unreadableObjectsSequenceGapsAndTamperingBlockAdmission() {
        var first = prepare(Action.TAKE_DOWN, "1");
        ledger.resolve(first, true, TARGET);
        var second = prepare(Action.DELETE_SESSION, "2");
        ledger.resolve(second, true, TARGET);
        var saved = ledger.checkpoint(START, TARGET, e -> true);
        var key = objects.keys("registered/", 2).getLast();
        var bytes = objects.data.remove(key);
        assertThatThrownBy(() -> ledger.replay(saved.proofDigest(), TARGET, e -> true, e -> {}))
                .isInstanceOf(IllegalStateException.class);
        objects.data.put(key, objects.data.get(objects.keys("registered/", 1).getFirst()));
        assertThatThrownBy(() -> ledger.replay(saved.proofDigest(), TARGET, e -> true, e -> {}))
                .isInstanceOf(IllegalStateException.class);
        objects.data.put(key, bytes);
        assertThatThrownBy(() -> ledger.replay(saved.proofDigest(), TARGET, e -> false, e -> {}))
                .isInstanceOf(IllegalStateException.class);
        objects.data.remove(objects.keys("registered/", 1).getFirst());
        assertThatThrownBy(() -> ledger.replay(saved.proofDigest(), TARGET, e -> true, e -> {}))
                .isInstanceOf(IllegalStateException.class);
    }

    @Test
    void lostHeadAfterBackupCannotHideANewerCommittedDeletion() {
        var saved = ledger.checkpoint(START, TARGET, e -> true);
        ledger.resolve(prepare(Action.DELETE_SESSION, "1"), true, LATE);
        objects.data.remove(objects.keys("heads/", 1).getFirst());
        assertThatThrownBy(() -> ledger.replay(saved.proofDigest(), TARGET, e -> true, e -> {}))
                .isInstanceOf(IllegalStateException.class);
    }

    @Test
    void unsignedLsnAndTimelineAreComparedNumerically() {
        var position = new Position("cluster", 1, "80000000/0");
        assertThat(position.contains(new Position("cluster", 1, "7FFFFFFF/FFFFFFFF"))).isTrue();
        assertThat(position.contains(new Position("other", 1, "0/1"))).isFalse();
        assertThat(position.contains(new Position("cluster", 2, "0/1"))).isFalse();
        assertThatThrownBy(() -> new Position("cluster", 1, "0/100000000"))
                .isInstanceOf(IllegalStateException.class);
    }

    private Entry prepare(Action action, String txid) {
        var change = new RecoveryChange(UUID.randomUUID(), action, UUID.randomUUID(), UUID.randomUUID(),
                UUID.randomUUID(), 1, Instant.now());
        return ledger.prepare(change, txid, START, 0);
    }

    static final class MemoryObjects implements LedgerObjects {
        final TreeMap<String, byte[]> data = new TreeMap<>();
        boolean rejectResolution;
        boolean rejectRegistration;
        boolean rejectHead;

        @Override
        public void create(String key, byte[] value) {
            RecoveryLedger.require(!rejectHead || !key.startsWith("heads/"));
            RecoveryLedger.require(!rejectRegistration || !key.startsWith("registered/"));
            RecoveryLedger.require(!rejectResolution || !key.startsWith("resolved/"));
            RecoveryLedger.require(data.putIfAbsent(key, value) == null);
        }

        @Override
        public byte[] read(String key) {
            RecoveryLedger.require(data.containsKey(key));
            return data.get(key);
        }

        @Override
        public List<String> keys(String prefix, int limit) {
            return data.keySet().stream().filter(k -> k.startsWith(prefix)).limit(limit).toList();
        }
    }
}
