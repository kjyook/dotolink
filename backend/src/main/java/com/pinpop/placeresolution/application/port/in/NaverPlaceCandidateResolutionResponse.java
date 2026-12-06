package com.pinpop.placeresolution.application.port.in;

import java.util.List;
import java.util.UUID;
import static com.pinpop.placeresolution.application.port.in.PlaceCandidateResolutionResponse.*;
import static com.pinpop.placeresolution.application.port.in.PlaceCandidateResolutionResponseV3.*;

/** v6 uses the existing source envelope with the separate strict Naver lookup family. */
public record NaverPlaceCandidateResolutionResponse(String schemaVersion,String profile,UUID dataEpoch,String requestId,String processingPolicy,
        Input input,Access access,PlaceCandidateResolutionResponseV3.SourceDocument document,Acquisition acquisition,Cleanup cleanup,ContextExtraction contextExtraction,CollectionContext collectionContext,SourcePresentation sourcePresentation,
        List<Place> places,String saveProof,String status,String reasonCode,List<ResolutionWarningCode> warningCodes,boolean retryable,PlaceCandidateResolutionResponseV4.Recovery recovery,PlaceProviderDiagnostic lookupDiagnostic) {
    public static final String SCHEMA="instagram-place-candidate-resolution.v6",POLICY="PUBLIC_URL_SOURCE_ENTRY_ADDRESS_RECOVERY_V1";
    public NaverPlaceCandidateResolutionResponse {
        places=List.copyOf(places);warningCodes=List.copyOf(warningCodes);
        if(!SCHEMA.equals(schemaVersion)||!"NAVER_V1".equals(profile)||!POLICY.equals(processingPolicy)||dataEpoch==null||places.size()>10
                ||reasonCode!=null&&reasonCode.startsWith("KAKAO_")||recovery==null)throw new IllegalArgumentException("invalid Naver source response");
        for(int i=0;i<places.size();i++)if(!places.get(i).placeContextId().equals("pc-"+(i+1)))throw new IllegalArgumentException("invalid Naver source order");
    }
    @Override public String toString(){return "NaverSourceResponse[status="+status+",entries="+places.size()+"]";}
    public record Place(String placeContextId,NullableStringField placeName,NullableStringField branchHint,NullableStringField regionHint,
            NullableStringField addressHint,NullableStringField contextHint,PlaceCandidateResolutionResponseV4.Region effectiveRegion,RegionStatus regionStatus,
            Lookup lookup,String identityKind,PlaceCandidateResolutionResponseV4.Recovery recovery,PlaceSourceInformation sourceInformation) {
        public Place {if("NAMED".equals(identityKind)&&(lookup.observedCount()>5||lookup.rejectionReasonCounts().regionUnverifiable()!=0))throw new IllegalArgumentException("invalid named lookup counts");if(!List.of("NAMED","ADDRESS_ONLY").contains(identityKind)||("NAMED".equals(identityKind)!=placeName.present())||"ADDRESS_ONLY".equals(identityKind)&&!addressHint.present())throw new IllegalArgumentException("invalid Naver source identity");}
        @Override public String toString(){return "NaverSourcePlace[redacted]";}
    }
    public record RejectionReasonCounts(int regionAddressConflict,int regionMismatch,int regionUnverifiable,int malformedDocument,int duplicateIdentity,int invalidPlaceUrl,int candidateLimit){
        public RejectionReasonCounts{for(int n:new int[]{regionAddressConflict,regionMismatch,regionUnverifiable,malformedDocument,duplicateIdentity,invalidPlaceUrl,candidateLimit})if(n<0||n>15)throw new IllegalArgumentException("invalid Naver rejection count");}
        public int total(){return regionAddressConflict+regionMismatch+regionUnverifiable+malformedDocument+duplicateIdentity+invalidPlaceUrl+candidateLimit;}
    }
    public record Lookup(NaverPlaceLookup.Status status,NaverPlaceLookup.Reason reasonCode,List<String> warningCodes,boolean retryable,
            int observedCount,int retainedCount,int rejectedCount,String regionPolicyVersion,RejectionReasonCounts rejectionReasonCounts,
            boolean requiresSelection,List<NaverPlaceCandidate> candidates,PlaceProviderDiagnostic diagnostic) {
        public Lookup {
            warningCodes=List.copyOf(warningCodes);candidates=List.copyOf(candidates);
            new NaverPlaceLookup(status,reasonCode,retryable,candidates,diagnostic);
            if(!"korean-admin-region-v2".equals(regionPolicyVersion)||observedCount<0||observedCount>15||retainedCount!=candidates.size()||observedCount!=retainedCount+rejectedCount
                    ||rejectionReasonCounts==null||rejectionReasonCounts.total()!=rejectedCount||rejectionReasonCounts.invalidPlaceUrl()!=0
                    ||requiresSelection!=!candidates.isEmpty()||warningCodes.size()>1||warningCodes.stream().anyMatch(v->!"CANDIDATE_LIMIT_REACHED".equals(v)))throw new IllegalArgumentException("invalid Naver lookup counts");
        }
    }
}
