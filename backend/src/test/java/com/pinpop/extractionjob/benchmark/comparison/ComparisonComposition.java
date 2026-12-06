package com.pinpop.extractionjob.benchmark.comparison;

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
final class ComparisonComposition implements BeanPostProcessor {
    private static final Set<String> WORKER=Set.of("extractionJobObservation","extractionJobWorkerStore","captionAcquisition",
        "authorizeDerivedPersistenceUseCase","apifyHttpTransport","geminiHttpTransport","kakaoHttpTransport","authDataSource",
        "runExtractionJobUseCase","sharedRunCapacity","providerConcurrencyCoordinator","sourceContextCache","sourceContextCacheFlights","naverPlaceProperties");
    private static final Set<String> API=Set.of("naverSelectionProofUseCase","kakaoUnlinkPort","authDataSource","naverPlaceProperties","kakaoHttpTransport");
    private final boolean worker;
    private final BeanFactory beans;
    private final ComparisonDirectory directory;
    private final ComparisonJobSignals.Sink sink;
    private final ComparisonRuntimeSettings settings;
    private final ComparisonChannel channel;
    private final AtomicReference<ComparisonJobSignals> signals;
    private final ComparisonAcquisitionPolicy policy;
    private final ComparisonProviderTransports transports;
    private final ComparisonRuntimeObservations observations;
    private final ComparisonInvocation invocations;
    private final ComparisonDetailedDiagnostics details;
    private final Set<String> hooked = new HashSet<>();
    ComparisonComposition(boolean worker,BeanFactory beans,ComparisonDirectory directory,ComparisonChannel channel,
            AtomicReference<ComparisonJobSignals> signals,ComparisonAcquisitionPolicy policy,ComparisonProviderTransports transports,
            ComparisonRuntimeObservations observations,ComparisonInvocation invocations,ComparisonRuntimeSettings settings){
        this.worker=worker;this.beans=beans;this.directory=directory;this.sink=channel::send;this.channel=channel;
        this.signals=signals;this.policy=policy;this.transports=transports;this.observations=observations;this.invocations=invocations;
        this.settings=settings;this.details=worker?new ComparisonDetailedDiagnostics(java.nio.file.Path.of(settings.targets().path("proofDirectory").asText()),channel.binding().path("generation").asLong(),channel.binding().path("planDigest").asText(),directory.rows().size()):null;
    }
    @Override public Object postProcessAfterInitialization(Object bean, String name) {
        Set<String> required = worker ? WORKER : API;
        if (!required.contains(name)) return bean;
        if (!hooked.add(name)) throw new IllegalStateException("duplicate pilot runtime hook");
        return switch (name) {
            case "authDataSource" -> { observations.attach((com.zaxxer.hikari.HikariDataSource) bean); yield bean; }
            case "extractionJobObservation" -> {
                var result = new ComparisonJobSignals(sink, directory::worker,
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
            case "sharedRunCapacity" -> new ComparisonCapacityObservation((com.pinpop.apifycapacity.application.port.in.SharedRunCapacity)bean,invocations);
            case "providerConcurrencyCoordinator" -> new ComparisonCoordinatorObservation(
                    (ProviderConcurrencyCoordinator) bean, invocations);
            case "captionAcquisition" -> policy.wrap((CaptionAcquisition) bean);
            case "authorizeDerivedPersistenceUseCase" -> policy.wrap((AuthorizeDerivedPersistenceUseCase) bean);
            case "apifyHttpTransport" -> transports.apify((ApifyHttpTransport) bean);
            case "geminiHttpTransport" -> transports.gemini((GeminiHttpTransport) bean);
            case "kakaoHttpTransport" -> worker?transports.kakao((KakaoHttpTransport)bean):(KakaoHttpTransport)(request,cap)->{throw new java.io.IOException("API provider send is outside comparison");};
            case "sourceContextCache" -> {ComparisonObservedExecutor.install((com.pinpop.placeresolution.infrastructure.contextcache.JdbcSourceContextCacheAdapter)bean,invocations);yield bean;}
            case "sourceContextCacheFlights" -> new ComparisonFlights((com.pinpop.placeresolution.application.port.out.contextcache.SourceContextCacheFlights)bean,invocations);
            case "naverPlaceProperties" -> {try{settings.configureNaver((com.pinpop.placeresolution.bootstrap.NaverPlaceProperties)bean,worker);}catch(java.io.IOException failure){throw new IllegalStateException("comparison Naver rights binding unavailable");}yield bean;}
            case "kakaoUnlinkPort" -> (com.pinpop.auth.application.port.out.account.KakaoUnlinkPort) (subject, timeout) -> {
                throw new IllegalStateException("account unlink is outside the pilot");
            };
            case "naverSelectionProofUseCase" -> {
                try{yield new ComparisonProofHandoff((com.pinpop.placeresolution.application.port.in.NaverSelectionProofUseCase)bean,directory,channel,
                    java.nio.file.Path.of(settings.targets().path("proofDirectory").asText()),settings.targets().path("campaign").asText(),
                    channel.binding().path("arm").path("id").asText(),settings.targets().path("epoch").asText(),channel.binding().path("generation").asLong());}
                catch(java.io.IOException failure){throw new IllegalStateException("comparison proof composition unavailable");}
            }
            default -> throw new IllegalStateException("unknown pilot runtime hook");
        };
    }
    void verifyReady() {
        if (!hooked.equals(worker ? WORKER : API)
                || worker && signals.get() == null)
            throw new IllegalStateException("pilot runtime hooks incomplete");
    }
}
