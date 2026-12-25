package io.github.iy88.project2.qa.rag;

import java.io.DataInputStream;
import java.io.IOException;
import java.io.UncheckedIOException;
import java.nio.charset.StandardCharsets;
import java.text.Normalizer;
import java.util.HashMap;
import java.util.Map;
import java.util.Objects;
import java.util.PriorityQueue;
import java.util.regex.Pattern;
import java.util.zip.GZIPInputStream;

/** NFC and byte-level BPE for ordinary text only. The chat template supplies control tokens. */
final class QwenTextTokens {
    private static final Pattern PIECES = Pattern.compile(
            "(?i:'s|'t|'re|'ve|'m|'ll|'d)|[^\\r\\n\\p{L}\\p{N}]?[\\p{L}\\p{M}]+|\\p{N}"
                    + "| ?[^\\s\\p{L}\\p{M}\\p{N}]+[\\r\\n]*|\\s*[\\r\\n]+|\\s+(?!\\S)|\\s+",
            Pattern.UNICODE_CHARACTER_CLASS);
    private static final int[] BYTES = new int[256];
    private static final Map<Long, Rule> RULES = loadRules();

    private QwenTextTokens() {
    }

    static long count(String text) {
        var pieces = PIECES.matcher(Normalizer.normalize(text, Normalizer.Form.NFC));
        long tokens = 0;
        while (pieces.find()) {
            tokens += countPiece(pieces.group().getBytes(StandardCharsets.UTF_8));
        }
        return tokens;
    }

    private static Map<Long, Rule> loadRules() {
        var resource = Objects.requireNonNull(QwenTextTokens.class.getResourceAsStream("/qwen/merges.bin.gz"));
        try (var input = new DataInputStream(new GZIPInputStream(resource))) {
            for (int i = 0; i < BYTES.length; i++) {
                BYTES[i] = input.readInt();
            }
            int count = input.readInt();
            var rules = HashMap.<Long, Rule>newHashMap(count);
            for (int i = 0; i < count; i++) {
                rules.put(pair(input.readInt(), input.readInt()), new Rule(i, input.readInt()));
            }
            return rules;
        } catch (IOException failure) {
            throw new UncheckedIOException(failure);
        }
    }

    private static long pair(int left, int right) {
        return ((long) left << 32) | right;
    }

    private static int countPiece(byte[] bytes) {
        if (bytes.length < 2) {
            return bytes.length;
        }
        var queue = new PriorityQueue<Merge>();
        Symbol tail = null;
        for (int i = 0; i < bytes.length; i++) {
            Symbol next = new Symbol(BYTES[Byte.toUnsignedInt(bytes[i])], i);
            link(tail, next, queue);
            tail = next;
        }
        int count = bytes.length;
        while (!queue.isEmpty()) {
            Merge merge = queue.remove();
            if (merge.left.next != merge.right || merge.right.previous != merge.left) {
                continue;
            }
            Symbol joined = new Symbol(merge.rule.token, merge.left.offset);
            link(merge.left.previous, joined, queue);
            link(joined, merge.right.next, queue);
            count--;
        }
        return count;
    }

    private static void link(Symbol left, Symbol right, PriorityQueue<Merge> queue) {
        if (left == null || right == null) {
            return;
        }
        left.next = right;
        right.previous = left;
        Rule rule = RULES.get(pair(left.token, right.token));
        if (rule != null) {
            queue.add(new Merge(left, right, rule));
        }
    }

    private static final class Symbol {
        private final int token;
        private final int offset;
        private Symbol previous;
        private Symbol next;

        private Symbol(int token, int offset) {
            this.token = token;
            this.offset = offset;
        }
    }

    private record Rule(int rank, int token) { }

    private record Merge(Symbol left, Symbol right, Rule rule) implements Comparable<Merge> {
        @Override
        public int compareTo(Merge other) {
            int byRank = Integer.compare(rule.rank, other.rule.rank);
            return byRank != 0 ? byRank : Integer.compare(left.offset, other.left.offset);
        }
    }
}
