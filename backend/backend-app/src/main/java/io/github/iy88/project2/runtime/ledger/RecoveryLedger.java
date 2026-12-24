package io.github.iy88.project2.runtime.ledger;

import io.github.iy88.project2.core.recovery.RecoveryChange;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.time.Instant;
import java.util.HexFormat;
import java.util.Locale;
import java.util.Objects;
import java.util.function.Consumer;
import java.util.function.Predicate;
import java.util.regex.Pattern;
import org.springframework.stereotype.Component;
import tools.jackson.databind.json.JsonMapper;

@Component
final class RecoveryLedger {
    private static final Pattern LSN = Pattern.compile("[0-9A-Fa-f]{1,8}/[0-9A-Fa-f]{1,8}");
    private static final String GENESIS = "genesis";
    private static final JsonMapper JSON = JsonMapper.builder().build();
    private final LedgerObjects objects;

    RecoveryLedger(LedgerObjects objects) {
        this.objects = objects;
    }

    record Position(String system, int timeline, String lsn) {
        Position {
            require(system != null && !system.isBlank() && timeline > 0);
            offset(lsn);
        }

        // Each PostgreSQL history row ends an ancestor's WAL interval at the fork LSN.
        boolean inherited(Position target, String history) {
            if (!system.equals(target.system) || target.timeline >= timeline || history == null) {
                return false;
            }
            int previous = 0;
            long start = 0;
            boolean found = false;
            for (var line : history.lines().map(String::strip).toList()) {
                if (line.isEmpty() || line.startsWith("#")) {
                    continue;
                }
                var fields = line.split("\\s+", 3);
                require(fields.length >= 2);
                int ancestor = Integer.parseInt(fields[0]);
                long end = offset(fields[1]);
                require(ancestor > previous && ancestor < timeline && Long.compareUnsigned(start, end) <= 0);
                if (ancestor == target.timeline) {
                    found = Long.compareUnsigned(start, offset(target.lsn)) <= 0
                            && Long.compareUnsigned(offset(target.lsn), end) <= 0;
                }
                start = end;
                previous = ancestor;
            }
            return found && Long.compareUnsigned(start, offset(lsn)) <= 0;
        }

        boolean contains(Position earlier) {
            return earlier != null && system.equals(earlier.system) && timeline == earlier.timeline
                    && Long.compareUnsigned(offset(lsn), offset(earlier.lsn)) >= 0;
        }
    }

    record Entry(long seq, String previous, RecoveryChange change, String txid, Position origin) {}
    record Outcome(String entryDigest, boolean committed, Position upper) {}
    record Checkpoint(Position start, Position target, Instant created, long confirmed, long registered,
            String registeredDigest, String prefixDigest) {}
    record Envelope(byte[] body, String digest) {}
    record Backup(String proofDigest, Checkpoint checkpoint) {}
    private record Scan(long confirmed, String prefixDigest, String headDigest) {}

    // Descending keys make the first immutable registration the current head.
    private static String key(long seq) {
        return "registered/" + String.format(Locale.ROOT, "%019d", Long.MAX_VALUE - seq);
    }

    long head() {
        long head = latest("registered/");
        require(head == latest("heads/"));
        return head;
    }

    private long latest(String prefix) {
        var keys = objects.keys(prefix, 1);
        if (keys.isEmpty()) {
            return 0;
        }
        long seq = Long.MAX_VALUE - Long.parseLong(keys.getFirst().substring(prefix.length()));
        require(seq > 0 && keys.getFirst().equals(key(seq).replace("registered/", prefix)));
        return seq;
    }

    Entry entry(long seq) {
        Entry value = read(key(seq), Entry.class);
        require(value.seq == seq && value.change != null);
        require(digest(value).equals(read(key(seq).replace("registered/", "heads/"), String.class)));
        return value;
    }

    Entry prepare(RecoveryChange change, String txid, Position origin, long floor) {
        long last = head();
        require(last >= floor);
        Entry prior = last == 0 ? null : entry(last);
        require(prior == null || prior.origin.system.equals(origin.system));
        String previous = prior == null ? GENESIS : digest(prior);
        var entry = new Entry(Math.incrementExact(last), previous, change, txid, origin);
        write(key(entry.seq), entry);
        write(key(entry.seq).replace("registered/", "heads/"), digest(entry));
        return entry;
    }

    // Only the authoritative database can prove an unacknowledged transaction's outcome.
    void reconcile(Position current, java.util.function.Function<Entry, Boolean> transaction) {
        long registered = latest("registered/");
        long heads = latest("heads/");
        require(registered == heads || registered == heads + 1);
        String previous = GENESIS;
        for (long seq = 1; seq <= registered; seq++) {
            var item = seq <= heads ? entry(seq) : read(key(seq), Entry.class);
            require(item.seq == seq && item.change != null && previous.equals(item.previous));
            previous = digest(item);
            var result = outcome(item);
            if (seq > heads || result == null) {
                require(current.contains(item.origin) && item.txid != null && item.txid.matches("[0-9]+"));
                Boolean committed = transaction.apply(item);
                require(committed != null && (result == null || result.committed == committed));
                if (seq > heads) {
                    write(key(seq).replace("registered/", "heads/"), previous);
                }
                resolve(item, committed, committed ? current : null);
            }
        }
        require(head() == registered);
    }

    void resolve(Entry entry, boolean committed, Position upper) {
        var outcome = outcome(entry);
        if (outcome == null) {
            write("resolved/" + entry.seq, new Outcome(digest(entry), committed, upper));
        } else {
            require(outcome.committed == committed);
        }
    }

    Outcome outcome(Entry entry) {
        String key = "resolved/" + entry.seq;
        if (!objects.keys(key, 1).contains(key)) {
            return null;
        }
        var value = read(key, Outcome.class);
        require(digest(entry).equals(value.entryDigest));
        return value;
    }

    Backup checkpoint(Position start, Position target, Predicate<Entry> included) {
        require(target.contains(start));
        long registered = head();
        Scan scan = scan(registered, target, included, null, null);
        var checkpoint = new Checkpoint(start, target, Instant.now(), scan.confirmed, registered,
                scan.headDigest, scan.prefixDigest);
        String proof = digest(checkpoint);
        write("checkpoints/" + proof, checkpoint);
        return new Backup(proof, checkpoint);
    }

    void bind(String proof, java.util.UUID epoch) {
        write("checkpoint-epochs/" + proof, epoch.toString());
    }

    void requireSource(String proof, java.util.UUID epoch) {
        require(epoch.toString().equals(read("checkpoint-epochs/" + proof, String.class)));
    }

    Position target(String proof) {
        require(proof.matches("[0-9a-f]{64}"));
        var saved = read("checkpoints/" + proof, Checkpoint.class);
        require(proof.equals(digest(saved)));
        return saved.target;
    }

    void replay(String proof, Position restored, Predicate<Entry> included, Consumer<Entry> apply) {
        require(proof.matches("[0-9a-f]{64}"));
        var saved = read("checkpoints/" + proof, Checkpoint.class);
        require(proof.equals(digest(saved)) && restored.contains(saved.target));
        long registered = head();
        require(registered >= saved.registered && saved.confirmed <= saved.registered);
        scan(registered, saved.target, included, saved, apply);
        require(head() == registered);
    }

    // Replay is enclosed by a single transaction. Any unresolved registration rolls it back.
    private Scan scan(long last, Position target, Predicate<Entry> included, Checkpoint saved,
            Consumer<Entry> apply) {
        long confirmed = 0;
        String previous = GENESIS;
        String prefix = GENESIS;
        for (long seq = 1; seq <= last; seq++) {
            Entry entry = entry(seq);
            require(previous.equals(entry.previous) && entry.origin.system.equals(target.system));
            previous = digest(entry);
            Outcome result = outcome(entry);
            if (saved != null) {
                require(result != null && (seq != saved.registered || previous.equals(saved.registeredDigest)));
                if (seq > saved.confirmed && result.committed) {
                    apply.accept(entry);
                }
            }
            if (seq == confirmed + 1 && (saved == null || seq <= saved.confirmed)
                    && proven(entry, result, target, included)) {
                confirmed = seq;
                prefix = digest(new String[]{prefix, digest(result)});
            }
        }
        require(saved == null || (confirmed == saved.confirmed && prefix.equals(saved.prefixDigest)));
        return new Scan(confirmed, prefix, previous);
    }

    private static boolean proven(Entry entry, Outcome result, Position target, Predicate<Entry> included) {
        if (result == null || !result.committed) {
            return result != null;
        }
        return target.contains(result.upper) && result.upper.contains(entry.origin)
                && entry.txid != null && entry.txid.matches("[0-9]+") && included.test(entry);
    }

    private void write(String key, Object value) {
        var envelope = new Envelope(JSON.writeValueAsBytes(value), digest(value));
        objects.create(key, JSON.writeValueAsBytes(envelope));
    }

    private <T> T read(String key, Class<T> type) {
        var envelope = JSON.readValue(objects.read(key), Envelope.class);
        T value = JSON.readValue(envelope.body, type);
        require(Objects.equals(digest(value), envelope.digest));
        return value;
    }

    static String digest(Object value) {
        try {
            return HexFormat.of().formatHex(MessageDigest.getInstance("SHA-256").digest(JSON.writeValueAsBytes(value)));
        } catch (NoSuchAlgorithmException failure) {
            throw new IllegalStateException(failure);
        }
    }

    private static long offset(String lsn) {
        require(lsn != null && LSN.matcher(lsn).matches());
        String[] parts = lsn.split("/");
        return Long.parseLong(parts[0], 16) << 32 | Long.parseLong(parts[1], 16);
    }

    static void require(boolean valid) {
        if (!valid) {
            throw new IllegalStateException("Recovery evidence incomplete or inconsistent");
        }
    }
}
