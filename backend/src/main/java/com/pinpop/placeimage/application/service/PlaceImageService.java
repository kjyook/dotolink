package com.pinpop.placeimage.application.service;

import com.pinpop.placeimage.application.port.in.*;
import com.pinpop.placeimage.application.port.out.*;
import com.pinpop.placeimage.domain.*;
import java.time.Duration;
import java.util.*;
import java.util.concurrent.Semaphore;
import java.util.function.LongSupplier;

/** Called after text terminal commit. Failures are values, and all transient candidates are released. */
public final class PlaceImageService implements PlaceImageCollectionUseCase, PlaceImageQueryUseCase {
    private final ImageRepository repository;
    private final ImageAssetProcessor processor;
    private final ImageObjectStore store;
    private final Semaphore delivery = new Semaphore(1);
    private final LongSupplier nanoTime;
    private final ImageCollectionObserver observer;
    public PlaceImageService(ImageRepository repository, ImageAssetProcessor processor, ImageObjectStore store) {
        this(repository, processor, store, System::nanoTime, ImageCollectionObserver.noop());
    }
    public PlaceImageService(ImageRepository repository, ImageAssetProcessor processor, ImageObjectStore store, ImageCollectionObserver observer) {
        this(repository, processor, store, System::nanoTime, observer);
    }
    PlaceImageService(ImageRepository repository, ImageAssetProcessor processor, ImageObjectStore store, LongSupplier nanoTime) {
        this(repository, processor, store, nanoTime, ImageCollectionObserver.noop());
    }
    PlaceImageService(ImageRepository repository, ImageAssetProcessor processor, ImageObjectStore store,
            LongSupplier nanoTime, ImageCollectionObserver observer) {
        this.repository = Objects.requireNonNull(repository); this.processor = Objects.requireNonNull(processor); this.store = Objects.requireNonNull(store);
        this.nanoTime = Objects.requireNonNull(nanoTime);
        this.observer = ImageCollectionObserver.safe(Objects.requireNonNull(observer));
    }
    @Override public PlaceImages.Result collect(UUID placeId, UUID deliveryId, List<PlaceImages.Candidate> candidates) {
        var basis = candidates == null || candidates.isEmpty() || candidates.get(0) == null ? PlaceImages.Basis.NONE
            : PlaceImages.Basis.valueOf(candidates.get(0).path().name());
        return collect(placeId, deliveryId, candidates, new PlaceImages.SelectionSummary(basis,
            candidates == null ? 0 : Math.min(candidates.size(), ImageLimits.CANDIDATES), 0));
    }
    @Override public PlaceImages.Result collect(UUID placeId, UUID deliveryId, List<PlaceImages.Candidate> candidates,
            PlaceImages.SelectionSummary selection) {
        var stats = new Measurements(selection);
        long started = nanoTime.getAsLong();
        ImageRepository.Claim claim = null;
        boolean acquired = false;
        long deliveryEnd = nanoTime.getAsLong() + Duration.ofSeconds(ImageLimits.DELIVERY_SECONDS).toNanos();
        try {
            acquired = delivery.tryAcquire();
            if (!acquired) return stats.result(new PlaceImages.Result(PlaceImages.Status.SKIPPED, 0, "CAPACITY"));
            var reserved = repository.claim(placeId, deliveryId, remaining(deliveryEnd));
            if (reserved.isEmpty()) return stats.result(new PlaceImages.Result(PlaceImages.Status.SKIPPED, 0, "REUSED_OR_BUSY"));
            claim = reserved.get();
            var selected = new ArrayList<UUID>();
            var hashes = new HashSet<String>();
            String reason = "NO_IMAGE";
            for (int index = 0; candidates != null && index < Math.min(candidates.size(), ImageLimits.CANDIDATES); index++) {
                var candidate = candidates.get(index);
                long end = Math.min(deliveryEnd, nanoTime.getAsLong() + Duration.ofSeconds(ImageLimits.CANDIDATE_SECONDS).toNanos());
                if (Thread.currentThread().isInterrupted() || nanoTime.getAsLong() >= deliveryEnd) { reason = Thread.currentThread().isInterrupted() ? "CANCELLED" : "TIMEOUT"; stats.reject(reason); break; }
                try {
                    var source = ImageMetadata.source(candidate.sourcePage());
                    stats.attempts++; stats.unmeasuredInputAttempts++;
                    var encoded = processor.fetchAndEncode(candidate.image(), remaining(end));
                    if (encoded.inputByteCount() > 0) {
                        stats.measuredInputBytes += encoded.inputByteCount(); stats.unmeasuredInputAttempts--;
                    }
                    String hash = ImageMetadata.hash(encoded.bytes());
                    if (hashes.contains(hash)) { stats.reject("CONTENT_DUPLICATE"); continue; }
                    UUID imageId = UUID.randomUUID();
                    String objectKey = "place-images/v1/" + imageId + ".webp";
                    var asset = new ImageRepository.PendingAsset(imageId, objectKey, source.origin(), source.digest(),
                            candidate.path().name(), candidate.ordinal(), encoded.width(), encoded.height(), encoded.bytes().length, hash);
                    // A fatal metadata failure invalidates this entire replacement, including earlier successes.
                    // Keep old current images and identify already-uploaded objects as unreferenced.
                    // A timed-out DB task can still be closing its transaction. Do not start more image I/O.
                    boolean persisted;
                    try { persisted = repository.reserve(claim, asset, remaining(end)); }
                    catch (RuntimeException failure) { selected.clear(); reason = persistenceReason(failure); stats.reject(reason); break; }
                    if (!persisted) { selected.clear(); reason = "STALE"; stats.reject(reason); break; }
                    stats.unconfirmedUploadAttempts++;
                    try { store.put(objectKey, encoded.bytes(), remaining(end)); }
                    catch (ImageFailure failure) {
                        if (failure.reason() == ImageFailure.Reason.TIMEOUT || failure.reason() == ImageFailure.Reason.CANCELLED) {
                            // An unconfirmed upload may still be exiting. Keep its reservation and stop image I/O.
                            reason = failure.reason().name(); stats.reject(reason); break;
                        }
                        throw failure;
                    }
                    stats.unconfirmedUploadAttempts--; stats.confirmedUploadBytes += encoded.bytes().length;
                    remaining(end);
                    try { persisted = repository.uploaded(claim, imageId, remaining(end)); }
                    catch (RuntimeException failure) { selected.clear(); reason = persistenceReason(failure); stats.reject(reason); break; }
                    if (!persisted) { selected.clear(); reason = "STALE"; stats.reject(reason); break; }
                    remaining(end);
                    selected.add(imageId); hashes.add(hash); reason = "COMPLETE";
                    if (selected.size() == ImageLimits.STORED) break;
                } catch (ImageFailure rejected) { reason = rejected.reason().name(); stats.reject(reason); }
                catch (RuntimeException rejected) { reason = "FAILED"; stats.reject(reason); }
                finally { if (candidate != null) candidate.release(); }
            }
            if (!repository.finish(claim, selected, reason, remaining(deliveryEnd))) return stats.result(new PlaceImages.Result(PlaceImages.Status.FAILED, 0, "STALE"));
            return stats.result(new PlaceImages.Result(selected.isEmpty() ? ("NO_IMAGE".equals(reason) ? PlaceImages.Status.EMPTY : PlaceImages.Status.FAILED) : PlaceImages.Status.READY, selected.size(), reason));
        } catch (RuntimeException failure) {
            stats.reject(persistenceReason(failure));
            if (claim != null) try { repository.finish(claim, List.of(), "FAILED", remaining(deliveryEnd)); } catch (RuntimeException ignored) { }
            return stats.result(new PlaceImages.Result(PlaceImages.Status.FAILED, 0, "FAILED"));
        } finally {
            if (candidates != null) for (var candidate : candidates) if (candidate != null) candidate.release();
            if (acquired) delivery.release();
            observer.record(stats.event(Duration.ofNanos(Math.max(0, nanoTime.getAsLong() - started))));
        }
    }
    @Override public void recover(UUID placeId, UUID deliveryId) {
        try { repository.recoverExpired(placeId, deliveryId, Duration.ofSeconds(2)); }
        catch (RuntimeException unavailable) { /* Terminal text delivery never becomes an image retry. */ }
    }
    @Override public Map<UUID, PlaceImages.Current> current(Collection<UUID> placeIds) {
        return new PlaceImageQueryService(repository).current(placeIds);
    }
    private static final class Measurements {
        final PlaceImages.SelectionSummary selection;
        final Map<ImageCollectionObserver.Reason,Integer> rejections = new EnumMap<>(ImageCollectionObserver.Reason.class);
        int attempts, unmeasuredInputAttempts, unconfirmedUploadAttempts;
        long measuredInputBytes, confirmedUploadBytes;
        PlaceImages.Result result = new PlaceImages.Result(PlaceImages.Status.FAILED, 0, "FAILED");
        Measurements(PlaceImages.SelectionSummary selection) {
            this.selection = Objects.requireNonNull(selection);
            if (selection.metadataExcludedCount() > 0)
                rejections.put(ImageCollectionObserver.Reason.METADATA_EXCLUDED, selection.metadataExcludedCount());
        }
        PlaceImages.Result result(PlaceImages.Result value) { result = value; return value; }
        void reject(String reason) { rejections.merge(reason(reason), 1, Integer::sum); }
        ImageCollectionObserver.Event event(Duration duration) {
            return new ImageCollectionObserver.Event(ImageCollectionObserver.Basis.valueOf(selection.basis().name()),
                ImageCollectionObserver.Outcome.valueOf(result.status().name()), reason(result.reason()),
                selection.candidateCount(), selection.metadataExcludedCount(), attempts, result.count(),
                measuredInputBytes, unmeasuredInputAttempts, confirmedUploadBytes, unconfirmedUploadAttempts, duration, rejections);
        }
        static ImageCollectionObserver.Reason reason(String value) {
            try { return ImageCollectionObserver.Reason.valueOf(value); }
            catch (RuntimeException invalid) { return ImageCollectionObserver.Reason.FAILED; }
        }
    }
    private static String persistenceReason(RuntimeException failure) {
        return failure instanceof ImageFailure rejected ? rejected.reason().name() : "PERSISTENCE";
    }
    private Duration remaining(long end) {
        long nanos = end - nanoTime.getAsLong();
        if (nanos <= 0) throw new ImageFailure(ImageFailure.Reason.TIMEOUT);
        return Duration.ofNanos(nanos);
    }
}
