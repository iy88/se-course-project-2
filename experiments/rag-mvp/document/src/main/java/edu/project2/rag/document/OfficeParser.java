package edu.project2.rag.document;

import edu.project2.rag.document.ParsedDocument.Chunk;
import edu.project2.rag.document.ParsedDocument.Image;
import edu.project2.rag.document.ParsedDocument.Locator;
import edu.project2.rag.document.ParsedDocument.Region;
import edu.project2.rag.document.ParsedDocument.Relationship;
import java.awt.Dimension;
import java.awt.geom.Rectangle2D;
import java.io.IOException;
import java.io.InputStream;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.StringJoiner;
import org.apache.poi.hwpf.HWPFDocument;
import org.apache.poi.sl.usermodel.GroupShape;
import org.apache.poi.sl.usermodel.PictureShape;
import org.apache.poi.sl.usermodel.SlideShowFactory;
import org.apache.poi.sl.usermodel.TableShape;
import org.apache.poi.sl.usermodel.TextShape;
import org.apache.poi.ss.usermodel.DataFormatter;
import org.apache.poi.ss.usermodel.Picture;
import org.apache.poi.ss.usermodel.WorkbookFactory;
import org.apache.poi.ss.util.CellReference;
import org.apache.poi.xwpf.usermodel.IBodyElement;
import org.apache.poi.xwpf.usermodel.XWPFDocument;
import org.apache.poi.xwpf.usermodel.XWPFParagraph;
import org.apache.poi.xwpf.usermodel.XWPFTable;

final class OfficeParser {
    private OfficeParser() {}

    static void docx(InputStream input, DocumentParts parts) throws IOException {
        try (var document = new XWPFDocument(input)) {
            List<WordBlock> blocks = new ArrayList<>();
            collectWord(document.getBodyElements(), "body", blocks);
            linkWord(parts, blocks);
        }
    }

    private static void collectWord(List<IBodyElement> body, String path, List<WordBlock> blocks) {
        for (int i = 0; i < body.size(); i++) {
            String prefix = path + "/" + (i + 1);
            switch (body.get(i)) {
                case XWPFParagraph paragraph -> {
                    List<byte[]> rasters = new ArrayList<>();
                    for (var run : paragraph.getRuns()) {
                        for (var picture : run.getEmbeddedPictures()) {
                            if (picture.getPictureData() != null) {
                                rasters.add(picture.getPictureData().getData());
                            }
                        }
                    }
                    blocks.add(new WordBlock(path, prefix + "/paragraph", paragraph.getText(), rasters));
                }
                case XWPFTable table -> {
                    for (int row = 0; row < table.getRows().size(); row++) {
                        var cells = table.getRow(row).getTableCells();
                        for (int column = 0; column < cells.size(); column++) {
                            collectWord(cells.get(column).getBodyElements(),
                                    prefix + "/table/" + (row + 1) + "/" + (column + 1), blocks);
                        }
                    }
                }
                default -> { }
            }
        }
    }

    static void doc(InputStream input, DocumentParts parts) throws IOException {
        try (var document = new HWPFDocument(input)) {
            var range = document.getRange();
            var pictures = document.getPicturesTable();
            List<WordBlock> blocks = new ArrayList<>();
            for (int i = 0; i < range.numParagraphs(); i++) {
                var paragraph = range.getParagraph(i);
                List<byte[]> rasters = new ArrayList<>();
                for (int run = 0; run < paragraph.numCharacterRuns(); run++) {
                    var chars = paragraph.getCharacterRun(run);
                    if (pictures.hasPicture(chars)) {
                        var image = pictures.extractPicture(chars, true);
                        if (image != null) {
                            rasters.add(image.getContent());
                        }
                    }
                }
                String text = paragraph.text().replace("\u0001", "").replace("\u0007", "").replace('\r', '\n');
                blocks.add(new WordBlock("body", "body/" + (i + 1) + "/paragraph", text, rasters));
            }
            linkWord(parts, blocks);
        }
    }

    private static void linkWord(DocumentParts parts, List<WordBlock> blocks) {
        List<List<Chunk>> chunks = blocks.stream()
                .map(block -> parts.text(block.text(), Locator.structure(block.path()))).toList();
        for (int i = 0; i < blocks.size(); i++) {
            WordBlock block = blocks.get(i);
            for (int position = 0; position < block.rasters().size(); position++) {
                var locator = Locator.structure(block.path() + "/image/" + (position + 1));
                var image = readRaster(parts, block.rasters().get(position), locator);
                if (image == null) {
                    continue;
                }
                if (!chunks.get(i).isEmpty()) {
                    for (var chunk : chunks.get(i)) {
                        parts.link(chunk, image, Relationship.EMBEDDED);
                    }
                }
                // Conventional caption paragraphs can appear after or before the illustration.
                boolean captionLinked = false;
                for (int neighbor : new int[]{i + 1, i - 1}) {
                    if (neighbor >= 0 && neighbor < blocks.size() && block.scope().equals(blocks.get(neighbor).scope())
                            && DocumentParts.isCaption(blocks.get(neighbor).text()) && !chunks.get(neighbor).isEmpty()) {
                        parts.link(chunks.get(neighbor).getFirst(), image, Relationship.CAPTION);
                        captionLinked = true;
                        break;
                    }
                }
                if (!captionLinked && chunks.get(i).isEmpty()) {
                    parts.imageOnly(image, parts.fileName + " " + block.path() + " 图片");
                }
            }
        }
    }

    static void slides(InputStream input, DocumentParts parts) throws IOException {
        try (var presentation = SlideShowFactory.create(input)) {
            var slides = presentation.getSlides();
            int limit = Math.min(slides.size(), DocumentParser.MAX_UNITS);
            if (limit < slides.size()) {
                parts.warn("演示文稿超过 200 页，仅解析前 200 张幻灯片。");
            }
            for (int i = 0; i < limit; i++) {
                int number = i + 1;
                String path = "slide/" + number;
                var content = new StringJoiner("\n");
                List<Image> images = new ArrayList<>();
                collectSlide(slides.get(i).getShapes(), presentation.getPageSize(), number, path, true,
                        parts, content, images);
                var chunks = parts.text(content.toString(), Locator.slide(number, path, null));
                for (Image image : images) {
                    if (chunks.isEmpty()) {
                        parts.imageOnly(image, parts.fileName + " 第 " + number + " 张幻灯片图片");
                    }
                    for (Chunk chunk : chunks) {
                        parts.link(chunk, image, Relationship.SAME_SLIDE);
                    }
                }
            }
        }
    }

    private static void collectSlide(Iterable<?> shapes, Dimension size, int number, String parent, boolean absolute,
            DocumentParts parts, StringJoiner text, List<Image> images) {
        int ordinal = 0;
        for (Object shape : shapes) {
            String path = parent + "/shape/" + ++ordinal;
            switch (shape) {
                case TableShape<?, ?> table -> {
                    for (int row = 0; row < table.getNumberOfRows(); row++) {
                        var cells = new StringJoiner(" | ");
                        for (int column = 0; column < table.getNumberOfColumns(); column++) {
                            var cell = table.getCell(row, column);
                            if (cell != null) {
                                cells.add(cell.getText());
                            }
                        }
                        text.add(cells.toString());
                    }
                }
                case PictureShape<?, ?> picture -> {
                    var data = picture.getPictureData();
                    if (data != null) {
                        var box = absolute ? slideRegion(picture.getAnchor(), size) : null;
                        var image = readRaster(parts, data.getData(), Locator.slide(number, path, box));
                        if (image != null) {
                            images.add(image);
                        }
                    }
                }
                case GroupShape<?, ?> group -> collectSlide(group.getShapes(), size, number, path, false,
                        parts, text, images);
                case TextShape<?, ?> box -> {
                    if (box.getText() != null && !box.getText().isBlank()) {
                        text.add(box.getText());
                    }
                }
                default -> { }
            }
        }
    }

    private static Region slideRegion(Rectangle2D anchor, Dimension size) {
        if (anchor == null || size.getWidth() <= 0 || size.getHeight() <= 0) {
            return null;
        }
        double left = Math.clamp(anchor.getMinX() / size.getWidth(), 0, 1);
        double top = Math.clamp(anchor.getMinY() / size.getHeight(), 0, 1);
        double width = Math.clamp(anchor.getMaxX() / size.getWidth(), 0, 1) - left;
        double height = Math.clamp(anchor.getMaxY() / size.getHeight(), 0, 1) - top;
        return width > 0 && height > 0 ? new Region(left, top, width, height) : null;
    }

    static void workbook(InputStream input, DocumentParts parts) throws IOException {
        try (var workbook = WorkbookFactory.create(input)) {
            var formatter = new DataFormatter(Locale.ROOT);
            formatter.setUseCachedValuesForFormulaCells(true);
            int limit = Math.min(workbook.getNumberOfSheets(), DocumentParser.MAX_UNITS);
            if (limit < workbook.getNumberOfSheets()) {
                parts.warn("工作簿超过 200 张工作表，仅解析前 200 张。");
            }
            for (int i = 0; i < limit; i++) {
                var sheet = workbook.getSheetAt(i);
                String path = "sheet/" + (i + 1);
                String name = sheet.getSheetName();
                parts.text(name, Locator.cell(name, null, path));
                Map<Integer, List<Chunk>> byRow = new HashMap<>();
                for (var row : sheet) {
                    var cells = new StringJoiner(" | ");
                    for (var cell : row) {
                        String value = formatter.formatCellValue(cell);
                        if (!value.isBlank()) {
                            cells.add(cell.getAddress().formatAsString() + " " + value);
                        }
                    }
                    if (cells.length() > 0) {
                        int rowNumber = row.getRowNum() + 1;
                        byRow.put(rowNumber, parts.text(name + "\n" + cells,
                                Locator.cell(name, rowNumber, path + "/row/" + rowNumber)));
                    }
                }
                var drawing = sheet.getDrawingPatriarch();
                if (drawing != null) {
                    int pictureNumber = 0;
                    for (var shape : drawing) {
                        if (shape instanceof Picture picture && picture.getPictureData() != null) {
                            var anchor = picture.getClientAnchor();
                            boolean hasAnchor = anchor != null && anchor.getRow1() >= 0 && anchor.getCol1() >= 0;
                            Integer row = hasAnchor ? anchor.getRow1() + 1 : null;
                            String cell = !hasAnchor ? "unlocated" : new CellReference(anchor.getRow1(),
                                    anchor.getCol1()).formatAsString();
                            var locator = Locator.cell(name, row, path + "/image/" + ++pictureNumber + "/" + cell);
                            var image = readRaster(parts, picture.getPictureData().getData(), locator);
                            if (image != null) {
                                var chunks = byRow.getOrDefault(row, List.of());
                                if (chunks.isEmpty()) {
                                    parts.imageOnly(image, parts.fileName + " " + name + " " + cell + " 图片");
                                }
                                for (var chunk : chunks) {
                                    parts.link(chunk, image, Relationship.ANCHORED_CELL);
                                }
                            }
                        }
                    }
                }
            }
        }
    }

    private static Image readRaster(DocumentParts parts, byte[] bytes, Locator locator) {
        try {
            return parts.raster(bytes, locator);
        }
        catch (IOException ex) {
            parts.warn("部分 Office 嵌入图片无法解码，已跳过。");
            return null;
        }
    }

    private record WordBlock(String scope, String path, String text, List<byte[]> rasters) {}
}
