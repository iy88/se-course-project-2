package io.github.iy88.project2.material.extraction;

public interface MaterialTextExtractor {
    record Unit(String unitType, String unitRef, String text) { }
    record Result(String extractorName, String extractorVersion, java.util.List<Unit> units) { }
    /** @throws PermanentExtractionException when the format is unsupported, encrypted or corrupt. */
    Result extract(String fileName, String mediaType, byte[] content);
}
