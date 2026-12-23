package io.github.iy88.project2.qa.stream;

import java.util.ArrayList;
import java.util.BitSet;
import java.util.List;
import java.util.Objects;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
import org.commonmark.ext.gfm.tables.TablesExtension;
import org.commonmark.node.Node;
import org.commonmark.node.Paragraph;
import org.commonmark.node.Text;
import org.commonmark.parser.IncludeSourceSpans;
import org.commonmark.parser.Parser;

/**
 * Collects answer deltas until flush so later lines can resolve Markdown block ownership.
 * A standalone marker binds the previous paragraph. A sentence suffix must belong to
 * direct text in a top-level paragraph.
 */
public final class QaCitationMarkdownParser {
    private static final Parser MARKDOWN = Parser.builder()
            .includeSourceSpans(IncludeSourceSpans.BLOCKS_AND_INLINES)
            .extensions(List.of(TablesExtension.create())).build();
    private static final Pattern TERMINATOR = Pattern.compile("([。！？.!?])[ \\t]*$");
    private static final Pattern MARKER =
            Pattern.compile("^[ \\t]*\\[cite:([1-9][0-9]*+(?:,[1-9][0-9]*+)*+)\\][ \\t]*$");

    @FunctionalInterface
    public interface Sink {
        void paragraph(String markdown, List<String> citationTokens);
    }

    private record Fence(char marker, int length) { }

    private final Sink sink;
    private final StringBuilder answer = new StringBuilder();
    private final List<String> paragraphLines = new ArrayList<>();
    private final List<String> paragraphTokens = new ArrayList<>();
    private Fence fence;
    private boolean math;
    private boolean blankAfterParagraph;
    private boolean markerAfterParagraph;

    public QaCitationMarkdownParser(Sink sink) {
        this.sink = Objects.requireNonNull(sink, "sink is required");
    }

    public void accept(CharSequence text) {
        if (text != null) {
            answer.append(text);
        }
    }

    public void flush() {
        String source = answer.toString().replace("\r\n", "\n").replace('\r', '\n');
        answer.setLength(0);
        BitSet prose = topLevelText(source);
        int offset = 0;
        for (String line : source.lines().toList()) {
            int marker = line.lastIndexOf("[cite:");
            processLine(line, marker > 0 && prose.get(offset + marker) ? marker : -1);
            offset += line.length() + 1;
        }
        flushParagraph();
        fence = null;
        math = false;
    }

    private static BitSet topLevelText(String source) {
        BitSet prose = new BitSet();
        if (!source.contains("[cite:")) {
            return prose;
        }
        Node document = MARKDOWN.parse(source);
        for (Node block = document.getFirstChild(); block != null; block = block.getNext()) {
            if (block instanceof Paragraph) {
                markText(block, prose);
            }
        }
        return prose;
    }

    private static void markText(Node block, BitSet prose) {
        for (Node inline = block.getFirstChild(); inline != null; inline = inline.getNext()) {
            if (inline instanceof Text) {
                for (var span : inline.getSourceSpans()) {
                    prose.set(span.getInputIndex(), span.getInputIndex() + span.getLength());
                }
            }
        }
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

    private void processLine(String current, int sentenceMarker) {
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
        if (sentenceMarker > 0 && handleSentenceCitation(current, sentenceMarker)) {
            return;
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

    private boolean handleSentenceCitation(String current, int marker) {
        String body = current.substring(0, marker).stripTrailing();
        if (body.isEmpty() || !isPlainProse(current.stripLeading())) {
            return false;
        }
        String suffix = current.substring(marker);
        Matcher punctuation = TERMINATOR.matcher(suffix);
        if (punctuation.find()) {
            if (body.contains("[cite:") || current.matches("^(?: {4}| {0,3}\\t).*")) {
                return false;
            }
            body += punctuation.group(1);
            suffix = suffix.substring(0, punctuation.start());
        } else if (!TERMINATOR.matcher(body).find()) {
            return false;
        }
        List<String> tokens = parseMarkerNumbers(suffix);
        if (tokens == null) {
            return false;
        }
        handleTextLine(body);
        handleMarker(tokens);
        return true;
    }

    private static boolean isPlainProse(String body) {
        if (body.startsWith("~~~")) {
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
