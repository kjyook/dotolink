package com.pinpop.extractionjob.benchmark.comparison;

import java.io.IOException;
import java.net.http.HttpRequest;
import java.util.function.LongSupplier;

import com.pinpop.extraction.infrastructure.apify.*;
import com.pinpop.modelinference.infrastructure.gemini.*;
import com.pinpop.placeresolution.infrastructure.kakao.*;

/** Keeps the production JDK delegates, response caps, exception types and lifecycle. */
final class ComparisonProviderTransports {
    interface Policy {
        // Must verify the exact endpoint class, method, Job/run identity and the
        // captured BIND credential before returning a closed operation.
        ComparisonHttpAdmission.Operation authorize(String provider, HttpRequest request) throws IOException;
        // Provider evidence may be unknown; never turn missing billing evidence
        // into zero. Raw response bytes remain in this request-local call only.
        Facts response(ComparisonHttpAdmission.Operation operation, ComparisonHttpAdmission.Lease lease,
                int status, byte[] body) throws IOException;
    }
    record Facts(Long confirmedChargeMicrousd, String remoteStarted, Long usageMicrounits, Long inputTokens, Long outputTokens) { }
    private final ComparisonHttpAdmission admission;
    private final Policy policy;
    ComparisonProviderTransports(ComparisonHttpAdmission admission, Policy policy) {
        this.admission = java.util.Objects.requireNonNull(admission);
        this.policy = java.util.Objects.requireNonNull(policy);
    }

    private ComparisonHttpAdmission.Operation operation(String provider, HttpRequest request) throws IOException {
        var operation = policy.authorize(provider, request);
        if (operation == null || !(provider.equals(operation.provider) || provider.equals("discovery") && java.util.Set.of("naver-local","tavily").contains(operation.provider))) throw new IOException("pilot provider operation differs");
        return operation;
    }
    private void complete(ComparisonHttpAdmission.Operation operation, ComparisonHttpAdmission.Lease lease,
            int status, byte[] body) throws IOException {
        lease.responseReturned();
        lease.responseStatus(status);
        Facts facts = policy.response(operation, lease, status, body);
        lease.usage(facts.usageMicrounits(),facts.inputTokens(),facts.outputTokens());
        lease.complete(status, facts.confirmedChargeMicrousd(), facts.remoteStarted());
    }

    ApifyHttpTransport apify(ApifyHttpTransport delegate) {
        return new ApifyHttpTransport() {
            @Override public BoundedResponse send(HttpRequest request, int capBytes)
                    throws IOException, InterruptedException, ResponseTooLargeException, ApifyProtocolException {
                var operation = operation("apify", request);
                return sendAdmitted(request, capBytes, operation, admission.acquire(operation, request),
                        System::nanoTime, ApifyTransportObservation.NONE);
            }
            @Override public BoundedResponse send(HttpRequest request, int capBytes, long deadlineNanos,
                    LongSupplier clock, ApifyTransportObservation observation)
                    throws IOException, InterruptedException, ResponseTooLargeException, ApifyProtocolException {
                var operation = operation("apify", request);
                return sendAdmitted(request, capBytes, operation,
                        admission.acquire(operation, request, deadlineNanos, clock), clock, observation);
            }
            private BoundedResponse sendAdmitted(HttpRequest request, int capBytes,
                    ComparisonHttpAdmission.Operation operation, ComparisonHttpAdmission.Lease admitted,
                    LongSupplier clock, ApifyTransportObservation observation)
                    throws IOException, InterruptedException, ResponseTooLargeException, ApifyProtocolException {
                try (var lease = admitted) {
                    try {
                        BoundedResponse response = delegate.send(lease.beginSend(), capBytes,
                                lease.deadlineNanos(), clock, observation);
                        complete(operation, lease, response.statusCode(), response.body()); return response;
                    } catch(IOException|InterruptedException|RuntimeException|ResponseTooLargeException|ApifyProtocolException failure){lease.failure(failure);throw failure;}
                }
            }
        };
    }

    GeminiHttpTransport gemini(GeminiHttpTransport delegate) {
        return new GeminiHttpTransport() {
            @Override public GeminiBoundedResponse send(HttpRequest request, int capBytes)
                    throws IOException, InterruptedException, GeminiResponseTooLargeException, GeminiProtocolException {
                var operation = operation("gemini", request);
                try (var lease = admission.acquire(operation, request)) {
                    try {
                    GeminiBoundedResponse response = delegate.send(lease.beginSend(), capBytes);
                    complete(operation, lease, response.statusCode(), response.body()); return response;
                    } catch(IOException|InterruptedException|RuntimeException|GeminiResponseTooLargeException|GeminiProtocolException failure){lease.failure(failure);throw failure;}
                }
            }
            @Override public void close() { delegate.close(); }
        };
    }

    KakaoHttpTransport kakao(KakaoHttpTransport delegate) {
        return new KakaoHttpTransport() {
            @Override public KakaoBoundedResponse send(HttpRequest request, int capBytes)
                    throws IOException, InterruptedException, KakaoResponseTooLargeException, KakaoTransportProtocolException {
                var operation = operation("discovery", request);
                try (var lease = admission.acquire(operation, request)) {
                    try {
                    KakaoBoundedResponse response = delegate.send(lease.beginSend(), capBytes);
                    complete(operation, lease, response.statusCode(), response.body()); return response;
                    } catch(IOException|InterruptedException|RuntimeException|KakaoResponseTooLargeException|KakaoTransportProtocolException failure){lease.failure(failure);throw failure;}
                }
            }
            @Override public KakaoBoundedResponse send(HttpRequest request,int capBytes,long deadlineNanos,LongSupplier clock)
                    throws IOException,InterruptedException,KakaoResponseTooLargeException,KakaoTransportProtocolException {
                return send(request,capBytes,deadlineNanos,clock,()->{});
            }
            @Override public KakaoBoundedResponse send(HttpRequest request,int capBytes,long deadlineNanos,LongSupplier clock,Runnable beforeSend)
                    throws IOException,InterruptedException,KakaoResponseTooLargeException,KakaoTransportProtocolException {
                var operation=operation("discovery",request);
                try(var lease=admission.acquire(operation,request,deadlineNanos,clock)){
                    try {
                    var bounded=lease.boundedRequest();
                    long exchangeDeadline=Math.min(lease.deadlineNanos(),clock.getAsLong()
                            +bounded.timeout().orElseThrow().toNanos());
                    KakaoBoundedResponse response=delegate.send(bounded,capBytes,exchangeDeadline,clock,()->{
                        beforeSend.run();try{lease.dispatched();}catch(IOException denied){throw new java.io.UncheckedIOException(denied);}
                    });
                    complete(operation,lease,response.statusCode(),response.body());return response;
                    } catch(IOException|InterruptedException|RuntimeException|KakaoResponseTooLargeException|KakaoTransportProtocolException failure){lease.failure(failure);throw failure;}
                }
            }
            @Override public void close() { delegate.close(); }
        };
    }
    @Override public String toString() { return "ComparisonProviderTransports[redacted]"; }
}
