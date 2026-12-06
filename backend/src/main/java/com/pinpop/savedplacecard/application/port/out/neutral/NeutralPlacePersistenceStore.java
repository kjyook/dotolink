package com.pinpop.savedplacecard.application.port.out.neutral;

import com.pinpop.extraction.application.port.in.SocialSourceContract;
import java.math.BigDecimal;
import java.time.Instant;
import java.util.List;
import java.util.Optional;
import java.util.UUID;

/** Transaction-scoped own writer. IDs/identity decisions come from the application after owner locking. */
public interface NeutralPlacePersistenceStore {
    void lockOwner(UUID owner);
    Instant now();
    default void lockPublicPlaces(List<com.pinpop.placeidentity.application.port.in.NaverPublicPlaceIdentity.Tuple> tuples){throw new Rejected(Code.UNAVAILABLE);}
    default Optional<SharedObservation> currentPublicObservation(com.pinpop.placeidentity.application.port.in.NaverPublicPlaceIdentity.PublicPlaceId id){throw new Rejected(Code.UNAVAILABLE);}
    default UUID shareObservation(com.pinpop.placeidentity.application.port.in.NaverPublicPlaceIdentity.Tuple tuple,Observation observation,Right right){throw new Rejected(Code.UNAVAILABLE);}
    record SharedObservation(UUID observationId,Observation observation,Right right) {
        public boolean freshAt(Instant now){return now.isBefore(observation.observedAt().plus(java.time.Duration.ofHours(24)))&&right.identityBinding().activeAt(now);}
        @Override public String toString(){return "SharedNaverObservation[redacted]";}
    }
    Optional<Receipt> receipt(UUID owner,byte[] keyDigest);
    Optional<Selection> selection(UUID owner,UUID epoch,String kind,UUID context,long revision,String candidateId);
    Optional<Card> card(UUID owner,UUID placeId);
    Optional<Card> cardById(UUID owner,UUID cardId);
    default Optional<Locator> locator(UUID owner,UUID card){throw new Rejected(Code.UNAVAILABLE);}
    record Locator(UUID epoch,String storageState) { }
    default boolean containsLegacy(UUID owner,UUID card){throw new Rejected(Code.UNAVAILABLE);}
    default boolean contains(UUID owner,UUID card){throw new Rejected(Code.UNAVAILABLE);}
    default List<List<Right>> linkedRights(UUID owner,UUID card){throw new Rejected(Code.UNAVAILABLE);}
    default List<List<Right>> linkedRights(UUID owner, UUID card, SocialSourceContract contract) {
        return linkedRights(owner, card);
    }
    default Optional<DetailMetadata> detailMetadata(UUID owner,UUID card){throw new Rejected(Code.UNAVAILABLE);}
    default Optional<DetailMetadata> detailMetadata(UUID owner, UUID card, boolean tiktok) {
        if (tiktok) throw new Rejected(Code.UNAVAILABLE);
        return detailMetadata(owner, card);
    }
    default boolean containsHiddenSourcesOnly(UUID owner, UUID card, SocialSourceContract contract) {
        return false;
    }
    default Optional<DetailMetadata> detailMetadata(UUID owner, UUID card, SocialSourceContract contract) {
        return detailMetadata(owner, card, contract.includesTikTok());
    }
    default boolean containsTikTokOnly(UUID owner, UUID card) {return false;}
    record DetailSource(UUID id, String platform, String url, String entryId, String regionMatch, String floorMatch,
            String unitMatch, boolean observationPresent, List<Right> rights, String contentType, String previewUrl) {
        public DetailSource { rights = List.copyOf(rights); }
    }
    record DetailMetadata(Instant savedAt,Instant lastSavedAt,Instant updatedAt,long totalSources,List<DetailSource> sources,com.pinpop.savedplacecard.domain.SavedPlaceSourceInformation information){public DetailMetadata{sources=List.copyOf(sources);}}
    List<Reward> rewards(UUID owner,UUID epoch,List<Key> keys);
    void rights(UUID id,UUID owner,UUID epoch,List<Right> bindings,Instant now);
    default List<Right> rights(UUID owner,UUID epoch,UUID id){throw new IllegalStateException("retained rights unavailable");}
    Written mutate(Mutation mutation);
    default Written mutate(Mutation mutation,Source source){if(source!=null)throw new Rejected(Code.UNAVAILABLE);return mutate(mutation);}
    default com.pinpop.savedplacecard.domain.SourceInformationComparison compareInformation(UUID owner,UUID place,Source source,int ordinal){throw new Rejected(Code.UNAVAILABLE);}
    record Source(String url,UUID snapshotId,String entryId,byte[] contentDigest,byte[] contractDigest,byte[] outputDigest,boolean selectIncoming,UUID keepSourceId,boolean attachProjection,String resolvedContentType,com.pinpop.savedplacecard.domain.SavedPlaceCardBatch.Preview preview, String tiktokPostId, String youtubeVideoId) {
        public Source(String url, UUID snapshotId, String entryId, byte[] contentDigest, byte[] contractDigest,
                byte[] outputDigest, boolean selectIncoming, UUID keepSourceId, boolean attachProjection,
                String resolvedContentType, com.pinpop.savedplacecard.domain.SavedPlaceCardBatch.Preview preview,
                String tiktokPostId) {
            this(url, snapshotId, entryId, contentDigest, contractDigest, outputDigest, selectIncoming, keepSourceId,
                    attachProjection, resolvedContentType, preview, tiktokPostId, null);
        }

        public String socialEventKey() {
            return youtubeVideoId != null ? "YOUTUBE:" + youtubeVideoId : tiktokPostId != null ? "TIKTOK:" + tiktokPostId : null;
        }

        public String platform() {
            return youtubeVideoId != null ? "YOUTUBE" : tiktokPostId != null ? "TIKTOK" : "INSTAGRAM";
        }

        public Source(String url, UUID snapshotId, String entryId, byte[] contentDigest, byte[] contractDigest,
                byte[] outputDigest, boolean selectIncoming, UUID keepSourceId, boolean attachProjection,
                String resolvedContentType, com.pinpop.savedplacecard.domain.SavedPlaceCardBatch.Preview preview) {
            this(url, snapshotId, entryId, contentDigest, contractDigest, outputDigest, selectIncoming, keepSourceId,
                    attachProjection, resolvedContentType, preview, null);
        }
        public Source(String url,UUID snapshot,String entry,byte[] content,byte[] contract,byte[] output,boolean incoming,UUID keep,boolean attach){this(url,snapshot,entry,content,contract,output,incoming,keep,attach,"UNKNOWN",null);}
        public Source(String url,UUID snapshot,String entry,byte[] content,byte[] contract,byte[] output,boolean incoming,UUID keep){this(url,snapshot,entry,content,contract,output,incoming,keep,true);}
        public Source {
            if (youtubeVideoId != null) {
                var video = com.pinpop.extraction.application.port.in.YoutubeVideoUrl.parseCanonical(url)
                        .orElseThrow(() -> new IllegalArgumentException("invalid YouTube source binding"));
                if (!video.videoId().equals(youtubeVideoId) || tiktokPostId != null || snapshotId != null || entryId != null
                        || contentDigest != null || contractDigest != null || outputDigest != null || selectIncoming || attachProjection
                        || !"VIDEO".equals(resolvedContentType) || preview != null && !video.matchesPreview(preview.url())) {
                    throw new IllegalArgumentException("invalid YouTube source binding");
                }
            } else if (tiktokPostId == null) {
                new com.pinpop.savedplacecard.domain.SavedPlaceCardBatch.Source(url,"INSTAGRAM",resolvedContentType,preview);
            } else if (url == null || !tiktokPostId.matches("[1-9][0-9]{0,19}") || snapshotId != null || entryId != null
                    || contentDigest != null || contractDigest != null || outputDigest != null || selectIncoming || attachProjection
                    || !List.of("VIDEO", "PHOTO").contains(resolvedContentType)) {
                throw new IllegalArgumentException("invalid TikTok source binding");
            }
            if(preview!=null&&(!"PRIVATE_CARD_EXTERNAL_URL_REFERENCE_V1".equals(preview.retentionClass())||preview.observedAtEpochSecond()<0||preview.observedAt().getEpochSecond()!=preview.observedAtEpochSecond()))throw new IllegalArgumentException("invalid source preview metadata");
            contentDigest=contentDigest==null?null:contentDigest.clone();contractDigest=contractDigest==null?null:contractDigest.clone();outputDigest=outputDigest==null?null:outputDigest.clone();}
        @Override public byte[] contentDigest(){return contentDigest==null?null:contentDigest.clone();}
        @Override public byte[] contractDigest(){return contractDigest==null?null:contractDigest.clone();}
        @Override public byte[] outputDigest(){return outputDigest==null?null:outputDigest.clone();}
        @Override public String toString(){return "NeutralPlaceSource[redacted]";}
        public Source selected(boolean incoming,UUID keep){return new Source(url,snapshotId,entryId,contentDigest,contractDigest,outputDigest,incoming,keep,attachProjection,resolvedContentType,preview,tiktokPostId,youtubeVideoId);}
        public Source withoutProjectionAttachment(){return new Source(url,snapshotId,entryId,contentDigest,contractDigest,outputDigest,selectIncoming,keepSourceId,false,resolvedContentType,preview,tiktokPostId,youtubeVideoId);}
    }
    default Written privateCard(UUID owner,String url,com.pinpop.savedplacecard.domain.UserConfirmedPlace place,Instant now){throw new Rejected(Code.UNAVAILABLE);}
    default Written privateCard(UUID owner,Source source,com.pinpop.savedplacecard.domain.UserConfirmedPlace place,Instant now){throw new Rejected(Code.UNAVAILABLE);}
    record Written(UUID cardId,long revision,String outcome,UUID sourceId) { }
    void receipt(UUID requestId,UUID owner,UUID epoch,byte[] keyDigest,byte[] fingerprint,UUID rightsId,String schema,List<Item> items,Instant now);
    record Right(String source,String rightsProfileId,String rightsProfileDigest,List<String> effectiveFieldAllowlist,Instant validUntil,Instant retentionDeadline) {
        public Right{effectiveFieldAllowlist=List.copyOf(effectiveFieldAllowlist);}
        public com.pinpop.placeidentity.application.port.in.NeutralPlaceContracts.RightsBinding identityBinding(){
            return new com.pinpop.placeidentity.application.port.in.NeutralPlaceContracts.RightsBinding(
                com.pinpop.placeidentity.application.port.in.NeutralPlaceContracts.Source.valueOf(source),rightsProfileId,rightsProfileDigest,effectiveFieldAllowlist,validUntil,retentionDeadline);
        }
        @Override public String toString(){return "StoredPlaceRight[redacted]";}
    }
    record Observation(String name,String providerCategoryRaw,String libraryCategory,String categoryPolicyVersion,String roadAddress,String lotAddress,
            BigDecimal longitude,BigDecimal latitude,String coordinateKind,String websiteUrl,String observedPlaceUrl,String evidenceKind,String observationDigest,Instant observedAt,String mapActionEvidenceKind) {
        public Observation(String name,String category,String library,String policy,String road,String lot,BigDecimal lng,BigDecimal lat,String kind,String website,String url,String evidence,String digest,Instant observed){this(name,category,library,policy,road,lot,lng,lat,kind,website,url,evidence,digest,observed,evidence);}
        @Override public String toString(){return "StoredPlaceObservation[redacted]";}
    }
    record Key(String digest,String name,String kind,String address) { }
    record Reward(UUID groupId,Key key,List<Right> rights) { public Reward{rights=List.copyOf(rights);} }
    record Item(int selectionIndex,UUID cardId,String outcome,long revision) { }
    record Receipt(UUID requestId,UUID epoch,byte[] fingerprint,String profile,String schema,List<Right> rights,List<Item> items) {
        public Receipt{fingerprint=fingerprint.clone();rights=List.copyOf(rights);items=List.copyOf(items);}
        @Override public byte[] fingerprint(){return fingerprint.clone();}
        @Override public String toString(){return "NeutralPlaceReceipt[redacted]";}
    }
    record Selection(UUID placeId,UUID cardId,long cardRevision,String digest,UUID rightsId,List<Right> rights) {
        public Selection{rights=List.copyOf(rights);}
        @Override public String toString(){return "StableNeutralSelection[redacted]";}
    }
    record Card(UUID ownerBindingId,UUID cardId,UUID epoch,String status,UUID rewardGroupId,long revision,String storageState,Observation observation,List<Right> rights,String identityScheme) {
        public Card(UUID ownerBindingId,UUID cardId,UUID epoch,String status,UUID rewardGroupId,long revision,String storageState,Observation observation,List<Right> rights){this(ownerBindingId,cardId,epoch,status,rewardGroupId,revision,storageState,observation,rights,null);}
        public Card{
            rights=List.copyOf(rights);
            new com.pinpop.placeidentity.application.port.in.NaverPublicPlaceIdentity.OwnerBindingId(ownerBindingId);
            if(identityScheme!=null&&(!com.pinpop.placeidentity.application.port.in.NaverPublicPlaceIdentity.SCHEME.equals(identityScheme)||!List.of("NAVER_LOCAL", "NAVER_BOOKMARK").contains(observation.evidenceKind())))throw new RightsUnavailable();
        }
        public UUID wirePlaceId(){return identityScheme==null?ownerBindingId:com.pinpop.placeidentity.application.port.in.NaverPublicPlaceIdentity.fromProjection(observation.name(),observation.roadAddress(),observation.lotAddress()).publicId().value();}
        @Override public String toString(){return "NeutralStoredCard[redacted]";}
    }
    record Mutation(UUID owner,UUID epoch,UUID ownerBindingId,boolean newIdentity,String identityStatus,UUID rewardGroupId,boolean newRewardGroup,
            UUID rightsId,UUID observationId,Observation observation,List<Key> identityKeys,List<Key> rewardKeys,String observedAlias,
            UUID sourceId,UUID cardId,boolean newCard,long expectedRevision,String contextKind,UUID contextId,long contextRevision,String candidateId,
            String candidateSelectionDigest,String sourceEntryId,String regionMatch,String floorMatch,String unitMatch,Instant now,SharedBinding shared) {
        public Mutation(UUID owner,UUID epoch,UUID binding,boolean newIdentity,String status,UUID reward,boolean newReward,UUID rights,UUID observation,Observation projection,List<Key> identityKeys,List<Key> rewardKeys,String alias,UUID source,UUID card,boolean newCard,long revision,String kind,UUID context,long contextRevision,String candidate,String digest,String entry,String region,String floor,String unit,Instant now){this(owner,epoch,binding,newIdentity,status,reward,newReward,rights,observation,projection,identityKeys,rewardKeys,alias,source,card,newCard,revision,kind,context,contextRevision,candidate,digest,entry,region,floor,unit,now,null);}
        public Mutation{identityKeys=List.copyOf(identityKeys);rewardKeys=List.copyOf(rewardKeys);}
        @Override public String toString(){return "NeutralPlaceMutation[redacted]";}
    }
    record SharedBinding(com.pinpop.placeidentity.application.port.in.NaverPublicPlaceIdentity.PublicPlaceId publicPlaceId,UUID observationId){
        public SharedBinding{java.util.Objects.requireNonNull(publicPlaceId);com.pinpop.placeidentity.application.port.in.NeutralPlaceContracts.uuidV4(observationId);}
        @Override public String toString(){return "SharedPlaceBinding[redacted]";}
    }
    final class RightsUnavailable extends RuntimeException { public RightsUnavailable(){super("stored neutral rights unavailable");} }
    enum Code { OWNER_MISSING,IDENTITY_CONFLICT,IDENTITY_SELECTION_CHANGED,IDEMPOTENCY_CONFLICT,UNAVAILABLE }
    final class Rejected extends RuntimeException {
        private final Code code;
        public Rejected(Code code){super("neutral place persistence rejected");this.code=java.util.Objects.requireNonNull(code);}
        public Code code(){return code;}
    }
}
