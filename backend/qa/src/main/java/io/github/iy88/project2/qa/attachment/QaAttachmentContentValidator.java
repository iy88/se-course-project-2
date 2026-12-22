package io.github.iy88.project2.qa.attachment;

import java.io.ByteArrayInputStream;
import java.io.IOException;
import java.nio.ByteBuffer;
import java.nio.charset.CharacterCodingException;
import java.nio.charset.CodingErrorAction;
import java.nio.charset.StandardCharsets;
import java.util.Locale;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
import java.util.zip.ZipEntry;
import java.util.zip.ZipInputStream;
import javax.imageio.ImageIO;
import javax.imageio.stream.MemoryCacheImageInputStream;

/** Verifies the actual container format and bounded parse resources of a confirmed upload. */
public final class QaAttachmentContentValidator {
    private static final int PDF_HEADER_WINDOW = 1024;
    private static final Pattern PDF_PAGE = Pattern.compile("/Type\\s*/Page(?![A-Za-z])");
    private static final Pattern PPT_SLIDE = Pattern.compile("^ppt/slides/slide\\d+\\.xml$");

    private final QaAttachmentPdfInspector pdfInspector;

    public QaAttachmentContentValidator(QaAttachmentPdfInspector pdfInspector) {
        this.pdfInspector = pdfInspector;
    }

    public void validate(String mediaType, byte[] content, QaAttachmentLimits limits) {
        if (mediaType == null || content == null || content.length == 0 || limits == null) {
            throw QaAttachmentFailure.uploadMismatch("The uploaded file type does not match.");
        }
        switch (mediaType) {
            case "application/pdf" -> validatePdf(content, limits);
            case "image/png" -> validateImage(content, "png", limits);
            case "image/jpeg" -> validateImage(content, "jpeg", limits);
            case "application/vnd.openxmlformats-officedocument.wordprocessingml.document" ->
                validateOffice(content, "docx", limits);
            case "application/vnd.openxmlformats-officedocument.presentationml.presentation" ->
                validateOffice(content, "pptx", limits);
            case "application/vnd.openxmlformats-officedocument.spreadsheetml.sheet" ->
                validateOffice(content, "xlsx", limits);
            case "text/plain", "text/markdown", "text/csv" -> validateText(content);
            default -> throw QaAttachmentFailure.uploadMismatch("The uploaded file type does not match.");
        }
    }

    private void validatePdf(byte[] content, QaAttachmentLimits limits) {
        int pages;
        if (pdfInspector != null) {
            try {
                pages = pdfInspector.pageCount(content);
            } catch (QaAttachmentPdfInspector.InvalidPdfException invalid) {
                throw QaAttachmentFailure.uploadMismatch("The uploaded PDF is invalid.");
            }
        } else {
            pages = fallbackPdfPages(content);
        }
        if (pages < 1) {
            throw QaAttachmentFailure.uploadMismatch("The uploaded PDF is invalid.");
        }
        if (pages > limits.maxPdfPages()) {
            throw QaAttachmentFailure.uploadMismatch("The uploaded PDF exceeds the page limit.");
        }
    }

    private static int fallbackPdfPages(byte[] content) {
        if (!containsAscii(content, "%PDF-", PDF_HEADER_WINDOW)) {
            throw QaAttachmentFailure.uploadMismatch("The uploaded file type does not match.");
        }
        String raw = new String(content, StandardCharsets.ISO_8859_1);
        if (raw.contains("/Encrypt")) {
            throw QaAttachmentFailure.uploadMismatch("Encrypted PDF files are not supported.");
        }
        Matcher matcher = PDF_PAGE.matcher(raw);
        int pages = 0;
        while (matcher.find()) {
            pages++;
        }
        return pages;
    }

    private static void validateImage(byte[] content, String expectedFormat, QaAttachmentLimits limits) {
        try (MemoryCacheImageInputStream input = new MemoryCacheImageInputStream(
                new ByteArrayInputStream(content))) {
            var readers = ImageIO.getImageReaders(input);
            if (!readers.hasNext()) {
                throw QaAttachmentFailure.uploadMismatch("The uploaded file type does not match.");
            }
            var reader = readers.next();
            try {
                reader.setInput(input, true, true);
                String format = reader.getFormatName() == null ? "" : reader.getFormatName().toLowerCase(Locale.ROOT);
                boolean matches = "jpeg".equals(expectedFormat)
                        ? "jpeg".equals(format) || "jpg".equals(format)
                        : expectedFormat.equals(format);
                int width = reader.getWidth(0);
                int height = reader.getHeight(0);
                if (!matches || width < 1 || height < 1 || width > limits.maxImageDimension()
                        || height > limits.maxImageDimension()
                        || (long) width * height > limits.maxImagePixels()) {
                    throw QaAttachmentFailure.uploadMismatch("The uploaded image exceeds the resource limits.");
                }
            } finally {
                reader.dispose();
            }
        } catch (QaAttachmentFailure failure) {
            throw failure;
        } catch (IOException | RuntimeException failure) {
            throw QaAttachmentFailure.uploadMismatch("The uploaded image is invalid.");
        }
    }

    private static void validateOffice(byte[] content, String kind, QaAttachmentLimits limits) {
        if (!hasZipHeader(content)) {
            throw QaAttachmentFailure.uploadMismatch("The uploaded file type does not match.");
        }
        boolean marker = false;
        int entries = 0;
        long total = 0;
        byte[] buffer = new byte[8192];
        try (ZipInputStream zip = new ZipInputStream(new ByteArrayInputStream(content), StandardCharsets.UTF_8)) {
            ZipEntry entry;
            while ((entry = zip.getNextEntry()) != null) {
                entries++;
                if (entries > limits.maxZipEntries()) {
                    throw QaAttachmentFailure.uploadMismatch("The Office archive exceeds the resource limits.");
                }
                String name = entry.getName();
                if (name == null || name.isBlank() || !safeEntryName(name)) {
                    throw QaAttachmentFailure.uploadMismatch("The Office archive is invalid.");
                }
                if (requiredMarker(kind, name)) {
                    marker = true;
                }
                long entryBytes = 0;
                int read;
                while ((read = zip.read(buffer)) >= 0) {
                    if (read == 0) {
                        continue;
                    }
                    entryBytes += read;
                    total += read;
                    if (entryBytes > limits.maxZipEntryBytes() || total > limits.maxZipTotalBytes()) {
                        throw QaAttachmentFailure.uploadMismatch("The Office archive exceeds the resource limits.");
                    }
                }
                zip.closeEntry();
            }
        } catch (QaAttachmentFailure failure) {
            throw failure;
        } catch (IOException | RuntimeException failure) {
            throw QaAttachmentFailure.uploadMismatch("The Office archive is invalid.");
        }
        if (!marker) {
            throw QaAttachmentFailure.uploadMismatch("The uploaded content type does not match.");
        }
    }

    private static boolean safeEntryName(String name) {
        if (name.startsWith("/") || name.startsWith("\\") || name.indexOf('\\') >= 0) {
            return false;
        }
        for (String segment : name.split("/")) {
            if (segment.equals("..")) {
                return false;
            }
        }
        return true;
    }

    private static boolean requiredMarker(String kind, String name) {
        return switch (kind) {
            case "docx" -> "word/document.xml".equals(name);
            case "pptx" -> "ppt/presentation.xml".equals(name) || PPT_SLIDE.matcher(name).matches();
            case "xlsx" -> "xl/workbook.xml".equals(name);
            default -> false;
        };
    }

    private static void validateText(byte[] content) {
        for (byte value : content) {
            if (value == 0) {
                throw QaAttachmentFailure.uploadMismatch("The uploaded text content is invalid.");
            }
        }
        try {
            StandardCharsets.UTF_8.newDecoder()
                    .onMalformedInput(CodingErrorAction.REPORT)
                    .onUnmappableCharacter(CodingErrorAction.REPORT)
                    .decode(ByteBuffer.wrap(content));
        } catch (CharacterCodingException invalid) {
            throw QaAttachmentFailure.uploadMismatch("The uploaded text content is invalid.");
        }
    }

    private static boolean containsAscii(byte[] content, String token, int window) {
        int limit = Math.min(content.length, window);
        byte[] needle = token.getBytes(StandardCharsets.US_ASCII);
        outer:
        for (int index = 0; index <= limit - needle.length; index++) {
            for (int offset = 0; offset < needle.length; offset++) {
                if (content[index + offset] != needle[offset]) {
                    continue outer;
                }
            }
            return true;
        }
        return false;
    }

    private static boolean hasZipHeader(byte[] content) {
        return startsWith(content, new byte[] {'P', 'K', 0x03, 0x04})
                || startsWith(content, new byte[] {'P', 'K', 0x05, 0x06})
                || startsWith(content, new byte[] {'P', 'K', 0x07, 0x08});
    }

    private static boolean startsWith(byte[] value, byte[] prefix) {
        if (value.length < prefix.length) {
            return false;
        }
        for (int index = 0; index < prefix.length; index++) {
            if (value[index] != prefix[index]) {
                return false;
            }
        }
        return true;
    }
}
