package com.pinpop.extractionjob.benchmark;

import java.util.*;
import java.util.concurrent.atomic.AtomicReference;

import com.pinpop.extraction.application.port.in.AuthorizeDerivedPersistenceUseCase;
import com.pinpop.extraction.application.port.out.CaptionAcquisition;
import com.pinpop.extraction.infrastructure.apify.ApifyHttpTransport;
import com.pinpop.extractionjob.application.port.in.ExtractionJobResultUseCase;
import com.pinpop.extractionjob.application.port.in.RunExtractionJobUseCase;
import com.pinpop.extractionjob.application.port.out.ExtractionJobObservation;
import com.pinpop.extractionjob.application.port.out.ExtractionJobWorkerStore;
import com.pinpop.modelinference.infrastructure.gemini.GeminiHttpTransport;
import com.pinpop.placeresolution.application.port.in.VerifyPlaceSaveProofUseCase;
import com.pinpop.placeresolution.infrastructure.kakao.KakaoHttpTransport;
import com.pinpop.providerconcurrency.application.port.in.ProviderConcurrencyCoordinator;
import org.springframework.beans.factory.BeanFactory;
import org.springframework.beans.factory.config.BeanPostProcessor;

/** Registered by the private launcher only; never discovered by component scanning. */
final class PaidPilotComposition implements BeanPostProcessor {
    private static final Set<String> WORKER = Set.of("extractionJobObservation", "extractionJobWorkerStore",
            "captionAcquisition", "authorizeDerivedPersistenceUseCase", "apifyHttpTransport", "geminiHttpTransport", "kakaoHttpTransport", "authDataSource");
    private static final Set<String> SETTLED_WORKER = Set.of("extractionJobObservation", "extractionJobWorkerStore",
            "captionAcquisition", "authorizeDerivedPersistenceUseCase", "apifyHttpTransport", "geminiHttpTransport",
            "kakaoHttpTransport", "authDataSource", "runExtractionJobUseCase", "providerConcurrencyCoordinator");
    private static final Set<String> API = Set.of("extractionJobResultUseCase", "kakaoUnlinkPort", "authDataSource");
    private final boolean worker;
    private final BeanFactory beans;
    private final PaidPilotDirectory directory;
    private final PaidPilotJobSignals.Sink sink;
    private final PaidPilotResultSignals.Evidence proof;
    private final AtomicReference<PaidPilotJobSignals> signals;
    private final PaidPilotAcquisitionPolicy policy;
    private final PaidPilotProviderTransports transports;
    private final PaidPilotRuntimeObservations observations;
    private final PaidPilotInvocation invocations;
    private final PaidPilotDetailedDiagnostics details;
    private final Set<String> hooked = new HashSet<>();
    PaidPilotComposition(boolean worker, BeanFactory beans, PaidPilotDirectory directory, PaidPilotJobSignals.Sink sink,
            PaidPilotResultSignals.Evidence proof, AtomicReference<PaidPilotJobSignals> signals,
            PaidPilotAcquisitionPolicy policy, PaidPilotProviderTransports transports, PaidPilotRuntimeObservations observations) {
        this(worker, beans, directory, sink, proof, signals, policy, transports, observations, null);
    }
    PaidPilotComposition(boolean worker, BeanFactory beans, PaidPilotDirectory directory, PaidPilotJobSignals.Sink sink,
            PaidPilotResultSignals.Evidence proof, AtomicReference<PaidPilotJobSignals> signals,
            PaidPilotAcquisitionPolicy policy, PaidPilotProviderTransports transports, PaidPilotRuntimeObservations observations,
            PaidPilotInvocation invocations) {
        this(worker, beans, directory, sink, proof, signals, policy, transports, observations, invocations, null);
    }
    PaidPilotComposition(boolean worker, BeanFactory beans, PaidPilotDirectory directory, PaidPilotJobSignals.Sink sink,
            PaidPilotResultSignals.Evidence proof, AtomicReference<PaidPilotJobSignals> signals,
            PaidPilotAcquisitionPolicy policy, PaidPilotProviderTransports transports, PaidPilotRuntimeObservations observations,
            PaidPilotInvocation invocations, PaidPilotDetailedDiagnostics details) {
        this.worker = worker; this.beans = beans; this.directory = directory; this.sink = sink;
        this.proof = proof; this.signals = signals; this.policy = policy; this.transports = transports; this.observations = observations;
        this.invocations = invocations; this.details = details;
    }
    @Override public Object postProcessAfterInitialization(Object bean, String name) {
        Set<String> required = worker ? invocations == null ? WORKER : SETTLED_WORKER : API;
        if (!required.contains(name)) return bean;
        if (!hooked.add(name)) throw new IllegalStateException("duplicate pilot runtime hook");
        return switch (name) {
            case "authDataSource" -> { observations.attach((com.zaxxer.hikari.HikariDataSource) bean); yield bean; }
            case "extractionJobObservation" -> {
                var result = new PaidPilotJobSignals(sink, directory::worker,
                        observations.withFailureDiagnostics((ExtractionJobObservation) bean), invocations,
                        invocations == null ? null : directory::terminal, details);
                if (!signals.compareAndSet(null, result)) throw new IllegalStateException("duplicate pilot observation");
                yield result;
            }
            case "extractionJobWorkerStore" -> Objects.requireNonNull(signals.get()).wrapStore((ExtractionJobWorkerStore) bean);
            case "runExtractionJobUseCase" -> {
                RunExtractionJobUseCase original = (RunExtractionJobUseCase) bean;
                yield (RunExtractionJobUseCase) jobId -> {
                    var token = invocations.begin(jobId);
                    RunExtractionJobUseCase.Outcome result;
                    try { result = original.run(jobId); }
                    catch (RuntimeException | Error failure) { invocations.aborted(token); throw failure; }
                    Objects.requireNonNull(signals.get()).executionReturned(token, result);
                    return result;
                };
            }
            case "providerConcurrencyCoordinator" -> new PaidPilotCoordinatorObservation(
                    (ProviderConcurrencyCoordinator) bean, invocations);
            case "captionAcquisition" -> policy.wrap((CaptionAcquisition) bean);
            case "authorizeDerivedPersistenceUseCase" -> policy.wrap((AuthorizeDerivedPersistenceUseCase) bean);
            case "apifyHttpTransport" -> transports.apify((ApifyHttpTransport) bean);
            case "geminiHttpTransport" -> transports.gemini((GeminiHttpTransport) bean);
            case "kakaoHttpTransport" -> transports.kakao((KakaoHttpTransport) bean);
            case "kakaoUnlinkPort" -> (com.pinpop.auth.application.port.out.account.KakaoUnlinkPort) (subject, timeout) -> {
                throw new IllegalStateException("account unlink is outside the pilot");
            };
            case "extractionJobResultUseCase" -> new PaidPilotResultSignals((ExtractionJobResultUseCase) bean,
                    beans.getBean(VerifyPlaceSaveProofUseCase.class), directory::result, sink, proof);
            default -> throw new IllegalStateException("unknown pilot runtime hook");
        };
    }
    void verifyReady() {
        if (!hooked.equals(worker ? invocations == null ? WORKER : SETTLED_WORKER : API)
                || worker && signals.get() == null)
            throw new IllegalStateException("pilot runtime hooks incomplete");
    }
}
