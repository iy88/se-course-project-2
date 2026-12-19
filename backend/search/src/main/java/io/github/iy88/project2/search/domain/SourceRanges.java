package io.github.iy88.project2.search.domain;

import java.util.Arrays;
import org.commonmark.node.Node;
import org.commonmark.node.SourceSpan;

/**
 * Decides for each source character whether it stays readable. Every other character that is not
 * whitespace becomes a space, so the readable text keeps the length and offsets of its source.
 */
final class SourceRanges {
    private final String source;
    private final boolean[] readable;
    private final boolean[] removed;
    private final boolean[] verbatim;

    SourceRanges(String source) {
        this.source = source;
        this.readable = new boolean[source.length()];
        this.removed = new boolean[source.length()];
        this.verbatim = new boolean[source.length()];
    }

    String text() {
        char[] characters = source.toCharArray();
        for (int index = 0; index < characters.length; index++) {
            if ((removed[index] || !readable[index]) && !Character.isWhitespace(characters[index])) {
                characters[index] = ' ';
            }
        }
        return new String(characters);
    }

    void readable(Node node) {
        for (SourceSpan span : node.getSourceSpans()) {
            readable(span.getInputIndex(), span.getInputIndex() + span.getLength());
        }
    }

    void readable(int start, int end) {
        Arrays.fill(readable, start, end, true);
    }

    void verbatim(Node node) {
        for (SourceSpan span : node.getSourceSpans()) {
            verbatim(span.getInputIndex(), span.getInputIndex() + span.getLength());
        }
    }

    /** Nothing inside the range is removed, not even a marker that otherwise looks like syntax. */
    void verbatim(int start, int end) {
        readable(start, end);
        Arrays.fill(verbatim, start, end, true);
    }

    void remove(int start, int end) {
        for (int index = start; index < end; index++) {
            if (!verbatim[index]) {
                removed[index] = true;
            }
        }
    }
}
