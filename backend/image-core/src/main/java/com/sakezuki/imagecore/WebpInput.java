package com.sakezuki.imagecore;

import com.twelvemonkeys.imageio.plugins.webp.WebPImageReaderSpi;

import java.awt.image.BufferedImage;
import java.nio.charset.StandardCharsets;

import static com.sakezuki.imagecore.ImageFailure.Category.INVALID_IMAGE;

record WebpInput(byte[] raster, int width, int height) {
    private static final int ALPHA = 0x10;
    private static final int ANIMATION = 0x02;
    private static final int METADATA = 0x20 | 0x08 | 0x04;

    static WebpInput parse(byte[] bytes) throws ImageFailure {
        if (bytes.length < 20 || !tag(bytes, 0).equals("RIFF") || !tag(bytes, 8).equals("WEBP")
                || Integer.toUnsignedLong(little(bytes, 4, 4)) != bytes.length - 8L) {
            throw invalid("invalid_webp_riff");
        }

        int flags = -1, canvasWidth = 0, canvasHeight = 0;
        int retainedEnd = 12, width = 0, height = 0, seenMetadata = 0;
        Chunk alpha = null, image = null;
        boolean lossless = false;
        for (int offset = 12; offset < bytes.length; ) {
            Chunk chunk = Chunk.read(bytes, offset);
            switch (chunk.name()) {
                case "VP8X" -> {
                    if (offset != 12 || chunk.length() != 10) throw invalid("invalid_webp_extended_header");
                    int start = chunk.payload();
                    flags = bytes[start] & 0xff;
                    if ((flags & ANIMATION) != 0) throw invalid("animated_webp");
                    if ((flags & 0xc1) != 0 || little(bytes, start + 1, 3) != 0)
                        throw invalid("invalid_webp_extended_header");
                    canvasWidth = little(bytes, start + 4, 3) + 1;
                    canvasHeight = little(bytes, start + 7, 3) + 1;
                    requireResolution(canvasWidth, canvasHeight);
                    retainedEnd = chunk.end();
                }
                case "ANIM", "ANMF" -> throw invalid("animated_webp");
                case "ALPH" -> {
                    if (flags < 0 || (flags & ALPHA) == 0 || alpha != null || image != null || chunk.length() < 2)
                        throw invalid("invalid_webp_alpha");
                    alpha = chunk;
                }
                case "VP8 ", "VP8L" -> {
                    if (image != null || (flags < 0 && offset != 12)) throw invalid("invalid_webp_bitstream_order");
                    image = chunk;
                    lossless = chunk.name().equals("VP8L");
                    int start = chunk.payload();
                    if (lossless) {
                        if (alpha != null || chunk.length() <= 5 || bytes[start] != 0x2f)
                            throw invalid("invalid_webp_vp8l_header");
                        int dimensions = little(bytes, start + 1, 4);
                        if ((dimensions >>> 29) != 0) throw invalid("invalid_webp_vp8l_header");
                        width = (dimensions & 0x3fff) + 1;
                        height = ((dimensions >>> 14) & 0x3fff) + 1;
                    } else {
                        if (chunk.length() <= 10 || little(bytes, start + 3, 3) != 0x2a019d)
                            throw invalid("invalid_webp_vp8_header");
                        int frame = little(bytes, start, 3);
                        int partition = frame >>> 5;
                        if ((frame & 1) != 0 || (frame & 0x10) == 0 || ((frame >>> 1) & 7) > 3
                                || partition == 0 || partition > chunk.length() - 10)
                            throw invalid("invalid_webp_vp8_header");
                        width = little(bytes, start + 6, 2) & 0x3fff;
                        height = little(bytes, start + 8, 2) & 0x3fff;
                    }
                    requireResolution(width, height);
                }
                case "ICCP", "EXIF", "XMP " -> {
                    int flag = switch (chunk.name()) {
                        case "ICCP" -> 0x20;
                        case "EXIF" -> 0x08;
                        default -> 0x04;
                    };
                    if (flags < 0 || (flags & flag) == 0 || (seenMetadata & flag) != 0
                            || chunk.length() == 0
                            || (flag == 0x20 ? image != null || alpha != null : image == null))
                        throw invalid("invalid_webp_metadata_order");
                    seenMetadata |= flag;
                }
                default -> throw invalid("unsupported_webp_chunk");
            }
            offset = chunk.end();
        }
        if (image == null || (flags >= 0 && (width != canvasWidth || height != canvasHeight
                || (flags & METADATA) != seenMetadata || (!lossless && ((flags & ALPHA) != 0) != (alpha != null))))) {
            throw invalid("inconsistent_webp_chunks");
        }
        if (alpha != null) validateAlpha(bytes, alpha, width, height);
        if (seenMetadata == 0) {
            // VP8L alpha bits are hints. Request an ARGB raster and inspect the actual pixels.
            byte[] raster = lossless ? bytes.clone() : bytes;
            if (lossless) forceLosslessAlpha(raster, image.payload(), flags >= 0);
            return new WebpInput(raster, width, height);
        }

        // Feed the decoder only the raster chunks. In particular, it never parses the supplied ICC profile.
        int size = retainedEnd + (alpha == null ? 0 : alpha.end() - alpha.offset()) + image.end() - image.offset();
        byte[] raster = new byte[size];
        System.arraycopy(bytes, 0, raster, 0, retainedEnd);
        raster[20] = (byte) (flags & ALPHA);
        for (int i = 0; i < 4; i++) raster[4 + i] = (byte) ((size - 8) >>> (8 * i));
        if (alpha != null) {
            System.arraycopy(bytes, alpha.offset(), raster, retainedEnd, alpha.end() - alpha.offset());
            retainedEnd += alpha.end() - alpha.offset();
        }
        System.arraycopy(bytes, image.offset(), raster, retainedEnd, image.end() - image.offset());
        if (lossless) forceLosslessAlpha(raster, retainedEnd + 8, true);
        return new WebpInput(raster, width, height);
    }

    private static void forceLosslessAlpha(byte[] raster, int payload, boolean extended) {
        if (extended) raster[20] |= ALPHA;
        raster[payload + 4] |= 0x10;
    }

    BufferedImage decode() throws ImageFailure {
        return ImageTransform.decode(new WebPImageReaderSpi().createReaderInstance(null), raster,
                ImageTransform.MAX_EDGE, width, height);
    }

    private static void validateAlpha(byte[] bytes, Chunk alpha, int width, int height) throws ImageFailure {
        int header = bytes[alpha.payload()] & 0xff;
        int compression = header & 3;
        if ((header & 0xe0) != 0 || compression > 1
                || (compression == 0 && alpha.length() - 1L != (long) width * height))
            throw invalid("invalid_webp_alpha");
        if (compression == 0) throw invalid("uncompressed_webp_alpha_unsupported");
    }

    private static void requireResolution(int width, int height) throws ImageFailure {
        if (!ImageTransform.withinResolution(width, height, ImageTransform.MAX_EDGE))
            throw invalid("image_resolution_limit");
    }

    private record Chunk(String name, int offset, int length, int end) {
        int payload() { return offset + 8; }

        static Chunk read(byte[] bytes, int offset) throws ImageFailure {
            if (bytes.length - offset < 8) throw invalid("invalid_webp_chunk_size");
            long length = Integer.toUnsignedLong(little(bytes, offset + 4, 4));
            long end = offset + 8L + length + (length & 1);
            if (end > bytes.length || ((length & 1) != 0 && bytes[(int) end - 1] != 0))
                throw invalid("invalid_webp_chunk_size_or_padding");
            return new Chunk(tag(bytes, offset), offset, (int) length, (int) end);
        }
    }

    private static String tag(byte[] bytes, int offset) {
        return new String(bytes, offset, 4, StandardCharsets.US_ASCII);
    }

    private static int little(byte[] bytes, int offset, int length) {
        int value = 0;
        for (int i = 0; i < length; i++) value |= (bytes[offset + i] & 0xff) << (i * 8);
        return value;
    }

    private static ImageFailure invalid(String reason) {
        return new ImageFailure(INVALID_IMAGE, reason);
    }
}
