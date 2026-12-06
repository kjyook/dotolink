package com.pinpop.savedplacecard.application.service.neutral;
import com.pinpop.extraction.application.port.in.SocialSourceContract;
import com.pinpop.savedplacecard.application.port.in.query.ReadNeutralSavedPlaceUseCase;
import com.pinpop.savedplacecard.application.port.in.query.NeutralSavedPlaceDetail;
import com.pinpop.savedplacecard.application.port.in.query.NeutralSavedPlaceCardView;
import com.pinpop.savedplacecard.application.port.in.query.SavedPlaceSourceContract;

import com.pinpop.savedplacecard.application.port.in.*;
import com.pinpop.savedplacecard.application.port.out.neutral.*;
import com.pinpop.placeresolution.application.port.in.NeutralPlaceAccessUseCase;
import java.util.*;
import static com.pinpop.savedplacecard.application.port.in.NeutralSavedPlaceProjection.*;

/** Stored category/policy/decimal pair survive without Kakao or enrichment readiness. */
public final class ReadNeutralSavedPlaceService implements ReadNeutralSavedPlaceUseCase {
    private com.pinpop.placeenrichment.application.port.in.query.ReadNeutralEnrichmentUseCase enrichment;
    public ReadNeutralSavedPlaceService withEnrichment(com.pinpop.placeenrichment.application.port.in.query.ReadNeutralEnrichmentUseCase reader){this.enrichment=reader;return this;}
    private com.pinpop.placeenrichment.application.port.in.query.ReadSharedEnrichmentUseCase shared;
    private NeutralImageOwnerStore imageOwners;
    public ReadNeutralSavedPlaceService withSharedEnrichment(com.pinpop.placeenrichment.application.port.in.query.ReadSharedEnrichmentUseCase reader,NeutralImageOwnerStore owners){shared=reader;imageOwners=owners;return this;}
    @Override public List<String> sharedKeywords(UUID owner,UUID card,long deadline){return NeutralReadTransactions.read(transactions,deadline,()->{
        var basic=read(owner,card,deadline).orElseThrow(ReadNeutralSavedPlaceUseCase.NotFound::new);
        if(shared==null||imageOwners==null)throw new IllegalStateException("shared keywords unavailable");
        var information=store.detailMetadata(owner,card).orElseThrow(()->new IllegalStateException("neutral keywords unavailable")).information();
        var own=com.pinpop.savedplacecard.domain.libraryux.SavedPlaceLibraryKeywordSelector.selectedInformation(information);
        var epoch=access.state(owner).dataEpoch();var id=imageOwners.publicIds(owner,epoch,List.of(card)).get(card);
        if(id==null)return own;
        var batch=shared.read(epoch,List.of(id));var content=batch.contents().get(id);
        var added=content==null||content.graph()==null||content.freshUntil()==null||!batch.evaluatedAt().isBefore(content.freshUntil())
            ?List.<String>of():content.graph().keywords().stream().map(k->k.text()).toList();
        return com.pinpop.savedplacecard.domain.libraryux.SavedPlaceLibraryKeywordSelector.sourceFirst(own,added);
    });}
    private final NeutralPlaceTransactions transactions;private final NeutralPlacePersistenceStore store;private final NeutralPlaceAccessUseCase access;
    public ReadNeutralSavedPlaceService(NeutralPlaceTransactions transactions,NeutralPlacePersistenceStore store,NeutralPlaceAccessUseCase access){this.transactions=transactions;this.store=store;this.access=access;}
    @Override public boolean supportsLegacyContract(UUID owner,UUID card,long deadline){return NeutralReadTransactions.read(transactions,deadline,()->{var stored=store.cardById(owner,card);if(stored.isEmpty())return false;requireRights(owner,stored.get());return stored.get().identityScheme()==null;});}
    @Override public boolean containsTikTokOnly(UUID owner, UUID card, long deadline) {
        return NeutralReadTransactions.read(transactions, deadline, () -> store.containsTikTokOnly(owner, card));
    }
    @Override public boolean containsHiddenSourcesOnly(UUID owner, UUID card, long deadline, SavedPlaceSourceContract contract) {
        return NeutralReadTransactions.read(transactions, deadline,
                () -> store.containsHiddenSourcesOnly(owner, card, SocialSourceContract.valueOf(contract.name())));
    }
    @Override public boolean containsLegacy(UUID owner,UUID card,long deadline){return NeutralReadTransactions.read(transactions,deadline,()->store.containsLegacy(owner,card));}
    @Override public boolean contains(UUID owner,UUID card,long deadline){return NeutralReadTransactions.read(transactions,deadline,()->store.contains(owner,card));}
    @Override public boolean requireAccess(UUID owner,UUID card,long deadline){return NeutralReadTransactions.read(transactions,deadline,()->{
        var locator=store.locator(owner,card);if(locator.isEmpty())return false;
        var epoch=locator.orElseThrow().epoch();if(!epoch.equals(access.state(owner).dataEpoch()))throw new NeutralPlaceAccessUseCase.Rejected(NeutralPlaceAccessUseCase.Code.PLACE_DATA_EPOCH_CHANGED);
        var stored=store.cardById(owner,card).orElseThrow(()->new NeutralPlaceAccessUseCase.Rejected(NeutralPlaceAccessUseCase.Code.PLACE_DATA_RIGHTS_UNAVAILABLE));requireRights(owner,stored);return true;
    });}
    @Override public List<String> keywords(UUID owner,UUID card,long deadline){return NeutralReadTransactions.read(transactions,deadline,()->{
        var basic=read(owner,card,deadline).orElseThrow(ReadNeutralSavedPlaceUseCase.NotFound::new);
        var information=store.detailMetadata(owner,card).orElseThrow(()->new IllegalStateException("neutral keywords unavailable")).information();
        var own=com.pinpop.savedplacecard.domain.libraryux.SavedPlaceLibraryKeywordSelector.selectedInformation(information);
        var binding=store.cardById(owner,card).orElseThrow(()->new IllegalStateException("neutral binding unavailable"));
        var added=enrichment==null||basic.observation().evidenceKind()==EvidenceKind.NAVER_BOOKMARK?List.<String>of():enrichment.keywords(owner,binding.epoch(),List.of(binding.ownerBindingId())).getOrDefault(binding.ownerBindingId(),List.of());
        return com.pinpop.savedplacecard.domain.libraryux.SavedPlaceLibraryKeywordSelector.neutral(added,own);
    });}
    @Override public Optional<NeutralSavedPlaceDetail> detail(UUID owner, UUID card, long deadline) {
        return detail(owner, card, deadline, false);
    }
    @Override public Optional<NeutralSavedPlaceDetail> detail(UUID owner, UUID card, long deadline, boolean tiktok) {
        return detail(owner, card, deadline, SavedPlaceSourceContract.tiktok(tiktok));
    }
    @Override public Optional<NeutralSavedPlaceDetail> detail(UUID owner, UUID card, long deadline, SavedPlaceSourceContract selection) {
        var contract = SocialSourceContract.valueOf(selection.name());
        return NeutralReadTransactions.read(transactions,deadline,()->{
            if (store.containsHiddenSourcesOnly(owner, card, contract)) return Optional.empty();
            var basic=read(owner,card,deadline,contract);if(basic.isEmpty())return Optional.empty();var value=basic.orElseThrow();var metadata=(contract.includesYoutube() ? store.detailMetadata(owner,card,contract) : store.detailMetadata(owner,card,contract.includesTikTok())).orElseThrow(()->new IllegalStateException("neutral detail unavailable"));
            var sources = metadata.sources().stream().limit(20).map(ReadNeutralSavedPlaceService::sourceItem).toList();
            if (sources.isEmpty()) return Optional.empty();
            var info=metadata.information();var content=new NeutralSavedPlaceDetail.Content(new NeutralSavedPlaceDetail.Card(card,"OWNED","ACTIVE",instant(metadata.savedAt()),instant(metadata.lastSavedAt()),instant(metadata.updatedAt()),value.revision()),NeutralSavedPlaceCardView.from(value),new NeutralSavedPlaceDetail.Sources(metadata.totalSources(),metadata.totalSources()>sources.size(),sources),new NeutralSavedPlaceDetail.Unavailable("NOT_AVAILABLE","ENRICHMENT_ABSENT"),null,null);
            return Optional.of(new NeutralSavedPlaceDetail(contract.includesYoutube() ? "saved-place-detail.social.v2" : contract.includesTikTok() ? "saved-place-detail.tiktok.v1" : "saved-place-detail.neutral.v2","NAVER",content,info==null?null:new NeutralSavedPlaceDetail.Information(info.sourceUrl(),info.summary(),info.displayTexts())));
        });
    }
    private static NeutralSavedPlaceDetail.SourceItem sourceItem(NeutralPlacePersistenceStore.DetailSource source) {
        var comparison = !source.observationPresent() || source.regionMatch() == null ? null
                : new NeutralSavedPlaceDetail.Comparison(source.entryId(), source.regionMatch(),
                        new NeutralSavedPlaceDetail.FloorUnit(source.floorMatch(), source.unitMatch()));
        if ("TIKTOK".equals(source.platform())) {
            return new NeutralSavedPlaceDetail.TikTokSource(source.id(), source.platform(), source.url(), comparison,
                    source.contentType(), source.previewUrl());
        }
        if ("YOUTUBE".equals(source.platform())) {
            return new NeutralSavedPlaceDetail.YoutubeSource(source.id(), source.platform(), source.url(), comparison,
                    source.contentType(), source.previewUrl());
        }
        return new NeutralSavedPlaceDetail.Source(source.id(), source.platform(), source.url(), comparison);
    }
    @Override public Optional<com.pinpop.savedplacecard.application.port.in.query.NeutralSavedPlaceEnrichedDetail> enrichedDetail(UUID owner,UUID card,long deadline){
        return enrichedDetail(owner, card, deadline, false);
    }
    @Override public Optional<com.pinpop.savedplacecard.application.port.in.query.NeutralSavedPlaceEnrichedDetail> enrichedDetail(UUID owner, UUID card, long deadline, boolean tiktok) {
        return enrichedDetail(owner, card, deadline, SavedPlaceSourceContract.tiktok(tiktok));
    }
    @Override public Optional<com.pinpop.savedplacecard.application.port.in.query.NeutralSavedPlaceEnrichedDetail> enrichedDetail(UUID owner, UUID card, long deadline, SavedPlaceSourceContract contract) {
        return NeutralReadTransactions.read(transactions,deadline,()->detail(owner,card,deadline,contract).map(value->{
            var binding=store.cardById(owner,card).orElseThrow(()->new IllegalStateException("neutral binding unavailable"));
            var extra=enrichment==null||"NAVER_BOOKMARK".equals(binding.observation().evidenceKind())?null:enrichment.read(owner,binding.epoch(),binding.ownerBindingId());
            return NeutralSavedEnrichmentProjection.from(value,extra);
        }));
    }
    @Override public Optional<com.pinpop.savedplacecard.application.port.in.query.NeutralSavedPlaceEnrichedDetail.WithSummaries> enrichedDetailWithSummaries(UUID owner,UUID card,long deadline){
        return enrichedDetailWithSummaries(owner, card, deadline, false);
    }
    @Override public Optional<com.pinpop.savedplacecard.application.port.in.query.NeutralSavedPlaceEnrichedDetail.WithSummaries> enrichedDetailWithSummaries(UUID owner, UUID card, long deadline, boolean tiktok) {
        return enrichedDetailWithSummaries(owner, card, deadline, SavedPlaceSourceContract.tiktok(tiktok));
    }
    @Override public Optional<com.pinpop.savedplacecard.application.port.in.query.NeutralSavedPlaceEnrichedDetail.WithSummaries> enrichedDetailWithSummaries(UUID owner, UUID card, long deadline, SavedPlaceSourceContract contract) {
        return NeutralReadTransactions.read(transactions,deadline,()->detail(owner,card,deadline,contract).map(value->{
            var binding=store.cardById(owner,card).orElseThrow(()->new IllegalStateException("neutral binding unavailable"));
            var extra=enrichment==null||"NAVER_BOOKMARK".equals(binding.observation().evidenceKind())?null:enrichment.read(owner,binding.epoch(),binding.ownerBindingId());
            return NeutralSavedEnrichmentProjection.withSummaries(value,extra);
        }));
    }
    private static String instant(java.time.Instant value){return new java.time.format.DateTimeFormatterBuilder().appendInstant(6).toFormatter().format(value);}
    @Override public Optional<NeutralSavedPlaceProjection> read(UUID owner,UUID id,long deadline) {
        return read(owner, id, deadline, null);
    }
    private Optional<NeutralSavedPlaceProjection> read(UUID owner, UUID id, long deadline, SocialSourceContract contract) {
        return NeutralReadTransactions.read(transactions,deadline,()->{
            var locator=store.locator(owner,id);if(locator.isEmpty()||!"ACTIVE".equals(locator.orElseThrow().storageState()))return Optional.empty();
            if(!locator.orElseThrow().epoch().equals(access.state(owner).dataEpoch()))throw new NeutralPlaceAccessUseCase.Rejected(NeutralPlaceAccessUseCase.Code.PLACE_DATA_EPOCH_CHANGED);
            var card=store.cardById(owner,id);if(card.isEmpty())throw new NeutralPlaceAccessUseCase.Rejected(NeutralPlaceAccessUseCase.Code.PLACE_DATA_RIGHTS_UNAVAILABLE);var value=card.orElseThrow();
            var state = contract == null ? requireRights(owner,value)
                    : access.require(owner, value.epoch(), SaveNaverMapPlaceService.rights(NeutralCardRights.visible(store, owner, value, contract)), false);
            return Optional.of(project(value,state));
        });
    }
    private NeutralPlaceAccessUseCase.State requireRights(UUID owner,NeutralPlacePersistenceStore.Card card){
        return access.require(owner,card.epoch(),SaveNaverMapPlaceService.rights(NeutralCardRights.all(store,owner,card)),false);
    }
    static NeutralSavedPlaceProjection project(NeutralPlacePersistenceStore.Card value,NeutralPlaceAccessUseCase.State state){
            var observed=value.observation();var coordinate=observed.longitude()==null?null:new Coordinate(observed.latitude(),observed.longitude(),CoordinateKind.valueOf(observed.coordinateKind()));
            Alias alias=null;if(observed.observedPlaceUrl()!=null) {
                String path=java.net.URI.create(observed.observedPlaceUrl()).getPath();String listing=path.startsWith("/p/entry/place/")?path.split("/")[4]:path.split("/")[2];alias=new Alias("NAVER",listing);
            }
            MapAction action=observed.observedPlaceUrl()!=null?new MapAction("NAVER",MapActionMode.EXACT_PLACE,observed.observedPlaceUrl(),MapActionProvenance.valueOf(observed.mapActionEvidenceKind())):
                new MapAction("NAVER",MapActionMode.SEARCH,"https://map.naver.com/p/search/"+java.net.URLEncoder.encode(observed.name()+" "+(observed.roadAddress()!=null?observed.roadAddress():observed.lotAddress()),java.nio.charset.StandardCharsets.UTF_8).replace("+","%20"),MapActionProvenance.NAME_ADDRESS);
            var observation=new Observation(observed.name(),observed.providerCategoryRaw(),LibraryCategory.valueOf(observed.libraryCategory()),observed.categoryPolicyVersion(),observed.roadAddress(),observed.lotAddress(),coordinate,alias,observed.websiteUrl(),observed.observedPlaceUrl(),action,EvidenceKind.valueOf(observed.evidenceKind()),observed.observationDigest(),value.rights().getFirst().rightsProfileId(),value.epoch(),EvidenceKind.valueOf(observed.mapActionEvidenceKind()));
            RewardEligibility eligibility=!"CONFIRMED".equals(value.status())||value.rewardGroupId()==null||state.rightsPurged()?RewardEligibility.IDENTITY_NOT_CONFIRMED:
                coordinate==null||coordinate.kind()!=CoordinateKind.NAVER_POI?RewardEligibility.LOCATION_UNVERIFIED:RewardEligibility.ELIGIBLE;
            return new NeutralSavedPlaceProjection(value.wirePlaceId(),value.cardId(),IdentityStatus.valueOf(value.status()),value.rewardGroupId(),eligibility,observation,value.revision(),value.identityScheme()==null?IdentityScheme.OWNER_PRIVATE_V1:IdentityScheme.valueOf(value.identityScheme()));
    }
}
