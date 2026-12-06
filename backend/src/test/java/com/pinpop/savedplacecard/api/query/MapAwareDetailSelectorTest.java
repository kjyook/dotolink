package com.pinpop.savedplacecard.api.query;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.Mockito.*;
import java.time.Instant;
import java.util.List;
import java.util.Optional;
import java.util.UUID;
import com.pinpop.savedplacecard.application.port.in.query.*;
import com.pinpop.savedplacecard.application.port.in.query.SavedPlaceCardQueryTypes.*;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.mock.web.MockHttpServletRequest;

class MapAwareDetailSelectorTest {
    private static final UUID OWNER=UUID.fromString("19000000-0000-4000-8000-000000000001");

    @Test void selectorMatrixKeepsV3V4AndUsesV5ForBothMapHeaderStates() {
        var legacy=SavedPlaceCardQueryContractTest.detail();
        var failed=new SavedPlaceCardDetailV2.PlaceEnrichment("FAILED",null,List.of(),List.of(),List.of(),List.of(),
            new SavedPlaceCardDetailV2.BusinessHours("FAILED",null,null,List.of()));
        var metadata=new MapFirstSavedEnrichment("FAILED",Instant.parse("2026-10-05T01:00:00Z"),List.of(),List.of(),List.of(),List.of(),List.of());
        for (boolean maps : new boolean[]{false,true}) for (boolean header : new boolean[]{false,true}) {
            var inherited=maps?mapDetail(legacy):legacy;
            var model=new SavedPlaceCardDetailV3.Kakao(new SavedPlaceCardDetailV2(inherited,List.of(),List.of(),failed,metadata),null);
            var cases=mock(GetSavedPlaceCardDetailV3UseCase.class);
            when(cases.get(OWNER,legacy.card().id(),maps)).thenReturn(Optional.of(model));
            var response=controller(cases).detail(request(legacy.card().id(),maps,header),null);
            assertThat(response.getStatusCode().value()).isEqualTo(200);
            var root=SavedPlaceCardQueryJson.mapper().readTree(response.getBody());
            assertThat(root.get("schemaVersion").asString()).isEqualTo(maps?"pinpop-saved-place-card-detail.v5":header?"pinpop-saved-place-card-detail.v4":"pinpop-saved-place-card-detail.v3");
            var body=maps||!header?root:root.get("detail");
            assertThat(body.at("/detail/schemaVersion").asString()).isEqualTo(maps?"pinpop-saved-place-card-detail-map-aware.v1":"pinpop-saved-place-card-detail.v2");
            if (maps||header) {
                if (header) assertThat(root.at("/mapFirstEnrichment/status").asString()).isEqualTo("FAILED");
                else assertThat(root.get("mapFirstEnrichment").isNull()).isTrue();
            }
            if (maps) {
                assertThat(root.size()).isEqualTo(5);
                assertThat(root.at("/detail/representativeSource/platform").asString()).isEqualTo("KAKAO_MAP");
                assertThat(root.get("sourceInformation").isNull()).isTrue();
            }
            verify(cases).get(OWNER,legacy.card().id(),maps);
        }
    }
    @Test void privateV5KeepsSnsOriginalAndNullMapFirst() {
        var card=SavedPlaceCardQueryContractTest.detail().card();
        var model=new SavedPlaceCardDetailV3.Personal(card,"https://www.instagram.com/p/PrivatePlace/",
            new SavedPlaceCardDetailV3.Place("개인 장소","서울 종로구","127.000000000000000","37.000000000000000",null),card.savedAt());
        for (boolean header : new boolean[]{false,true}) {
            var cases=mock(GetSavedPlaceCardDetailV3UseCase.class);
            when(cases.get(OWNER,card.id(),true)).thenReturn(Optional.of(model));
            var response=controller(cases).detail(request(card.id(),true,header),null);
            assertThat(response.getStatusCode().value()).isEqualTo(200);
            var root=SavedPlaceCardQueryJson.mapper().readTree(response.getBody());
            assertThat(root.get("schemaVersion").asString()).isEqualTo("pinpop-saved-place-card-detail.v5");
            assertThat(root.get("mapFirstEnrichment").isNull()).isTrue();
            assertThat(root.at("/detail/source/url").asString()).isEqualTo(model.sourceUrl());
        }
    }
    @Test void invalidFlagsAndHeadersNeverReachReader() {
        var cases=mock(GetSavedPlaceCardDetailV3UseCase.class);
        var card=SavedPlaceCardQueryContractTest.detail().card().id();
        for (String raw : List.of("includeMapSaved=false","includeMapSaved=","includeMapSaved=true&includeMapSaved=true","includeMapSaved=TRUE")) {
            var request=request(card,false,false); request.setQueryString(raw);
            assertThat(controller(cases).detail(request,null).getStatusCode().value()).isEqualTo(400);
        }
        for (boolean duplicate : new boolean[]{false,true}) {
            var request=request(card,true,true); request.addHeader("X-PinPop-Enrichment-Projection",duplicate?"map-first-v1":"other");
            assertThat(controller(cases).detail(request,null).getStatusCode().value()).isEqualTo(400);
        }
        verifyNoInteractions(cases);
    }
    private static SavedPlaceCardDetail mapDetail(SavedPlaceCardDetail base) {
        var old=base.representativeSource();
        var source=new Source(old.id(),SourcePlatform.KAKAO_MAP,ResolvedContentType.PLACE,"https://place.map.kakao.com/123",null,old.linkedAt(),true);
        var view=base.presentation();
        return new SavedPlaceCardDetail(base.schemaVersion(),base.card(),new SavedPlaceCardDetail.Presentation(view.displayTitle(),null,SourcePlatform.KAKAO_MAP,view.categoryLabel(),view.region(),null),
            source,new SavedPlaceCardDetail.Sources(List.of(source),false),base.place(),base.contentAvailability(),base.facts(),base.summary(),base.capabilities());
    }
    private static MockHttpServletRequest request(UUID card,boolean maps,boolean header) {
        var request=new MockHttpServletRequest("GET","/api/v2/saved-place-card-details/"+card);
        if(maps) request.setQueryString("includeMapSaved=true");
        if(header) request.addHeader("X-PinPop-Enrichment-Projection","map-first-v1");
        return request;
    }
    @SuppressWarnings("unchecked") private static SavedPlaceCardDetailV3Controller controller(GetSavedPlaceCardDetailV3UseCase cases) {
        ObjectProvider<GetSavedPlaceCardDetailV3UseCase> provider=mock(ObjectProvider.class);
        when(provider.getIfAvailable()).thenReturn(cases);
        return new SavedPlaceCardDetailV3Controller(provider,authentication->OWNER);
    }
}
