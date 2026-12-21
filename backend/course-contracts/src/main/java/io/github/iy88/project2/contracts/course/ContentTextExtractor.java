package io.github.iy88.project2.contracts.course;

import java.util.List;

/** Content text extraction contract shared by material extraction and QA attachments. */
public interface ContentTextExtractor {
    record Unit(String unitType, String unitRef, String text) { }

    record Result(String extractorName, String extractorVersion, List<Unit> units) {
        public Result {
            units = units == null ? List.of() : List.copyOf(units);
        }
    }

    /**
     * Extracts bounded text and locators from an already verified content payload.
     *
     * @throws ContentExtractionException when the format is unsupported, encrypted, corrupt or
     *         temporarily unavailable
     */
    Result extract(String fileName, String mediaType, byte[] content);
}
