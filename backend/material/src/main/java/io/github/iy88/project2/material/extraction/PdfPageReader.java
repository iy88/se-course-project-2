package io.github.iy88.project2.material.extraction;

import io.github.iy88.project2.core.async.runtime.GuardedWork;
import io.github.iy88.project2.core.async.runtime.WorkLease;
import java.io.IOException;
import java.io.StringWriter;
import java.io.Writer;
import java.time.Duration;
import java.util.List;
import java.util.concurrent.CancellationException;
import org.apache.pdfbox.contentstream.operator.Operator;
import org.apache.pdfbox.cos.COSBase;
import org.apache.pdfbox.pdmodel.PDDocument;
import org.apache.pdfbox.pdmodel.PDPage;
import org.apache.pdfbox.text.PDFTextStripper;
import org.apache.pdfbox.text.TextPosition;

/** A single pass over the caller's page iterator. Limits are on expanded work, not page count. */
final class PdfPageReader extends PDFTextStripper {
    private static final long MAX_NANOS = Duration.ofMinutes(2).toNanos();
    private static final int MAX_PAGE_CHARS = 128 * 1024;
    private static final long MAX_IMAGE_PIXELS = 16_000_000L;
    private final long started = System.nanoTime();
    private long remainingPixels = 128_000_000L;
    private int remainingChars;
    private int pageChars;

    private int remainingOperators = 8_000_000;
    private PageHandler handler;

    PdfPageReader() {
        this(4 * 1024 * 1024);
    }

    PdfPageReader(int maxChars) {
        remainingChars = maxChars;
    }

    @FunctionalInterface
    interface PageHandler {
        void accept(PDPage page, int number) throws IOException;
    }

    void scan(PDDocument source, PageHandler handler) throws IOException {
        check();
        this.handler = handler;
        writeText(source, Writer.nullWriter());
        check();
    }

    @Override
    public void processPage(PDPage page) throws IOException {
        check();
        handler.accept(page, getCurrentPageNo());
        WorkLease.progressCurrent();
    }

    @Override
    protected void processOperator(Operator operator, List<COSBase> operands) throws IOException {
        chargeOperator();
        super.processOperator(operator, operands);
    }

    void chargeOperator() {
        check();
        if (--remainingOperators < 0) {
            throw new PermanentExtractionException("PDF operator budget exceeded.");
        }
    }

    void check() {
        GuardedWork.checkCurrent();
        WorkLease.checkCurrent();
        if (Thread.currentThread().isInterrupted()) {
            throw new CancellationException("PDF extraction interrupted.");
        }
        if (System.nanoTime() - started >= MAX_NANOS) {
            throw new PermanentExtractionException("PDF extraction time budget exceeded.");
        }
    }

    void reservePixels(long width, long height) {
        check();
        if (width < 1 || height < 1 || width > Math.min(remainingPixels, MAX_IMAGE_PIXELS) / height) {
            throw new PermanentExtractionException("PDF image pixel budget exceeded.");
        }
        remainingPixels -= width * height;
    }

    String text(PDPage page) throws IOException {
        check();
        pageChars = 0;
        StringWriter buffer = new StringWriter();
        output = buffer;
        super.processPage(page);
        check();
        int charge = Math.max(pageChars, buffer.getBuffer().length());
        if (charge > remainingChars || charge > MAX_PAGE_CHARS) {
            throw new PermanentExtractionException("PDF text expansion budget exceeded.");
        }
        remainingChars -= charge;
        return buffer.toString().trim();
    }

    @Override
    protected void processTextPosition(TextPosition position) {
        check();
        pageChars += Math.max(1, position.getUnicode().length());
        if (pageChars > MAX_PAGE_CHARS || pageChars > remainingChars) {
            throw new PermanentExtractionException("PDF text expansion budget exceeded.");
        }
        super.processTextPosition(position);
    }
}
