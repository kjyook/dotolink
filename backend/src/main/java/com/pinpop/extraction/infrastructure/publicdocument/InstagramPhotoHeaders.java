package com.pinpop.extraction.infrastructure.publicdocument;

import com.pinpop.extraction.application.port.out.InstagramOcrMediaAcquisition.Format;
import java.util.Arrays;

/** Validates format, single-frame structure and dimensions without decoding image pixels. */
final class InstagramPhotoHeaders {
    private static final byte[] PNG = {(byte) 137, 80, 78, 71, 13, 10, 26, 10};
    private static final int MAX_SIDE = 8192;
    private static final long MAX_PIXELS = 32_000_000L;

    private InstagramPhotoHeaders() { }

    static boolean valid(byte[] bytes, Format format) {
        return switch (format) {
            case JPEG -> jpeg(bytes);
            case PNG -> png(bytes);
            case WEBP -> webp(bytes);
        };
    }

    private static boolean jpeg(byte[] bytes) {
        if (bytes.length < 4 || u(bytes, 0) != 255 || u(bytes, 1) != 216) return false;
        int offset = 2;
        boolean frame = false;
        boolean scan = false;
        boolean entropy = false;
        while (offset < bytes.length) {
            int next = u(bytes, offset++);
            if (next != 255) {
                if (entropy) continue;
                return false;
            }
            while (offset < bytes.length && u(bytes, offset) == 255) offset++;
            if (offset == bytes.length) return false;
            int marker = u(bytes, offset++);
            if (entropy && (marker == 0 || marker >= 208 && marker <= 215)) continue;
            entropy = false;
            if (marker == 217) return frame && scan && offset == bytes.length;
            if (marker == 216 || marker == 0 || offset + 2 > bytes.length) return false;
            int length = u(bytes, offset) * 256 + u(bytes, offset + 1);
            int data = offset + 2;
            if (length < 2 || offset + length > bytes.length) return false;
            if (marker >= 192 && marker <= 207 && marker != 196 && marker != 200 && marker != 204) {
                if (frame || length < 8 || !dimensions(be16(bytes, data + 3), be16(bytes, data + 1))) return false;
                frame = true;
            }
            if (marker == 226 && length >= 6 && four(bytes, data, "MPF\0")) return false;
            if (marker == 218) {
                if (!frame || length < 6) return false;
                entropy = true;
                scan = true;
            }
            offset += length;
        }
        return false;
    }

    private static boolean png(byte[] bytes) {
        if (bytes.length < 33 || !Arrays.equals(bytes, 0, 8, PNG, 0, 8)
                || be32(bytes, 8) != 13 || !four(bytes, 12, "IHDR")
                || !dimensions(be32(bytes, 16), be32(bytes, 20))) return false;
        boolean data = false;
        for (int offset = 33; offset + 12 <= bytes.length;) {
            long length = be32(bytes, offset);
            long end = offset + 12L + length;
            int type = offset + 4;
            if (end > bytes.length || four(bytes, type, "acTL") || four(bytes, type, "fcTL")
                    || four(bytes, type, "fdAT") || four(bytes, type, "IHDR")) return false;
            if (four(bytes, type, "IDAT") && length > 0) data = true;
            if (four(bytes, type, "IEND")) return data && length == 0 && end == bytes.length;
            offset = (int) end;
        }
        return false;
    }

    private static boolean webp(byte[] bytes) {
        if (bytes.length < 20 || !four(bytes, 0, "RIFF") || !four(bytes, 8, "WEBP")
                || le32(bytes, 4) != bytes.length - 8L) return false;
        boolean image = false;
        int canvasWidth = 0, canvasHeight = 0, offset = 12;
        while (offset + 8 <= bytes.length) {
            long length = le32(bytes, offset + 4);
            int data = offset + 8;
            long end = data + length + (length & 1);
            if (end > bytes.length || four(bytes, offset, "ANIM") || four(bytes, offset, "ANMF")) return false;
            if (four(bytes, offset, "VP8X")) {
                if (offset != 12 || length != 10 || (u(bytes, data) & 2) != 0) return false;
                canvasWidth = 1 + le24(bytes, data + 4);
                canvasHeight = 1 + le24(bytes, data + 7);
                if (!dimensions(canvasWidth, canvasHeight)) return false;
            } else if (four(bytes, offset, "VP8 ") || four(bytes, offset, "VP8L")) {
                if (image) return false;
                int width, height;
                if (four(bytes, offset, "VP8 ")) {
                    if (length < 10 || (u(bytes, data) & 1) != 0 || le24(bytes, data + 3) != 0x2a019d) return false;
                    width = le16(bytes, data + 6) & 0x3fff;
                    height = le16(bytes, data + 8) & 0x3fff;
                } else {
                    if (length < 5 || u(bytes, data) != 0x2f) return false;
                    long dimensions = le32(bytes, data + 1);
                    if ((dimensions >>> 29) != 0) return false;
                    width = 1 + (int) (dimensions & 0x3fff);
                    height = 1 + (int) ((dimensions >>> 14) & 0x3fff);
                }
                if (!dimensions(width, height) || canvasWidth != 0 && (width != canvasWidth || height != canvasHeight))
                    return false;
                image = true;
            }
            offset = (int) end;
        }
        return image && offset == bytes.length;
    }

    private static boolean dimensions(long width, long height) {
        return width > 0 && height > 0 && width <= MAX_SIDE && height <= MAX_SIDE && width * height <= MAX_PIXELS;
    }

    private static boolean four(byte[] bytes, int offset, String tag) {
        for (int i = 0; i < 4; i++) if (u(bytes, offset + i) != tag.charAt(i)) return false;
        return true;
    }

    private static int u(byte[] bytes, int offset) { return bytes[offset] & 255; }
    private static int be16(byte[] bytes, int offset) { return (u(bytes, offset) << 8) | u(bytes, offset + 1); }
    private static int le16(byte[] bytes, int offset) { return u(bytes, offset) | (u(bytes, offset + 1) << 8); }
    private static int le24(byte[] bytes, int offset) { return le16(bytes, offset) | (u(bytes, offset + 2) << 16); }
    private static long le32(byte[] bytes, int offset) { return le24(bytes, offset) | ((long) u(bytes, offset + 3) << 24); }
    private static long be32(byte[] bytes, int offset) { return ((long) be16(bytes, offset) << 16) | be16(bytes, offset + 2); }
}
