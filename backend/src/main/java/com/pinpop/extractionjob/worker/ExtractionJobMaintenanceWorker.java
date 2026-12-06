package com.pinpop.extractionjob.worker;

import java.util.Objects;
import java.util.concurrent.ScheduledExecutorService;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.RejectedExecutionException;

import com.pinpop.extractionjob.application.port.in.MaintainExtractionJobsUseCase;
import com.pinpop.extractionjob.application.port.in.RekeyExtractionEnvelopesUseCase;
import com.pinpop.extractionjob.application.port.in.RelayExtractionJobsUseCase;
import com.pinpop.extractionjob.application.port.in.SendExtractionPushUseCase;
import com.pinpop.extractionjob.worker.retention.RetentionNotificationTurn;

/** Completion-based single-thread maintenance loop for relay, watchdog and retention. */
public final class ExtractionJobMaintenanceWorker implements AutoCloseable {

	private final ScheduledExecutorService scheduler;
	private final MaintainExtractionJobsUseCase maintenance;
	private final RelayExtractionJobsUseCase relay;
	private final SendExtractionPushUseCase push;
	private final RekeyExtractionEnvelopesUseCase rekey;
	private final RetentionNotificationTurn retention;
	private volatile boolean closed;

	public ExtractionJobMaintenanceWorker(ScheduledExecutorService scheduler,
			RelayExtractionJobsUseCase relay, MaintainExtractionJobsUseCase maintenance) {
		this(scheduler, relay, maintenance, null);
	}

	public ExtractionJobMaintenanceWorker(ScheduledExecutorService scheduler,
			RelayExtractionJobsUseCase relay, MaintainExtractionJobsUseCase maintenance,
			SendExtractionPushUseCase push) {
		this(scheduler, relay, maintenance, push, null);
	}

	public ExtractionJobMaintenanceWorker(ScheduledExecutorService scheduler,
			RelayExtractionJobsUseCase relay, MaintainExtractionJobsUseCase maintenance,
			SendExtractionPushUseCase push, RekeyExtractionEnvelopesUseCase rekey) {
        this(scheduler, relay, maintenance, push, rekey, null);
    }

    public ExtractionJobMaintenanceWorker(ScheduledExecutorService scheduler,
            RelayExtractionJobsUseCase relay, MaintainExtractionJobsUseCase maintenance,
            SendExtractionPushUseCase push, RekeyExtractionEnvelopesUseCase rekey,
            RetentionNotificationTurn retention) {
		this.scheduler = Objects.requireNonNull(scheduler, "scheduler");
		this.relay = relay;
		this.maintenance = Objects.requireNonNull(maintenance, "maintenance");
		this.push = push;
		this.rekey = rekey;
        this.retention = retention;
	}

	public void start() { this.scheduler.execute(this::tick); }

	private void tick() {
		if (stopping()) return;
        boolean extractionIdle = false;
		try {
			this.maintenance.runOnce();
			if (!stopping() && this.relay != null) this.relay.runOnce();
			int extractionCount = !stopping() && this.push != null ? this.push.runOnce() : -1;
			if (!stopping() && this.rekey != null) this.rekey.runOnce();
            extractionIdle = extractionCount == 0;
		}
		catch (RuntimeException ignored) {
			// Readiness/metrics own diagnostics; private row or provider data is never logged here.
		}
		finally {
			if (!stopping()) {
				try {
                    long nextTick = System.nanoTime() + TimeUnit.SECONDS.toNanos(5);
                    this.scheduler.schedule(this::tick, 5, TimeUnit.SECONDS);
                    if (this.retention != null) this.retention.open(nextTick, extractionIdle);
                }
				catch (RejectedExecutionException failure) {
					if (!stopping()) throw failure;
				}
			}
		}
	}

	private boolean stopping() { return this.closed || this.scheduler.isShutdown(); }

	@Override public void close() {
		this.closed = true;
        if (this.retention != null) this.retention.stop();
		this.scheduler.shutdown();
	}
}
