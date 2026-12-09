package io.github.iy88.project2.account.profile;

import io.github.iy88.project2.account.kernel.AccountLifecycleFailure;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import java.awt.image.BufferedImage;
import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.util.HexFormat;

import javax.imageio.ImageIO;
import org.junit.jupiter.api.Test;

public class AvatarContentTest {
    @Test
    void rewritesVerifiedPngAndRejectsTypeSizeAndDigestMismatch() throws IOException {
        byte[] image = samplePng();
        String digest = checksum(image);
        assertThat(AvatarContent.normalize(image, "image/png", image.length, digest)).isNotEmpty();
        assertThatThrownBy(() -> AvatarContent.normalize(image, "image/jpeg", image.length, digest))
                .isInstanceOf(AccountLifecycleFailure.class);
        assertThatThrownBy(() -> AvatarContent.normalize(image, "image/png", image.length + 1, digest))
                .isInstanceOf(AccountLifecycleFailure.class);
        assertThatThrownBy(() -> AvatarContent.normalize(image, "image/png", image.length, "0".repeat(64)))
                .isInstanceOf(AccountLifecycleFailure.class);
    }

    @Test
    void rejectsImagesWithUnsafeDimensionsBeforePixelDecoding() throws IOException {
        var output = new ByteArrayOutputStream();
        ImageIO.write(new BufferedImage(4097, 1, BufferedImage.TYPE_INT_ARGB), "png", output);
        byte[] image = output.toByteArray();
        assertThatThrownBy(() -> AvatarContent.normalize(image, "image/png", image.length, checksum(image)))
                .isInstanceOf(AccountLifecycleFailure.class);
    }

    public static byte[] samplePng() throws IOException {
        var output = new ByteArrayOutputStream();
        ImageIO.write(new BufferedImage(2, 3, BufferedImage.TYPE_INT_ARGB), "png", output);
        return output.toByteArray();
    }

    public static String checksum(byte[] content) {
        try {
            return HexFormat.of().formatHex(MessageDigest.getInstance("SHA-256").digest(content));
        } catch (NoSuchAlgorithmException unavailable) {
            throw new IllegalStateException(unavailable);
        }
    }
}
