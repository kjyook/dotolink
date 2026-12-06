package com.pinpop.placeimage.application.service;

import java.time.Duration;
import java.util.*;
import java.util.concurrent.Semaphore;
import java.util.function.LongSupplier;
import com.pinpop.placeimage.application.port.out.*;
import com.pinpop.placeimage.application.port.out.NeutralImageRepository.*;
import com.pinpop.placeimage.domain.*;

/** One terminal text delivery, frozen eight candidates, no reacquisition or image retry job. */
public final class NeutralPlaceImageService {
    public enum Status { READY, EMPTY, FAILED, SKIPPED }
    public record Result(Status status, int stored, int attempts, int qualityExcluded, int duplicateExcluded, FinishReason reason) { }
    /** W3 binds fresh owner/epoch/fence/source rights and a bounded short-transaction deadline. */
    public interface Control {
        void check(Duration remaining, Set<UUID> sourceUses);
    }
    public static final class Stop extends RuntimeException {
        private final FinishReason reason;
        public Stop(FinishReason reason) { super(reason.name(), null, false, false); this.reason = Objects.requireNonNull(reason); }
        public FinishReason reason() { return reason; }
    }
    private final NeutralImageRepository repository;
    private final ImageAssetProcessor processor;
    private final ImageObjectStore store;
    private final LongSupplier nanoTime;
    private final Semaphore capacity = new Semaphore(1);
    public NeutralPlaceImageService(NeutralImageRepository repository, ImageAssetProcessor processor, ImageObjectStore store) {
        this(repository, processor, store, System::nanoTime);
    }
    NeutralPlaceImageService(NeutralImageRepository repository, ImageAssetProcessor processor, ImageObjectStore store, LongSupplier nanoTime) {
        this.repository = Objects.requireNonNull(repository); this.processor = Objects.requireNonNull(processor);
        this.store = Objects.requireNonNull(store); this.nanoTime = Objects.requireNonNull(nanoTime);
    }
    public Result collect(Scope scope, UUID jobId, List<NeutralImageCandidate> candidates, Control control) {
        Objects.requireNonNull(candidates); Objects.requireNonNull(control);
        Claim claim = null; boolean acquired = false; int attempts = 0, quality = 0, duplicates = 0;
        List<UUID> selected = new ArrayList<>(); Set<String> hashes = new HashSet<>();
        Set<UUID> selectedSources = new HashSet<>(); FinishReason reason = FinishReason.NO_IMAGE;
        long deliveryEnd = nanoTime.getAsLong() + Duration.ofSeconds(ImageLimits.DELIVERY_SECONDS).toNanos();
        try {
            if (candidates.size() > ImageLimits.CANDIDATES || candidates.stream().map(NeutralImageCandidate::ordinal).distinct().count() != candidates.size())
                throw new IllegalArgumentException("invalid frozen image set");
            acquired = capacity.tryAcquire();
            if (!acquired) return new Result(Status.SKIPPED, 0, 0, 0, 0, FinishReason.CANCELLED);
            control.check(remaining(deliveryEnd), Set.of());
            claim = repository.claim(scope, jobId).orElse(null);
            if (claim == null) return new Result(Status.SKIPPED, 0, 0, 0, 0, FinishReason.STALE_TARGET);
            for (var candidate : candidates) {
                long end = Math.min(deliveryEnd, nanoTime.getAsLong() + Duration.ofSeconds(ImageLimits.CANDIDATE_SECONDS).toNanos());
                if (Thread.currentThread().isInterrupted() || nanoTime.getAsLong() >= deliveryEnd) { reason = FinishReason.CANCELLED; break; }
                Set<UUID> sources = new HashSet<>(selectedSources); sources.add(candidate.sourceUseId());
                try {
                    control.check(remaining(end), Set.copyOf(sources));
                    attempts++;
                    var encoded = processor.fetchAndEncode(candidate.url(), remaining(end));
                    remaining(end);
                    // The strict processor validates source dimensions before downscaling. Do not test the resized short side here.
                    String hash = ImageMetadata.hash(encoded.bytes());
                    if (hashes.contains(hash)) { duplicates++; continue; }
                    UUID id = UUID.randomUUID(); String key = "place-images/v1/" + id + ".webp";
                    var asset = new PendingAsset(id, candidate.sourceUseId(), key, candidate.origin(), candidate.pageDigest(), hash,
                        candidate.ordinal(), encoded.width(), encoded.height(), encoded.inputByteCount(), encoded.bytes().length, claim.policyVersion());
                    control.check(remaining(end), Set.copyOf(sources));
                    if (!repository.reserve(claim, asset)) throw new Stop(FinishReason.STALE_TARGET);
                    control.check(remaining(end), Set.copyOf(sources));
                    try { store.put(key, encoded.bytes(), remaining(end)); }
                    catch (ImageFailure uploadFailure) {
                        if (uploadFailure.reason() == ImageFailure.Reason.TIMEOUT || uploadFailure.reason() == ImageFailure.Reason.CANCELLED) {
                            reason = FinishReason.CANCELLED; break; // No further I/O while an upload may still be exiting.
                        }
                        throw uploadFailure;
                    }
                    control.check(remaining(end), Set.copyOf(sources));
                    if (!repository.uploaded(claim, id)) throw new Stop(FinishReason.STALE_TARGET);
                    selected.add(id); selectedSources.add(candidate.sourceUseId()); hashes.add(hash); reason = FinishReason.COLLECTED;
                    if (selected.size() == ImageLimits.STORED) break;
                } catch (ImageQualityRejection excluded) { quality++; }
                catch (Stop stopped) { selected.clear(); selectedSources.clear(); reason = stopped.reason(); break; }
                catch (ImageFailure rejected) {
                    if (rejected.reason() == ImageFailure.Reason.TIMEOUT || rejected.reason() == ImageFailure.Reason.CANCELLED) {
                        reason = FinishReason.CANCELLED;
                        if (Thread.currentThread().isInterrupted() || nanoTime.getAsLong() >= deliveryEnd) break;
                        continue; // A terminated decoder/download consumes this candidate, not the remaining list.
                    }
                    if (rejected.reason() == ImageFailure.Reason.PERSISTENCE || rejected.reason() == ImageFailure.Reason.STALE) {
                        selected.clear(); selectedSources.clear(); reason = FinishReason.PERSISTENCE; break;
                    }
                    reason = FinishReason.FAILED;
                } catch (RuntimeException persistenceOrInvalidAsset) {
                    selected.clear(); selectedSources.clear(); reason = FinishReason.PERSISTENCE; break;
                } finally { candidate.close(); }
            }
            control.check(remaining(deliveryEnd), Set.copyOf(selectedSources));
            if (!selected.isEmpty()) reason = FinishReason.COLLECTED;
            if (!repository.finish(claim, selected, reason)) return new Result(Status.FAILED, 0, attempts, quality, duplicates, FinishReason.STALE_TARGET);
            return new Result(!selected.isEmpty() ? Status.READY : reason == FinishReason.NO_IMAGE ? Status.EMPTY : Status.FAILED,
                selected.size(), attempts, quality, duplicates, reason);
        } catch (RuntimeException stopped) {
            reason = stopped instanceof Stop stop ? stop.reason()
                : stopped instanceof ImageFailure failure && (failure.reason() == ImageFailure.Reason.TIMEOUT || failure.reason() == ImageFailure.Reason.CANCELLED)
                    ? FinishReason.CANCELLED : FinishReason.PERSISTENCE;
            if (claim != null) try {
                // No more image I/O or publication after the delivery deadline. Use only the bounded DB settlement allowance.
                control.check(Duration.ofSeconds(6), Set.of());
                if (!repository.finish(claim, List.of(), reason)) repository.recoverExpired(scope, jobId);
            } catch (RuntimeException ignored) { /* W3 also reconciles a lost/expired claim before ACK. */ }
            return new Result(Status.FAILED, 0, attempts, quality, duplicates, reason);
        } finally { candidates.forEach(NeutralImageCandidate::close); if (acquired) capacity.release(); }
    }
    private Duration remaining(long end) {
        long left = end - nanoTime.getAsLong();
        if (left <= 0 || Thread.currentThread().isInterrupted()) throw new ImageFailure(ImageFailure.Reason.TIMEOUT);
        return Duration.ofNanos(left);
    }
}
