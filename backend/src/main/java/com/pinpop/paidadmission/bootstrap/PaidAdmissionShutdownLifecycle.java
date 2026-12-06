package com.pinpop.paidadmission.bootstrap;

import java.util.Objects;
import java.util.concurrent.atomic.AtomicBoolean;

import com.pinpop.paidadmission.application.port.in.SyncExtractionAdmission;
import org.springframework.context.SmartLifecycle;

/** Closes paid admission before lower-phase runtime components begin graceful shutdown. */
public final class PaidAdmissionShutdownLifecycle implements SmartLifecycle {
	private final SyncExtractionAdmission admission;
	private final AtomicBoolean running = new AtomicBoolean(true);

	public PaidAdmissionShutdownLifecycle(SyncExtractionAdmission admission) {
		this.admission = Objects.requireNonNull(admission, "admission");
	}

	@Override public void start() { this.running.set(true); }

	@Override
	public void stop() {
		this.admission.beginShutdown();
		this.running.set(false);
	}

	@Override
	public void stop(Runnable callback) {
		try { stop(); }
		finally { callback.run(); }
	}

	@Override public boolean isRunning() { return this.running.get(); }
	@Override public int getPhase() { return Integer.MAX_VALUE; }
}
