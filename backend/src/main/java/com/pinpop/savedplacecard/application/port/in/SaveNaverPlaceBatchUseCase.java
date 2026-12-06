package com.pinpop.savedplacecard.application.port.in;

import com.pinpop.extraction.application.port.in.SocialSourceContract;
import com.pinpop.savedplacecard.domain.SourceInformationChoice;
import com.pinpop.savedplacecard.domain.SavedPlaceSourceInformation;
import java.util.*;
import com.pinpop.placeidentity.application.port.in.NeutralPlaceContracts.ContractRevision;

/** SOURCE selections preserve proof order; description choice is independent of identity choice. */
public interface SaveNaverPlaceBatchUseCase {
    Compared compare(Comparison command);
    Saved save(Command command);
    record IdentityConfirmation(String candidateId,SaveNaverMapPlaceUseCase.Choice identityChoice) { }
    record Comparison(UUID owner,String url,String saveProof,List<String> selectedCandidateIds,List<IdentityConfirmation> identityChoices,long deadlineNanos,ContractRevision contractRevision,SocialSourceContract sourceContract){
        public Comparison(UUID owner, String url, String proof, List<String> ids, List<IdentityConfirmation> choices,
                long deadline, ContractRevision revision, boolean tiktok) {
            this(owner, url, proof, ids, choices, deadline, revision, SocialSourceContract.tiktok(tiktok));
        }
        public boolean tiktokContract() { return sourceContract.includesTikTok(); }

        public Comparison(UUID owner,String url,String proof,List<String> ids,List<IdentityConfirmation> choices,long deadline,ContractRevision revision){
            this(owner,url,proof,ids,choices,deadline,revision,false);
        }
        public Comparison(UUID owner,String url,String proof,List<String> ids,List<IdentityConfirmation> choices,long deadline){this(owner,url,proof,ids,choices,deadline,ContractRevision.NEUTRAL_V2);}
        public Comparison{Objects.requireNonNull(contractRevision);selectedCandidateIds=List.copyOf(selectedCandidateIds);identityChoices=List.copyOf(identityChoices);}
        @Override public String toString(){return "NeutralSourceComparison[redacted]";}
    }
    record Selection(String candidateId,SaveNaverMapPlaceUseCase.Choice identityChoice,SourceInformationChoice sourceInformationChoice,com.pinpop.savedplacecard.domain.UserConfirmedPlace privatePlace) {
        public Selection(String candidateId,SaveNaverMapPlaceUseCase.Choice identityChoice,SourceInformationChoice sourceInformationChoice){this(candidateId,identityChoice,sourceInformationChoice,null);}
        public Selection{if(privatePlace==null?candidateId==null:candidateId!=null||identityChoice!=null||sourceInformationChoice!=null)throw new IllegalArgumentException("invalid neutral selection");}
    }
    record Command(UUID owner,String url,String saveProof,String idempotencyKey,List<Selection> selections,long deadlineNanos,ContractRevision contractRevision,boolean sharedEnrichment,SocialSourceContract sourceContract){
        public Command(UUID owner, String url, String proof, String key, List<Selection> selections,
                long deadline, ContractRevision revision, boolean sharedEnrichment, boolean tiktok) {
            this(owner, url, proof, key, selections, deadline, revision, sharedEnrichment, SocialSourceContract.tiktok(tiktok));
        }
        public boolean tiktokContract() { return sourceContract.includesTikTok(); }

        public Command(UUID owner,String url,String proof,String key,List<Selection> selections,long deadline,ContractRevision revision,boolean sharedEnrichment){
            this(owner,url,proof,key,selections,deadline,revision,sharedEnrichment,false);
        }
        public Command(UUID owner,String url,String proof,String key,List<Selection> selections,long deadline,ContractRevision revision){this(owner,url,proof,key,selections,deadline,revision,false);}
        public Command(UUID owner,String url,String proof,String key,List<Selection> selections,long deadline){this(owner,url,proof,key,selections,deadline,ContractRevision.NEUTRAL_V2);}
        public Command{Objects.requireNonNull(contractRevision);selections=List.copyOf(selections);}
        @Override public String toString(){return "NeutralSourceSave[redacted]";}
    }
    record Compared(String schemaVersion,UUID dataEpoch,List<Item> items){public Compared{items=List.copyOf(items);}}
    record Item(String candidateId,UUID expectedCardId,Long expectedRevision,String action,SavedPlaceSourceInformation existingInformation,SavedPlaceSourceInformation incomingInformation,UUID placeId,String identityScheme) { }
    record Saved(String schemaVersion,UUID dataEpoch,List<SavedItem> items){public Saved{items=List.copyOf(items);}}
    record SavedItem(int selectionIndex,UUID cardId,String outcome,long revision,UUID placeId,String identityScheme) {
        public SavedItem(int i,UUID card,String outcome,long revision){this(i,card,outcome,revision,null,null);}
    }
}
