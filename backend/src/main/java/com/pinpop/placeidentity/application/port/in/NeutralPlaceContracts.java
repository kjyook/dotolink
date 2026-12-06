package com.pinpop.placeidentity.application.port.in;

import java.time.Instant;
import java.util.List;
import java.util.Objects;
import java.util.Set;
import java.util.UUID;

/** Public immutable identity/proof contracts. No provider calls, client-issued identities or storage. */
public final class NeutralPlaceContracts {
    public static final String HEADER="X-PinPop-Place-Contract", HEADER_VALUE="neutral-v2";
    public static final int PROOF_REQUEST_CAP=512*1024, PROOF_RESPONSE_CAP=160*1024;
    public static final java.time.Duration PROOF_DEADLINE=java.time.Duration.ofSeconds(3);
    public enum ContractRevision {
        NEUTRAL_V1("neutral-v1"),NEUTRAL_V2("neutral-v2");
        private final String header;ContractRevision(String header){this.header=header;}public String header(){return header;}
        public static ContractRevision fromHeaders(List<String> values){
            if(values.size()!=1)throw invalid();for(var version:values())if(version.header.equals(values.getFirst()))return version;throw invalid();
        }
    }
    public enum Source { NAVER_LOCAL,NAVER_GEOCODE,NAVER_SERP_DISCOVERY,NAVER_BOOKMARK }
    public enum Capability { CALL,DISPLAY,COMPARE_AND_FILTER,REORDER,MAP_DISPLAY,SELECTED_PROJECTION_PERSISTENCE,EXTERNAL_ID_PERSISTENCE,DERIVED_KEY_PERSISTENCE,SOURCE_COMBINATION,THIRD_PARTY_EXTRACTION,SHARED_PROJECTION_REUSE }
    public static final Set<String> PROJECTION_FIELDS=Set.of("name","roadAddress","lotAddress","providerCategoryRaw","libraryCategory","categoryPolicyVersion","coordinate","externalAlias","websiteUrl","observedPlaceUrl","observationDigest","identityKey","rewardKey","selectionBinding");
    public enum IdentityStatus { CONFIRMED,PROVISIONAL }
    public enum IdentitySelection { EXACT,CHOOSE_EXISTING_OR_NEW,NEW }
    public enum EvidenceKind { NAVER_LOCAL,SERP_ADDRESS_BLOCK }
    public enum Match { MATCHED,CONFLICTED,UNVERIFIABLE,NOT_CONSTRAINED }
    public enum CoordinateKind { NAVER_POI,ADDRESS_GEOCODE }
    public enum ProofPurpose { MAP_SEARCH_OBSERVATION_V2,MAP_PLACE_SELECTION_V2,PLACE_SAVE_SELECTION_V5,MAP_SEARCH_OBSERVATION_V3,MAP_PLACE_SELECTION_V3,PLACE_SAVE_SELECTION_V6 }
    public enum RewardEligibility { ELIGIBLE,IDENTITY_NOT_CONFIRMED,LOCATION_UNVERIFIED }
    public enum ContextKind { MAP_SEARCH,SOURCE_RESULT }
    public record SelectionContext(ContextKind kind,UUID id,long revision) {
        public SelectionContext {
            Objects.requireNonNull(kind); Objects.requireNonNull(id);
            if(kind==ContextKind.MAP_SEARCH?revision!=0:revision<1||revision>9007199254740991L) throw invalid();
        }
    }
    public sealed interface IdentityChoice permits Existing,NewPlace {}
    public record Existing(UUID placeId,UUID cardId,long expectedRevision) implements IdentityChoice {
        public Existing { uuidV4(placeId); Objects.requireNonNull(cardId); if(expectedRevision<1||expectedRevision>9007199254740991L) throw invalid(); }
    }
    public record NewPlace() implements IdentityChoice {}
    public record IdentityOption(UUID placeId,UUID cardId,long revision,String name,String address) {
        public IdentityOption { new Existing(placeId,cardId,revision); text(name,1024); text(address,2048); }
    }
    public record Alias(String provider,String externalId) {
        public Alias { if(!"NAVER".equals(provider)||externalId==null||!externalId.matches("[1-9][0-9]{0,31}")) throw invalid(); }
    }
    /** Server-only revision binding; never serialize the digest/allowlist in a client candidate. */
    public record RightsBinding(Source source,String rightsProfileId,String rightsProfileDigest,List<String> effectiveFieldAllowlist,Instant validUntil,Instant retentionDeadline) {
        public RightsBinding {
            Objects.requireNonNull(source); text(rightsProfileId,128); digest(rightsProfileDigest);
            effectiveFieldAllowlist=List.copyOf(effectiveFieldAllowlist);
            if(effectiveFieldAllowlist.isEmpty()||effectiveFieldAllowlist.size()>32
                ||!effectiveFieldAllowlist.equals(effectiveFieldAllowlist.stream().distinct().sorted().toList())) throw invalid();
            effectiveFieldAllowlist.forEach(v->text(v,128)); if(!PROJECTION_FIELDS.containsAll(effectiveFieldAllowlist))throw invalid(); Objects.requireNonNull(validUntil); Objects.requireNonNull(retentionDeadline);
        }
        public boolean activeAt(Instant now) { return NaverServicePolicy.active(this,now); }
    }
    public record Selection(UUID ownerId,UUID dataEpoch,SelectionContext context,String candidateId,String sourceEntryId,IdentitySelection identitySelection,IdentityChoice identityChoice,String observationDigest,Match regionMatch,Match floorMatch,Match unitMatch,String identityOptionsSnapshotDigest,List<RightsBinding> rightsBindings) {
        public Selection {
            Objects.requireNonNull(ownerId); Objects.requireNonNull(dataEpoch); Objects.requireNonNull(context); text(candidateId,1024); digest(observationDigest); Objects.requireNonNull(identitySelection); Objects.requireNonNull(regionMatch); if(regionMatch==Match.CONFLICTED)throw invalid(); Objects.requireNonNull(floorMatch); Objects.requireNonNull(unitMatch); digest(identityOptionsSnapshotDigest);
            if((context.kind()==ContextKind.MAP_SEARCH && sourceEntryId!=null)||(context.kind()==ContextKind.SOURCE_RESULT && sourceEntryId==null)) throw invalid();
            if(sourceEntryId!=null)text(sourceEntryId,1024);
            if((identitySelection==IdentitySelection.CHOOSE_EXISTING_OR_NEW)!=(identityChoice!=null)) throw invalid();
            rightsBindings=List.copyOf(rightsBindings);
            if(rightsBindings.isEmpty()||rightsBindings.size()>3||rightsBindings.stream().map(RightsBinding::source).distinct().count()!=rightsBindings.size()) throw invalid();
        }
    }
    public record Composition(SelectionContext context,List<Selection> selections) {
        public Composition {
            Objects.requireNonNull(context); selections=List.copyOf(selections);
            if(selections.isEmpty()||selections.size()>(context.kind()==ContextKind.MAP_SEARCH?1:10)) throw invalid();
            var first=selections.getFirst();
            if(selections.stream().anyMatch(s->!s.context().equals(context)||!s.ownerId().equals(first.ownerId())||!s.dataEpoch().equals(first.dataEpoch()))
                || selections.stream().map(Selection::candidateId).distinct().count()!=selections.size()
                || (context.kind()==ContextKind.SOURCE_RESULT && selections.stream().map(Selection::sourceEntryId).distinct().count()!=selections.size())) throw invalid();
        }
    }
    public static RewardEligibility eligibility(IdentityStatus status,boolean rewardConfirmed,boolean sourceConflict,boolean rightsPurged,boolean locationVisit,CoordinateKind coordinateKind) {
        if(status!=IdentityStatus.CONFIRMED||!rewardConfirmed||sourceConflict||rightsPurged)return RewardEligibility.IDENTITY_NOT_CONFIRMED;
        return locationVisit&&coordinateKind!=CoordinateKind.NAVER_POI?RewardEligibility.LOCATION_UNVERIFIED:RewardEligibility.ELIGIBLE;
    }
    private NeutralPlaceContracts() {}
    public static void uuidV4(UUID id) { if(id==null||id.version()!=4||id.variant()!=2)throw invalid(); }
    public static void digest(String value) { if(value==null||!value.matches("[0-9a-f]{64}"))throw invalid(); }
    public static void text(String value,int cap) {
        if(value==null||value.isBlank()||value.getBytes(java.nio.charset.StandardCharsets.UTF_8).length>cap)throw invalid();
        for(int i=0;i<value.length();i++){char c=value.charAt(i);if(Character.isHighSurrogate(c)){if(++i>=value.length()||!Character.isLowSurrogate(value.charAt(i)))throw invalid();}else if(Character.isLowSurrogate(c)||c<32||(c>=127&&c<=159))throw invalid();}
    }
    private static IllegalArgumentException invalid(){return new IllegalArgumentException("invalid neutral place contract");}
}
