package com.pinpop.placeimage.infrastructure.codec;
import com.pinpop.placeimage.application.port.out.ImageFailure;
import java.awt.image.BufferedImage;
import java.io.ByteArrayOutputStream;
import java.time.Duration;
import java.util.*;
import java.util.concurrent.*;
import javax.imageio.ImageIO;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;
import static org.assertj.core.api.Assertions.*;
class SharedPhotoCodecTest {
    @Test void actualChildReturnsTypedBoundedFailuresAndAcceptsFallbackWithoutUpscaling()throws Exception{
        try(var codec=new ProcessImageCodec()){
            assertThatThrownBy(()->codec.encodeShared(new byte[]{1,2,3},Duration.ofSeconds(30))).isInstanceOf(ImageFailure.class).hasMessage("FORMAT").hasNoCause();
            assertThatThrownBy(()->codec.encodeShared(image(159),Duration.ofSeconds(30))).hasMessage("LOW_RESOLUTION");
            for(int size:List.of(160,240,319,320,640)){
                var encoded=codec.encodeShared(image(size),Duration.ofSeconds(30));
                assertThat(encoded.width()).isEqualTo(size);assertThat(encoded.height()).isEqualTo(size);
                assertThat(encoded.bytes()).hasSizeLessThanOrEqualTo(1048576);
            }
            assertThatThrownBy(()->codec.encodeNaverDirect(image(240),Duration.ofSeconds(5))).isInstanceOf(com.pinpop.placeimage.domain.ImageQualityRejection.class);
        }
    }
    @ParameterizedTest @ValueSource(ints={5,10})
    void concurrentPlacesSurviveMoreThanFiveSecondsOfFairQueueWait(int count)throws Exception{
        try(var codec=new ProcessImageCodec();var executor=Executors.newVirtualThreadPerTaskExecutor()){
            var field=ProcessImageCodec.class.getDeclaredField("sharedCapacity");field.setAccessible(true);var permits=(Semaphore)field.get(codec);
            assertThat(permits.isFair()).isTrue();permits.acquire(2);
            var timing=new java.util.concurrent.CopyOnWriteArrayList<Duration>();codec.withTimingObserver((queue,processing)->timing.add(queue));
            var futures=new ArrayList<Future<com.pinpop.placeimage.application.port.out.ImageCodec.Encoded>>();byte[] input=image(640);
            for(int i=0;i<count;i++)futures.add(executor.submit(()->codec.encodeShared(input,Duration.ofSeconds(30))));
            long until=System.nanoTime()+Duration.ofSeconds(2).toNanos();while(permits.getQueueLength()<count&&System.nanoTime()<until)Thread.sleep(10);
            try{assertThat(permits.getQueueLength()).isEqualTo(count);
            Thread.sleep(5100);assertThat(futures).noneMatch(Future::isDone);
            }finally{permits.release(2);}
            var childrenField=ProcessImageCodec.class.getDeclaredField("children");childrenField.setAccessible(true);var children=(Set<Process>)childrenField.get(codec);
            var sampling=new java.util.concurrent.atomic.AtomicBoolean(true);var peak=new java.util.concurrent.atomic.AtomicInteger();
            var sampler=executor.submit(()->{while(sampling.get()){peak.accumulateAndGet(children.size(),Math::max);try{Thread.sleep(1);}catch(InterruptedException stopped){Thread.currentThread().interrupt();return;}}});
            try{for(var future:futures)assertThat(future.get(20,TimeUnit.SECONDS).width()).isEqualTo(640);}
            finally{sampling.set(false);sampler.get(2,TimeUnit.SECONDS);}
            assertThat(peak.get()).isBetween(1,2);assertThat(children).isEmpty();
            assertThat(permits.availablePermits()).isEqualTo(2);assertThat(timing).hasSize(count).allSatisfy(queue->assertThat(queue).isGreaterThan(Duration.ofSeconds(5)));
        }
    }
    @ParameterizedTest @org.junit.jupiter.params.provider.CsvSource({"400,4000,128,1280", "4000,400,1280,128", "600,3000,256,1280", "240,3000,102,1280"})
    void actualChildPreservesSourceQualityWhenLongSideResizeMakesOutputNarrow(int width,int height,int expectedWidth,int expectedHeight)throws Exception{
        var input=new BufferedImage(width,height,BufferedImage.TYPE_INT_RGB);var bytes=new ByteArrayOutputStream();ImageIO.write(input,"png",bytes);input.flush();
        try(var codec=new ProcessImageCodec()){
            var encoded=codec.encodeShared(bytes.toByteArray(),Duration.ofSeconds(30));
            assertThat(encoded.width()).isEqualTo(expectedWidth);assertThat(encoded.height()).isEqualTo(expectedHeight);
            assertThat(encoded.sourceShortSide()).isEqualTo(Math.min(width,height));
            assertThat(encoded.inputByteCount()).isEqualTo(bytes.size());assertThat(encoded.bytes()).hasSizeLessThanOrEqualTo(1048576);
        }
    }
    @Test void interruptAndCloseDrainWaitersAndRejectSubsequentWork()throws Exception{
        var codec=new ProcessImageCodec();
        try(var executor=Executors.newVirtualThreadPerTaskExecutor()){
            var field=ProcessImageCodec.class.getDeclaredField("sharedCapacity");field.setAccessible(true);var permits=(Semaphore)field.get(codec);permits.acquire(2);
            var future=executor.submit(()->codec.encodeShared(image(640),Duration.ofSeconds(30)));
            long until=System.nanoTime()+Duration.ofSeconds(2).toNanos();while(permits.getQueueLength()!=1&&System.nanoTime()<until)Thread.sleep(10);
            assertThat(permits.getQueueLength()).isOne();codec.close();permits.release(2);
            assertThatThrownBy(()->future.get(2,TimeUnit.SECONDS)).hasCauseInstanceOf(ImageFailure.class);
            assertThatThrownBy(()->codec.encodeShared(image(640),Duration.ofSeconds(30))).isInstanceOf(ImageFailure.class);
        }finally{codec.close();}
    }
    @ParameterizedTest @ValueSource(strings={"TIMEOUT","CANCEL","CLOSE"})
    void realHungChildIsKilledAndPermitReturnsOnlyAfterExit(String mode)throws Exception{
        try(var codec=new ProcessImageCodec();var executor=Executors.newVirtualThreadPerTaskExecutor()){
            var jarField=ProcessImageCodec.class.getDeclaredField("jar");jarField.setAccessible(true);var jar=(java.nio.file.Path)jarField.get(codec);
            String entry=BlockingPhotoCodecFixture.class.getName().replace('.','/')+".class";
            var manifest=new java.util.jar.Manifest();manifest.getMainAttributes().putValue("Manifest-Version","1.0");manifest.getMainAttributes().putValue("Main-Class",BlockingPhotoCodecFixture.class.getName());
            try(var output=new java.util.jar.JarOutputStream(java.nio.file.Files.newOutputStream(jar),manifest);var bytes=getClass().getResourceAsStream("/"+entry)){output.putNextEntry(new java.util.jar.JarEntry(entry));bytes.transferTo(output);output.closeEntry();}
            var childrenField=ProcessImageCodec.class.getDeclaredField("children");childrenField.setAccessible(true);var children=(Set<Process>)childrenField.get(codec);
            var permitsField=ProcessImageCodec.class.getDeclaredField("sharedCapacity");permitsField.setAccessible(true);var permits=(Semaphore)permitsField.get(codec);
            var future=executor.submit(()->codec.encodeShared(new byte[]{1},Duration.ofMillis(mode.equals("TIMEOUT")?500:10000)));
            long until=System.nanoTime()+Duration.ofSeconds(3).toNanos();while(children.isEmpty()&&System.nanoTime()<until)Thread.sleep(5);assertThat(children).hasSize(1);var child=children.iterator().next();assertThat(permits.availablePermits()).isEqualTo(1);
            if(mode.equals("CANCEL"))future.cancel(true);else if(mode.equals("CLOSE"))codec.close();
            assertThatThrownBy(()->future.get(3,TimeUnit.SECONDS)).isInstanceOfAny(ExecutionException.class,CancellationException.class);
            child.onExit().get(3,TimeUnit.SECONDS);until=System.nanoTime()+Duration.ofSeconds(3).toNanos();while((!children.isEmpty()||permits.availablePermits()!=2)&&System.nanoTime()<until)Thread.sleep(5);
            assertThat(child.isAlive()).isFalse();assertThat(children).isEmpty();assertThat(permits.availablePermits()).isEqualTo(2);
        }
    }
    private static byte[] image(int size)throws Exception{
        var image=new BufferedImage(size,size,BufferedImage.TYPE_INT_RGB);var output=new ByteArrayOutputStream();ImageIO.write(image,"png",output);image.flush();return output.toByteArray();
    }
}
