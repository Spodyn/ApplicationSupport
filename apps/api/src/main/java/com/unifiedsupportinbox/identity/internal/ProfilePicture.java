package com.unifiedsupportinbox.identity.internal;

import com.unifiedsupportinbox.ApiProblemException;
import java.awt.Color;
import java.awt.Graphics2D;
import java.awt.RenderingHints;
import java.awt.image.BufferedImage;
import java.io.ByteArrayInputStream;
import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.util.HexFormat;
import java.util.Locale;
import java.util.Set;
import javax.imageio.ImageIO;
import javax.imageio.ImageReader;
import javax.imageio.stream.ImageInputStream;
import javax.imageio.stream.MemoryCacheImageInputStream;

/**
 * Turns an uploaded PNG or JPEG into a new square JPEG. The original bytes are never stored or served, so location
 * data from a phone and anything hidden in the file are gone.
 */
final class ProfilePicture {
    static final int MAX_UPLOAD_BYTES = 2 * 1024 * 1024;
    private static final int MAX_SIDE = 4096;
    private static final int SIDE = 256;
    private static final Set<String> FORMATS = Set.of("jpeg", "png");

    private ProfilePicture() {
    }

    static byte[] normalize(byte[] upload) {
        if (upload == null || upload.length == 0 || upload.length > MAX_UPLOAD_BYTES) {
            throw ApiProblemException.validationFailed("The picture must be a PNG or JPEG file up to 2 MB.");
        }
        try (ImageInputStream input = new MemoryCacheImageInputStream(new ByteArrayInputStream(upload))) {
            var readers = ImageIO.getImageReaders(input);
            if (!readers.hasNext()) throw unreadable();
            ImageReader reader = readers.next();
            try {
                if (!FORMATS.contains(reader.getFormatName().toLowerCase(Locale.ROOT))) throw unreadable();
                reader.setInput(input, true, true);
                // The size is read from the header first: a tiny file can announce an enormous picture.
                if (reader.getWidth(0) > MAX_SIDE || reader.getHeight(0) > MAX_SIDE) {
                    throw ApiProblemException.validationFailed("The picture must not exceed 4096 x 4096 pixels.");
                }
                return square(reader.read(0));
            } finally {
                reader.dispose();
            }
        } catch (IOException | IllegalArgumentException | IndexOutOfBoundsException damaged) {
            throw unreadable();
        }
    }

    static String version(byte[] picture) {
        try {
            return HexFormat.of().formatHex(MessageDigest.getInstance("SHA-256").digest(picture), 0, 8);
        } catch (NoSuchAlgorithmException impossible) {
            throw new IllegalStateException(impossible);
        }
    }

    private static byte[] square(BufferedImage source) throws IOException {
        int side = Math.min(source.getWidth(), source.getHeight());
        int x = (source.getWidth() - side) / 2;
        int y = (source.getHeight() - side) / 2;
        BufferedImage target = new BufferedImage(SIDE, SIDE, BufferedImage.TYPE_INT_RGB);
        Graphics2D graphics = target.createGraphics();
        try {
            graphics.setRenderingHint(RenderingHints.KEY_INTERPOLATION, RenderingHints.VALUE_INTERPOLATION_BICUBIC);
            graphics.drawImage(source, 0, 0, SIDE, SIDE, x, y, x + side, y + side, Color.WHITE, null);
        } finally {
            graphics.dispose();
        }
        ByteArrayOutputStream output = new ByteArrayOutputStream();
        if (!ImageIO.write(target, "jpeg", output)) throw new IOException("JPEG is not available.");
        return output.toByteArray();
    }

    private static ApiProblemException unreadable() {
        return ApiProblemException.validationFailed("The file is not a readable PNG or JPEG picture.");
    }
}
