package com.pinpop.extractionjob.benchmark;

import java.util.ArrayList;
import java.util.IdentityHashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;

import com.pinpop.extractionjob.application.port.in.RunExtractionJobUseCase;
import com.pinpop.extractionjob.application.port.out.ExtractionJobObservation.WorkerFailure;
import com.pinpop.extractionjob.application.port.out.ExtractionJobWorkerStore;
import com.pinpop.providerconcurrency.application.port.in.AdmissionLease;

/** Observes one original Worker invocation and its original coordinator/transport objects. */
final class PaidPilotInvocation {
    static final class Token {
        final UUID jobId;
        int jobSeq = -1;
        ExtractionJobWorkerStore.Lease jobLease;
        WorkerFailure workerFailure;
        String lastObservedProvider;
        boolean terminal, returned, sealed, failed;
        int pendingCoordinator, pendingHttp, lastOpSeq;
        final Map<AdmissionLease, Request> requests = new IdentityHashMap<>();
        private Token(UUID jobId) { this.jobId = jobId; }
    }
    private static final class Request {
        Long pending, logical, active;
        boolean kakaoStage;
    }
    record Drain(int lastOpSeq, WorkerFailure workerFailure) { }

    private final ThreadLocal<Token> threadToken = new ThreadLocal<>();
    private Token running;
    private boolean failed;
    private long version;

    synchronized Token begin(UUID jobId) {
        if (jobId == null || running != null || failed) throw invalid();
        Token token = new Token(jobId);
        running = token; threadToken.set(token); version++;
        return token;
    }

    synchronized void claimed(ExtractionJobWorkerStore.Lease lease, int jobSeq) {
        Token token = threadToken.get();
        if (token == null || token != running || token.sealed || token.jobLease != null
                || !token.jobId.equals(lease.jobId()) || jobSeq < 0 || jobSeq >= 500) throw invalid();
        token.jobLease = lease; token.jobSeq = jobSeq; version++;
    }

    synchronized void terminal(UUID jobId, long processingFence, boolean leaseCleared) {
        Token token = running;
        if (token == null || !token.jobId.equals(jobId)) return; // Durable never-claimed expiry has no run().
        if (token.jobLease == null || token.terminal || token.sealed || !leaseCleared
                || token.jobLease.processingFence() != processingFence) throw invalid();
        token.terminal = true; version++;
    }

    synchronized void workerFailure(WorkerFailure reason) {
        Token token = running;
        if (token == null || token.jobLease == null || token.sealed || token.workerFailure != null) throw invalid();
        token.workerFailure = reason; version++;
    }

    synchronized Token currentThread() {
        Token token = threadToken.get();
        if (token == null || token != running || token.sealed || token.failed || failed) throw invalid();
        return token;
    }

    synchronized Token requestOwner(AdmissionLease requestLease) {
        if (requestLease == null) throw invalid();
        Token token = running;
        if (token == null || token.sealed || token.failed || failed || !token.requests.containsKey(requestLease)) throw invalid();
        threadToken.set(token); return token;
    }

    synchronized void coordinatorBegin(Token token) {
        requireCurrent(token);
        token.pendingCoordinator++; version++;
    }

    synchronized void coordinatorEnd(Token token, AdmissionLease granted, boolean uncertain) {
        requireCurrent(token);
        if (token.pendingCoordinator < 1 || granted != null && token.requests.containsKey(granted)) throw invalid();
        token.pendingCoordinator--;
        if (granted != null) token.requests.put(granted, new Request());
        if (uncertain) { token.failed = true; failed = true; }
        version++;
    }

    synchronized void kakaoStage(Token token, AdmissionLease lease) {
        requireCurrent(token);
        Request request = token.requests.get(lease);
        if (request == null) throw invalid();
        request.kakaoStage = true; version++;
    }

    synchronized void taskSnapshot(AdmissionLease lease, long pending, long logical, long active) {
        Token token = requestOwner(lease);
        requireCurrent(token);
        if (pending < 0 || logical < 0 || active < 0) throw invalid();
        Request request = token.requests.get(lease);
        request.pending = pending; request.logical = logical; request.active = active; version++;
    }

    synchronized Token httpIntent() {
        Token token = currentThread();
        token.pendingHttp++; version++;
        return token;
    }

    synchronized void httpOperation(Token token, int jobSeq, int opSeq, String provider) {
        requireCurrent(token);
        if (token.jobSeq != jobSeq || opSeq != token.lastOpSeq + 1
                || !java.util.Set.of("apify", "gemini", "kakao").contains(provider)) throw invalid();
        token.lastOpSeq = opSeq; token.lastObservedProvider = provider; version++;
    }

    synchronized String lastObservedProvider() {
        Token token = running;
        return token == null ? null : token.lastObservedProvider;
    }

    synchronized void httpSettled(Token token) {
        requireCurrent(token);
        if (token.pendingHttp < 1) throw invalid();
        token.pendingHttp--; version++;
    }

    synchronized void uncertain(Token token) {
        if (token != null) token.failed = true;
        failed = true; version++;
    }

    Drain returned(Token token, RunExtractionJobUseCase.Outcome outcome, int lastOperation) {
        List<Map.Entry<AdmissionLease, Request>> original;
        long observedVersion;
        synchronized (this) {
            if (token != running || token.returned) throw invalid();
            token.returned = true;
            threadToken.remove();
            if (token.jobLease == null) { // An Ignore/Defer ACK cannot manufacture execution evidence.
                running = null; version++; return null;
            }
            token.sealed = true;
            observedVersion = ++version;
            original = new ArrayList<>(token.requests.entrySet());
        }
        boolean activeLease = false;
        for (var entry : original) if (entry.getKey().isActive()) activeLease = true;
        synchronized (this) {
            if (token != running || failed || token.failed || version != observedVersion || !token.terminal
                    || outcome != RunExtractionJobUseCase.Outcome.ACK || token.pendingCoordinator != 0
                    || token.pendingHttp != 0 || token.lastOpSeq != lastOperation || activeLease) throw invalid();
            for (var entry : original) {
                Request request = entry.getValue();
                if (request.kakaoStage && request.pending == null) throw invalid();
                if (request.pending != null && (request.pending != 0 || request.logical != 0 || request.active != 0))
                    throw invalid();
            }
            return new Drain(token.lastOpSeq, token.workerFailure);
        }
    }

    synchronized void ended(Token token) {
        if (token != running || !token.sealed || !token.returned || failed) throw invalid();
        running = null; version++;
    }

    synchronized void aborted(Token token) {
        threadToken.remove();
        if (token != running) throw invalid();
        token.failed = true; failed = true; version++;
    }

    synchronized boolean failed() { return failed; }

    private void requireCurrent(Token token) {
        if (token == null || token != running || token.sealed || token.failed || failed) throw invalid();
    }
    private IllegalStateException invalid() {
        failed = true;
        return new IllegalStateException("pilot original invocation evidence differs");
    }
}
