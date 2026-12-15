package io.github.iy88.project2.material.extraction;

import java.io.ByteArrayInputStream;
import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
import java.util.zip.ZipEntry;
import java.util.zip.ZipInputStream;

import org.apache.pdfbox.Loader;
import org.apache.pdfbox.pdmodel.PDDocument;
import org.apache.pdfbox.pdmodel.encryption.InvalidPasswordException;
import org.apache.pdfbox.text.PDFTextStripper;

/**
 * Sniffs the content of one confirmed material file and emits the ordered text units that the
 * material slice freezes for search indexing.
 *
 * <p>The container structure decides the format. The file name and the declared media type are only
 * hints: when they contradict the sniffs, extraction fails permanently instead of guessing. Units
 * keep the source order, and their text is never {@code null}; empty source units are skipped where
 * the format allows it.
 */
public class DefaultMaterialTextExtractor implements MaterialTextExtractor {
    private static final String EXTRACTOR_NAME = "project2-material-text";
    private static final String EXTRACTOR_VERSION = "1";

    /** One ZIP entry may inflate to at most 32 MiB; a tiny bomb must not exhaust the worker heap. */
    private static final long MAX_ENTRY_BYTES = 32L * 1024L * 1024L;
    /** All ZIP entries together may inflate to at most 64 MiB per file. */
    private static final long MAX_TOTAL_BYTES = 64L * 1024L * 1024L;

    private static final int BUFFER_BYTES = 8192;
    /** A PDF header may follow leading junk; the specification allows it within the first 1024 bytes. */
    private static final int PDF_HEADER_WINDOW = 1024;

    private static final String UNSUPPORTED = "Unsupported material format.";
    private static final String ENCRYPTED = "Encrypted material is not supported.";
    private static final String CORRUPT = "Material content is corrupt.";
    /** The declared type and the sniffed container disagree; no retry can reconcile them. */
    private static final String MISMATCH = "Material content type does not match the declared file type.";

    private static final Pattern DOCX_PARAGRAPH = Pattern.compile("<w:p(?:\\s[^>]*)?>(.*?)</w:p>",
            Pattern.DOTALL);
    private static final Pattern DOCX_INLINE = Pattern.compile(
            "<w:t(?:\\s[^>]*)?>(.*?)</w:t>|<w:(tab|br|cr)\\b[^>]*/>", Pattern.DOTALL);

    private static final Pattern PPT_SLIDE = Pattern.compile("^ppt/slides/slide(\\d+)\\.xml$");
    private static final Pattern PPT_TEXT = Pattern.compile("<a:t(?:\\s[^>]*)?>(.*?)</a:t>", Pattern.DOTALL);

    private static final Pattern XLSX_SHEET = Pattern.compile("<sheet\\b([^>]*)/?>", Pattern.DOTALL);
    private static final Pattern XLSX_RELATIONSHIP = Pattern.compile("<Relationship\\b([^>]*)/?>",
            Pattern.DOTALL);
    private static final Pattern XLSX_ROW = Pattern.compile("<row\\b([^>]*)>(.*?)</row>", Pattern.DOTALL);
    /** Self-closing cells carry no value, so the negative lookbehind keeps them out of this match. */
    private static final Pattern XLSX_CELL = Pattern.compile("<c\\b([^>]*?)(?<!/)>(.*?)</c>",
            Pattern.DOTALL);
    private static final Pattern XLSX_VALUE = Pattern.compile("<v(?:\\s[^>]*)?>(.*?)</v>", Pattern.DOTALL);
    private static final Pattern XLSX_INLINE = Pattern.compile("<is>(.*?)</is>", Pattern.DOTALL);
    private static final Pattern XLSX_TEXT = Pattern.compile("<t(?:\\s[^>]*)?>(.*?)</t>", Pattern.DOTALL);
    private static final Pattern XLSX_SHARED = Pattern.compile("<si\\b[^>]*>(.*?)</si>", Pattern.DOTALL);
    /** Phonetic runs repeat the visible text and must not be joined into a cell value. */
    private static final Pattern XLSX_PHONETIC = Pattern.compile("<rPh\\b.*?</rPh>", Pattern.DOTALL);

    private static final Pattern ATTRIBUTE_NAME = Pattern.compile("\\bname\\s*=\\s*\"([^\"]*)\"");
    private static final Pattern ATTRIBUTE_ID = Pattern.compile("\\bId\\s*=\\s*\"([^\"]*)\"");
    private static final Pattern ATTRIBUTE_TARGET = Pattern.compile("\\bTarget\\s*=\\s*\"([^\"]*)\"");
    private static final Pattern ATTRIBUTE_RELATIONSHIP_ID = Pattern.compile(
            "(?:\\br:id|\\bid)\\s*=\\s*\"([^\"]*)\"");
    /** {@code r} is the row number on {@code <row>} and the A1 reference on {@code <c>}. */
    private static final Pattern ATTRIBUTE_REFERENCE = Pattern.compile("\\br\\s*=\\s*\"([^\"]*)\"");
    private static final Pattern ATTRIBUTE_TYPE = Pattern.compile("\\bt\\s*=\\s*\"([^\"]*)\"");
    private static final Pattern XML_ENTITY = Pattern.compile(
            "&(#x[0-9a-fA-F]+|#[0-9]+|lt|gt|amp|quot|apos);");

    private static final byte[] PNG_SIGNATURE = {
        (byte) 0x89, (byte) 0x50, (byte) 0x4E, (byte) 0x47, (byte) 0x0D, (byte) 0x0A, (byte) 0x1A, (byte) 0x0A
    };

    @Override
    public Result extract(String fileName, String mediaType, byte[] content) {
        if (content == null || content.length == 0) {
            throw new PermanentExtractionException(CORRUPT);
        }
        DeclaredFormat declared = declaredFormat(fileName, mediaType);
        List<Unit> units;
        if (hasPdfPrefix(content)) {
            requireCompatible(DeclaredFormat.PDF, declared);
            units = extractPdf(content);
        } else if (hasPngHeader(content)) {
            requireCompatible(DeclaredFormat.IMAGE, declared);
            units = extractImage(fileName);
        } else if (hasJpegHeader(content)) {
            requireCompatible(DeclaredFormat.IMAGE, declared);
            units = extractImage(fileName);
        } else if (hasZipHeader(content)) {
            units = extractContainer(readEntries(content), declared);
        } else if (hasPdfHeader(content)) {
            requireCompatible(DeclaredFormat.PDF, declared);
            units = extractPdf(content);
        } else {
            units = extractOpaque(declared);
        }
        return new Result(EXTRACTOR_NAME, EXTRACTOR_VERSION, List.copyOf(units));
    }

    private static List<Unit> extractOpaque(DeclaredFormat declared) {
        if (declared != null && declared.supported()) {
            throw new PermanentExtractionException(CORRUPT);
        }
        throw new PermanentExtractionException(UNSUPPORTED);
    }

    private static List<Unit> extractImage(String fileName) {
        String name = fileName == null ? "" : fileName;
        return List.of(new Unit("FILE_NAME", "file=" + name, name));
    }

    private static List<Unit> extractContainer(Map<String, byte[]> entries, DeclaredFormat declared) {
        if (entries.containsKey("word/document.xml")) {
            requireCompatible(DeclaredFormat.DOCX, declared);
            return extractDocx(entries);
        }
        if (entries.containsKey("ppt/presentation.xml") || hasSlideEntry(entries)) {
            requireCompatible(DeclaredFormat.PPTX, declared);
            return extractPptx(entries);
        }
        if (entries.containsKey("xl/workbook.xml")) {
            requireCompatible(DeclaredFormat.XLSX, declared);
            return extractXlsx(entries);
        }
        if (declared != null && declared.officeContainer()) {
            throw new PermanentExtractionException(CORRUPT);
        }
        if (declared == DeclaredFormat.PDF || declared == DeclaredFormat.IMAGE) {
            throw new PermanentExtractionException(MISMATCH);
        }
        throw new PermanentExtractionException(UNSUPPORTED);
    }

    private static List<Unit> extractPdf(byte[] content) {
        List<Unit> units = new ArrayList<>();
        try (PDDocument document = Loader.loadPDF(content)) {
            if (document.isEncrypted()) {
                throw new PermanentExtractionException(ENCRYPTED);
            }
            PDFTextStripper stripper = new PDFTextStripper();
            int pageCount = document.getNumberOfPages();
            for (int page = 1; page <= pageCount; page++) {
                stripper.setStartPage(page);
                stripper.setEndPage(page);
                String extracted = stripper.getText(document);
                String pageText = extracted == null ? "" : extracted.trim();
                if (!pageText.isEmpty()) {
                    units.add(new Unit("PAGE", "p=" + page, pageText));
                }
            }
        } catch (PermanentExtractionException permanent) {
            throw permanent;
        } catch (InvalidPasswordException encrypted) {
            throw new PermanentExtractionException(ENCRYPTED);
        } catch (IOException | RuntimeException failure) {
            throw new PermanentExtractionException(CORRUPT);
        }
        return units;
    }

    private static List<Unit> extractDocx(Map<String, byte[]> entries) {
        List<Unit> units = new ArrayList<>();
        Matcher paragraphs = DOCX_PARAGRAPH.matcher(text(entries.get("word/document.xml")));
        int ordinal = 0;
        while (paragraphs.find()) {
            String paragraph = paragraphText(paragraphs.group(1)).trim();
            if (paragraph.isEmpty()) {
                continue;
            }
            // Empty paragraphs do not consume a paragraph reference number.
            ordinal++;
            units.add(new Unit("PARAGRAPH", "paragraph=" + ordinal, paragraph));
        }
        return units;
    }

    private static String paragraphText(String xml) {
        StringBuilder text = new StringBuilder();
        Matcher matcher = DOCX_INLINE.matcher(xml);
        while (matcher.find()) {
            if (matcher.group(1) != null) {
                text.append(unescapeXml(matcher.group(1)));
            } else if ("tab".equals(matcher.group(2))) {
                text.append('\t');
            } else {
                text.append('\n');
            }
        }
        return text.toString();
    }

    private static List<Unit> extractPptx(Map<String, byte[]> entries) {
        List<SlideSpec> slides = new ArrayList<>();
        for (Map.Entry<String, byte[]> entry : entries.entrySet()) {
            Matcher matcher = PPT_SLIDE.matcher(entry.getKey());
            if (matcher.matches()) {
                int number = integerOrZero(matcher.group(1));
                if (number <= 0) {
                    throw new PermanentExtractionException(CORRUPT);
                }
                slides.add(new SlideSpec(number, text(entry.getValue())));
            }
        }
        slides.sort(Comparator.comparingInt(SlideSpec::number));
        List<Unit> units = new ArrayList<>();
        for (SlideSpec slide : slides) {
            units.add(new Unit("SLIDE", "slide=" + slide.number(), slideText(slide.xml())));
        }
        return units;
    }

    private static String slideText(String xml) {
        StringBuilder text = new StringBuilder();
        Matcher matcher = PPT_TEXT.matcher(xml);
        while (matcher.find()) {
            text.append(unescapeXml(matcher.group(1)));
        }
        return text.toString().trim();
    }

    private static List<Unit> extractXlsx(Map<String, byte[]> entries) {
        List<Unit> sheetUnits = new ArrayList<>();
        List<Unit> cellUnits = new ArrayList<>();
        List<String> shared = sharedStrings(entries);
        Map<String, String> targets = relationships(entries);
        for (SheetSpec sheet : sheets(entries)) {
            sheetUnits.add(new Unit("SHEET", "sheet=" + sheet.index(), sheet.name()));
            byte[] worksheet = entries.get(worksheetPath(targets, sheet));
            if (worksheet == null) {
                worksheet = entries.get("xl/worksheets/sheet" + sheet.index() + ".xml");
            }
            if (worksheet != null) {
                appendCells(sheet.index(), text(worksheet), shared, cellUnits);
            }
        }
        // Sheet names precede every cell so the block order stays readable per file.
        List<Unit> units = new ArrayList<>(sheetUnits);
        units.addAll(cellUnits);
        return units;
    }

    private static List<SheetSpec> sheets(Map<String, byte[]> entries) {
        List<SheetSpec> sheets = new ArrayList<>();
        Matcher matcher = XLSX_SHEET.matcher(text(entries.get("xl/workbook.xml")));
        int index = 0;
        while (matcher.find()) {
            String attributes = matcher.group(1);
            index++;
            sheets.add(new SheetSpec(index, unescapeXml(attribute(attributes, ATTRIBUTE_NAME)),
                    attribute(attributes, ATTRIBUTE_RELATIONSHIP_ID)));
        }
        return sheets;
    }

    private static Map<String, String> relationships(Map<String, byte[]> entries) {
        Map<String, String> targets = new LinkedHashMap<>();
        Matcher matcher = XLSX_RELATIONSHIP.matcher(text(entries.get("xl/_rels/workbook.xml.rels")));
        while (matcher.find()) {
            String attributes = matcher.group(1);
            String id = attribute(attributes, ATTRIBUTE_ID);
            String target = attribute(attributes, ATTRIBUTE_TARGET);
            if (!id.isEmpty() && !target.isEmpty()) {
                targets.put(id, target);
            }
        }
        return targets;
    }

    private static String worksheetPath(Map<String, String> targets, SheetSpec sheet) {
        String target = targets.get(sheet.relationshipId());
        if (target == null || target.isBlank()) {
            return "xl/worksheets/sheet" + sheet.index() + ".xml";
        }
        String normalized = target.replace('\\', '/');
        while (normalized.startsWith("/")) {
            normalized = normalized.substring(1);
        }
        return normalized.startsWith("xl/") ? normalized : "xl/" + normalized;
    }

    private static void appendCells(int sheetIndex, String xml, List<String> shared, List<Unit> cells) {
        int rowNumber = 0;
        Matcher rows = XLSX_ROW.matcher(xml);
        while (rows.find()) {
            int declaredRow = integerAttribute(rows.group(1), ATTRIBUTE_REFERENCE);
            rowNumber = declaredRow > 0 ? declaredRow : rowNumber + 1;
            int columnNumber = 0;
            Matcher cellMatcher = XLSX_CELL.matcher(rows.group(2));
            while (cellMatcher.find()) {
                columnNumber++;
                String attributes = cellMatcher.group(1);
                String reference = attribute(attributes, ATTRIBUTE_REFERENCE);
                if (reference.isEmpty()) {
                    reference = columnName(columnNumber) + rowNumber;
                }
                String value = cellText(cellMatcher.group(2), attribute(attributes, ATTRIBUTE_TYPE), shared)
                        .trim();
                if (!value.isEmpty()) {
                    cells.add(new Unit("CELL", "sheet=" + sheetIndex + "&cell=" + reference, value));
                }
            }
        }
    }

    private static String cellText(String content, String type, List<String> shared) {
        String inline = inlineText(content);
        if (inline != null) {
            return inline;
        }
        Matcher value = XLSX_VALUE.matcher(content);
        if (!value.find()) {
            return "";
        }
        String raw = unescapeXml(value.group(1));
        return switch (type) {
            case "s" -> sharedValue(raw, shared);
            case "b" -> "1".equals(raw.trim()) ? "TRUE" : "FALSE";
            default -> raw;
        };
    }

    private static String sharedValue(String raw, List<String> shared) {
        int index = integerOrZero(raw.trim());
        return index >= 0 && index < shared.size() ? shared.get(index) : "";
    }

    private static String inlineText(String content) {
        Matcher inline = XLSX_INLINE.matcher(content);
        if (!inline.find()) {
            return null;
        }
        StringBuilder text = new StringBuilder();
        Matcher runs = XLSX_TEXT.matcher(inline.group(1));
        while (runs.find()) {
            text.append(unescapeXml(runs.group(1)));
        }
        return text.toString();
    }

    private static List<String> sharedStrings(Map<String, byte[]> entries) {
        List<String> values = new ArrayList<>();
        Matcher matcher = XLSX_SHARED.matcher(text(entries.get("xl/sharedStrings.xml")));
        while (matcher.find()) {
            String content = XLSX_PHONETIC.matcher(matcher.group(1)).replaceAll("");
            StringBuilder text = new StringBuilder();
            Matcher runs = XLSX_TEXT.matcher(content);
            while (runs.find()) {
                text.append(unescapeXml(runs.group(1)));
            }
            values.add(text.toString());
        }
        return values;
    }

    private static Map<String, byte[]> readEntries(byte[] content) {
        Map<String, byte[]> entries = new LinkedHashMap<>();
        long total = 0;
        try (ZipInputStream zip = new ZipInputStream(new ByteArrayInputStream(content),
                StandardCharsets.UTF_8)) {
            ZipEntry entry = zip.getNextEntry();
            while (entry != null) {
                byte[] data = readEntry(zip);
                total += data.length;
                if (total > MAX_TOTAL_BYTES) {
                    throw new PermanentExtractionException(CORRUPT);
                }
                if (!entry.isDirectory()) {
                    entries.put(entry.getName(), data);
                }
                entry = zip.getNextEntry();
            }
        } catch (IOException malformed) {
            throw new PermanentExtractionException(CORRUPT);
        }
        return entries;
    }

    private static byte[] readEntry(ZipInputStream zip) throws IOException {
        ByteArrayOutputStream data = new ByteArrayOutputStream();
        byte[] buffer = new byte[BUFFER_BYTES];
        long size = 0;
        int read = zip.read(buffer);
        while (read != -1) {
            size += read;
            if (size > MAX_ENTRY_BYTES) {
                throw new PermanentExtractionException(CORRUPT);
            }
            data.write(buffer, 0, read);
            read = zip.read(buffer);
        }
        return data.toByteArray();
    }

    private static DeclaredFormat declaredFormat(String fileName, String mediaType) {
        DeclaredFormat byName = fromFileName(fileName);
        DeclaredFormat byMediaType = fromMediaType(mediaType);
        if (byName != null && byMediaType != null && byName != byMediaType) {
            throw new PermanentExtractionException(MISMATCH);
        }
        return byName == null ? byMediaType : byName;
    }

    private static DeclaredFormat fromFileName(String fileName) {
        if (fileName == null) {
            return null;
        }
        String name = fileName.replace('\\', '/');
        int separator = name.lastIndexOf('/');
        int dot = name.lastIndexOf('.');
        if (dot < 0 || dot < separator) {
            return null;
        }
        return switch (name.substring(dot + 1).toLowerCase(Locale.ROOT)) {
            case "pdf" -> DeclaredFormat.PDF;
            case "docx" -> DeclaredFormat.DOCX;
            case "pptx" -> DeclaredFormat.PPTX;
            case "xlsx" -> DeclaredFormat.XLSX;
            case "png", "jpg", "jpeg" -> DeclaredFormat.IMAGE;
            case "zip" -> DeclaredFormat.ZIP;
            case "doc" -> DeclaredFormat.LEGACY_DOCUMENT;
            case "xls" -> DeclaredFormat.LEGACY_SPREADSHEET;
            case "ppt" -> DeclaredFormat.LEGACY_PRESENTATION;
            case "tif", "tiff" -> DeclaredFormat.TIFF;
            case "svg" -> DeclaredFormat.SVG;
            default -> null;
        };
    }

    private static DeclaredFormat fromMediaType(String mediaType) {
        if (mediaType == null) {
            return null;
        }
        int separator = mediaType.indexOf(';');
        String type = (separator < 0 ? mediaType : mediaType.substring(0, separator))
                .trim().toLowerCase(Locale.ROOT);
        // Generic container types stay hints only; the ZIP structure decides which Office format it is.
        return switch (type) {
            case "application/pdf" -> DeclaredFormat.PDF;
            case "application/vnd.openxmlformats-officedocument.wordprocessingml.document" ->
                DeclaredFormat.DOCX;
            case "application/vnd.openxmlformats-officedocument.presentationml.presentation" ->
                DeclaredFormat.PPTX;
            case "application/vnd.openxmlformats-officedocument.spreadsheetml.sheet" ->
                DeclaredFormat.XLSX;
            case "image/png", "image/jpeg", "image/jpg" -> DeclaredFormat.IMAGE;
            case "application/msword" -> DeclaredFormat.LEGACY_DOCUMENT;
            case "application/vnd.ms-excel" -> DeclaredFormat.LEGACY_SPREADSHEET;
            case "application/vnd.ms-powerpoint" -> DeclaredFormat.LEGACY_PRESENTATION;
            case "image/tiff" -> DeclaredFormat.TIFF;
            case "image/svg+xml" -> DeclaredFormat.SVG;
            default -> null;
        };
    }

    private static void requireCompatible(DeclaredFormat detected, DeclaredFormat declared) {
        if (declared != null && declared != detected) {
            throw new PermanentExtractionException(MISMATCH);
        }
    }

    private static boolean hasSlideEntry(Map<String, byte[]> entries) {
        for (String name : entries.keySet()) {
            if (PPT_SLIDE.matcher(name).matches()) {
                return true;
            }
        }
        return false;
    }

    private static boolean hasPdfPrefix(byte[] content) {
        return content.length >= 5
                && content[0] == '%' && content[1] == 'P' && content[2] == 'D' && content[3] == 'F'
                && content[4] == '-';
    }

    private static boolean hasPdfHeader(byte[] content) {
        int last = Math.min(content.length - 5, PDF_HEADER_WINDOW);
        for (int offset = 0; offset <= last; offset++) {
            if (content[offset] == '%' && content[offset + 1] == 'P' && content[offset + 2] == 'D'
                    && content[offset + 3] == 'F' && content[offset + 4] == '-') {
                return true;
            }
        }
        return false;
    }

    private static boolean hasPngHeader(byte[] content) {
        if (content.length < PNG_SIGNATURE.length) {
            return false;
        }
        for (int index = 0; index < PNG_SIGNATURE.length; index++) {
            if (content[index] != PNG_SIGNATURE[index]) {
                return false;
            }
        }
        return true;
    }

    private static boolean hasJpegHeader(byte[] content) {
        return content.length >= 3 && (content[0] & 0xFF) == 0xFF && (content[1] & 0xFF) == 0xD8
                && (content[2] & 0xFF) == 0xFF;
    }

    private static boolean hasZipHeader(byte[] content) {
        if (content.length < 4 || content[0] != 'P' || content[1] != 'K') {
            return false;
        }
        boolean localFile = content[2] == 0x03 && content[3] == 0x04;
        boolean emptyArchive = content[2] == 0x05 && content[3] == 0x06;
        boolean spannedArchive = content[2] == 0x07 && content[3] == 0x08;
        return localFile || emptyArchive || spannedArchive;
    }

    private static String attribute(String attributes, Pattern pattern) {
        Matcher matcher = pattern.matcher(attributes);
        return matcher.find() ? matcher.group(1) : "";
    }

    private static int integerAttribute(String attributes, Pattern pattern) {
        String value = attribute(attributes, pattern).trim();
        return value.isEmpty() ? 0 : integerOrZero(value);
    }

    private static int integerOrZero(String value) {
        try {
            return Integer.parseInt(value);
        } catch (NumberFormatException malformed) {
            return 0;
        }
    }

    private static String columnName(int column) {
        int value = column;
        StringBuilder name = new StringBuilder();
        while (value > 0) {
            int remainder = (value - 1) % 26;
            name.insert(0, (char) ('A' + remainder));
            value = (value - 1) / 26;
        }
        return name.toString();
    }

    private static String text(byte[] content) {
        // Office Open XML parts in a material file are UTF-8 encoded.
        return content == null ? "" : new String(content, StandardCharsets.UTF_8);
    }

    private static String unescapeXml(String value) {
        if (value.indexOf('&') < 0) {
            return value;
        }
        Matcher matcher = XML_ENTITY.matcher(value);
        StringBuilder result = new StringBuilder();
        while (matcher.find()) {
            String entity = matcher.group(1);
            String replacement = switch (entity) {
                case "lt" -> "<";
                case "gt" -> ">";
                case "amp" -> "&";
                case "quot" -> "\"";
                case "apos" -> "'";
                default -> codePoint(entity);
            };
            matcher.appendReplacement(result, Matcher.quoteReplacement(replacement));
        }
        matcher.appendTail(result);
        return result.toString();
    }

    private static String codePoint(String entity) {
        try {
            if (entity.startsWith("#x")) {
                return new String(Character.toChars(Integer.parseInt(entity.substring(2), 16)));
            }
            return new String(Character.toChars(Integer.parseInt(entity.substring(1))));
        } catch (IllegalArgumentException invalid) {
            return "&" + entity + ";";
        }
    }

    /** Declared formats used only to validate content sniffing; never to select the parser. */
    private enum DeclaredFormat {
        PDF, DOCX, PPTX, XLSX, IMAGE, ZIP, LEGACY_DOCUMENT, LEGACY_SPREADSHEET, LEGACY_PRESENTATION, TIFF, SVG;

        boolean officeContainer() {
            return this == DOCX || this == PPTX || this == XLSX;
        }

        boolean supported() {
            return this == PDF || this == IMAGE || officeContainer();
        }
    }

    private record SheetSpec(int index, String name, String relationshipId) { }

    private record SlideSpec(int number, String xml) { }
}
