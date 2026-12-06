package com.pinpop.placeenrichment.application.service.consumer;

import com.pinpop.placeenrichment.application.port.in.recommendation.PrepareRecommendationInputUseCase;
import com.pinpop.placeenrichment.application.service.recommendation.RefreshEnrichmentRecommendation;
import com.pinpop.recommendation.application.port.in.*;
import java.time.Instant;
import java.util.*;
import org.junit.jupiter.api.Test;
import static org.assertj.core.api.Assertions.*;
import static org.mockito.Mockito.*;
import static org.mockito.ArgumentMatchers.*;

class RecommendationCompletionTest {
    @Test void terminalHandoffChoosesFilteredNewerInputAndKeepsFieldProofAndExpectedCurrent(){
        var f=new NeutralRuntimeFixture();var preparation=mock(PrepareRecommendationInputUseCase.class);var places=mock(MaintainRecommendationPlacesUseCase.class);var embedding=mock(EmbedRecommendationPlacesUseCase.class);
        UUID id=UUID.randomUUID(),observation=UUID.randomUUID();Instant at=NeutralRuntimeFixture.NOW;
        var pin=new PrepareRecommendationInputUseCase.Permission("NAVER_PUBLIC_HTML","p","a".repeat(64),at.plusSeconds(1000),new PrepareRecommendationInputUseCase.FieldUse(true,List.of("키워드")));
        var old=new PrepareRecommendationInputUseCase.Prepared(id,null,null,UUID.randomUUID(),at.minusSeconds(60),"식당","서울","FOOD","이전 A",List.of("키워드"),"READY",UUID.randomUUID(),List.of(pin),pin.validUntil());
        var filtered=new PrepareRecommendationInputUseCase.Prepared(id,null,null,observation,at.minusSeconds(30),"식당","서울","FOOD","허용 B",List.of("키워드"),"READY",UUID.randomUUID(),List.of(pin),pin.validUntil());
        var input=new MaintainRecommendationPlacesUseCase.Input("NAVER",id,null,null,null,"식당","서울","FOOD","원래 B",List.of("키워드"),filtered.observedAt(),observation,"READY",filtered.resultId(),
            List.of(new MaintainRecommendationPlacesUseCase.Permission(pin.source(),pin.profileId(),pin.revision(),pin.validUntil(),new MaintainRecommendationPlacesUseCase.FieldUse(true,List.of("키워드")))),pin.validUntil());
        when(preparation.prepare(any())).thenReturn(new PrepareRecommendationInputUseCase.Result(PrepareRecommendationInputUseCase.State.READY,old));
        when(preparation.retained(any())).thenAnswer(call->{var p=call.<PrepareRecommendationInputUseCase.Prepared>getArgument(0);assertThat(p.permissions().getFirst().fields()).isEqualTo(pin.fields());return new PrepareRecommendationInputUseCase.Result(PrepareRecommendationInputUseCase.State.READY,filtered,false);});
        when(places.current(id)).thenReturn(Optional.of(new MaintainRecommendationPlacesUseCase.Current(id,input,"b".repeat(64),false)));
        var update=new MaintainRecommendationPlacesUseCase.Update(id,"c".repeat(64),"document",true,true);when(places.accept(any(),any())).thenAnswer(call->{
            var chosen=call.<MaintainRecommendationPlacesUseCase.Input>getArgument(0);assertThat(chosen.description()).isEqualTo("허용 B");assertThat(chosen.observationId()).isEqualTo(observation);
            assertThat(chosen.permissions().getFirst().fields().keywords()).containsExactly("키워드");
            assertThat(call.<MaintainRecommendationPlacesUseCase.ExpectedCurrent>getArgument(1)).isEqualTo(new MaintainRecommendationPlacesUseCase.ExpectedCurrent(input.observedAt(),observation,"b".repeat(64),true));return update;
        });
        new RefreshEnrichmentRecommendation(preparation,places,embedding).refresh(f.job(com.pinpop.placeenrichment.domain.persistence.NeutralEnrichmentResult.Status.READY,null,List.of()));
        verify(places).accept(any(),any());verify(places,never()).invalidate(any(),any());verify(embedding).afterCommit(List.of(update));
    }
}
