package io.github.iy88.project2.maintenance.database;

import io.github.iy88.project2.material.extraction.DefaultMaterialTextExtractor;
import io.github.iy88.project2.material.extraction.MaterialExtractionLimits;
import io.github.iy88.project2.material.extraction.MaterialTextExtractor;
import java.io.ByteArrayInputStream;
import java.io.IOException;
import java.io.InputStream;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.List;
import java.util.UUID;
import javax.imageio.ImageIO;
import javax.imageio.stream.MemoryCacheImageInputStream;
import io.github.iy88.project2.maintenance.database.DemoQaSeed.ExtractedUnit;

final class DemoQaAssets {

    private DemoQaAssets() { }

    static final MaterialExtractionLimits EXTRACTION_LIMITS =
            new MaterialExtractionLimits(104_857_600L, 268_435_456L, List.of());
    static final MaterialTextExtractor PDF_EXTRACTOR = new DefaultMaterialTextExtractor(EXTRACTION_LIMITS);
    static final byte[] PNG_SIGNATURE = {
            (byte) 0x89, (byte) 0x50, (byte) 0x4E, (byte) 0x47,
            (byte) 0x0D, (byte) 0x0A, (byte) 0x1A, (byte) 0x0A
    };

    static List<ExtractedUnit> extractPdfUnits(String filename, byte[] bytes) throws IOException {
        if (bytes.length < 8 || bytes[0] != '%' || bytes[1] != 'P' || bytes[2] != 'D' || bytes[3] != 'F') {
            throw new IOException("Demo QA attachment is not a PDF: " + filename);
        }
        try {
            MaterialTextExtractor.Result result = PDF_EXTRACTOR.extract(filename, DemoQaSeed.PDF_MEDIA_TYPE, bytes);
            List<ExtractedUnit> units = new ArrayList<>();
            for (MaterialTextExtractor.Unit unit : result.units()) {
                if (unit != null && unit.text() != null && !unit.text().isBlank()) {
                    units.add(new ExtractedUnit(unit.unitType(), unit.unitRef(), unit.text()));
                }
            }
            if (units.isEmpty()) {
                throw new IOException("Demo QA PDF has no readable text: " + filename);
            }
            return List.copyOf(units);
        } catch (IOException failure) {
            throw failure;
        } catch (RuntimeException failure) {
            throw new IOException("Demo QA PDF cannot be parsed: " + filename, failure);
        }
    }

    static void validatePng(byte[] bytes, String filename) throws IOException {
        if (bytes.length < PNG_SIGNATURE.length) {
            throw new IOException("Demo QA image is empty: " + filename);
        }
        for (int index = 0; index < PNG_SIGNATURE.length; index++) {
            if (bytes[index] != PNG_SIGNATURE[index]) {
                throw new IOException("Demo QA image is not a PNG: " + filename);
            }
        }
        try (var input = new MemoryCacheImageInputStream(new ByteArrayInputStream(bytes))) {
            var readers = ImageIO.getImageReaders(input);
            if (!readers.hasNext()) {
                throw new IOException("Demo QA image cannot be decoded: " + filename);
            }
            var reader = readers.next();
            try {
                reader.setInput(input, true, true);
                if (!"png".equalsIgnoreCase(reader.getFormatName())
                        || reader.getWidth(0) < 1 || reader.getHeight(0) < 1) {
                    throw new IOException("Demo QA image has an invalid header: " + filename);
                }
            } finally {
                reader.dispose();
            }
        }
    }

    static byte[] readAsset(String fileName) throws IOException {
        try (InputStream stream = DemoQaSeed.class.getResourceAsStream("/demo/qa/" + fileName)) {
            if (stream == null) {
                throw new IOException("Missing packaged demo QA asset: " + fileName);
            }
            return stream.readAllBytes();
        }
    }

    static String jsonUuidArray(List<UUID> ids) {
        List<String> values = sortedIds(ids).stream().map(UUID::toString).toList();
        StringBuilder json = new StringBuilder("[");
        for (int index = 0; index < values.size(); index++) {
            if (index > 0) {
                json.append(',');
            }
            json.append('"').append(values.get(index)).append('"');
        }
        return json.append(']').toString();
    }

    static String uuidArray(List<UUID> ids) {
        StringBuilder array = new StringBuilder("{");
        List<UUID> sorted = sortedIds(ids);
        for (int index = 0; index < sorted.size(); index++) {
            if (index > 0) {
                array.append(',');
            }
            array.append(sorted.get(index));
        }
        return array.append('}').toString();
    }

    static List<UUID> sortedIds(List<UUID> ids) {
        if (ids == null) {
            return List.of();
        }
        return ids.stream().filter(java.util.Objects::nonNull).distinct()
                .sorted(Comparator.naturalOrder()).toList();
    }

    static String clip(String value, int max) {
        String safe = value == null || value.isBlank() ? "TEXT" : value;
        return safe.length() <= max ? safe : safe.substring(0, max);
    }

    static String normalizeMediaType(String mediaType) {
        return mediaType == null ? "" : mediaType.split(";", 2)[0].trim().toLowerCase(java.util.Locale.ROOT);
    }
}
