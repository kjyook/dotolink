package com.pinpop.extractionjob.application.port.out;

import com.pinpop.extraction.application.port.in.SocialSourceContract;
import java.time.Instant;
import java.util.Objects;
import java.util.UUID;

/** Decrypts the owner-private durable projection without crossing into another feature. */
public interface ExtractionJobResultStore {

	Load load(UUID ownerId, UUID jobId);
    default Load loadV2(UUID ownerId, UUID jobId) { return load(ownerId, jobId); }

	default Load loadV3(UUID owner,UUID job,UUID epoch){return new Rejected(Reason.RESULT_PROFILE_UNSUPPORTED);}
    default Load loadV3(UUID owner, UUID job, UUID epoch, boolean includeTikTok) { return loadV3(owner, job, epoch); }

    default Load loadV3(UUID owner, UUID job, UUID epoch, SocialSourceContract contract) {
        return loadV3(owner, job, epoch, contract.includesTikTok());
    }

	sealed interface Load permits Stored, StoredQuality, StoredNaver, Rejected { }

	record Stored(
			UUID jobId,
			long resultRevision,
			byte[] resultDigest,
			Instant expiresAt,
			ExtractionJobWorkerStore.Selection selection,
			ExtractionJobWorkerStore.SnapshotIdentity snapshotIdentity) implements Load {
		public Stored {
			Objects.requireNonNull(jobId, "jobId");
			if (resultRevision < 1 || resultRevision > 9_007_199_254_740_991L) {
				throw new IllegalArgumentException("resultRevision is outside the JS-safe range");
			}
			if (resultDigest == null || resultDigest.length != 32) {
				throw new IllegalArgumentException("resultDigest must contain exactly 32 bytes");
			}
			resultDigest = resultDigest.clone();
			Objects.requireNonNull(expiresAt, "expiresAt");
			Objects.requireNonNull(selection, "selection");
			Objects.requireNonNull(snapshotIdentity, "snapshotIdentity");
		}
		@Override public byte[] resultDigest() { return this.resultDigest.clone(); }
	}

    record StoredQuality(UUID jobId, long resultRevision, byte[] resultDigest, Instant expiresAt,
            ExtractionJobWorkerStore.QualityData quality,
            ExtractionJobWorkerStore.SnapshotIdentity snapshotReference) implements Load {
        public StoredQuality(UUID jobId, long revision, byte[] digest, Instant expiry, ExtractionJobWorkerStore.QualityData quality) {
            this(jobId, revision, digest, expiry, quality, null);
        }
        public StoredQuality { resultDigest = resultDigest.clone(); }
        @Override public byte[] resultDigest() { return resultDigest.clone(); }
        @Override public String toString() { return "StoredQuality[redacted]"; }
    }

    record StoredNaver(UUID jobId,long resultRevision,byte[] resultDigest,Instant expiresAt,UUID dataEpoch,
            ExtractionJobWorkerStore.NaverData naver,ExtractionJobWorkerStore.SnapshotIdentity snapshotReference,String sourcePlatform) implements Load {
        public StoredNaver(UUID job, long revision, byte[] digest, Instant expiry, UUID epoch,
                ExtractionJobWorkerStore.NaverData naver, ExtractionJobWorkerStore.SnapshotIdentity snapshot, boolean tiktok) {
            this(job, revision, digest, expiry, epoch, naver, snapshot, tiktok ? "TIKTOK" : "INSTAGRAM");
        }
        public boolean tiktok() { return "TIKTOK".equals(sourcePlatform); }
        public boolean youtube() { return "YOUTUBE".equals(sourcePlatform); }
        public StoredNaver(UUID job, long revision, byte[] digest, Instant expiry, UUID epoch,
                ExtractionJobWorkerStore.NaverData naver, ExtractionJobWorkerStore.SnapshotIdentity snapshot) {
            this(job, revision, digest, expiry, epoch, naver, snapshot, false);
        }
        public StoredNaver {resultDigest=resultDigest.clone();}
        @Override public byte[] resultDigest(){return resultDigest.clone();}
        @Override public String toString(){return "StoredNaverResult[redacted]";}
    }

	record Rejected(Reason reason) implements Load {
		public Rejected { Objects.requireNonNull(reason, "reason"); }
	}

	enum Reason {
		NOT_FOUND,
		RESULT_NOT_READY,
        RESULT_PROFILE_UNSUPPORTED,
		RESULT_FAILED,
		RESULT_EMPTY,
		RESULT_EXPIRED,
		FEATURE_UNAVAILABLE,
		RESULT_PROJECTION_INVALID,
        PLACE_DATA_EPOCH_EXPIRED,
        PLACE_CAPABILITY_UNAVAILABLE,
		INTERNAL_RETRYABLE
	}
}
