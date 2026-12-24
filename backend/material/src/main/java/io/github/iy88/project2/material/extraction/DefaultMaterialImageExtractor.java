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
import java.util.HashSet;
import java.util.HexFormat;
import java.util.List;
import java.util.Locale;
import java.util.Set;
import java.util.zip.ZipEntry;
import java.util.zip.ZipInputStream;
import javax.imageio.ImageIO;
import org.apache.pdfbox.Loader;
import org.apache.pdfbox.cos.COSName;
import org.apache.pdfbox.cos.COSStream;
import org.apache.pdfbox.pdmodel.PDDocument;
import org.apache.pdfbox.pdmodel.PDPage;
import org.apache.pdfbox.pdmodel.PDResources;
import org.apache.pdfbox.pdmodel.graphics.PDXObject;
import org.apache.pdfbox.pdmodel.graphics.image.PDImageXObject;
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
            var reader = new PdfPageReader();
            PdfImages pass = new PdfImages(reader, new BudgetedPdfRenderer(document, reader),
                    images, totalBytes, new HashSet<>());
            pass.reader().scan(document, pass::extract);
        } catch (IOException failure) {
            throw new PermanentExtractionException("Unable to extract PDF images.");
        }
    }

    private record PdfImages(PdfPageReader reader, BudgetedPdfRenderer renderer, List<ExtractedImage> images,
            int[] totalBytes, Set<COSStream> seen) {
        void extract(PDPage page, int number) throws IOException {
            reader.check();
            if (embedded(page.getResources(), number) || !reader.text(page).isEmpty()) {
                return;
            }
            requireCapacity();
            var box = page.getCropBox();
            reader.reservePixels((long) Math.ceil(box.getWidth() * 96d / 72),
                    (long) Math.ceil(box.getHeight() * 96d / 72));
            try {
                store(renderer.renderImageWithDPI(number - 1, 96), number, 1);
            } catch (IOException failure) {
                warn(number, failure);
            }
        }

        private void warn(int number, IOException failure) {
            reader.check();
            LOG.warn("Skipped unreadable PDF image on page {} ({})", number, failure.getClass().getSimpleName());
        }

        private boolean embedded(PDResources resources, int number) {
            if (resources == null) {
                return false;
            }
            int ordinal = 0;
            boolean present = false;
            for (COSName name : resources.getXObjectNames()) {
                reader.check();
                try {
                    PDXObject object = resources.getXObject(name);
                    if (object instanceof PDImageXObject image) {
                        present = true;
                        if (seen.add(image.getCOSObject())) {
                            requireCapacity();
                            renderer.reserveImage(image);
                            store(image.getImage(), number, ++ordinal);
                        }
                    }
                } catch (IOException failure) {
                    present = true;
                    warn(number, failure);
                }
            }
            return present;
        }

        private void requireCapacity() {
            reader.check();
            if (images.size() >= MAX_IMAGES || totalBytes[0] >= MAX_TOTAL_BYTES) {
                throw new PermanentExtractionException("PDF image budget exceeded.");
            }
        }

        private void store(BufferedImage image, int number, int ordinal) throws IOException {
            reader.check();
            byte[] bytes = png(image);
            reader.check();
            if (bytes.length > Math.min(MAX_IMAGE_BYTES, MAX_TOTAL_BYTES - totalBytes[0])) {
                throw new PermanentExtractionException("PDF image byte budget exceeded.");
            }
            add(images, totalBytes, "PAGE", "p=" + number, ordinal, "image/png", bytes);
        }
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
