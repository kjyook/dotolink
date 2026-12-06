package com.pinpop.placeenrichment.application.service.operator;

import static com.pinpop.placeenrichment.application.port.in.operator.OperatorEnrichmentUseCase.*;
import static org.assertj.core.api.Assertions.*;
import static org.mockito.Mockito.*;
import com.pinpop.auth.application.port.in.operator.OperatorAuthority;
import com.pinpop.placeenrichment.application.port.out.SharedEnrichmentConfiguration;
import com.pinpop.placeenrichment.application.port.out.persistence.*;
import com.pinpop.placeenrichment.application.port.out.persistence.OperatorEnrichmentStore.*;
import com.pinpop.placeenrichment.domain.persistence.*;
import com.pinpop.placeidentity.application.port.in.*;
import java.time.Instant;
import java.util.*;
import java.util.concurrent.atomic.*;
import java.util.function.*;
import org.junit.jupiter.api.Test;

class OperatorInventoryPaginationTest {
    final UUID epoch=UUID.randomUUID(),actor=UUID.randomUUID();
    final Instant now=Instant.parse("2026-11-17T00:00:00Z");
    final OperatorEnrichmentStore store=mock(OperatorEnrichmentStore.class,CALLS_REAL_METHODS);
    final SharedEnrichmentStore shared=mock(SharedEnrichmentStore.class,CALLS_REAL_METHODS);
    final SharedEnrichmentConfiguration config=mock(SharedEnrichmentConfiguration.class,CALLS_REAL_METHODS);
    final ReadSharedPlaceInputUseCase inputs=mock(ReadSharedPlaceInputUseCase.class,CALLS_REAL_METHODS);
    final OperatorAuthority authority=mock(OperatorAuthority.class);
    final List<Place> places=new ArrayList<>();
    final Map<UUID,ReadSharedPlaceInputUseCase.Input> labels=new HashMap<>();
    final Transactions tx=new Transactions(){public <T>T transact(long deadline,boolean read,Supplier<T> action){return action.get();}public void checkBudget(){}};
    OperatorInventoryPaginationTest(){
        when(store.ready()).thenReturn(true);when(store.accountActive(actor)).thenReturn(true);when(store.epoch()).thenReturn(Optional.of(epoch));when(store.clock()).thenReturn(now);
        when(authority.capabilities(actor)).thenReturn(Set.of(OperatorAuthority.Capability.SUPPORT_MANAGE));
        var grant=new SharedEnrichmentSourceProfile.Grant(SharedEnrichmentSourceProfile.Use.ENABLED,true,null,new SharedEnrichmentSourceProfile.Retention(SharedEnrichmentSourceProfile.Mode.NONE,null,null));
        when(config.profiles()).thenReturn(List.of(new SharedEnrichmentSourceProfile(EnrichmentSourceProfile.Source.NAVER_PUBLIC_HTML,grant,grant)));
        when(store.scan(any(),anyInt())).thenAnswer(call->{UUID after=call.getArgument(0);int limit=call.getArgument(1);return places.stream().filter(p->after==null||p.id().toString().compareTo(after.toString())>0).limit(limit).toList();});
        when(store.view(any(),any(),anyBoolean(),anyList(),any())).thenReturn(new View(null,null,null,null,false,0,false));
        when(store.activeRequest(any(),any())).thenReturn(Optional.empty());
        when(inputs.cold(any(),any())).thenAnswer(call->Optional.ofNullable(labels.get(call.getArgument(1))));
        when(inputs.current(any(),any())).thenReturn(true);
    }
    void seed(int size){for(int i=0;i<size;i++){
        var tuple=NaverPublicPlaceIdentity.fromProjection("합성 ["+i+"]","서울특별시 중구 합성로 34",null);
        var input=new ReadSharedPlaceInputUseCase.Input(tuple.publicId().value(),tuple.digest(),tuple.title(),tuple.fullAddress(),"ROAD",
            NaverServicePolicy.bind(NeutralPlaceContracts.Source.NAVER_LOCAL,List.of("name","roadAddress")),new ReadSharedPlaceInputUseCase.QueryRights("e".repeat(64),now,null,null));
        labels.put(input.publicPlaceId(),input);places.add(new Place(input.publicPlaceId(),UUID.randomUUID(),now.minusSeconds(3600)));
    }places.sort(Comparator.comparing(p->p.id().toString()));}
    OperatorEnrichmentOperations operations(LongSupplier clock,ToIntFunction<Page> bytes){return new OperatorEnrichmentOperations(store,tx,shared,config,inputs,mock(NeutralEnrichmentAdmissionPort.class),authority,Set.of(actor),()->true,bytes,null,clock);}
    Filters filters(int limit,String q,String cursor){return new Filters(Filter.ALL,q,false,null,null,limit,cursor);}
    @Test void fullFiftyReturnsWithoutLookingForTheFiftyFirstMatch(){
        seed(201);var bytes=new AtomicInteger();var clock=new AtomicLong();
        var result=operations(clock::get,page->{if(bytes.incrementAndGet()==50)clock.set(1_400_000_000L);return 1000;}).list(actor,filters(50,"",null));
        assertThat(result.items()).hasSize(50);assertThat(result.nextCursor()).hasSize(135);assertThat(bytes).hasValue(50);
        verify(store,times(1)).scan(any(),anyInt());
        assertThat(OperatorEnrichmentSelection.after(epoch,filters(50,"",result.nextCursor()))).isEqualTo(result.items().getLast().publicPlaceId());
    }
    @Test void partialPageCursorUsesReturnedMatchAndLaterEmptyPageProvesEnd(){
        seed(5);String q=labels.get(places.getFirst().id()).name();var ticks=new AtomicInteger();
        var ops=operations(()->ticks.getAndIncrement()<3?0:1_400_000_000L,page->1000);
        var result=ops.list(actor,filters(50,q,null));
        assertThat(result.items()).hasSize(1);
        assertThat(OperatorEnrichmentSelection.after(epoch,OperatorEnrichmentSelection.normalize(filters(50,q,result.nextCursor())))).isEqualTo(places.getFirst().id());
        var end=operations(()->0,page->1000).list(actor,filters(50,q,result.nextCursor()));
        assertThat(end.items()).isEmpty();assertThat(end.nextCursor()).isNull();
    }
    @Test void noMatchWithUnfinishedScanIsUnavailableAndNeverEmptyWithCursor(){
        seed(201);var ticks=new AtomicInteger();
        assertThatThrownBy(()->operations(()->ticks.getAndIncrement()<2?0:1_400_000_000L,page->1000).list(actor,filters(50,"absent",null)))
            .isInstanceOfSatisfying(Rejected.class,error->assertThat(error.failure()).isEqualTo(Failure.UNAVAILABLE));
    }
    @Test void byteLimitReturnsOnlyWholeRowsAndNeverSkipsTheUnreturnedMatch(){
        seed(3);var ops=operations(()->0,page->page.items().size()*40_000);
        var first=ops.list(actor,filters(50,"",null));assertThat(first.items()).hasSize(1);
        var second=ops.list(actor,filters(50,"",first.nextCursor()));assertThat(second.items()).hasSize(1);
        assertThat(second.items().getFirst().publicPlaceId()).isEqualTo(places.get(1).id());
        assertThatThrownBy(()->operations(()->0,page->65_537).list(actor,filters(1,"",null))).isInstanceOf(Rejected.class);
    }
    @Test void cursorBindsVersionEpochFiltersAndLimitAndQueryIsLiteralNormalizedText(){
        seed(1);var base=OperatorEnrichmentSelection.normalize(filters(50,"  CAFE\u0301 %_  ",null));
        assertThat(base.query()).isEqualTo("café %_");assertThat(OperatorEnrichmentSelection.label("  Straße  ")).isEqualTo("straße");
        String cursor=OperatorEnrichmentSelection.cursor(epoch,base,places.getFirst().id());
        assertThatThrownBy(()->OperatorEnrichmentSelection.after(UUID.randomUUID(),new Filters(base.status(),base.query(),false,null,null,50,cursor))).isInstanceOf(Rejected.class);
        for(var changed:List.of(filters(1,base.query(),cursor),filters(50,"different",cursor)))
            assertThatThrownBy(()->OperatorEnrichmentSelection.after(epoch,changed)).isInstanceOf(Rejected.class);
        String old=OperatorEnrichmentSelection.hex("operator-place-keyset.v1",epoch.toString(),"publicPlaceId:asc","ALL",base.query(),"false","","","50");
        String oldCursor=Base64.getUrlEncoder().withoutPadding().encodeToString((places.getFirst().id()+"."+old).getBytes(java.nio.charset.StandardCharsets.US_ASCII));
        assertThatThrownBy(()->OperatorEnrichmentSelection.after(epoch,new Filters(base.status(),base.query(),false,null,null,50,oldCursor))).isInstanceOf(Rejected.class);
        var inventory=new OperatorEnrichmentInventory(store,tx,config,inputs,null);var snapshot=inventory.snapshots(epoch,places,now).getFirst();
        assertThat(inventory.matches(snapshot,new Filters(Filter.NOT_REQUESTED,"",true,now.minusSeconds(3600),now,50,null))).isTrue();
        assertThat(inventory.matches(snapshot,new Filters(Filter.NOT_REQUESTED,"",false,now.minusSeconds(7200),now.minusSeconds(3600),50,null))).isFalse();
        assertThat(inventory.matches(snapshot,filters(50,"%_",null))).isFalse();
    }
    @Test void disappearingDisplayLabelDoesNotChangeAValidRootsV1Selection(){
        seed(1);var place=places.getFirst();var input=labels.get(place.id());
        var root=new SharedEnrichmentStore.Root(UUID.randomUUID(),epoch,place.id(),input.tupleDigest(),input,UUID.randomUUID(),1,0,null,null,null,null,null);
        when(store.view(any(),any(),anyBoolean(),anyList(),any())).thenReturn(new View(root,now,null,null,false,0,false));
        var inventory=new OperatorEnrichmentInventory(store,tx,config,inputs,null);
        var before=inventory.snapshots(epoch,places,now).getFirst();labels.clear();
        var after=inventory.snapshots(epoch,places,now).getFirst();
        assertThat(before.row().name()).isNotNull();assertThat(after.row().name()).isNull();assertThat(after.row().retryEligible()).isTrue();
        assertThat(after.row().selectionVersion()).isEqualTo(before.row().selectionVersion());assertThat(after.input()).isEqualTo(input);
    }
    @Test void retainedTerminalFiltersPreserveFailureAndEmptyPrecedence(){
        var cases=List.of(
            List.of("FAILED","FAILED","BOTH_FAILED"),List.of("FAILED","READY","TEXT_FAILED"),
            List.of("READY","FAILED","IMAGE_ONLY_FAILED"),List.of("PARTIAL","FAILED","IMAGE_ONLY_FAILED"),
            List.of("EMPTY","FAILED","ALL"),List.of("EMPTY","EMPTY","EMPTY"),
            List.of("READY","EMPTY","EMPTY"),List.of("READY","READY","COMPLETE"),List.of("PARTIAL","READY","COMPLETE"));
        assertThat(OperatorEnrichmentInventory.terminalFilter(null)).isEqualTo(Filter.NOT_REQUESTED);
        for(var values:cases){
            var attempt=new Attempt(new Link(UUID.randomUUID(),UUID.randomUUID(),1),StoredMode.FULL,
                StoredTextStatus.valueOf(values.get(0)),StoredImageStatus.valueOf(values.get(1)),now,null,false,null,now,null,false,false);
            assertThat(OperatorEnrichmentInventory.terminalFilter(attempt)).isEqualTo(Filter.valueOf(values.get(2)));
        }
    }
    @Test void visibleUnicodeQueryKeepsNfcCaseFoldingAndLiteralPercentUnderscore(){
        var tuple=NaverPublicPlaceIdentity.fromProjection("가 CAFÉ 100%_ Straße","서울특별시 중구 합성로 34",null);
        var input=new ReadSharedPlaceInputUseCase.Input(tuple.publicId().value(),tuple.digest(),tuple.title(),tuple.fullAddress(),"ROAD",
            NaverServicePolicy.bind(NeutralPlaceContracts.Source.NAVER_LOCAL,List.of("name","roadAddress")),new ReadSharedPlaceInputUseCase.QueryRights("e".repeat(64),now,null,null));
        places.add(new Place(input.publicPlaceId(),UUID.randomUUID(),now));labels.put(input.publicPlaceId(),input);
        var ops=operations(()->0,page->1000);
        assertThat(ops.list(actor,filters(50,"  가 cafe\u0301 100%_  ",null)).items()).hasSize(1);
        assertThat(ops.list(actor,filters(50,"100%other",null)).items()).isEmpty();
        labels.clear();assertThat(ops.list(actor,filters(50,"café",null)).items()).isEmpty();
    }

}
