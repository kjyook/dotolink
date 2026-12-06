package com.pinpop.placeimage.infrastructure.codec;

import java.awt.Color;
import java.awt.image.BufferedImage;
import java.io.ByteArrayOutputStream;
import java.nio.*;
import java.nio.charset.StandardCharsets;
import java.time.Duration;
import javax.imageio.ImageIO;
import org.junit.jupiter.api.Test;
import com.pinpop.placeimage.domain.ImageQualityRejection;
import com.pinpop.placeimage.application.port.out.ImageFailure;
import static org.assertj.core.api.Assertions.*;

class NaverDirectImageCodecTest {
    private static final Duration LIMIT = Duration.ofSeconds(5);
    @Test void sourceShortSide319IsExcluded320PassesBeforeDownscaleAndLegacyIsPreserved() throws Exception {
        try (var codec = new ProcessImageCodec()) {
            assertThatThrownBy(() -> codec.encodeNaverDirect(image(319, 600, "png"), LIMIT)).isInstanceOf(ImageQualityRejection.class).hasMessage("LOW_RESOLUTION").hasNoCause();
            assertThat(codec.encodeNaverDirect(image(320, 600, "png"), LIMIT).width()).isEqualTo(320);
            var panorama = codec.encodeNaverDirect(image(4000, 320, "png"), LIMIT);
            assertThat(panorama.width()).isEqualTo(1280); assertThat(panorama.height()).isEqualTo(102);
            assertThat(codec.encode(image(80, 80, "png"), LIMIT).width()).isEqualTo(80);
        }
    }
    @Test void actualChildAppliesOrientationAndRemovesExifAndMpfFromFirstMpoFrame() throws Exception {
        byte[] first = withExif(image(640, 320, "jpeg")); byte[] second = image(400, 400, "jpeg");
        byte[] mpf = mpf(first.length + 90, second.length);
        var input = new ByteArrayOutputStream(); input.write(first, 0, 2); input.write(new byte[]{(byte)255, (byte)226, 0, 88}); input.write(mpf);
        input.write(first, 2, first.length - 2); input.write(second);
        try (var codec = new ProcessImageCodec()) {
            var encoded = codec.encodeNaverDirect(input.toByteArray(), LIMIT);
            assertThat(encoded.width()).isEqualTo(320); assertThat(encoded.height()).isEqualTo(640);
            assertThat(encoded.inputByteCount()).isEqualTo(input.size());
            assertThat(new String(encoded.bytes(), StandardCharsets.ISO_8859_1)).doesNotContain("EXIF", "MPF", "XMP ", "ICCP");
            byte[] broken = input.toByteArray(); broken[0] = 0;
            assertThatThrownBy(() -> codec.encodeNaverDirect(broken, LIMIT)).isInstanceOf(ImageFailure.class);
        }
    }
    @Test void staticWebpAcceptedButGifApngAndAnimatedWebpAreRejected() throws Exception {
        try (var codec = new ProcessImageCodec()) {
            byte[] staticWebp = codec.encodeNaverDirect(image(320, 320, "png"), LIMIT).bytes();
            assertThat(codec.encodeNaverDirect(staticWebp, LIMIT).width()).isEqualTo(320);
            assertThatThrownBy(() -> codec.encodeNaverDirect(image(320, 320, "gif"), LIMIT)).isInstanceOf(ImageFailure.class);
            byte[] png = image(320, 320, "png");
            var apng = new ByteArrayOutputStream(); apng.write(png, 0, 33); apng.write(new byte[]{0,0,0,8,'a','c','T','L',0,0,0,1,0,0,0,0,0,0,0,0}); apng.write(png, 33, png.length - 33);
            assertThatThrownBy(() -> codec.encodeNaverDirect(apng.toByteArray(), LIMIT)).isInstanceOf(ImageFailure.class);
            var animated = new ByteArrayOutputStream(); animated.write(staticWebp); animated.write(new byte[]{'A','N','I','M',0,0,0,0});
            assertThatThrownBy(() -> codec.encodeNaverDirect(animated.toByteArray(), LIMIT)).isInstanceOf(ImageFailure.class);
        }
    }
    private static byte[] image(int width, int height, String format) throws Exception {
        var image = new BufferedImage(width, height, BufferedImage.TYPE_INT_RGB);
        var graphics = image.createGraphics(); graphics.setColor(Color.ORANGE); graphics.fillRect(0, 0, width, height); graphics.dispose();
        var bytes = new ByteArrayOutputStream(); assertThat(ImageIO.write(image, format, bytes)).isTrue(); image.flush(); return bytes.toByteArray();
    }
    private static byte[] withExif(byte[] jpeg) throws Exception {
        var exif = ByteBuffer.allocate(32).order(ByteOrder.LITTLE_ENDIAN);
        exif.put(new byte[]{'E','x','i','f',0,0,'I','I'}).putShort((short)42).putInt(8).putShort((short)1)
            .putShort((short)0x112).putShort((short)3).putInt(1).putShort((short)6).putShort((short)0).putInt(0);
        var bytes = new ByteArrayOutputStream(); bytes.write(jpeg, 0, 2); bytes.write(new byte[]{(byte)255,(byte)225,0,34}); bytes.write(exif.array()); bytes.write(jpeg, 2, jpeg.length - 2);
        return bytes.toByteArray();
    }
    private static byte[] mpf(int firstSize, int secondSize) {
        var mpf = ByteBuffer.allocate(86).order(ByteOrder.LITTLE_ENDIAN);
        mpf.put(new byte[]{'M','P','F',0,'I','I'}).putShort((short)42).putInt(8).putShort((short)3);
        mpf.putShort((short)0xb000).putShort((short)7).putInt(4).put(new byte[]{'0','1','0','0'});
        mpf.putShort((short)0xb001).putShort((short)4).putInt(1).putInt(2);
        mpf.putShort((short)0xb002).putShort((short)7).putInt(32).putInt(50).putInt(0);
        mpf.putInt(0x20030000).putInt(firstSize).putInt(0).putShort((short)0).putShort((short)0);
        mpf.putInt(0x00020002).putInt(secondSize).putInt(firstSize - 10).putShort((short)0).putShort((short)0);
        return mpf.array();
    }
}
