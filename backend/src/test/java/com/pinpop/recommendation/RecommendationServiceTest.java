package com.pinpop.recommendation;
import com.pinpop.recommendation.application.port.in.*;
import com.pinpop.recommendation.application.port.out.*;
import com.pinpop.recommendation.application.service.RecommendPlacesService;
import com.pinpop.recommendation.domain.*;
import com.pinpop.recommendation.infrastructure.RecommendationJsonSelection;
import java.time.*;
import java.util.*;
import java.util.function.Supplier;
import org.junit.jupiter.api.*;
import static org.assertj.core.api.Assertions.*;
import static org.mockito.Mockito.*;
import static org.mockito.ArgumentMatchers.*;
class RecommendationServiceTest {
    final UUID owner=UUID.randomUUID();final RecommendationStore store=mock(RecommendationStore.class);
    final RecommendationCalls calls=mock(RecommendationCalls.class);final RecommendationCalls.Session session=mock(RecommendationCalls.Session.class);
    final List<RecommendationStore.Frozen> frozen=new ArrayList<>();
    final RecommendationTransactions tx=new RecommendationTransactions(){public <T>T read(Supplier<T> a){return a.get();}public <T>T write(Supplier<T> a){return a.get();}};
    RecommendPlacesService service;
    Vector768 axis(int index){float[] v=new float[768];v[index]=1;return new Vector768(v);}
    RecommendationUseCase.Request request(String query,RecommendationUseCase.Mode mode){return new RecommendationUseCase.Request(owner,RecommendationUseCase.Scope.ALL_PLACES,mode,query,"","ALL",System.nanoTime()+Duration.ofSeconds(40).toNanos());}
    @BeforeEach void setup(){
        for(int i=0;i<8;i++)frozen.add(new RecommendationStore.Frozen(UUID.randomUUID(),null,"name-"+i,"서울","FOOD","allowed doc-"+i,axis(0)));
        when(store.preference(owner)).thenReturn(new RecommendationStore.Preference("선호",null,null));
        when(store.ready(eq(owner),eq(false),anyString(),anyString(),any(),anyList())).thenReturn(frozen);
        when(calls.open(eq(owner),anyLong())).thenReturn(session);
        when(session.embed(anyList(),any())).thenReturn(new EmbeddingPort.Result(List.of(axis(0),axis(1)),null));
        when(store.rank(eq(frozen),any(),any())).thenReturn(frozen.stream().map(f->new RecommendationStore.Ranked(f.placeId(),1)).toList());
        when(store.accessible(eq(owner),eq(false),anyList(),any(),anyList())).thenAnswer(call->{var m=new HashMap<UUID,UUID>();for(UUID id:call.<List<UUID>>getArgument(2))m.put(id,null);return m;});
        service=new RecommendPlacesService(store,tx,calls,new RecommendationJsonSelection(),new RecommendationSourcePermissions(List.of()),Clock.systemUTC());
    }
    @Test void independentQuestionAndPreferenceOneBatchThenGenerationOneCall(){
        UUID chosen=frozen.get(2).placeId();when(session.generate(anyString(),anyString(),anyString(),anyList(),any())).thenReturn("{\"items\":[{\"placeId\":\""+chosen+"\",\"reason\":\"조용한 분위기\"}]}");
        var result=service.recommend(request("현재 질문",RecommendationUseCase.Mode.PLACE));
        assertThat(result.method()).isEqualTo("AI");assertThat(result.items()).extracting(RecommendationUseCase.Item::placeId).containsExactly(chosen);
        verify(session).embed(eq(List.of("task: search result | query: 현재 질문","task: search result | query: 선호")),any());
        verify(store).preferenceVector(eq(owner),eq("선호"),eq(RecommendationDocument.preferenceHash("선호")),eq(axis(1)));
        verify(session,times(1)).generate(eq("현재 질문"),eq("선호"),eq("PLACE"),anyList(),any());
        verify(store,times(1)).ready(any(),anyBoolean(),anyString(),anyString(),any(),anyList());verify(session).close();
    }
    @Test void cachedPreferenceSkipsEmbeddingAndNormalEmptySelectionIsEmpty(){
        when(store.preference(owner)).thenReturn(new RecommendationStore.Preference("선호",RecommendationDocument.preferenceHash("선호"),axis(1)));
        when(session.generate(anyString(),anyString(),anyString(),anyList(),any())).thenReturn("{\"items\":[]}");
        assertThat(service.recommend(request("",RecommendationUseCase.Mode.COURSE)).status()).isEqualTo("EMPTY");verify(session,never()).embed(anyList(),any());
    }
    @Test void badSelectionOrGenerationFailureUsesFixedFallbackAndAccessOnlyRemovesItems(){
        when(session.generate(anyString(),anyString(),anyString(),anyList(),any())).thenThrow(new IllegalStateException());
        var visible=new HashMap<UUID,UUID>();visible.put(frozen.get(1).placeId(),null);
        when(store.accessible(eq(owner),eq(false),anyList(),any(),anyList())).thenReturn(visible);
        var result=service.recommend(request("카페",RecommendationUseCase.Mode.COURSE));assertThat(result.method()).isEqualTo("SIMILARITY");
        assertThat(result.items()).hasSize(1);assertThat(result.items().getFirst().placeName()).isEqualTo("name-1");assertThat(result.items().getFirst().reason()).isEqualTo("요청·선호와 유사한 장소입니다.");
        verify(store).accessible(eq(owner),eq(false),eq(frozen.subList(0,3).stream().map(RecommendationStore.Frozen::placeId).toList()),any(),anyList());
    }
    @Test void embeddingFailureCannotGenerateAndEmptyQueryAndPreferenceCannotSpend(){
        when(session.embed(anyList(),any())).thenReturn(new EmbeddingPort.Result(List.of(),"TIMEOUT"));
        assertThatThrownBy(()->service.recommend(request("질문",RecommendationUseCase.Mode.PLACE))).isInstanceOf(RecommendationUseCase.Unavailable.class);
        verify(session,never()).generate(anyString(),anyString(),anyString(),anyList(),any());
        reset(calls);when(store.preference(owner)).thenReturn(new RecommendationStore.Preference("",null,null));
        assertThatThrownBy(()->service.recommend(request("",RecommendationUseCase.Mode.PLACE))).isInstanceOf(RecommendationUseCase.Invalid.class);verifyNoInteractions(calls);
    }
    @Test void snapshotPreferenceAndDocumentsSurviveConcurrentMutationWhileStaleCacheWriteIsIgnored(){
        when(session.embed(anyList(),any())).thenAnswer(call->{when(store.preference(owner)).thenReturn(new RecommendationStore.Preference("바뀐 선호",null,null));return new EmbeddingPort.Result(List.of(axis(0),axis(1)),null);});
        when(store.preferenceVector(any(),anyString(),anyString(),any())).thenReturn(false);
        when(session.generate(anyString(),anyString(),anyString(),anyList(),any())).thenReturn("{\"items\":[]}");
        service.recommend(request("질문",RecommendationUseCase.Mode.PLACE));verify(session).generate(eq("질문"),eq("선호"),eq("PLACE"),eq(frozen.stream().map(f->new RecommendationCalls.Candidate(f.placeId(),f.document())).toList()),any());
    }
    @Test void emptyPreparedPoolDoesNotEnterPaidOrProviderOrchestration(){
        when(store.ready(eq(owner),eq(false),anyString(),anyString(),any(),anyList())).thenReturn(List.of());
        assertThat(service.recommend(request("카페",RecommendationUseCase.Mode.PLACE)).status()).isEqualTo("EMPTY");verifyNoInteractions(calls,session);
    }
    @Test void newlySavedPublicPlaceDoesNotGainCardInCurrentResponse(){
        var chosen=frozen.getFirst();var currentCard=UUID.randomUUID();
        when(session.generate(anyString(),anyString(),anyString(),anyList(),any())).thenReturn("{\"items\":[{\"placeId\":\""+chosen.placeId()+"\",\"reason\":\"분위기\"}]}");
        when(store.accessible(eq(owner),eq(false),anyList(),any(),anyList())).thenReturn(Map.of(chosen.placeId(),currentCard));
        var result=service.recommend(request("질문",RecommendationUseCase.Mode.PLACE));
        assertThat(result.items()).hasSize(1);assertThat(result.items().getFirst().cardId()).isNull();
    }
    @Test void removedAndResavedCardCannotReplaceSnapshotCardInEitherScope(){
        var original=frozen.getFirst();var oldCard=UUID.randomUUID();var newCard=UUID.randomUUID();
        frozen.set(0,new RecommendationStore.Frozen(original.placeId(),oldCard,original.name(),original.address(),original.category(),original.document(),original.vector()));
        when(store.ready(eq(owner),anyBoolean(),anyString(),anyString(),any(),anyList())).thenReturn(frozen);
        when(store.accessible(eq(owner),anyBoolean(),anyList(),any(),anyList())).thenReturn(Map.of(original.placeId(),newCard));
        when(session.generate(anyString(),anyString(),anyString(),anyList(),any())).thenReturn("{\"items\":[{\"placeId\":\""+original.placeId()+"\",\"reason\":\"분위기\"}]}");
        var all=service.recommend(request("질문",RecommendationUseCase.Mode.PLACE));
        assertThat(all.items()).hasSize(1);assertThat(all.items().getFirst().cardId()).isNull();
        var mine=service.recommend(new RecommendationUseCase.Request(owner,RecommendationUseCase.Scope.MY_PLACES,RecommendationUseCase.Mode.PLACE,"질문","","ALL",System.nanoTime()+Duration.ofSeconds(40).toNanos()));
        assertThat(mine.status()).isEqualTo("EMPTY");
    }
    @Test void sourcePermissionsActivateAtRequestTimeAndExpireWithoutRestart(){
        Instant from=Instant.parse("2026-10-25T00:00:00Z"),until=from.plusSeconds(60);
        var configured=new RecommendationSourcePermissions(List.of(new RecommendationSourcePermissions.Permission("TAVILY_WEB","p","a".repeat(64),from,until)));
        when(session.generate(anyString(),anyString(),anyString(),anyList(),any())).thenReturn("{\"items\":[]}");
        for(Instant now:List.of(from.minusSeconds(1),from,until)){
            clearInvocations(store);
            new RecommendPlacesService(store,tx,calls,new RecommendationJsonSelection(),configured,Clock.fixed(now,ZoneOffset.UTC)).recommend(request("질문",RecommendationUseCase.Mode.PLACE));
            var expected=now.equals(from)?List.of(new RecommendationDocument.SourcePermission("TAVILY_WEB","p","a".repeat(64),until)):List.<RecommendationDocument.SourcePermission>of();
            verify(store).ready(eq(owner),eq(false),anyString(),anyString(),eq(now),eq(expected));
        }
    }
    @Test void invalidModelShapesRejectWholeOutput(){
        var selection=new RecommendationJsonSelection();var id=frozen.getFirst().placeId();var ids=List.of(id);
        for(String json:List.of("{\"items\":[{\"placeId\":\""+UUID.randomUUID()+"\",\"reason\":\"x\"}]}","{\"items\":[{\"placeId\":\""+id+"\",\"reason\":\"\"}]}","{\"items\":[{\"placeId\":\""+id+"\",\"reason\":\"x\"},{\"placeId\":\""+id+"\",\"reason\":\"x\"}]}","{\"items\":[]}{}"))assertThatThrownBy(()->selection.parse(json,ids,5)).isInstanceOf(RuntimeException.class);
    }
}
