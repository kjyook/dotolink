package com.pinpop.savedplacecard.api.query;
import java.nio.charset.StandardCharsets;
import java.util.*;
import com.pinpop.savedplacecard.application.port.in.query.*;
import com.pinpop.savedplacecard.application.port.in.query.imagesv1.*;
import com.pinpop.savedplacecard.api.query.imagesv1.PlaceImageBatchController;
import org.springframework.beans.factory.support.StaticListableBeanFactory;
import org.springframework.mock.web.MockHttpServletRequest;
import org.springframework.security.authentication.UsernamePasswordAuthenticationToken;
import org.junit.jupiter.api.Test;
import static org.assertj.core.api.Assertions.*;
import static org.mockito.Mockito.*;
import static org.mockito.ArgumentMatchers.*;
class NeutralEnrichmentHttpContractTest {
    final UUID owner=UUID.randomUUID(),card=UUID.randomUUID();final ReadNeutralSavedPlaceUseCase reader=mock(ReadNeutralSavedPlaceUseCase.class);
    org.springframework.beans.factory.ObjectProvider<ReadNeutralSavedPlaceUseCase> readers(){var factory=new StaticListableBeanFactory();factory.addBean("reader",reader);when(reader.contains(eq(owner),eq(card),anyLong())).thenReturn(true);return factory.getBeanProvider(ReadNeutralSavedPlaceUseCase.class);}
    static NeutralSavedPlaceDetail detail(String filler){return new NeutralSavedPlaceDetail("saved-place-detail.neutral.v2","NAVER",null,new NeutralSavedPlaceDetail.Information(null,filler,List.of()));}
    static String fill(int size){return "한".repeat(size/3)+"x".repeat(size%3);}
    static NeutralSavedPlaceEnrichedDetail nested(int bytes){int overhead=SavedPlaceCardQueryJson.mapper().writeValueAsBytes(detail("")).length;return new NeutralSavedPlaceEnrichedDetail("saved-place-detail.neutral.v3",detail(fill(bytes-overhead)),null,null);}
    MockHttpServletRequest request(String family){var request=new MockHttpServletRequest("GET","/api/v2/"+family+"/"+card);request.addHeader("X-PinPop-Place-Contract","neutral-v2");request.addHeader("X-PinPop-Enrichment-Projection","naver-direct-v1");return request;}
    @Test void bothDetailUrisEnforceTheirOwnNestedUtf8BoundaryAndOneByteOver(){
        var providers=readers();for(var family:List.of("saved-place-cards","saved-place-card-details")){
            int cap=family.equals("saved-place-cards")?262144:1048576;
            when(reader.enrichedDetail(eq(owner),eq(card),anyLong())).thenReturn(Optional.of(nested(cap)));
            var accepted=NeutralSavedPlaceDetailHttp.tryRead(request(family),owner,card,providers);assertThat(accepted.getStatusCode().value()).isEqualTo(200);
            assertThat(accepted.getHeaders().getCacheControl()).contains("no-store");
            when(reader.enrichedDetail(eq(owner),eq(card),anyLong())).thenReturn(Optional.of(nested(cap+1)));
            var rejected=NeutralSavedPlaceDetailHttp.tryRead(request(family),owner,card,providers);assertThat(rejected.getStatusCode().value()).isEqualTo(503);assertThat(rejected.getBody().length).isLessThanOrEqualTo(8192);
        }
    }
    @Test void outerSerializationHasIndependentTwoMiBBoundary(){
        var providers=readers();for(int delta:List.of(0,1)){
            var empty=outer("");int overhead=SavedPlaceCardQueryJson.mapper().writeValueAsBytes(empty).length;
            var value=outer(fill(2097152+delta-overhead));when(reader.enrichedDetail(eq(owner),eq(card),anyLong())).thenReturn(Optional.of(value));
            var result=NeutralSavedPlaceDetailHttp.tryRead(request("saved-place-card-details"),owner,card,providers);assertThat(result.getStatusCode().value()).isEqualTo(delta==0?200:503);
        }
    }
    static NeutralSavedPlaceEnrichedDetail outer(String padding){return new NeutralSavedPlaceEnrichedDetail("saved-place-detail.neutral.v3",detail(""),new NeutralSavedPlaceEnrichedDetail.Enrichment("READY","naver-direct-enrichment.v1",null,null,Map.of(),List.of(),List.of(),List.of(),List.of(),List.of(),new NeutralSavedPlaceEnrichedDetail.Description(padding,List.of())),null);}
    @Test void directRequiresV2WhileBasicUnknownHeaderRetainsExisting409() {
        var providers=readers();
        for(String header:List.of("", "neutral-v1", "unknown", "neutral_v2")) {
            var request=request("saved-place-cards");request.removeHeader("X-PinPop-Place-Contract");
            if(!header.isEmpty())request.addHeader("X-PinPop-Place-Contract",header);
            assertThat(NeutralSavedPlaceDetailHttp.tryRead(request,owner,card,providers).getStatusCode().value()).isEqualTo(header.isEmpty()||header.equals("neutral-v1")?409:400);
        }
        var duplicate=request("saved-place-cards");duplicate.addHeader("X-PinPop-Place-Contract","neutral-v2");
        assertThat(NeutralSavedPlaceDetailHttp.tryRead(duplicate,owner,card,providers).getStatusCode().value()).isEqualTo(400);
        var basic=request("saved-place-cards");basic.removeHeader("X-PinPop-Enrichment-Projection");basic.removeHeader("X-PinPop-Place-Contract");basic.addHeader("X-PinPop-Place-Contract","unknown");
        assertThat(NeutralSavedPlaceDetailHttp.tryRead(basic,owner,card,providers).getStatusCode().value()).isEqualTo(409);
        verify(reader,never()).enrichedDetail(any(),any(),anyLong());verify(reader,never()).detail(any(),any(),anyLong());
    }
    @Test void unknownOrDuplicateSelectorIs400WithoutFallbackRead(){
        var providers=readers();for(String selector:List.of("other","naver-direct-v1,legacy")){
            var request=request("saved-place-cards");request.removeHeader("X-PinPop-Enrichment-Projection");request.addHeader("X-PinPop-Enrichment-Projection",selector);
            assertThat(NeutralSavedPlaceDetailHttp.tryRead(request,owner,card,providers).getStatusCode().value()).isEqualTo(400);
        }
        var request=request("saved-place-cards");request.addHeader("X-PinPop-Enrichment-Projection","naver-direct-v1");assertThat(NeutralSavedPlaceDetailHttp.tryRead(request,owner,card,providers).getStatusCode().value()).isEqualTo(400);verify(reader,never()).detail(any(),any(),anyLong());
    }
    @Test void newSelectorAddsOptionalSummaryWithoutChangingLegacyReadOrOwnerBoundary(){
        var providers=readers();var old=nested(500);UUID fact=UUID.randomUUID();
        var summaries=Map.of("PARKING",new NeutralSavedPlaceEnrichedDetail.FieldSummary("구매 시 한 시간 무료 · 이후 유료",List.of(fact)));
        when(reader.enrichedDetailWithSummaries(eq(owner),eq(card),anyLong())).thenReturn(Optional.of(new NeutralSavedPlaceEnrichedDetail.WithSummaries("saved-place-detail.neutral.v4",old.detail(),old.enrichment(),old.freshness(),summaries,Map.of("PARKING",List.of(new NeutralSavedPlaceEnrichedDetail.LineDetail(fact,"요금","구매 시 한 시간 무료"))))));
        when(reader.enrichedDetail(eq(owner),eq(card),anyLong())).thenReturn(Optional.of(old));
        var request=request("saved-place-card-details");request.removeHeader("X-PinPop-Enrichment-Projection");request.addHeader("X-PinPop-Enrichment-Projection","naver-direct-v2");
        var accepted=NeutralSavedPlaceDetailHttp.tryRead(request,owner,card,providers);assertThat(accepted.getStatusCode().value()).isEqualTo(200);
        var json=SavedPlaceCardQueryJson.mapper().readTree(accepted.getBody());assertThat(json.required("schemaVersion").asString()).isEqualTo("saved-place-detail.neutral.v4");assertThat(json.required("fieldSummaries").required("PARKING").required("text").asString()).contains("이후 유료");
        assertThat(json.required("practicalDetails").required("PARKING").get(0).required("label").asString()).isEqualTo("요금");assertThat(json.required("practicalDetails").required("PARKING").get(0).required("factId").asString()).isEqualTo(fact.toString());
        var legacy=NeutralSavedPlaceDetailHttp.tryRead(request("saved-place-card-details"),owner,card,providers);assertThat(SavedPlaceCardQueryJson.mapper().readTree(legacy.getBody()).has("fieldSummaries")).isFalse();assertThat(SavedPlaceCardQueryJson.mapper().readTree(legacy.getBody()).has("practicalDetails")).isFalse();
        assertThat(NeutralSavedPlaceDetailHttp.tryRead(request,UUID.randomUUID(),card,providers).getStatusCode().value()).isEqualTo(404);
    }
    @Test void tiktokDetailSelectsExactSourceFieldsAndPreservesLegacyNotFound() {
        var providers = readers();
        var instagram = new NeutralSavedPlaceDetail.Source(UUID.randomUUID(), "INSTAGRAM",
                "https://www.instagram.com/p/abcde/", null);
        var tiktok = new NeutralSavedPlaceDetail.TikTokSource(UUID.randomUUID(), "TIKTOK",
                "https://www.tiktok.com/@pinpop/photo/12345", null, "PHOTO", null);
        var content = new NeutralSavedPlaceDetail.Content(null, null,
                new NeutralSavedPlaceDetail.Sources(2, false, List.of(instagram, tiktok)), null, null, null);
        var value = new NeutralSavedPlaceDetail("saved-place-detail.tiktok.v1", "NAVER", content, null);
        when(reader.detail(eq(owner), eq(card), anyLong(), eq(true))).thenReturn(Optional.of(value));
        when(reader.enrichedDetail(eq(owner), eq(card), anyLong(), eq(true))).thenReturn(Optional.of(
                new NeutralSavedPlaceEnrichedDetail("saved-place-detail-enriched.tiktok.v1", value, null, null)));
        when(reader.enrichedDetailWithSummaries(eq(owner), eq(card), anyLong(), eq(true))).thenReturn(Optional.of(
                new NeutralSavedPlaceEnrichedDetail.WithSummaries("saved-place-detail-enriched.tiktok.v2",
                        value, null, null, Map.of())));
        var request = request("saved-place-card-details");
        request.removeHeader("X-PinPop-Enrichment-Projection");
        request.addHeader("X-PinPop-Source-Contract", "tiktok-v1");
        var opted = NeutralSavedPlaceDetailHttp.tryRead(request, owner, card, providers);
        assertThat(opted.getHeaders().get("X-PinPop-Source-Contract")).containsExactly("tiktok-v1");
        var json = SavedPlaceCardQueryJson.mapper().readTree(opted.getBody());
        assertThat(json.required("schemaVersion").asString()).isEqualTo("saved-place-detail.tiktok.v1");
        var items = json.required("detail").required("sources").required("items");
        assertThat(items.get(0).propertyNames()).containsExactlyInAnyOrder("id", "platform", "url", "comparison");
        assertThat(items.get(1).propertyNames()).containsExactlyInAnyOrder(
                "id", "platform", "url", "comparison", "contentType", "previewUrl");
        assertThat(items.get(1).required("previewUrl").isNull()).isTrue();
        for (int revision : List.of(1, 2)) {
            request.removeHeader("X-PinPop-Enrichment-Projection");
            request.addHeader("X-PinPop-Enrichment-Projection", "naver-direct-v" + revision);
            var enriched = NeutralSavedPlaceDetailHttp.tryRead(request, owner, card, providers);
            assertThat(enriched.getHeaders().get("X-PinPop-Source-Contract")).containsExactly("tiktok-v1");
            var envelope = SavedPlaceCardQueryJson.mapper().readTree(enriched.getBody());
            assertThat(envelope.required("schemaVersion").asString()).isEqualTo("saved-place-detail-enriched.tiktok.v" + revision);
            assertThat(envelope.required("detail")).isEqualTo(json);
        }
        request.removeHeader("X-PinPop-Enrichment-Projection");
        request.addHeader("X-PinPop-Source-Contract", "tiktok-v1");
        assertThat(NeutralSavedPlaceDetailHttp.tryRead(request, owner, card, providers).getStatusCode().value()).isEqualTo(400);
    }

    @Test void tiktokOnlyCardIsHiddenFromEveryLegacyDetailProjectionBeforeReadingRights() {
        var providers = readers();
        when(reader.containsTikTokOnly(eq(owner), eq(card), anyLong())).thenReturn(true);
        for (String family : List.of("saved-place-cards", "saved-place-card-details")) {
            for (String contract : List.of("", "neutral-v1", "neutral-v2")) {
                for (String projection : contract.equals("neutral-v2")
                        ? List.of("", "naver-direct-v1", "naver-direct-v2") : List.of("")) {
                    var request = request(family);
                    request.removeHeader("X-PinPop-Place-Contract");
                    request.removeHeader("X-PinPop-Enrichment-Projection");
                    if (!contract.isEmpty()) request.addHeader("X-PinPop-Place-Contract", contract);
                    if (!projection.isEmpty()) request.addHeader("X-PinPop-Enrichment-Projection", projection);
                    var result = NeutralSavedPlaceDetailHttp.tryRead(request, owner, card, providers);
                    assertThat(result.getStatusCode().value()).isEqualTo(404);
                    assertThat(SavedPlaceCardQueryJson.mapper().readTree(result.getBody())
                            .required("code").asString()).isEqualTo("PLACE_CARD_NOT_FOUND");
                }
            }
        }
        verify(reader, never()).detail(any(), any(), anyLong());
        verify(reader, never()).enrichedDetail(any(), any(), anyLong());
        verify(reader, never()).enrichedDetailWithSummaries(any(), any(), anyLong());
    }
    @Test void socialV2DetailUsesItsReaderContractAndRejectsRepeatedHeaders() {
        var providers = readers();
        var youtube = new NeutralSavedPlaceDetail.YoutubeSource(UUID.randomUUID(), "YOUTUBE",
                "https://www.youtube.com/watch?v=Democ1eed20", null, "VIDEO", null);
        var content = new NeutralSavedPlaceDetail.Content(null, null,
                new NeutralSavedPlaceDetail.Sources(1, false, List.of(youtube)), null, null, null);
        when(reader.detail(eq(owner), eq(card), anyLong(), eq(SavedPlaceSourceContract.SOCIAL_V2)))
                .thenReturn(Optional.of(new NeutralSavedPlaceDetail("saved-place-detail.social.v2", "NAVER", content, null)));
        var request = request("saved-place-card-details");
        request.removeHeader("X-PinPop-Enrichment-Projection");
        request.addHeader("X-PinPop-Source-Contract", "social-v2");

        var response = NeutralSavedPlaceDetailHttp.tryRead(request, owner, card, providers);
        assertThat(response.getStatusCode().value()).isEqualTo(200);
        assertThat(response.getHeaders().get("X-PinPop-Source-Contract")).containsExactly("social-v2");
        var body = SavedPlaceCardQueryJson.mapper().readTree(response.getBody());
        assertThat(body.required("schemaVersion").asString()).isEqualTo("saved-place-detail.social.v2");
        assertThat(body.required("detail").required("sources").required("items").get(0).required("platform").asString())
                .isEqualTo("YOUTUBE");

        request.addHeader("X-PinPop-Source-Contract", "tiktok-v1");
        assertThat(NeutralSavedPlaceDetailHttp.tryRead(request, owner, card, providers).getStatusCode().value())
                .isEqualTo(400);
        verify(reader, times(1)).detail(eq(owner), eq(card), anyLong(), eq(SavedPlaceSourceContract.SOCIAL_V2));
    }
    @Test void imageBatchAcceptsOneAndFiftyRejectsZeroAndFiftyOneBeforeQueryAndBoundsActualStream(){
        var legacy=mock(QueryPlaceImagesUseCase.class);var neutral=mock(QueryNeutralPlaceImagesUseCase.class);UUID epoch=UUID.randomUUID();
        when(neutral.query(any(),eq(true))).thenAnswer(c->new QueryNeutralPlaceImagesUseCase.Found(epoch,List.of()));var controller=new PlaceImageBatchController(legacy,neutral);
        var principal=new UsernamePasswordAuthenticationToken(new PlaceImageBatch.Principal(owner),null,List.of());
        for(int count:List.of(0,1,50,51)){
            var ids=java.util.stream.IntStream.range(0,count).mapToObj(i->UUID.randomUUID()).toList();byte[] body=SavedPlaceCardQueryJson.mapper().writeValueAsBytes(Map.of("cardIds",ids));
            var request=imageRequest(body,false);var response=controller.query(request,principal);assertThat(response.getStatusCode().value()).isEqualTo(count==0||count>50?400:200);
        }
        for(boolean lie:List.of(false,true)){
            var request=imageRequest(("{\"cardIds\":[\""+card+"\"]}"+" ".repeat(4096)).getBytes(StandardCharsets.UTF_8),lie);
            assertThat(controller.query(request,principal).getStatusCode().value()).isEqualTo(413);
        }
        verify(neutral,times(2)).query(any(),eq(true));verifyNoInteractions(legacy);
    }
    static MockHttpServletRequest imageRequest(byte[] body,boolean lie){var request=new MockHttpServletRequest(){@Override public long getContentLengthLong(){return lie?0:-1;}};request.setMethod("POST");request.setRequestURI(PlaceImageBatchController.PATH);request.addHeader("Content-Type","application/json");request.addHeader("X-PinPop-Place-Contract","neutral-v2");request.setContent(body);return request;}
    @Test void ownedKakaoDirectIs400ButMissingAndOtherOwnerRemain404(){
        var providers=readers();when(reader.contains(eq(owner),eq(card),anyLong())).thenReturn(false);
        for(var family:List.of("saved-place-cards","saved-place-card-details")){
            when(reader.containsLegacy(eq(owner),eq(card),anyLong())).thenReturn(true);
            assertThat(NeutralSavedPlaceDetailHttp.tryRead(request(family),owner,card,providers).getStatusCode().value()).isEqualTo(400);
            when(reader.containsLegacy(eq(owner),eq(card),anyLong())).thenReturn(false);
            assertThat(NeutralSavedPlaceDetailHttp.tryRead(request(family),owner,card,providers).getStatusCode().value()).isEqualTo(404);
            assertThat(NeutralSavedPlaceDetailHttp.tryRead(request(family),UUID.randomUUID(),card,providers).getStatusCode().value()).isEqualTo(404);
        }
        verify(reader,never()).enrichedDetail(any(),any(),anyLong());verify(reader,never()).detail(any(),any(),anyLong());
    }
}
