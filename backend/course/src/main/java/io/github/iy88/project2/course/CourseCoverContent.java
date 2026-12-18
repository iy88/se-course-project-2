package io.github.iy88.project2.course;

import java.io.ByteArrayInputStream;
import java.io.IOException;
import java.util.Locale;
import java.util.Set;
import javax.imageio.ImageIO;
import javax.imageio.stream.MemoryCacheImageInputStream;

/** Validates the small JPG/PNG payload accepted for a course cover. */
final class CourseCoverContent {
    static final int MAX_BYTES = 5 * 1024 * 1024;
    private static final int MAX_DIMENSION = 4096;
    private static final long MAX_PIXELS = 16_000_000L;
    private static final Set<String> MEDIA_TYPES = Set.of("image/jpeg", "image/png");

    private CourseCoverContent() { }

    static boolean supportsMediaType(String mediaType) {
        return mediaType != null && MEDIA_TYPES.contains(mediaType);
    }

    static String validate(byte[] bytes, String expectedMediaType) {
        if (bytes == null || bytes.length < 1 || bytes.length > MAX_BYTES
                || !supportsMediaType(expectedMediaType)) {
            throw invalid();
        }
        try (var input = new MemoryCacheImageInputStream(new ByteArrayInputStream(bytes))) {
            var readers = ImageIO.getImageReaders(input);
            if (!readers.hasNext()) {
                throw invalid();
            }
            var reader = readers.next();
            try {
                reader.setInput(input, true, true);
                String actual = mediaType(reader.getFormatName());
                int width = reader.getWidth(0);
                int height = reader.getHeight(0);
                if (!expectedMediaType.equals(actual) || width < 1 || height < 1
                        || width > MAX_DIMENSION || height > MAX_DIMENSION
                        || (long) width * height > MAX_PIXELS) {
                    throw invalid();
                }
                return actual;
            } finally {
                reader.dispose();
            }
        } catch (CourseFailure failure) {
            throw failure;
        } catch (IOException | RuntimeException failure) {
            throw invalid();
        }
    }

    private static String mediaType(String format) {
        return switch (format.toLowerCase(Locale.ROOT)) {
            case "png" -> "image/png";
            case "jpeg", "jpg" -> "image/jpeg";
            default -> "";
        };
    }

    private static CourseFailure invalid() {
        return CourseFailure.invalidInput("INVALID_COVER_IMAGE", "Upload a valid JPG or PNG cover image.");
    }
}
