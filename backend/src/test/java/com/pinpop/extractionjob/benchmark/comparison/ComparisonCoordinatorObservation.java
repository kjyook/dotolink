package com.pinpop.extractionjob.benchmark.comparison;

import java.util.Objects;

import com.pinpop.providerconcurrency.application.port.in.AdmissionLease;
import com.pinpop.providerconcurrency.application.port.in.AdmissionOutcome;
import com.pinpop.providerconcurrency.application.port.in.AdmissionResult;
import com.pinpop.providerconcurrency.application.port.in.DispatcherWorkerLease;
import com.pinpop.providerconcurrency.application.port.in.ProviderConcurrencyCoordinator;
import com.pinpop.providerconcurrency.application.port.in.ProviderRoute;
import com.pinpop.providerconcurrency.application.port.in.ProviderStage;
import com.pinpop.providerconcurrency.application.port.in.RequestAdmissionCommand;
import com.pinpop.providerconcurrency.application.port.in.StageAdmissionCommand;
import com.pinpop.providerconcurrency.application.port.in.StageAdmissionResult;
import com.pinpop.providerconcurrency.application.port.in.StageBypassCommand;

/** Delegates to the original coordinator and retains the identity of every original lease. */
final class ComparisonCoordinatorObservation implements ProviderConcurrencyCoordinator {
    private final ProviderConcurrencyCoordinator original;
    private final ComparisonInvocation invocations;

    ComparisonCoordinatorObservation(ProviderConcurrencyCoordinator original, ComparisonInvocation invocations) {
        this.original = Objects.requireNonNull(original);
        this.invocations = Objects.requireNonNull(invocations);
    }

    @Override public void activateNaverDiscovery(AdmissionLease lease,com.pinpop.providerconcurrency.application.port.in.NaverDiscoveryMode mode){
        var token=invocations.requestOwner(lease);invocations.coordinatorBegin(token);
        try{original.activateNaverDiscovery(lease,mode);}
        catch(RuntimeException|Error failure){invocations.coordinatorEnd(token,null,true);throw failure;}
        invocations.coordinatorEnd(token,null,false);
    }

    @Override public AdmissionResult acquireRequest(RequestAdmissionCommand command) {
        var token = invocations.currentThread();
        invocations.coordinatorBegin(token);
        AdmissionResult result;
        try {
            result = original.acquireRequest(command);
        } catch (RuntimeException | Error failure) {
            invocations.coordinatorEnd(token, null, true);
            throw failure;
        }
        invocations.coordinatorEnd(token, result instanceof AdmissionResult.Granted granted ? granted.lease() : null, false);
        return result;
    }

    @Override public StageAdmissionResult acquireStage(StageAdmissionCommand command) {
        return stage(command, true);
    }

    @Override public StageAdmissionResult tryAcquireStage(StageAdmissionCommand command) {
        return stage(command, false);
    }

    private StageAdmissionResult stage(StageAdmissionCommand command, boolean wait) {
        var token = invocations.requestOwner(command.requestLease());
        invocations.coordinatorBegin(token);
        StageAdmissionResult result;
        long started=System.nanoTime();
        try {
            result = wait ? original.acquireStage(command) : original.tryAcquireStage(command);
        } catch (RuntimeException | Error failure) {
            invocations.stageAdmission(token,command.stage(),System.nanoTime()-started,null);
            invocations.coordinatorEnd(token, null, true);
            throw failure;
        }
        invocations.stageAdmission(token,command.stage(),System.nanoTime()-started,result);
        invocations.coordinatorEnd(token, null, false);
        return result;
    }

    @Override public void recordStageBypass(StageBypassCommand command) {
        invocations.requestOwner(command.requestLease());
        original.recordStageBypass(command);
    }

    @Override public DispatcherWorkerLease registerDispatcherWorker() {
        return original.registerDispatcherWorker();
    }

    @Override public void recordCleanupTerminal(AdmissionLease requestLease, String outcome, String reason) {
        original.recordCleanupTerminal(requestLease, outcome, reason);
    }

    @Override public void recordTaskSnapshot(ProviderRoute route, long pending, long logicalLanes,
            long submitted, long live, long runnable) {
        original.recordTaskSnapshot(route, pending, logicalLanes, submitted, live, runnable);
    }

    @Override public void recordRequestTaskSnapshot(AdmissionLease requestLease, long pending,
            long logicalLanes, long activeExecutions) {
        original.recordRequestTaskSnapshot(requestLease, pending, logicalLanes, activeExecutions);
        invocations.taskSnapshot(requestLease, pending, logicalLanes, activeExecutions);
    }

    @Override public void recordCancellationResidual(AdmissionLease requestLease) {
        original.recordCancellationResidual(requestLease);
    }

    @Override public void recordCancellationRemoval(AdmissionLease requestLease, ProviderStage stage,
            AdmissionOutcome outcome) {
        original.recordCancellationRemoval(requestLease, stage, outcome);
    }

    @Override public void recordCancellationRemoval(AdmissionLease requestLease, ProviderStage stage,
            AdmissionOutcome outcome, long waitStartedNanos) {
        original.recordCancellationRemoval(requestLease, stage, outcome, waitStartedNanos);
    }

    @Override public void close() { original.close(); }

    @Override public String toString() { return "ComparisonCoordinatorObservation[redacted]"; }
}
