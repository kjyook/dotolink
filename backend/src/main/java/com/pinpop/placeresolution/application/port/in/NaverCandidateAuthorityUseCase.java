package com.pinpop.placeresolution.application.port.in;

import java.util.List;
import java.util.UUID;

/** Current owner-local identity options, independently rechecked at composition and inside save. */
public interface NaverCandidateAuthorityUseCase {
    Decision inspect(UUID owner,UUID epoch,NaverPlaceObservation observation,NaverPlaceCandidate.FloorUnitMatch floorUnit,long deadlineNanos);
    record Decision(NaverPlaceCandidate.IdentitySelection identitySelection,UUID exactPlaceId,UUID exactCardId,long exactRevision,
            List<NaverPlaceCandidate.IdentityOption> identityOptions,String identityOptionsSnapshotDigest,boolean exactCardActive) {
        public Decision(NaverPlaceCandidate.IdentitySelection mode,UUID place,UUID card,long revision,List<NaverPlaceCandidate.IdentityOption> options,String digest){this(mode,place,card,revision,options,digest,mode==NaverPlaceCandidate.IdentitySelection.EXACT);}
        public Decision {
            identityOptions=List.copyOf(identityOptions);
            if(exactCardActive&&identitySelection!=NaverPlaceCandidate.IdentitySelection.EXACT||identitySelection==null||identityOptions.size()>10||identityOptionsSnapshotDigest==null||!identityOptionsSnapshotDigest.matches("[0-9a-f]{64}")
                    ||identitySelection==NaverPlaceCandidate.IdentitySelection.EXACT&&(exactPlaceId==null||exactCardId==null||exactRevision<1)
                    ||identitySelection!=NaverPlaceCandidate.IdentitySelection.EXACT&&(exactPlaceId!=null||exactCardId!=null||exactRevision!=0)
                    ||(identitySelection==NaverPlaceCandidate.IdentitySelection.CHOOSE_EXISTING_OR_NEW)!=!identityOptions.isEmpty())
                throw new IllegalArgumentException("invalid neutral identity decision");
        }
        @Override public String toString(){return "NaverIdentityDecision[redacted]";}
    }
    enum Code { IDENTITY_CONFLICT, IDENTITY_SELECTION_CHANGED, IDENTITY_OPTIONS_UNAVAILABLE }
    final class Rejected extends RuntimeException {
        private final Code code;
        public Rejected(Code code){super("neutral candidate identity rejected");this.code=java.util.Objects.requireNonNull(code);}
        public Code code(){return code;}
    }
}
