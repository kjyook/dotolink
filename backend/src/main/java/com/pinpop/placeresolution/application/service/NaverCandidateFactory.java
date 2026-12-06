package com.pinpop.placeresolution.application.service;

import com.pinpop.placeresolution.application.port.in.*;
import com.pinpop.placeresolution.application.port.out.discovery.PlaceDiscovery;
import com.pinpop.placeresolution.application.service.proof.RecoveryJson;
import com.pinpop.placeresolution.domain.NaverCategoryPolicy;
import java.net.URLEncoder;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.time.Instant;
import java.util.HexFormat;
import java.util.List;
import java.util.UUID;

/** Maps an observed pair/category once; the public action is derived from the same immutable projection. */
public final class NaverCandidateFactory {
    // Complete possible adapter projections are authorized before dispatch; stored bindings stay observation-specific.
    static final List<String> LOCAL_FIELDS = com.pinpop.placeidentity.application.port.in.NeutralPlaceContracts.PROJECTION_FIELDS.stream()
            .filter(field -> !List.of("externalAlias", "observedPlaceUrl").contains(field)).sorted().toList();
    static final List<String> SERP_FIELDS = com.pinpop.placeidentity.application.port.in.NeutralPlaceContracts.PROJECTION_FIELDS.stream()
            .filter(field -> !field.equals("websiteUrl")).sorted().toList();
    static final List<String> GEOCODE_FIELDS = List.of("coordinate", "lotAddress", "roadAddress");
    private NaverCandidateFactory() { }
    public static NaverPlaceObservation observation(PlaceDiscovery.Place place,NaverPlaceCandidate.EvidenceKind evidence,Instant observedAt) {
        // Adapters already decoded entities. Escape ampersands to prevent a second entity decode.
        var category=NaverCategoryPolicy.project(place.providerCategoryRaw()==null?null:place.providerCategoryRaw().replace("&","&amp;"));
        var coordinate=place.coordinate()==null?null:new NaverPlaceCandidate.Coordinate(place.coordinate().latitude(),place.coordinate().longitude(),NaverPlaceCandidate.CoordinateKind.valueOf(place.coordinate().kind().name()));
        var content=new NaverPlaceObservation.Content(place.name(),category.providerCategoryRaw(),NaverPlaceCandidate.LibraryCategory.valueOf(category.libraryCategory().name()),category.categoryPolicyVersion(),
                place.roadAddress(),place.lotAddress(),coordinate,place.listingId()==null?null:new NaverPlaceCandidate.Alias("NAVER",place.listingId()),place.websiteUrl(),place.observedPlaceUrl(),evidence);
        return new NaverPlaceObservation(content,content.digest(),observedAt.truncatedTo(java.time.temporal.ChronoUnit.MICROS));
    }
    public static NaverPlaceCandidate candidate(String candidateId,String sourceEntryId,NaverPlaceObservation observation,NaverPlaceCandidate.Match region,
            NaverPlaceCandidate.FloorUnitMatch floorUnit,NaverCandidateAuthorityUseCase.Decision identity,String profileId,UUID epoch) {
        var p=observation.content();
        return new NaverPlaceCandidate(candidateId,sourceEntryId,p.name(),p.providerCategoryRaw(),p.libraryCategory(),p.categoryPolicyVersion(),p.roadAddress(),p.lotAddress(),region,floorUnit,p.coordinate(),p.externalAlias(),
                p.websiteUrl(),p.observedPlaceUrl(),identity.exactCardActive()?identity.exactCardId():null,identity.identitySelection(),identity.identityOptions(),action(p),p.evidenceKind(),observation.observationDigest(),profileId,epoch,com.pinpop.placeidentity.application.port.in.NaverPublicPlaceIdentity.fromProjection(p.name(),p.roadAddress(),p.lotAddress()).publicId().value(),"NAVER_LOCAL_PUBLIC_V1",p.mapActionEvidenceKind());
    }
    public static NaverPlaceCandidate.MapAction action(NaverPlaceObservation.Content place) {
        if(place.observedPlaceUrl()!=null)return new NaverPlaceCandidate.MapAction("NAVER",NaverPlaceCandidate.MapActionMode.EXACT_PLACE,place.observedPlaceUrl(),
                NaverPlaceCandidate.MapActionProvenance.valueOf(place.mapActionEvidenceKind().name()));
        String address=place.roadAddress()!=null?place.roadAddress():place.lotAddress();
        if(place.name()!=null&&address!=null)return new NaverPlaceCandidate.MapAction("NAVER",NaverPlaceCandidate.MapActionMode.SEARCH,
                "https://map.naver.com/p/search/"+URLEncoder.encode(place.name()+" "+address,StandardCharsets.UTF_8).replace("+","%20"),NaverPlaceCandidate.MapActionProvenance.NAME_ADDRESS);
        if(place.coordinate()==null)throw new IllegalArgumentException("map action unavailable");
        return new NaverPlaceCandidate.MapAction("NAVER",NaverPlaceCandidate.MapActionMode.COORDINATE,"https://map.naver.com/p?c="+place.coordinate().lng().toPlainString()+","+place.coordinate().lat().toPlainString(),NaverPlaceCandidate.MapActionProvenance.valueOf(place.coordinate().kind().name()));
    }
    public static List<String> fields(NaverPlaceObservation observation) {
        return NaverPlaceObservation.fields(observation.content());
    }
    public static String digest(byte[] bytes) {
        try{return HexFormat.of().formatHex(MessageDigest.getInstance("SHA-256").digest(bytes));}catch(java.security.NoSuchAlgorithmException impossible){throw new IllegalStateException("digest unavailable");}
    }
}
