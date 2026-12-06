package com.pinpop.extractionjob.application.port.out;

import java.time.Instant;
import java.math.BigDecimal;
import java.util.Arrays;
import java.util.List;
import java.util.Objects;
import java.util.UUID;

import com.pinpop.extractionjob.domain.ExtractionJobFailureCode;

/** Short-transaction state machine used by the Rabbit consumer and maintenance scheduler. */
public interface ExtractionJobWorkerStore {

    /** Read-only preclaim check. Older fakes fail closed when capacity is enabled. */
    default Eligibility eligibility(UUID jobId) { return new Eligibility(EligibilityKind.DEFER, null); }
    enum EligibilityKind { ELIGIBLE, DEFER, RECONCILE, IGNORE }
    record Eligibility(EligibilityKind kind, Instant processingDeadlineAt, com.pinpop.extractionjob.domain.ExtractionResultProfile resultProfile, String sourcePlatform) {
        public Eligibility(EligibilityKind kind, Instant deadline, com.pinpop.extractionjob.domain.ExtractionResultProfile profile, boolean tiktok) {
            this(kind, deadline, profile, tiktok ? "TIKTOK" : "INSTAGRAM");
        }
        public Eligibility(EligibilityKind kind, Instant deadline, com.pinpop.extractionjob.domain.ExtractionResultProfile profile) {
            this(kind, deadline, profile, false);
        }
        public Eligibility(EligibilityKind kind, Instant deadline) { this(kind,deadline,null); }
        public boolean tiktok() { return "TIKTOK".equals(sourcePlatform); }
        public boolean youtube() { return "YOUTUBE".equals(sourcePlatform); }
    }

	Claim claim(UUID jobId);

	boolean markProviderDispatchStarted(Lease lease);

	default boolean recordProgress(Lease lease, com.pinpop.extractionjob.domain.ExtractionProgressStage stage) {
		return false;
	}

	default DispatchAdmission admitProviderDispatch(Lease lease) {
		return markProviderDispatchStarted(lease) ? DispatchAdmission.STARTED : DispatchAdmission.STALE;
	}

    /** Read-only check before starting any new external OCR work. */
    default boolean currentForInstagramOcr(Lease lease) { return false; }

    default boolean currentForTikTok(Lease lease) { return false; }

    default boolean currentForYoutube(Lease lease) { return false; }

	boolean complete(Lease lease, Completion result);

    default boolean completeYoutube(Lease lease, Completion result, java.util.function.BooleanSupplier permitted) {
        return lease.youtube() && permitted.getAsBoolean() && complete(lease, result);
    }

    default boolean completeInstagramAgeRestriction(Lease lease) {
        return complete(lease, new Completion(Outcome.SOURCE_UNAVAILABLE, false, null, null));
    }

	void failAfterDispatch(Lease lease, ExtractionJobFailureCode code, boolean retryable);

	int failOverdue();

	int reconcileRetentionWithdrawal();

	int sweepExpired();

	sealed interface Claim permits Execute, Defer, Ignore { }

	record Execute(Lease lease) implements Claim { }

	/** A prior delivery still owns the prefetch-one lease; keep this message unacknowledged. */
	record Defer() implements Claim { }

	record Ignore() implements Claim { }

	record Lease(
			UUID jobId,
			UUID ownerId,
			String normalizedUrl,
			long processingFence,
			UUID leaseToken,
			Instant processingDeadlineAt,
			Instant expiresAt, com.pinpop.extractionjob.domain.ExtractionResultProfile resultProfile, Instant acceptedAt, Instant claimedAt, UUID dataEpoch,
            com.pinpop.extractionjob.domain.ExtractionJobOperation operation, Instant leaseUntil, String sourcePlatform) {
        public Lease(UUID jobId, UUID ownerId, String normalizedUrl, long fence, UUID token, Instant deadline,
                Instant expiry, com.pinpop.extractionjob.domain.ExtractionResultProfile profile, Instant accepted,
                Instant claimed, UUID epoch, com.pinpop.extractionjob.domain.ExtractionJobOperation operation, Instant leaseUntil,
                boolean tiktok) {
            this(jobId, ownerId, normalizedUrl, fence, token, deadline, expiry, profile, accepted, claimed,
                    epoch, operation, leaseUntil, tiktok ? "TIKTOK" : "INSTAGRAM");
        }
        public boolean tiktok() { return "TIKTOK".equals(sourcePlatform); }
        public boolean youtube() { return "YOUTUBE".equals(sourcePlatform); }
        public Lease(UUID jobId, UUID ownerId, String normalizedUrl, long fence, UUID token, Instant deadline,
                Instant expiry, com.pinpop.extractionjob.domain.ExtractionResultProfile profile, Instant accepted,
                Instant claimed, UUID epoch, com.pinpop.extractionjob.domain.ExtractionJobOperation operation, Instant leaseUntil) {
            this(jobId, ownerId, normalizedUrl, fence, token, deadline, expiry, profile, accepted, claimed, epoch,
                    operation, leaseUntil, false);
        }
        public Lease(UUID jobId, UUID ownerId, String normalizedUrl, long fence, UUID token, Instant deadline,
                Instant expiry, com.pinpop.extractionjob.domain.ExtractionResultProfile profile, Instant accepted,
                Instant claimed, UUID epoch) {
            this(jobId, ownerId, normalizedUrl, fence, token, deadline, expiry, profile, accepted, claimed, epoch, null, null);
        }
        public Lease(UUID jobId,UUID ownerId,String normalizedUrl,long fence,UUID token,Instant deadline,Instant expiry,com.pinpop.extractionjob.domain.ExtractionResultProfile profile,Instant accepted,Instant claimed) {
            this(jobId,ownerId,normalizedUrl,fence,token,deadline,expiry,profile,accepted,claimed,null);
        }
        public Lease(UUID jobId, UUID ownerId, String normalizedUrl, long processingFence, UUID leaseToken, Instant processingDeadlineAt, Instant expiresAt, com.pinpop.extractionjob.domain.ExtractionResultProfile resultProfile) {
            this(jobId, ownerId, normalizedUrl, processingFence, leaseToken, processingDeadlineAt, expiresAt, resultProfile, null, null);
        }
        public Lease(
			UUID jobId,
			UUID ownerId,
			String normalizedUrl,
			long processingFence,
			UUID leaseToken,
			Instant processingDeadlineAt,
			Instant expiresAt) {
            this(jobId, ownerId, normalizedUrl, processingFence, leaseToken, processingDeadlineAt, expiresAt, com.pinpop.extractionjob.domain.ExtractionResultProfile.LEGACY_V1, null, null);
        }
 }

	/** Place-resolution output reduced to the fields this feature is allowed to persist. */
	record Completion(
			Outcome outcome,
			boolean retryable,
			Selection selection,
			SnapshotIdentity snapshotIdentity, QualityData quality,NaverData naver,
            com.pinpop.extractionjob.domain.NaverFailureDiagnostic failureDiagnostic,String autoSaveDecision,
            Completion captionFallback) {
        public Completion(Outcome outcome,boolean retry,Selection selection,SnapshotIdentity identity,QualityData quality,
                NaverData naver,com.pinpop.extractionjob.domain.NaverFailureDiagnostic diagnostic,String autoSaveDecision) {
            this(outcome,retry,selection,identity,quality,naver,diagnostic,autoSaveDecision,null);
        }
        public Completion(Outcome outcome,boolean retry,Selection selection,SnapshotIdentity identity,QualityData quality,NaverData naver,com.pinpop.extractionjob.domain.NaverFailureDiagnostic diagnostic){this(outcome,retry,selection,identity,quality,naver,diagnostic,"RESULT_UNAVAILABLE");}
        public Completion(Outcome outcome,boolean retryable,Selection selection,SnapshotIdentity identity,QualityData quality){this(outcome,retryable,selection,identity,quality,null,null);}
        public Completion(Outcome outcome, boolean retryable, Selection selection, SnapshotIdentity snapshotIdentity) { this(outcome, retryable, selection, snapshotIdentity, null); }
		public Completion {
			Objects.requireNonNull(outcome, "outcome");Objects.requireNonNull(autoSaveDecision, "autoSaveDecision");
            if (captionFallback != null && (naver == null || captionFallback.captionFallback() != null
                    || captionFallback.selection() != null || captionFallback.quality() != null))
                throw new IllegalArgumentException("invalid Naver completion fallback");
			boolean ready = outcome == Outcome.READY;
			if(naver!=null) {
                if(quality!=null||selection!=null||!(ready||outcome==Outcome.NO_CANDIDATE||outcome==Outcome.PLACE_PROVIDER_UNAVAILABLE||outcome==Outcome.PROCESSING_DEADLINE_EXCEEDED)||ready!=(naver.candidateCount()>0))throw new IllegalArgumentException("invalid Naver completion");
            } else if (outcome == Outcome.PROCESSING_DEADLINE_EXCEEDED) {
                throw new IllegalArgumentException("retained processing deadline is Naver-only");
            } else if (quality != null ? (selection != null || !(ready || outcome == Outcome.NO_CANDIDATE || outcome == Outcome.PLACE_PROVIDER_UNAVAILABLE) || ready != (quality.selection().candidateCount() > 0))
                    : ready != (selection != null) || ready != (snapshotIdentity != null)) {
				throw new IllegalArgumentException(
						"READY alone carries durable selection and snapshot identity");
			}
            if (quality != null && outcome == Outcome.PLACE_PROVIDER_UNAVAILABLE
                    && !quality.lookupFailureRecovery()) throw new IllegalArgumentException("quality failure requires accepted rows without candidates");
			if(failureDiagnostic!=null&&(outcome!=Outcome.PLACE_PROVIDER_UNAVAILABLE))throw new IllegalArgumentException("diagnostic without causal provider failure");
            if (ready && quality == null && naver==null && selection.candidateCount() < 1) {
				throw new IllegalArgumentException("READY requires at least one candidate");
			}
		}
	}

    record NaverData(UUID dataEpoch,byte[] payload,int candidateCount,boolean partial,List<Right> rightsBindings) {
        public NaverData { Objects.requireNonNull(dataEpoch);payload=payload.clone();rightsBindings=List.copyOf(rightsBindings);
            if(payload.length>262144||candidateCount<0||candidateCount>50||rightsBindings.isEmpty()||rightsBindings.size()>3)throw new IllegalArgumentException("invalid Naver durable data"); }
        @Override public byte[] payload(){return payload.clone();}
        @Override public String toString(){return "NaverData[redacted]";}
    }
    record Right(String source,String rightsProfileId,String rightsProfileDigest,List<String> effectiveFieldAllowlist,Instant validUntil,Instant retentionDeadline) {
        public Right {effectiveFieldAllowlist=List.copyOf(effectiveFieldAllowlist);}
        @Override public String toString(){return "NaverResultRights[redacted]";}
    }

    record QualityData(com.pinpop.placeresolution.application.port.in.QualityPlaceSelection selection,
            com.pinpop.placeresolution.application.port.in.VerifiedPlaceSaveHandoff.Source source,
            List<com.pinpop.placeresolution.application.port.in.VerifiedPlaceSaveHandoff.SelectedCandidate> inventory) {
        public QualityData { Objects.requireNonNull(selection); Objects.requireNonNull(source); inventory = List.copyOf(inventory);
            if (inventory.size() != selection.candidateCount()) throw new IllegalArgumentException("quality inventory count"); }
        public boolean lookupFailureRecovery() {
            // The worker derives failure from the root outcome. A request deadline can
            // leave accepted rows NOT_STARTED (or finish after empty lookups), so no
            // particular row-level failure status is required for this recovery carrier.
            return inventory.isEmpty() && !selection.places().isEmpty();
        }
        @Override public String toString() { return "QualityData[redacted]"; }
    }

	enum Outcome {
		READY,
		NO_CANDIDATE,
		SOURCE_UNAVAILABLE,
		EXTRACTION_UNAVAILABLE,
		PLACE_PROVIDER_UNAVAILABLE,
        PROCESSING_DEADLINE_EXCEEDED,
		RESULT_INVALID
	}

	enum DispatchAdmission {
		STARTED,
		BUDGET_EXHAUSTED,
		STALE
	}

	record Selection(Source source, List<Place> places) {
		public Selection {
			Objects.requireNonNull(source, "source");
			places = List.copyOf(Objects.requireNonNull(places, "places"));
			if (places.isEmpty() || places.size() > 10) {
				throw new IllegalArgumentException("places must contain 1..10 entries");
			}
		}
		public int candidateCount() {
			return places.stream().mapToInt(place -> place.candidates().size()).sum();
		}
	}

	/** Source title/tags deliberately stay in the immutable source-context snapshot. */
	record Source(String platform, String normalizedUrl, String resolvedContentType,
			String previewImageUrl) {
		public Source {
			if (!"INSTAGRAM".equals(platform)) {
				throw new IllegalArgumentException("platform must be INSTAGRAM");
			}
			Objects.requireNonNull(normalizedUrl, "normalizedUrl");
			Objects.requireNonNull(resolvedContentType, "resolvedContentType");
		}
	}

	record Place(String placeContextId, String captionPlaceName, String status,
			List<Candidate> candidates) {
		public Place {
			Objects.requireNonNull(placeContextId, "placeContextId");
			Objects.requireNonNull(captionPlaceName, "captionPlaceName");
			if (!("CANDIDATES".equals(status) || "NO_CANDIDATE".equals(status)
					|| "UNAVAILABLE".equals(status))) {
				throw new IllegalArgumentException("invalid async place status");
			}
			candidates = List.copyOf(Objects.requireNonNull(candidates, "candidates"));
			if (("CANDIDATES".equals(status)) != !candidates.isEmpty()
					|| candidates.size() > 5) {
				throw new IllegalArgumentException("place status must match candidate count");
			}
		}
	}

	record Candidate(
			String candidateId,
			String provider,
			String providerPlaceId,
			String placeName,
			String categoryName,
			String categoryGroupCode,
			String categoryGroupName,
			String phone,
			String addressName,
			String roadAddressName,
			BigDecimal longitude,
			BigDecimal latitude,
			String placeUrl,
			int providerRank,
			String regionMatch) {
		public Candidate {
			Objects.requireNonNull(candidateId, "candidateId");
			if (!"KAKAO".equals(provider)) {
				throw new IllegalArgumentException("provider must be KAKAO");
			}
			Objects.requireNonNull(providerPlaceId, "providerPlaceId");
			Objects.requireNonNull(placeName, "placeName");
			Objects.requireNonNull(longitude, "longitude");
			Objects.requireNonNull(latitude, "latitude");
			Objects.requireNonNull(placeUrl, "placeUrl");
			if (providerRank < 1 || providerRank > 5
					|| !("VERIFIED".equals(regionMatch) || "UNKNOWN".equals(regionMatch))) {
				throw new IllegalArgumentException("invalid async candidate projection");
			}
		}
	}

	final class SnapshotIdentity {
		private final UUID snapshotId;
		private final byte[] sourceContentSha256;
		private final byte[] extractionContractSha256;
		private final byte[] extractionOutputSha256;
		private final Instant providerSnapshotObservedAt;

		public SnapshotIdentity(UUID snapshotId, byte[] sourceContentSha256,
				byte[] extractionContractSha256, byte[] extractionOutputSha256,
				Instant providerSnapshotObservedAt) {
			this.snapshotId = Objects.requireNonNull(snapshotId, "snapshotId");
			this.sourceContentSha256 = digest(sourceContentSha256, "sourceContentSha256");
			this.extractionContractSha256 = digest(
					extractionContractSha256, "extractionContractSha256");
			this.extractionOutputSha256 = digest(
					extractionOutputSha256, "extractionOutputSha256");
			this.providerSnapshotObservedAt = Objects.requireNonNull(
					providerSnapshotObservedAt, "providerSnapshotObservedAt");
		}

		public UUID snapshotId() { return this.snapshotId; }
		public byte[] sourceContentSha256() { return this.sourceContentSha256.clone(); }
		public byte[] extractionContractSha256() { return this.extractionContractSha256.clone(); }
		public byte[] extractionOutputSha256() { return this.extractionOutputSha256.clone(); }
		public Instant providerSnapshotObservedAt() { return this.providerSnapshotObservedAt; }

		private static byte[] digest(byte[] value, String field) {
			if (value == null || value.length != 32) {
				throw new IllegalArgumentException(field + " must contain exactly 32 bytes");
			}
			return Arrays.copyOf(value, value.length);
		}
	}
}
