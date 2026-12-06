package com.pinpop.placeimage.bootstrap.worker;

import com.pinpop.placeimage.application.port.in.PlaceImages;
import com.pinpop.placeimage.application.port.out.*;
import com.pinpop.placeimage.infrastructure.codec.ProcessImageCodec;
import java.net.URI;
import java.time.Duration;
import java.util.List;
import java.util.UUID;
import java.util.concurrent.atomic.AtomicInteger;
import org.junit.jupiter.api.Test;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.jdbc.support.JdbcTransactionManager;
import static org.assertj.core.api.Assertions.*;
import static org.mockito.Mockito.*;

class PlaceImageWorkerFactoryTest {
    @Test void neutralUsesTheExistingDirectCodecWhileLegacyAndResourceOwnershipStaySeparate() {
        var jdbc=mock(JdbcClient.class); var manager=mock(JdbcTransactionManager.class); var codec=mock(ProcessImageCodec.class);
        var store=mock(ImageObjectStore.class); var closed=new AtomicInteger();
        var runtime=PlaceImageWorkerFactory.create(jdbc,manager,codec,store,closed::incrementAndGet,ImageCollectionObserver.noop());
        URI original=URI.create("https://images.example.org/image.jpg"); Duration budget=Duration.ofSeconds(2);
        runtime.neutralResources().processor().fetchAndEncode(original,budget);
        verify(codec).fetchAndEncodeNaverDirect(original,budget); verify(codec,never()).fetchAndEncode(any(),any());
        verifyNoInteractions(jdbc,manager,store);
        runtime.close(); verify(codec).close(); assertThat(closed).hasValue(1);
        assertThat(runtime.neutralResources()).isNull(); assertThat(runtime.isReady()).isFalse();
        assertThat(runtime.collect(UUID.randomUUID(),UUID.randomUUID(),List.of()).status()).isEqualTo(PlaceImages.Status.SKIPPED);
    }
    @Test void aTestOnlyBoundedProcessorDoesNotReplaceTheCodecOrTransactionalCollection() {
        var jdbc=mock(JdbcClient.class); var manager=mock(JdbcTransactionManager.class); var codec=mock(ProcessImageCodec.class);
        var testProcessor=mock(ImageAssetProcessor.class);var store=mock(ImageObjectStore.class);
        try(var runtime=PlaceImageWorkerFactory.create(jdbc,manager,codec,store,()->{},ImageCollectionObserver.noop(),testProcessor)) {
            assertThat(runtime.neutralResources().processor()).isSameAs(testProcessor);
            runtime.neutralResources().store().put("place-images/v1/00000000-0000-4000-8000-000000000001.webp",new byte[]{1},Duration.ofSeconds(1));
            verify(store).put(anyString(),any(),any());verifyNoInteractions(jdbc,manager,testProcessor);
        }
        verify(codec).close();
    }
    @Test void actualPublicCodecBarrierConfirmsExitWithoutStoringTheProbe(@org.junit.jupiter.api.io.TempDir java.nio.file.Path root) throws Exception {
        var runtime=new LocalLiveImageRuntime(mock(JdbcClient.class),mock(JdbcTransactionManager.class),root,(key,path)->{throw new AssertionError("cleanup must not store a photo");},null);
        runtime.close();runtime.close();assertThat(runtime.closed()).isTrue();
        try(var files=java.nio.file.Files.list(root)){assertThat(files.toList()).isEmpty();}
    }
    @Test void failedCodecBarrierClosesResourcesAndNeverBecomesConfirmedOnRepeat(@org.junit.jupiter.api.io.TempDir java.nio.file.Path root) throws Exception {
        var failure=new ImageFailure(ImageFailure.Reason.TIMEOUT);
        try(var codecs=mockConstruction(ProcessImageCodec.class,(codec,context)->when(codec.encode(any(),any())).thenThrow(failure))) {
            var runtime=new LocalLiveImageRuntime(mock(JdbcClient.class),mock(JdbcTransactionManager.class),root,(key,path)->{},null);
            assertThatThrownBy(runtime::close).isSameAs(failure);assertThat(runtime.closed()).isFalse();
            assertThatThrownBy(runtime::close).isSameAs(failure);assertThat(runtime.closed()).isFalse();
            verify(codecs.constructed().getFirst(),times(1)).encode(any(),any());verify(codecs.constructed().getFirst(),times(1)).close();
        }
    }
    @Test void interruptedCodecBarrierRemainsUnconfirmed(@org.junit.jupiter.api.io.TempDir java.nio.file.Path root) throws Exception {
        try(var codecs=mockConstruction(ProcessImageCodec.class)) {
            var runtime=new LocalLiveImageRuntime(mock(JdbcClient.class),mock(JdbcTransactionManager.class),root,(key,path)->{},null);
            try {
                Thread.currentThread().interrupt();assertThatThrownBy(runtime::close).hasMessageContaining("UNCONFIRMED");assertThat(Thread.currentThread().isInterrupted()).isTrue();
            } finally {Thread.interrupted();}
            assertThat(runtime.closed()).isFalse();assertThatThrownBy(runtime::close).hasMessageContaining("UNCONFIRMED");
            verify(codecs.constructed().getFirst(),never()).encode(any(),any());verify(codecs.constructed().getFirst(),times(1)).close();
        }
    }
    @Test void concurrentAndRepeatedCloseShareOneBarrierAndOneResourceClose(@org.junit.jupiter.api.io.TempDir java.nio.file.Path root) throws Exception {
        var entered=new java.util.concurrent.CountDownLatch(1);var release=new java.util.concurrent.CountDownLatch(1);
        try(var codecs=mockConstruction(ProcessImageCodec.class,(codec,context)->when(codec.encode(any(),any())).thenAnswer(call->{entered.countDown();if(!release.await(2,java.util.concurrent.TimeUnit.SECONDS))throw new AssertionError();return null;}));var tasks=java.util.concurrent.Executors.newVirtualThreadPerTaskExecutor()) {
            var runtime=new LocalLiveImageRuntime(mock(JdbcClient.class),mock(JdbcTransactionManager.class),root,(key,path)->{},null);
            var first=tasks.submit(()->{runtime.close();return true;});assertThat(entered.await(2,java.util.concurrent.TimeUnit.SECONDS)).isTrue();
            var second=tasks.submit(()->{runtime.close();return true;});assertThat(second.isDone()).isFalse();release.countDown();
            assertThat(first.get(2,java.util.concurrent.TimeUnit.SECONDS)).isTrue();assertThat(second.get(2,java.util.concurrent.TimeUnit.SECONDS)).isTrue();runtime.close();
            verify(codecs.constructed().getFirst(),times(1)).encode(any(),any());verify(codecs.constructed().getFirst(),times(1)).close();assertThat(runtime.closed()).isTrue();
        } finally {release.countDown();}
    }
    @Test void closeWaitsForOwnedOperationAndRejectsNewCallsBeforeTheBarrier() throws Exception {
        var entered=new java.util.concurrent.CountDownLatch(1);var release=new java.util.concurrent.CountDownLatch(1);var probed=new AtomicInteger();
        var guard=new LocalLiveImageRuntime.CodecShutdownBarrier((uri,budget)->{entered.countDown();try{if(!release.await(2,java.util.concurrent.TimeUnit.SECONDS))throw new AssertionError();}catch(InterruptedException e){throw new AssertionError(e);}return null;});
        try(var tasks=java.util.concurrent.Executors.newVirtualThreadPerTaskExecutor()) {
            var operation=tasks.submit(()->guard.fetchAndEncode(URI.create("https://images.example.org/a.png"),Duration.ofSeconds(2)));assertThat(entered.await(2,java.util.concurrent.TimeUnit.SECONDS)).isTrue();
            var close=tasks.submit(()->{guard.confirmStopped(left->{assertThat(left).isPositive().isLessThan(Duration.ofSeconds(2));probed.incrementAndGet();},Duration.ofSeconds(2));return true;});
            long deadline=System.nanoTime()+java.util.concurrent.TimeUnit.SECONDS.toNanos(1);while(!guard.closing()&&System.nanoTime()<deadline)Thread.onSpinWait();assertThat(guard.closing()).isTrue();
            assertThatThrownBy(()->guard.fetchAndEncode(URI.create("https://images.example.org/b.png"),Duration.ofSeconds(1))).isInstanceOf(ImageFailure.class);assertThat(probed).hasValue(0);
            release.countDown();operation.get(2,java.util.concurrent.TimeUnit.SECONDS);assertThat(close.get(2,java.util.concurrent.TimeUnit.SECONDS)).isTrue();assertThat(probed).hasValue(1);
        } finally {release.countDown();}
    }
    @Test void lockTimeoutNeverRunsTheTerminationProbe() throws Exception {
        var entered=new java.util.concurrent.CountDownLatch(1);var release=new java.util.concurrent.CountDownLatch(1);var probed=new AtomicInteger();
        var guard=new LocalLiveImageRuntime.CodecShutdownBarrier((uri,budget)->{entered.countDown();try{release.await();}catch(InterruptedException e){throw new AssertionError(e);}return null;});
        try(var tasks=java.util.concurrent.Executors.newVirtualThreadPerTaskExecutor()) {
            var operation=tasks.submit(()->guard.fetchAndEncode(URI.create("https://images.example.org/a.png"),Duration.ofSeconds(2)));assertThat(entered.await(2,java.util.concurrent.TimeUnit.SECONDS)).isTrue();
            assertThatThrownBy(()->guard.confirmStopped(left->probed.incrementAndGet(),Duration.ofMillis(10))).hasMessageContaining("UNCONFIRMED");assertThat(probed).hasValue(0);
            release.countDown();operation.get(2,java.util.concurrent.TimeUnit.SECONDS);
        } finally {release.countDown();}
    }
    @Test void actualStoreDrainWaitsForRegistrationAfterBoundedCallerCancellation(@org.junit.jupiter.api.io.TempDir java.nio.file.Path root) throws Exception {
        var entered=new java.util.concurrent.CountDownLatch(1);var release=new java.util.concurrent.CountDownLatch(1);var registered=new AtomicInteger();
        String key="place-images/v1/00000000-0000-4000-8000-000000000001.webp";
        try(var codecs=mockConstruction(ProcessImageCodec.class);var tasks=java.util.concurrent.Executors.newVirtualThreadPerTaskExecutor()) {
            var runtime=new LocalLiveImageRuntime(mock(JdbcClient.class),mock(JdbcTransactionManager.class),root,(name,path)->{entered.countDown();awaitStoreRelease(release);registered.incrementAndGet();},null);
            try(var bounded=new BoundedImageObjectStore(runtime.storeShutdown)) {
                var cancelled=new java.util.concurrent.CompletableFuture<Boolean>();
                Thread caller=Thread.ofVirtual().start(()->{try{bounded.put(key,new byte[]{1},Duration.ofSeconds(5));cancelled.complete(false);}catch(ImageFailure failure){cancelled.complete(failure.reason()==ImageFailure.Reason.CANCELLED&&Thread.currentThread().isInterrupted());}});
                try {
                    assertThat(entered.await(2,java.util.concurrent.TimeUnit.SECONDS)).isTrue();caller.interrupt();assertThat(cancelled.get(2,java.util.concurrent.TimeUnit.SECONDS)).isTrue();
                    var close=tasks.submit(()->{runtime.close();return true;});
                    long deadline=System.nanoTime()+java.util.concurrent.TimeUnit.SECONDS.toNanos(1);while(!runtime.storeShutdown.closing()&&System.nanoTime()<deadline)Thread.onSpinWait();
                    assertThat(runtime.storeShutdown.closing()).isTrue();assertThat(close.isDone()).isFalse();assertThat(runtime.closed()).isFalse();assertThat(registered).hasValue(0);
                    assertThatThrownBy(()->runtime.storeShutdown.put(key,new byte[]{2},Duration.ofSeconds(1))).hasMessage("CANCELLED");
                    release.countDown();assertThat(close.get(2,java.util.concurrent.TimeUnit.SECONDS)).isTrue();assertThat(runtime.closed()).isTrue();assertThat(registered).hasValue(1);
                    assertThat(java.nio.file.Files.readAllBytes(root.resolve(key))).containsExactly((byte)1);runtime.close();
                } finally {release.countDown();caller.interrupt();}
            } finally {release.countDown();}
        } finally {release.countDown();}
    }
    @Test void activeStoreTimeoutAndInterruptRemainUnconfirmedAndAdmissionStaysClosed() throws Exception {
        var entered=new java.util.concurrent.CountDownLatch(1);var release=new java.util.concurrent.CountDownLatch(1);
        var guard=new LocalLiveImageRuntime.StoreShutdownBarrier((key,bytes,left)->{entered.countDown();awaitStoreRelease(release);});
        try(var tasks=java.util.concurrent.Executors.newVirtualThreadPerTaskExecutor()) {
            var put=tasks.submit(()->guard.put("opaque",new byte[]{1},Duration.ofSeconds(2)));assertThat(entered.await(2,java.util.concurrent.TimeUnit.SECONDS)).isTrue();
            try {
                assertThatThrownBy(()->guard.confirmStopped(System.nanoTime()+java.util.concurrent.TimeUnit.MILLISECONDS.toNanos(20))).hasMessageContaining("UNCONFIRMED");
                assertThatThrownBy(()->guard.put("opaque",new byte[]{1},Duration.ofSeconds(1))).hasMessage("CANCELLED");
                Thread.currentThread().interrupt();
                try{assertThatThrownBy(()->guard.confirmStopped(System.nanoTime()+java.util.concurrent.TimeUnit.SECONDS.toNanos(1))).hasMessageContaining("UNCONFIRMED");assertThat(Thread.currentThread().isInterrupted()).isTrue();}
                finally{Thread.interrupted();}
            } finally {release.countDown();}
            put.get(2,java.util.concurrent.TimeUnit.SECONDS);
        } finally {release.countDown();}
    }
    @Test void codecAndStoreShareOneAbsoluteCleanupDeadline() throws Exception {
        var entered=new java.util.concurrent.CountDownLatch(1);var release=new java.util.concurrent.CountDownLatch(1);
        var store=new LocalLiveImageRuntime.StoreShutdownBarrier((key,bytes,left)->{entered.countDown();awaitStoreRelease(release);});
        var codec=new LocalLiveImageRuntime.CodecShutdownBarrier((uri,left)->null);
        try(var tasks=java.util.concurrent.Executors.newVirtualThreadPerTaskExecutor()) {
            var put=tasks.submit(()->store.put("opaque",new byte[]{1},Duration.ofSeconds(2)));assertThat(entered.await(2,java.util.concurrent.TimeUnit.SECONDS)).isTrue();
            try {
                long began=System.nanoTime(),deadline=began+java.util.concurrent.TimeUnit.MILLISECONDS.toNanos(100);
                codec.confirmStopped(left->java.util.concurrent.locks.LockSupport.parkNanos(java.util.concurrent.TimeUnit.MILLISECONDS.toNanos(40)),deadline);
                assertThatThrownBy(()->store.confirmStopped(deadline)).hasMessageContaining("UNCONFIRMED");
                assertThat(java.util.concurrent.TimeUnit.NANOSECONDS.toMillis(System.nanoTime()-began)).isLessThan(1000);
            } finally {release.countDown();}
            put.get(2,java.util.concurrent.TimeUnit.SECONDS);
        } finally {release.countDown();}
    }
    private static void awaitStoreRelease(java.util.concurrent.CountDownLatch release) {
        long deadline=System.nanoTime()+java.util.concurrent.TimeUnit.SECONDS.toNanos(5);
        while(release.getCount()>0&&System.nanoTime()<deadline)try{if(release.await(20,java.util.concurrent.TimeUnit.MILLISECONDS))return;}catch(InterruptedException ignored){}
        if(release.getCount()>0)throw new AssertionError("owned store fixture did not finish");
    }
}
