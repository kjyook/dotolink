package com.pinpop.placeimage.application.service;

import java.net.URI;
import java.time.*;
import java.util.*;
import java.util.concurrent.atomic.*;
import org.junit.jupiter.api.Test;
import com.pinpop.placeimage.application.port.out.*;
import com.pinpop.placeimage.application.port.out.NeutralImageRepository.*;
import com.pinpop.placeimage.domain.*;
import static org.assertj.core.api.Assertions.*;

class NeutralPlaceImageServiceTest {
    static final Scope SCOPE = new Scope(UUID.randomUUID(), UUID.randomUUID(), UUID.randomUUID());
    static final UUID JOB = UUID.randomUUID(), SOURCE = UUID.randomUUID();
    static final class Repository implements NeutralImageRepository {
        final Claim claim;
        Repository(){this("naver-direct-images.v1");}
        Repository(String policy){claim=new Claim(UUID.randomUUID(),JOB,SCOPE,1,Instant.now().plusSeconds(60),policy);}
        final List<PendingAsset> pending = new ArrayList<>(); List<UUID> finished; boolean stale, fail; int claims, recovered; FinishReason finishReason;
        public Optional<Claim> claim(Scope scope, UUID jobId) { claims++; return Optional.of(claim); }
        public boolean reserve(Claim claim, PendingAsset asset) { if (fail) throw new IllegalStateException("private sentinel"); pending.add(asset); return !stale; }
        public boolean uploaded(Claim claim, UUID assetId) { return !stale; }
        public boolean finish(Claim claim, List<UUID> assets, FinishReason reason) { assertThat(!assets.isEmpty()).isEqualTo(reason == FinishReason.COLLECTED); finished = List.copyOf(assets); finishReason = reason; return !stale; }
        public boolean recoverExpired(Scope scope, UUID jobId) { recovered++; return true; }
        public Map<UUID, Current> current(UUID owner, UUID epoch, Collection<UUID> ids) { return Map.of(); }
    }
    static List<NeutralImageCandidate> candidates(int count) {
        return java.util.stream.IntStream.rangeClosed(1,count).mapToObj(i -> new NeutralImageCandidate(URI.create("https://images.example.org/" + i + ".jpg?transient=sentinel"), SOURCE,
            "https://search.naver.com", "a".repeat(64), i)).toList();
    }
    static ImageCodec.Encoded encoded(int hashSeed) { return new ImageCodec.Encoded(new byte[]{1,2,(byte)hashSeed}, 1280, 102, 10000); }
    @Test void assetPolicyComesFromThePersistedClaimForBothVersions(){
        for(String policy:List.of("naver-direct-images.v1","naver-direct-images.v2")){
            var repository=new Repository(policy);
            var service=new NeutralPlaceImageService(repository,(url,left)->encoded(1),(key,body,left)->{});
            var result=service.collect(SCOPE,JOB,candidates(1),(left,sources)->{});
            assertThat(result.stored()).isOne();assertThat(repository.pending.getFirst().policyVersion()).isEqualTo(policy);
        }
        assertThatThrownBy(()->new Repository("unknown")).isInstanceOf(IllegalArgumentException.class);
    }
    @Test void qualityFailureAndHashDuplicatesConsumeEightAndNeverReacquireNinth() {
        var repository = new Repository(); var calls = new AtomicInteger(); var uploads = new AtomicInteger(); var candidates = candidates(8);
        var service = new NeutralPlaceImageService(repository, (url,left) -> {
            assertThat(left).isLessThanOrEqualTo(Duration.ofSeconds(5));
            int n = calls.incrementAndGet(); if (n == 1) throw new ImageQualityRejection();
            if (n == 2) throw new ImageFailure(ImageFailure.Reason.FORMAT);
            return encoded(1);
        }, (key,bytes,left) -> uploads.incrementAndGet());
        var result = service.collect(SCOPE, JOB, candidates, (left, sources) -> {});
        assertThat(result.status()).isEqualTo(NeutralPlaceImageService.Status.READY); assertThat(result.stored()).isOne();
        assertThat(result.attempts()).isEqualTo(8); assertThat(result.qualityExcluded()).isOne(); assertThat(result.duplicateExcluded()).isEqualTo(5);
        assertThat(uploads).hasValue(1); assertThat(repository.finished).hasSize(1); assertThat(repository.claims).isOne();
        assertThat(candidates).allSatisfy(c -> assertThat(c.url()).isNull());
        assertThat(repository.pending.getFirst().sourceOrigin()).isEqualTo("https://search.naver.com");
        assertThat(repository.pending.toString()).doesNotContain("transient", "sentinel", "images.example.org");
    }
    @Test void threeUniqueSuccessesStopBeforeRemainingFrozenCandidatesAndAllowResizedShortSideBelow320() {
        var repository = new Repository(); var calls = new AtomicInteger(); var candidates = candidates(8);
        var service = new NeutralPlaceImageService(repository, (url,left) -> encoded(calls.incrementAndGet()), (key,bytes,left) -> {});
        var result = service.collect(SCOPE, JOB, candidates, (left,sources) -> {});
        assertThat(result.stored()).isEqualTo(3); assertThat(calls).hasValue(3); assertThat(repository.finished).hasSize(3);
        assertThat(repository.pending).allSatisfy(p -> assertThat(p.height()).isEqualTo(102));
        assertThat(candidates).allSatisfy(c -> assertThat(c.url()).isNull());
    }
    @Test void laterFormatOrTerminatedDownloadTimeoutKeepsTheEarlierSuccessWithCollectedReason() {
        for (ImageFailure.Reason reason : List.of(ImageFailure.Reason.FORMAT, ImageFailure.Reason.TIMEOUT)) {
            var repository = new Repository(); var calls = new AtomicInteger(); var inputs = candidates(2);
            var service = new NeutralPlaceImageService(repository, (url,left) -> {
                if (calls.incrementAndGet() == 2) throw new ImageFailure(reason); return encoded(1);
            }, (key,bytes,left) -> {});
            var result = service.collect(SCOPE, JOB, inputs, (left,sources) -> {});
            assertThat(result.status()).isEqualTo(NeutralPlaceImageService.Status.READY); assertThat(result.stored()).isOne();
            assertThat(result.reason()).isEqualTo(FinishReason.COLLECTED); assertThat(repository.finished).hasSize(1);
        }
    }
    @Test void terminatedDownloadTimeoutCanContinueToTheNextFrozenCandidate() {
        var repository = new Repository(); var calls = new AtomicInteger();
        var service = new NeutralPlaceImageService(repository, (url,left) -> {
            if (calls.incrementAndGet() == 1) throw new ImageFailure(ImageFailure.Reason.TIMEOUT); return encoded(calls.get());
        }, (key,bytes,left) -> {});
        var result = service.collect(SCOPE, JOB, candidates(8), (left,sources) -> {});
        assertThat(result.stored()).isEqualTo(3); assertThat(result.attempts()).isEqualTo(4);
    }
    @Test void allLowResolutionIsNormalEmptyAndLeavesCurrentSetDecisionToRepository() {
        var repository = new Repository(); var candidates = candidates(2);
        var service = new NeutralPlaceImageService(repository, (url,left) -> { throw new ImageQualityRejection(); }, (key,bytes,left) -> { throw new AssertionError(); });
        var result = service.collect(SCOPE, JOB, candidates, (left,sources) -> {});
        assertThat(result.status()).isEqualTo(NeutralPlaceImageService.Status.EMPTY); assertThat(result.qualityExcluded()).isEqualTo(2);
        assertThat(repository.finished).isEmpty();
    }
    @Test void metadataFailureInvalidatesWholeReplacementAndDoesNotStartAnotherDownload() {
        var repository = new Repository(); var calls = new AtomicInteger(); var candidates = candidates(8);
        var service = new NeutralPlaceImageService(repository, (url,left) -> {
            int count = calls.incrementAndGet(); if (count == 2) repository.fail = true; return encoded(count);
        }, (key,bytes,left) -> {});
        var result = service.collect(SCOPE, JOB, candidates, (left,sources) -> {});
        assertThat(result.status()).isEqualTo(NeutralPlaceImageService.Status.FAILED); assertThat(result.reason()).isEqualTo(FinishReason.PERSISTENCE);
        assertThat(calls).hasValue(2); assertThat(repository.finished).isEmpty();
        assertThat(candidates).allSatisfy(c -> assertThat(c.url()).isNull());
    }
    @Test void permissionLossAfterUploadNeverPublishesAndReleasesEveryTransientCandidate() {
        var repository = new Repository(); var revoked = new AtomicBoolean(); var calls = new AtomicInteger(); var candidates = candidates(8);
        var service = new NeutralPlaceImageService(repository, (url,left) -> { calls.incrementAndGet(); return encoded(1); }, (key,bytes,left) -> revoked.set(true));
        var result = service.collect(SCOPE, JOB, candidates, (left,sources) -> {
            if (revoked.get() && !sources.isEmpty()) throw new NeutralPlaceImageService.Stop(FinishReason.CAPABILITY_EXPIRED);
        });
        assertThat(result.stored()).isZero(); assertThat(repository.finished).isEmpty(); assertThat(calls).hasValue(1);
        assertThat(result.reason()).isEqualTo(FinishReason.CAPABILITY_EXPIRED); assertThat(candidates).allSatisfy(c -> assertThat(c.url()).isNull());
    }
    @Test void deliveryDeadlineRemainsCancelledAndOnlyAttemptsBoundedEmptySettlement() {
        for (boolean leaseExpired : List.of(false, true)) {
            var repository = new Repository(); repository.stale = leaseExpired;
            var clock = new AtomicLong(); var calls = new AtomicInteger(); var inputs = candidates(8);
            var service = new NeutralPlaceImageService(repository, (url, left) -> {
                calls.incrementAndGet(); clock.set(Duration.ofSeconds(40).toNanos()); throw new ImageFailure(ImageFailure.Reason.TIMEOUT);
            }, (key, bytes, left) -> { throw new AssertionError("no late upload"); }, clock::get);
            var result = service.collect(SCOPE, JOB, inputs, (left, sources) -> {
                if (clock.get() >= Duration.ofSeconds(40).toNanos()) {
                    assertThat(left).isEqualTo(Duration.ofSeconds(6)); assertThat(sources).isEmpty();
                }
            });
            assertThat(result.reason()).isEqualTo(FinishReason.CANCELLED); assertThat(result.stored()).isZero();
            assertThat(repository.finishReason).isEqualTo(FinishReason.CANCELLED); assertThat(repository.finished).isEmpty();
            assertThat(repository.recovered).isEqualTo(leaseExpired ? 1 : 0); assertThat(calls).hasValue(1);
            assertThat(inputs).allSatisfy(c -> assertThat(c.url()).isNull());
        }
    }
    @Test void unconfirmedTimedOutUploadStopsWithoutMoreIo() {
        var repository = new Repository(); var calls = new AtomicInteger(); var candidates = candidates(8);
        var service = new NeutralPlaceImageService(repository, (url,left) -> encoded(calls.incrementAndGet()), (key,bytes,left) -> { throw new ImageFailure(ImageFailure.Reason.TIMEOUT); });
        var result = service.collect(SCOPE, JOB, candidates, (left,sources) -> {});
        assertThat(result.stored()).isZero(); assertThat(calls).hasValue(1); assertThat(repository.finished).isEmpty();
    }
}
