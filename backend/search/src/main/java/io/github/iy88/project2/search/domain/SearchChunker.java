package io.github.iy88.project2.search.domain;

import java.util.ArrayList;
import java.util.List;

/**
 * Splits one section or material text with structure-first boundaries. The limit counts Unicode
 * code points in the sent title prefix and body. Every source code point is retained exactly once
 * at its own offset, so a chunk range also locates the hit in the source.
 */
public final class SearchChunker {
    public static final int DEFAULT_MAX_CODE_POINTS = 1_200;
    private static final String PARAGRAPH = "\n";
    private static final String SENTENCE = "。！？!?；;";
    private static final String CLAUSE = "，,、：:";
    private static final String SPACE = " \t\r\n\u3000";

    public List<SearchChunk> chunks(String stablePrefix, String title, SourceText source, String body,
            int maxCodePoints) {
        return chunks(stablePrefix, title, "", source, body, maxCodePoints);
    }

    /** Includes optional source context without changing chunk identity or source offsets. */
    public List<SearchChunk> chunks(String stablePrefix, String title, String context,
            SourceText source, String body, int maxCodePoints) {
        if (maxCodePoints < 32) {
            throw new IllegalArgumentException("Chunk limit is too small");
        }
        String readable = source == SourceText.MARKDOWN ? MarkdownText.sanitize(body) : body;
        int[] points = readable.codePoints().toArray();
        String prefix = prefix(title, maxCodePoints);
        int prefixLength = prefix.codePointCount(0, prefix.length());
        int available = maxCodePoints - prefixLength - (prefix.isEmpty() ? 0 : 1);
        if (available < 1) {
            throw new IllegalArgumentException("Title prefix leaves no room for body text");
        }
        if (points.length == 0) {
            return List.of();
        }
        List<SearchChunk> chunks = new ArrayList<>();
        int position = 0;
        int ordinal = 0;
        while (position < points.length) {
            int remaining = points.length - position;
            int end;
            if (remaining <= available) {
                end = points.length;
            } else {
                end = boundary(points, position, position + available);
                if (end <= position) {
                    end = position + available;
                }
            }
            int[] range = trim(points, position, end);
            if (range[0] < range[1]) {
                String text = new String(points, range[0], range[1] - range[0]);
                text = withContext(text, context, available - (range[1] - range[0]));
                String sent = prefix.isEmpty() ? text : prefix + "\n" + text;
                chunks.add(new SearchChunk(stablePrefix + "#" + ordinal, sent, range[0], range[1]));
                ordinal++;
            }
            position = end;
            while (position < points.length && isSpace(points[position])) {
                position++;
            }
        }
        return chunks;
    }

    private static String withContext(String text, String context, int remaining) {
        if (context.isEmpty() || context.codePointCount(0, context.length()) + 1 > remaining) {
            return text;
        }
        return context + "\n" + text;
    }

    private static String prefix(String title, int maxCodePoints) {
        if (title == null || title.isBlank()) {
            return "";
        }
        int limit = Math.max(1, maxCodePoints / 3);
        int[] points = title.strip().codePoints().toArray();
        if (points.length <= limit) {
            return new String(points, 0, points.length);
        }
        return new String(points, 0, limit) + "…";
    }

    private static int boundary(int[] points, int position, int candidate) {
        int paragraph = lastBoundary(points, position, candidate, PARAGRAPH);
        if (paragraph > position) {
            return paragraph;
        }
        int sentence = lastBoundary(points, position, candidate, SENTENCE);
        if (sentence > position) {
            return sentence;
        }
        int clause = lastBoundary(points, position, candidate, CLAUSE);
        if (clause > position) {
            return clause;
        }
        int space = lastBoundary(points, position, candidate, SPACE);
        return Math.max(space, position);
    }

    private static int lastBoundary(int[] points, int position, int candidate, String markers) {
        for (int index = candidate - 1; index > position; index--) {
            if (markers.indexOf(points[index]) >= 0) {
                return index + 1;
            }
        }
        return -1;
    }

    private static int[] trim(int[] points, int start, int end) {
        int left = start;
        int right = end;
        while (left < right && isSpace(points[left])) {
            left++;
        }
        while (right > left && isSpace(points[right - 1])) {
            right--;
        }
        return new int[] {left, right};
    }

    private static boolean isSpace(int value) {
        return Character.isWhitespace(value) || Character.isSpaceChar(value);
    }
}
