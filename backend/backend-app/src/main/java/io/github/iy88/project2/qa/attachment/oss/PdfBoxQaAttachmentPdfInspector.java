package io.github.iy88.project2.qa.attachment.oss;

import io.github.iy88.project2.qa.attachment.QaAttachmentPdfInspector;
import java.io.IOException;
import org.apache.pdfbox.Loader;
import org.apache.pdfbox.pdmodel.PDDocument;
import org.apache.pdfbox.pdmodel.encryption.InvalidPasswordException;

/** PDFBox page-count adapter used at confirmation without extracting full document text. */
public final class PdfBoxQaAttachmentPdfInspector implements QaAttachmentPdfInspector {
    @Override
    public int pageCount(byte[] content) throws InvalidPdfException {
        if (content == null || content.length == 0) {
            throw new InvalidPdfException("empty");
        }
        try (PDDocument document = Loader.loadPDF(content)) {
            if (document.isEncrypted()) {
                throw new InvalidPdfException("encrypted");
            }
            return document.getNumberOfPages();
        } catch (InvalidPasswordException failure) {
            throw new InvalidPdfException("encrypted", failure);
        } catch (IOException | RuntimeException failure) {
            throw new InvalidPdfException("corrupt", failure);
        }
    }
}
