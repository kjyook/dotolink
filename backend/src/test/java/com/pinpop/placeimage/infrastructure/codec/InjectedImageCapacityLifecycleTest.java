package com.pinpop.placeimage.infrastructure.codec;

import com.pinpop.placeimage.application.port.out.ImageProcessCapacity;
import com.pinpop.placeimage.bootstrap.worker.ImageProcessCapacityBridge;
import com.pinpop.providerconcurrency.application.port.in.ImageResourceCapacity;
import com.pinpop.providerconcurrency.application.service.WeightedImageResourceCapacity;
import java.nio.file.*;
import java.time.Duration;
import java.util.Set;
import java.util.concurrent.*;
import java.util.concurrent.atomic.*;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;
import org.springframework.test.util.ReflectionTestUtils;
import static org.assertj.core.api.Assertions.*;

class InjectedImageCapacityLifecycleTest {
    @ParameterizedTest @ValueSource(strings={"TIMEOUT","CANCEL","CLOSE"})
    void injectedUnitsStayUnavailableUntilActualCodecChildDeath(String mode) throws Exception {
        var child = new AtomicReference<Process>();
        var reference = new AtomicReference<ProcessImageCodec>();
        var returned = new AtomicInteger();
        var premature = new AtomicBoolean();
        var waiting = new CountDownLatch(1);
        try (var common = new WeightedImageResourceCapacity(event -> {
            if (event.snapshot().ocrWaiters() == 1) waiting.countDown();
        }); var threads = Executors.newVirtualThreadPerTaskExecutor()) {
            var bridge = new ImageProcessCapacityBridge(common);
            ImageProcessCapacity observed = (deadline, permitted) -> {
                var held = bridge.acquire(deadline, permitted);
                return new ImageProcessCapacity.Lease() {
                    public void childStarted() {
                        @SuppressWarnings("unchecked") var children = (Set<Process>)ReflectionTestUtils.getField(reference.get(),"children");
                        child.set(children.iterator().next());
                        held.childStarted();
                    }
                    public void close() {
                        premature.compareAndSet(false,child.get()!=null&&child.get().isAlive());
                        returned.incrementAndGet(); held.close();
                    }
                };
            };
            try (var codec = new ProcessImageCodec(observed)) {
                reference.set(codec);
                blockingJar((Path)ReflectionTestUtils.getField(codec,"jar"));
                var result = threads.submit(() -> codec.encodeShared(new byte[]{1},Duration.ofMillis(mode.equals("TIMEOUT")?1000:10000)));
                await(() -> child.get()!=null);
                var next = threads.submit(() -> common.acquire(ImageResourceCapacity.Kind.OCR,deadline(),()->true));
                assertThat(waiting.await(2,TimeUnit.SECONDS)).isTrue();
                assertThat(child.get().isAlive()).isTrue();
                assertThat(next.isDone()).isFalse();
                if(mode.equals("CANCEL"))result.cancel(true);else if(mode.equals("CLOSE"))codec.close();
                assertThatThrownBy(()->result.get(3,TimeUnit.SECONDS)).isInstanceOfAny(ExecutionException.class,CancellationException.class);
                try(var acquired=next.get(3,TimeUnit.SECONDS)){
                    assertThat(child.get().isAlive()).isFalse();
                    assertThat(premature).isFalse();
                    assertThat(returned).hasValue(1);
                }
                codec.close();
                assertThat(returned).hasValue(1);
            }
        }
    }

    @Test void postPermitGuardFailureReturnsUnitsWithoutStartingAChildOrFetching() {
        var events = new CopyOnWriteArrayList<com.pinpop.providerconcurrency.application.port.out.ImageResourceObservationPort.Observation>();
        try(var common=new WeightedImageResourceCapacity(events::add);var codec=new ProcessImageCodec(new ImageProcessCapacityBridge(common))){
            var guardCalls=new AtomicInteger();
            var sentinel=new IllegalStateException("owned authority fixture");
            assertThatThrownBy(()->codec.fetchAndEncodeShared(java.net.URI.create("https://images.example.org/image.png"),Duration.ofSeconds(5),()->{
                guardCalls.incrementAndGet();throw sentinel;
            })).isSameAs(sentinel);
            assertThat(guardCalls).hasValue(1);
            assertThat(events).noneMatch(e->e.phase()==com.pinpop.providerconcurrency.application.port.out.ImageResourceObservationPort.Phase.CHILD_STARTED);
            assertThat(events.getLast().snapshot().units()).isZero();
            assertThat(events.getLast().childDuration()).isNull();
            assertThat((Set<?>)ReflectionTestUtils.getField(codec,"children")).isEmpty();
        }
    }

    private static void blockingJar(Path jar)throws Exception{
        String entry=BlockingPhotoCodecFixture.class.getName().replace('.','/')+".class";
        var manifest=new java.util.jar.Manifest();manifest.getMainAttributes().putValue("Manifest-Version","1.0");manifest.getMainAttributes().putValue("Main-Class",BlockingPhotoCodecFixture.class.getName());
        try(var output=new java.util.jar.JarOutputStream(Files.newOutputStream(jar),manifest);var bytes=InjectedImageCapacityLifecycleTest.class.getResourceAsStream("/"+entry)){
            output.putNextEntry(new java.util.jar.JarEntry(entry));bytes.transferTo(output);output.closeEntry();
        }
    }
    private static long deadline(){return System.nanoTime()+TimeUnit.SECONDS.toNanos(5);}
    private static void await(java.util.function.BooleanSupplier condition)throws Exception{
        long end=deadline();while(!condition.getAsBoolean()&&System.nanoTime()<end)Thread.sleep(5);assertThat(condition.getAsBoolean()).isTrue();
    }
}
