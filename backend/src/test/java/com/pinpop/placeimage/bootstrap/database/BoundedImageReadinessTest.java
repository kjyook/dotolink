package com.pinpop.placeimage.bootstrap.database;

import java.util.concurrent.*;
import java.util.concurrent.atomic.AtomicInteger;
import org.junit.jupiter.api.Test;
import org.springframework.jdbc.support.JdbcTransactionManager;
import org.springframework.transaction.support.SimpleTransactionStatus;
import static org.assertj.core.api.Assertions.*;
import static org.mockito.Mockito.*;

class BoundedImageReadinessTest {
    @Test void slowDatabaseProbeDisablesImagesAndKeepsSinglePermitUntilActualExit() throws Exception {
        var manager=mock(JdbcTransactionManager.class);when(manager.getTransaction(any())).thenAnswer(call->new SimpleTransactionStatus());
        var entered=new CountDownLatch(1);var release=new CountDownLatch(1);var exited=new CountDownLatch(1);var calls=new AtomicInteger();
        var readiness=new BoundedImageReadiness(()->{
            calls.incrementAndGet();entered.countDown();
            try { while(release.getCount()!=0) try { release.await(); } catch(InterruptedException ignored) { } return true; }
            finally { exited.countDown(); }
        },manager);
        try(var executor=Executors.newVirtualThreadPerTaskExecutor()) {
            var first=executor.submit(readiness::isReady);
            try {
                assertThat(entered.await(3,TimeUnit.SECONDS)).isTrue();
                assertThat(first.get(4,TimeUnit.SECONDS)).isFalse();
                assertThat(readiness.isReady()).isFalse();assertThat(calls).hasValue(1);
            } finally { release.countDown(); }
            assertThat(exited.await(3,TimeUnit.SECONDS)).isTrue();
        }
    }
    @Test void interruptAndDatabaseExceptionNeverPropagateIntoTextReadiness() {
        var manager=mock(JdbcTransactionManager.class);when(manager.getTransaction(any())).thenThrow(new IllegalStateException("private"));
        assertThat(new BoundedImageReadiness(()->true,manager).isReady()).isFalse();
        var calls=new AtomicInteger();Thread.currentThread().interrupt();
        try { assertThat(new BoundedImageReadiness(()->{calls.incrementAndGet();return true;},manager).isReady()).isFalse(); }
        finally { Thread.interrupted(); }
        assertThat(calls).hasValue(0);
    }
}
