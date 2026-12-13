package com.sakezuki.imagecore;

import javax.imageio.IIOImage;
import javax.imageio.ImageIO;
import javax.imageio.ImageReader;
import javax.imageio.ImageWriteParam;
import javax.imageio.stream.MemoryCacheImageInputStream;
import javax.imageio.stream.MemoryCacheImageOutputStream;
import java.awt.Color;
import java.awt.RenderingHints;
import java.awt.geom.AffineTransform;
import java.awt.image.BufferedImage;
import java.io.ByteArrayInputStream;
import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.nio.ByteBuffer;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.util.HexFormat;
import java.util.Locale;
import java.util.Set;
import java.util.concurrent.Semaphore;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.zip.CRC32;

import static com.sakezuki.imagecore.ImageFailure.Category.*;

public final class ImageTransform {
    public static final int MAX_BYTES = 12 * 1024 * 1024;
    public static final String VERSION = "image-v1";
    public static final String WEBP = "image/webp";
    static final String WEBP_VERSION = "image-v2";
    private static final float WEBP_JPEG_QUALITY = 0.95f;
    private static final Semaphore WEBP_DECODE = new Semaphore(1);
    public static final String PNG = "image/png";
    public static final String JPEG = "image/jpeg";
    public static final int MAX_EDGE = 8192;
    static final long MAX_PIXELS = 16_000_000;
    static final int TARGET_EDGE = 1200;
    private static final Set<String> PNG_RASTER_CHUNKS = Set.of("IHDR", "PLTE", "tRNS", "IDAT", "IEND");
    private static final byte[] PNG_HEADER = {(byte) 137, 80, 78, 71, 13, 10, 26, 10};

    public record Info(String mimeType, int byteLength, int width, int height, String sha256) {}
    public static final class Output {
        private final String version;
        private final Info original;
        private final Info transformed;
        private final byte[] bytes;

        private Output(String version, Info original, Info transformed, byte[] bytes) {
            this.version = version;
            this.original = original;
            this.transformed = transformed;
            this.bytes = bytes; // Encoder-owned array. Never exposed to callers.
        }

        public String version() { return version; }
        public Info original() { return original; }
        public Info transformed() { return transformed; }
        public byte[] bytes() { return bytes.clone(); }
    }

    private ImageTransform() {}

    public static String requireMime(String header) throws ImageFailure {
        String mime = normalizedMime(header);
        if (!mime.equals(PNG) && !mime.equals(JPEG)) {
            throw new ImageFailure(INVALID_IMAGE, "unsupported_image_content_type");
        }
        return mime;
    }

    public static String requireExternalMime(String header) throws ImageFailure {
        String mime = normalizedMime(header);
        return mime.equals(WEBP) ? mime : requireMime(mime);
    }

    private static String normalizedMime(String header) {
        return header == null ? "" : header.split(";", 2)[0].trim().toLowerCase(Locale.ROOT);
    }

    public static Output convert(String mime, byte[] bytes, Set<String> placeholderHashes) throws ImageFailure {
        mime = requireMime(mime);
        bytes = checkedCopy(bytes);
        byte[] decodeBytes = validateContainer(mime, bytes);
        String sourceHash = sourceHash(bytes, placeholderHashes);
        BufferedImage image = decode(mime, decodeBytes, MAX_EDGE);
        return encodeOutput(VERSION, new Info(mime, bytes.length, image.getWidth(), image.getHeight(), sourceHash),
                image, mime, mime.equals(PNG) && image.getColorModel().hasAlpha(), 0.86f);
    }

    public static final String CATALOG_VERSION = "image-v3";
    public static final int CATALOG_INPUT_BYTES = 10 * 1024 * 1024;
    public static final int CATALOG_MAX_BYTES = 400 * 1024;
    public record Crop(int x, int y, int width, int height) {}
    public record Edit(int rotation, Crop crop) {
        public Edit {
            if (rotation != 0 && rotation != 90 && rotation != 180 && rotation != 270)
                throw new IllegalArgumentException("invalid_rotation");
        }
    }

    public static Output convertCatalog(String mime, byte[] input, Edit edit) throws ImageFailure {
        mime = requireMime(mime);
        if (input == null || input.length > CATALOG_INPUT_BYTES)
            throw new ImageFailure(INVALID_IMAGE, "input_byte_limit");
        byte[] bytes = checkedCopy(input);
        BufferedImage decoded = decode(mime, validateContainer(mime, bytes), MAX_EDGE);
        var original = new Info(mime, bytes.length, decoded.getWidth(), decoded.getHeight(), sha256(bytes));
        var oriented = orient(decoded, ExifOrientation.read(mime, bytes));
        var rotated = orient(oriented, switch (edit.rotation()) { case 90 -> 6; case 180 -> 3; case 270 -> 8; default -> 1; });
        var crop = edit.crop();
        // 좌표는 EXIF 보정과 사용자 회전이 끝난 래스터의 픽셀 기준이다.
        if (crop != null) {
            if (crop.x() < 0 || crop.y() < 0 || crop.width() <= 0 || crop.height() <= 0
                    || crop.width() > rotated.getWidth() - crop.x() || crop.height() > rotated.getHeight() - crop.y())
                throw new ImageFailure(INVALID_IMAGE, "crop_outside_image");
            rotated = rotated.getSubimage(crop.x(), crop.y(), crop.width(), crop.height());
        }
        int width = 800, height = 1200;
        double scale = Math.min(1.0, Math.min(width / (double) rotated.getWidth(), height / (double) rotated.getHeight()));
        int w = Math.max(1, (int) Math.round(rotated.getWidth() * scale));
        int h = Math.max(1, (int) Math.round(rotated.getHeight() * scale));
        var canvas = new BufferedImage(width, height, BufferedImage.TYPE_INT_RGB);
        var graphics = canvas.createGraphics();
        try {
            graphics.setColor(Color.WHITE);
            graphics.fillRect(0, 0, width, height);
            graphics.setRenderingHint(RenderingHints.KEY_INTERPOLATION, RenderingHints.VALUE_INTERPOLATION_BICUBIC);
            graphics.drawImage(rotated, (width - w) / 2, (height - h) / 2, w, h, null);
        } finally {
            graphics.dispose();
        }
        try {
            for (float quality : new float[]{.90f, .86f, .82f}) {
                byte[] output = encode(canvas, JPEG, quality);
                if (output.length > 0 && output.length <= CATALOG_MAX_BYTES)
                    return new Output(CATALOG_VERSION, original,
                            new Info(JPEG, output.length, width, height, sha256(output)), output);
            }
        } catch (IOException | RuntimeException failure) {
            throw new ImageFailure(TRANSFORM_FAILED, "image_encoding_failed");
        }
        throw new ImageFailure(INVALID_IMAGE, "catalog_output_byte_limit");
    }

    private static BufferedImage orient(BufferedImage image, int orientation) {
        if (orientation == 1) return image;
        int w = image.getWidth(), h = image.getHeight();
        var transform = switch (orientation) {
            case 2 -> new AffineTransform(-1, 0, 0, 1, w, 0);
            case 3 -> new AffineTransform(-1, 0, 0, -1, w, h);
            case 4 -> new AffineTransform(1, 0, 0, -1, 0, h);
            case 5 -> new AffineTransform(0, 1, 1, 0, 0, 0);
            case 6 -> new AffineTransform(0, 1, -1, 0, h, 0);
            case 7 -> new AffineTransform(0, -1, -1, 0, h, w);
            case 8 -> new AffineTransform(0, -1, 1, 0, 0, w);
            default -> throw new IllegalArgumentException("invalid orientation");
        };
        var result = new BufferedImage(orientation >= 5 ? h : w, orientation >= 5 ? w : h, BufferedImage.TYPE_INT_ARGB);
        var graphics = result.createGraphics();
        try { graphics.drawImage(image, transform, null); }
        finally { graphics.dispose(); }
        return result;
    }

    /** Use only after an approved external download. The existing upload and storage MIME contracts still apply. */
    public static Output convertExternal(String mime, byte[] bytes, Set<String> placeholderHashes) throws ImageFailure {
        mime = requireExternalMime(mime);
        if (!mime.equals(WEBP)) return convert(mime, bytes, placeholderHashes);
        if (!WEBP_DECODE.tryAcquire()) throw new ImageFailure(TRANSFORM_FAILED, "webp_decoder_busy");
        try {
            bytes = checkedCopy(bytes);
            var input = WebpInput.parse(bytes);
            String hash = sourceHash(bytes, placeholderHashes);
            BufferedImage image = input.decode();
            boolean alpha = containsTransparency(image);
            return encodeOutput(WEBP_VERSION, new Info(WEBP, bytes.length, image.getWidth(), image.getHeight(), hash),
                    image, alpha ? PNG : JPEG, alpha, WEBP_JPEG_QUALITY);
        } finally {
            WEBP_DECODE.release();
        }
    }

    private static byte[] checkedCopy(byte[] bytes) throws ImageFailure {
        if (bytes == null || bytes.length == 0 || bytes.length > MAX_BYTES)
            throw new ImageFailure(INVALID_IMAGE, "download_byte_limit");
        return bytes.clone();
    }

    private static String sourceHash(byte[] bytes, Set<String> placeholders) throws ImageFailure {
        String hash = sha256(bytes);
        if (placeholders.contains(hash)) throw new ImageFailure(IMAGE_ABSENT, "known_placeholder_sha256");
        return hash;
    }

    private static boolean containsTransparency(BufferedImage image) {
        if (!image.getColorModel().hasAlpha()) return false;
        int width = image.getWidth();
        int[] row = new int[width];
        for (int y = 0; y < image.getHeight(); y++) {
            image.getRGB(0, y, width, 1, row, 0, width);
            for (int pixel : row) if ((pixel >>> 24) != 255) return true;
        }
        return false;
    }

    private static Output encodeOutput(String version, Info original, BufferedImage image, String mime,
                                       boolean alpha, float quality) throws ImageFailure {
        try {
            BufferedImage resized = resize(image, alpha);
            byte[] output = encode(resized, mime, quality);
            if (output.length == 0 || output.length > MAX_BYTES) {
                throw new IOException("converted image exceeds size limit");
            }
            return new Output(version, original,
                    new Info(mime, output.length, resized.getWidth(), resized.getHeight(), sha256(output)), output);
        } catch (IOException | RuntimeException ex) {
            throw new ImageFailure(TRANSFORM_FAILED, "image_encoding_failed");
        }
    }

    static void validateTransformed(Info expected, byte[] bytes) throws ImageFailure {
        BufferedImage image = decodeTransformed(expected.mimeType(), bytes);
        if (image.getWidth() != expected.width() || image.getHeight() != expected.height()) {
            throw new ImageFailure(INVALID_IMAGE, "transformed_resolution_mismatch");
        }
    }

    static BufferedImage decodeTransformed(String mime, byte[] bytes) throws ImageFailure {
        mime = requireMime(mime);
        return decode(mime, validateContainer(mime, bytes), TARGET_EDGE);
    }

    private static byte[] validateContainer(String mime, byte[] bytes) throws ImageFailure {
        if (mime.equals(JPEG)) {
            if (bytes.length < 5 || bytes[0] != (byte) 0xff || bytes[1] != (byte) 0xd8
                    || bytes[2] != (byte) 0xff || bytes[bytes.length - 2] != (byte) 0xff
                    || bytes[bytes.length - 1] != (byte) 0xd9) {
                throw new ImageFailure(INVALID_IMAGE, "invalid_jpeg_signature_or_end");
            }
            return bytes;
        }
        var data = ByteBuffer.wrap(bytes);
        for (byte expected : PNG_HEADER) {
            if (!data.hasRemaining() || data.get() != expected) {
                throw new ImageFailure(INVALID_IMAGE, "invalid_png_signature");
            }
        }
        // Strip nonessential chunks before the decoder sees input, including compressed metadata.
        var raster = new ByteArrayOutputStream();
        raster.writeBytes(PNG_HEADER);
        boolean first = true;
        boolean imageData = false;
        int chunks = 0;
        while (data.remaining() >= 12 && ++chunks <= 10_000) {
            int length = data.getInt();
            if (length < 0 || length > data.remaining() - 8) {
                break;
            }
            int start = data.position();
            String type = new String(bytes, start, 4, StandardCharsets.US_ASCII);
            if (type.equals("acTL") || type.equals("fcTL") || type.equals("fdAT"))
                throw new ImageFailure(INVALID_IMAGE, "animated_png");
            if (first ? !type.equals("IHDR") || length != 13 : type.equals("IHDR")) break;
            first = false;
            var crc = new CRC32();
            crc.update(bytes, start, 4 + length);
            data.position(start + 4 + length);
            if (Integer.toUnsignedLong(data.getInt()) != crc.getValue()) {
                break;
            }
            imageData |= type.equals("IDAT");
            if (PNG_RASTER_CHUNKS.contains(type)) {
                raster.write(bytes, start - 4, length + 12);
            } else if ((bytes[start] & 0x20) == 0) {
                break; // Unknown critical chunk.
            }
            if (type.equals("IEND") && imageData && length == 0 && !data.hasRemaining()) {
                return raster.toByteArray();
            }
        }
        throw new ImageFailure(INVALID_IMAGE, "invalid_or_animated_png");
    }

    private static BufferedImage decode(String mime, byte[] bytes, int maxEdge) throws ImageFailure {
        var readers = ImageIO.getImageReadersByFormatName(mime.equals(PNG) ? "png" : "jpeg");
        if (!readers.hasNext()) {
            throw new ImageFailure(TRANSFORM_FAILED, "image_reader_unavailable");
        }
        return decode(readers.next(), bytes, maxEdge, 0, 0);
    }

    static BufferedImage decode(ImageReader reader, byte[] bytes, int maxEdge, int expectedWidth, int expectedHeight)
            throws ImageFailure {
        var warning = new AtomicBoolean();
        reader.addIIOReadWarningListener((src, message) -> warning.set(true));
        try (var stream = new MemoryCacheImageInputStream(new ByteArrayInputStream(bytes))) {
            reader.setInput(stream, true, true);
            int width = reader.getWidth(0), height = reader.getHeight(0);
            if (!withinResolution(width, height, maxEdge)) {
                throw new ImageFailure(INVALID_IMAGE, "image_resolution_limit");
            }
            if (expectedWidth != 0 && (width != expectedWidth || height != expectedHeight))
                throw new ImageFailure(INVALID_IMAGE, "image_header_resolution_mismatch");
            BufferedImage image = reader.read(0);
            if (image == null || warning.get() || image.getWidth() != width || image.getHeight() != height) {
                throw new ImageFailure(INVALID_IMAGE, "image_decode_warning_or_mismatch");
            }
            return image;
        } catch (IOException | RuntimeException ex) {
            throw new ImageFailure(INVALID_IMAGE, "image_decode_failed");
        } finally {
            reader.dispose();
        }
    }

    static boolean withinResolution(int width, int height, int maxEdge) {
        return width > 0 && height > 0 && width <= maxEdge && height <= maxEdge && (long) width * height <= MAX_PIXELS;
    }

    private static BufferedImage resize(BufferedImage source, boolean alpha) {
        double ratio = Math.min(1.0, TARGET_EDGE / (double) Math.max(source.getWidth(), source.getHeight()));
        int width = Math.max(1, (int) Math.round(source.getWidth() * ratio));
        int height = Math.max(1, (int) Math.round(source.getHeight() * ratio));
        var image = new BufferedImage(width, height, alpha ? BufferedImage.TYPE_INT_ARGB : BufferedImage.TYPE_INT_RGB);
        var graphics = image.createGraphics();
        try {
            graphics.setRenderingHint(RenderingHints.KEY_INTERPOLATION, RenderingHints.VALUE_INTERPOLATION_BICUBIC);
            graphics.drawImage(source, 0, 0, width, height, null);
        } finally {
            graphics.dispose();
        }
        return image;
    }

    static byte[] encode(BufferedImage image, String mime, float jpegQuality) throws IOException {
        var writers = ImageIO.getImageWritersByFormatName(mime.equals(PNG) ? "png" : "jpeg");
        if (!writers.hasNext()) {
            throw new IOException("image writer unavailable");
        }
        var writer = writers.next();
        var bytes = new ByteArrayOutputStream();
        try (var stream = new MemoryCacheImageOutputStream(bytes)) {
            writer.setOutput(stream);
            var options = writer.getDefaultWriteParam();
            if (mime.equals(JPEG)) {
                options.setCompressionMode(ImageWriteParam.MODE_EXPLICIT);
                options.setCompressionQuality(jpegQuality);
            }
            writer.write(null, new IIOImage(image, null, null), options);
        } finally {
            writer.dispose();
        }
        return bytes.toByteArray();
    }

    public static String sha256(byte[] bytes) {
        try {
            return HexFormat.of().formatHex(MessageDigest.getInstance("SHA-256").digest(bytes));
        } catch (NoSuchAlgorithmException ex) {
            throw new IllegalStateException("SHA-256 required by Java", ex);
        }
    }
}
