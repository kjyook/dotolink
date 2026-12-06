package com.pinpop.extractionjob.application.port.in;

import com.pinpop.extraction.application.port.in.SocialSourceContract;
import java.time.Instant;
import java.util.UUID;

/** Returns the current encrypted-result projection as bounded quote-free bytes, without proof issuance. */
public interface ReadNaverExtractionSourceUseCase {
    Source readNaverSource(UUID owner,UUID epoch,UUID job,long revision,long deadlineNanos);
    default Source readSource(UUID owner, UUID epoch, UUID job, long revision, long deadlineNanos) {
        return readNaverSource(owner, epoch, job, revision, deadlineNanos);
    }
    default Source readSource(UUID owner, UUID epoch, UUID job, long revision, long deadline, SocialSourceContract contract) {
        return readSource(owner, epoch, job, revision, deadline);
    }
    record Source(UUID jobId,long resultRevision,String resultDigest,Instant expiresAt,UUID dataEpoch,byte[] projection, String sourcePlatform) {
        public Source(UUID job, long revision, String digest, Instant expiry, UUID epoch, byte[] projection, boolean tiktok) {
            this(job, revision, digest, expiry, epoch, projection, tiktok ? "TIKTOK" : "INSTAGRAM");
        }
        public boolean tiktok() { return "TIKTOK".equals(sourcePlatform); }
        public boolean youtube() { return "YOUTUBE".equals(sourcePlatform); }

        public Source(UUID job, long revision, String digest, Instant expiry, UUID epoch, byte[] projection) {
            this(job, revision, digest, expiry, epoch, projection, false);
        }
        public Source{projection=projection.clone();}
        @Override public byte[] projection(){return projection.clone();}
        @Override public String toString(){return "NaverExtractionSource[redacted]";}
    }
}
