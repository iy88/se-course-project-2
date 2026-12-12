package io.github.iy88.project2.search.domain;

import java.util.regex.Pattern;

/** Keeps markdown structure out of BM25 text while preserving code point offsets. */
public final class MarkdownText {
    private static final Pattern MATERIAL_MARKER = Pattern.compile("::material\\{[^}]*}");
    private static final Pattern HTML_TAG = Pattern.compile("<[^>]{1,200}>");
    private static final Pattern LINK_TARGET = Pattern.compile("\\([^)]{0,500}\\)");

    private MarkdownText() {
    }

    public static String sanitize(String markdown) {
        if (markdown == null || markdown.isEmpty()) {
            return "";
        }
        char[] text = markdown.toCharArray();
        blank(text, MATERIAL_MARKER, markdown);
        blank(text, HTML_TAG, markdown);
        blank(text, LINK_TARGET, markdown);
        for (int index = 0; index < text.length; index++) {
            if (isSyntax(text[index])) {
                text[index] = ' ';
            }
        }
        return new String(text);
    }

    private static void blank(char[] text, Pattern pattern, String markdown) {
        var matcher = pattern.matcher(markdown);
        while (matcher.find()) {
            for (int index = matcher.start(); index < matcher.end(); index++) {
                text[index] = ' ';
            }
        }
    }

    private static boolean isSyntax(char value) {
        return value == '#' || value == '*' || value == '`' || value == '_' || value == '>' || value == '|';
    }
}
