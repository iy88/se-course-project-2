package edu.project2.rag.document;

import edu.project2.rag.document.ParsedDocument.Image;
import edu.project2.rag.document.ParsedDocument.Relationship;
import java.awt.Color;
import java.awt.geom.Rectangle2D;
import java.awt.image.BufferedImage;
import java.io.ByteArrayInputStream;
import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.util.List;
import javax.imageio.ImageIO;
import org.apache.pdfbox.pdmodel.PDDocument;
import org.apache.pdfbox.pdmodel.PDPage;
import org.apache.pdfbox.pdmodel.PDPageContentStream;
import org.apache.pdfbox.pdmodel.common.PDRectangle;
import org.apache.pdfbox.pdmodel.font.PDType1Font;
import org.apache.pdfbox.pdmodel.font.Standard14Fonts;
import org.apache.pdfbox.pdmodel.graphics.image.LosslessFactory;
import org.apache.poi.sl.usermodel.PictureData.PictureType;
import org.apache.poi.sl.usermodel.SlideShowFactory;
import org.apache.poi.ss.usermodel.Workbook;
import org.apache.poi.ss.usermodel.WorkbookFactory;
import org.apache.poi.xwpf.usermodel.Document;
import org.apache.poi.xwpf.usermodel.XWPFDocument;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;
import static org.junit.jupiter.api.Assertions.*;

class DocumentParserTest {
    private final DocumentParser parser = new DocumentParser();

    @Test
    void pdfLinksEachPictureToItsOwnCaptionWithCropAndRotation() throws IOException {
        byte[] fixture;
        try (var document = new PDDocument(); var output = new ByteArrayOutputStream()) {
            var red = LosslessFactory.createFromImage(document, raster(Color.RED));
            var blue = LosslessFactory.createFromImage(document, raster(Color.BLUE));
            var normal = new PDPage(new PDRectangle(600, 800));
            normal.setCropBox(new PDRectangle(20, 40, 520, 740));
            document.addPage(normal);
            try (var page = new PDPageContentStream(document, normal)) {
                page.drawImage(red, 80, 580, 150, 80);
                text(page, 90, 558, "Figure 1: Red node");
                page.drawImage(blue, 300, 230, 160, 90);
                text(page, 310, 206, "Figure 2: Blue node");
                page.saveGraphicsState();
                page.addRect(20, 40, 30, 30);
                page.clip();
                page.drawImage(red, 80, 420, 150, 80);
                page.restoreGraphicsState();
            }
            var rotated = new PDPage(new PDRectangle(600, 800));
            rotated.setRotation(90);
            document.addPage(rotated);
            try (var page = new PDPageContentStream(document, rotated)) {
                page.drawImage(red, 120, 420, 160, 96);
                text(page, 130, 402, "Figure 3: Rotated red node");
            }
            document.save(output);
            fixture = output.toByteArray();
        }

        var parsed = parser.parse("figures.pdf", fixture);
        assertEquals(3, parsed.images().size());
        assertEquals(2, parsed.assets().size());
        assertEquals(parsed.images().get(0).assetSha256(), parsed.images().get(2).assetSha256());
        for (int i = 0; i < 3; i++) {
            Image image = parsed.images().get(i);
            assertEquals(i < 2 ? 1 : 2, image.locator().page());
            assertEquals(List.of("Figure " + (i + 1)), linkedText(parsed, image)
                    .stream().map(label -> label.substring(0, label.indexOf(':'))).toList());
        }
        var first = parsed.images().getFirst().locator().region();
        assertEquals(60.0 / 520, first.x(), 0.001);
        assertEquals(120.0 / 740, first.y(), 0.001);
        var third = parsed.images().getLast().locator().region();
        assertEquals(420.0 / 800, third.x(), 0.001);
        assertEquals(120.0 / 600, third.y(), 0.001);
    }

    @Test
    void pdfWithOnlyAnImageCanBeLocatedWithoutTextRecognition() throws IOException {
        byte[] fixture;
        try (var document = new PDDocument(); var output = new ByteArrayOutputStream()) {
            var page = new PDPage(new PDRectangle(320, 240));
            document.addPage(page);
            try (var content = new PDPageContentStream(document, page)) {
                content.drawImage(LosslessFactory.createFromImage(document, raster(Color.GREEN)), 0, 0, 320, 240);
            }
            document.save(output);
            fixture = output.toByteArray();
        }
        var parsed = parser.parse("scan.pdf", fixture);
        assertEquals(1, parsed.images().size());
        assertTrue(parsed.chunks().getFirst().visualOnly());
        assertEquals(Relationship.VISUAL_ONLY, parsed.links().getFirst().relationship());
        assertFalse(parsed.warnings().isEmpty());
    }

    @Test
    void wordLinksInlineParagraphAndCaptionWithoutCrossingTableCells() throws Exception {
        byte[] fixture;
        try (var word = new XWPFDocument(); var output = new ByteArrayOutputStream()) {
            var first = word.createParagraph().createRun();
            first.setText("Packet layout");
            first.addPicture(new ByteArrayInputStream(png(Color.BLUE)), Document.PICTURE_TYPE_PNG, "node.png",
                    200_000, 100_000);
            word.createParagraph().createRun().setText("Figure 1: Main layout");
            var cell = word.createTable(1, 1).getRow(0).getCell(0);
            cell.getParagraphs().getFirst().createRun().addPicture(new ByteArrayInputStream(png(Color.BLUE)),
                    Document.PICTURE_TYPE_PNG, "node.png", 200_000, 100_000);
            cell.addParagraph().createRun().setText("Figure 2: Cell layout");
            word.write(output);
            fixture = output.toByteArray();
        }
        var parsed = parser.parse("layout.docx", fixture);
        assertEquals(2, parsed.images().size());
        assertEquals(1, parsed.assets().size());
        assertEquals(List.of("Packet layout", "Figure 1: Main layout"), linkedText(parsed, parsed.images().get(0)));
        assertEquals(List.of("Figure 2: Cell layout"), linkedText(parsed, parsed.images().get(1)));
        assertTrue(parsed.images().get(1).locator().path().contains("/table/1/1/"));
    }

    @ParameterizedTest
    @ValueSource(booleans = {true, false})
    void slidesLinkEachPictureToTextOnTheSameSlide(boolean xml) throws Exception {
        byte[] fixture;
        try (var slides = SlideShowFactory.create(xml); var output = new ByteArrayOutputStream()) {
            var first = slides.createSlide();
            first.createTextBox().setText("The first slide describes a red node.");
            var data = slides.addPicture(png(Color.RED), PictureType.PNG);
            first.createPicture(data).setAnchor(new Rectangle2D.Double(40, 40, 120, 64));
            slides.createSlide().createTextBox().setText("The second slide describes scheduling.");
            slides.write(output);
            fixture = output.toByteArray();
        }
        var parsed = parser.parse(xml ? "slides.pptx" : "slides.ppt", fixture);
        assertEquals(2, parsed.chunks().size());
        assertEquals(1, parsed.images().size());
        var picture = parsed.images().getFirst();
        assertEquals(1, picture.locator().slide());
        assertNotNull(picture.locator().region());
        assertEquals(List.of("The first slide describes a red node."), linkedText(parsed, picture));
    }

    @ParameterizedTest
    @ValueSource(booleans = {true, false})
    void spreadsheetsUseCachedFormattedValuesAndPictureAnchors(boolean xml) throws Exception {
        byte[] fixture;
        try (Workbook book = WorkbookFactory.create(xml); var output = new ByteArrayOutputStream()) {
            var sheet = book.createSheet("Marks");
            var row = sheet.createRow(1);
            row.createCell(0).setCellValue("Week 1");
            var formula = row.createCell(1);
            formula.setCellFormula("1+2");
            var format = book.createCellStyle();
            format.setDataFormat(book.createDataFormat().getFormat("0.00"));
            formula.setCellStyle(format);
            book.getCreationHelper().createFormulaEvaluator().evaluateAll();
            var other = book.createSheet("Other");
            other.createRow(1).createCell(0).setCellValue("Unrelated cell");
            int picture = book.addPicture(png(Color.RED), Workbook.PICTURE_TYPE_PNG);
            var anchor = book.getCreationHelper().createClientAnchor();
            anchor.setCol1(0);
            anchor.setCol2(1);
            anchor.setRow1(1);
            anchor.setRow2(2);
            sheet.createDrawingPatriarch().createPicture(anchor, picture);
            book.write(output);
            fixture = output.toByteArray();
        }
        var parsed = parser.parse(xml ? "marks.xlsx" : "marks.xls", fixture);
        var picture = parsed.images().getFirst();
        assertEquals("Marks", picture.locator().sheet());
        assertEquals(2, picture.locator().row());
        assertEquals(List.of("Marks\nA2 Week 1 | B2 3.00"), linkedText(parsed, picture));
        assertEquals(Relationship.ANCHORED_CELL, parsed.links().getFirst().relationship());
    }

    @Test
    void standaloneFilesKeepTheirOwnVersionDigestAndImageRelation() throws IOException {
        byte[] source = png(Color.RED);
        var parsed = parser.parse("folder/diagram.png", source);
        var changed = parser.parse("diagram.png", png(Color.GREEN));
        assertEquals("diagram.png", parsed.fileName());
        assertNotEquals(parsed.sourceSha256(), changed.sourceSha256());
        assertEquals(List.of("diagram.png"), linkedText(parsed, parsed.images().getFirst()));
        assertEquals(1, parsed.assets().size());
    }

    @Test
    void refusesExtensionMismatchAndKeepsUnicodeChunkBoundaries() throws IOException {
        byte[] png = png(Color.RED);
        var error = assertThrows(IOException.class, () -> parser.parse("fake.pdf", png));
        assertEquals("文件实际格式与扩展名不符。", error.getMessage());
        String utf8 = "🗄".repeat(2501);
        var parsed = parser.parse("emoji.txt", utf8.getBytes(StandardCharsets.UTF_8));
        assertEquals(List.of(1200L, 1200L, 101L), parsed.chunks().stream()
                .map(chunk -> chunk.text().codePoints().count()).toList());
        assertEquals(utf8, String.join("", parsed.chunks().stream().map(ParsedDocument.Chunk::text).toList()));
    }

    private static List<String> linkedText(ParsedDocument parsed, Image image) {
        return parsed.links().stream().filter(link -> link.imageId().equals(image.id()))
                .map(link -> parsed.chunks().get(Integer.parseInt(link.chunkId().substring(1)) - 1).text())
                .toList();
    }

    private static void text(PDPageContentStream page, float x, float y, String value) throws IOException {
        page.beginText();
        page.setFont(new PDType1Font(Standard14Fonts.FontName.HELVETICA), 12);
        page.newLineAtOffset(x, y);
        page.showText(value);
        page.endText();
    }

    private static byte[] png(Color color) throws IOException {
        try (var output = new ByteArrayOutputStream()) {
            ImageIO.write(raster(color), "png", output);
            return output.toByteArray();
        }
    }

    private static BufferedImage raster(Color color) {
        var image = new BufferedImage(24, 12, BufferedImage.TYPE_INT_RGB);
        var canvas = image.createGraphics();
        canvas.setColor(color);
        canvas.fillRect(0, 0, 24, 12);
        canvas.dispose();
        return image;
    }
}
