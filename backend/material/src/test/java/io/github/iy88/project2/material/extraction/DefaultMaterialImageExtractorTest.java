package io.github.iy88.project2.material.extraction;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import io.github.iy88.project2.contracts.course.ContentExtractionException;
import java.awt.Color;
import java.awt.Graphics2D;
import java.awt.image.BufferedImage;
import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.util.zip.ZipEntry;
import java.util.zip.ZipOutputStream;
import javax.imageio.ImageIO;
import org.apache.pdfbox.cos.COSName;
import org.apache.pdfbox.pdmodel.PDDocument;
import org.apache.pdfbox.pdmodel.PDFormContentStream;
import org.apache.pdfbox.pdmodel.PDPage;
import org.apache.pdfbox.pdmodel.PDPageContentStream;
import org.apache.pdfbox.pdmodel.PDResources;
import org.apache.pdfbox.pdmodel.common.PDRectangle;
import org.apache.pdfbox.pdmodel.common.PDStream;
import org.apache.pdfbox.pdmodel.graphics.form.PDFormXObject;
import org.apache.pdfbox.pdmodel.graphics.image.PDImageXObject;
import org.junit.jupiter.api.Test;

class DefaultMaterialImageExtractorTest {
    private final DefaultMaterialImageExtractor extractor = new DefaultMaterialImageExtractor();

    @Test
    void extractsOfficeMediaAndReportsExactLocator() throws Exception {
        byte[] png = png();
        byte[] docx = zipWith("word/media/image1.png", png);

        var result = extractor.extract("notes.docx",
                "application/vnd.openxmlformats-officedocument.wordprocessingml.document", docx);

        assertThat(result.images()).singleElement().satisfies(image -> {
            assertThat(image.unitType()).isEqualTo("FILE_NAME");
            assertThat(image.unitRef()).isEqualTo("media=word/media/image1.png");
            assertThat(image.mediaType()).isEqualTo("image/png");
            assertThat(image.content()).isEqualTo(png);
            assertThat(image.checksum()).hasSize(64);
        });
    }

    @Test
    void extractsPdfEmbeddedImageWithPageLocator() throws Exception {
        byte[] png = png();
        byte[] pdf;
        try (PDDocument document = new PDDocument()) {
            PDPage page = new PDPage();
            document.addPage(page);
            PDImageXObject image = PDImageXObject.createFromByteArray(document, png, "image.png");
            try (PDPageContentStream content = new PDPageContentStream(document, page)) {
                content.drawImage(image, 20, 20, 32, 32);
            }
            ByteArrayOutputStream output = new ByteArrayOutputStream();
            document.save(output);
            pdf = output.toByteArray();
        }

        var result = extractor.extract("slides.pdf", "application/pdf", pdf);

        assertThat(result.images()).singleElement().satisfies(image -> {
            assertThat(image.unitType()).isEqualTo("PAGE");
            assertThat(image.unitRef()).isEqualTo("p=1");
            assertThat(image.mediaType()).isEqualTo("image/png");
            assertThat(image.imageOrdinal()).isEqualTo(1);
        });
    }

    @Test
    void rendersAPageWithoutTextOrEmbeddedImagesAsPageImage() throws Exception {
        byte[] pdf;
        try (PDDocument document = new PDDocument()) {
            PDPage page = new PDPage();
            document.addPage(page);
            try (PDPageContentStream content = new PDPageContentStream(document, page)) {
                content.setNonStrokingColor(Color.BLUE);
                content.addRect(50, 50, 200, 120);
                content.fill();
            }
            ByteArrayOutputStream output = new ByteArrayOutputStream();
            document.save(output);
            pdf = output.toByteArray();
        }

        var result = extractor.extract("vector.pdf", "application/pdf", pdf);

        assertThat(result.images()).singleElement().satisfies(image -> {
            assertThat(image.unitType()).isEqualTo("PAGE");
            assertThat(image.unitRef()).isEqualTo("p=1");
            assertThat(image.content().length).isGreaterThan(0);
        });
    }

    @Test
    void stopsBeforeDecodingTheFirstExcessScanAndNeverReturnsAPartialManifest() throws IOException {
        byte[] scans = scannedPdf(120, 33);
        var adapter = new MaterialContentImageExtractorAdapter(extractor);
        assertThatThrownBy(() -> adapter.extract("scans.pdf", "application/pdf", scans))
                .isInstanceOfSatisfying(ContentExtractionException.class, error -> {
                    assertThat(error.retryable()).isFalse();
                    assertThat(error).hasMessage("PDF image budget exceeded.");
                });
    }

    @Test
    void rejectsOversizedRasterBeforeDecodingAndHonorsAccumulatedPixels() throws IOException {
        byte[] huge = scannedPdf(1, 1);
        assertThatThrownBy(() -> extractor.extract("large.pdf", "application/pdf", huge))
                .isInstanceOf(PermanentExtractionException.class).hasMessageContaining("pixel budget");
        var reader = new PdfPageReader();
        for (int i = 0; i < 8; i++) {
            reader.reservePixels(4000, 4000);
        }
        assertThatThrownBy(() -> reader.reservePixels(1, 1)).isInstanceOf(PermanentExtractionException.class);
    }

    @Test
    void fallbackChecksFormRasterBeforeDecodingEvenOnSmallPages() throws IOException {
        try (var doc = new PDDocument()) {
            var form = new PDFormXObject(doc);
            form.setResources(new PDResources());
            form.setBBox(new PDRectangle(40, 40));
            var image = PDImageXObject.createFromByteArray(doc, png(), "nested.png");
            image.setWidth(5000);
            image.setHeight(5000);
            try (var stream = new PDFormContentStream(form)) {
                stream.drawImage(image, 0, 0, 32, 32);
            }
            var page = new PDPage(new PDRectangle(64, 64));
            doc.addPage(page);
            try (var stream = new PDPageContentStream(doc, page)) {
                stream.drawForm(form);
            }
            assertPixelLimit(doc);
        }
    }

    @Test
    void fallbackRejectsInlineDimensionsBeforeDecodingFilters() throws IOException {
        try (var doc = new PDDocument()) {
            var page = new PDPage();
            doc.addPage(page);
            var contents = new PDStream(doc);
            try (var out = contents.createOutputStream()) {
                out.write("BI /W 5000 /H 5000 /BPC 8 /CS /G ID abc EI\n".getBytes(StandardCharsets.US_ASCII));
            }
            page.setContents(contents);
            assertPixelLimit(doc);
        }
    }

    @Test
    void embeddedSoftMaskAlsoConsumesPixelBudget() throws IOException {
        try (var doc = new PDDocument()) {
            var page = new PDPage();
            doc.addPage(page);
            var mask = PDImageXObject.createFromByteArray(doc, png(), "mask.png");
            mask.setWidth(5000);
            mask.setHeight(5000);
            var image = PDImageXObject.createFromByteArray(doc, png(), "image.png");
            image.getCOSObject().setItem(COSName.SMASK, mask);
            try (var stream = new PDPageContentStream(doc, page)) {
                stream.drawImage(image, 0, 0, 32, 32);
            }
            assertPixelLimit(doc);
        }
    }

    private void assertPixelLimit(PDDocument doc) throws IOException {
        var output = new ByteArrayOutputStream();
        doc.save(output);
        byte[] pdf = output.toByteArray();
        assertThatThrownBy(() -> extractor.extract("image.pdf", "application/pdf", pdf))
                .isInstanceOf(PermanentExtractionException.class).hasMessageContaining("pixel budget");
    }

    @Test
    void unreadableImageDoesNotDiscardLaterPages() throws IOException {
        try (var doc = new PDDocument()) {
            for (int i = 0; i < 2; i++) {
                var page = new PDPage();
                doc.addPage(page);
                var image = PDImageXObject.createFromByteArray(doc, png(), "image.png");
                if (i == 0) {
                    image.getCOSObject().setName(COSName.FILTER, "UnsupportedFilter");
                }
                try (var stream = new PDPageContentStream(doc, page)) {
                    stream.drawImage(image, 0, 0, 32, 32);
                }
            }
            var output = new ByteArrayOutputStream();
            doc.save(output);
            assertThat(extractor.extract("image.pdf", "application/pdf", output.toByteArray()).images())
                    .singleElement().satisfies(image -> assertThat(image.unitRef()).isEqualTo("p=2"));
        }
    }

    private static byte[] scannedPdf(int count, int oversized) throws IOException {
        try (var doc = new PDDocument()) {
            byte[] bytes = png();
            for (int i = 1; i <= count; i++) {
                PDPage page = new PDPage();
                doc.addPage(page);
                var image = PDImageXObject.createFromByteArray(doc, bytes, "scan.png");
                if (i == oversized) {
                    image.setWidth(100_000);
                    image.setHeight(100_000);
                }
                try (var stream = new PDPageContentStream(doc, page)) {
                    stream.drawImage(image, 20, 20, 32, 32);
                }
            }
            var result = new ByteArrayOutputStream();
            doc.save(result);
            return result.toByteArray();
        }
    }

    @Test
    void skipsUnsupportedOfficeMediaAndDirectImageOriginals() throws Exception {
        byte[] svg = "<svg xmlns=\"http://www.w3.org/2000/svg\"></svg>".getBytes();
        assertThat(extractor.extract("slides.pptx",
                "application/vnd.openxmlformats-officedocument.presentationml.presentation",
                zipWith("ppt/media/image1.svg", svg)).images()).isEmpty();
        assertThat(extractor.extract("photo.png", "image/png", png()).images()).isEmpty();
    }

    private static byte[] zipWith(String name, byte[] content) throws IOException {
        ByteArrayOutputStream output = new ByteArrayOutputStream();
        try (ZipOutputStream zip = new ZipOutputStream(output)) {
            zip.putNextEntry(new ZipEntry(name));
            zip.write(content);
            zip.closeEntry();
        }
        return output.toByteArray();
    }

    private static byte[] png() throws IOException {
        BufferedImage image = new BufferedImage(4, 4, BufferedImage.TYPE_INT_RGB);
        Graphics2D graphics = image.createGraphics();
        graphics.setColor(Color.RED);
        graphics.fillRect(0, 0, 4, 4);
        graphics.dispose();
        ByteArrayOutputStream output = new ByteArrayOutputStream();
        ImageIO.write(image, "png", output);
        return output.toByteArray();
    }
}
