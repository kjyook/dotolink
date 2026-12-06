package com.pinpop.placeimage.application.service;

import com.pinpop.placeimage.application.port.in.*;
import com.pinpop.placeimage.application.port.out.*;
import com.pinpop.placeimage.domain.*;
import java.net.URI;
import java.time.*;
import java.util.*;
import java.util.concurrent.atomic.AtomicInteger;
import org.junit.jupiter.api.Test;
import static org.assertj.core.api.Assertions.*;

class PlaceImageServiceTest {
    static class Repository implements ImageRepository {
        final List<PendingAsset> reservations=new ArrayList<>(); List<UUID> current=new ArrayList<>(); boolean allow=true; boolean failFinish;
        public Optional<Claim> claim(UUID p,UUID d,Duration budget){return allow ? Optional.of(new Claim(UUID.randomUUID(),p,1,Instant.now().plusSeconds(45))) : Optional.empty();}
        public boolean reserve(Claim c,PendingAsset a,Duration budget){reservations.add(a);return true;}
        public boolean uploaded(Claim c,UUID a,Duration budget){return true;}
        public boolean finish(Claim c,List<UUID>a,String reason,Duration budget){if(failFinish) throw new ImageFailure(ImageFailure.Reason.PERSISTENCE);if(!a.isEmpty())current=List.copyOf(a);return true;}
        public Map<UUID,ImageRepository.Current> current(Collection<UUID>p){return Map.of();}
    }
    static List<PlaceImages.Candidate> candidates(int n){var list=new ArrayList<PlaceImages.Candidate>();for(int i=0;i<n;i++)list.add(new PlaceImages.Candidate(
        URI.create("https://images.example.org/path-access-token/"+i+".jpg?signature=secret-sentinel"),
        URI.create("https://source.example.org/path-access-token?token=secret-sentinel"),PlaceImages.Path.BODY,i%8+1));return list;}
    @Test void fixesEightCandidatesStopsAtThreeDeduplicatesEncodedContentAndReleasesEveryUrl(){
        var db=new Repository();var calls=new AtomicInteger();var writes=new AtomicInteger();var items=candidates(12);
        var service=new PlaceImageService(db,(url,time)->{
            int i=calls.getAndIncrement();if(i<2)throw new ImageFailure(ImageFailure.Reason.CODEC);
            return new ImageCodec.Encoded(new byte[]{(byte)(i==3 ? 2 : i)},12,9);
        },(key,bytes,time)->writes.incrementAndGet());
        var result=service.collect(UUID.randomUUID(),UUID.randomUUID(),items);
        assertThat(result.count()).isEqualTo(3);assertThat(calls.get()).isEqualTo(6);assertThat(writes.get()).isEqualTo(3);
        assertThat(db.reservations.toString()).doesNotContain("path-access-token","secret-sentinel","images.example.org");
        assertThat(db.reservations).allSatisfy(a->{assertThat(a.sourceOrigin()).isEqualTo("https://source.example.org");assertThat(a.sourceDigest()).hasSize(64);});
        assertThat(items).allSatisfy(c->{assertThat(c.image()).isNull();assertThat(c.sourcePage()).isNull();});
    }
    @Test void failuresAndEmptyKeepOldSetAndNeverFetchBeyondEight(){
        var db=new Repository();UUID old=UUID.randomUUID();db.current=List.of(old);var calls=new AtomicInteger();
        var service=new PlaceImageService(db,(uri,time)->{calls.incrementAndGet();throw new ImageFailure(ImageFailure.Reason.TRANSPORT);},(k,b,t)->{});
        assertThat(service.collect(UUID.randomUUID(),UUID.randomUUID(),candidates(12)).count()).isZero();
        assertThat(calls.get()).isEqualTo(8);assertThat(db.current).containsExactly(old);
        var items=candidates(2);db.allow=false;
        assertThat(service.collect(UUID.randomUUID(),UUID.randomUUID(),items).status()).isEqualTo(PlaceImages.Status.SKIPPED);
        assertThat(calls.get()).isEqualTo(8);assertThat(items).allSatisfy(c->assertThat(c.image()).isNull());
    }
    @Test void uploadedObjectsRemainIdentifiableWhenDbCommitFailsAndNoUrlSurvives(){
        var db=new Repository();db.failFinish=true;var items=candidates(1);var keys=new ArrayList<String>();
        var service=new PlaceImageService(db,(u,t)->new ImageCodec.Encoded(new byte[]{1},1,1),(key,b,t)->keys.add(key));
        assertThat(service.collect(UUID.randomUUID(),UUID.randomUUID(),items).status()).isEqualTo(PlaceImages.Status.FAILED);
        assertThat(keys).containsExactly(db.reservations.getFirst().objectKey());assertThat(items.getFirst().image()).isNull();
    }
    @Test void interruptedDeliverySkipsIoAndReleasesUrls(){
        var items=candidates(1);Thread.currentThread().interrupt();
        try {
            var service=new PlaceImageService(new Repository(),(u,t)->{throw new AssertionError();},(k,b,t)->{throw new AssertionError();});
            assertThat(service.collect(UUID.randomUUID(),UUID.randomUUID(),items).count()).isZero();assertThat(items.getFirst().image()).isNull();
        } finally {Thread.interrupted();}
    }
    @Test void concurrentDeliveryDoesNotStartAnotherFetchAndReleasesSkippedCandidates() throws Exception {
        var entered = new java.util.concurrent.CountDownLatch(1);
        var unblock = new java.util.concurrent.CountDownLatch(1);
        var service = new PlaceImageService(new Repository(), (url, remaining) -> {
            entered.countDown();
            try { if (!unblock.await(3, java.util.concurrent.TimeUnit.SECONDS)) throw new AssertionError("fixture timed out"); }
            catch (InterruptedException interrupted) { Thread.currentThread().interrupt(); throw new ImageFailure(ImageFailure.Reason.CANCELLED); }
            return new ImageCodec.Encoded(new byte[]{1}, 1, 1);
        }, (key, bytes, remaining) -> {});
        var first = candidates(1);
        var second = candidates(1);
        try (var executor = java.util.concurrent.Executors.newVirtualThreadPerTaskExecutor()) {
            var active = executor.submit(() -> service.collect(UUID.randomUUID(), UUID.randomUUID(), first));
            try {
                assertThat(entered.await(2, java.util.concurrent.TimeUnit.SECONDS)).isTrue();
                assertThat(service.collect(UUID.randomUUID(), UUID.randomUUID(), second).reason()).isEqualTo("CAPACITY");
                assertThat(second.getFirst().image()).isNull();
            } finally { unblock.countDown(); }
            assertThat(active.get(2, java.util.concurrent.TimeUnit.SECONDS).count()).isEqualTo(1);
            assertThat(first.getFirst().image()).isNull();
        }
    }

    @Test void candidateBudgetIncludesDbConfirmationAndCannotReturnLateReady() {
        var nanos = new java.util.concurrent.atomic.AtomicLong();
        var db = new Repository() {
            @Override public boolean uploaded(Claim claim, UUID image, Duration budget) {
                assertThat(budget).isEqualTo(Duration.ofMillis(700));
                nanos.addAndGet(Duration.ofMillis(1300).toNanos());
                return true;
            }
        };
        var items = candidates(1);
        var service = new PlaceImageService(db, (uri, budget) -> {
            nanos.addAndGet(Duration.ofMillis(4300).toNanos());
            return new ImageCodec.Encoded(new byte[]{1}, 1, 1);
        }, (key, bytes, budget) -> {}, nanos::get);
        assertThat(service.collect(UUID.randomUUID(), UUID.randomUUID(), items).status()).isEqualTo(PlaceImages.Status.FAILED);
        assertThat(db.current).isEmpty();
        assertThat(items.getFirst().image()).isNull();
    }
    @Test void exhaustedDeliveryDoesNotOpenAFinalTransactionOrRetainCandidates() {
        var nanos = new java.util.concurrent.atomic.AtomicLong();
        var finalizations = new AtomicInteger();
        var db = new Repository() {
            @Override public boolean finish(Claim claim, List<UUID> images, String reason, Duration budget) {
                finalizations.incrementAndGet(); return true;
            }
        };
        var items = candidates(8);
        var service = new PlaceImageService(db, (uri, budget) -> {
            nanos.addAndGet(Duration.ofSeconds(5).toNanos());
            throw new ImageFailure(ImageFailure.Reason.TIMEOUT);
        }, (key, bytes, budget) -> {}, nanos::get);
        assertThat(service.collect(UUID.randomUUID(), UUID.randomUUID(), items).status()).isEqualTo(PlaceImages.Status.FAILED);
        assertThat(finalizations).hasValue(0);
        assertThat(items).allSatisfy(candidate -> assertThat(candidate.image()).isNull());
    }

    @Test void metadataFailureStopsRemainingImageIoAndReleasesAllCandidates() {
        for (boolean failReserve : List.of(true, false)) {
            for (var failure : List.of(new ImageFailure(ImageFailure.Reason.TIMEOUT), new IllegalStateException())) {
                var db = new Repository() {
                    @Override public boolean reserve(Claim claim, PendingAsset asset, Duration budget) {
                        if (failReserve) throw failure;
                        return super.reserve(claim, asset, budget);
                    }
                    @Override public boolean uploaded(Claim claim, UUID image, Duration budget) { throw failure; }
                };
                UUID old = UUID.randomUUID();
                db.current = List.of(old);
                var fetches = new AtomicInteger();
                var writes = new AtomicInteger();
                var items = candidates(8);
                var service = new PlaceImageService(db, (uri, budget) -> {
                    fetches.incrementAndGet();
                    return new ImageCodec.Encoded(new byte[]{1}, 1, 1);
                }, (key, bytes, budget) -> writes.incrementAndGet());
                assertThat(service.collect(UUID.randomUUID(), UUID.randomUUID(), items).status()).isEqualTo(PlaceImages.Status.FAILED);
                assertThat(fetches).hasValue(1);
                assertThat(writes).hasValue(failReserve ? 0 : 1);
                assertThat(db.current).containsExactly(old);
                assertThat(items).allSatisfy(candidate -> {
                    assertThat(candidate.image()).isNull();
                    assertThat(candidate.sourcePage()).isNull();
                });
            }
        }
    }

    @Test void laterMetadataFailureDiscardsEarlierSuccessAndPreservesOldCurrentSet() {
        for (boolean reserveFails : List.of(true, false)) {
            for (boolean throwsFailure : List.of(true, false)) {
                var reserved = new AtomicInteger();
                var confirmed = new AtomicInteger();
                var db = new Repository() {
                    @Override public boolean reserve(Claim c, PendingAsset a, Duration budget) {
                        if (reserved.incrementAndGet() == 2 && reserveFails) {
                            if (throwsFailure) throw new ImageFailure(ImageFailure.Reason.PERSISTENCE);
                            return false;
                        }
                        return super.reserve(c, a, budget);
                    }
                    @Override public boolean uploaded(Claim c, UUID a, Duration budget) {
                        if (confirmed.incrementAndGet() == 2 && !reserveFails) {
                            if (throwsFailure) throw new ImageFailure(ImageFailure.Reason.TIMEOUT);
                            return false;
                        }
                        return true;
                    }
                };
                UUID old = UUID.randomUUID(); db.current = List.of(old);
                var downloads = new AtomicInteger(); var uploads = new AtomicInteger();
                var items = candidates(8);
                var service = new PlaceImageService(db,
                    (uri, budget) -> new ImageCodec.Encoded(new byte[]{(byte) downloads.incrementAndGet()}, 1, 1),
                    (key, bytes, budget) -> uploads.incrementAndGet());
                var result = service.collect(UUID.randomUUID(), UUID.randomUUID(), items);
                assertThat(result.status()).isEqualTo(PlaceImages.Status.FAILED);
                assertThat(result.count()).isZero();
                assertThat(db.current).containsExactly(old);
                assertThat(downloads).hasValue(2);
                assertThat(uploads).hasValue(reserveFails ? 1 : 2);
                assertThat(items).allSatisfy(candidate -> {
                    assertThat(candidate.image()).isNull(); assertThat(candidate.sourcePage()).isNull();
                });
            }
        }
    }

    @Test void safeMeasurementsSeparateKnownInputsConfirmedUploadsAndUnknownFailureVolume() {
        var events=new ArrayList<ImageCollectionObserver.Event>();var fetches=new AtomicInteger();
        var db=new Repository(){@Override public boolean uploaded(Claim c,UUID a,Duration budget){throw new ImageFailure(ImageFailure.Reason.PERSISTENCE);}};
        var items=candidates(3);
        var service=new PlaceImageService(db,(uri,budget)->{
            if(fetches.getAndIncrement()==0) throw new ImageFailure(ImageFailure.Reason.CODEC);
            return new ImageCodec.Encoded(new byte[]{7,8},1,1,123);
        },(key,bytes,budget)->{},events::add);
        assertThat(service.collect(UUID.randomUUID(),UUID.randomUUID(),items,new PlaceImages.SelectionSummary(PlaceImages.Basis.BODY,3,2)).status()).isEqualTo(PlaceImages.Status.FAILED);
        assertThat(events).singleElement().satisfies(e->{
            assertThat(e.attempts()).isEqualTo(2);assertThat(e.stored()).isZero();assertThat(e.measuredInputBytes()).isEqualTo(123);
            assertThat(e.unmeasuredInputAttempts()).isOne();assertThat(e.confirmedUploadBytes()).isEqualTo(2);assertThat(e.unconfirmedUploadAttempts()).isZero();
            assertThat(e.rejections()).containsEntry(ImageCollectionObserver.Reason.METADATA_EXCLUDED,2)
                .containsEntry(ImageCollectionObserver.Reason.CODEC,1).containsEntry(ImageCollectionObserver.Reason.PERSISTENCE,1);
            assertThat(e.toString()).doesNotContain("path-access-token","secret-sentinel","images.example.org");
        });
        assertThat(items).allSatisfy(c->assertThat(c.image()).isNull());
    }
    @Test void failedUploadsRemainUnmeasuredAndAnObserverFailureCannotChangeTheResult() {
        var events=new ArrayList<ImageCollectionObserver.Event>();
        var service=new PlaceImageService(new Repository(),(uri,budget)->new ImageCodec.Encoded(new byte[]{1},1,1),
            (key,bytes,budget)->{throw new ImageFailure(ImageFailure.Reason.STORAGE);},events::add);
        assertThat(service.collect(UUID.randomUUID(),UUID.randomUUID(),candidates(1)).status()).isEqualTo(PlaceImages.Status.FAILED);
        assertThat(events).singleElement().satisfies(e->{assertThat(e.measuredInputBytes()).isZero();assertThat(e.unmeasuredInputAttempts()).isOne();
            assertThat(e.confirmedUploadBytes()).isZero();assertThat(e.unconfirmedUploadAttempts()).isOne();});
        var throwing=new PlaceImageService(new Repository(),(uri,budget)->new ImageCodec.Encoded(new byte[]{1},1,1,10),
            (key,bytes,budget)->{},event->{throw new IllegalStateException("private-observer-sentinel");});
        assertThat(throwing.collect(UUID.randomUUID(),UUID.randomUUID(),candidates(1)).status()).isEqualTo(PlaceImages.Status.READY);
    }

}
