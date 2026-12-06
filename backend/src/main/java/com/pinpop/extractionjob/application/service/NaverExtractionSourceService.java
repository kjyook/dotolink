package com.pinpop.extractionjob.application.service;

import com.pinpop.extraction.application.port.in.SocialSourceContract;
import java.util.UUID;
import com.pinpop.extractionjob.application.port.in.ReadNaverExtractionSourceUseCase;
import com.pinpop.extractionjob.application.port.out.*;

/** Bounded source authority without any public proof/query use case in the Worker graph. */
public final class NaverExtractionSourceService implements ReadNaverExtractionSourceUseCase {
    private final ExtractionJobResultStore store;
    private final NaverResultAuthority naverAuthority;
    public NaverExtractionSourceService(ExtractionJobResultStore store,NaverResultAuthority authority){this.store=store;this.naverAuthority=authority;}
    @Override public Source readNaverSource(UUID owner, UUID epoch, UUID job, long revision, long deadline) {
        return readSource(owner, epoch, job, revision, deadline, SocialSourceContract.LEGACY);
    }
    @Override public Source readSource(UUID owner, UUID epoch, UUID job, long revision, long deadline) {
        return readSource(owner, epoch, job, revision, deadline, SocialSourceContract.TIKTOK_V1);
    }
    @Override public Source readSource(UUID owner, UUID epoch, UUID job, long revision, long deadline, SocialSourceContract contract) {
        if(naverAuthority==null||deadline-System.nanoTime()<=0)return null;
        if(!epoch.equals(naverAuthority.currentEpoch(owner,false)))throw new com.pinpop.placeresolution.application.port.in.NeutralPlaceAccessUseCase.Rejected(com.pinpop.placeresolution.application.port.in.NeutralPlaceAccessUseCase.Code.PLACE_DATA_EPOCH_CHANGED);
        naverAuthority.requireMetadata(owner,epoch);
        ExtractionJobResultStore.Load load;
        try{load = switch (contract) {
            case SOCIAL_V2 -> store.loadV3(owner, job, epoch, contract);
            case TIKTOK_V1 -> store.loadV3(owner, job, epoch, true);
            default -> store.loadV3(owner, job, epoch);
        };}catch(com.pinpop.extractionjob.application.port.out.NaverResultAuthority.Unavailable denied){throw new com.pinpop.placeresolution.application.port.in.NeutralPlaceAccessUseCase.Rejected(com.pinpop.placeresolution.application.port.in.NeutralPlaceAccessUseCase.Code.PLACE_DATA_RIGHTS_UNAVAILABLE);}

        if(!(load instanceof ExtractionJobResultStore.StoredNaver stored)||stored.resultRevision()!=revision||deadline-System.nanoTime()<=0)return null;
        return new com.pinpop.extractionjob.application.port.in.ReadNaverExtractionSourceUseCase.Source(job,revision,java.util.HexFormat.of().formatHex(stored.resultDigest()),stored.expiresAt(),epoch,stored.naver().payload(),stored.sourcePlatform());
    }
}
