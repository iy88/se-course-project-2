package io.github.iy88.project2.maintenance.database;

import io.github.iy88.project2.material.extraction.DefaultMaterialTextExtractor;
import io.github.iy88.project2.material.extraction.MaterialExtractionLimits;
import io.github.iy88.project2.material.extraction.MaterialTextExtractor;
import io.github.iy88.project2.qa.QaSessionTitles;
import io.github.iy88.project2.qa.stream.QaCitationMarkdownParser;
import java.io.ByteArrayInputStream;
import java.io.IOException;
import java.io.InputStream;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.HashSet;
import java.util.List;
import java.util.UUID;
import java.util.stream.IntStream;
import javax.imageio.ImageIO;
import javax.imageio.stream.MemoryCacheImageInputStream;
import io.github.iy88.project2.maintenance.database.DemoQaSeed.ExtractedUnit;
import tools.jackson.databind.json.JsonMapper;

final class DemoQaAssets {
    private static final JsonMapper JSON = JsonMapper.builder().build();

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

    static Responses readResponses() throws IOException {
        byte[] bytes = readAsset("responses.json");
        try {
            Responses responses = JSON.readValue(bytes, Responses.class);
            for (Response response : List.of(responses.section(), responses.guide(), responses.regen(),
                    responses.edit(), responses.field5(), responses.field0(), responses.archived())) {
                validateResponse(response);
            }
            validateTitles(responses);
            List<String> sectionFiles = responses.section().sources().stream().map(Source::file).toList();
            if (sectionFiles.size() < 2 || !sectionFiles.subList(0, 2).equals(List.of("guide.pdf", "curve.png"))
                    || responses.field5().sources().stream().noneMatch(source -> "guide.pdf".equals(source.file()))) {
                throw new IllegalArgumentException("Missing sources for seeded QA feedback");
            }
            if (!responses.guide().question().equals(responses.regen().question())) {
                throw new IllegalArgumentException("The regenerated answer must share its original question");
            }
            return responses;
        } catch (RuntimeException failure) {
            throw new IOException("Invalid packaged demo QA responses", failure);
        }
    }

    private static void validateTitles(Responses samples) {
        for (var first : List.of(samples.section(), samples.guide(), samples.archived(),
                samples.field5(), samples.field0())) {
            String title = first.generatedTitle();
            if (title == null || title.isBlank() || !title.equals(QaSessionTitles.clean(title))) {
                throw new IllegalArgumentException("Missing or invalid first-turn demo QA title");
            }
        }
        if (samples.regen().generatedTitle() != null || samples.edit().generatedTitle() != null) {
            throw new IllegalArgumentException("A demo QA branch cannot replace the first-turn title");
        }
    }

    private static void validateResponse(Response response) {
        if (response.question() == null || response.question().isBlank() || response.answer() == null
                || response.answer().isBlank() || response.sources() == null) {
            throw new IllegalArgumentException("Missing question, answer, or sources in a demo QA response");
        }
        var markers = new HashSet<String>();
        var parser = new QaCitationMarkdownParser((paragraph, tokens) -> markers.addAll(tokens));
        parser.accept(response.answer());
        parser.flush();
        if (markers.size() != response.sources().size()
                || !IntStream.rangeClosed(1, response.sources().size()).mapToObj(Integer::toString)
                        .allMatch(markers::contains)) {
            throw new IllegalArgumentException("Demo QA response citation markers do not match the sources array");
        }
    }

    record Responses(Response section, Response guide, Response regen, Response edit, Response field5,
            Response field0, Response archived) { }

    record Response(String generatedTitle, String question, String answer, List<Source> sources) { }

    record Source(String file, String unitRef, Integer start, Integer end) {
        Source {
            if (file == null || file.isBlank() || unitRef == null || unitRef.isBlank()
                    || (start == null) != (end == null) || start != null && (start < 0 || end <= start)) {
                throw new IllegalArgumentException("Invalid demo QA citation source");
            }
        }
    }

    static String originJson(String type, UUID courseId, UUID sectionId, UUID materialVersionId,
            String courseTitle, String sectionTitle, String materialTitle) {
        StringBuilder json = new StringBuilder("{\"type\":").append(jsonString(type));
        if (courseId != null) {
            json.append(",\"courseId\":").append(jsonString(courseId.toString()));
        }
        if (sectionId != null) {
            json.append(",\"sectionId\":").append(jsonString(sectionId.toString()));
        }
        if (materialVersionId != null) {
            json.append(",\"materialVersionId\":").append(jsonString(materialVersionId.toString()));
        }
        json.append(",\"titleSnapshots\":{");
        boolean first = true;
        if (courseTitle != null) {
            json.append("\"courseTitle\":").append(jsonString(courseTitle));
            first = false;
        }
        if (sectionTitle != null) {
            if (!first) {
                json.append(',');
            }
            json.append("\"sectionTitle\":").append(jsonString(sectionTitle));
            first = false;
        }
        if (materialTitle != null) {
            if (!first) {
                json.append(',');
            }
            json.append("\"materialTitle\":").append(jsonString(materialTitle));
        }
        return json.append("}}").toString();
    }

    static String locatorJson(String unitRef, Integer start, Integer end) {
        StringBuilder json = new StringBuilder("[{\"unitRef\":").append(jsonString(unitRef));
        if (start != null) {
            json.append(",\"start\":").append(start).append(",\"end\":").append(end);
        }
        return json.append("}]").toString();
    }

    static String jsonString(String value) {
        if (value == null) {
            return "null";
        }
        StringBuilder escaped = new StringBuilder(value.length() + 2).append('"');
        for (int index = 0; index < value.length(); index++) {
            char c = value.charAt(index);
            switch (c) {
                case '"' -> escaped.append("\\\"");
                case '\\' -> escaped.append("\\\\");
                case '\n' -> escaped.append("\\n");
                case '\r' -> escaped.append("\\r");
                case '\t' -> escaped.append("\\t");
                default -> {
                    if (c < 0x20) {
                        escaped.append(String.format("\\u%04x", (int) c));
                    } else {
                        escaped.append(c);
                    }
                }
            }
        }
        return escaped.append('"').toString();
    }

    static String jsonUuidArray(List<UUID> ids) {
        List<String> values = sortedIds(ids).stream().map(UUID::toString).toList();
        StringBuilder json = new StringBuilder("[");
        for (int index = 0; index < values.size(); index++) {
            if (index > 0) {
                json.append(',');
            }
            json.append(jsonString(values.get(index)));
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
