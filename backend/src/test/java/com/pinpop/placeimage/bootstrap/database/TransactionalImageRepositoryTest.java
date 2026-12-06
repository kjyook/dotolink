package com.pinpop.placeimage.bootstrap.database;

import com.pinpop.placeimage.application.port.out.ImageFailure;
import com.pinpop.placeimage.application.port.out.ImageRepository;
import java.lang.reflect.Proxy;
import java.time.Duration;
import java.util.*;
import java.util.concurrent.*;
import java.util.concurrent.atomic.AtomicInteger;
import org.junit.jupiter.api.Test;
import org.springframework.transaction.TransactionDefinition;
import org.springframework.transaction.support.AbstractPlatformTransactionManager;
import org.springframework.transaction.support.DefaultTransactionStatus;
import static org.assertj.core.api.Assertions.*;

class TransactionalImageRepositoryTest {
    @Test void completedTransactionsReleaseCapacityBeforeReturningToTheCaller() {
        var calls = new AtomicInteger(); var manager = new Manager();
        var repository = new TransactionalImageRepository(delegate(calls), manager);
        for (int i = 0; i < 100; i++) assertThat(repository.claim(UUID.randomUUID(), UUID.randomUUID())).isEmpty();
        assertThat(calls).hasValue(100); assertThat(manager.commits).hasValue(100);
    }
    @Test void subsecondBudgetCannotStartANewRoundedUpDbTransaction() {
        var calls = new AtomicInteger();
        var manager = new Manager();
        var repository = new TransactionalImageRepository(delegate(calls), manager);
        assertThatThrownBy(() -> repository.claim(UUID.randomUUID(), UUID.randomUUID(), Duration.ofMillis(700)))
            .isInstanceOfSatisfying(ImageFailure.class, failure -> assertThat(failure.reason()).isEqualTo(ImageFailure.Reason.TIMEOUT));
        assertThat(manager.begins).hasValue(0);
        assertThat(calls).hasValue(0);
    }
    @Test void slowConnectionCannotOutliveCallerBudgetOrStartConcurrentDbWork() throws Exception {
        var calls = new AtomicInteger();
        var manager = new Manager(); manager.block = true;
        var repository = new TransactionalImageRepository(delegate(calls), manager);
        long start = System.nanoTime();
        try {
            assertThatThrownBy(() -> repository.claim(UUID.randomUUID(), UUID.randomUUID(), Duration.ofMillis(1100)))
                .isInstanceOfSatisfying(ImageFailure.class, failure -> assertThat(failure.reason()).isEqualTo(ImageFailure.Reason.TIMEOUT));
            assertThat(Duration.ofNanos(System.nanoTime() - start)).isLessThan(Duration.ofMillis(1600));
            assertThat(manager.started.getCount()).isZero();
            assertThatThrownBy(() -> repository.claim(UUID.randomUUID(), UUID.randomUUID(), Duration.ofSeconds(2))).isInstanceOf(ImageFailure.class);
            assertThat(manager.begins).hasValue(1);
            assertThat(calls).hasValue(0);
        } finally { manager.release.countDown(); }
        assertThat(manager.rolledBack.await(2, TimeUnit.SECONDS)).isTrue();
        assertThat(manager.commits).hasValue(0);
    }
    @Test void lateMutationRollsBackBeforeItCanConfirmAReadySet() throws Exception {
        var entered = new CountDownLatch(1); var release = new CountDownLatch(1);
        var calls = new AtomicInteger(); var manager = new Manager();
        ImageRepository delegate = (ImageRepository) Proxy.newProxyInstance(ImageRepository.class.getClassLoader(),
            new Class<?>[]{ImageRepository.class}, (proxy, method, args) -> {
                calls.incrementAndGet(); entered.countDown(); awaitIgnoringInterrupts(release); return true;
            });
        var repository = new TransactionalImageRepository(delegate, manager);
        try {
            assertThatThrownBy(() -> repository.finish(new ImageRepository.Claim(UUID.randomUUID(), UUID.randomUUID(), 1,
                    java.time.Instant.now().plusSeconds(45)), List.of(UUID.randomUUID()), "COMPLETE", Duration.ofMillis(1100)))
                .isInstanceOf(ImageFailure.class);
            assertThat(entered.getCount()).isZero();
            assertThat(manager.commits).hasValue(0);
        } finally { release.countDown(); }
        assertThat(manager.rolledBack.await(2, TimeUnit.SECONDS)).isTrue();
        assertThat(manager.commits).hasValue(0); assertThat(calls).hasValue(1);
    }
    private static ImageRepository delegate(AtomicInteger calls) {
        return (ImageRepository) Proxy.newProxyInstance(ImageRepository.class.getClassLoader(), new Class<?>[]{ImageRepository.class},
            (proxy, method, args) -> { calls.incrementAndGet(); return Optional.empty(); });
    }
    private static void awaitIgnoringInterrupts(CountDownLatch latch) {
        boolean interrupted = false;
        try {
            while (true) try { if (!latch.await(4, TimeUnit.SECONDS)) throw new AssertionError("fixture wait"); return; }
                catch (InterruptedException ignored) { interrupted = true; }
        } finally { if (interrupted) Thread.currentThread().interrupt(); }
    }
    private static final class Manager extends AbstractPlatformTransactionManager {
        final AtomicInteger begins = new AtomicInteger(), commits = new AtomicInteger();
        final CountDownLatch started = new CountDownLatch(1), release = new CountDownLatch(1), rolledBack = new CountDownLatch(1);
        boolean block;
        @Override protected Object doGetTransaction() { return new Object(); }
        @Override protected void doBegin(Object transaction, TransactionDefinition definition) {
            begins.incrementAndGet(); started.countDown(); if (block) awaitIgnoringInterrupts(release);
        }
        @Override protected void doCommit(DefaultTransactionStatus status) { commits.incrementAndGet(); }
        @Override protected void doRollback(DefaultTransactionStatus status) { rolledBack.countDown(); }
    }
}
