package com.pinpop.extractionjob.worker;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.Mockito.*;

import com.pinpop.extractionjob.worker.retention.RetentionNotificationTurn;
import java.util.ArrayList;
import java.util.concurrent.ScheduledExecutorService;
import java.util.concurrent.TimeUnit;
import org.mockito.ArgumentCaptor;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.ScheduledThreadPoolExecutor;
import java.util.concurrent.atomic.AtomicInteger;
import org.junit.jupiter.api.Test;

class ExtractionJobMaintenanceWorkerTest {
	@Test
	void closeDrainsCurrentTurnWithoutInterruptionOrNewRelayPushOrReschedule() throws Exception {
		var scheduler = new ScheduledThreadPoolExecutor(1);
		var entered = new CountDownLatch(1);
		var release = new CountDownLatch(1);
		var interrupted = new AtomicInteger();
		var laterCalls = new AtomicInteger();
		var worker = new ExtractionJobMaintenanceWorker(scheduler, () -> laterCalls.incrementAndGet(), () -> {
			entered.countDown();
			try { release.await(5, TimeUnit.SECONDS); }
			catch (InterruptedException failure) { interrupted.incrementAndGet(); }
		}, () -> laterCalls.incrementAndGet());
		try {
			worker.start();
			assertThat(entered.await(5, TimeUnit.SECONDS)).isTrue();
			worker.close();
			release.countDown();
			assertThat(scheduler.awaitTermination(5, TimeUnit.SECONDS)).isTrue();
			assertThat(interrupted).hasValue(0);
			assertThat(laterCalls).hasValue(0);
			assertThat(scheduler.getQueue()).isEmpty();
		}
		finally { release.countDown(); scheduler.shutdownNow(); }
	}

    @Test
    void schedulesTheUsualTickBeforeRetentionAndStopsTheTurnOnShutdown() {
        var scheduler = mock(ScheduledExecutorService.class);
        var retention = mock(RetentionNotificationTurn.class);
        var phases = new ArrayList<String>();
        var pushes = new AtomicInteger();
        var worker = new ExtractionJobMaintenanceWorker(scheduler, () -> {
            phases.add("relay");
            return 1;
        }, () -> phases.add("maintenance"), () -> {
            phases.add("push");
            return pushes.getAndIncrement() == 0 ? 1 : 0;
        }, () -> {
            phases.add("rekey");
            return 1;
        }, retention);
        doAnswer(call -> {
            phases.add("reserved");
            return null;
        }).when(scheduler).schedule(any(Runnable.class), eq(5L), eq(TimeUnit.SECONDS));
        doAnswer(call -> {
            phases.add("retention");
            assertThat((Long) call.getArgument(0)).isGreaterThan(System.nanoTime());
            return null;
        }).when(retention).open(anyLong(), anyBoolean());

        worker.start();
        var first = ArgumentCaptor.forClass(Runnable.class);
        verify(scheduler).execute(first.capture());
        first.getValue().run();
        verify(retention).open(anyLong(), eq(false));
        assertThat(phases).containsExactly("maintenance", "relay", "push", "rekey", "reserved", "retention");

        var next = ArgumentCaptor.forClass(Runnable.class);
        verify(scheduler).schedule(next.capture(), eq(5L), eq(TimeUnit.SECONDS));
        phases.clear();
        next.getValue().run();
        verify(retention).open(anyLong(), eq(true));
        assertThat(phases).containsExactly("maintenance", "relay", "push", "rekey", "reserved", "retention");

        worker.close();
        var order = inOrder(retention, scheduler);
        order.verify(retention).stop();
        order.verify(scheduler).shutdown();
        phases.clear();
        next.getValue().run();
        assertThat(phases).isEmpty();
    }
}
