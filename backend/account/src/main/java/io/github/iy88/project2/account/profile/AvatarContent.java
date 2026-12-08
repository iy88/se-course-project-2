package io.github.iy88.project2.account.profile;

import io.github.iy88.project2.account.kernel.AccountLifecycleFailure;

import java.awt.image.BufferedImage;
import java.io.ByteArrayInputStream;
import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.util.HexFormat;
import java.util.Locale;
import java.util.Map;

import javax.imageio.ImageIO;
import javax.imageio.stream.MemoryCacheImageInputStream;

final class AvatarContent {
    private static final int MAX_DIMENSION = 4096;
    private static final Map<String, String> FORMATS =
            Map.of("image/png", "png", "image/jpeg", "jpeg", "image/webp", "webp");

    private AvatarContent() {}

    static byte[] normalize(byte[] bytes, String mediaType, int size, String checksum) {
        if (bytes.length != size || !MessageDigest.isEqual(sha256(bytes), HexFormat.of().parseHex(checksum))) {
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
                if (!reader.getFormatName().toLowerCase(Locale.ROOT).equals(FORMATS.get(mediaType))
                        || exceeds(reader.getWidth(0)) || exceeds(reader.getHeight(0))) {
                    throw invalid();
                }
                return png(reader.read(0));
            } finally {
                reader.dispose();
            }
        } catch (IOException | IllegalArgumentException corrupt) {
            throw invalid();
        }
    }

    private static boolean exceeds(int dimension) {
        return dimension < 1 || dimension > MAX_DIMENSION;
    }

    private static byte[] png(BufferedImage image) throws IOException {
        var output = new ByteArrayOutputStream();
        if (!ImageIO.write(image, "png", output)) {
            throw new IOException("PNG writer is unavailable");
        }
        return output.toByteArray();
    }

    private static byte[] sha256(byte[] bytes) {
        try {
            return MessageDigest.getInstance("SHA-256").digest(bytes);
        } catch (NoSuchAlgorithmException unavailable) {
            throw new IllegalStateException("SHA-256 is unavailable", unavailable);
        }
    }

    private static AccountLifecycleFailure invalid() {
        return new AccountLifecycleFailure(422, "INPUT_INVALID", "Upload a valid PNG, JPEG or WebP image.");
    }
}
