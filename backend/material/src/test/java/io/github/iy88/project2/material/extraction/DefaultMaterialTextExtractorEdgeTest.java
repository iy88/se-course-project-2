package io.github.iy88.project2.material.extraction;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.time.Duration;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.zip.ZipEntry;
import java.util.zip.ZipOutputStream;

import org.apache.pdfbox.pdmodel.PDDocument;
import org.apache.pdfbox.pdmodel.PDPage;
import org.apache.pdfbox.pdmodel.PDPageContentStream;
import org.apache.pdfbox.pdmodel.font.PDType1Font;
import org.apache.pdfbox.pdmodel.font.Standard14Fonts;
import org.junit.jupiter.api.Test;

/** Format sniffing, XML parsing and archive safety branches of the default extractor. */
class DefaultMaterialTextExtractorEdgeTest {
    private static final String MISMATCH = "Material content type does not match the declared file type.";
    private static final MaterialExtractionLimits LIMITS = new MaterialExtractionLimits(
            8192, 16384, Duration.ofSeconds(120), List.of(Duration.ofSeconds(5)));
    private final MaterialTextExtractor extractor = new DefaultMaterialTextExtractor(LIMITS);

    @Test
    void rejectsEmptyAndMalformedContentAndDeclaredFormatMismatches() {
        assertThatThrownBy(() -> extractor.extract("a.pdf", "application/pdf", null))
                .isInstanceOf(PermanentExtractionException.class).hasMessage("Material content is corrupt.");
        assertThatThrownBy(() -> extractor.extract("a.pdf", "application/pdf", new byte[0]))
                .isInstanceOf(PermanentExtractionException.class).hasMessage("Material content is corrupt.");
        assertThatThrownBy(() -> extractor.extract("a.pdf",
                "application/vnd.openxmlformats-officedocument.wordprocessingml.document",
                "%PDF-1.4".getBytes(StandardCharsets.UTF_8)))
                .isInstanceOf(PermanentExtractionException.class).hasMessage(MISMATCH);
        assertThatThrownBy(() -> extractor.extract("a.unknown", "text/plain",
                "hello".getBytes(StandardCharsets.UTF_8)))
                .isInstanceOf(PermanentExtractionException.class).hasMessage("Unsupported material format.");
    }

    @Test
    void acceptsLeadingJunkBeforeThePdfHeaderAndAnEmptyDocument() throws IOException {
        byte[] pdf = pdfWithPage();
        byte[] leading = new byte[20 + pdf.length];
        System.arraycopy(pdf, 0, leading, 20, pdf.length);
        assertThat(extractor.extract("junk.pdf", null, leading).units()).hasSize(1);

        try (PDDocument empty = new PDDocument()) {
            ByteArrayOutputStream output = new ByteArrayOutputStream();
            empty.save(output);
            assertThat(extractor.extract("empty.pdf", "application/pdf", output.toByteArray()).units()).isEmpty();
        }
    }

    @Test
    void anImageWithoutANameStillProducesAFileNameBlock() {
        byte[] jpeg = {(byte) 0xFF, (byte) 0xD8, (byte) 0xFF, (byte) 0xE0};
        MaterialTextExtractor.Result result = extractor.extract(null, null, jpeg);
        assertThat(result.units()).hasSize(1);
        assertThat(result.units().getFirst().unitType()).isEqualTo("FILE_NAME");
        assertThat(result.units().getFirst().text()).isEmpty();
    }

    @Test
    void corruptOrMismatchedOfficeArchivesAreRejected() throws IOException {
        byte[] unknown = zip("word/other.xml", "<x/>");
        assertThatThrownBy(() -> extractor.extract("a.docx",
                "application/vnd.openxmlformats-officedocument.wordprocessingml.document", unknown))
                .isInstanceOf(PermanentExtractionException.class).hasMessage("Material content is corrupt.");
        assertThatThrownBy(() -> extractor.extract("a.pdf", "application/pdf", unknown))
                .isInstanceOf(PermanentExtractionException.class).hasMessage(MISMATCH);
        assertThatThrownBy(() -> extractor.extract("a.doc", "application/msword", unknown))
                .isInstanceOf(PermanentExtractionException.class).hasMessage("Unsupported material format.");
        assertThatThrownBy(() -> extractor.extract("a.docx", "application/pdf", unknown))
                .isInstanceOf(PermanentExtractionException.class).hasMessage(MISMATCH);
        byte[] emptyArchive = {0x50, 0x4B, 0x05, 0x06, 0, 0, 0, 0, 0, 0, 0, 0, 0, 0, 0, 0, 0, 0, 0, 0, 0, 0};
        assertThatThrownBy(() -> extractor.extract("empty.zip", "application/zip", emptyArchive))
                .isInstanceOf(PermanentExtractionException.class)
                .hasMessage("Unsupported material format.");
        byte[] malformedZip = {0x50, 0x4B, 0x03, 0x04, 0x01, 0x02, 0x03};
        assertThatThrownBy(() -> extractor.extract("broken.docx", null, malformedZip))
                .isInstanceOf(PermanentExtractionException.class).hasMessage("Material content is corrupt.");
    }

    @Test
    void docxEntitiesBreaksAndEmptyParagraphsKeepSourceOrder() throws IOException {
        byte[] archive = zip("word/document.xml", """
                <w:document><w:body>
                  <w:p><w:r><w:t> </w:t></w:r></w:p>
                  <w:p><w:r><w:t>One &amp; &lt;two&gt; &#65; &#x42; &bad; x</w:t></w:r></w:p>
                  <w:p><w:r><w:t>Line</w:t><w:br/><w:t>Break</w:t><w:cr/><w:t>Done</w:t></w:r></w:p>
                </w:body></w:document>
                """);
        MaterialTextExtractor.Result result = extractor.extract("notes.docx", null, archive);
        assertThat(result.units()).extracting(MaterialTextExtractor.Unit::unitRef)
                .containsExactly("paragraph=1", "paragraph=2");
        assertThat(result.units().get(0).text()).contains("One & <two> A B &bad; x");
        assertThat(result.units().get(1).text()).contains("Line").contains("Break").contains("Done");
    }

    @Test
    void pptxRejectsInvalidSlideNumbersAndKeepsSlideOrderWithEmptyText() throws IOException {
        byte[] invalid = zip("ppt/slides/slide0.xml", "<p:sld/>");
        assertThatThrownBy(() -> extractor.extract("a.pptx", null, invalid))
                .isInstanceOf(PermanentExtractionException.class).hasMessage("Material content is corrupt.");
        byte[] slides = zip("ppt/presentation.xml", "<p:presentation/>",
                "ppt/slides/slide10.xml", "<a:t>Ten</a:t>",
                "ppt/slides/slide2.xml", "<a:t>Two</a:t>",
                "ppt/slides/slide3.xml", "<a:t> </a:t>");
        MaterialTextExtractor.Result result = extractor.extract("deck.pptx", null, slides);
        assertThat(result.units()).extracting(MaterialTextExtractor.Unit::unitRef)
                .containsExactly("slide=2", "slide=3", "slide=10");
        assertThat(result.units()).extracting(MaterialTextExtractor.Unit::text)
                .containsExactly("Two", "", "Ten");
    }

    @Test
    void xlsxHandlesMissingRelationshipsInlineBooleansAndSharedStringBounds() throws IOException {
        byte[] archive = zip(
                "xl/workbook.xml", """
                        <workbook><sheets>
                          <sheet name="First &amp; Name" sheetId="1" r:id="rId1"/>
                          <sheet name="Missing" sheetId="2" r:id="rId9"/>
                        </sheets></workbook>
                        """,
                "xl/_rels/workbook.xml.rels", """
                        <Relationships>
                          <Relationship Id="rId1" Target="\\worksheets\\sheet1.xml"/>
                          <Relationship Id="" Target="ignored.xml"/>
                          <Relationship Id="rId2" Target=" "/>
                        </Relationships>
                        """,
                "xl/worksheets/sheet1.xml", """
                        <worksheet><sheetData>
                          <row><c t="inlineStr"><is><t>A &amp; B</t></is></c><c t="b"><v>1</v></c>
                            <c t="b"><v>0</v></c><c t="s"><v>0</v></c><c t="s"><v>99</v></c>
                            <c><f>1+1</f></c></row>
                          <row r="x"><c t="s"><v>1</v></c><c t="s"><v>2</v></c><c r="AA2"/></row>
                        </sheetData></worksheet>
                        """,
                "xl/sharedStrings.xml", """
                        <sst><si><t>Hello</t><rPh><t>phonetic</t></rPh></si>
                          <si><t>Second &lt;value&gt;</t></si>
                          <si><t>&#x41; &#66;</t></si></sst>
                        """);
        MaterialTextExtractor.Result result = extractor.extract("data.xlsx", null, archive);
        assertThat(result.units()).extracting(MaterialTextExtractor.Unit::unitRef)
                .contains("sheet=1&cell=A1", "sheet=1&cell=A2", "sheet=1&cell=B2");
        assertThat(result.units()).extracting(MaterialTextExtractor.Unit::text)
                .contains("A & B", "TRUE", "FALSE", "Hello", "Second <value>", "A B");
    }

    @Test
    void xlsxWithoutAWorksheetStillKeepsTheSheetNameBlock() throws IOException {
        byte[] archive = zip("xl/workbook.xml",
                "<workbook><sheets><sheet name=\"Only\" sheetId=\"1\" r:id=\"missing\"/></sheets></workbook>");
        MaterialTextExtractor.Result result = extractor.extract("data.xlsx", null, archive);
        assertThat(result.units()).extracting(MaterialTextExtractor.Unit::unitType)
                .containsExactly("SHEET");
        assertThat(result.units().getFirst().text()).isEqualTo("Only");
    }

    private static byte[] pdfWithPage() throws IOException {
        try (PDDocument document = new PDDocument()) {
            PDPage page = new PDPage();
            document.addPage(page);
            try (PDPageContentStream content = new PDPageContentStream(document, page)) {
                content.beginText();
                content.setFont(new PDType1Font(Standard14Fonts.FontName.HELVETICA), 12);
                content.newLineAtOffset(72, 700);
                content.showText("Page");
                content.endText();
            }
            ByteArrayOutputStream output = new ByteArrayOutputStream();
            document.save(output);
            return output.toByteArray();
        }
    }

    private static byte[] zip(String... entries) throws IOException {
        Map<String, byte[]> content = new LinkedHashMap<>();
        for (int index = 0; index < entries.length; index += 2) {
            content.put(entries[index], entries[index + 1].getBytes(StandardCharsets.UTF_8));
        }
        ByteArrayOutputStream output = new ByteArrayOutputStream();
        try (ZipOutputStream zip = new ZipOutputStream(output)) {
            for (Map.Entry<String, byte[]> entry : content.entrySet()) {
                zip.putNextEntry(new ZipEntry(entry.getKey()));
                zip.write(entry.getValue());
                zip.closeEntry();
            }
        }
        return output.toByteArray();
    }
}
