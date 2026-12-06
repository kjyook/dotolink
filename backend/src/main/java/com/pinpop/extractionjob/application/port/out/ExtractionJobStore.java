package com.pinpop.extractionjob.application.port.out;

import com.pinpop.extraction.application.port.in.SocialSourceContract;
import java.time.Instant;
import java.util.List;
import java.util.Optional;
import java.util.UUID;

import com.pinpop.extractionjob.application.port.in.ExtractionJobUseCase;
import com.pinpop.extractionjob.domain.ExtractionJobOperation;
import com.pinpop.extractionjob.domain.ExtractionJobRecord;
import com.pinpop.extractionjob.domain.ExtractionJobRequestDigests;

public interface ExtractionJobStore {
    default boolean hasInstagramAgeRestriction(UUID owner, UUID epoch, UUID jobId, long revision) { return false; }


	Admission admit(AdmissionCommand command);

	Optional<ExtractionJobRecord> find(UUID ownerId, UUID jobId);
    default boolean isNaverRetired(UUID owner, UUID epoch, UUID job) { return false; }
    default boolean isNaverRetired(UUID owner, UUID epoch, UUID job, boolean includeTikTok) {
        return isNaverRetired(owner,epoch,job);
    }
    default void requireNaverReader(UUID owner,UUID epoch,UUID job){throw new IllegalStateException("Naver reader authority unavailable");}
    default Optional<ExtractionJobRecord> findNaver(UUID owner,UUID epoch,UUID job){return Optional.empty();}
    default Optional<Progress> findNaverProgress(UUID owner,UUID epoch,UUID job){return Optional.empty();}
    default Page listNaver(UUID owner,UUID epoch,int limit,Cursor cursor){return new Page(List.of(),false);}
    default boolean dismissNaver(UUID owner,UUID epoch,UUID job,Instant now){return false;}

    default void requireNaverReader(UUID owner, UUID epoch, UUID job, boolean includeTikTok) { requireNaverReader(owner, epoch, job); }
    default Optional<ExtractionJobRecord> findNaver(UUID owner, UUID epoch, UUID job, boolean includeTikTok) { return findNaver(owner, epoch, job); }
    default Optional<Progress> findNaverProgress(UUID owner, UUID epoch, UUID job, boolean includeTikTok) { return findNaverProgress(owner, epoch, job); }
    default Page listNaver(UUID owner, UUID epoch, int limit, Cursor cursor, boolean includeTikTok) { return listNaver(owner, epoch, limit, cursor); }
    default boolean dismissNaver(UUID owner, UUID epoch, UUID job, Instant now, boolean includeTikTok) { return dismissNaver(owner, epoch, job, now); }

    default boolean isNaverRetired(UUID owner, UUID epoch, UUID job, SocialSourceContract contract) {
        return isNaverRetired(owner, epoch, job, contract.includesTikTok());
    }
    default void requireNaverReader(UUID owner, UUID epoch, UUID job, SocialSourceContract contract) {
        requireNaverReader(owner, epoch, job, contract.includesTikTok());
    }
    default Optional<ExtractionJobRecord> findNaver(UUID owner, UUID epoch, UUID job, SocialSourceContract contract) {
        return findNaver(owner, epoch, job, contract.includesTikTok());
    }
    default Optional<Progress> findNaverProgress(UUID owner, UUID epoch, UUID job, SocialSourceContract contract) {
        return findNaverProgress(owner, epoch, job, contract.includesTikTok());
    }
    default Page listNaver(UUID owner, UUID epoch, int limit, Cursor cursor, SocialSourceContract contract) {
        return listNaver(owner, epoch, limit, cursor, contract.includesTikTok());
    }
    default boolean dismissNaver(UUID owner, UUID epoch, UUID job, Instant now, SocialSourceContract contract) {
        return dismissNaver(owner, epoch, job, now, contract.includesTikTok());
    }

	default Optional<Progress> findProgress(UUID ownerId, UUID jobId) {
		return find(ownerId, jobId).map(job -> new Progress(job, null, false));
	}

	record Progress(ExtractionJobRecord job,
			com.pinpop.extractionjob.domain.ExtractionProgressStage stage, boolean available) { }

	Page list(UUID ownerId, int limit, Cursor cursor);

	boolean dismiss(UUID ownerId, UUID jobId, Instant now);

	record AdmissionCommand(
			UUID ownerId,
			UUID sessionId,
			UUID clientRequestId,
			ExtractionJobOperation operation,
			UUID parentJobId,
			String submittedUrl,
			String normalizedUrl,
			UUID deviceRegistrationId,
			UUID authenticatedGrantRowId,
			Long authenticatedGrantGeneration,
			Long authenticatedDeviceGeneration,
			ExtractionJobRequestDigests.CallerInput caller,
			ExtractionJobRequestDigests.EffectiveInput effective,
			Instant now,
			boolean acceptingNew, boolean acceptingQualityNew, boolean acceptingNaverNew, SocialSourceContract sourceContract) {
        public AdmissionCommand(UUID ownerId, UUID sessionId, UUID clientRequestId, ExtractionJobOperation operation,
                UUID parentJobId, String submittedUrl, String normalizedUrl, UUID deviceRegistrationId,
                UUID authenticatedGrantRowId, Long authenticatedGrantGeneration, Long authenticatedDeviceGeneration,
                ExtractionJobRequestDigests.CallerInput caller, ExtractionJobRequestDigests.EffectiveInput effective,
                Instant now, boolean acceptingNew, boolean acceptingQualityNew, boolean acceptingNaverNew, boolean includeTikTok) {
            this(ownerId, sessionId, clientRequestId, operation, parentJobId, submittedUrl, normalizedUrl,
                    deviceRegistrationId, authenticatedGrantRowId, authenticatedGrantGeneration, authenticatedDeviceGeneration,
                    caller, effective, now, acceptingNew, acceptingQualityNew, acceptingNaverNew, SocialSourceContract.tiktok(includeTikTok));
        }
        public boolean tiktokContract() { return sourceContract.includesTikTok(); }

        public AdmissionCommand(UUID ownerId, UUID sessionId, UUID clientRequestId, ExtractionJobOperation operation,
                UUID parentJobId, String submittedUrl, String normalizedUrl, UUID deviceRegistrationId,
                UUID authenticatedGrantRowId, Long authenticatedGrantGeneration, Long authenticatedDeviceGeneration,
                ExtractionJobRequestDigests.CallerInput caller, ExtractionJobRequestDigests.EffectiveInput effective,
                Instant now, boolean acceptingNew, boolean acceptingQualityNew, boolean acceptingNaverNew) {
            this(ownerId, sessionId, clientRequestId, operation, parentJobId, submittedUrl, normalizedUrl,
                    deviceRegistrationId, authenticatedGrantRowId, authenticatedGrantGeneration, authenticatedDeviceGeneration,
                    caller, effective, now, acceptingNew, acceptingQualityNew, acceptingNaverNew, false);
        }
        public AdmissionCommand(UUID ownerId,UUID sessionId,UUID clientRequestId,ExtractionJobOperation operation,UUID parentJobId,String submittedUrl,String normalizedUrl,UUID deviceRegistrationId,UUID authenticatedGrantRowId,Long authenticatedGrantGeneration,Long authenticatedDeviceGeneration,ExtractionJobRequestDigests.CallerInput caller,ExtractionJobRequestDigests.EffectiveInput effective,Instant now,boolean acceptingNew,boolean acceptingQualityNew){this(ownerId,sessionId,clientRequestId,operation,parentJobId,submittedUrl,normalizedUrl,deviceRegistrationId,authenticatedGrantRowId,authenticatedGrantGeneration,authenticatedDeviceGeneration,caller,effective,now,acceptingNew,acceptingQualityNew,false);}
        public AdmissionCommand(UUID ownerId, UUID sessionId, UUID clientRequestId, ExtractionJobOperation operation,
                UUID parentJobId, String submittedUrl, String normalizedUrl, UUID deviceRegistrationId,
                UUID authenticatedGrantRowId, Long authenticatedGrantGeneration, Long authenticatedDeviceGeneration,
                ExtractionJobRequestDigests.CallerInput caller, ExtractionJobRequestDigests.EffectiveInput effective,
                Instant now, boolean acceptingNew) {
            this(ownerId, sessionId, clientRequestId, operation, parentJobId, submittedUrl, normalizedUrl,
                    deviceRegistrationId, authenticatedGrantRowId, authenticatedGrantGeneration, authenticatedDeviceGeneration,
                    caller, effective, now, acceptingNew, acceptingNew);
        }
    }

	sealed interface Admission permits Accepted, Replay, Rejected {
	}

	record Accepted(ExtractionJobRecord job) implements Admission {
	}

	record Replay(ExtractionJobRecord job) implements Admission {
	}

	record Rejected(ExtractionJobUseCase.Reason reason, boolean userQuota) implements Admission {
        public Rejected(ExtractionJobUseCase.Reason reason) { this(reason, false); }
	}

	record Cursor(Instant createdAt, UUID jobId) {
	}

	record Page(List<ExtractionJobRecord> items, boolean hasNext) {
		public Page {
			items = List.copyOf(items);
		}
	}
}
