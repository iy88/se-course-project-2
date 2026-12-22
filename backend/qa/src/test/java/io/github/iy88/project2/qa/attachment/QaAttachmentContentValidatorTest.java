package io.github.iy88.project2.qa.attachment;

import static org.assertj.core.api.Assertions.assertThatCode;
import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import java.awt.image.BufferedImage;
import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.util.zip.ZipEntry;
import java.util.zip.ZipOutputStream;
import javax.imageio.ImageIO;
import org.junit.jupiter.api.Test;

class QaAttachmentContentValidatorTest {
    private final QaAttachmentContentValidator validator = new QaAttachmentContentValidator(null);

    @Test
    void acceptsWellFormedBoundedPdfAndEnforcesPageLimit() {
        byte[] pdf = rawPdf(2);
        QaAttachmentLimits limits = new QaAttachmentLimits(2, 4, 16, 16, 32, 2);

        assertThatCode(() -> validator.validate("application/pdf", pdf, limits)).doesNotThrowAnyException();
        assertThatThrownBy(() -> validator.validate("application/pdf", rawPdf(3), limits))
                .isInstanceOfSatisfying(QaAttachmentFailure.class,
                        failure -> assertThat(failure.code()).isEqualTo("UPLOAD_MISMATCH"));
        assertThatThrownBy(() -> validator.validate("application/pdf",
                "%PDF-1.7\n1 0 obj<</Encrypt>>".getBytes(StandardCharsets.US_ASCII), limits))
                .isInstanceOf(QaAttachmentFailure.class);
        assertThatThrownBy(() -> validator.validate("application/pdf", "not a pdf".getBytes(StandardCharsets.UTF_8),
                limits)).isInstanceOf(QaAttachmentFailure.class);
    }

    @Test
    void usesInjectedPdfInspectorWithoutExtractingText() {
        QaAttachmentPdfInspector inspector = content -> {
            if (content.length < 5) {
                throw new QaAttachmentPdfInspector.InvalidPdfException("corrupt");
            }
            return 4;
        };
        QaAttachmentContentValidator inspected = new QaAttachmentContentValidator(inspector);
        QaAttachmentLimits limits = new QaAttachmentLimits(3, 4, 16, 16, 32, 2);

        assertThatThrownBy(() -> inspected.validate("application/pdf", rawPdf(1), limits))
                .isInstanceOf(QaAttachmentFailure.class);
        assertThatCode(() -> inspected.validate("application/pdf",
                rawPdf(5), new QaAttachmentLimits(4, 4, 16, 16, 32, 2))).doesNotThrowAnyException();
    }

    @Test
    void validatesImageFormatAndPixelBoundsWithoutFullDecode() throws Exception {
        byte[] png = image("png", 3, 2);
        byte[] jpeg = image("jpeg", 3, 2);
        QaAttachmentLimits limits = new QaAttachmentLimits(2, 4, 16, 16, 32, 2);

        assertThatCode(() -> validator.validate("image/png", png, limits)).doesNotThrowAnyException();
        assertThatCode(() -> validator.validate("image/jpeg", jpeg, limits)).doesNotThrowAnyException();
        assertThatThrownBy(() -> validator.validate("image/jpeg", png, limits))
                .isInstanceOf(QaAttachmentFailure.class);
        assertThatThrownBy(() -> validator.validate("image/png", image("png", 5, 1),
                new QaAttachmentLimits(2, 4, 16, 16, 32, 2))).isInstanceOf(QaAttachmentFailure.class);
        assertThatThrownBy(() -> validator.validate("image/png", png,
                new QaAttachmentLimits(2, 4, 5, 16, 32, 2))).isInstanceOf(QaAttachmentFailure.class);
        assertThatThrownBy(() -> validator.validate("image/png", "not an image".getBytes(StandardCharsets.UTF_8),
                limits)).isInstanceOf(QaAttachmentFailure.class);
    }

    @Test
    void validatesOfficeContainersMarkerAndArchiveBounds() throws Exception {
        byte[] docx = zip("word/document.xml", "<w:document/>");
        QaAttachmentLimits limits = new QaAttachmentLimits(2, 4, 16, 64, 128, 4);
        String docxType = "application/vnd.openxmlformats-officedocument.wordprocessingml.document";

        assertThatCode(() -> validator.validate(docxType, docx, limits)).doesNotThrowAnyException();
        assertThatThrownBy(() -> validator.validate(docxType, zip("word/other.xml", "x"), limits))
                .isInstanceOf(QaAttachmentFailure.class);
        assertThatThrownBy(() -> validator.validate(docxType, zip("word/document.xml", "x".repeat(65)), limits))
                .isInstanceOf(QaAttachmentFailure.class);
        assertThatThrownBy(() -> validator.validate(docxType, zipMany(5, "word/document.xml"), limits))
                .isInstanceOf(QaAttachmentFailure.class);
        assertThatThrownBy(() -> validator.validate(docxType, zip("../word/document.xml", "x"), limits))
                .isInstanceOf(QaAttachmentFailure.class);
        assertThatThrownBy(() -> validator.validate(docxType, "not a zip".getBytes(StandardCharsets.UTF_8),
                limits)).isInstanceOf(QaAttachmentFailure.class);
    }

    @Test
    void validatesStrictUtf8TextAndRejectsNulBytes() {
        QaAttachmentLimits limits = QaAttachmentLimits.defaults();

        assertThatCode(() -> validator.validate("text/plain", "hello\r\n世界".getBytes(StandardCharsets.UTF_8),
                limits)).doesNotThrowAnyException();
        assertThatThrownBy(() -> validator.validate("text/plain", new byte[] {'a', 0, 'b'}, limits))
                .isInstanceOf(QaAttachmentFailure.class);
        assertThatThrownBy(() -> validator.validate("text/plain", new byte[] {(byte) 0xff, (byte) 0xfe}, limits))
                .isInstanceOf(QaAttachmentFailure.class);
    }

    private static byte[] rawPdf(int pages) {
        StringBuilder text = new StringBuilder("%PDF-1.4\n");
        for (int page = 1; page <= pages; page++) {
            text.append(page).append(" 0 obj<</Type /Page /Parent 1 0 R>>endobj\n");
        }
        text.append("%%EOF\n");
        return text.toString().getBytes(StandardCharsets.US_ASCII);
    }

    private static byte[] image(String format, int width, int height) throws IOException {
        BufferedImage image = new BufferedImage(width, height, BufferedImage.TYPE_INT_RGB);
        ByteArrayOutputStream output = new ByteArrayOutputStream();
        ImageIO.write(image, format, output);
        return output.toByteArray();
    }

    private static byte[] zip(String name, String content) throws IOException {
        ByteArrayOutputStream output = new ByteArrayOutputStream();
        try (ZipOutputStream zip = new ZipOutputStream(output, StandardCharsets.UTF_8)) {
            zip.putNextEntry(new ZipEntry(name));
            zip.write(content.getBytes(StandardCharsets.UTF_8));
            zip.closeEntry();
        }
        return output.toByteArray();
    }

    private static byte[] zipMany(int entries, String marker) throws IOException {
        ByteArrayOutputStream output = new ByteArrayOutputStream();
        try (ZipOutputStream zip = new ZipOutputStream(output, StandardCharsets.UTF_8)) {
            for (int index = 0; index < entries; index++) {
                zip.putNextEntry(new ZipEntry(index == 0 ? marker : "word/extra" + index + ".xml"));
                zip.write('x');
                zip.closeEntry();
            }
        }
        return output.toByteArray();
    }
}
