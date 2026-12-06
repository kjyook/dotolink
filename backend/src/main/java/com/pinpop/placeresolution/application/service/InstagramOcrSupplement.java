package com.pinpop.placeresolution.application.service;

import com.pinpop.extraction.application.port.in.AcquireCurrentPublicDocumentUseCase;
import com.pinpop.extraction.application.port.in.Caption;
import com.pinpop.extraction.application.port.in.CaptionStatus;
import com.pinpop.extraction.application.port.in.InputRouteKind;
import com.pinpop.extraction.application.port.in.InstagramOcrMediaUseCase;
import com.pinpop.extraction.application.port.in.InstagramOcrMediaUseCase.CaptionState;
import com.pinpop.extraction.application.port.in.InstagramOcrMediaUseCase.SourceStatus;
import com.pinpop.extraction.application.port.in.NormalizedInstagramUrl;
import com.pinpop.placeresolution.application.port.out.context.InstagramOcrRecognition;
import com.pinpop.placeresolution.application.port.in.PrepareNaverPlaceCandidatesUseCase.CarouselPhoto;
import com.pinpop.placeresolution.application.port.in.PrepareNaverPlaceCandidatesUseCase.CarouselPhotos;
import com.pinpop.placeresolution.application.port.in.PrepareNaverPlaceCandidatesUseCase.OcrAdmission;
import com.pinpop.placeresolution.application.port.in.PrepareNaverPlaceCandidatesUseCase.PhotoOmission;
import com.pinpop.placeresolution.application.port.in.PrepareNaverPlaceCandidatesUseCase.TikTokCarousel;
import com.pinpop.placeresolution.application.port.in.ResolvePlaceCandidatesCommand;
import com.pinpop.placeresolution.application.port.in.PlaceResolutionContract;
import com.pinpop.placeresolution.application.port.out.context.InstagramOcrContextExtraction;
import com.pinpop.placeresolution.application.port.out.context.ContextReasonCodes;
import com.pinpop.placeresolution.application.port.out.context.SourceContextSnapshot;
import com.pinpop.providerconcurrency.application.port.in.AdmissionLease;
import com.pinpop.providerconcurrency.application.port.in.ProviderConcurrencyCoordinator;
import com.pinpop.providerconcurrency.application.port.in.ProviderConcurrencyCoordinator.SourceOcrTrigger;
import com.pinpop.placeresolution.application.port.in.PrepareNaverPlaceCandidatesUseCase.InstagramAgeRestricted;
import java.nio.charset.StandardCharsets;
import java.time.Clock;
import java.time.Duration;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.EnumMap;
import java.util.List;
import java.util.Objects;
import java.util.Optional;
import java.util.function.Supplier;

public final class InstagramOcrSupplement {
    private static final Duration MODEL_LIMIT = Duration.ofSeconds(45);
    private static final System.Logger LOG = System.getLogger(InstagramOcrSupplement.class.getName());
    private final Supplier<InstagramOcrMediaUseCase> media;
    private final Supplier<InstagramOcrRecognition> recognition;
    private final InstagramOcrContextExtraction model;
    private final ProviderConcurrencyCoordinator concurrency;
    private final Clock clock;

    public InstagramOcrSupplement(Supplier<InstagramOcrMediaUseCase> media, Supplier<InstagramOcrRecognition> recognition,
            InstagramOcrContextExtraction model, ProviderConcurrencyCoordinator concurrency, Clock clock) {
        this.media = media;
        this.recognition = recognition;
        this.model = model;
        this.concurrency = concurrency;
        this.clock = clock;
    }

    Run start(OcrAdmission admission) {
        return new Run(admission);
    }

    static SourceOcrTrigger captionTrigger(SourceContextSnapshot snapshot) {
        var entries = snapshot.placeContexts();
        if (entries.size() >= 10) return null;
        var outcome = snapshot.contextExtraction();
        if (outcome.status().name().equals("NO_CANDIDATE") && ContextReasonCodes.NO_SUPPORTED_PLACE.equals(outcome.reasonCode()))
            return SourceOcrTrigger.NO_SUPPORTED_PLACE;
        Integer declared = snapshot.collectionContext().declaredPlaceCount().value();
        return declared != null && declared > entries.size() ? SourceOcrTrigger.DECLARED_COUNT_SHORTFALL : null;
    }

    enum Outcome { PHASE_UNAVAILABLE, SOURCE_UNAVAILABLE, NO_TEXT, INPUT_LIMIT, NO_EVIDENCE, EVIDENCE, FAILED }

    final class Run implements AutoCloseable {
        private final OcrAdmission worker;
        private InstagramOcrMediaUseCase.Source opened;
        private volatile boolean revoked;
        private volatile Long mediaDeadlineNanos;
        private volatile java.util.function.BooleanSupplier probeCancelled;

        Run(OcrAdmission worker) { this.worker = Objects.requireNonNull(worker); }

        Optional<String> structuredCaption(AcquireCurrentPublicDocumentUseCase.Command command) {
            try {
                probeCancelled = command.cancelled()::isCancelled;
                if (probeCancelled.getAsBoolean() || !open(command.target(), command.budget())) return Optional.empty();
                if (opened.captionState() == CaptionState.VERIFIED_EMPTY && opened.photos() != null)
                    return Optional.of("");
                if (opened.captionState() == CaptionState.PRESENT) {
                    var caption = Caption.fromRawText(opened.caption());
                    if (caption.status() == CaptionStatus.COLLECTED) return Optional.of(caption.text());
                }
                close();
            } catch (InstagramAgeRestricted restricted) {
                throw restricted;
            } catch (RuntimeException unavailable) {
                // Optional acquisition cannot invalidate the existing fallback.
            } finally {
                probeCancelled = null;
            }
            return Optional.empty();
        }

        boolean current() {
            if (!alive() || !worker.permitted().getAsBoolean()) {
                revoked = true;
                return false;
            }
            return true;
        }

        private boolean alive() {
            return !revoked && !worker.cancelled().getAsBoolean() && !Thread.currentThread().isInterrupted()
                    && clock.instant().isBefore(worker.deadline());
        }

        private boolean open(NormalizedInstagramUrl target, Duration budget) {
            if (target.inputRouteKind() != InputRouteKind.POST || budget.isZero() || budget.isNegative() || !current())
                return false;
            var acquire = media.get();
            if (acquire == null) return false;
            opened = acquire.open(new InstagramOcrMediaUseCase.Command(target, budget, this::mediaCancelled));
            if (opened.status() == SourceStatus.INSTAGRAM_AGE_RESTRICTED) throw new InstagramAgeRestricted();
            return opened.status() == SourceStatus.VERIFIED;
        }

        private boolean mediaCancelled() {
            Long deadline = mediaDeadlineNanos;
            var probe = probeCancelled;
            return probe != null && probe.getAsBoolean()
                    || deadline != null && deadline - System.nanoTime() <= 0 || !current();
        }

        List<InstagramOcrEvidence.Place> supplement(ResolvePlaceCandidatesCommand active, long deadline,
                AdmissionLease admission, SourceOcrTrigger trigger, NormalizedInstagramUrl target, String caption,
                String captionRegion, Supplier<java.util.Optional<ModelInferenceContext>> readiness) {
            if (target.inputRouteKind() != InputRouteKind.POST) return List.of();
            return supplement(active, deadline, admission, trigger, target, null, caption, captionRegion, readiness);
        }

        List<InstagramOcrEvidence.Place> supplement(ResolvePlaceCandidatesCommand active, long deadline,
                AdmissionLease admission, SourceOcrTrigger trigger, TikTokCarousel carousel, String caption,
                String captionRegion, Supplier<Optional<ModelInferenceContext>> readiness) {
            long now = System.nanoTime();
            long leaseWindow = Duration.between(clock.instant(), worker.deadline()).toNanos();
            long photoDeadline = Math.min(deadline, now + leaseWindow) - PlaceResolutionContract.LOOKUP_PHASE_DEADLINE.toNanos();
            return supplement(active, photoDeadline, admission, trigger, null, carousel, caption, captionRegion, readiness);
        }

        private List<InstagramOcrEvidence.Place> supplement(ResolvePlaceCandidatesCommand active, long deadline,
                AdmissionLease admission, SourceOcrTrigger trigger, NormalizedInstagramUrl target, TikTokCarousel carousel,
                String caption, String captionRegion, Supplier<Optional<ModelInferenceContext>> readiness) {
            if (trigger == null || budget(deadline).isZero() || !current()) return List.of();
            mediaDeadlineNanos = deadline;
            int attempts = 0, failures = 0, conflicts = 0;
            var omissions = new EnumMap<PhotoOmission, Integer>(PhotoOmission.class);
            var outcome = Outcome.PHASE_UNAVAILABLE;
            long started = System.nanoTime();
            CarouselPhotos session = null;
            try {
                var context = readiness.get();
                if (context.isEmpty() || !concurrency.openSourceOcrPhase(admission, trigger)) return List.of();
                outcome = Outcome.SOURCE_UNAVAILABLE;
                List<Integer> ordinals;
                Supplier<Optional<CarouselPhoto>> nextPhoto;
                if (carousel == null) {
                    if (opened == null && !open(target, budget(deadline))) return List.of();
                    CaptionState expected = trigger == SourceOcrTrigger.VERIFIED_EMPTY ? CaptionState.VERIFIED_EMPTY : CaptionState.PRESENT;
                    if (opened.photos() == null || opened.captionState() != expected
                            || expected == CaptionState.PRESENT && !Objects.equals(opened.caption(), caption)) return List.of();
                    ordinals = opened.ordinals();
                    nextPhoto = () -> opened.photos().next().map(photo -> {
                        if (photo.omission() == InstagramOcrMediaUseCase.Omission.INSTAGRAM_AGE_RESTRICTED)
                            throw new InstagramAgeRestricted();
                        return new CarouselPhoto(photo.ordinal(), photo.bytes(),
                                photo.omission() == null ? null : PhotoOmission.valueOf(photo.omission().name()), photo.attempts());
                    });
                } else {
                    session = carousel.open().open(budget(deadline), this::mediaCancelled);
                    if (session == null) return List.of();
                    ordinals = java.util.stream.IntStream.rangeClosed(1, carousel.size()).boxed().toList();
                    nextPhoto = session::next;
                }
                var recognizer = recognition.get();
                if (recognizer == null) return List.of();
                var photos = new ArrayList<InstagramOcrEvidence.Photo>();
                int inputBytes = caption.getBytes(StandardCharsets.UTF_8).length;
                for (int ordinal : ordinals) {
                    if (!current() || budget(deadline).isZero()) return List.of();
                    var next = nextPhoto.get();
                    if (next.isEmpty()) break;
                    var photo = next.orElseThrow();
                    attempts += photo.attempts();
                    if (photo.ordinal() != ordinal || photo.omission() != null) {
                        if (photo.omission() != null) omissions.merge(photo.omission(), 1, Integer::sum);
                        if (photo.bytes() != null) Arrays.fill(photo.bytes(), (byte) 0);
                        failures++;
                        continue;
                    }
                    try {
                        if (!current() || budget(deadline).isZero()) return List.of();
                        var result = recognizer.recognize(photo.bytes(), clock.instant().plus(budget(deadline)), this::alive, this::current);
                        conflicts += result.conflicts();
                        if (!result.success()) {
                            failures++;
                            continue;
                        }
                        if (inputBytes <= InstagramOcrContextExtraction.MAX_INPUT_BYTES) {
                            var evidence = new InstagramOcrEvidence.Photo(ordinal, result.lines());
                            if (!evidence.lines().isEmpty()) {
                                inputBytes += evidence.input().text().getBytes(StandardCharsets.UTF_8).length;
                                if (inputBytes <= InstagramOcrContextExtraction.MAX_INPUT_BYTES) photos.add(evidence);
                            }
                        }
                    } finally {
                        Arrays.fill(photo.bytes(), (byte) 0);
                    }
                }
                outcome = Outcome.INPUT_LIMIT;
                if (inputBytes > InstagramOcrContextExtraction.MAX_INPUT_BYTES) return List.of();
                outcome = Outcome.NO_TEXT;
                if (photos.isEmpty() || !current()) return List.of();
                var remaining = budget(deadline);
                if (remaining.isZero()) return List.of();
                boolean instagramNamedSearch = carousel == null;
                var proposed = model.extract(new InstagramOcrContextExtraction.Command(active.requestId(), caption,
                        context.orElseThrow(), minimum(remaining, MODEL_LIMIT), () -> !alive(), this::current, admission,
                        instagramNamedSearch),
                        photos.stream().map(InstagramOcrEvidence.Photo::input).toList());
                if (proposed.status() == InstagramOcrContextExtraction.Status.INPUT_LIMIT) {
                    outcome = Outcome.INPUT_LIMIT;
                    return List.of();
                }
                outcome = Outcome.FAILED;
                if (proposed.status() != InstagramOcrContextExtraction.Status.COMPLETED
                        || !current() || budget(deadline).isZero()) return List.of();
                String lookupArea = instagramNamedSearch
                        ? InstagramOcrEvidence.collectionLookupArea(proposed.collectionLookupArea(), caption) : null;
                var places = InstagramOcrEvidence.verify(proposed.places(), photos, captionRegion,
                        instagramNamedSearch, lookupArea);
                outcome = places.isEmpty() ? Outcome.NO_EVIDENCE : Outcome.EVIDENCE;
                return places;
            } catch (InstagramAgeRestricted restricted) {
                throw restricted;
            } catch (RuntimeException failed) {
                outcome = Outcome.FAILED;
                return List.of();
            } finally {
                LOG.log(System.Logger.Level.INFO,
                        (carousel == null ? "instagram_ocr" : "tiktok_carousel_ocr")
                                + " trigger={0} outcome={1} attempts={2} failures={3} conflicts={4} omissions={5} duration_ms={6}",
                        trigger.name(), outcome.name(), attempts, failures, conflicts, omissions.toString(),
                        Duration.ofNanos(System.nanoTime() - started).toMillis());
                if (session != null) session.close();
                close();
            }
        }

        private Duration budget(long deadline) {
            var leaseRemaining = Duration.between(clock.instant(), worker.deadline());
            return minimum(Duration.ofNanos(Math.max(0, deadline - System.nanoTime())),
                    leaseRemaining.isNegative() ? Duration.ZERO : leaseRemaining);
        }

        @Override public void close() {
            if (opened != null) {
                opened.close();
                opened = null;
            }
        }
    }

    private static Duration minimum(Duration a, Duration b) { return a.compareTo(b) < 0 ? a : b; }
}
