package com.pinpop.extractionjob.application.service;

import com.pinpop.extraction.application.port.in.SocialSourceContract;
import java.util.Objects;
import java.util.UUID;

import com.pinpop.extractionjob.application.port.in.ExtractionJobResultUseCase;
import com.pinpop.extractionjob.application.port.in.ExtractionJobUseCase;
import com.pinpop.extractionjob.application.port.out.ExtractionJobResultStore;
import com.pinpop.extractionjob.application.port.out.ExtractionJobWorkerStore;
import com.pinpop.placeresolution.application.port.in.IssueAsyncPlaceSaveProofUseCase;
import com.pinpop.placeresolution.application.port.in.PreparedAsyncPlaceCandidateResolution;
import com.pinpop.placeresolution.application.port.in.ProjectAsyncPlaceResultUseCase;

/** Authenticated result orchestration; cross-feature calls stay on public inbound ports. */
public final class ExtractionJobResultService implements ExtractionJobResultUseCase {

	private final ExtractionJobResultStore store;
	private final ProjectAsyncPlaceResultUseCase projections;
	private final IssueAsyncPlaceSaveProofUseCase proofs;
    private com.pinpop.placeresolution.application.port.in.IssueQualityPlaceSaveProofUseCase qualityProofs;
    public ExtractionJobResultService withQuality(com.pinpop.placeresolution.application.port.in.IssueQualityPlaceSaveProofUseCase value) { qualityProofs = value; return this; }

    private com.pinpop.placeresolution.application.port.in.NaverDurableSourceUseCase naverProjections;
    private com.pinpop.extractionjob.application.port.out.NaverResultAuthority naverAuthority;
    private com.pinpop.extractionjob.application.port.out.ExtractionJobStore jobs;
    public ExtractionJobResultService withNaver(com.pinpop.placeresolution.application.port.in.NaverDurableSourceUseCase projections,com.pinpop.extractionjob.application.port.out.NaverResultAuthority authority,com.pinpop.extractionjob.application.port.out.ExtractionJobStore jobs){this.naverProjections=projections;this.naverAuthority=authority;this.jobs=jobs;return this;}
    public com.pinpop.extractionjob.application.port.in.ReadNaverExtractionSourceUseCase.Source readNaverSource(UUID owner,UUID epoch,UUID job,long revision,long deadline) {
        return new NaverExtractionSourceService(store,naverAuthority).readNaverSource(owner,epoch,job,revision,deadline);
    }
    public com.pinpop.extractionjob.application.port.in.ReadNaverExtractionSourceUseCase.Source readSource(
            UUID owner, UUID epoch, UUID job, long revision, long deadline) {
        return new NaverExtractionSourceService(store, naverAuthority).readSource(owner, epoch, job, revision, deadline);
    }
    public com.pinpop.extractionjob.application.port.in.ReadNaverExtractionSourceUseCase.Source readSource(
            UUID owner, UUID epoch, UUID job, long revision, long deadline, SocialSourceContract contract) {
        return new NaverExtractionSourceService(store, naverAuthority).readSource(owner, epoch, job, revision, deadline, contract);
    }
    @Override public Result readV3(UUID owner,UUID job) { return readV3(owner,job,"neutral-v2"); }
    @Override public Result readV3(UUID owner,UUID job,String contract) {
        return readV3(owner, job, contract, false);
    }
    @Override public Result readV3(UUID owner, UUID job, String contract, boolean includeTikTok) {
        return readV3(owner, job, contract, SocialSourceContract.tiktok(includeTikTok));
    }
    @Override public Result readV3(UUID owner, UUID job, String contract, SocialSourceContract selector) {
        if (selector.wire() != null && !"neutral-v2".equals(contract)) return new Rejected(Reason.PLACE_CONTRACT_REQUIRED);
        if(!"neutral-v1".equals(contract)&&!"neutral-v2".equals(contract))return new Rejected(Reason.PLACE_CONTRACT_REQUIRED);
        try{return readNaverResult(owner,job,contract,selector);}catch(com.pinpop.extractionjob.application.port.out.NaverResultAuthority.Unavailable unavailable){return new Rejected(Reason.PLACE_CAPABILITY_UNAVAILABLE);}catch(com.pinpop.placeresolution.application.port.in.NeutralPlaceAccessUseCase.Rejected rejected){return new Rejected(rejected.code()==com.pinpop.placeresolution.application.port.in.NeutralPlaceAccessUseCase.Code.PLACE_DATA_EPOCH_CHANGED?Reason.PLACE_DATA_EPOCH_EXPIRED:Reason.PLACE_CAPABILITY_UNAVAILABLE);}
    }
    private Result readNaverResult(UUID owner,UUID job,String contract,SocialSourceContract selector) {
        if(naverAuthority==null||naverProjections==null||jobs==null)return new Rejected(Reason.FEATURE_UNAVAILABLE);
        UUID epoch=naverAuthority.currentEpoch(owner,false);
        boolean retired = switch (selector) {
            case SOCIAL_V2 -> jobs.isNaverRetired(owner, epoch, job, selector);
            case TIKTOK_V1 -> jobs.isNaverRetired(owner, epoch, job, true);
            default -> jobs.isNaverRetired(owner, epoch, job);
        };
        if(retired)return new Rejected(Reason.PLACE_DATA_EPOCH_EXPIRED);
        naverAuthority.requireMetadata(owner,epoch);
        var load = switch (selector) {
            case SOCIAL_V2 -> store.loadV3(owner, job, epoch, selector);
            case TIKTOK_V1 -> store.loadV3(owner, job, epoch, true);
            default -> store.loadV3(owner, job, epoch);
        };
        if(load instanceof ExtractionJobResultStore.Rejected r)return new Rejected(Reason.valueOf(r.reason().name()));
        if(!(load instanceof ExtractionJobResultStore.StoredNaver stored))return new Rejected(Reason.RESULT_PROFILE_UNSUPPORTED);
        var row = switch (selector) {
            case SOCIAL_V2 -> jobs.findNaver(owner, epoch, job, selector);
            case TIKTOK_V1 -> jobs.findNaver(owner, epoch, job, true);
            default -> jobs.findNaver(owner, epoch, job);
        };
        if(row.isEmpty())return new Rejected(Reason.NOT_FOUND);
        try {
        if (stored.youtube()) {
            var projected = naverProjections.projectYoutube(owner, job, stored.resultRevision(),
                    java.util.HexFormat.of().formatHex(stored.resultDigest()), stored.expiresAt(), epoch,
                    stored.naver().payload(), System.nanoTime() + 3_000_000_000L);
            return new NaverFound(job, stored.resultRevision(), stored.expiresAt(), epoch,
                    new ExtractionJobUseCase.Found(row.orElseThrow().project(java.time.Instant.now()), false),
                    projected.selection(), projected.saveProof(), projected.saveProofExpiresAt(), "extraction-job-selection.youtube.v1");
        }
        if (stored.tiktok()) {
            var projected = naverProjections.projectTikTok(owner, job, stored.resultRevision(),
                    java.util.HexFormat.of().formatHex(stored.resultDigest()), stored.expiresAt(), epoch,
                    stored.naver().payload(), System.nanoTime() + 3_000_000_000L);
            return new NaverFound(job, stored.resultRevision(), stored.expiresAt(), epoch,
                    new com.pinpop.extractionjob.application.port.in.ExtractionJobUseCase.Found(row.orElseThrow().project(java.time.Instant.now()), false),
                    projected.selection(), projected.saveProof(), projected.saveProofExpiresAt(), "extraction-job-selection.tiktok.v1");
        }
        boolean current=naverProjections.supportsCurrent(stored.naver().payload());
        if(current&&!"neutral-v2".equals(contract))return new Rejected(Reason.PLACE_CONTRACT_REQUIRED);
        if(!current&&!"neutral-v1".equals(contract))return new Rejected(Reason.RESULT_PROFILE_UNSUPPORTED);
        var projected=current?naverProjections.project(owner,job,stored.resultRevision(),java.util.HexFormat.of().formatHex(stored.resultDigest()),stored.expiresAt(),epoch,stored.naver().payload(),System.nanoTime()+3_000_000_000L):
            naverProjections.projectLegacy(owner,job,stored.resultRevision(),java.util.HexFormat.of().formatHex(stored.resultDigest()),stored.expiresAt(),epoch,stored.naver().payload(),System.nanoTime()+3_000_000_000L);
        return new NaverFound(job,stored.resultRevision(),stored.expiresAt(),epoch,new com.pinpop.extractionjob.application.port.in.ExtractionJobUseCase.Found(row.orElseThrow().project(java.time.Instant.now()),false),projected.selection(),projected.saveProof(),projected.saveProofExpiresAt(),current?"extraction-job-selection.v4":"extraction-job-selection.v3");
        } catch (com.pinpop.placeresolution.application.port.in.NaverSelectionProofUseCase.Rejected rejected) {
            return new Rejected(switch(rejected.code()) {
                case UNAVAILABLE -> Reason.INTERNAL_RETRYABLE;
                case PROOF_EXPIRED -> Reason.RESULT_EXPIRED;
                default -> Reason.RESULT_PROJECTION_INVALID;
            });
        } catch (IllegalArgumentException invalid) { return new Rejected(Reason.RESULT_PROJECTION_INVALID); }
    }
    public ExtractionJobResultService(ExtractionJobResultStore store){this.store=Objects.requireNonNull(store);this.projections=null;this.proofs=null;}

	public ExtractionJobResultService(ExtractionJobResultStore store,
			ProjectAsyncPlaceResultUseCase projections,
			IssueAsyncPlaceSaveProofUseCase proofs) {
		this.store = Objects.requireNonNull(store, "store");
		this.projections = Objects.requireNonNull(projections, "projections");
		this.proofs = Objects.requireNonNull(proofs, "proofs");
	}

	@Override
	public Result read(UUID ownerId, UUID jobId) {
        if(ownerId==null||jobId==null)return new Rejected(Reason.NOT_FOUND);
        if(projections==null||proofs==null)return new Rejected(Reason.FEATURE_UNAVAILABLE);
		return project(ownerId, jobId, this.store.load(ownerId, jobId));
    }
    @Override public Result readV2(UUID ownerId, UUID jobId) { return project(ownerId, jobId, store.loadV2(ownerId, jobId)); }
    private Result project(UUID ownerId, UUID jobId, ExtractionJobResultStore.Load loaded) {
		if (loaded instanceof ExtractionJobResultStore.Rejected rejected) {
			return new Rejected(Reason.valueOf(rejected.reason().name()));
		}
        if (loaded instanceof ExtractionJobResultStore.StoredQuality stored) {
            if (stored.quality().inventory().isEmpty()) return new QualityFound(jobId, stored.resultRevision(), stored.expiresAt(), stored.quality().selection(), null, null);
            try {
                if (qualityProofs == null) return new Rejected(Reason.FEATURE_UNAVAILABLE);
                var issued = qualityProofs.issueQuality(ownerId, jobId, stored.resultRevision(), stored.resultDigest(), stored.expiresAt(),
                        stored.quality().source(), stored.quality().inventory());
                return new QualityFound(jobId, stored.resultRevision(), stored.expiresAt(), stored.quality().selection(), issued.saveProof(), issued.expiresAt());
            } catch (RuntimeException unavailable) { return new Rejected(Reason.INTERNAL_RETRYABLE); }
        }

		if(projections==null||proofs==null)return new Rejected(Reason.FEATURE_UNAVAILABLE);
		ExtractionJobResultStore.Stored stored = (ExtractionJobResultStore.Stored) loaded;
		PreparedAsyncPlaceCandidateResolution.Selection durable = selection(stored.selection());
		var identity = stored.snapshotIdentity();
		ProjectAsyncPlaceResultUseCase.Result projected = this.projections.project(
				new ProjectAsyncPlaceResultUseCase.Command(durable,
						new ProjectAsyncPlaceResultUseCase.SnapshotIdentity(
								identity.snapshotId(), identity.sourceContentSha256(),
								identity.extractionContractSha256(),
								identity.extractionOutputSha256(),
								identity.providerSnapshotObservedAt())));
		if (projected instanceof ProjectAsyncPlaceResultUseCase.Invalid) {
			return new Rejected(Reason.RESULT_PROJECTION_INVALID);
		}
		if (!(projected instanceof ProjectAsyncPlaceResultUseCase.Projected value)) {
			return new Rejected(Reason.INTERNAL_RETRYABLE);
		}
		IssueAsyncPlaceSaveProofUseCase.Result issued = this.proofs.issue(
				new IssueAsyncPlaceSaveProofUseCase.Command(ownerId, jobId,
						stored.resultRevision(), stored.resultDigest(), stored.expiresAt(),
						value.selection(), value.snapshotReference()));
		if (!(issued instanceof IssueAsyncPlaceSaveProofUseCase.Issued proof)) {
			return new Rejected(Reason.INTERNAL_RETRYABLE);
		}
		return new Found(jobId, stored.resultRevision(), stored.expiresAt(),
				value.selection(), proof.saveProof(), proof.expiresAt());
	}

	private static PreparedAsyncPlaceCandidateResolution.Selection selection(
			ExtractionJobWorkerStore.Selection stored) {
		var source = stored.source();
		return new PreparedAsyncPlaceCandidateResolution.Selection(
				new PreparedAsyncPlaceCandidateResolution.Source(source.platform(),
						source.normalizedUrl(), source.resolvedContentType(),
						source.previewImageUrl(), "공유한 장소", java.util.List.of()),
				stored.places().stream().map(place ->
						new PreparedAsyncPlaceCandidateResolution.Place(
								place.placeContextId(), place.captionPlaceName(), place.status(),
								place.candidates().stream().map(candidate ->
										new PreparedAsyncPlaceCandidateResolution.Candidate(
												candidate.candidateId(), candidate.provider(),
												candidate.providerPlaceId(), candidate.placeName(),
												candidate.categoryName(), candidate.categoryGroupCode(),
												candidate.categoryGroupName(), candidate.phone(),
												candidate.addressName(), candidate.roadAddressName(),
												candidate.longitude(), candidate.latitude(),
												candidate.placeUrl(), candidate.providerRank(),
												candidate.regionMatch()))
										.toList()))
						.toList());
	}
}
