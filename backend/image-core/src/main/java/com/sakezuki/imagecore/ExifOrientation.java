package com.sakezuki.imagecore;

import java.nio.ByteBuffer;
import java.nio.ByteOrder;

final class ExifOrientation {
    private ExifOrientation() {}

    static int read(String mime, byte[] bytes) {
        return ImageTransform.JPEG.equals(mime) ? jpeg(bytes) : png(bytes);
    }

    private static int jpeg(byte[] b) {
        int offset = 2;
        while (offset < b.length && (b[offset++] & 255) == 255) {
            while (offset < b.length && (b[offset] & 255) == 255) offset++;
            if (offset >= b.length - 2) break;
            int marker = b[offset++] & 255;
            if (marker == 0xda || marker == 0xd9) break;
            int size = ((b[offset] & 255) << 8) | (b[offset + 1] & 255);
            if (size < 2 || size > b.length - offset) break;
            int p = offset + 2;
            if (marker == 0xe1 && size >= 16 && b[p]=='E' && b[p+1]=='x' && b[p+2]=='i' && b[p+3]=='f'
                    && b[p+4]==0 && b[p+5]==0) return tiff(b, p + 6, size - 8);
            offset += size;
        }
        return 1;
    }

    private static int png(byte[] b) {
        var chunks = ByteBuffer.wrap(b);
        for (int p = 8; p <= b.length - 12;) {
            int size = chunks.getInt(p);
            if (size < 0 || size > b.length - p - 12) break;
            if (chunks.getInt(p + 4) == 0x65584966) return tiff(b, p + 8, size);
            p += size + 12;
        }
        return 1;
    }

    private static int tiff(byte[] b, int start, int size) {
        if (size < 8) return 1;
        var data = ByteBuffer.wrap(b, start, size).slice();
        int order = Short.toUnsignedInt(data.getShort());
        if (order == 0x4949) data.order(ByteOrder.LITTLE_ENDIAN);
        else if (order != 0x4d4d) return 1;
        if (data.getShort() != 42) return 1;
        int directory = data.getInt();
        if (directory < 8 || directory > size - 2) return 1;
        int count = Short.toUnsignedInt(data.getShort(directory));
        if (count > (size - directory - 2) / 12) return 1;
        // 첫 IFD의 방향만 읽고 GPS나 다른 IFD의 포인터는 따라가지 않는다.
        for (int i = 0, p = directory + 2; i < count; i++, p += 12) {
            if (data.getShort(p) != 0x0112 || data.getShort(p + 2) != 3 || data.getInt(p + 4) != 1) continue;
            int value = data.getShort(p + 8);
            return value >= 1 && value <= 8 ? value : 1;
        }
        return 1;
    }
}
