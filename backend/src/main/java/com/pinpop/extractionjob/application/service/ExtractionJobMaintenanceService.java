package com.pinpop.extractionjob.application.service;

import java.util.Objects;

import com.pinpop.extractionjob.application.port.in.MaintainExtractionJobsUseCase;
import com.pinpop.extractionjob.application.port.out.ExtractionJobWorkerStore;

/** Application-owned watchdog, rights convergence and retention orchestration. */
public final class ExtractionJobMaintenanceService implements MaintainExtractionJobsUseCase {

	private final ExtractionJobWorkerStore jobs;

	public ExtractionJobMaintenanceService(ExtractionJobWorkerStore jobs) {
		this.jobs = Objects.requireNonNull(jobs, "jobs");
	}

	@Override
	public void runOnce() {
		this.jobs.reconcileRetentionWithdrawal();
		this.jobs.failOverdue();
		this.jobs.sweepExpired();
	}
}
