package com.pinpop.placeimage.infrastructure.codec;

import static org.assertj.core.api.Assertions.*;
import java.awt.Color;
import java.awt.image.BufferedImage;
import java.io.ByteArrayOutputStream;
import java.time.Duration;
import java.nio.charset.StandardCharsets;
import javax.imageio.ImageIO;
import com.pinpop.placeimage.application.port.out.ImageFailure;
import org.junit.jupiter.api.Test;

class ProcessImageCodecTest {
    @Test void actualPackagedChildEncodesSingleBoundedWebpAndDoesNotUpscale() throws Exception {
        try (var codec = new ProcessImageCodec()) {
            for (String format : new String[]{"png", "jpeg"}) {
                for (int width : new int[]{48, 1600}) {
                    byte[] input = image(width, 24, format);
                    long started = System.nanoTime();
                    var output = codec.encode(input, Duration.ofSeconds(5));
                    assertThat(Duration.ofNanos(System.nanoTime() - started)).isLessThan(Duration.ofSeconds(5));
                    assertThat(output.inputByteCount()).isEqualTo(input.length);
                    assertThat(output.width()).isEqualTo(Math.min(1280, width));
                    assertThat(output.height()).isBetween(1, 24);
                    assertThat(output.bytes()).hasSizeLessThan(1024 * 1024);
                    assertThat(new String(output.bytes(), 0, 4, StandardCharsets.US_ASCII)).isEqualTo("RIFF");
                    assertThat(new String(output.bytes(), 8, 4, StandardCharsets.US_ASCII)).isEqualTo("WEBP");
                    // Static WebP input goes through the same actual decoder and encoder.
                    var reencoded = codec.encode(output.bytes(), Duration.ofSeconds(5));
                    assertThat(reencoded.width()).isEqualTo(output.width());
                    assertThat(reencoded.inputByteCount()).isEqualTo(output.bytes().length);
                }
            }
        }
    }
    @Test void malformedUnsupportedAndExpiredCandidatesFailWithoutRawError() throws Exception {
        try (var codec = new ProcessImageCodec()) {
            assertThatThrownBy(() -> codec.encode("private-image-sentinel".getBytes(StandardCharsets.UTF_8), Duration.ofSeconds(5)))
                    .isInstanceOf(ImageFailure.class).hasMessage("CODEC").hasNoCause();
            assertThatThrownBy(() -> codec.encode(image(20, 20, "png"), Duration.ZERO)).hasMessage("TIMEOUT");
            assertThatThrownBy(() -> codec.encode(new byte[8 * 1024 * 1024 + 1], Duration.ofSeconds(5))).hasMessage("INPUT_LIMIT");
        }
    }
    @Test void allEightOrientationsHaveCorrectDimensionsAndPixelPlacement() {
        var image = new BufferedImage(2, 3, BufferedImage.TYPE_INT_RGB);
        image.setRGB(0, 0, Color.RED.getRGB()); image.setRGB(1, 0, Color.GREEN.getRGB());
        image.setRGB(0, 2, Color.BLUE.getRGB()); image.setRGB(1, 2, Color.WHITE.getRGB());
        int[][] corners = {{Color.RED.getRGB(), Color.WHITE.getRGB()}, {Color.GREEN.getRGB(), Color.BLUE.getRGB()},
                {Color.WHITE.getRGB(), Color.RED.getRGB()}, {Color.BLUE.getRGB(), Color.GREEN.getRGB()},
                {Color.RED.getRGB(), Color.WHITE.getRGB()}, {Color.BLUE.getRGB(), Color.GREEN.getRGB()},
                {Color.WHITE.getRGB(), Color.RED.getRGB()}, {Color.GREEN.getRGB(), Color.BLUE.getRGB()}};
        for (int orientation = 1; orientation <= 8; orientation++) {
            var output = ImageCodecProcess.transform(image, orientation);
            assertThat(output.getWidth()).isEqualTo(orientation >= 5 ? 3 : 2);
            assertThat(output.getHeight()).isEqualTo(orientation >= 5 ? 2 : 3);
            assertThat(output.getRGB(0, 0)).isEqualTo(corners[orientation - 1][0]);
            assertThat(output.getRGB(output.getWidth() - 1, output.getHeight() - 1)).isEqualTo(corners[orientation - 1][1]);
        }
    }
    @Test void embeddedExifIsAppliedAndStrippedFromStoredWebp() throws Exception {
        byte[] jpeg=image(48,24,"jpeg");
        var exif=java.nio.ByteBuffer.allocate(32).order(java.nio.ByteOrder.LITTLE_ENDIAN);
        exif.put(new byte[]{'E','x','i','f',0,0,'I','I'}).putShort((short)42).putInt(8).putShort((short)1)
            .putShort((short)0x112).putShort((short)3).putInt(1).putShort((short)6).putShort((short)0).putInt(0);
        var bytes=new ByteArrayOutputStream();bytes.write(jpeg,0,2);bytes.write(new byte[]{(byte)255,(byte)225,0,34});bytes.write(exif.array());bytes.write(jpeg,2,jpeg.length-2);
        try(var codec=new ProcessImageCodec()) {
            var output=codec.encode(bytes.toByteArray(),Duration.ofSeconds(5));
            assertThat(output.width()).isEqualTo(24);assertThat(output.height()).isEqualTo(48);
            String wire=new String(output.bytes(),StandardCharsets.ISO_8859_1);
            assertThat(wire).doesNotContain("EXIF","XMP ","ICCP");
        }
    }
    @Test void decoderPixelLimitAnimationAndForcedTimeoutAreClosedFailures() throws Exception {
        try(var codec=new ProcessImageCodec()) {
            byte[] oversized=image(5001,5000,"png");
            assertThatThrownBy(()->codec.encode(oversized,Duration.ofSeconds(5))).isInstanceOf(ImageFailure.class).hasMessage("CODEC");
            var valid=codec.encode(image(20,20,"png"),Duration.ofSeconds(5)).bytes();
            var animated=new ByteArrayOutputStream();animated.write(valid);animated.write(new byte[]{'A','N','I','M',0,0,0,0});
            assertThatThrownBy(()->codec.encode(animated.toByteArray(),Duration.ofSeconds(5))).isInstanceOf(ImageFailure.class);
            long began=System.nanoTime();
            assertThatThrownBy(()->codec.encode(image(48,24,"png"),Duration.ofMillis(1))).hasMessage("TIMEOUT");
            assertThat(Duration.ofNanos(System.nanoTime()-began)).isLessThan(Duration.ofSeconds(1));
            // A killed child releases its single permit; the next legitimate conversion remains usable.
            assertThat(codec.encode(image(48,24,"png"),Duration.ofSeconds(5)).width()).isEqualTo(48);
        }
    }
    @Test void maximumDecodedPixelsFitTheFixedChildHeap() throws Exception {
        try(var codec=new ProcessImageCodec()) {
            var output=codec.encode(image(5000,5000,"jpeg"),Duration.ofSeconds(5));
            assertThat(output.width()).isEqualTo(1280);assertThat(output.height()).isEqualTo(1280);
        }
    }
    private static byte[] image(int width, int height, String format) throws Exception {
        var image = new BufferedImage(width, height, BufferedImage.TYPE_INT_RGB);
        var graphics = image.createGraphics(); graphics.setColor(Color.ORANGE); graphics.fillRect(0, 0, width, height); graphics.dispose();
        var bytes = new ByteArrayOutputStream(); assertThat(ImageIO.write(image, format, bytes)).isTrue(); return bytes.toByteArray();
    }
}
