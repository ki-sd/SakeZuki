package com.sakezuki.imagecore;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;

import javax.imageio.ImageIO;
import java.awt.image.BufferedImage;
import java.io.ByteArrayInputStream;
import java.io.IOException;
import java.nio.ByteBuffer;
import java.nio.ByteOrder;
import java.util.Arrays;
import java.util.Set;

import static com.sakezuki.imagecore.ImageTransform.*;
import static org.junit.jupiter.api.Assertions.*;

class WebpInputTest {
    @ParameterizedTest
    @CsvSource({
            "label-vp8.webp, image/jpeg, 400, 600, 400, 600",
            "label-vp8l.webp, image/jpeg, 400, 600, 400, 600",
            "wide-vp8.webp, image/jpeg, 1600, 800, 1200, 600",
            "alpha-vp8l.webp, image/png, 64, 32, 64, 32",
            "alpha-vp8x.webp, image/png, 64, 32, 64, 32"
    })
    void normalizesStaticWebpOnceAndPreservesOriginalEvidence(String name, String mime, int width, int height,
                                                             int targetWidth, int targetHeight) throws Exception {
        byte[] source = fixture(name);
        var converted = convertExternal(" IMAGE/WEBP; scope=fixture ", source, Set.of());
        assertEquals(new Info(WEBP, source.length, width, height, sha256(source)), converted.original());
        assertEquals("image-v2", converted.version());
        byte[] output = converted.bytes();
        assertEquals(new Info(mime, output.length, targetWidth, targetHeight, sha256(output)), converted.transformed());
        assertNotEquals(converted.original().sha256(), converted.transformed().sha256());
        assertArrayEquals(output, convertExternal(WEBP, source, Set.of()).bytes());
        var decoded = ImageIO.read(new ByteArrayInputStream(output));
        assertNotNull(decoded);
        if (mime.equals(PNG)) {
            assertEquals(0, decoded.getRGB(0, 0) >>> 24);
            assertEquals(96, decoded.getRGB(20, 10) >>> 24);
            assertEquals(255, decoded.getRGB(50, 10) >>> 24);
        }
    }

    @Test
    void vp8lActualTransparencySurvivesEvenWithoutAlphaHint() throws Exception {
        byte[] source = fixture("alpha-vp8l.webp");
        source[24] &= ~0x10;
        var converted = convertExternal(WEBP, source, Set.of());
        assertEquals(PNG, converted.transformed().mimeType());
        assertEquals(sha256(source), converted.original().sha256());
    }

    @Test
    void stripsExifOrientationAndXmpBeforeDecodeWithoutChangingSourceDigest() throws Exception {
        byte[] source = fixture("metadata.webp");
        var decoded = WebpInput.parse(source);
        var normalized = convertExternal(WEBP, source, Set.of());
        assertEquals(600, normalized.transformed().height());
        assertEquals(400, normalized.transformed().width());
        assertEquals(sha256(source), normalized.original().sha256());
        assertArrayEquals(convertExternal(WEBP, fixture("label-vp8.webp"), Set.of()).bytes(), normalized.bytes());
        assertTrue(decoded.raster().length < source.length);
    }

    @Test
    void rejectsWrongMimeEmptyOversizeAnimationAndKnownPlaceholder() throws Exception {
        var source = fixture("label-vp8.webp");
        var jpeg = convertExternal(WEBP, source, Set.of()).bytes();
        assertEquals("invalid_webp_riff", reject(WEBP, jpeg));
        assertEquals("invalid_webp_riff", reject(WEBP, "<html>blocked</html>".getBytes(java.nio.charset.StandardCharsets.UTF_8)));
        assertEquals("invalid_jpeg_signature_or_end", reject(JPEG, source));
        assertEquals("invalid_png_signature", reject(PNG, source));
        assertEquals("unsupported_image_content_type", reject("text/html", source));
        assertEquals("download_byte_limit", reject(WEBP, new byte[0]));
        assertEquals("download_byte_limit", reject(WEBP, new byte[MAX_BYTES + 1]));
        assertEquals("animated_webp", reject(WEBP, fixture("animated.webp")));
        assertEquals(ImageFailure.Category.IMAGE_ABSENT, assertThrows(ImageFailure.class,
                () -> convertExternal(WEBP, source, Set.of(sha256(source)))).category());
        assertEquals("unsupported_image_content_type",
                assertThrows(ImageFailure.class, () -> convert(WEBP, source, Set.of())).getMessage());
    }

    @Test
    void validatesRiffChunkBoundsPaddingAndPixelLimitsBeforeDecoding() throws Exception {
        byte[] source = fixture("label-vp8.webp");
        assertEquals("invalid_webp_riff", reject(WEBP, Arrays.copyOf(source, source.length - 1)));
        var chunk = source.clone();
        ByteBuffer.wrap(chunk).order(ByteOrder.LITTLE_ENDIAN).putInt(16, -1);
        assertEquals("invalid_webp_chunk_size_or_padding", reject(WEBP, chunk));

        byte[] odd = ByteBuffer.allocate(22).order(ByteOrder.LITTLE_ENDIAN)
                .put(new byte[]{'R','I','F','F'}).putInt(14).put(new byte[]{'W','E','B','P','V','P','8',' '})
                .putInt(1).put((byte) 0).put((byte) 1).array();
        assertEquals("invalid_webp_chunk_size_or_padding", reject(WEBP, odd));

        var wide = source.clone();
        ByteBuffer.wrap(wide).order(ByteOrder.LITTLE_ENDIAN).putShort(26, (short) (MAX_EDGE + 1));
        assertEquals("image_resolution_limit", reject(WEBP, wide));
        var pixels = source.clone();
        ByteBuffer.wrap(pixels).order(ByteOrder.LITTLE_ENDIAN).putShort(26, (short) 5000).putShort(28, (short) 5000);
        assertEquals("image_resolution_limit", reject(WEBP, pixels));
        var zero = source.clone();
        ByteBuffer.wrap(zero).order(ByteOrder.LITTLE_ENDIAN).putShort(26, (short) 0);
        assertEquals("image_resolution_limit", reject(WEBP, zero));
    }

    @Test
    void validatedEnvelopeStillRequiresSuccessfulDecode() throws Exception {
        var damaged = Arrays.copyOf(fixture("label-vp8l.webp"), 26);
        ByteBuffer.wrap(damaged).order(ByteOrder.LITTLE_ENDIAN).putInt(4, 18).putInt(16, 6);
        assertNotNull(WebpInput.parse(damaged));
        assertTrue(reject(WEBP, damaged).startsWith("image_decode"));
    }

    @Test
    void measuresQualityCandidatesAgainstDecodedLabelAndChecksSingleEncode() throws Exception {
        byte[] source = fixture("label-vp8.webp");
        BufferedImage image = WebpInput.parse(source).decode();
        var q86 = encode(image, JPEG, 0.86f);
        var q90 = encode(image, JPEG, 0.90f);
        var q95 = encode(image, JPEG, 0.95f);
        assertArrayEquals(q95, convertExternal(WEBP, source, Set.of()).bytes());
        assertTrue(psnr(image, q95) > psnr(image, q86));
        for (byte[] result : new byte[][] {q86, q90, q95}) {
            System.out.printf(java.util.Locale.ROOT, "%d bytes, RGB PSNR %.3f dB%n", result.length, psnr(image, result));
        }
    }

    static byte[] fixture(String name) throws IOException {
        try (var input = WebpInputTest.class.getResourceAsStream("/webp/" + name)) {
            assertNotNull(input);
            return input.readAllBytes();
        }
    }

    private static String reject(String mime, byte[] bytes) {
        var error = assertThrows(ImageFailure.class, () -> convertExternal(mime, bytes, Set.of()));
        assertEquals(ImageFailure.Category.INVALID_IMAGE, error.category());
        return error.getMessage();
    }

    private static double psnr(BufferedImage reference, byte[] bytes) throws IOException {
        BufferedImage output = ImageIO.read(new ByteArrayInputStream(bytes));
        double total = 0;
        for (int y = 0; y < reference.getHeight(); y++) {
            for (int x = 0; x < reference.getWidth(); x++) {
                int a = reference.getRGB(x, y), b = output.getRGB(x, y);
                for (int shift = 0; shift <= 16; shift += 8) {
                    int diff = ((a >>> shift) & 255) - ((b >>> shift) & 255);
                    total += diff * diff;
                }
            }
        }
        return 10 * Math.log10(255.0 * 255 * reference.getWidth() * reference.getHeight() * 3 / total);
    }
}
