package com.unifiedsupportinbox.identity.internal;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import com.unifiedsupportinbox.ApiProblemException;
import java.awt.image.BufferedImage;
import java.io.ByteArrayInputStream;
import java.io.ByteArrayOutputStream;
import java.nio.charset.StandardCharsets;
import javax.imageio.ImageIO;
import org.junit.jupiter.api.Test;

/** DEC-USER-PROFILE-001: only pictures the server drew itself are stored. */
class ProfilePictureTests {

    @Test void aWidePictureBecomesASmallSquareJpegWithoutTheOriginalBytes() throws Exception {
        byte[] source = image("png", 640, 320);
        byte[] hidden = new byte[source.length + 6];
        System.arraycopy(source, 0, hidden, 0, source.length);
        System.arraycopy("SECRET".getBytes(StandardCharsets.US_ASCII), 0, hidden, source.length, 6);
        byte[] picture = ProfilePicture.normalize(hidden);
        BufferedImage read = ImageIO.read(new ByteArrayInputStream(picture));
        assertThat(read.getWidth()).isEqualTo(256);
        assertThat(read.getHeight()).isEqualTo(256);
        assertThat(new String(picture, StandardCharsets.ISO_8859_1)).startsWith("\u00ff\u00d8").doesNotContain("SECRET");
        assertThat(ProfilePicture.version(picture)).hasSize(16);
        assertThat(ProfilePicture.normalize(image("jpeg", 40, 90))).isNotEmpty();
    }

    @Test void otherFilesHugeAndDamagedPicturesAreRefused() throws Exception {
        assertRefused("<svg onload=alert(1)>".getBytes(StandardCharsets.UTF_8));
        assertRefused(new byte[0]);
        assertRefused(new byte[ProfilePicture.MAX_UPLOAD_BYTES + 1]);
        assertRefused(image("gif", 20, 20));
        assertRefused(image("png", 4097, 10));
        byte[] cut = image("png", 200, 200);
        assertRefused(java.util.Arrays.copyOf(cut, 60));
    }

    private static void assertRefused(byte[] upload) {
        assertThatThrownBy(() -> ProfilePicture.normalize(upload)).isInstanceOf(ApiProblemException.class);
    }

    static byte[] image(String format, int width, int height) throws Exception {
        ByteArrayOutputStream output = new ByteArrayOutputStream();
        assertThat(ImageIO.write(new BufferedImage(width, height, BufferedImage.TYPE_INT_RGB), format, output)).isTrue();
        return output.toByteArray();
    }
}
