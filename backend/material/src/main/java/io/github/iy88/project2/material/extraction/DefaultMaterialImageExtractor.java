package io.github.iy88.project2.material.extraction;

import java.awt.image.BufferedImage;
import java.io.ByteArrayInputStream;
import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.util.ArrayList;
import java.util.HexFormat;
import java.util.List;
import java.util.Locale;
import java.util.zip.ZipEntry;
import java.util.zip.ZipInputStream;
import javax.imageio.ImageIO;
import org.apache.pdfbox.Loader;
import org.apache.pdfbox.cos.COSName;
import org.apache.pdfbox.pdmodel.PDDocument;
import org.apache.pdfbox.pdmodel.PDPage;
import org.apache.pdfbox.pdmodel.PDResources;
import org.apache.pdfbox.pdmodel.graphics.PDXObject;
import org.apache.pdfbox.pdmodel.graphics.image.PDImageXObject;
import org.apache.pdfbox.rendering.PDFRenderer;
import org.apache.pdfbox.text.PDFTextStripper;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.stereotype.Component;

/** Minimal PDF/Office image extraction with bounded counts and bytes. */
@Component
public class DefaultMaterialImageExtractor implements MaterialImageExtractor {
    private static final Logger LOG = LoggerFactory.getLogger(DefaultMaterialImageExtractor.class);
    private static final int MAX_IMAGES = 32;
    private static final int MAX_IMAGE_BYTES = 10 * 1024 * 1024;
    private static final int MAX_TOTAL_BYTES = 32 * 1024 * 1024;

    @Override
    public Result extract(String fileName, String mediaType, byte[] content) {
        if (content == null || content.length < 4) {
            return new Result(List.of());
        }
        List<ExtractedImage> images = new ArrayList<>();
        int[] totalBytes = {0};
        if (hasPdfHeader(content)) {
            extractPdf(content, images, totalBytes);
        } else if (hasZipHeader(content)) {
            extractOfficeImages(content, images, totalBytes);
        }
        return new Result(images);
    }

    private void extractPdf(byte[] content, List<ExtractedImage> images, int[] totalBytes) {
        try (PDDocument document = Loader.loadPDF(content)) {
            PDFRenderer renderer = new PDFRenderer(document);
            int pageNumber = 0;
            for (PDPage page : document.getPages()) {
                pageNumber++;
                extractPdfPage(document, page, renderer, pageNumber, images, totalBytes);
            }
        } catch (IOException | RuntimeException failure) {
            LOG.debug("PDF image extraction stopped ({})", failure.getClass().getSimpleName());
        }
    }

    private void extractPdfPage(PDDocument document, PDPage page, PDFRenderer renderer, int pageNumber,
            List<ExtractedImage> images, int[] totalBytes) {
        int found = addEmbeddedPdfImages(page.getResources(), pageNumber, images, totalBytes);
        if (found > 0 || hasTextQuietly(document, pageNumber) || !hasContent(page)) {
            return;
        }
        try {
            BufferedImage rendered = renderer.renderImageWithDPI(pageNumber - 1, 96);
            add(images, totalBytes, "PAGE", "p=" + pageNumber, 1, "image/png", png(rendered));
        } catch (IOException | RuntimeException failure) {
            LOG.debug("Skipping unrenderable PDF page ({})", failure.getClass().getSimpleName());
        }
    }

    private int addEmbeddedPdfImages(PDResources resources, int pageNumber, List<ExtractedImage> images,
            int[] totalBytes) {
        if (resources == null) {
            return 0;
        }
        int added = 0;
        for (COSName name : resources.getXObjectNames()) {
            byte[] png = embeddedImagePng(resources, name);
            if (png == null) {
                continue;
            }
            add(images, totalBytes, "PAGE", "p=" + pageNumber, added + 1, "image/png", png);
            added++;
        }
        return added;
    }

    private byte[] embeddedImagePng(PDResources resources, COSName name) {
        try {
            PDXObject object = resources.getXObject(name);
            if (!(object instanceof PDImageXObject image) || image.getImage() == null) {
                return null;
            }
            return png(image.getImage());
        } catch (IOException | RuntimeException failure) {
            LOG.debug("Skipping PDF image object ({})", failure.getClass().getSimpleName());
            return null;
        }
    }

    private boolean hasTextQuietly(PDDocument document, int pageNumber) {
        try {
            return hasText(document, pageNumber);
        } catch (IOException failure) {
            return false;
        }
    }

    private static boolean hasText(PDDocument document, int pageNumber) throws IOException {
        PDFTextStripper stripper = new PDFTextStripper();
        stripper.setStartPage(pageNumber);
        stripper.setEndPage(pageNumber);
        String text = stripper.getText(document);
        return text != null && !text.isBlank();
    }

    private static boolean hasContent(PDPage page) {
        return page.getContentStreams().hasNext();
    }

    private void extractOfficeImages(byte[] content, List<ExtractedImage> images, int[] totalBytes) {
        try (ZipInputStream zip = new ZipInputStream(new ByteArrayInputStream(content))) {
            ZipEntry entry;
            while ((entry = zip.getNextEntry()) != null) {
                String name = entry.getName();
                if (!isOfficeMedia(name) || name.contains("..")) {
                    continue;
                }
                String mediaType = mediaType(name);
                if (mediaType == null) {
                    continue;
                }
                byte[] bytes = readBounded(zip, MAX_IMAGE_BYTES);
                if (bytes == null) {
                    continue;
                }
                add(images, totalBytes, "FILE_NAME", "media=" + name, 1, mediaType, bytes);
            }
        } catch (IOException | RuntimeException failure) {
            LOG.debug("Office image extraction stopped ({})", failure.getClass().getSimpleName());
        }
    }

    private static boolean isOfficeMedia(String name) {
        return name.startsWith("word/media/") || name.startsWith("ppt/media/")
                || name.startsWith("xl/media/");
    }

    private static String mediaType(String name) {
        String lower = name.toLowerCase(Locale.ROOT);
        if (lower.endsWith(".png")) {
            return "image/png";
        }
        if (lower.endsWith(".jpg") || lower.endsWith(".jpeg")) {
            return "image/jpeg";
        }
        return null;
    }

    private static byte[] readBounded(InputStream input, int maxBytes) throws IOException {
        ByteArrayOutputStream output = new ByteArrayOutputStream();
        byte[] buffer = new byte[8192];
        int read;
        while ((read = input.read(buffer)) >= 0) {
            if (read == 0) {
                continue;
            }
            if (output.size() + read > maxBytes) {
                return null;
            }
            output.write(buffer, 0, read);
        }
        return output.toByteArray();
    }

    private static void add(List<ExtractedImage> images, int[] totalBytes, String unitType, String unitRef,
            int imageOrdinal, String mediaType, byte[] bytes) {
        if (bytes.length == 0 || images.size() >= MAX_IMAGES || bytes.length > MAX_IMAGE_BYTES
                || totalBytes[0] + bytes.length > MAX_TOTAL_BYTES) {
            return;
        }
        totalBytes[0] += bytes.length;
        images.add(new ExtractedImage(unitType, unitRef, imageOrdinal, mediaType, bytes, checksum(bytes)));
    }

    private static byte[] png(BufferedImage image) throws IOException {
        ByteArrayOutputStream output = new ByteArrayOutputStream();
        if (!ImageIO.write(image, "png", output)) {
            throw new IOException("PNG encoding is unavailable.");
        }
        return output.toByteArray();
    }

    private static boolean hasPdfHeader(byte[] content) {
        byte[] prefix = "%PDF-".getBytes(StandardCharsets.US_ASCII);
        int window = Math.min(1024, content.length - prefix.length);
        for (int offset = 0; offset <= window; offset++) {
            boolean match = true;
            for (int index = 0; index < prefix.length; index++) {
                if (content[offset + index] != prefix[index]) {
                    match = false;
                    break;
                }
            }
            if (match) {
                return true;
            }
        }
        return false;
    }

    private static boolean hasZipHeader(byte[] content) {
        return content.length >= 4 && content[0] == 'P' && content[1] == 'K'
                && (content[2] == 3 && content[3] == 4 || content[2] == 5 && content[3] == 6
                || content[2] == 7 && content[3] == 8);
    }

    private static String checksum(byte[] value) {
        try {
            return HexFormat.of().formatHex(MessageDigest.getInstance("SHA-256").digest(value));
        } catch (NoSuchAlgorithmException missing) {
            throw new IllegalStateException("SHA-256 is unavailable.", missing);
        }
    }
}
