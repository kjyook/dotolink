package com.pinpop.extractionjob.benchmark;

import java.io.IOException;
import java.net.http.HttpRequest;
import java.util.function.LongSupplier;

import com.pinpop.extraction.infrastructure.apify.*;
import com.pinpop.modelinference.infrastructure.gemini.*;
import com.pinpop.placeresolution.infrastructure.kakao.*;

/** Keeps the production JDK delegates, response caps, exception types and lifecycle. */
final class PaidPilotProviderTransports {
    interface Policy {
        // Must verify the exact endpoint class, method, Job/run identity and the
        // captured BIND credential before returning a closed operation.
        PaidPilotHttpAdmission.Operation authorize(String provider, HttpRequest request) throws IOException;
        // Provider evidence may be unknown; never turn missing billing evidence
        // into zero. Raw response bytes remain in this request-local call only.
        Facts response(PaidPilotHttpAdmission.Operation operation, PaidPilotHttpAdmission.Lease lease,
                int status, byte[] body) throws IOException;
    }
    record Facts(Long confirmedChargeMicrousd, String remoteStarted) { }
    private final PaidPilotHttpAdmission admission;
    private final Policy policy;
    PaidPilotProviderTransports(PaidPilotHttpAdmission admission, Policy policy) {
        this.admission = java.util.Objects.requireNonNull(admission);
        this.policy = java.util.Objects.requireNonNull(policy);
    }

    private PaidPilotHttpAdmission.Operation operation(String provider, HttpRequest request) throws IOException {
        var operation = policy.authorize(provider, request);
        if (operation == null || !provider.equals(operation.provider)) throw new IOException("pilot provider operation differs");
        return operation;
    }
    private void complete(PaidPilotHttpAdmission.Operation operation, PaidPilotHttpAdmission.Lease lease,
            int status, byte[] body) throws IOException {
        lease.responseReturned();
        Facts facts = policy.response(operation, lease, status, body);
        lease.complete(status, facts.confirmedChargeMicrousd(), facts.remoteStarted());
    }

    ApifyHttpTransport apify(ApifyHttpTransport delegate) {
        return (request, capBytes) -> {
            var operation = operation("apify", request);
            try (var lease = admission.acquire(operation, request)) {
                BoundedResponse response = delegate.send(lease.beginSend(), capBytes);
                complete(operation, lease, response.statusCode(), response.body()); return response;
            }
        };
    }

    GeminiHttpTransport gemini(GeminiHttpTransport delegate) {
        return new GeminiHttpTransport() {
            @Override public GeminiBoundedResponse send(HttpRequest request, int capBytes)
                    throws IOException, InterruptedException, GeminiResponseTooLargeException, GeminiProtocolException {
                var operation = operation("gemini", request);
                try (var lease = admission.acquire(operation, request)) {
                    GeminiBoundedResponse response = delegate.send(lease.beginSend(), capBytes);
                    complete(operation, lease, response.statusCode(), response.body()); return response;
                }
            }
            @Override public void close() { delegate.close(); }
        };
    }

    KakaoHttpTransport kakao(KakaoHttpTransport delegate) {
        return new KakaoHttpTransport() {
            @Override public KakaoBoundedResponse send(HttpRequest request, int capBytes)
                    throws IOException, InterruptedException, KakaoResponseTooLargeException, KakaoTransportProtocolException {
                var operation = operation("kakao", request);
                try (var lease = admission.acquire(operation, request)) {
                    KakaoBoundedResponse response = delegate.send(lease.beginSend(), capBytes);
                    complete(operation, lease, response.statusCode(), response.body()); return response;
                }
            }
            @Override public KakaoBoundedResponse send(HttpRequest request, int capBytes, long deadlineNanos, LongSupplier clock)
                    throws IOException, InterruptedException, KakaoResponseTooLargeException, KakaoTransportProtocolException {
                var operation = operation("kakao", request);
                try (var lease = admission.acquire(operation, request, deadlineNanos, clock)) {
                    KakaoBoundedResponse response = delegate.send(lease.beginSend(), capBytes, lease.deadlineNanos(), clock);
                    complete(operation, lease, response.statusCode(), response.body()); return response;
                }
            }
            @Override public void close() { delegate.close(); }
        };
    }
    @Override public String toString() { return "PaidPilotProviderTransports[redacted]"; }
}
