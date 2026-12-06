package com.pinpop.savedplacecard.recommendation;

import com.pinpop.recommendation.application.port.in.*;
import com.pinpop.savedplacecard.application.port.in.recommendation.ReadDayRecommendationPlacesUseCase;
import com.pinpop.savedplacecard.bootstrap.recommendation.DayRecommendationSourceAdapter;
import java.time.*;
import java.util.*;
import org.junit.jupiter.api.Test;
import org.springframework.transaction.support.TransactionTemplate;
import static org.assertj.core.api.Assertions.*;
import static org.mockito.Mockito.*;
import static org.mockito.ArgumentMatchers.*;

class DayRecommendationSourceAdapterTest {
    @Test void anExternalSearchSavedBadgeIsRecheckedAsAnOwnedActiveCardAndRemovedWithoutRegeneration(){
        UUID owner=UUID.randomUUID(),epoch=UUID.randomUUID(),card=UUID.randomUUID(),publicId=UUID.randomUUID(),searchId=UUID.randomUUID();
        var source=mock(ReadDayRecommendationPlacesUseCase.class);
        when(source.freeze(eq(owner),eq(true),anyLong())).thenReturn(new ReadDayRecommendationPlacesUseCase.Snapshot(epoch,List.of()));
        when(source.accessible(eq(owner),any(),anyList(),anyLong())).thenReturn(new ReadDayRecommendationPlacesUseCase.Access(true,Set.of()));
        var tx=mock(TransactionTemplate.class);
        when(tx.execute(any())).thenAnswer(invocation->((org.springframework.transaction.support.TransactionCallback<?>)invocation.getArgument(0)).doInTransaction(mock(org.springframework.transaction.TransactionStatus.class)));
        var item=new DayRecommendationUseCase.Item("external-1","NAVER",card,publicId,"샘플카페","서울 중구","CAFE",null,"요청한 카페","UNCONFIRMED",Map.of(),searchId);
        var result=new DayRecommendationUseCase.Result("pinpop-day-recommendation.v1",epoch,"READY","PLACE",RecommendationUseCase.Scope.ALL_PLACES,List.of(item),null,List.of(),List.of(new DayRecommendationUseCase.SearchContext(searchId,"inventory",Instant.now().plusSeconds(60),epoch)));
        var pending=mock(PrepareDayRecommendationUseCase.Pending.class);when(pending.complete()).thenReturn(new PrepareDayRecommendationUseCase.Completed(result,Map.of()));
        var core=mock(PrepareDayRecommendationUseCase.class);when(core.prepare(any(),any())).thenReturn(pending);
        var adapter=new DayRecommendationSourceAdapter(core,source,null,new RecommendationSourcePermissions(List.of()),tx);
        var request=new DayRecommendationUseCase.Request(owner,RecommendationUseCase.Scope.ALL_PLACES,"카페","서울 중구",null,null,null,false,"AUTO",List.of(),List.of(),Long.MAX_VALUE);
        var removed=adapter.recommend(request);
        assertThat(removed.status()).isEqualTo("NEEDS_INPUT");assertThat(removed.items()).isEmpty();
        verify(source).accessible(eq(owner),any(),eq(List.of("card:"+card)),anyLong());verify(pending,times(1)).complete();
        when(source.accessible(eq(owner),any(),anyList(),anyLong())).thenReturn(new ReadDayRecommendationPlacesUseCase.Access(true,Set.of("card:"+card)));
        assertThat(adapter.recommend(request).status()).isEqualTo("READY");
    }
    @Test void durableDocumentAccessUsesItsPreparedProofWhileAnEpochChangeRemovesTheResult(){
        UUID owner=UUID.randomUUID(),epoch=UUID.randomUUID(),publicId=UUID.randomUUID(),document=UUID.randomUUID();
        var source=mock(ReadDayRecommendationPlacesUseCase.class);when(source.freeze(eq(owner),eq(true),anyLong())).thenReturn(new ReadDayRecommendationPlacesUseCase.Snapshot(epoch,List.of()));
        when(source.accessible(eq(owner),any(),anyList(),anyLong())).thenReturn(new ReadDayRecommendationPlacesUseCase.Access(true,Set.of()));
        var tx=mock(TransactionTemplate.class);when(tx.execute(any())).thenAnswer(invocation->((org.springframework.transaction.support.TransactionCallback<?>)invocation.getArgument(0)).doInTransaction(mock(org.springframework.transaction.TransactionStatus.class)));
        var item=new DayRecommendationUseCase.Item("p1","PUBLIC_DB",null,publicId,"독립 책방","서울 성동구","OTHER",null,"서점","UNCONFIRMED",null,null);
        var result=new DayRecommendationUseCase.Result("pinpop-day-recommendation.v1",epoch,"READY","PLACE",RecommendationUseCase.Scope.ALL_PLACES,List.of(item),null,List.of(),List.of());
        UUID unusedDocument=UUID.randomUUID();
        var completed=new PrepareDayRecommendationUseCase.Completed(result,Map.of("p1",document,"removed",unusedDocument),Set.of("p1"));
        var core=mock(PrepareDayRecommendationUseCase.class);when(core.prepare(any(),any())).thenReturn(()->completed);
        var shared=mock(com.pinpop.placeenrichment.application.port.in.recommendation.SharedRecommendationUseCase.class);when(shared.enabled()).thenReturn(true);when(shared.beginRead()).thenReturn(()->{});
        var proof=new com.pinpop.placeenrichment.application.port.in.recommendation.SharedRecommendationUseCase.Proof(document,UUID.randomUUID(),null,List.of());
        var unusedProof=new com.pinpop.placeenrichment.application.port.in.recommendation.SharedRecommendationUseCase.Proof(unusedDocument,UUID.randomUUID(),null,List.of());
        when(shared.eligible(eq(Optional.empty()))).thenReturn(Map.of(document,proof,unusedDocument,unusedProof));
        when(shared.accessible(eq(List.of(proof)))).thenReturn(Set.of(document));
        var adapter=new DayRecommendationSourceAdapter(core,source,shared,new RecommendationSourcePermissions(List.of()),tx);
        var request=new DayRecommendationUseCase.Request(owner,RecommendationUseCase.Scope.ALL_PLACES,"서점","서울 성동구",null,null,null,false,"AUTO",List.of(),List.of(),Long.MAX_VALUE);
        assertThat(adapter.recommend(request).status()).isEqualTo("READY");
        verify(shared).accessible(List.of(proof));
        when(shared.accessible(any())).thenReturn(Set.of());assertThat(adapter.recommend(request).items()).isEmpty();
        when(shared.accessible(any())).thenReturn(Set.of(document));when(source.accessible(eq(owner),any(),anyList(),anyLong())).thenReturn(new ReadDayRecommendationPlacesUseCase.Access(false,Set.of()));
        assertThat(adapter.recommend(request).items()).isEmpty();
    }
}
