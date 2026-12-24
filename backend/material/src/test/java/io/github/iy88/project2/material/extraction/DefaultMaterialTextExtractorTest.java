package io.github.iy88.project2.material.extraction;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import io.github.iy88.project2.core.async.runtime.GuardedWork;
import io.github.iy88.project2.core.async.runtime.WorkLease;
import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.time.Duration;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.locks.LockSupport;
import java.util.zip.ZipEntry;
import java.util.zip.ZipOutputStream;

import org.apache.pdfbox.Loader;
import org.apache.pdfbox.pdmodel.PDDocument;
import org.apache.pdfbox.pdmodel.PDPage;
import org.apache.pdfbox.pdmodel.PDPageContentStream;
import org.apache.pdfbox.pdmodel.encryption.AccessPermission;
import org.apache.pdfbox.pdmodel.encryption.StandardProtectionPolicy;
import org.apache.pdfbox.pdmodel.font.PDType1Font;
import org.apache.pdfbox.pdmodel.font.Standard14Fonts;
import org.junit.jupiter.api.Test;

public class DefaultMaterialTextExtractorTest {
    private static final String EXTRACTOR_NAME = "project2-material-text";
    private static final String EXTRACTOR_VERSION = "1";
    private static final String UNSUPPORTED = "Unsupported material format.";
    private static final String ENCRYPTED = "Encrypted material is not supported.";
    private static final String CORRUPT = "Material content is corrupt.";
    private static final String MISMATCH = "Material content type does not match the declared file type.";
    private static final MaterialExtractionLimits LIMITS = limits(8192, 16384);

    private final MaterialTextExtractor extractor = new DefaultMaterialTextExtractor(LIMITS);

    @Test
    void extractsEveryPdfPageWithOneBasedPageReference() throws IOException {
        MaterialTextExtractor.Result result = extractor.extract("lecture.pdf", "application/pdf",
                twoPagePdf());

        assertThat(result.extractorName()).isEqualTo(EXTRACTOR_NAME);
        assertThat(result.extractorVersion()).isEqualTo(EXTRACTOR_VERSION);
        assertThat(result.units()).hasSize(2);
        assertThat(result.units()).extracting(MaterialTextExtractor.Unit::unitType)
                .containsExactly("PAGE", "PAGE");
        assertThat(result.units()).extracting(MaterialTextExtractor.Unit::unitRef)
                .containsExactly("p=1", "p=2");
        assertThat(result.units().get(0).text()).contains("First page");
        assertThat(result.units().get(1).text()).contains("Second page");
        assertThat(result.units()).allSatisfy(unit -> assertThat(unit.text()).isNotNull());
    }

    @Test
    void extractsThroughTheLastPageOfLongDocumentsWithoutAnUploadPageLimit() throws IOException {
        try (PDDocument document = new PDDocument()) {
            var font = new PDType1Font(Standard14Fonts.FontName.HELVETICA);
            for (int number = 1; number <= 120; number++) {
                var page = new PDPage();
                document.addPage(page);
                try (var stream = new PDPageContentStream(document, page)) {
                    stream.beginText();
                    stream.setFont(font, 12);
                    stream.newLineAtOffset(20, 400);
                    stream.showText("Lecture " + number);
                    stream.endText();
                }
            }
            var bytes = new ByteArrayOutputStream();
            document.save(bytes);
            var units = extractor.extract("lecture.pdf", "application/pdf", bytes.toByteArray()).units();
            assertThat(units).hasSize(120);
            assertThat(units.getLast()).isEqualTo(new MaterialTextExtractor.Unit("PAGE", "p=120", "Lecture 120"));
            var images = new DefaultMaterialImageExtractor().extract("lecture.pdf", "application/pdf",
                    bytes.toByteArray());
            assertThat(images.images()).isEmpty();
        }
    }

    @Test
    void expandedCharactersAccumulateAcrossPagesAndCannotSilentlyTruncate() throws IOException {
        try (var doc = Loader.loadPDF(twoPagePdf())) {
            var reader = new PdfPageReader(16);
            var completed = new java.util.ArrayList<Integer>();
            assertThatThrownBy(() -> reader.scan(doc, (page, number) -> {
                reader.text(page);
                completed.add(number);
            })).isInstanceOf(PermanentExtractionException.class).hasMessageContaining("text expansion");
            assertThat(completed).containsExactly(1);
        }
    }

    @Test
    void lostLeaseStopsPdfWorkAndReleasesTheOnlyGuardSlot() throws Exception {
        var guard = new GuardedWork(1, Duration.ofSeconds(10));
        var stopped = new CountDownLatch(1);
        var firstPage = new CountDownLatch(1);
        byte[] input = twoPagePdf();
        assertThatThrownBy(() -> guard.run(() -> {
            try (var lease = WorkLease.start(Duration.ofMillis(20), () -> firstPage.getCount() != 0)) {
                return lease.during(() -> {
                    try (var doc = Loader.loadPDF(input)) {
                        var reader = new PdfPageReader();
                        reader.scan(doc, (page, number) -> {
                            assertThat(number).isOne();
                            assertThat(reader.text(page)).contains("First page");
                            firstPage.countDown();
                            while (!Thread.currentThread().isInterrupted()) {
                                LockSupport.parkNanos(TimeUnit.MILLISECONDS.toNanos(5));
                            }
                            reader.check();
                        });
                    } catch (IOException failure) {
                        throw new AssertionError(failure);
                    }
                    return null;
                });
            } finally {
                stopped.countDown();
            }
        })).isInstanceOf(GuardedWork.Unavailable.class);
        assertThat(stopped.await(5, TimeUnit.SECONDS)).isTrue();
        assertThat(firstPage.getCount()).isZero();
        for (int i = 0; i < 100; i++) {
            try {
                assertThat(guard.run(() -> extractor.extract("ok.pdf", "application/pdf", input)).units())
                        .hasSize(2);
                return;
            } catch (GuardedWork.Unavailable busy) {
                Thread.sleep(5);
            }
        }
        throw new AssertionError("Cancelled PDF extraction retained the guard slot");
    }

    @Test
    void extractsDocxParagraphsInSourceOrderAndSkipsEmptyOnes() throws IOException {
        MaterialTextExtractor.Result result = extractor.extract("notes.docx",
                "application/vnd.openxmlformats-officedocument.wordprocessingml.document", docx());

        assertThat(result.units()).extracting(MaterialTextExtractor.Unit::unitType)
                .containsExactly("PARAGRAPH", "PARAGRAPH");
        assertThat(result.units()).extracting(MaterialTextExtractor.Unit::unitRef)
                .containsExactly("paragraph=1", "paragraph=2");
        assertThat(result.units()).extracting(MaterialTextExtractor.Unit::text)
                .containsExactly("First paragraph", "Second\tparagraph");
    }

    @Test
    void extractsPptxSlidesOrderedBySlideNumber() throws IOException {
        MaterialTextExtractor.Result result = extractor.extract("deck.pptx",
                "application/vnd.openxmlformats-officedocument.presentationml.presentation", pptx());

        assertThat(result.units()).extracting(MaterialTextExtractor.Unit::unitType)
                .containsExactly("SLIDE", "SLIDE");
        assertThat(result.units()).extracting(MaterialTextExtractor.Unit::unitRef)
                .containsExactly("slide=1", "slide=2");
        assertThat(result.units()).extracting(MaterialTextExtractor.Unit::text)
                .containsExactly("First slide", "Second slide");
    }

    @Test
    void extractsXlsxSheetNameThenNonEmptyCellsInSourceOrder() throws IOException {
        MaterialTextExtractor.Result result = extractor.extract("grades.xlsx",
                "application/vnd.openxmlformats-officedocument.spreadsheetml.sheet", xlsx());

        assertThat(result.units()).extracting(MaterialTextExtractor.Unit::unitType)
                .containsExactly("SHEET", "CELL", "CELL", "CELL");
        assertThat(result.units()).extracting(MaterialTextExtractor.Unit::unitRef)
                .containsExactly("sheet=1", "sheet=1&cell=A1", "sheet=1&cell=B1", "sheet=1&cell=A2");
        assertThat(result.units()).extracting(MaterialTextExtractor.Unit::text)
                .containsExactly("Grades", "Hello", "42", "World");
    }

    @Test
    void usesTheFileNameAsTheOnlyUnitForImages() {
        byte[] png = {(byte) 0x89, 'P', 'N', 'G', 0x0D, 0x0A, 0x1A, 0x0A};
        byte[] jpeg = {(byte) 0xFF, (byte) 0xD8, (byte) 0xFF, (byte) 0xE0, 0x00, 0x10, 0x00, 0x01};

        MaterialTextExtractor.Result pngResult = extractor.extract("diagram.png", "image/png", png);
        MaterialTextExtractor.Result jpegResult = extractor.extract("photo.jpeg", "image/jpeg", jpeg);

        assertThat(pngResult.units()).hasSize(1);
        assertThat(pngResult.units().get(0).unitType()).isEqualTo("FILE_NAME");
        assertThat(pngResult.units().get(0).unitRef()).isEqualTo("file=diagram.png");
        assertThat(pngResult.units().get(0).text()).isEqualTo("diagram.png");
        assertThat(jpegResult.units()).hasSize(1);
        assertThat(jpegResult.units().get(0).unitRef()).isEqualTo("file=photo.jpeg");
        assertThat(jpegResult.units().get(0).text()).isEqualTo("photo.jpeg");
    }

    @Test
    void rejectsGenericZipArchives() throws IOException {
        byte[] archive = zip("notes.txt", "plain text");

        assertThatThrownBy(() -> extractor.extract("bundle.zip", "application/zip", archive))
                .isInstanceOf(PermanentExtractionException.class)
                .hasMessage(UNSUPPORTED);
    }

    @Test
    void rejectsLegacyBinaryOfficeFormats() {
        byte[] compoundFile = {(byte) 0xD0, (byte) 0xCF, 0x11, (byte) 0xE0, (byte) 0xA1, (byte) 0xB1,
            0x1A, (byte) 0xE1, 0x00, 0x00};

        assertThatThrownBy(() -> extractor.extract("old.doc", "application/msword", compoundFile))
                .isInstanceOf(PermanentExtractionException.class)
                .hasMessage(UNSUPPORTED);
    }

    @Test
    void rejectsCorruptPdfContent() {
        byte[] corrupt = "%PDF-1.7\nthis is not a pdf".getBytes(StandardCharsets.UTF_8);

        assertThatThrownBy(() -> extractor.extract("broken.pdf", "application/pdf", corrupt))
                .isInstanceOf(PermanentExtractionException.class)
                .hasMessage(CORRUPT);
    }

    @Test
    void rejectsEncryptedPdfContent() throws IOException {
        byte[] encrypted = encryptedPdf();

        assertThatThrownBy(() -> extractor.extract("secret.pdf", "application/pdf", encrypted))
                .isInstanceOf(PermanentExtractionException.class)
                .hasMessage(ENCRYPTED);
    }

    @Test
    void rejectsDeclaredTypeThatContradictsTheSniffedContent() throws IOException {
        byte[] pdf = twoPagePdf();

        assertThatThrownBy(() -> extractor.extract("diagram.png", "image/png", pdf))
                .isInstanceOf(PermanentExtractionException.class)
                .hasMessage(MISMATCH);
    }

    @Test
    void rejectsArchivesThatExceedTheExtractionLimits() throws IOException {
        byte[] oversized = new byte[33];
        byte[] archive = zipBytes("word/document.xml", oversized);
        MaterialTextExtractor bounded = new DefaultMaterialTextExtractor(limits(32, 64));

        assertThatThrownBy(() -> bounded.extract("bomb.docx", null, archive))
                .isInstanceOf(PermanentExtractionException.class)
                .hasMessage("Office archive exceeds the configured expansion limit.");
    }

    @Test
    void zipLimitsAreInclusivePerEntryAndTotal() throws IOException {
        byte[] document = ("<w:document><w:body><w:p><w:r><w:t>Hi</w:t></w:r></w:p></w:body></w:document>")
                .getBytes(StandardCharsets.UTF_8);
        byte[] archive = zipBytes("word/document.xml", document);

        MaterialTextExtractor exact = new DefaultMaterialTextExtractor(
                limits(document.length, document.length));
        MaterialTextExtractor overEntry = new DefaultMaterialTextExtractor(
                limits(document.length - 1, document.length));

        assertThat(exact.extract("notes.docx", null, archive).units())
                .extracting(MaterialTextExtractor.Unit::text)
                .containsExactly("Hi");
        assertThatThrownBy(() -> overEntry.extract("notes.docx", null, archive))
                .isInstanceOf(PermanentExtractionException.class)
                .hasMessage("Office archive exceeds the configured expansion limit.");
    }

    @Test
    void zipTotalLimitCountsEveryEntry() throws IOException {
        byte[] document = ("<w:document><w:body><w:p><w:r><w:t>Ok</w:t></w:r></w:p></w:body></w:document>")
                .getBytes(StandardCharsets.UTF_8);
        byte[] extra = "extra".getBytes(StandardCharsets.UTF_8);
        Map<String, byte[]> entries = new LinkedHashMap<>();
        entries.put("word/document.xml", document);
        entries.put("extra.bin", extra);
        byte[] archive = zipEntries(entries);
        int total = document.length + extra.length;

        MaterialTextExtractor exact = new DefaultMaterialTextExtractor(limits(total, total));
        MaterialTextExtractor overTotal = new DefaultMaterialTextExtractor(limits(document.length, total - 1));

        assertThat(exact.extract("notes.docx", null, archive).units())
                .extracting(MaterialTextExtractor.Unit::text)
                .containsExactly("Ok");
        assertThatThrownBy(() -> overTotal.extract("notes.docx", null, archive))
                .isInstanceOf(PermanentExtractionException.class)
                .hasMessage("Office archive exceeds the configured expansion limit.");
    }

    private static byte[] twoPagePdf() throws IOException {
        try (PDDocument document = new PDDocument()) {
            writePdfPage(document, "First page");
            writePdfPage(document, "Second page");
            ByteArrayOutputStream output = new ByteArrayOutputStream();
            document.save(output);
            return output.toByteArray();
        }
    }

    private static byte[] encryptedPdf() throws IOException {
        try (PDDocument document = new PDDocument()) {
            writePdfPage(document, "Secret page");
            document.protect(new StandardProtectionPolicy("owner-pass", "user-pass",
                    new AccessPermission()));
            ByteArrayOutputStream output = new ByteArrayOutputStream();
            document.save(output);
            return output.toByteArray();
        }
    }

    private static void writePdfPage(PDDocument document, String text) throws IOException {
        PDPage page = new PDPage();
        document.addPage(page);
        try (PDPageContentStream content = new PDPageContentStream(document, page)) {
            content.beginText();
            content.setFont(new PDType1Font(Standard14Fonts.FontName.HELVETICA), 12);
            content.newLineAtOffset(72, 700);
            content.showText(text);
            content.endText();
        }
    }

    private static byte[] docx() throws IOException {
        return zip("word/document.xml", """
                <?xml version="1.0" encoding="UTF-8" standalone="yes"?>
                <w:document xmlns:w="http://schemas.openxmlformats.org/wordprocessingml/2006/main">
                  <w:body>
                    <w:p><w:r><w:t>First paragraph</w:t></w:r></w:p>
                    <w:p><w:r><w:t xml:space="preserve"> </w:t></w:r></w:p>
                    <w:p><w:r><w:t>Second</w:t><w:tab/><w:t>paragraph</w:t></w:r></w:p>
                  </w:body>
                </w:document>
                """);
    }

    private static byte[] pptx() throws IOException {
        return zip(
                "ppt/slides/slide2.xml", slide("Second slide"),
                "ppt/slides/slide1.xml", slide("First slide"));
    }

    private static String slide(String text) {
        return """
                <?xml version="1.0" encoding="UTF-8" standalone="yes"?>
                <p:sld xmlns:a="http://schemas.openxmlformats.org/drawingml/2006/main"
                       xmlns:p="http://schemas.openxmlformats.org/presentationml/2006/main">
                  <p:cSld><p:spTree><p:sp><p:txBody><a:p><a:r><a:t>%s</a:t></a:r></a:p></p:txBody></p:sp></p:spTree></p:cSld>
                </p:sld>
                """.formatted(text);
    }

    private static byte[] xlsx() throws IOException {
        return zip(
                "xl/workbook.xml", workbook(),
                "xl/_rels/workbook.xml.rels", workbookRelationships(),
                "xl/sharedStrings.xml", sharedStrings(),
                "xl/worksheets/sheet1.xml", worksheet());
    }

    private static String workbook() {
        return """
                <?xml version="1.0" encoding="UTF-8" standalone="yes"?>
                <workbook xmlns="http://schemas.openxmlformats.org/spreadsheetml/2006/main"
                          xmlns:r="http://schemas.openxmlformats.org/officeDocument/2006/relationships">
                  <sheets><sheet name="Grades" sheetId="1" r:id="rId1"/></sheets>
                </workbook>
                """;
    }

    private static String workbookRelationships() {
        return """
                <?xml version="1.0" encoding="UTF-8" standalone="yes"?>
                <Relationships xmlns="http://schemas.openxmlformats.org/package/2006/relationships">
                  <Relationship Id="rId1" Type="http://schemas.openxmlformats.org/officeDocument/2006/relationships/worksheet" Target="worksheets/sheet1.xml"/>
                </Relationships>
                """;
    }

    private static String sharedStrings() {
        return """
                <?xml version="1.0" encoding="UTF-8" standalone="yes"?>
                <sst xmlns="http://schemas.openxmlformats.org/spreadsheetml/2006/main" count="2" uniqueCount="2">
                  <si><t>Hello</t></si>
                  <si><t>World</t></si>
                </sst>
                """;
    }

    private static String worksheet() {
        return """
                <?xml version="1.0" encoding="UTF-8" standalone="yes"?>
                <worksheet xmlns="http://schemas.openxmlformats.org/spreadsheetml/2006/main">
                  <sheetData>
                    <row r="1">
                      <c r="A1" t="s"><v>0</v></c>
                      <c r="B1"><f>1+1</f><v>42</v></c>
                      <c r="C1" s="1"/>
                    </row>
                    <row r="2">
                      <c r="A2" t="s"><v>1</v></c>
                    </row>
                  </sheetData>
                </worksheet>
                """;
    }

    private static byte[] zip(String... entries) throws IOException {
        Map<String, byte[]> content = new LinkedHashMap<>();
        for (int index = 0; index < entries.length; index += 2) {
            content.put(entries[index], entries[index + 1].getBytes(StandardCharsets.UTF_8));
        }
        return zipEntries(content);
    }

    private static byte[] zipBytes(String name, byte[] content) throws IOException {
        Map<String, byte[]> entries = new LinkedHashMap<>();
        entries.put(name, content);
        return zipEntries(entries);
    }

    private static byte[] zipEntries(Map<String, byte[]> entries) throws IOException {
        ByteArrayOutputStream output = new ByteArrayOutputStream();
        try (ZipOutputStream zip = new ZipOutputStream(output)) {
            for (Map.Entry<String, byte[]> entry : entries.entrySet()) {
                zip.putNextEntry(new ZipEntry(entry.getKey()));
                zip.write(entry.getValue());
                zip.closeEntry();
            }
        }
        return output.toByteArray();
    }

    private static MaterialExtractionLimits limits(long zipEntryMaxBytes, long zipTotalMaxBytes) {
        return new MaterialExtractionLimits(zipEntryMaxBytes, zipTotalMaxBytes,
                List.of(Duration.ofSeconds(5), Duration.ofSeconds(30), Duration.ofSeconds(120)));
    }
}
