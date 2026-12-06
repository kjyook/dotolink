package com.pinpop.placeresolution.application.port.in;

import java.time.Instant;
import java.util.List;
import java.util.Objects;
import java.util.UUID;

/** Purpose-specific inventories and ordered selections. Verification is read-only and allocates no place IDs. */
public interface NaverSelectionProofUseCase {
    boolean available();
    Issued issue(Inventory inventory,long deadlineNanos);
    default Issued issueTikTokInventory(Inventory inventory, long deadlineNanos) {
        throw new Rejected(Code.UNAVAILABLE);
    }
    default Issued issueYoutubeInventory(Inventory inventory, long deadlineNanos) {
        throw new Rejected(Code.UNAVAILABLE);
    }
    Issued compose(Command command);
    default Issued compose(Command command, boolean tiktokCompatible) {
        return compose(command);
    }
    default Issued composeTikTok(Command command) {
        throw new Rejected(Code.PROOF_INVALID);
    }
    default Issued composeYoutube(Command command) {
        throw new Rejected(Code.PROOF_INVALID);
    }
    Verified verify(UUID owner,String token,List<String> selectedCandidateIds,long deadlineNanos);
    default Verified verifyTikTok(UUID owner, String token, List<String> selectedCandidateIds, long deadlineNanos) {
        throw new Rejected(Code.PROOF_INVALID);
    }
    default Verified verifyYoutube(UUID owner, String token, List<String> ids, long deadlineNanos) {
        throw new Rejected(Code.PROOF_INVALID);
    }
    enum ContextKind { MAP_SEARCH,SOURCE_RESULT,MANUAL_SEARCH }
    enum Origin { MAP,AUTO,MANUAL }
    record Context(ContextKind kind,UUID id,long revision) {
        public Context{Objects.requireNonNull(kind);Objects.requireNonNull(id);if(kind==ContextKind.SOURCE_RESULT?revision<1||revision>9007199254740991L:revision!=0)throw invalid();}
    }
    record Choice(String kind,UUID placeId,UUID cardId,long expectedRevision) {
        public Choice {
            if("NEW".equals(kind)?placeId!=null||cardId!=null||expectedRevision!=0:!"EXISTING".equals(kind)||placeId==null||placeId.version()!=4||placeId.variant()!=2||cardId==null||expectedRevision<1||expectedRevision>9007199254740991L)throw invalid();
        }
    }
    record SourceBinding(UUID jobId,long resultRevision,String resultDigest,Instant expiresAt) {
        public SourceBinding{Objects.requireNonNull(jobId);Objects.requireNonNull(expiresAt);if(resultRevision<1||resultRevision>9007199254740991L||resultDigest==null||!resultDigest.matches("[0-9a-f]{64}"))throw invalid();}
    }
    record Observed(String candidateId,String sourceEntryId,NaverPlaceObservation observation,NaverPlaceCandidate.Match regionMatch,
            NaverPlaceCandidate.FloorUnitMatch floorUnitMatch,NaverPlaceCandidate.IdentitySelection identitySelection,
            UUID exactPlaceId,UUID exactCardId,long exactRevision,String identityOptionsSnapshotDigest,List<NeutralPlaceAccessUseCase.Binding> rightsBindings) {
        public Observed {
            text(candidateId,1024);if(sourceEntryId!=null&&!sourceEntryId.matches("pc-(?:[1-9]|10)"))throw invalid();
            Objects.requireNonNull(observation);Objects.requireNonNull(regionMatch);Objects.requireNonNull(floorUnitMatch);Objects.requireNonNull(identitySelection);
            if(regionMatch==NaverPlaceCandidate.Match.CONFLICTED||identityOptionsSnapshotDigest==null||!identityOptionsSnapshotDigest.matches("[0-9a-f]{64}"))throw invalid();
            if(identitySelection==NaverPlaceCandidate.IdentitySelection.EXACT?(exactPlaceId==null||exactCardId==null||exactRevision<1):(exactPlaceId!=null||exactCardId!=null||exactRevision!=0))throw invalid();
            rightsBindings=List.copyOf(rightsBindings);if(rightsBindings.isEmpty()||rightsBindings.size()>3||rightsBindings.stream().map(NeutralPlaceAccessUseCase.Binding::source).distinct().count()!=rightsBindings.size())throw invalid();
        }
        @Override public String toString(){return "ObservedNaverCandidate[redacted]";}
    }
    record Inventory(UUID owner,UUID dataEpoch,Context context,Origin origin,String sourceUrl,SourceBinding sourceBinding,List<Observed> candidates,Instant expiresAt) {
        public Inventory {
            Objects.requireNonNull(owner);Objects.requireNonNull(dataEpoch);Objects.requireNonNull(context);Objects.requireNonNull(origin);Objects.requireNonNull(expiresAt);candidates=List.copyOf(candidates);
            if(candidates.isEmpty()||candidates.size()>(origin==Origin.AUTO?50:5)||candidates.stream().map(Observed::candidateId).distinct().count()!=candidates.size())throw invalid();
            if(origin==Origin.MAP?context.kind()!=ContextKind.MAP_SEARCH||sourceUrl!=null||sourceBinding!=null||candidates.stream().anyMatch(c->c.sourceEntryId()!=null):sourceUrl==null)throw invalid();
            if(origin==Origin.AUTO&&(context.kind()!=ContextKind.SOURCE_RESULT||sourceBinding==null||candidates.stream().anyMatch(c->c.sourceEntryId()==null)))throw invalid();
        }
        @Override public String toString(){return "NaverInventory[redacted]";}
    }
    record Input(String candidateId,String sourceEntryId,String origin,SourceContext sourceContext,Choice identityChoice) {public Input{text(candidateId,1024);}}
    record SourceContext(UUID jobId,long resultRevision,String placeContextId) {
        public SourceContext{Objects.requireNonNull(jobId);if(resultRevision<1||resultRevision>9007199254740991L||placeContextId==null||!placeContextId.matches("pc-(?:[1-9]|10)"))throw invalid();}
    }
    record Command(UUID owner,Context selectionContext,String sourceUrl,String mapSearchSelectionProof,String baseSaveProof,List<String> manualSearchProofs,List<Input> selections,long deadlineNanos) {
        public Command{Objects.requireNonNull(owner);Objects.requireNonNull(selectionContext);manualSearchProofs=List.copyOf(manualSearchProofs);selections=List.copyOf(selections);}
        @Override public String toString(){return "NaverCompositionCommand[redacted]";}
    }
    record Issued(String saveProof,List<String> selectedCandidateIds,Instant expiresAt) {
        public Issued{Objects.requireNonNull(saveProof);selectedCandidateIds=List.copyOf(selectedCandidateIds);Objects.requireNonNull(expiresAt);}
        @Override public String toString(){return "NaverIssuedProof[redacted]";}
    }
    enum SourceAssociation { AUTO_SOURCE,MANUAL_ADDRESS_MATCHED,MANUAL_DETACHED }
    record Selected(Observed observation,Choice identityChoice,String candidateSelectionDigest,SourceAssociation sourceAssociation) {
        public Selected(Observed observation,Choice choice,String digest){this(observation,choice,digest,null);}
        public Selected{Objects.requireNonNull(observation);if(candidateSelectionDigest==null||!candidateSelectionDigest.matches("[0-9a-f]{64}"))throw invalid();}
        @Override public String toString(){return "NaverSelected[redacted]";}
    }
    record Verified(UUID owner,UUID dataEpoch,Context context,String sourceUrl,SourceBinding sourceBinding,List<Selected> selections,String selectionDigest,Instant expiresAt,int proofVersion) {
        public Verified(UUID owner,UUID epoch,Context context,String url,SourceBinding source,List<Selected> selections,String digest,Instant expires){this(owner,epoch,context,url,source,selections,digest,expires,6);}
        public Verified{selections=List.copyOf(selections);}
        @Override public String toString(){return "VerifiedNaverSelection[redacted]";}
    }
    enum Code { PROOF_INVALID,PROOF_EXPIRED,UNAVAILABLE,PAYLOAD_TOO_LARGE,IDENTITY_SELECTION_CHANGED,CATEGORY_POLICY_CHANGED }
    final class Rejected extends RuntimeException {
        private final Code code;
        public Rejected(Code code){super("Naver selection proof rejected");this.code=Objects.requireNonNull(code);}
        public Code code(){return code;}
    }
    private static void text(String value,int cap){if(value==null||value.isBlank()||value.getBytes(java.nio.charset.StandardCharsets.UTF_8).length>cap)throw invalid();}
    private static IllegalArgumentException invalid(){return new IllegalArgumentException("invalid Naver selection contract");}
}
