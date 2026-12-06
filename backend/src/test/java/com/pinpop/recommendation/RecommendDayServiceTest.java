package com.pinpop.recommendation;

import com.pinpop.recommendation.application.port.in.*;
import com.pinpop.recommendation.application.port.out.*;
import com.pinpop.recommendation.application.service.RecommendDayService;
import com.pinpop.recommendation.domain.Vector768;
import java.text.Normalizer;
import java.time.*;
import java.util.*;
import java.util.function.BiFunction;
import java.util.function.Function;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;
import static com.pinpop.recommendation.application.port.in.DayRecommendationUseCase.*;
import static com.pinpop.recommendation.application.port.in.PrepareDayRecommendationUseCase.*;
import static com.pinpop.recommendation.application.port.out.DayRecommendationCalls.*;
import static org.assertj.core.api.Assertions.*;
import static org.mockito.Mockito.*;
import static org.mockito.ArgumentMatchers.*;

class RecommendDayServiceTest {
    private static final UUID OWNER=UUID.randomUUID(),EPOCH=UUID.randomUUID();
    private static final Vector768 VECTOR=new Vector768(vector());
    private static float[] vector(){var v=new float[768];v[0]=1;return v;}
    private static final RecommendationTransactions TX=new RecommendationTransactions(){public <T>T read(java.util.function.Supplier<T> a){return a.get();}public <T>T write(java.util.function.Supplier<T> a){return a.get();}};
    private static Role food(){return new Role("식사","식당","FOOD");}private static Role books(){return new Role("서점","서점","OTHER");}private static Role walk(){return new Role("산책","산책","OTHER");}
    private static final class Fixture {
        final RecommendationStore store=mock(RecommendationStore.class);final Stub calls=new Stub();final List<Basic> basics=new ArrayList<>();final List<RecommendationStore.Frozen> vectors=new ArrayList<>();
        Fixture(){when(store.preference(OWNER)).thenReturn(new RecommendationStore.Preference("",null,null));
            when(store.ready(any(),anyBoolean(),anyString(),anyString(),any(),anyList(),anySet())).thenAnswer(i->List.copyOf(vectors));
            when(store.accessible(any(),anyBoolean(),anyList(),any(),anyList(),anySet())).thenAnswer(i->{List<UUID> ids=i.getArgument(2);var result=new HashMap<UUID,UUID>();for(var v:vectors)if(ids.contains(v.placeId()))result.put(v.placeId(),v.cardId());return result;});
            when(store.rank(anyList(),any(),any())).thenAnswer(i->{List<RecommendationStore.Frozen> all=i.getArgument(0);return all.stream().map(v->new RecommendationStore.Ranked(v.placeId(),1)).toList();});}
        Basic add(String name,String category,String description,boolean vector){return add(name,category,description,vector,"서울 성동구 성수동");}
        Basic add(String name,String category,String description,boolean vector,String address){var card=UUID.randomUUID();var publicId=UUID.randomUUID();
            var basic=new Basic(card,publicId,name,address,category,null,null);basics.add(basic);
            if(vector)vectors.add(new RecommendationStore.Frozen(UUID.randomUUID(),card,name,basic.address(),category,"title: "+name+" | text: "+category+" 서울 성동구 / "+description,VECTOR,Instant.MAX,publicId));return basic;}
        Request request(RecommendationUseCase.Scope scope,boolean external,List<Confirmed> confirmed,List<SearchContext> contexts){return new Request(OWNER,scope,"성수 점심과 책방 산책 하루 일정","서울 성동구",null,null,null,external,"AUTO",confirmed,contexts,System.nanoTime()+75_000_000_000L);}
        Completed run(Request request){return new RecommendDayService(store,TX,calls,Clock.systemUTC()).prepare(request,new Input(EPOCH,basics,new RecommendationSourcePermissions(List.of()))).complete();}
        Completed run(){return run(request(RecommendationUseCase.Scope.MY_PLACES,false,List.of(),List.of()));}
    }
    private static final class Stub implements DayRecommendationCalls,DayRecommendationCalls.Session {
        Interpretation interpretation=new Interpretation("DAY_ITINERARY","서울 성동구",LocalTime.of(10,0),LocalTime.of(18,0),List.of(),List.of(food(),books(),walk()));
        final List<String> searches=new ArrayList<>();final List<List<String>> embeddings=new ArrayList<>();final List<Generation> generations=new ArrayList<>();
        Function<String,Search> searching=q->new Search(List.of(),null);Function<Generation,List<Selection>> selecting=Stub::selection;
        boolean closed,denied,interpretationFailure;int opened,restores;
        BiFunction<Confirmation,Context,Search> restoring=(place,context)->{throw new IllegalStateException("invalid selection proof");};
        public Session open(UUID owner,UUID epoch,long deadline){opened++;return this;}
        public Interpretation interpret(String query,String preference){if(interpretationFailure)throw new RecommendationUseCase.Unavailable();return interpretation;}
        public EmbeddingPort.Result embed(List<String> inputs){embeddings.add(inputs);return new EmbeddingPort.Result(inputs.stream().map(v->VECTOR).toList(),null);}
        public Search search(String query){searches.add(query);return searching.apply(query);}
        public Search restore(Confirmation place,Context context){restores++;return restoring.apply(place,context);}
        public List<Selection> generate(Generation input){generations.add(input);return selecting.apply(input);}
        public boolean accessible(Context context){return !denied;}
        public void close(){closed=true;}
        private static List<Selection> selection(Generation input){var ids=new LinkedHashSet<>(input.requiredIds());input.roles().values().forEach(list->{if(!list.isEmpty())ids.add(list.getFirst());});
            if(ids.isEmpty())ids.add(input.candidates().getFirst().candidateId());var out=new ArrayList<Selection>();
            for(var id:ids)out.add(new Selection(id,"요청한 활동에 맞는 장소입니다.",LocalTime.of(10+out.size(),0),30));return out;}
    }
    @Test void completeRoleCoverageDistinguishesBookshopAndWalkWithinOtherWithNoExternalCalls(){
        var f=new Fixture();f.add("점심 식당","FOOD","식사",true);f.add("독립 책방","OTHER","서점 책 읽기",true);f.add("산책 공원","OTHER","산책 숲길",true);
        var result=f.run().result();assertThat(result.status()).isEqualTo("READY");assertThat(result.items()).hasSize(3);assertThat(result.timetable().stops()).extracting(Stop::travelMinutesToNext).containsExactly(15,15,0);
        assertThat(f.calls.searches).isEmpty();assertThat(f.calls.embeddings).singleElement().satisfies(v->assertThat(v).hasSize(1));
        var input=f.calls.generations.getFirst();assertThat(input.roles().get("서점")).doesNotContainAnyElementsOf(input.roles().get("산책"));
        assertThat(f.calls.opened).isEqualTo(1);assertThat(f.calls.closed).isTrue();
    }
    @Test void myPlacesNeedsConsentBeforeAnyLocalSearch(){
        var f=new Fixture();f.add("점심 식당","FOOD","식사",true);f.add("독립 책방","OTHER","서점",true);
        var result=f.run().result();assertThat(result.status()).isEqualTo("NEEDS_INPUT");assertThat(result.issues()).extracting(Issue::code).contains("SCOPE_CONFIRMATION_REQUIRED");
        assertThat(f.calls.searches).isEmpty();assertThat(f.calls.generations).isEmpty();
    }
    @Test void allPlacesOnlySearchesTheMissingRoleAndNeverRequiresAnExternalEmbedding(){
        var f=new Fixture();f.add("점심 식당","FOOD","식사",true);f.add("독립 책방","OTHER","서점",true);
        f.calls.searching=q->external("성수 산책 공원","OTHER");
        var result=f.run(f.request(RecommendationUseCase.Scope.ALL_PLACES,false,List.of(),List.of())).result();
        assertThat(result.status()).isEqualTo("READY");assertThat(f.calls.searches).singleElement().asString().contains("산책");
        assertThat(result.items()).extracting(Item::source).contains("NAVER");assertThat(result.searchContexts()).hasSize(1);assertThat(f.calls.embeddings.getFirst()).hasSize(1);
    }

    @ParameterizedTest
    @ValueSource(strings = {"", "부산 서면", "부산광역시 서면", "부산진구 서면", "부산 부산진구 서면", "부산광역시\u00A0부산진구 서면"})
    void seomyeonLocalBranchesCoverTheMissingDayActivity(String requestedRegion) {
        var f = seomyeonDay();
        var first = localCandidate("샘플야구 서면점", "부산광역시 부산진구 중앙대로 10", "스포츠시설>스크린야구장");
        var second = localCandidate("샘플파크 부산서면점", "부산 부산진구 신천대로 10", "스포츠시설>스크린야구장");
        var normalizedBranch = Normalizer.normalize("서면점", Normalizer.Form.NFD);
        var third = localCandidate("샘플센터\u00A0" + normalizedBranch, "부산광역시\u00A0부산진구   서전로 10", "스포츠시설>스크린야구장");
        f.calls.searching = query -> localSearch(first, second, third);

        var result = f.run(seomyeonRequest(requestedRegion, RecommendationUseCase.Scope.ALL_PLACES, List.of(), List.of())).result();

        String searchRegion = requestedRegion.isEmpty() ? "서면" : requestedRegion;
        assertThat(f.calls.searches).containsExactly(searchRegion + " 스크린야구");
        var generation = f.calls.generations.getFirst();
        var activityIds = generation.roles().get("스크린야구");
        assertThat(generation.candidates().stream().filter(p -> activityIds.contains(p.candidateId())))
                .extracting(ModelCandidate::name).containsExactly(first.name(), second.name(), third.name());
        assertThat(result.status()).isEqualTo("READY");
        assertThat(result.issues()).isEmpty();
        assertThat(result.items()).extracting(Item::name).containsExactly("샘플 식당", first.name(), "샘플 카페");
        assertThat(result.timetable().stops()).extracting(Stop::candidateId)
                .containsExactlyElementsOf(result.items().stream().map(Item::candidateId).toList());
    }

    @Test void validSeomyeonSelectionProofPreservesTheConfirmedBranchOnFollowUp() {
        var f = seomyeonDay();
        var branch = localCandidate("샘플야구 서면점", "부산 부산진구 중앙대로 10", "스포츠시설>스크린야구장");
        var search = localSearch(branch);
        f.calls.searching = query -> search;
        var first = f.run(seomyeonRequest("", RecommendationUseCase.Scope.ALL_PLACES, List.of(), List.of())).result();
        var contexts = first.searchContexts();
        var confirmation = new Confirmed("NAVER", null, null, search.context().searchId(), branch.candidateId(), null);
        var followUp = seomyeonRequest("", RecommendationUseCase.Scope.ALL_PLACES, List.of(confirmation), contexts);

        assertThatThrownBy(() -> f.run(followUp)).isInstanceOf(RecommendationUseCase.Invalid.class);
        f.calls.restoring = (place, context) -> {
            assertThat(place.candidateId()).isEqualTo(branch.candidateId());
            assertThat(context).isEqualTo(search.context());
            return search;
        };
        var result = f.run(followUp).result();

        assertThat(result.status()).isEqualTo("READY");
        assertThat(result.issues()).isEmpty();
        assertThat(result.items()).extracting(Item::candidateId).contains(branch.candidateId());
        assertThat(f.calls.searches).containsExactly("서면 스크린야구");
        assertThat(f.calls.restores).isEqualTo(2);
    }

    @Test void unsupportedBranchesAndUnrelatedPlacesStillLeaveTheDayPartial() {
        var f = seomyeonDay();
        var search = localSearch(
                localCandidate("샘플야구 서면점", "부산광역시 동래구 중앙대로 10", "스포츠시설>스크린야구장"),
                localCandidate("샘플야구 양정점", "부산광역시 부산진구 중앙대로 20", "스포츠시설>스크린야구장"),
                localCandidate("샘플야구서면점", "부산광역시 부산진구 중앙대로 30", "스포츠시설>스크린야구장"),
                localCandidate("샘플솔루션 서면점", "부산광역시 부산진구 중앙대로 40", "소프트웨어개발"));
        f.calls.searching = query -> search;

        var result = f.run(seomyeonRequest("", RecommendationUseCase.Scope.ALL_PLACES, List.of(), List.of())).result();

        assertThat(f.calls.searches).containsExactly("서면 스크린야구");
        assertThat(f.calls.generations.getFirst().roles().get("스크린야구")).isEmpty();
        assertThat(result.status()).isEqualTo("PARTIAL");
        assertThat(result.items()).extracting(Item::name).containsExactly("샘플 식당", "샘플 카페");
        assertThat(result.issues()).extracting(Issue::message).contains("스크린야구 활동에 맞는 장소가 부족합니다.");
    }

    @Test void theSeomyeonFallbackStaysWithinTheExternalDayActivityScope() {
        var f = seomyeonDay();
        var branch = localCandidate("샘플야구 서면점", "부산광역시 부산진구 중앙대로 10", "스포츠시설>스크린야구장");
        f.calls.searching = query -> localSearch(branch);

        var ownedOnly = f.run(seomyeonRequest("", RecommendationUseCase.Scope.MY_PLACES, List.of(), List.of())).result();
        assertThat(ownedOnly.status()).isEqualTo("NEEDS_INPUT");
        assertThat(ownedOnly.issues()).extracting(Issue::code).contains("SCOPE_CONFIRMATION_REQUIRED");
        assertThat(f.calls.searches).isEmpty();

        var elsewhere = f.run(seomyeonRequest("강원 춘천시 서면", RecommendationUseCase.Scope.ALL_PLACES, List.of(), List.of())).result();
        assertThat(elsewhere.items()).extracting(Item::name).doesNotContain(branch.name());
        assertThat(f.calls.searches).contains("강원 춘천시 서면 스크린야구");

        f.calls.interpretation = new Interpretation("PLACE", "서면", null, null, List.of(), List.of(screenBaseball()));
        var place = f.run(seomyeonRequest("", RecommendationUseCase.Scope.ALL_PLACES, List.of(), List.of())).result();
        assertThat(place.items()).isEmpty();

        f.calls.interpretation = new Interpretation("DAY_ITINERARY", "서면", null, null,
                List.of(new Required(branch.name(), null)), List.of());
        var named = f.run(seomyeonRequest("", RecommendationUseCase.Scope.ALL_PLACES, List.of(), List.of())).result();
        assertThat(named.items()).extracting(Item::name).doesNotContain(branch.name());
        assertThat(named.issues()).extracting(Issue::code).contains("REQUIRED_PLACE_MISSING");
    }

    private static Fixture seomyeonDay() {
        var fixture = new Fixture();
        fixture.add("샘플 식당", "FOOD", "식당", true, "부산광역시 부산진구 서면로 10");
        fixture.add("샘플 카페", "CAFE", "카페", true, "부산광역시 부산진구 서면로 20");
        fixture.calls.interpretation = new Interpretation("DAY_ITINERARY", "서면", null, null, List.of(),
                List.of(food(), screenBaseball(), new Role("카페", "카페", "CAFE")));
        return fixture;
    }

    private static Request seomyeonRequest(String region, RecommendationUseCase.Scope scope,
                                            List<Confirmed> confirmed, List<SearchContext> contexts) {
        return new Request(OWNER, scope, "서면에서 음식점, 스크린야구장, 카페 순서로 가는 일정", region, null, null, null,
                false, "AUTO", confirmed, contexts, System.nanoTime()+75_000_000_000L);
    }

    private static Role screenBaseball() {
        return new Role("스크린야구", "스크린야구", "OTHER");
    }

    private static External localCandidate(String name, String address, String providerCategory) {
        var id = UUID.randomUUID();
        return new External("naver-" + id, null, id, name, address, "OTHER", providerCategory, null, Map.of("synthetic", true));
    }

    private static Search localSearch(External... candidates) {
        return new Search(List.of(candidates), new Context(UUID.randomUUID(), "synthetic-inventory", Instant.now().plusSeconds(600), EPOCH));
    }

    @Test void namedOwnedPlaceWithNoReadyVectorCanBeTheWholeRequestedItinerary(){
        var f=new Fixture();var p=f.add("나의 책방","OTHER","",false);
        f.calls.interpretation=new Interpretation("DAY_ITINERARY","",null,null,List.of(new Required(p.name(),null)),List.of());
        var result=f.run().result();assertThat(result.status()).isEqualTo("READY");assertThat(result.items().getFirst().cardId()).isEqualTo(p.cardId());assertThat(f.calls.embeddings).isEmpty();assertThat(f.calls.searches).isEmpty();
    }
    @Test void ambiguousBranchesRequireAnExplicitConfirmationAndConfirmedBranchIsPreserved(){
        var f=new Fixture();var first=f.add("샘플카페 성수점","CAFE","카페",false);f.add("샘플카페 서울숲점","CAFE","카페",false);
        f.calls.interpretation=new Interpretation("PLACE","서울 성동구",null,null,List.of(new Required("샘플카페",null)),List.of());
        assertThat(f.run().result().issues()).extracting(Issue::code).contains("PLACE_SELECTION_REQUIRED");assertThat(f.calls.generations).isEmpty();
        var confirmed=new Confirmed("OWNED",first.cardId(),null,null,null,null);
        assertThat(f.run(f.request(RecommendationUseCase.Scope.MY_PLACES,false,List.of(confirmed),List.of())).result().items()).singleElement().satisfies(i->assertThat(i.cardId()).isEqualTo(first.cardId()));
    }
    @Test void requiredPlacesAreSearchedFirstAndFailureCannotTriggerMoreThanThreeLocalCalls(){
        var f=new Fixture();f.calls.interpretation=new Interpretation("DAY_ITINERARY","서울 성동구",null,null,List.of(new Required("필수카페",null)),List.of(food(),books(),walk(),new Role("전시","전시","EXHIBITION")));
        f.calls.searching=q->{throw new IllegalStateException("synthetic provider failure");};
        var result=f.run(f.request(RecommendationUseCase.Scope.ALL_PLACES,false,List.of(),List.of())).result();
        assertThat(f.calls.searches).hasSize(3);assertThat(f.calls.searches.getFirst()).contains("필수카페");assertThat(result.status()).isNotEqualTo("READY");assertThat(result.issues()).extracting(Issue::code).contains("REQUIRED_PLACE_MISSING");
    }
    @Test void missingRegionAndMoreThanTenNamedStopsAskForInputWithoutCallingLocalOrFinalModel(){
        var f=new Fixture();f.calls.interpretation=new Interpretation("DAY_ITINERARY","",null,null,List.of(),List.of());
        var r=f.request(RecommendationUseCase.Scope.ALL_PLACES,false,List.of(),List.of());
        var noRegion=new Request(r.owner(),r.scope(),r.query(),"",null,null,null,false,r.intent(),List.of(),List.of(),r.deadlineNanos());
        assertThat(f.run(noRegion).result().issues()).extracting(Issue::code).contains("REGION_REQUIRED");
        f.calls.interpretation=new Interpretation("DAY_ITINERARY","서울",null,null,java.util.stream.IntStream.range(0,11).mapToObj(i->new Required("장소"+i,null)).toList(),List.of());
        assertThat(f.run().result().status()).isEqualTo("NEEDS_INPUT");assertThat(f.calls.searches).isEmpty();assertThat(f.calls.generations).isEmpty();
    }
    @Test void leavingOutARequestedActivityOrFixedTimeNeverProducesReady(){
        var f=new Fixture();var p=f.add("독립 책방","OTHER","서점",true);f.add("점심 식당","FOOD","식사",true);f.add("산책 공원","OTHER","산책",true);
        f.calls.selecting=g->List.of(new Selection(g.roles().get("식사").getFirst(),"식사 장소",LocalTime.of(10,0),30));
        assertThat(f.run().result().status()).isEqualTo("PARTIAL");assertThat(f.run().result().issues()).extracting(Issue::code).contains("INSUFFICIENT_CANDIDATES");
        f.calls.interpretation=new Interpretation("DAY_ITINERARY","서울 성동구",null,null,List.of(new Required(p.name(),LocalTime.of(14,0))),List.of());f.calls.selecting=Stub::selection;
        assertThat(f.run().result().issues()).extracting(Issue::code).contains("TIME_ADJUSTMENT_REQUIRED");
    }
    @Test void omittedRequiredPlaceAndUnknownCandidateIdsCannotLookLikeCompleteItineraries(){
        var f=new Fixture();var p=f.add("필수 책방","OTHER","서점",true);f.add("점심 식당","FOOD","식사",true);
        f.calls.interpretation=new Interpretation("DAY_ITINERARY","서울 성동구",null,null,List.of(new Required(p.name(),null)),List.of(food()));
        f.calls.selecting=g->List.of(new Selection(g.roles().get("식사").getFirst(),"식사",LocalTime.of(10,0),30));
        assertThat(f.run().result().issues()).extracting(Issue::code).contains("REQUIRED_PLACE_MISSING");
        f.calls.selecting=g->List.of(new Selection("invented","가짜",LocalTime.of(10,0),30));
        var result=f.run().result();assertThat(result.status()).isEqualTo("PARTIAL");assertThat(result.timetable()).isNull();assertThat(result.items()).noneMatch(i->i.candidateId().equals("invented"));
    }
    @Test void finalModelFailureKeepsDayCandidatesWhilePlaceKeepsTheExistingSimilarityFallback(){
        var f=new Fixture();f.add("점심 식당","FOOD","식사",true);f.calls.interpretation=new Interpretation("DAY_ITINERARY","서울 성동구",null,null,List.of(),List.of(food()));
        f.calls.selecting=g->{throw new RecommendationUseCase.Unavailable();};assertThat(f.run().result().status()).isEqualTo("PARTIAL");
        f.calls.interpretation=new Interpretation("PLACE","서울 성동구",null,null,List.of(),List.of(food()));
        var result=f.run().result();assertThat(result.kind()).isEqualTo("PLACE");assertThat(result.status()).isEqualTo("READY");assertThat(result.timetable()).isNull();
    }
    @Test void timeOnlyRequestRemainsPlaceAndSavedPreferenceEmbeddingsAreReused(){
        var f=new Fixture();f.add("점심 식당","FOOD","식사",true);f.calls.interpretation=new Interpretation("PLACE","서울 성동구",LocalTime.of(18,0),LocalTime.of(20,0),List.of(),List.of(food()));
        var r=f.request(RecommendationUseCase.Scope.MY_PLACES,false,List.of(),List.of());
        var dinner=new Request(r.owner(),r.scope(),"오늘 저녁 조용한 식당",r.region(),null,null,null,false,"AUTO",List.of(),List.of(),r.deadlineNanos());
        assertThat(f.run(dinner).result().kind()).isEqualTo("PLACE");
        String text="조용한 장소";when(f.store.preference(OWNER)).thenReturn(new RecommendationStore.Preference(text,com.pinpop.recommendation.domain.RecommendationDocument.preferenceHash(text),VECTOR));
        f.calls.embeddings.clear();f.run(dinner);assertThat(f.calls.embeddings).singleElement().satisfies(v->assertThat(v).hasSize(1));
        when(f.store.preference(OWNER)).thenReturn(new RecommendationStore.Preference(text,null,null));f.calls.embeddings.clear();f.run(dinner);assertThat(f.calls.embeddings).singleElement().satisfies(v->assertThat(v).hasSize(2));
    }
    @Test void permissionRevocationDropsExternalPlaceWithoutRegeneratingAndClosingTheLease(){
        var f=new Fixture();f.calls.interpretation=new Interpretation("DAY_ITINERARY","서울 성동구",null,null,List.of(),List.of(walk()));f.calls.searching=q->external("서울숲 산책 공원","OTHER");f.calls.denied=true;
        var result=f.run(f.request(RecommendationUseCase.Scope.ALL_PLACES,false,List.of(),List.of())).result();
        assertThat(result.status()).isNotEqualTo("READY");assertThat(result.items()).isEmpty();assertThat(f.calls.generations).hasSize(1);assertThat(f.calls.closed).isTrue();
    }
    @Test void cancellationAndInterpretationFailureDoNotBecomeSuccessOrTriggerAutomaticRetry(){
        var f=new Fixture();f.calls.interpretationFailure=true;assertThatThrownBy(f::run).isInstanceOf(RecommendationUseCase.Unavailable.class);assertThat(f.calls.closed).isTrue();assertThat(f.calls.searches).isEmpty();
        var r=f.request(RecommendationUseCase.Scope.MY_PLACES,false,List.of(),List.of());int before=f.calls.opened;
        var expired=new Request(r.owner(),r.scope(),r.query(),r.region(),null,null,null,false,"AUTO",List.of(),List.of(),System.nanoTime()-1);
        assertThatThrownBy(()->f.run(expired)).isInstanceOf(RecommendationUseCase.Unavailable.class);assertThat(f.calls.opened).isEqualTo(before);
    }
    @Test void externalCandidatesOutsideTheRequestedAreaCannotCompleteNamedOrActivityRequests(){
        var f=new Fixture();f.calls.interpretation=new Interpretation("DAY_ITINERARY","서울 중구",null,null,List.of(),List.of(new Role("카페","카페","CAFE")));
        f.calls.searching=q->{var result=external("부산 카페","CAFE");var p=result.candidates().getFirst();return new Search(List.of(new External(p.candidateId(),p.cardId(),p.publicPlaceId(),p.name(),"부산광역시 중구 중앙대로 1",p.category(),p.providerCategoryRaw(),p.coordinate(),p.wire())),result.context());};
        var r=f.request(RecommendationUseCase.Scope.ALL_PLACES,false,List.of(),List.of());
        var request=new Request(r.owner(),r.scope(),r.query(),"서울 중구",null,null,null,false,"AUTO",List.of(),List.of(),r.deadlineNanos());
        var result=f.run(request).result();assertThat(result.status()).isNotEqualTo("READY");assertThat(result.items()).isEmpty();
        f.calls.interpretation=new Interpretation("DAY_ITINERARY","서울 중구",null,null,List.of(new Required("부산 카페",null)),List.of());
        assertThat(f.run(request).result().items()).isEmpty();
        var own=f.add("성수 책방","OTHER","",false);var confirmed=new Confirmed("OWNED",own.cardId(),null,null,null,null);
        var otherArea=new Request(r.owner(),r.scope(),r.query(),"서울 중구",null,null,null,false,"DAY_ITINERARY",List.of(confirmed),List.of(),r.deadlineNanos());
        assertThat(f.run(otherArea).result().issues()).extracting(Issue::code).contains("REGION_REQUIRED");
    }
    @Test void invalidDefaultOrInterpretedTimeRangeAsksForInputWithoutProducingAnUnparseableTimetable(){
        var f=new Fixture();f.add("점심 식당","FOOD","식사",true);var r=f.request(RecommendationUseCase.Scope.MY_PLACES,false,List.of(),List.of());
        f.calls.interpretation=new Interpretation("DAY_ITINERARY","서울 성동구",null,null,List.of(),List.of(food()));
        for(String[] range:List.of(new String[]{"22:00",null},new String[]{null,"08:00"})){
            var result=f.run(new Request(r.owner(),r.scope(),r.query(),r.region(),null,range[0],range[1],false,"DAY_ITINERARY",List.of(),List.of(),r.deadlineNanos())).result();
            assertThat(result.status()).isEqualTo("NEEDS_INPUT");assertThat(result.timetable()).isNull();assertThat(result.issues()).extracting(Issue::code).contains("TIME_ADJUSTMENT_REQUIRED");
        }
        assertThat(f.calls.generations).isEmpty();assertThat(f.calls.embeddings).isEmpty();
    }
    @Test void canonicalAdministrativeNamesMatchTheSameAreaWithoutTriggeringAnUnnecessaryLocalCall(){
        var f=new Fixture();var p=f.add("샘플 책방","OTHER","서점",true);f.basics.set(0,new Basic(p.cardId(),p.publicPlaceId(),p.name(),"서울특별시 성동구 성수동",p.category(),null,null));
        f.calls.interpretation=new Interpretation("DAY_ITINERARY","서울 성동구",null,null,List.of(),List.of(books()));
        assertThat(f.run().result().status()).isEqualTo("READY");assertThat(f.calls.searches).isEmpty();
        var r=f.request(RecommendationUseCase.Scope.MY_PLACES,false,List.of(),List.of());
        assertThat(f.run(new Request(r.owner(),r.scope(),r.query(),"서울 성수",null,null,null,false,"DAY_ITINERARY",List.of(),List.of(),r.deadlineNanos())).result().status()).isEqualTo("READY");
    }
    @Test void anActualFoodCategoryDoesNotRequireTheLiteralWordRestaurantInThePlaceName(){
        var f=new Fixture();f.add("밀본","FOOD","한식 국수",true);f.calls.interpretation=new Interpretation("DAY_ITINERARY","서울 성동구",null,null,List.of(),List.of(food()));
        assertThat(f.run().result().status()).isEqualTo("READY");assertThat(f.calls.searches).isEmpty();
        f.calls.interpretation=new Interpretation("DAY_ITINERARY","서울 성동구",null,null,List.of(),List.of(new Role("비건 식사","비건 식당","FOOD")));
        assertThat(f.run().result().status()).isEqualTo("NEEDS_INPUT");
    }
    @Test void anExplicitLateEveningTimeStillRecommendsPlacesWithoutRequiringADayTimetable(){
        var f=new Fixture();f.add("점심 식당","FOOD","식사",true);f.calls.interpretation=new Interpretation("PLACE","서울 성동구",LocalTime.of(19,0),null,List.of(),List.of(food()));
        var r=f.request(RecommendationUseCase.Scope.MY_PLACES,false,List.of(),List.of());
        var request=new Request(r.owner(),r.scope(),"성수에서 19시에 갈 식당",r.region(),null,null,null,false,"AUTO",List.of(),List.of(),r.deadlineNanos());
        var result=f.run(request).result();assertThat(result.kind()).isEqualTo("PLACE");assertThat(result.status()).isEqualTo("READY");assertThat(result.timetable()).isNull();
    }
    @Test void aShorterStoredChainNameCannotReplaceASpecificRequestedBranch(){
        var f=new Fixture();f.add("스타벅스","CAFE","카페",false);
        f.calls.interpretation=new Interpretation("PLACE","서울",null,null,List.of(new Required("스타벅스 북촌점",null)),List.of());
        var r=f.request(RecommendationUseCase.Scope.MY_PLACES,false,List.of(),List.of());
        var result=f.run(new Request(r.owner(),r.scope(),"스타벅스 북촌점에 가고 싶어요","서울",null,null,null,false,"AUTO",List.of(),List.of(),r.deadlineNanos())).result();
        assertThat(result.status()).isEqualTo("NEEDS_INPUT");assertThat(result.items()).isEmpty();assertThat(result.issues()).extracting(Issue::code).contains("REQUIRED_PLACE_MISSING","SCOPE_CONFIRMATION_REQUIRED");
        assertThat(f.calls.generations).isEmpty();
    }
    @Test void conflictingTimesForTheSamePlaceAskForAdjustmentInsteadOfKeepingOnlyTheLastTime(){
        var f=new Fixture();var p=f.add("지정 카페","CAFE","카페",false);
        f.calls.interpretation=new Interpretation("DAY_ITINERARY","서울 성동구",null,null,List.of(new Required(p.name(),LocalTime.of(10,0)),new Required(p.name(),LocalTime.of(14,0))),List.of());
        var result=f.run().result();assertThat(result.status()).isEqualTo("NEEDS_INPUT");assertThat(result.timetable()).isNull();assertThat(result.issues()).extracting(Issue::code).contains("TIME_ADJUSTMENT_REQUIRED");assertThat(f.calls.generations).isEmpty();
        f.calls.interpretation=new Interpretation("DAY_ITINERARY","서울 성동구",null,null,List.of(new Required(p.name(),LocalTime.of(10,0)),new Required(p.name(),LocalTime.of(10,0))),List.of());
        assertThat(f.run().result().status()).isEqualTo("READY");
    }
    @Test void aDurableAuthorizedPublicDocumentRemainsUsableWithoutTheRawLocalCache(){
        var f=new Fixture();f.add("독립 책방","OTHER","서점",true);var old=f.vectors.getFirst();
        f.vectors.set(0,new RecommendationStore.Frozen(old.placeId(),null,old.name(),old.address(),old.category(),old.document(),old.vector(),old.permittedUntil(),old.publicPlaceId()));f.basics.clear();
        f.calls.interpretation=new Interpretation("DAY_ITINERARY","서울 성동구",null,null,List.of(),List.of(books()));
        var completed=f.run(f.request(RecommendationUseCase.Scope.ALL_PLACES,false,List.of(),List.of()));var result=completed.result();
        assertThat(result.status()).isEqualTo("READY");assertThat(result.items()).singleElement().satisfies(item->{assertThat(item.source()).isEqualTo("PUBLIC_DB");assertThat(item.name()).isEqualTo(old.name());assertThat(item.coordinate()).isNull();});
        assertThat(completed.documentOnlyCandidates()).containsExactly(result.items().getFirst().candidateId());assertThat(f.calls.searches).isEmpty();
        when(f.store.accessible(any(),anyBoolean(),anyList(),any(),anyList(),anySet())).thenReturn(Map.of());
        assertThat(f.run(f.request(RecommendationUseCase.Scope.ALL_PLACES,false,List.of(),List.of())).result().items()).isEmpty();
    }
    @Test void myPlacesWithExternalConsentRechecksBothOwnedAndPublicDocumentAccess(){
        var f=new Fixture();f.add("독립 책방","OTHER","서점",true);f.calls.interpretation=new Interpretation("DAY_ITINERARY","서울 성동구",null,null,List.of(),List.of(books()));
        assertThat(f.run(f.request(RecommendationUseCase.Scope.MY_PLACES,true,List.of(),List.of())).result().status()).isEqualTo("READY");
        verify(f.store).accessible(eq(OWNER),eq(true),anyList(),any(),anyList(),anySet());verify(f.store).accessible(eq(OWNER),eq(false),anyList(),any(),anyList(),anySet());
    }
    @Test void regionalCandidatesAreFilteredBeforeTheTopTwentyLimitWhenThereAreNoRoles(){
        var f=new Fixture();for(int i=0;i<20;i++)f.add("부산 카페"+i,"CAFE","카페",true,"부산광역시 중구");var local=f.add("성수 카페","CAFE","카페",true);
        f.calls.interpretation=new Interpretation("PLACE","서울 성동구",null,null,List.of(),List.of());
        when(f.store.rank(anyList(),any(),any())).thenAnswer(i->{List<RecommendationStore.Frozen> values=i.getArgument(0);return values.stream().limit(20).map(p->new RecommendationStore.Ranked(p.placeId(),1)).toList();});
        var result=f.run().result();assertThat(result.status()).isEqualTo("READY");assertThat(result.items()).singleElement().satisfies(item->assertThat(item.cardId()).isEqualTo(local.cardId()));
        verify(f.store).rank(argThat(values->values.size()==1&&values.getFirst().cardId().equals(local.cardId())),any(),any());
        assertThat(f.calls.generations).hasSize(1);assertThat(f.calls.searches).isEmpty();
    }
    @Test void requiredPlaceRegionIsResolvedBeforeExternalSearchRegardlessOfTheNameOrder(){
        for(boolean missingFirst:List.of(false,true)){
            var f=new Fixture();var own=f.add("내 책방","OTHER","",false);var names=List.of(new Required(own.name(),null),new Required("서울숲",null));
            f.calls.interpretation=new Interpretation("DAY_ITINERARY","",null,null,missingFirst?names.reversed():names,List.of());f.calls.searching=q->external("서울숲","OTHER");
            var r=f.request(RecommendationUseCase.Scope.MY_PLACES,true,List.of(),List.of());
            var result=f.run(new Request(r.owner(),r.scope(),missingFirst?"서울숲과 내 책방을 가는 하루":"내 책방과 서울숲을 가는 하루","",null,null,null,true,"AUTO",List.of(),List.of(),r.deadlineNanos())).result();
            assertThat(result.status()).isEqualTo("READY");assertThat(result.items()).extracting(Item::name).containsExactlyInAnyOrder(own.name(),"서울숲");
            assertThat(f.calls.searches).containsExactly("서울 성동구 서울숲");assertThat(f.calls.generations).hasSize(1);assertThat(f.calls.embeddings).isEmpty();
        }
    }
    @Test void aSingleActivityAcrossMultiplePlacesPreservesTheInterpretedDayIntent(){
        var f=new Fixture();for(int i=0;i<3;i++)f.add("성수 카페"+i,"CAFE","카페 커피",true);
        f.calls.interpretation=new Interpretation("DAY_ITINERARY","서울 성동구",null,null,List.of(),List.of(new Role("카페","카페","CAFE")));
        f.calls.selecting=g->java.util.stream.IntStream.range(0,g.candidates().size()).mapToObj(i->new Selection(g.candidates().get(i).candidateId(),"카페 방문",LocalTime.of(10+i,0),30)).toList();
        var r=f.request(RecommendationUseCase.Scope.MY_PLACES,false,List.of(),List.of());
        var result=f.run(new Request(r.owner(),r.scope(),"하루 종일 성수의 카페들을 돌아다니고 싶어",r.region(),null,null,null,false,"AUTO",List.of(),List.of(),r.deadlineNanos())).result();
        assertThat(result.status()).isEqualTo("READY");assertThat(result.kind()).isEqualTo("DAY_ITINERARY");assertThat(result.timetable().stops()).hasSize(3);assertThat(f.calls.searches).isEmpty();
        f.calls.interpretation=new Interpretation("PLACE","서울 성동구",null,null,List.of(),List.of(new Role("카페","카페","CAFE")));
        assertThat(f.run(new Request(r.owner(),r.scope(),"이 장소들로 일정 만들기",r.region(),null,null,null,false,"DAY_ITINERARY",List.of(),List.of(),r.deadlineNanos())).result().kind()).isEqualTo("DAY_ITINERARY");
    }
    @Test void oneExternalPlaceCanCoverMultipleRolesWithoutAnotherSearch(){
        var f=new Fixture();f.calls.interpretation=new Interpretation("DAY_ITINERARY","서울 성동구",null,null,List.of(),List.of(books(),new Role("독서","독서","OTHER")));
        var found=external("독서 책방","OTHER");f.calls.searching=q->f.calls.searches.size()==1?found:new Search(List.of(),null);
        var result=f.run(f.request(RecommendationUseCase.Scope.ALL_PLACES,false,List.of(),List.of())).result();
        assertThat(result.status()).isEqualTo("READY");assertThat(result.issues()).isEmpty();assertThat(result.items()).singleElement().satisfies(i->assertThat(i.name()).isEqualTo("독서 책방"));
        assertThat(f.calls.searches).containsExactly("서울 성동구 서점");assertThat(result.searchContexts()).singleElement().satisfies(c->assertThat(c.searchId()).isEqualTo(found.context().searchId()));
        var roles=f.calls.generations.getFirst().roles();assertThat(roles.get("독서")).containsExactlyElementsOf(roles.get("서점"));
    }
    @Test void unselectedExternalResultsRemainAvailableForLaterRolesAfterNamedOrRoleSearch(){
        for(boolean namedFirst:List.of(false,true)){
            var f=new Fixture();var book=external("성수 책방","OTHER");var park=external("성수 산책 공원","OTHER");
            var found=new Search(List.of(book.candidates().getFirst(),park.candidates().getFirst()),book.context());
            f.calls.interpretation=new Interpretation("DAY_ITINERARY","서울 성동구",null,null,namedFirst?List.of(new Required("성수 책방",null)):List.of(),List.of(books(),walk()));
            f.calls.searching=q->f.calls.searches.size()==1?found:new Search(List.of(),null);
            var result=f.run(f.request(RecommendationUseCase.Scope.ALL_PLACES,false,List.of(),List.of())).result();
            assertThat(result.status()).isEqualTo("READY");assertThat(result.issues()).isEmpty();assertThat(result.items()).extracting(Item::name).containsExactly("성수 책방","성수 산책 공원");
            assertThat(f.calls.searches).containsExactly("서울 성동구 "+(namedFirst?"성수 책방":"서점"));
            assertThat(result.searchContexts()).singleElement().satisfies(c->assertThat(c.searchId()).isEqualTo(found.context().searchId()));
            var roles=f.calls.generations.getFirst().roles();assertThat(roles.get("서점")).hasSize(1).doesNotContainAnyElementsOf(roles.get("산책"));assertThat(roles.get("산책")).hasSize(1);
        }
    }
    private static Search external(String name,String category){UUID id=UUID.randomUUID();var context=new Context(UUID.randomUUID(),"synthetic-inventory",Instant.now().plusSeconds(600),EPOCH);
        return new Search(List.of(new External("naver-"+id,null,id,name,"서울 성동구 성수동",category,name,null,Map.of("synthetic",true))),context);}
}
