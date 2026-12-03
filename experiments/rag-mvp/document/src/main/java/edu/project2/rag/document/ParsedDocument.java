package edu.project2.rag.document;

import java.util.List;
import java.util.Map;

public record ParsedDocument(
        String fileName,
        String sourceSha256,
        String processingVersion,
        List<Chunk> chunks,
        List<Image> images,
        List<ChunkImage> links,
        List<String> warnings,
        Map<String, byte[]> assets) {

    public record Chunk(String id, int ordinal, String text, Locator locator, int fragment, boolean visualOnly) {}

    public record Image(String id, String assetSha256, String mediaType, int width, int height, Locator locator) {}

    public record ChunkImage(String chunkId, String imageId, int ordinal, Relationship relationship) {}

    public enum Relationship { EMBEDDED, CAPTION, NEARBY_TEXT, SAME_SLIDE, ANCHORED_CELL, VISUAL_ONLY }

    /** Page and slide numbers and worksheet rows are one-based. Regions use a top-left origin. */
    public record Locator(String path, Integer page, Integer slide, String sheet, Integer row, Region region) {
        static Locator structure(String path) {
            return new Locator(path, null, null, null, null, null);
        }

        static Locator page(int page, String path, Region region) {
            return new Locator(path, page, null, null, null, region);
        }

        static Locator slide(int number, String path, Region region) {
            return new Locator(path, null, number, null, null, region);
        }

        static Locator cell(String sheet, Integer row, String path) {
            return new Locator(path, null, null, sheet, row, null);
        }
    }

    /** Fraction of the visible page or slide. */
    public record Region(double x, double y, double width, double height) {}
}
