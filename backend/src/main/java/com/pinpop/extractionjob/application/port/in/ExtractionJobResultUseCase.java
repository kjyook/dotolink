package com.pinpop.extractionjob.application.port.in;

import com.pinpop.extraction.application.port.in.SocialSourceContract;
import java.time.Instant;
import java.util.UUID;

import com.pinpop.placeresolution.application.port.in.PreparedAsyncPlaceCandidateResolution;

/** Authenticated immutable result read and fresh proof issuance boundary. */
public interface ExtractionJobResultUseCase {

	Result read(UUID ownerId, UUID jobId);
    default Result readV2(UUID ownerId, UUID jobId) { return read(ownerId, jobId); }

	default Result readV3(UUID owner,UUID job){return new Rejected(Reason.FEATURE_UNAVAILABLE);}

    default Result readV3(UUID owner, UUID job, String contract, boolean includeTikTok) { return readV3(owner, job, contract); }

    default Result readV3(UUID owner, UUID job, String contract, SocialSourceContract selector) {
        return readV3(owner, job, contract, selector.includesTikTok());
    }
    default Result readV3(UUID owner,UUID job,String contract){return "neutral-v2".equals(contract)?readV3(owner,job):new Rejected(Reason.PLACE_CONTRACT_REQUIRED);}
	sealed interface Result permits Found, QualityFound, NaverFound, Rejected { }
	record Found(UUID jobId, long resultRevision, Instant expiresAt,
			PreparedAsyncPlaceCandidateResolution.Selection selection,
			String saveProof, Instant saveProofExpiresAt) implements Result { }
    record QualityFound(UUID jobId, long resultRevision, Instant expiresAt,
            com.pinpop.placeresolution.application.port.in.QualityPlaceSelection selection,
            String saveProof, Instant saveProofExpiresAt) implements Result { }

    record NaverFound(UUID jobId,long resultRevision,Instant expiresAt,UUID dataEpoch,ExtractionJobUseCase.Found job,
            java.util.Map<String,Object> selection,String saveProof,Instant saveProofExpiresAt,String schemaVersion) implements Result {
        public NaverFound(UUID jobId,long resultRevision,Instant expiresAt,UUID dataEpoch,ExtractionJobUseCase.Found job,java.util.Map<String,Object> selection,String saveProof,Instant saveProofExpiresAt){this(jobId,resultRevision,expiresAt,dataEpoch,job,selection,saveProof,saveProofExpiresAt,"extraction-job-selection.v4");}
        public NaverFound{if(!java.util.Set.of("extraction-job-selection.v3","extraction-job-selection.v4","extraction-job-selection.tiktok.v1","extraction-job-selection.youtube.v1").contains(schemaVersion))throw new IllegalArgumentException("Naver result version");}
        @Override public String toString(){return "NaverResultFound[redacted]";}
    }

	record Rejected(Reason reason) implements Result { }

	enum Reason {
		NOT_FOUND,
		RESULT_NOT_READY,
        RESULT_PROFILE_UNSUPPORTED,
		RESULT_FAILED,
		RESULT_EMPTY,
		RESULT_EXPIRED,
		RESULT_PROJECTION_INVALID,
		FEATURE_UNAVAILABLE,
        PLACE_CONTRACT_REQUIRED,
        PLACE_DATA_EPOCH_EXPIRED,
        PLACE_CAPABILITY_UNAVAILABLE,
		INTERNAL_RETRYABLE
	}
}
