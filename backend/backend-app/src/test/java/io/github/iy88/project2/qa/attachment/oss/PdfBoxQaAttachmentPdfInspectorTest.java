package io.github.iy88.project2.qa.attachment.oss;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatCode;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import io.github.iy88.project2.qa.attachment.QaAttachmentContentValidator;
import io.github.iy88.project2.qa.attachment.QaAttachmentFailure;
import io.github.iy88.project2.qa.attachment.QaAttachmentLimits;
import io.github.iy88.project2.qa.attachment.QaAttachmentPdfInspector;
import java.io.ByteArrayOutputStream;
import org.apache.pdfbox.pdmodel.PDDocument;
import org.apache.pdfbox.pdmodel.PDPage;
import org.junit.jupiter.api.Test;

class PdfBoxQaAttachmentPdfInspectorTest {
    private final PdfBoxQaAttachmentPdfInspector inspector = new PdfBoxQaAttachmentPdfInspector();

    @Test
    void countsPagesAndRejectsCorruptContent() throws Exception {
        byte[] pdf = pdf(2);

        assertThat(inspector.pageCount(pdf)).isEqualTo(2);
        assertThatThrownBy(() -> inspector.pageCount("not a pdf".getBytes()))
                .isInstanceOf(QaAttachmentPdfInspector.InvalidPdfException.class);
    }

    @Test
    void acceptsLongPdfsAndRejectsMalformedContent() throws Exception {
        QaAttachmentContentValidator validator = new QaAttachmentContentValidator(inspector);
        QaAttachmentLimits limits = QaAttachmentLimits.defaults();
        byte[] courseSlides = pdf(120);

        assertThat(inspector.pageCount(courseSlides)).isEqualTo(120);
        assertThatCode(() -> validator.validate("application/pdf", courseSlides, limits)).doesNotThrowAnyException();
        assertThatThrownBy(() -> validator.validate("application/pdf", new byte[] {1}, limits))
                .isInstanceOfSatisfying(QaAttachmentFailure.class,
                        failure -> assertThat(failure.code()).isEqualTo("UPLOAD_MISMATCH"));
    }

    private static byte[] pdf(int pages) throws Exception {
        try (PDDocument document = new PDDocument()) {
            for (int index = 0; index < pages; index++) {
                document.addPage(new PDPage());
            }
            ByteArrayOutputStream output = new ByteArrayOutputStream();
            document.save(output);
            return output.toByteArray();
        }
    }
}
