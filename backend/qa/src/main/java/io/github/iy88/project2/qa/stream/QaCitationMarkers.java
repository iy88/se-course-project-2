package io.github.iy88.project2.qa.stream;

import java.util.LinkedHashSet;
import java.util.List;
import java.util.Set;

/** Extracts legal paragraph and sentence citation ordinals from raw answer Markdown. */
public final class QaCitationMarkers {
    private QaCitationMarkers() {
    }

    public static Set<Integer> citedOrdinals(String markdown) {
        Set<Integer> result = new LinkedHashSet<>();
        if (markdown == null || markdown.isEmpty()) {
            return result;
        }
        QaCitationMarkdownParser parser = new QaCitationMarkdownParser(
                (text, tokens) -> addTokens(result, tokens));
        parser.accept(markdown);
        parser.flush();
        return result;
    }

    private static void addTokens(Set<Integer> result, List<String> tokens) {
        if (tokens == null) {
            return;
        }
        for (String token : tokens) {
            if (token == null || token.isEmpty() || token.charAt(0) == '0') {
                continue;
            }
            boolean digits = true;
            for (int index = 0; index < token.length(); index++) {
                if (!Character.isDigit(token.charAt(index))) {
                    digits = false;
                    break;
                }
            }
            if (!digits) {
                continue;
            }
            try {
                int value = Integer.parseInt(token);
                if (value > 0) {
                    result.add(value);
                }
            } catch (NumberFormatException ignored) {
                // Out-of-range marker numbers never authorize a citation.
            }
        }
    }
}
