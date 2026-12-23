package io.github.iy88.project2.qa.stream;

import java.util.ArrayList;
import java.util.List;
import java.util.Objects;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * Incremental parser for the model citation protocol: a {@code [cite:1,2]} line or sentence suffix
 * after a body paragraph declares that paragraph's citation numbers. Paragraphs are buffered
 * until their boundary or citation line so the emitted part kind and citation order are final
 * before the first visible delta.
 */
public final class QaCitationMarkdownParser {
    private static final Pattern MARKER =
            Pattern.compile("^[ \\t]*\\[cite:([1-9][0-9]*+(?:,[1-9][0-9]*+)*+)\\][ \\t]*$");

    @FunctionalInterface
    public interface Sink {
        void paragraph(String markdown, List<String> citationTokens);
    }

    private record Fence(char marker, int length) { }

    private final Sink sink;
    private final StringBuilder line = new StringBuilder();
    private final List<String> paragraphLines = new ArrayList<>();
    private final List<String> paragraphTokens = new ArrayList<>();
    private Fence fence;
    private boolean math;
    private boolean pendingCr;
    private boolean blankAfterParagraph;
    private boolean markerAfterParagraph;

    public QaCitationMarkdownParser(Sink sink) {
        this.sink = Objects.requireNonNull(sink, "sink is required");
    }

    public void accept(CharSequence text) {
        if (text == null) {
            return;
        }
        for (int index = 0; index < text.length(); index++) {
            acceptChar(text.charAt(index));
        }
    }

    public void flush() {
        if (line.length() > 0) {
            String remaining = line.toString();
            line.setLength(0);
            processLine(remaining);
        }
        pendingCr = false;
        if (!paragraphLines.isEmpty()) {
            flushParagraph();
        }
        fence = null;
        math = false;
    }

    /** Returns marker numbers when the line is a syntactically valid independent marker line. */
    public static List<String> parseMarkerNumbers(String line) {
        if (line == null) {
            return null;
        }
        Matcher matcher = MARKER.matcher(line);
        if (!matcher.matches()) {
            return null;
        }
        List<String> tokens = List.of(matcher.group(1).split(","));
        for (String token : tokens) {
            if (token.length() > 10 || (token.length() == 10 && token.compareTo("2147483647") > 0)) {
                return null;
            }
        }
        return tokens;
    }

    private void acceptChar(char value) {
        if (pendingCr) {
            pendingCr = false;
            if (value == '\n') {
                return;
            }
        }
        if (value == '\n') {
            emitBufferedLine();
            return;
        }
        if (value == '\r') {
            emitBufferedLine();
            pendingCr = true;
            return;
        }
        line.append(value);
    }

    private void emitBufferedLine() {
        String current = line.toString();
        line.setLength(0);
        processLine(current);
    }

    private void processLine(String current) {
        if (fence != null) {
            paragraphLines.add(current);
            if (closesFence(current)) {
                fence = null;
            }
            return;
        }
        String trimmed = current.strip();
        if (math || trimmed.startsWith("$$")) {
            math = math ? !trimmed.endsWith("$$") : trimmed.length() == 2 || !trimmed.endsWith("$$");
            handleTextLine(current);
            return;
        }
        int marker = current.lastIndexOf("[cite:");
        if (marker > 0 && sentenceEndsBefore(current, marker)) {
            List<String> suffix = parseMarkerNumbers(current.substring(marker));
            if (suffix != null) {
                handleTextLine(current.substring(0, marker).stripTrailing());
                handleMarker(suffix);
                return;
            }
        }
        List<String> tokens = parseMarkerNumbers(current);
        if (tokens != null) {
            handleMarker(tokens);
            return;
        }
        if (current.isBlank()) {
            handleBlankLine();
            return;
        }
        handleTextLine(current);
    }

    private static boolean sentenceEndsBefore(String current, int marker) {
        String body = current.substring(0, marker).strip();
        if (body.isEmpty() || "。！？.!?".indexOf(body.charAt(body.length() - 1)) < 0) {
            return false;
        }
        return ">#|-+*".indexOf(body.charAt(0)) < 0 && !body.contains("|")
                && !body.contains("\u0060") && !body.contains("$") && !body.contains("\\")
                && !body.matches("[0-9]+[.)]\\s.*");
    }

    private void handleMarker(List<String> tokens) {
        if (paragraphLines.isEmpty()) {
            return;
        }
        paragraphTokens.addAll(tokens);
        markerAfterParagraph = true;
    }

    private void handleBlankLine() {
        if (!paragraphLines.isEmpty()) {
            blankAfterParagraph = true;
        }
    }

    private void handleTextLine(String current) {
        if (!paragraphLines.isEmpty() && (blankAfterParagraph || markerAfterParagraph)) {
            flushParagraph();
        }
        Fence opening = math ? null : openingFence(current);
        if (opening != null) {
            fence = opening;
        }
        paragraphLines.add(current);
        blankAfterParagraph = false;
        markerAfterParagraph = false;
    }

    private void flushParagraph() {
        if (paragraphLines.isEmpty()) {
            paragraphTokens.clear();
            blankAfterParagraph = false;
            markerAfterParagraph = false;
            return;
        }
        String markdown = String.join("\n", paragraphLines);
        List<String> tokens = List.copyOf(paragraphTokens);
        paragraphLines.clear();
        paragraphTokens.clear();
        blankAfterParagraph = false;
        markerAfterParagraph = false;
        if (!markdown.isEmpty()) {
            sink.paragraph(markdown, tokens);
        }
    }

    private static Fence openingFence(String current) {
        String trimmed = current.stripLeading();
        if (trimmed.isEmpty()) {
            return null;
        }
        char marker = trimmed.charAt(0);
        if (marker != '`' && marker != '~') {
            return null;
        }
        int length = 0;
        while (length < trimmed.length() && trimmed.charAt(length) == marker) {
            length++;
        }
        return length >= 3 ? new Fence(marker, length) : null;
    }

    private boolean closesFence(String current) {
        String trimmed = current.stripLeading();
        int length = 0;
        while (length < trimmed.length() && trimmed.charAt(length) == fence.marker()) {
            length++;
        }
        return length >= fence.length() && trimmed.substring(length).isBlank();
    }
}
