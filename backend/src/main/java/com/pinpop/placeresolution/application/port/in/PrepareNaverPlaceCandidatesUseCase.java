package com.pinpop.placeresolution.application.port.in;

import java.time.Duration;
import java.time.Instant;
import java.util.List;
import java.util.Set;
import java.util.UUID;
import java.util.function.BooleanSupplier;

public interface PrepareNaverPlaceCandidatesUseCase {
    /** Confirmed restriction of the requested Instagram post; never start a fallback. */
    final class InstagramAgeRestricted extends RuntimeException {
        public InstagramAgeRestricted() { super(null, null, false, false); }
    }

    Prepared prepareNaver(UUID owner,UUID expectedEpoch,ResolvePlaceCandidatesCommand command);

    default YoutubePrepared prepareYoutube(UUID owner, UUID epoch, ResolvePlaceCandidatesCommand command,
            YoutubeSelectionSource source, YoutubeAcquisition acquire) {
        throw new IllegalStateException("YouTube source preparation unavailable");
    }

    @FunctionalInterface
    interface YoutubeAcquisition {
        /** The opaque request permit is bound by the Worker before optional text normalization. */
        YoutubeAnalysis acquire(String requestId, Object requestPermit, Duration remaining,
                BooleanSupplier cancelled, Runnable verifyAskAnswer);
    }

    record YoutubeAnalysis(Status status, List<YoutubePlace> places) {
        public enum Status {
            PLACES, PARTIAL, NO_PLACES, INSUFFICIENT_CONTENT, UNSUPPORTED, NOT_AUTHORIZED,
            SESSION_EXPIRED, RATE_LIMITED, UNAVAILABLE, OUTCOME_UNKNOWN, DEADLINE, CANCELLED
        }

        public YoutubeAnalysis {
            java.util.Objects.requireNonNull(status);
            places = List.copyOf(places);
            if (places.size() > 10 || (status == Status.PLACES || status == Status.PARTIAL) != !places.isEmpty()) {
                throw new IllegalArgumentException("Invalid YouTube places");
            }
        }
    }

    record YoutubePlace(String name, String branchHint, String region, String addressHint) {
        public YoutubePlace {
            if (name == null || name.isBlank()) throw new IllegalArgumentException("YouTube place name required");
        }
        @Override public String toString() { return "YouTube lookup input"; }
    }

    record YoutubePrepared(String outcome, boolean retryable, YoutubeDurableSelection selection, boolean partial) {
        public static YoutubePrepared terminal(String outcome, boolean retryable) {
            return new YoutubePrepared(outcome, retryable, null, false);
        }
    }
    default Prepared prepareNaver(UUID owner,UUID expectedEpoch,ResolvePlaceCandidatesCommand command,DirectAcquisition direct) {
        throw new IllegalStateException("direct source preparation unavailable");
    }
    default TikTokPrepared prepareTikTok(UUID owner, UUID epoch, ResolvePlaceCandidatesCommand command,
            TikTokAcquisition acquire) {
        throw new IllegalStateException("TikTok source preparation unavailable");
    }

    default TikTokPrepared prepareTikTok(UUID owner, UUID epoch, ResolvePlaceCandidatesCommand command,
            TikTokAcquisition acquire, OcrAdmission ocr) {
        return prepareTikTok(owner, epoch, command, acquire);
    }

    @FunctionalInterface
    interface OpenCarousel {
        CarouselPhotos open(Duration budget, java.util.function.BooleanSupplier cancelled);
    }

    interface CarouselPhotos extends AutoCloseable {
        java.util.Optional<CarouselPhoto> next();
        @Override void close();
    }

    enum PhotoOmission {
        CANCELLED, DEADLINE, CAPACITY, ACCESS_BLOCKED, RATE_LIMITED, REDIRECT,
        TARGET_REJECTED, TRANSPORT, TIMEOUT, HTTP_ERROR, URL_EXPIRED, CONTENT_TYPE, SIZE_LIMIT, INVALID_IMAGE
    }

    record CarouselPhoto(int ordinal, byte[] bytes, PhotoOmission omission, int attempts) {
        @Override public String toString() { return "CarouselPhoto[ordinal=" + ordinal + ",omission=" + omission + "]"; }
    }

    record TikTokCarousel(int size, OpenCarousel open) {
        public TikTokCarousel {
            if (size < 2) throw new IllegalArgumentException("TikTok carousel requires two slides");
            java.util.Objects.requireNonNull(open);
        }
    }

    @FunctionalInterface
    interface TikTokAcquisition {
        TikTokCaption acquire(
                ResolvePlaceCandidatesCommand command, java.util.function.Predicate<Duration> enterApifyStage);
    }

    record TikTokCaption(Status status, TikTokSelectionSource source, String caption, boolean actor,
            boolean taskTerminated, TikTokCarousel carousel) {
        public TikTokCaption(Status status, TikTokSelectionSource source, String caption, boolean actor, boolean taskTerminated) {
            this(status, source, caption, actor, taskTerminated, null);
        }

        public enum Status {
            ACQUIRED, ACCESS_UNCONFIRMED, RESTRICTED, RATE_LIMITED, WRONG_TARGET, INCOMPLETE,
            TEMPORARY_FAILURE, BUSY, DEADLINE, CANCELLED, TERMINATION_UNKNOWN
        }

        public TikTokCaption {
            java.util.Objects.requireNonNull(status);
            if ((status == Status.ACQUIRED) != (source != null && caption != null)
                    || (source == null) != (caption == null) || actor && source == null
                    || (status == Status.TERMINATION_UNKNOWN) == taskTerminated
                    || carousel != null && (actor || source == null || source.contentType() != TikTokSelectionSource.ContentType.PHOTO))
                throw new IllegalArgumentException("invalid TikTok caption input");
        }

        @Override public String toString() { return "TikTokCaption[" + status + "]"; }
    }

    record TikTokPrepared(Prepared prepared, TikTokSelectionSource source) { }

    /** Worker-owned, fenced one-shot admission. Returned ID belongs only to the fallback Actor session. */
    @FunctionalInterface interface FallbackAdmission { String acquire(Duration remaining); }
    record DirectAcquisition(FallbackAdmission fallback, OcrAdmission ocr) {
        public DirectAcquisition(FallbackAdmission fallback) { this(fallback, null); }
        public DirectAcquisition { java.util.Objects.requireNonNull(fallback); }
    }
    /** Worker-only persisted lease and epoch authorization for photos and supplemental dispatch. */
    record OcrAdmission(Instant deadline, java.util.function.BooleanSupplier permitted,
            java.util.function.BooleanSupplier cancelled) {
        public OcrAdmission {
            java.util.Objects.requireNonNull(deadline);
            java.util.Objects.requireNonNull(permitted);
            java.util.Objects.requireNonNull(cancelled);
        }
    }
    final class FallbackUnavailable extends RuntimeException {
        private final boolean unknown;
        public FallbackUnavailable(boolean unknown){super("fallback admission unavailable");this.unknown=unknown;}
        public boolean unknown(){return unknown;}
    }
    /** Quote-free accepted projection. It is not a public response and has no Actor provenance slots. */
    record SourceProjection(VerifiedPlaceSaveHandoff.Source source,
            PlaceCandidateResolutionResponseV3.SourcePresentation sourcePresentation,
            List<NaverPlaceCandidateResolutionResponse.Place> places,String contextStatus,
            String status,String reasonCode,boolean retryable,List<PlaceCandidateResolutionResponse.ResolutionWarningCode> warningCodes,
            PlaceCandidateResolutionResponseV4.Recovery recovery,PlaceProviderDiagnostic lookupDiagnostic,
            boolean verifiedNamedPlaceCoverage, boolean incompletePlaceCoverage, Set<String> optionalAttributionRows,
            String verifiedAddressCandidateId, List<NaverDurableSourceUseCase.Confirmation> confirmations) {
        public SourceProjection(VerifiedPlaceSaveHandoff.Source source,
                PlaceCandidateResolutionResponseV3.SourcePresentation sourcePresentation,
                List<NaverPlaceCandidateResolutionResponse.Place> places,String contextStatus,
                String status,String reasonCode,boolean retryable,List<PlaceCandidateResolutionResponse.ResolutionWarningCode> warningCodes,
                PlaceCandidateResolutionResponseV4.Recovery recovery,PlaceProviderDiagnostic lookupDiagnostic,
                boolean verifiedNamedPlaceCoverage, boolean incompletePlaceCoverage, Set<String> optionalAttributionRows,
                String verifiedAddressCandidateId) {
            this(source,sourcePresentation,places,contextStatus,status,reasonCode,retryable,warningCodes,recovery,lookupDiagnostic,
                    verifiedNamedPlaceCoverage,incompletePlaceCoverage,optionalAttributionRows,verifiedAddressCandidateId,List.of());
        }
        public SourceProjection(VerifiedPlaceSaveHandoff.Source source,
                PlaceCandidateResolutionResponseV3.SourcePresentation sourcePresentation,
                List<NaverPlaceCandidateResolutionResponse.Place> places,String contextStatus,
                String status,String reasonCode,boolean retryable,List<PlaceCandidateResolutionResponse.ResolutionWarningCode> warningCodes,
                PlaceCandidateResolutionResponseV4.Recovery recovery,PlaceProviderDiagnostic lookupDiagnostic) {
            this(source,sourcePresentation,places,contextStatus,status,reasonCode,retryable,warningCodes,recovery,lookupDiagnostic,false,false,Set.of(),null);
        }
        public SourceProjection {
            places = List.copyOf(places);
            warningCodes = List.copyOf(warningCodes);
            optionalAttributionRows = Set.copyOf(optionalAttributionRows);
            confirmations = List.copyOf(confirmations);
        }
        public static SourceProjection terminal(String reason,boolean retryable) {
            return new SourceProjection(null,null,List.of(),"NOT_STARTED","FAILED",reason,retryable,List.of(),PlaceCandidateResolutionResponseV4.Recovery.NONE,null);
        }
        static SourceProjection fromLegacy(ResolveNaverPlaceCandidatesUseCase.Result result) {
            if(!(result instanceof ResolveNaverPlaceCandidatesUseCase.Resolved resolved))return null;
            var r=resolved.response();var d=r.document();
            var source=d==null?null:new VerifiedPlaceSaveHandoff.Source(d.sourceUrl(),"INSTAGRAM",d.resolvedContentType().name(),d.previewImageUrl()==null?null:
                    new VerifiedPlaceSaveHandoff.PreviewObservation(d.previewImageUrl(),Instant.parse(d.provenance().collectedAt()).getEpochSecond(),"PRIVATE_CARD_EXTERNAL_URL_REFERENCE_V1"));
            return new SourceProjection(source,r.sourcePresentation(),r.places(),r.contextExtraction().status().name(),r.status(),r.reasonCode(),r.retryable(),r.warningCodes(),r.recovery(),r.lookupDiagnostic());
        }
        @Override public String toString(){return "PreparedNaverProjection[redacted]";}
    }
    record Prepared(ResolveNaverPlaceCandidatesUseCase.Result result,List<NaverSelectionProofUseCase.Observed> observations,
            VerifiedPlaceSaveHandoff.SourceContextReference snapshotReference,List<NeutralPlaceAccessUseCase.Binding> rightsBindings,
            SourceProjection projection, List<NaverPlaceSelection.Entry> ocrEntries,
            List<NeutralPlaceAccessUseCase.Binding> captionRights) {
        public Prepared(ResolveNaverPlaceCandidatesUseCase.Result result, List<NaverSelectionProofUseCase.Observed> observations,
                VerifiedPlaceSaveHandoff.SourceContextReference snapshotReference, List<NeutralPlaceAccessUseCase.Binding> rightsBindings,
                SourceProjection projection) {
            this(result, observations, snapshotReference, rightsBindings, projection, List.of(), null);
        }
        public Prepared(ResolveNaverPlaceCandidatesUseCase.Result result,List<NaverSelectionProofUseCase.Observed> observations,
                VerifiedPlaceSaveHandoff.SourceContextReference snapshotReference,List<NeutralPlaceAccessUseCase.Binding> rightsBindings) {
            this(result,observations,snapshotReference,rightsBindings,SourceProjection.fromLegacy(result));
        }
        public Prepared {
            observations = List.copyOf(observations);
            rightsBindings = List.copyOf(rightsBindings);
            ocrEntries = List.copyOf(ocrEntries);
            if (ocrEntries.isEmpty() != (captionRights == null))
                throw new IllegalArgumentException("caption fallback rights required only for mixed results");
            if (captionRights != null) captionRights = List.copyOf(captionRights);
        }
        @Override public String toString(){return "PreparedNaverSource[redacted]";}
    }
}
