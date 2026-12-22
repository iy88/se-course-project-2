package io.github.iy88.project2.material.extraction;

import static org.assertj.core.api.Assertions.assertThat;

import java.awt.Color;
import java.awt.Graphics2D;
import java.awt.image.BufferedImage;
import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.util.zip.ZipEntry;
import java.util.zip.ZipOutputStream;
import javax.imageio.ImageIO;
import org.apache.pdfbox.pdmodel.PDDocument;
import org.apache.pdfbox.pdmodel.PDPage;
import org.apache.pdfbox.pdmodel.PDPageContentStream;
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
