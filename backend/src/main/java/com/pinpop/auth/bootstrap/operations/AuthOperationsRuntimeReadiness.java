package com.pinpop.auth.bootstrap.operations;

import java.util.Collection;
import java.util.HashSet;
import java.util.Set;

import com.pinpop.auth.bootstrap.account.AuthWorkerAccountBootstrapConfiguration.AuthOperationsTaskScheduler;
import com.pinpop.auth.worker.account.AuthOperationsInitialSweepReadiness;
import com.pinpop.auth.worker.account.AuthOperationsWorker;
import org.springframework.scheduling.concurrent.ThreadPoolTaskScheduler;
import org.springframework.scheduling.config.ScheduledTask;
import org.springframework.scheduling.config.ScheduledTaskHolder;

/** Fail-closed composition of trigger, executor, sweep and lane liveness signals. */
public final class AuthOperationsRuntimeReadiness {

	private static final Set<String> REQUIRED_TRIGGERS =
			Set.copyOf(AuthOperationsTaskScheduler.REQUIRED_TASK_DESCRIPTIONS);

	private final AuthOperationsState operations;

	private final AuthOperationsInitialSweepReadiness initialSweep;

	private final AuthOperationsWorker worker;

	private final ThreadPoolTaskScheduler scheduler;

	private final Collection<ScheduledTaskHolder> taskHolders;

	public AuthOperationsRuntimeReadiness(AuthOperationsState operations,
			AuthOperationsInitialSweepReadiness initialSweep, AuthOperationsWorker worker,
			ThreadPoolTaskScheduler scheduler, Collection<ScheduledTaskHolder> taskHolders) {
		this.operations = java.util.Objects.requireNonNull(operations,
				"operations state is required");
		this.initialSweep = initialSweep;
		this.worker = worker;
		this.scheduler = scheduler;
		this.taskHolders = taskHolders == null ? java.util.List.of()
				: java.util.List.copyOf(taskHolders);
	}

	public Status status() {
		return triggerStatus() == Status.READY && executorStatus() == Status.READY
				&& initialSweepStatus() == Status.READY
				&& operationsStatus() == Status.READY ? Status.READY : Status.BLOCKED;
	}

	public Status triggerStatus() {
		if (this.worker == null) {
			return Status.BLOCKED;
		}
		Set<String> registered = new HashSet<>();
		try {
			for (ScheduledTaskHolder holder : this.taskHolders) {
				for (ScheduledTask scheduled : holder.getScheduledTasks()) {
					String description = scheduled.toString();
					if (REQUIRED_TRIGGERS.contains(description)
							&& (scheduled.nextExecution() != null
									|| this.scheduler instanceof AuthOperationsTaskScheduler authScheduler
											&& authScheduler.isExecuting(description))) {
						registered.add(description);
					}
				}
			}
		}
		catch (RuntimeException unavailable) {
			return Status.BLOCKED;
		}
		return registered.containsAll(REQUIRED_TRIGGERS) ? Status.READY : Status.BLOCKED;
	}

	public Status executorStatus() {
		return this.scheduler != null && this.scheduler.isRunning()
				? Status.READY : Status.BLOCKED;
	}

	public Status initialSweepStatus() {
		return this.initialSweep != null
				&& this.initialSweep.status()
						== AuthOperationsInitialSweepReadiness.Status.READY
				? Status.READY : Status.BLOCKED;
	}

	public Status operationsStatus() {
		return this.operations.status() == AuthOperationsState.Status.READY
				? Status.READY : Status.BLOCKED;
	}

	public enum Status {
		READY,
		BLOCKED
	}
}
