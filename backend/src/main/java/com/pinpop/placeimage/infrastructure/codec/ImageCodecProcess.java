package com.pinpop.placeimage.infrastructure.codec;

import java.awt.Graphics2D;
import java.awt.RenderingHints;
import java.awt.geom.AffineTransform;
import java.awt.image.BufferedImage;
import java.io.*;
import java.nio.ByteBuffer;
import java.nio.ByteOrder;
import java.nio.charset.StandardCharsets;
import javax.imageio.*;
import javax.imageio.stream.*;
import com.pinpop.placeimage.domain.ImageLimits;
import com.pinpop.placeimage.application.port.out.ImageFailure;
import static com.pinpop.placeimage.application.port.out.ImageFailure.Reason.*;

/** Closed child JVM: bounded stdin bytes or transient URL; stdout WebP; no inherited credentials. */
public final class ImageCodecProcess {
    private ImageCodecProcess() { }
    public static void main(String[] args) {
        run(args, request -> new SafeImageFetch().fetchScoped(request.uri(), request.hostWaits()));
    }

    @FunctionalInterface interface ScopedFetcher {
        byte[] fetch(ScopedImageProtocol.Request request) throws IOException;
    }

    static void run(String[] args, ScopedFetcher fetcher) {
        boolean scoped = args.length == 1 && args[0].equals("fetch-scoped");
        boolean shared = scoped || args.length == 1 && (args[0].equals("decode-shared") || args[0].equals("fetch-shared"));
        try {
            boolean naverDirect = shared || args.length == 1 && (args[0].equals("decode-neutral") || args[0].equals("fetch-neutral"));
            byte[] input;
            if (scoped) {
                ScopedImageProtocol.Request request;
                try { request = ScopedImageProtocol.request(System.in); }
                catch (IOException | IllegalArgumentException malformed) { throw new ImageFailure(CODEC); }
                input = fetcher.fetch(request);
            } else if (args.length == 1 && (args[0].equals("fetch") || args[0].equals("fetch-neutral") || args[0].equals("fetch-shared"))) {
                byte[] wire = System.in.readNBytes(16385);
                if (wire.length == 0 || wire.length > 16384) throw new IOException();
                input = new SafeImageFetch().fetch(java.net.URI.create(new String(wire, StandardCharsets.UTF_8)), shared);
            } else if (args.length == 0 || naverDirect) input = System.in.readNBytes(ImageLimits.INPUT_BYTES + 1);
            else throw new IOException();
            if (input.length == 0 || input.length > ImageLimits.INPUT_BYTES) throw new IOException();
            int orientation = orientation(input);
            String format = format(input);
            if (animated(input, format)) throw new ImageFailure(ANIMATION);
            ImageIO.setUseCache(false);
            BufferedImage decoded;
            try (var stream = new MemoryCacheImageInputStream(new ByteArrayInputStream(input))) {
                var readers = ImageIO.getImageReaders(stream);
                if (!readers.hasNext()) throw new ImageFailure(FORMAT);
                ImageReader reader = readers.next();
                try {
                    reader.setInput(stream, true, true);
                    int width = reader.getWidth(0), height = reader.getHeight(0);
                    if (width <= 0 || height <= 0 || (long) width * height > ImageLimits.PIXELS) throw new ImageFailure(PIXEL_LIMIT);
                    if (naverDirect && Math.min(width, height) < (shared ? 160 : ImageLimits.DIRECT_MIN_SHORT_SIDE)) throw new LowResolution();
                    decoded = reader.read(0);
                } finally { reader.dispose(); }
            }
            int sourceShortSide = Math.min(decoded.getWidth(), decoded.getHeight());
            BufferedImage transformed = transform(decoded, orientation);
            decoded.flush();
            var writers = ImageIO.getImageWritersByMIMEType("image/webp");
            if (!writers.hasNext()) throw new IOException();
            ImageWriter writer = writers.next();
            byte[] output;
            try (var bytes = new ByteArrayOutputStream(); var stream = new MemoryCacheImageOutputStream(bytes)) {
                ImageWriteParam settings = writer.getDefaultWriteParam();
                settings.setCompressionMode(ImageWriteParam.MODE_EXPLICIT);
                String lossy = java.util.Arrays.stream(settings.getCompressionTypes()).filter(type -> type.equalsIgnoreCase("Lossy")).findFirst().orElseThrow();
                settings.setCompressionType(lossy); settings.setCompressionQuality(ImageLimits.QUALITY);
                writer.setOutput(stream);
                writer.write(null, new IIOImage(transformed, null, null), settings);
                stream.flush(); output = bytes.toByteArray();
            } finally { writer.dispose(); }
            if (output.length > ImageLimits.OUTPUT_BYTES) throw new ImageFailure(OUTPUT_LIMIT);
            var stdout = new DataOutputStream(System.out);
            stdout.writeInt(transformed.getWidth()); stdout.writeInt(transformed.getHeight());
            stdout.writeInt(output.length); stdout.writeInt(input.length);
            if (shared) stdout.writeInt(sourceShortSide);
            stdout.write(output); stdout.flush(); transformed.flush();
        } catch (LowResolution quality) {
            try { if (shared) failure(new ImageFailure(LOW_RESOLUTION), scoped); else { var stdout = new DataOutputStream(System.out); stdout.writeInt(-320); stdout.flush(); } }
            catch (IOException ignored) { }
            System.exit(2);
        } catch (Throwable invalid) {
            if (shared) try { failure(invalid instanceof ImageFailure typed ? typed : new ImageFailure(FORMAT), scoped); } catch (IOException ignored) { }
            System.exit(1);
        }
    }
    private static void failure(ImageFailure failure, boolean scoped) throws IOException {
        var stdout = new DataOutputStream(System.out);
        if (scoped) ScopedImageProtocol.failure(stdout, failure);
        else { stdout.writeInt(-460); stdout.writeInt(failure.reason().ordinal()); stdout.writeInt(failure.retryAfterSeconds()); }
        stdout.flush();
    }
    private static final class LowResolution extends RuntimeException { }
    static BufferedImage transform(BufferedImage image, int orientation) {
        int width = image.getWidth(), height = image.getHeight();
        boolean swapped = orientation >= 5 && orientation <= 8;
        int orientedWidth = swapped ? height : width, orientedHeight = swapped ? width : height;
        double scale = Math.min(1.0, (double) ImageLimits.LONG_SIDE / Math.max(orientedWidth, orientedHeight));
        int outWidth = Math.max(1, (int) Math.round(orientedWidth * scale)), outHeight = Math.max(1, (int) Math.round(orientedHeight * scale));
        var output = new BufferedImage(outWidth, outHeight, BufferedImage.TYPE_INT_ARGB);
        var transform = new AffineTransform();
        transform.scale((double) outWidth / orientedWidth, (double) outHeight / orientedHeight);
        switch (orientation) {
            case 2 -> { transform.translate(width, 0); transform.scale(-1, 1); }
            case 3 -> { transform.translate(width, height); transform.rotate(Math.PI); }
            case 4 -> { transform.translate(0, height); transform.scale(1, -1); }
            case 5 -> { transform.rotate(Math.PI / 2); transform.scale(1, -1); }
            case 6 -> { transform.translate(height, 0); transform.rotate(Math.PI / 2); }
            case 7 -> { transform.translate(height, width); transform.rotate(Math.PI / 2); transform.scale(-1, 1); }
            case 8 -> { transform.translate(0, width); transform.rotate(-Math.PI / 2); }
            default -> { }
        }
        Graphics2D graphics = output.createGraphics();
        try {
            graphics.setRenderingHint(RenderingHints.KEY_INTERPOLATION, RenderingHints.VALUE_INTERPOLATION_BICUBIC);
            graphics.drawImage(image, transform, null);
        } finally { graphics.dispose(); }
        return output;
    }
    private static String format(byte[] data) throws IOException {
        if (data.length >= 3 && (data[0] & 255) == 255 && (data[1] & 255) == 216 && (data[2] & 255) == 255) return "jpeg";
        if (data.length >= 8 && data[0] == (byte)137 && text(data, 1, 3).equals("PNG") && data[4] == 13 && data[5] == 10 && data[6] == 26 && data[7] == 10) return "png";
        if (data.length >= 12 && text(data, 0, 4).equals("RIFF") && text(data, 8, 4).equals("WEBP")) return "webp";
        throw new IOException();
    }
    private static boolean animated(byte[] data, String format) throws IOException {
        if (format.equals("jpeg")) return false;
        for (int offset = format.equals("png") ? 8 : 12; offset + 8 <= data.length;) {
            int length = integer(data, offset, format.equals("png") ? ByteOrder.BIG_ENDIAN : ByteOrder.LITTLE_ENDIAN);
            String type = text(data, offset + (format.equals("png") ? 4 : 0), 4);
            if (format.equals("webp")) length = integer(data, offset + 4, ByteOrder.LITTLE_ENDIAN);
            if (length < 0 || (long) offset + 8 + length > data.length) throw new IOException();
            if (type.equals("acTL") || type.equals("ANIM") || type.equals("ANMF")) return true;
            if (type.equals("VP8X") && length > 0 && (data[offset + 8] & 2) != 0) return true;
            offset += 8 + length + (format.equals("png") ? 4 : (length & 1));
        }
        return false;
    }
    private static int orientation(byte[] data) throws IOException {
        String format = format(data);
        if (format.equals("jpeg")) {
            for (int offset = 2; offset + 4 <= data.length;) {
                if ((data[offset] & 255) != 255) break;
                int marker = data[offset + 1] & 255;
                if (marker == 218 || marker == 217) break;
                if (marker == 255) { offset++; continue; }
                if (marker == 1 || marker >= 208 && marker <= 215) { offset += 2; continue; }
                int length = (data[offset + 2] & 255) * 256 + (data[offset + 3] & 255);
                if (length < 2 || (long) offset + 2 + length > data.length) throw new IOException();
                if (marker == 225 && length >= 8 && text(data, offset + 4, 6).equals("Exif\0\0")) return tiffOrientation(data, offset + 10, length - 8);
                offset += 2 + length;
            }
        } else {
            for (int offset = format.equals("png") ? 8 : 12; offset + 8 <= data.length;) {
                boolean png = format.equals("png");
                int length = integer(data, offset + (png ? 0 : 4), png ? ByteOrder.BIG_ENDIAN : ByteOrder.LITTLE_ENDIAN);
                if (length < 0 || (long) offset + 8 + length > data.length) throw new IOException();
                String type = text(data, offset + (png ? 4 : 0), 4);
                if (type.equals("eXIf") || type.equals("EXIF")) {
                    int start = offset + 8;
                    if (length >= 6 && text(data, start, 6).equals("Exif\0\0")) { start += 6; length -= 6; }
                    return tiffOrientation(data, start, length);
                }
                offset += 8 + length + (png ? 4 : (length & 1));
            }
        }
        return 1;
    }
    private static int tiffOrientation(byte[] data, int start, int length) throws IOException {
        if (length < 8) throw new IOException();
        String order = text(data, start, 2);
        if (!order.equals("II") && !order.equals("MM")) throw new IOException();
        ByteBuffer tiff = ByteBuffer.wrap(data, start, length).slice().order(order.equals("II") ? ByteOrder.LITTLE_ENDIAN : ByteOrder.BIG_ENDIAN);
        if (tiff.getShort(2) != 42) throw new IOException();
        int offset = tiff.getInt(4);
        if (offset < 8 || offset > length - 2) throw new IOException();
        int count = Short.toUnsignedInt(tiff.getShort(offset));
        if ((long) offset + 2 + 12L * count > length) throw new IOException();
        for (int i = 0; i < count; i++) {
            int entry = offset + 2 + i * 12;
            if (Short.toUnsignedInt(tiff.getShort(entry)) == 0x112) {
                if (tiff.getShort(entry + 2) != 3 || tiff.getInt(entry + 4) != 1) throw new IOException();
                int value = Short.toUnsignedInt(tiff.getShort(entry + 8));
                if (value < 1 || value > 8) throw new IOException();
                return value;
            }
        }
        return 1;
    }
    private static int integer(byte[] data, int start, ByteOrder order) { return ByteBuffer.wrap(data, start, 4).order(order).getInt(); }
    private static String text(byte[] data, int start, int length) { return new String(data, start, length, StandardCharsets.ISO_8859_1); }
}
