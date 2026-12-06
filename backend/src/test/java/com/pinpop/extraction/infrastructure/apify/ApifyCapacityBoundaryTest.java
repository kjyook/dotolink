package com.pinpop.extraction.infrastructure.apify;

import static org.assertj.core.api.Assertions.assertThat;
import java.net.URI;
import java.time.Clock;
import java.time.Duration;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.AtomicLong;
import com.pinpop.extraction.application.port.out.RemoteRunCapacity;
import com.pinpop.extraction.application.port.out.InstagramUrlValidation;
import org.junit.jupiter.api.Test;
import tools.jackson.databind.ObjectMapper;

class ApifyCapacityBoundaryTest {
    @Test void deadlineElapsedDuringDurableCasDoesNotInvokeTransport() { assertNoPost(false); }
    @Test void cancellationDuringDurableCasDoesNotInvokeTransportAndRestoresInterrupt() { assertNoPost(true); }
    @Test void interruptAtTransportEntryProvesNoSubmissionAndReleasesPermit() throws Exception {
        assertSubmissionBoundary(false);
    }
    @Test void interruptionAfterSubmissionRetainsUnknownOccupancy() throws Exception {
        assertSubmissionBoundary(true);
    }
    @Test void interruptedCapacityWaitHasNoRemoteRunAndPreservesCancellation() {
        var sends=new AtomicInteger();
        RemoteRunCapacity capacity=(id,remaining)->{ throw new InterruptedException("capacity wait cancelled"); };
        var client=new ApifyClient(URI.create("http://127.0.0.1:12345/v2"),(request,cap)->{
            sends.incrementAndGet(); throw new AssertionError("no transport during capacity wait");
        },new ObjectMapper(),Clock.systemUTC(),System::nanoTime,ignored->{},capacity);
        try {
            var result=client.acquire("opaque-request",((InstagramUrlValidation.Valid)InstagramUrlValidation.validate("https://www.instagram.com/p/ABCde/")).url(),
                    new ApifyConfiguration("__synthetic__","1.2.3",new java.math.BigDecimal("0.05")));
            assertThat(result.acquisition().reasonCode()).isEqualTo("APIFY_RUN_TIMED_OUT");
            assertThat(result.acquisition().retryable()).isTrue();
            assertThat(result.cleanup().status().name()).isEqualTo("NOT_APPLICABLE");
            assertThat(sends).hasValue(0); assertThat(Thread.currentThread().isInterrupted()).isTrue();
        } finally { Thread.interrupted(); }
    }
    @org.junit.jupiter.params.ParameterizedTest
    @org.junit.jupiter.params.provider.ValueSource(booleans={false,true})
    void interruptedBeforeDispatchIsTypedWithoutSending(boolean duringFirstStart) {
        var starts=new AtomicInteger(); var sends=new AtomicInteger(); var noncreation=new AtomicInteger();
        RemoteRunCapacity capacity=(id,remaining)->{
            if(!duringFirstStart) Thread.currentThread().interrupt();
            return new RemoteRunCapacity.Permit() {
                public boolean start() { starts.incrementAndGet(); Thread.currentThread().interrupt(); return false; }
                public boolean interruptedBeforeDispatch() { return duringFirstStart; }
                public void notCreated() { noncreation.incrementAndGet(); }
                public void finish(boolean confirmed) { throw new AssertionError("known pre-CAS cancellation"); }
                public void close() { }
            };
        };
        var client=new ApifyClient(URI.create("http://127.0.0.1:12345/v2"),(request,cap)->{
            sends.incrementAndGet(); throw new AssertionError("no provider transport before dispatch");
        },new ObjectMapper(),Clock.systemUTC(),System::nanoTime,ignored->{},capacity);
        try {
            var result=client.acquire("opaque-request",((InstagramUrlValidation.Valid)InstagramUrlValidation.validate("https://www.instagram.com/p/ABCde/")).url(),
                    new ApifyConfiguration("__synthetic__","1.2.3",new java.math.BigDecimal("0.05")));
            assertThat(result.acquisition().reasonCode()).isEqualTo("APIFY_RUN_TIMED_OUT");
            assertThat(result.acquisition().retryable()).isTrue();
            assertThat(result.cleanup().status().name()).isEqualTo("NOT_APPLICABLE");
            assertThat(starts).hasValue(duringFirstStart ? 1 : 0); assertThat(sends).hasValue(0);
            assertThat(noncreation).hasValue(1); assertThat(Thread.currentThread().isInterrupted()).isTrue();
        } finally { Thread.interrupted(); }
    }
    private void assertSubmissionBoundary(boolean submitted) throws Exception {
        var noncreation=new AtomicInteger(); var unknown=new AtomicInteger();
        var actorObservations=new AtomicInteger(); var transportAttempts=new AtomicInteger();
        var usage=new com.pinpop.extraction.application.port.out.observability.ProviderUsageObserver() {
            public Call open(String operation,String model) {
                if(operation.equals("actor_run")) actorObservations.incrementAndGet();
                return new Call() { public void dispatched() { if(operation.equals("run_create")) transportAttempts.incrementAndGet(); } };
            }
        };
        var httpClient=org.mockito.Mockito.mock(java.net.http.HttpClient.class);
        var exchange=new java.util.concurrent.CompletableFuture<java.net.http.HttpResponse<byte[]>>();
        org.mockito.Mockito.when(httpClient.sendAsync(org.mockito.ArgumentMatchers.any(java.net.http.HttpRequest.class),
                org.mockito.ArgumentMatchers.<java.net.http.HttpResponse.BodyHandler<byte[]>>any())).thenAnswer(call->{
            Thread.currentThread().interrupt(); return exchange;
        });
        var transport=new JdkApifyHttpTransport(httpClient);
        RemoteRunCapacity capacity=(id,remaining)->new RemoteRunCapacity.Permit() {
            public boolean start() { return true; }
            public void notCreated() { noncreation.incrementAndGet(); }
            public void finish(boolean confirmed) { assertThat(confirmed).isFalse(); unknown.incrementAndGet(); }
            public void close() { }
        };
        var client=new ApifyClient(URI.create("http://127.0.0.1:12345/v2"),(request,cap)->{
            if(!submitted) Thread.currentThread().interrupt();
            return transport.send(request,cap);
        },new ObjectMapper(),Clock.systemUTC(),System::nanoTime,ignored->{},usage,capacity);
        try {
            var result=client.acquire("opaque-request",((InstagramUrlValidation.Valid)InstagramUrlValidation.validate("https://www.instagram.com/p/ABCde/")).url(),
                    new ApifyConfiguration("__synthetic__","1.2.3",new java.math.BigDecimal("0.05")));
            assertThat(result.acquisition().reasonCode()).isEqualTo(submitted ? "APIFY_RUN_ID_UNKNOWN" : "APIFY_RUN_TIMED_OUT");
            assertThat(result.acquisition().retryable()).isEqualTo(!submitted);
            assertThat(result.cleanup().status().name()).isEqualTo(submitted ? "FAILED" : "NOT_APPLICABLE");
            assertThat(result.cleanup().reasonCode()).isEqualTo(submitted ? "PROVIDER_CLEANUP_UNCONFIRMED" : null);
            assertThat(noncreation).hasValue(submitted?0:1); assertThat(unknown).hasValue(submitted?1:0);
            assertThat(Thread.currentThread().isInterrupted()).isTrue();
            org.mockito.Mockito.verify(httpClient,org.mockito.Mockito.times(submitted?1:0)).sendAsync(
                    org.mockito.ArgumentMatchers.any(java.net.http.HttpRequest.class),
                    org.mockito.ArgumentMatchers.<java.net.http.HttpResponse.BodyHandler<byte[]>>any());
            assertThat(exchange.isCancelled()).isEqualTo(submitted);
            assertThat(result.calls().runCreateCalls()).isEqualTo(submitted?1:0);
            assertThat(actorObservations).hasValue(submitted?1:0);
            // This existing metric counts transport.send entry, not JDK submission or billing.
            assertThat(transportAttempts).hasValue(1);
        } finally { Thread.interrupted(); }
    }
    private void assertNoPost(boolean cancel) {
        var time=new AtomicLong(); var sends=new AtomicInteger(); var noncreation=new AtomicInteger();
        RemoteRunCapacity capacity=(id,remaining)->new RemoteRunCapacity.Permit() {
            public boolean start() {
                if(cancel) Thread.currentThread().interrupt(); else time.set(Duration.ofSeconds(76).toNanos());
                return true;
            }
            public void notCreated() { noncreation.incrementAndGet(); }
            public void finish(boolean confirmed) { throw new AssertionError("known pre-transport nonstart"); }
            public void close() { }
        };
        var client=new ApifyClient(URI.create("http://127.0.0.1:12345/v2"),(request,cap)-> {
            sends.incrementAndGet(); throw new AssertionError("must not send after cancelled/expired CAS");
        },new ObjectMapper(),Clock.systemUTC(),time::get,ignored->{},capacity);
        try {
            var result=client.acquire("opaque-request",((InstagramUrlValidation.Valid)InstagramUrlValidation.validate("https://www.instagram.com/p/ABCde/")).url(),
                    new ApifyConfiguration("__synthetic__","1.2.3",new java.math.BigDecimal("0.05")));
            assertThat(result.acquisition().reasonCode()).isEqualTo("APIFY_RUN_TIMED_OUT");
            assertThat(result.acquisition().retryable()).isTrue();
            assertThat(result.cleanup().status().name()).isEqualTo("NOT_APPLICABLE");
            assertThat(sends).hasValue(0); assertThat(noncreation).hasValue(1);
            assertThat(Thread.currentThread().isInterrupted()).isEqualTo(cancel);
        } finally { Thread.interrupted(); }
    }
}
