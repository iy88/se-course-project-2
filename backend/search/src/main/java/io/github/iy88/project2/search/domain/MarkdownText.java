package io.github.iy88.project2.search.domain;

import java.util.List;
import java.util.Locale;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
import org.commonmark.ext.autolink.AutolinkExtension;
import org.commonmark.ext.gfm.tables.TablesExtension;
import org.commonmark.node.Code;
import org.commonmark.node.FencedCodeBlock;
import org.commonmark.node.HtmlInline;
import org.commonmark.node.IndentedCodeBlock;
import org.commonmark.node.Link;
import org.commonmark.node.Node;
import org.commonmark.node.SourceSpan;
import org.commonmark.node.Text;
import org.commonmark.parser.IncludeSourceSpans;
import org.commonmark.parser.Parser;

/**
 * Keeps the readable text of Markdown and replaces its structure with spaces of equal length, so every
 * remaining character keeps its offset in the source. Headings, code, formulas and link texts stay;
 * syntax markers, link targets, HTML and material references are removed. Ordinary parentheses and
 * comparison signs are text, because only what the Markdown grammar identifies as structure goes.
 */
public final class MarkdownText {
    private static final Pattern MATERIAL_MARKER = Pattern.compile("::material\\{[^}\n]*}");
    private static final Pattern HTML_NAME = Pattern.compile("</?([A-Za-z][A-Za-z0-9-]*)");
    private static final Pattern LINK_TARGET = Pattern.compile("(?:[A-Za-z][A-Za-z0-9+.-]*:|[/#])");
    private static final Pattern BLANK_LINE = Pattern.compile("\n[ \t]*\n");
    private static final Parser PARSER = Parser.builder()
            .includeSourceSpans(IncludeSourceSpans.BLOCKS_AND_INLINES)
            .extensions(List.of(TablesExtension.create(), AutolinkExtension.create())).build();

    private MarkdownText() {
    }

    public static String sanitize(String markdown) {
        if (markdown == null || markdown.isEmpty()) {
            return "";
        }
        // Source offsets count a line feed as one character, so a carriage return must not shift them.
        String source = markdown.indexOf('\r') < 0 ? markdown : markdown.replace("\r\n", " \n").replace('\r', '\n');
        SourceRanges ranges = new SourceRanges(source);
        keepReadable(PARSER.parse(source), source, ranges);
        keepFormulas(source, ranges);
        // A marker quoted as code, for example inside a fence, is content and stays.
        for (Matcher marker = MATERIAL_MARKER.matcher(source); marker.find(); ) {
            ranges.remove(marker.start(), marker.end());
        }
        return ranges.text();
    }

    private static void keepReadable(Node node, String source, SourceRanges ranges) {
        if (node instanceof Text) {
            ranges.readable(node);
        } else if (node instanceof IndentedCodeBlock) {
            ranges.verbatim(node);
        } else if (node instanceof Code code) {
            keepCode(code, source, ranges);
        } else if (node instanceof FencedCodeBlock block) {
            keepFenced(block, ranges);
        } else if (node instanceof HtmlInline html && !markup(html, source)) {
            ranges.readable(html);
        } else if (node instanceof Link link) {
            keepLink(link, source, ranges);
        } else {
            for (Node child = node.getFirstChild(); child != null; child = child.getNext()) {
                keepReadable(child, source, ranges);
            }
        }
    }

    private static void keepLink(Link link, String source, SourceRanges ranges) {
        if (!LINK_TARGET.matcher(link.getDestination()).find()) {
            // Brackets without a link target are text, such as x[1](2).
            ranges.readable(link);
        } else if (!addressOnly(link)) {
            for (Node child = link.getFirstChild(); child != null; child = child.getNext()) {
                keepReadable(child, source, ranges);
            }
        }
        // An address that only links to itself is a link target, not body text.
    }

    /** True when the visible text of a link is the address it links to. */
    private static boolean addressOnly(Link link) {
        StringBuilder shown = new StringBuilder();
        for (Node child = link.getFirstChild(); child != null; child = child.getNext()) {
            if (child instanceof Text text) {
                shown.append(text.getLiteral());
            }
        }
        String address = shown.toString();
        return address.equals(link.getDestination()) || link.getDestination().equals("mailto:" + address);
    }

    private static void keepCode(Code code, String source, SourceRanges ranges) {
        List<SourceSpan> spans = code.getSourceSpans();
        int start = spans.getFirst().getInputIndex();
        int end = spans.getLast().getInputIndex() + spans.getLast().getLength();
        while (start < source.length() && source.charAt(start) == '`') {
            start++;
        }
        while (end > start && source.charAt(end - 1) == '`') {
            end--;
        }
        ranges.verbatim(start, end);
    }

    private static void keepFenced(FencedCodeBlock block, SourceRanges ranges) {
        List<SourceSpan> spans = block.getSourceSpans();
        if (spans.size() < 2) {
            return;
        }
        SourceSpan last = spans.getLast();
        int end = last.getInputIndex() + last.getLength();
        if (block.getClosingFenceLength() != null) {
            end = last.getInputIndex();
        }
        ranges.verbatim(spans.get(1).getInputIndex(), end);
    }

    /** True for real markup; a name such as {@code String} in {@code List<String>} is ordinary text. */
    private static boolean markup(HtmlInline html, String source) {
        SourceSpan span = html.getSourceSpans().getFirst();
        String tag = source.substring(span.getInputIndex(), span.getInputIndex() + span.getLength());
        Matcher name = HTML_NAME.matcher(tag);
        if (!name.find()) {
            return true;
        }
        String element = name.group(1);
        // Keep comparisons such as a<b>c and generic type parameters such as <T>.
        if (element.length() == 1 && tag.length() == 3) {
            return Character.isLowerCase(element.charAt(0))
                    && source.indexOf("</" + element + ">", span.getInputIndex() + span.getLength()) >= 0;
        }
        return tag.charAt(1) == '/' || element.equals(element.toLowerCase(Locale.ROOT));
    }

    /** Keeps $…$ and $$…$$ formulas as written, so emphasis rules leave mathematics such as $a*b*c$ alone. */
    private static void keepFormulas(String source, SourceRanges ranges) {
        for (int index = source.indexOf('$'); index >= 0; index = source.indexOf('$', index)) {
            boolean display = index + 1 < source.length() && source.charAt(index + 1) == '$';
            int end = display ? displayFormulaEnd(source, index + 2) : inlineFormulaEnd(source, index + 1);
            if (end < 0) {
                index += display ? 2 : 1;
            } else {
                ranges.verbatim(index, end);
                index = end;
            }
        }
    }

    private static int inlineFormulaEnd(String source, int from) {
        if (from >= source.length() || Character.isWhitespace(source.charAt(from))) {
            return -1;
        }
        for (int index = from + 1; index < source.length() && source.charAt(index) != '\n'; index++) {
            boolean afterCharacter = !Character.isWhitespace(source.charAt(index - 1));
            boolean beforeNumber = index + 1 < source.length() && Character.isDigit(source.charAt(index + 1));
            if (source.charAt(index) == '$' && afterCharacter && !beforeNumber) {
                return index + 1;
            }
        }
        return -1;
    }

    private static int displayFormulaEnd(String source, int from) {
        for (int end = source.indexOf("$$", from); end >= 0; end = source.indexOf("$$", end + 2)) {
            if (!BLANK_LINE.matcher(source.substring(from, end)).find()) {
                return end + 2;
            }
        }
        return -1;
    }
}
