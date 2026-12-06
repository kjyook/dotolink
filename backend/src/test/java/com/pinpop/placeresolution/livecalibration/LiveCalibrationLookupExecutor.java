package com.pinpop.placeresolution.livecalibration;

import java.util.List;
import java.util.Objects;
import java.util.concurrent.AbstractExecutorService;
import java.util.concurrent.Callable;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.RunnableFuture;
import java.util.concurrent.TimeUnit;

/** Marks the exact terminal of production lookup tasks without changing production code. */
final class LiveCalibrationLookupExecutor extends AbstractExecutorService {

	private static final ThreadLocal<TaskMarker> CURRENT_TASK = new ThreadLocal<>();

	private final ExecutorService delegate;
	private final LiveCalibrationRunState state;

	LiveCalibrationLookupExecutor(ExecutorService delegate, LiveCalibrationRunState state) {
		this.delegate = Objects.requireNonNull(delegate, "delegate");
		this.state = Objects.requireNonNull(state, "state");
	}

	static boolean markCurrentTaskDispatched() {
		TaskMarker marker = CURRENT_TASK.get();
		if (marker == null) {
			return false;
		}
		if (marker.dispatched) {
			throw new LiveCalibrationRunState.StateFailure(
					LiveCalibrationReport.Reason.TIMING_PROTOCOL_INVALID);
		}
		marker.dispatched = true;
		return true;
	}

	static void beginDispatcherTask() {
		if (CURRENT_TASK.get() != null) {
			throw new LiveCalibrationRunState.StateFailure(
					LiveCalibrationReport.Reason.TIMING_PROTOCOL_INVALID);
		}
		CURRENT_TASK.set(new TaskMarker());
	}

	static void endDispatcherTask(LiveCalibrationRunState state) {
		TaskMarker marker = CURRENT_TASK.get();
		try {
			if (marker != null && marker.dispatched && !marker.terminalReported) {
				marker.terminalReported = true;
				state.kakaoTaskTerminal();
			}
		}
		finally {
			CURRENT_TASK.remove();
		}
	}

	@Override
	public void execute(Runnable command) {
		Objects.requireNonNull(command, "command");
		this.delegate.execute(() -> {
			if (CURRENT_TASK.get() != null) {
				throw new LiveCalibrationRunState.StateFailure(
						LiveCalibrationReport.Reason.TIMING_PROTOCOL_INVALID);
			}
			TaskMarker marker = new TaskMarker();
			CURRENT_TASK.set(marker);
			try {
				command.run();
			}
			finally {
				try {
					reportTerminal(marker);
				}
				finally {
					CURRENT_TASK.remove();
				}
			}
		});
	}

	@Override
	protected <T> RunnableFuture<T> newTaskFor(Callable<T> callable) {
		return super.newTaskFor(() -> {
			try {
				return callable.call();
			}
			finally {
				reportTerminal(CURRENT_TASK.get());
			}
		});
	}

	@Override
	protected <T> RunnableFuture<T> newTaskFor(Runnable runnable, T value) {
		return super.newTaskFor(() -> {
			try {
				runnable.run();
			}
			finally {
				reportTerminal(CURRENT_TASK.get());
			}
		}, value);
	}

	private void reportTerminal(TaskMarker marker) {
		if (marker == null || !marker.dispatched || marker.terminalReported) {
			return;
		}
		// Mark first so a callback failure is published through the Future exactly once.
		marker.terminalReported = true;
		this.state.kakaoTaskTerminal();
	}

	@Override
	public void shutdown() {
		this.delegate.shutdown();
	}

	@Override
	public List<Runnable> shutdownNow() {
		return this.delegate.shutdownNow();
	}

	@Override
	public boolean isShutdown() {
		return this.delegate.isShutdown();
	}

	@Override
	public boolean isTerminated() {
		return this.delegate.isTerminated();
	}

	@Override
	public boolean awaitTermination(long timeout, TimeUnit unit) throws InterruptedException {
		return this.delegate.awaitTermination(timeout, unit);
	}

	private static final class TaskMarker {

		private boolean dispatched;
		private boolean terminalReported;
	}
}
