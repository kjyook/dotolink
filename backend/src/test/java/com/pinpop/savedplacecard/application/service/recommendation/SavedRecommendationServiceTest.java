package com.pinpop.savedplacecard.application.service.recommendation;
import com.pinpop.savedplacecard.application.port.out.recommendation.*;
import com.pinpop.savedplacecard.application.port.out.neutral.NeutralPlaceTransactions;
import com.pinpop.placeenrichment.application.port.in.recommendation.PrepareRecommendationInputUseCase;
import java.time.Instant;
import java.util.*;
import java.util.function.Supplier;
import org.junit.jupiter.api.*;
import static org.mockito.Mockito.*;
import static org.mockito.ArgumentMatchers.*;
import static org.assertj.core.api.Assertions.*;
class SavedRecommendationServiceTest {
    final RecommendationAssociations associations=mock(RecommendationAssociations.class);
    final PrepareRecommendationInputUseCase prepare=mock(PrepareRecommendationInputUseCase.class);
    final SavedRecommendationProjection projection=mock(SavedRecommendationProjection.class);
    final UUID owner=UUID.randomUUID(),card=UUID.randomUUID(),epoch=UUID.randomUUID(),binding=UUID.randomUUID(),publicId=UUID.randomUUID();
    final NeutralPlaceTransactions tx=new NeutralPlaceTransactions(){public <T>T read(long d,Supplier<T> a){return a.get();}public <T>T write(long d,Supplier<T> a){return a.get();}};
    final SavedRecommendationService service=new SavedRecommendationService(associations,prepare,projection,tx);
    PrepareRecommendationInputUseCase.Prepared input(){return input(Instant.now());}
    PrepareRecommendationInputUseCase.Prepared input(Instant at){return new PrepareRecommendationInputUseCase.Prepared(publicId,owner,binding,UUID.randomUUID(),at,"식당","서울","FOOD","허용 보강 A",List.of("조용함"),"READY",UUID.randomUUID(),List.of(new PrepareRecommendationInputUseCase.Permission("NAVER_PUBLIC_HTML","approved","a".repeat(64),Instant.now().plusSeconds(1000))),Instant.now().plusSeconds(900));}
    SavedRecommendationProjection.Payload payload(PrepareRecommendationInputUseCase.Prepared p){return new SavedRecommendationProjection.Payload(p.publicPlaceId(),p.observationId(),p.observedAt(),p.name(),p.address(),p.category(),p.description(),p.keywords(),p.status(),p.resultId(),p.permissions().stream().map(v->new SavedRecommendationProjection.Permission(v.source(),v.profileId(),v.revision(),v.validUntil(),v.fields()==null?null:new SavedRecommendationProjection.FieldUse(v.fields().description(),v.fields().keywords()))).toList(),p.permittedUntil());}
    RecommendationAssociations.Association association(String origin){return new RecommendationAssociations.Association(card,owner,epoch,"NAVER".equals(origin)?binding:null,publicId,origin);}
    @BeforeEach void setup(){when(projection.current(any())).thenReturn(Optional.empty());when(projection.accept(any(),any(),any(),any())).thenReturn(new SavedRecommendationProjection.Update(publicId,"hash","document",true,true));}
    @Test void directCardWithoutEnrichmentIsSavedButNeverPreparedOrProjectedAutomaticallyOrManually(){
        when(associations.card(owner,card)).thenReturn(Optional.of(association("USER_CONFIRMED")));when(associations.page(null,20)).thenReturn(List.of(association("USER_CONFIRMED")));
        service.refresh(owner,card);assertThat(service.run(20,null).missing()).isEqualTo(1);
        verifyNoInteractions(prepare);verify(projection,never()).accept(any(),any(),any(),any());
        verify(projection).embed(List.of(),true);verify(projection).embed(List.of(),false);
    }
    @Test void waitingBUsesOnlyRetainedReadyAAndLinksTheNewOwnersCard(){
        var a=input();var selected=new SavedRecommendationProjection.Current(publicId,payload(a),"hash",true);
        when(associations.card(owner,card)).thenReturn(Optional.of(association("NAVER")));
        when(projection.current(publicId)).thenReturn(Optional.of(selected));
        when(prepare.prepare(any())).thenReturn(new PrepareRecommendationInputUseCase.Result(PrepareRecommendationInputUseCase.State.WAITING,null));
        when(prepare.retained(any())).thenReturn(new PrepareRecommendationInputUseCase.Result(PrepareRecommendationInputUseCase.State.READY,a));
        service.refresh(owner,card);verify(projection).accept(eq(owner),eq(card),eq(payload(a)),isNull());verify(projection,never()).invalidate(any());
    }
    @Test void invalidityOfExactCurrentSelectionIsRequiredForOlderReplacement(){
        var older=input();var selected=new SavedRecommendationProjection.Current(publicId,payload(input()),"selected-hash",true);
        when(associations.card(owner,card)).thenReturn(Optional.of(association("NAVER")));when(projection.current(publicId)).thenReturn(Optional.of(selected));
        when(prepare.prepare(any())).thenReturn(new PrepareRecommendationInputUseCase.Result(PrepareRecommendationInputUseCase.State.READY,older));
        when(prepare.retained(any())).thenReturn(new PrepareRecommendationInputUseCase.Result(PrepareRecommendationInputUseCase.State.INELIGIBLE,null));
        service.refresh(owner,card);verify(projection).accept(owner,card,payload(older),selected);
    }
    @Test void filteredCurrentWinsOverOlderOriginalAndPublicRepairUsesTheSameExpectedCurrent(){
        var older=input(Instant.parse("2026-10-25T00:00:00Z"));var newer=input(older.observedAt().plusSeconds(30));var current=new SavedRecommendationProjection.Current(publicId,payload(newer),"old-hash",false);
        when(associations.card(owner,card)).thenReturn(Optional.of(association("NAVER")));when(projection.current(publicId)).thenReturn(Optional.of(current));
        when(prepare.prepare(any())).thenReturn(new PrepareRecommendationInputUseCase.Result(PrepareRecommendationInputUseCase.State.READY,older));
        when(prepare.retained(any())).thenReturn(new PrepareRecommendationInputUseCase.Result(PrepareRecommendationInputUseCase.State.READY,newer,false));
        service.refresh(owner,card);verify(projection).accept(owner,card,payload(newer),current);
        when(projection.publicRepairs(null,20)).thenReturn(List.of(current));service.run(20,"p:");
        verify(projection).accept(null,null,payload(newer),current);
    }
    @Test void retainedPublicProjectionWithoutCardsIsRejudgedAndOneBatchRepairsIt(){
        var p=input();var selected=new SavedRecommendationProjection.Current(publicId,payload(p),"hash",false);
        when(projection.publicRepairs(null,20)).thenReturn(List.of(selected));when(prepare.retained(any())).thenReturn(new PrepareRecommendationInputUseCase.Result(PrepareRecommendationInputUseCase.State.READY,p));
        when(projection.embed(anyList(),eq(false))).thenReturn(1);
        var page=service.run(20,"p:");assertThat(page.processed()).isEqualTo(1);assertThat(page.failed()).isZero();assertThat(page.cursor()).isNull();
        verify(projection).accept(isNull(),isNull(),eq(payload(p)),isNull());verify(projection,times(1)).embed(anyList(),eq(false));verifyNoInteractions(associations);
    }
    @Test void configuredLimitAndCursorReachBothKeysetSources(){
        UUID after=UUID.randomUUID();
        when(associations.page(after,1)).thenReturn(List.of(association("USER_CONFIRMED")));
        var associationsPage=service.run(1,"a:"+after);
        assertThat(associationsPage.cursor()).isEqualTo("a:"+card);assertThat(associationsPage.missing()).isEqualTo(1);
        var p=input();var selected=new SavedRecommendationProjection.Current(publicId,payload(p),"hash",false);
        when(projection.publicRepairs(after,1)).thenReturn(List.of(selected));
        when(prepare.retained(any())).thenReturn(new PrepareRecommendationInputUseCase.Result(PrepareRecommendationInputUseCase.State.READY,p));
        when(projection.embed(anyList(),eq(false))).thenReturn(1);
        var publicPage=service.run(1,"p:"+after);
        assertThat(publicPage.cursor()).isEqualTo("p:"+publicId);assertThat(publicPage.processed()).isEqualTo(1);assertThat(publicPage.failed()).isZero();
        verify(associations).page(after,1);verify(projection).publicRepairs(after,1);
    }
    @Test void invalidLimitCannotReadOrEmbed(){
        for(int limit:List.of(0,21))assertThatThrownBy(()->service.run(limit,null)).isInstanceOf(IllegalArgumentException.class);
        verifyNoInteractions(associations,prepare,projection);
    }
    @Test void revokedPublicProfileIsInvalidatedAndUnavailablePreparationCannotInvalidateIt(){
        var selected=new SavedRecommendationProjection.Current(publicId,payload(input()),"hash",true);when(projection.publicRepairs(null,20)).thenReturn(List.of(selected));
        when(prepare.retained(any())).thenReturn(new PrepareRecommendationInputUseCase.Result(PrepareRecommendationInputUseCase.State.UNAVAILABLE,null));
        assertThat(service.run(20,"p:").failed()).isEqualTo(1);verify(projection,never()).invalidate(any());
        when(prepare.retained(any())).thenReturn(new PrepareRecommendationInputUseCase.Result(PrepareRecommendationInputUseCase.State.INELIGIBLE,null));
        assertThat(service.run(20,"p:").missing()).isEqualTo(1);verify(projection).invalidate(selected);
    }
}
