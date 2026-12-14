package io.github.iy88.project2.course;

import java.util.HashSet;
import java.util.Locale;
import java.util.Set;
import java.util.UUID;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/** Markdown safety and material reference marker validation for course section bodies. */
final class CourseBodyRules {
    private static final Pattern BASE64 = Pattern.compile("[A-Za-z0-9+/]{200,}={0,2}");
    private static final Pattern SIGNED_URL = Pattern.compile("(?i)X-Amz-Signature|(?i)signature=.{20,}");
    private static final Pattern HTML_TAG = Pattern.compile("<[A-Za-z!/]");
    private static final Pattern REFERENCE_MARKER = Pattern.compile("::material\\{ref=\"([^\"]*)\"\\}");

    private CourseBodyRules() {
    }

    static void validateMarkdown(String body) {
        String lower = body.toLowerCase(Locale.ROOT);
        if (lower.contains("<iframe") || lower.contains("<script") || lower.contains("javascript:")
                || lower.contains("vbscript:") || lower.contains("data:")) {
            throw CourseFailure.invalidInput("INVALID_MARKDOWN", "Unsupported markup in section body.");
        }
        if (BASE64.matcher(body).find()) {
            throw CourseFailure.invalidInput("INVALID_MARKDOWN", "Inline binary data is not allowed.");
        }
        if (SIGNED_URL.matcher(body).find()) {
            throw CourseFailure.invalidInput("INVALID_MARKDOWN", "Signed URLs are not allowed.");
        }
        if (HTML_TAG.matcher(body).find()) {
            throw CourseFailure.invalidInput("INVALID_MARKDOWN", "Raw HTML is not allowed.");
        }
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
