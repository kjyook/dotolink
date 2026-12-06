package com.pinpop.extractionjob.application.port.in;

import com.pinpop.extraction.application.port.in.SocialSourceContract;
import java.util.List;
import java.util.UUID;

import com.pinpop.extractionjob.domain.ExtractionJobView;

public interface ExtractionJobUseCase {

	Result create(CreateCommand command);

	Result retry(RetryCommand command);

	Result createFromExtension(ExtensionCreateCommand command);

	Result get(UUID ownerId, UUID jobId);

	default Result getProgress(UUID ownerId, UUID jobId) { return get(ownerId, jobId); }

	ListResult list(UUID ownerId, int limit, String cursor);

	Result dismiss(UUID ownerId, UUID jobId);

    default Result get(UUID ownerId, UUID jobId, boolean includeTikTok) { return get(ownerId, jobId); }
    default Result getProgress(UUID ownerId, UUID jobId, boolean includeTikTok) { return getProgress(ownerId, jobId); }
    default ListResult list(UUID ownerId, int limit, String cursor, boolean includeTikTok) { return list(ownerId, limit, cursor); }
    default Result dismiss(UUID ownerId, UUID jobId, boolean includeTikTok) { return dismiss(ownerId, jobId); }

    default Result get(UUID ownerId, UUID jobId, SocialSourceContract contract) {
        return get(ownerId, jobId, contract.includesTikTok());
    }
    default Result getProgress(UUID ownerId, UUID jobId, SocialSourceContract contract) {
        return getProgress(ownerId, jobId, contract.includesTikTok());
    }
    default ListResult list(UUID ownerId, int limit, String cursor, SocialSourceContract contract) {
        return list(ownerId, limit, cursor, contract.includesTikTok());
    }
    default Result dismiss(UUID ownerId, UUID jobId, SocialSourceContract contract) {
        return dismiss(ownerId, jobId, contract.includesTikTok());
    }

	record CreateCommand(UUID ownerId, UUID sessionId, String submittedUrl,
			UUID clientRequestId, UUID deviceRegistrationId, com.pinpop.extractionjob.domain.ExtractionResultProfile resultProfile,String placeContract,boolean hybridCompletion,SocialSourceContract sourceContract) {
        public CreateCommand(UUID owner, UUID session, String url, UUID request, UUID device, com.pinpop.extractionjob.domain.ExtractionResultProfile profile, String contract, boolean hybrid, boolean includeTikTok) {
            this(owner, session, url, request, device, profile, contract, hybrid, SocialSourceContract.tiktok(includeTikTok));
        }
        public boolean tiktokContract() { return sourceContract.includesTikTok(); }

        public CreateCommand(UUID owner, UUID session, String url, UUID request, UUID device, com.pinpop.extractionjob.domain.ExtractionResultProfile profile, String contract, boolean hybrid) {
            this(owner, session, url, request, device, profile, contract, hybrid, false);
        }
        public CreateCommand(UUID owner,UUID session,String url,UUID request,UUID device,com.pinpop.extractionjob.domain.ExtractionResultProfile profile,String contract){this(owner,session,url,request,device,profile,contract,false);}
        public CreateCommand(UUID ownerId, UUID sessionId, String submittedUrl,
			UUID clientRequestId, UUID deviceRegistrationId) {
            this(ownerId, sessionId, submittedUrl, clientRequestId, deviceRegistrationId, com.pinpop.extractionjob.domain.ExtractionResultProfile.LEGACY_V1);
        }

        public CreateCommand(UUID owner,UUID session,String url,UUID request,UUID device,com.pinpop.extractionjob.domain.ExtractionResultProfile profile){this(owner,session,url,request,device,profile,profile==com.pinpop.extractionjob.domain.ExtractionResultProfile.NAVER_V1?"neutral-v2":null);}

	}

	record RetryCommand(UUID ownerId, UUID sessionId, UUID parentJobId,
			UUID clientRequestId, UUID deviceRegistrationId, com.pinpop.extractionjob.domain.ExtractionResultProfile resultProfile,String placeContract,boolean hybridCompletion,SocialSourceContract sourceContract) {
        public RetryCommand(UUID owner, UUID session, UUID parent, UUID request, UUID device, com.pinpop.extractionjob.domain.ExtractionResultProfile profile, String contract, boolean hybrid, boolean includeTikTok) {
            this(owner, session, parent, request, device, profile, contract, hybrid, SocialSourceContract.tiktok(includeTikTok));
        }
        public boolean tiktokContract() { return sourceContract.includesTikTok(); }

        public RetryCommand(UUID owner, UUID session, UUID parent, UUID request, UUID device, com.pinpop.extractionjob.domain.ExtractionResultProfile profile, String contract, boolean hybrid) {
            this(owner, session, parent, request, device, profile, contract, hybrid, false);
        }
        public RetryCommand(UUID owner,UUID session,UUID parent,UUID request,UUID device,com.pinpop.extractionjob.domain.ExtractionResultProfile profile,String contract){this(owner,session,parent,request,device,profile,contract,false);}
        public RetryCommand(UUID ownerId, UUID sessionId, UUID parentJobId,
			UUID clientRequestId, UUID deviceRegistrationId) {
            this(ownerId, sessionId, parentJobId, clientRequestId, deviceRegistrationId, com.pinpop.extractionjob.domain.ExtractionResultProfile.LEGACY_V1);
        }

        public RetryCommand(UUID owner,UUID session,UUID parent,UUID request,UUID device,com.pinpop.extractionjob.domain.ExtractionResultProfile profile){this(owner,session,parent,request,device,profile,profile==com.pinpop.extractionjob.domain.ExtractionResultProfile.NAVER_V1?"neutral-v2":null);}

	}

	record ExtensionCreateCommand(UUID ownerId, UUID sessionId, UUID grantRowId,
			long grantGeneration, UUID boundDeviceId, Long boundDeviceGeneration,
			String submittedUrl, UUID clientRequestId, com.pinpop.extractionjob.domain.ExtractionResultProfile resultProfile,String placeContract,boolean hybridCompletion,SocialSourceContract sourceContract) {
        public ExtensionCreateCommand(UUID owner, UUID session, UUID grant, long generation, UUID device, Long deviceGeneration, String url, UUID request, com.pinpop.extractionjob.domain.ExtractionResultProfile profile, String contract, boolean hybrid, boolean includeTikTok) {
            this(owner, session, grant, generation, device, deviceGeneration, url, request, profile, contract, hybrid, SocialSourceContract.tiktok(includeTikTok));
        }
        public boolean tiktokContract() { return sourceContract.includesTikTok(); }

        public ExtensionCreateCommand(UUID owner, UUID session, UUID grant, long generation, UUID device, Long deviceGeneration, String url, UUID request, com.pinpop.extractionjob.domain.ExtractionResultProfile profile, String contract, boolean hybrid) {
            this(owner, session, grant, generation, device, deviceGeneration, url, request, profile, contract, hybrid, false);
        }
        public ExtensionCreateCommand(UUID owner,UUID session,UUID grant,long generation,UUID device,Long deviceGeneration,String url,UUID request,com.pinpop.extractionjob.domain.ExtractionResultProfile profile,String contract){this(owner,session,grant,generation,device,deviceGeneration,url,request,profile,contract,false);}
        public ExtensionCreateCommand(UUID ownerId, UUID sessionId, UUID grantRowId,
			long grantGeneration, UUID boundDeviceId, Long boundDeviceGeneration,
			String submittedUrl, UUID clientRequestId) {
            this(ownerId, sessionId, grantRowId, grantGeneration, boundDeviceId, boundDeviceGeneration, submittedUrl, clientRequestId, com.pinpop.extractionjob.domain.ExtractionResultProfile.LEGACY_V1);
        }

        public ExtensionCreateCommand(UUID owner,UUID session,UUID grant,long generation,UUID device,Long deviceGeneration,String url,UUID request,com.pinpop.extractionjob.domain.ExtractionResultProfile profile){this(owner,session,grant,generation,device,deviceGeneration,url,request,profile,profile==com.pinpop.extractionjob.domain.ExtractionResultProfile.NAVER_V1?"neutral-v2":null);}

	}

	sealed interface Result permits Found, ProgressFound, Rejected {
	}

	record ProgressFound(Found result, String stage) implements Result { }

	record Found(ExtractionJobView job, boolean accepted, boolean instagramAgeRestricted) implements Result {
        public Found(ExtractionJobView job, boolean accepted) { this(job, accepted, false); }
	}

	record Rejected(Reason reason, boolean userQuota) implements Result {
        public Rejected(Reason reason) { this(reason, false); }
	}

	record ListResult(List<ExtractionJobView> items, String nextCursor, Reason failure,UUID dataEpoch) {
		public ListResult(List<ExtractionJobView> items,String nextCursor,Reason failure){this(items,nextCursor,failure,null);}
		public ListResult {
			items = items == null ? List.of() : List.copyOf(items);
		}

		public static ListResult failed(Reason reason) {
			return new ListResult(List.of(), null, reason);
		}
	}

	enum Reason {
		REQUEST_INVALID,
		NOT_FOUND,
		IDEMPOTENCY_CONFLICT,
        TIKTOK_ADMISSION_DISABLED,
		RESULT_NOT_READY,
		RETRY_NOT_ALLOWED,
		RATE_LIMITED,
		FEATURE_UNAVAILABLE,
        PLACE_CONTRACT_REQUIRED,
        PLACE_DATA_EPOCH_EXPIRED,
        PLACE_CAPABILITY_UNAVAILABLE,
		INTERNAL_RETRYABLE
	}
}
