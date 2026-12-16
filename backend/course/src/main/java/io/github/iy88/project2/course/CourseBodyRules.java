package io.github.iy88.project2.course;

import java.util.HashSet;
import java.util.Set;
import java.util.UUID;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
import org.commonmark.node.HtmlBlock;
import org.commonmark.node.HtmlInline;
import org.commonmark.node.Image;
import org.commonmark.node.Link;
import org.commonmark.node.Node;
import org.commonmark.parser.Parser;

/** Markdown safety and material reference marker validation for course section bodies. */
final class CourseBodyRules {
    private static final Pattern BASE64 = Pattern.compile("[A-Za-z0-9+/]{200,}={0,2}");
    private static final Pattern SIGNED_URL = Pattern.compile("(?i)X-Amz-Signature|(?i)signature=.{20,}");
    private static final Pattern REFERENCE_MARKER = Pattern.compile("::material\\{ref=\"([^\"]*)\"\\}");
    private static final Parser MARKDOWN_PARSER = Parser.builder().build();

    private CourseBodyRules() {
    }

    static void validateMarkdown(String body) {
        if (BASE64.matcher(body).find()) {
            throw CourseFailure.invalidInput("INVALID_MARKDOWN", "Inline binary data is not allowed.");
        }
        if (SIGNED_URL.matcher(body).find()) {
            throw CourseFailure.invalidInput("INVALID_MARKDOWN", "Signed URLs are not allowed.");
        }
        validateNodes(MARKDOWN_PARSER.parse(body));
    }

    private static void validateNodes(Node node) {
        for (Node child = node.getFirstChild(); child != null; child = child.getNext()) {
            if (child instanceof HtmlInline || child instanceof HtmlBlock) {
                throw CourseFailure.invalidInput("INVALID_MARKDOWN", "Raw HTML is not allowed.");
            }
            if ((child instanceof Link link && isUnsafeTarget(link.getDestination()))
                    || (child instanceof Image image && isUnsafeTarget(image.getDestination()))) {
                throw CourseFailure.invalidInput("INVALID_MARKDOWN", "Unsupported link or image target.");
            }
            validateNodes(child);
        }
    }

    private static boolean isUnsafeTarget(String destination) {
        if (destination == null) {
            return false;
        }
        StringBuilder normalized = new StringBuilder(destination.length());
        for (int index = 0; index < destination.length(); index++) {
            char character = destination.charAt(index);
            if (character <= 0x20 || character == 0x7F) {
                continue;
            }
            normalized.append(Character.toLowerCase(character));
        }
        String target = normalized.toString();
        return target.startsWith("javascript:") || target.startsWith("vbscript:")
                || target.startsWith("data:");
    }

    static void validateReferenceMarkers(String body, Set<UUID> referenceIds) {
        String withoutFences = body.replaceAll("(?s)```.*?```", "");
        Matcher matcher = REFERENCE_MARKER.matcher(withoutFences);
        Set<UUID> markerIds = new HashSet<>();
        while (matcher.find()) {
            UUID id;
            try {
                id = UUID.fromString(matcher.group(1));
            } catch (IllegalArgumentException failure) {
                throw CourseFailure.invalidInput("INVALID_REFERENCE", "Invalid reference marker.");
            }
            if (!markerIds.add(id)) {
                throw CourseFailure.invalidInput("INVALID_REFERENCE", "A reference marker is duplicated.");
            }
        }
        if (!markerIds.equals(referenceIds)) {
            throw CourseFailure.invalidInput("INVALID_REFERENCE",
                    "Section references and material markers must match.");
        }
    }
}
