package com.pinpop.placeresolution.application.service;

import com.pinpop.extraction.application.port.in.*;
import com.pinpop.extraction.infrastructure.publicdocument.InstagramOcrMediaLoopbackFixture;
import com.pinpop.placeresolution.application.port.in.PrepareNaverPlaceCandidatesUseCase.OcrAdmission;
import com.pinpop.placeresolution.application.port.in.ResolvePlaceCandidatesCommand;
import com.pinpop.placeresolution.application.port.out.context.InstagramOcrRecognition;
import com.pinpop.placeresolution.application.port.out.context.InstagramOcrContextExtraction;
import com.pinpop.placeresolution.application.port.out.context.SourceContextSnapshot;
import com.pinpop.providerconcurrency.application.port.in.AdmissionLease;
import com.pinpop.providerconcurrency.application.port.in.ProviderConcurrencyCoordinator;
import com.pinpop.providerconcurrency.application.port.in.ProviderConcurrencyCoordinator.SourceOcrTrigger;
import java.time.*;
import java.util.*;
import java.util.concurrent.atomic.*;
import java.util.function.BooleanSupplier;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;
import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.Mockito.*;

class InstagramOcrSupplementTest {
    @Test void actualPolarisHtmlAndDownloadsReachEveryRecognizerThenOneModelSupplement() throws Exception {
        var snapshot = mock(SourceContextSnapshot.class, RETURNS_DEEP_STUBS);
        when(snapshot.placeContexts()).thenReturn(List.of());
        when(snapshot.contextExtraction().status()).thenReturn(
                com.pinpop.placeresolution.application.port.out.context.ContextExtractionStatus.PARTIAL);
        when(snapshot.collectionContext().declaredPlaceCount().value()).thenReturn(8);
        var trigger = InstagramOcrSupplement.captionTrigger(snapshot);
        assertThat(trigger).isEqualTo(SourceOcrTrigger.DECLARED_COUNT_SHORTFALL);
        var coordinator = mock(ProviderConcurrencyCoordinator.class);
        var admission = mock(AdmissionLease.class);
        when(coordinator.openSourceOcrPhase(admission, trigger)).thenReturn(true);
        var recognized = new AtomicInteger();
        var modelCalls = new AtomicInteger();
        var buffers = new ArrayList<byte[]>();
        try (var fixture = new InstagramOcrMediaLoopbackFixture(InstagramOcrMediaLoopbackFixture.fullHtml(
                InstagramOcrMediaLoopbackFixture.envelope()))) {
            var recognition = recognizer((photo, cheap, authority) -> {
                assertThat(photo).containsExactly(fixture.image());
                assertThat(cheap.getAsBoolean()).isTrue();
                assertThat(authority.getAsBoolean()).isTrue();
                buffers.add(photo);
                int ordinal = recognized.incrementAndGet();
                return new InstagramOcrRecognition.Result(true, 0, List.of(
                        line("합성카페" + ordinal, 0), line("서울특별시", 22)));
            });
            var supplement = new InstagramOcrSupplement(fixture::source, () -> recognition, (command, images) -> {
                modelCalls.incrementAndGet();
                assertThat(command.caption()).isEqualTo(InstagramOcrMediaLoopbackFixture.CAPTION);
                assertThat(command.admission()).isSameAs(admission);
                assertThat(images).extracting(InstagramOcrContextExtraction.Image::ordinal)
                        .containsExactly(1, 2, 3, 4, 5, 6, 7, 8, 9);
                assertThat(images).extracting(InstagramOcrContextExtraction.Image::text)
                        .containsExactlyElementsOf(java.util.stream.IntStream.rangeClosed(1, 9)
                                .mapToObj(i -> "합성카페" + i + "\n서울특별시").toList());
                return new InstagramOcrContextExtraction.Result(InstagramOcrContextExtraction.Status.COMPLETED,
                        images.stream().map(image -> new InstagramOcrContextExtraction.Proposal(image.ordinal(),
                                new InstagramOcrContextExtraction.Quote(1, "합성카페" + image.ordinal()), null,
                                new InstagramOcrContextExtraction.Quote(2, "서울특별시"), null)).toList());
            }, coordinator, Clock.systemUTC());
            var target = polarisTarget();
            try (var run = supplement.start(new OcrAdmission(Instant.now().plusSeconds(15), () -> true, () -> false))) {
                var places = run.supplement(new ResolvePlaceCandidatesCommand("synthetic-polaris", target.normalizedUrl(), () -> false),
                        System.nanoTime() + 15_000_000_000L, admission, trigger, target,
                        InstagramOcrMediaLoopbackFixture.CAPTION, null, () -> Optional.of(mock(ModelInferenceContext.class)));
                assertThat(places).extracting(InstagramOcrEvidence.Place::ordinal).containsExactly(1, 2, 3, 4, 5, 6, 7, 8, 9);
            }
            assertThat(recognized).hasValue(9);
            assertThat(modelCalls).hasValue(1);
            assertThat(fixture.htmlRequests()).isOne();
            assertThat(fixture.photoRequests()).hasSize(9);
            assertThat(fixture.credentialHeaders()).isZero();
            assertThat(buffers).allSatisfy(buffer -> assertThat(buffer).containsOnly((byte) 0));
            verify(coordinator, times(1)).openSourceOcrPhase(admission, trigger);
        }
    }

    @Test void polarisGateOrCaptionConflictNeverStartsRecognitionOrPhotoDownload() throws Exception {
        var gated = InstagramOcrMediaLoopbackFixture.envelope();
        gated.put("gating_ruling", "restricted");
        var conflicting = InstagramOcrMediaLoopbackFixture.envelope();
        ((tools.jackson.databind.node.ObjectNode) conflicting.path("if_not_gated_logged_out").path("caption"))
                .put("text", "different synthetic caption");
        for (var envelope : List.of(gated, conflicting)) {
            try (var fixture = new InstagramOcrMediaLoopbackFixture(InstagramOcrMediaLoopbackFixture.fullHtml(envelope))) {
                var coordinator = mock(ProviderConcurrencyCoordinator.class);
                var admission = mock(AdmissionLease.class);
                when(coordinator.openSourceOcrPhase(admission, SourceOcrTrigger.DECLARED_COUNT_SHORTFALL)).thenReturn(true);
                var supplement = new InstagramOcrSupplement(fixture::source,
                        () -> recognizer((photo, cheap, authority) -> { throw new AssertionError("unverified source reached OCR"); }),
                        (command, images) -> { throw new AssertionError("unverified source reached model"); }, coordinator, Clock.systemUTC());
                try (var run = supplement.start(new OcrAdmission(Instant.now().plusSeconds(10), () -> true, () -> false))) {
                    assertThat(run.supplement(new ResolvePlaceCandidatesCommand("synthetic-polaris", InstagramOcrMediaLoopbackFixture.URL, () -> false),
                            System.nanoTime() + 10_000_000_000L, admission, SourceOcrTrigger.DECLARED_COUNT_SHORTFALL,
                            polarisTarget(), InstagramOcrMediaLoopbackFixture.CAPTION, null,
                            () -> Optional.of(mock(ModelInferenceContext.class)))).isEmpty();
                }
                assertThat(fixture.photoRequests()).isEmpty();
            }
        }
    }

    @ParameterizedTest @ValueSource(booleans = {false, true})
    void realPolarisPhotoBufferIsClearedAndNoMoreWorkStartsAfterCancellationOrRevocation(boolean revoke) throws Exception {
        var cancelled = new AtomicBoolean();
        var eligible = new AtomicBoolean(true);
        var recognized = new AtomicInteger();
        var buffers = new ArrayList<byte[]>();
        var coordinator = mock(ProviderConcurrencyCoordinator.class);
        var admission = mock(AdmissionLease.class);
        when(coordinator.openSourceOcrPhase(admission, SourceOcrTrigger.DECLARED_COUNT_SHORTFALL)).thenReturn(true);
        try (var fixture = new InstagramOcrMediaLoopbackFixture(InstagramOcrMediaLoopbackFixture.fullHtml(
                InstagramOcrMediaLoopbackFixture.envelope()))) {
            var supplement = new InstagramOcrSupplement(fixture::source, () -> recognizer((photo, cheap, authority) -> {
                buffers.add(photo);
                recognized.incrementAndGet();
                if (revoke) eligible.set(false); else cancelled.set(true);
                return new InstagramOcrRecognition.Result(false, 0, List.of());
            }), (command, images) -> { throw new AssertionError("cancelled/revoked source dispatched model"); },
                    coordinator, Clock.systemUTC());
            try (var run = supplement.start(new OcrAdmission(Instant.now().plusSeconds(10), eligible::get, cancelled::get))) {
                assertThat(run.supplement(new ResolvePlaceCandidatesCommand("synthetic-polaris", InstagramOcrMediaLoopbackFixture.URL, cancelled::get),
                        System.nanoTime() + 10_000_000_000L, admission, SourceOcrTrigger.DECLARED_COUNT_SHORTFALL,
                        polarisTarget(), InstagramOcrMediaLoopbackFixture.CAPTION, null,
                        () -> Optional.of(mock(ModelInferenceContext.class)))).isEmpty();
            }
            assertThat(recognized).hasValue(1);
            assertThat(fixture.photoRequests()).hasSize(1);
            assertThat(buffers).allSatisfy(buffer -> assertThat(buffer).containsOnly((byte) 0));
        }
    }

    @Test void noTriggerOrNoRemainingModelSlotDoesNotAcquirePolarisHtml() throws Exception {
        try (var fixture = new InstagramOcrMediaLoopbackFixture(InstagramOcrMediaLoopbackFixture.fullHtml(
                InstagramOcrMediaLoopbackFixture.envelope()))) {
            var coordinator = mock(ProviderConcurrencyCoordinator.class);
            var admission = mock(AdmissionLease.class);
            var supplement = new InstagramOcrSupplement(fixture::source,
                    () -> recognizer((photo, cheap, authority) -> { throw new AssertionError("unexpected OCR"); }),
                    (command, images) -> { throw new AssertionError("unexpected model"); }, coordinator, Clock.systemUTC());
            try (var run = supplement.start(new OcrAdmission(Instant.now().plusSeconds(10), () -> true, () -> false))) {
                for (var trigger : Arrays.asList(null, SourceOcrTrigger.DECLARED_COUNT_SHORTFALL))
                    assertThat(run.supplement(new ResolvePlaceCandidatesCommand("synthetic-polaris", InstagramOcrMediaLoopbackFixture.URL, () -> false),
                            System.nanoTime() + 10_000_000_000L, admission, trigger, polarisTarget(),
                            InstagramOcrMediaLoopbackFixture.CAPTION, null, () -> Optional.of(mock(ModelInferenceContext.class)))).isEmpty();
            }
            assertThat(fixture.htmlRequests()).isZero();
            assertThat(fixture.photoRequests()).isEmpty();
        }
    }

    @FunctionalInterface private interface RecognizePhoto {
        InstagramOcrRecognition.Result recognize(byte[] photo, BooleanSupplier cheap, BooleanSupplier authority);
    }
    private static InstagramOcrRecognition recognizer(RecognizePhoto recognition) {
        return new InstagramOcrRecognition() {
            @Override public Result recognize(byte[] photo, Instant deadline, BooleanSupplier permitted) {
                throw new AssertionError("expected authority-aware recognition");
            }
            @Override public Result recognize(byte[] photo, Instant deadline, BooleanSupplier cheap, BooleanSupplier authority) {
                return recognition.recognize(photo, cheap, authority);
            }
        };
    }
    private static NormalizedInstagramUrl polarisTarget() {
        return new NormalizedInstagramUrl(InstagramOcrMediaLoopbackFixture.URL, "www.instagram.com", InputRouteKind.POST,
                InstagramOcrMediaLoopbackFixture.CODE);
    }
    private static InstagramOcrRecognition.Line line(String text, int y) {
        return new InstagramOcrRecognition.Line(text, List.of(new InstagramOcrRecognition.Point(0, y),
                new InstagramOcrRecognition.Point(200, y), new InstagramOcrRecognition.Point(200, y + 20),
                new InstagramOcrRecognition.Point(0, y + 20)));
    }

    @Test void actualSupplementKeepsLocalCancellationSeparateFromPersistedAuthority() {
        var coordinator=mock(ProviderConcurrencyCoordinator.class);var admission=mock(AdmissionLease.class);
        var trigger=SourceOcrTrigger.VERIFIED_EMPTY;when(coordinator.openSourceOcrPhase(admission,trigger)).thenReturn(true);
        var eligible=new AtomicBoolean(true);var probes=new AtomicInteger();var invoked=new AtomicInteger();
        var bytes=new byte[]{7};var closed=new AtomicBoolean();
        var source=new InstagramOcrMediaUseCase.Source(InstagramOcrMediaUseCase.SourceStatus.VERIFIED,
                InstagramOcrMediaUseCase.CaptionState.VERIFIED_EMPTY,null,InstagramOcrMediaUseCase.Coverage.COMPLETE,List.of(1),
                new InstagramOcrMediaUseCase.Photos(){
                    public Optional<InstagramOcrMediaUseCase.Photo> next(){return Optional.of(new InstagramOcrMediaUseCase.Photo(1,InstagramOcrMediaUseCase.Format.JPEG,bytes,null,1));}
                    public void close(){closed.set(true);}
                });
        var workerUntil=Instant.now().plusSeconds(5);
        var supplement=new InstagramOcrSupplement(()->request->source,()->new InstagramOcrRecognition(){
            public Result recognize(byte[] photo,Instant deadline,BooleanSupplier cheap){throw new AssertionError("legacy call");}
            public Result recognize(byte[] photo,Instant deadline,BooleanSupplier cheap,BooleanSupplier authority){
                invoked.incrementAndGet();assertThat(deadline).isBeforeOrEqualTo(workerUntil);assertThat(photo).isSameAs(bytes);
                int before=probes.get();eligible.set(false);assertThat(cheap.getAsBoolean()).isTrue();assertThat(probes).hasValue(before);
                assertThat(authority.getAsBoolean()).isFalse();assertThat(probes).hasValue(before+1);
                eligible.set(true);assertThat(cheap.getAsBoolean()).isFalse();assertThat(authority.getAsBoolean()).isFalse();
                return new Result(false,0,List.of());
            }
        },(command,images)->{throw new AssertionError("revoked OCR dispatched model");},coordinator,Clock.systemUTC());
        var target=new NormalizedInstagramUrl("https://www.instagram.com/p/SyntheticPost/","www.instagram.com",InputRouteKind.POST,"SyntheticPost");
        try(var run=supplement.start(new OcrAdmission(workerUntil,()->{probes.incrementAndGet();return eligible.get();},()->false))){
            assertThat(run.supplement(new ResolvePlaceCandidatesCommand("ocr-test",target.normalizedUrl(),()->false),
                    System.nanoTime()+8_000_000_000L,admission,trigger,target,"",null,()->Optional.of(mock(ModelInferenceContext.class)))).isEmpty();
        }
        assertThat(invoked).hasValue(1);assertThat(bytes).containsExactly(0);assertThat(closed.get()).isTrue();
    }
}
