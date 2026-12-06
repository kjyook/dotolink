package com.pinpop.savedplacecard.bookmarkimport;

import com.pinpop.savedplacecard.application.port.in.*;
import com.pinpop.savedplacecard.application.port.in.enrichmentintent.EnrichmentIntentUseCase;
import com.pinpop.savedplacecard.application.service.bookmarkimport.SaveNaverBookmarkImportBatchService;
import com.pinpop.savedplacecard.application.port.out.enrichmentintent.EnrichmentIntentTelemetry;
import java.util.*;
import java.util.concurrent.atomic.AtomicLong;
import org.junit.jupiter.api.Test;
import static org.assertj.core.api.Assertions.*;
import static org.mockito.Mockito.*;
import static org.mockito.ArgumentMatchers.*;

class SaveNaverBookmarkImportBatchServiceTest {
    final UUID owner=UUID.randomUUID(),epoch=UUID.randomUUID(),card=UUID.randomUUID(),place=UUID.randomUUID();
    final SaveNaverMapPlaceUseCase saves=mock(SaveNaverMapPlaceUseCase.class);
    final EnrichmentIntentUseCase intents=mock(EnrichmentIntentUseCase.class);
    final AtomicLong nanos=new AtomicLong();
    final EnrichmentIntentTelemetry telemetry=mock(EnrichmentIntentTelemetry.class);
    final SaveNaverBookmarkImportBatchService service=new SaveNaverBookmarkImportBatchService(saves,intents,nanos::get,telemetry);
    @org.junit.jupiter.api.BeforeEach void enable(){when(intents.available()).thenReturn(true);}
    SaveNaverBookmarkImportBatchUseCase.Row row(){return new SaveNaverBookmarkImportBatchUseCase.Row(UUID.randomUUID(),UUID.randomUUID().toString(),"authorization","proof","candidate",null);}
    SaveNaverMapPlaceUseCase.Saved saved(){return new SaveNaverMapPlaceUseCase.Saved(epoch,card,SavePlaceCardBatchResult.Outcome.CREATED,1,place,"NAVER_LOCAL_PUBLIC_V1");}
    @Test void elevenRowsOrAnyMalformedRowRejectsBeforeAllMutation(){
        var rows=new ArrayList<SaveNaverBookmarkImportBatchUseCase.Row>();for(int n=0;n<11;n++)rows.add(row());
        assertThatThrownBy(()->service.save(owner,rows,Long.MAX_VALUE)).isInstanceOf(SaveNaverMapPlaceUseCase.Rejected.class);
        var invalid=new SaveNaverBookmarkImportBatchUseCase.Row(UUID.randomUUID(),"not-uuid","auth","proof","candidate",null);
        assertThatThrownBy(()->service.save(owner,List.of(row(),invalid),Long.MAX_VALUE)).isInstanceOf(SaveNaverMapPlaceUseCase.Rejected.class);verifyNoInteractions(saves,intents,telemetry);
    }
    @Test void tenCommitsPrecedeOneOptionalBulkStatusRead(){
        when(saves.save(any())).thenReturn(saved());when(intents.query(any(),any(),anyLong())).thenThrow(new IllegalStateException("synthetic projection outage"));
        var rows=java.util.stream.IntStream.range(0,10).mapToObj(n->row()).toList();var result=service.save(owner,rows,Long.MAX_VALUE);
        assertThat(result.rows()).hasSize(10).allSatisfy(i->{assertThat(i.state()).isEqualTo(SaveNaverBookmarkImportBatchUseCase.State.SAVED);assertThat(i.enrichment()).isNull();});
        var order=inOrder(saves,intents);order.verify(saves,times(10)).save(any());order.verify(intents).query(eq(owner),eq(List.of(card)),anyLong());
        verify(telemetry,times(10)).row(eq(EnrichmentIntentTelemetry.RowOutcome.SAVED),isNull(),anyLong());
    }
    @Test void originalAggregateDeadlineStopsNewRowsAndReservesResponseTime(){
        when(saves.save(any())).thenAnswer(call->{var c=call.getArgument(0,SaveNaverMapPlaceUseCase.Command.class);assertThat(c.deadlineNanos()).isLessThanOrEqualTo(nanos.get()+8_000_000_000L);nanos.addAndGet(7_000_000_000L);return saved();});
        var result=service.save(owner,java.util.stream.IntStream.range(0,10).mapToObj(n->row()).toList(),Long.MAX_VALUE);
        assertThat(result.rows().subList(0,4)).allSatisfy(i->assertThat(i.state()).isEqualTo(SaveNaverBookmarkImportBatchUseCase.State.SAVED));
        assertThat(result.rows().subList(4,10)).allSatisfy(i->assertThat(i.state()).isEqualTo(SaveNaverBookmarkImportBatchUseCase.State.NOT_ATTEMPTED));verify(saves,times(4)).save(any());verify(intents,never()).query(any(),any(),anyLong());
    }
    @Test void defaultOffReturnsInitialUnavailableWithoutStartingAnySave(){
        when(intents.available()).thenReturn(false);assertThatThrownBy(()->service.save(owner,List.of(row()),Long.MAX_VALUE)).isInstanceOfSatisfying(SaveNaverMapPlaceUseCase.Rejected.class,e->assertThat(e.code()).isEqualTo(SaveNaverMapPlaceUseCase.Code.UNAVAILABLE));verifyNoInteractions(saves);
    }
    @Test void unknownCommitStopsFollowingRowsWhileKnownRowRejectionAllowsNext(){
        when(saves.save(any())).thenThrow(new SaveNaverMapPlaceUseCase.Rejected(SaveNaverMapPlaceUseCase.Code.PROOF_INVALID)).thenReturn(saved()).thenThrow(new IllegalStateException("synthetic connection loss"));
        var result=service.save(owner,List.of(row(),row(),row(),row()),Long.MAX_VALUE);
        assertThat(result.rows()).extracting(SaveNaverBookmarkImportBatchUseCase.Item::state).containsExactly(SaveNaverBookmarkImportBatchUseCase.State.REJECTED,SaveNaverBookmarkImportBatchUseCase.State.SAVED,SaveNaverBookmarkImportBatchUseCase.State.UNKNOWN,SaveNaverBookmarkImportBatchUseCase.State.NOT_ATTEMPTED);verify(saves,times(3)).save(any());
        verify(telemetry).row(eq(EnrichmentIntentTelemetry.RowOutcome.UNKNOWN),eq(EnrichmentIntentTelemetry.RowReason.UNAVAILABLE),anyLong());
    }
    @Test void exportFailureCannotHideConfirmedRows(){
        when(saves.save(any())).thenReturn(saved());
        doThrow(new IllegalStateException("synthetic exporter outage")).when(telemetry).row(any(),any(),anyLong());
        assertThat(service.save(owner,List.of(row(),row()),Long.MAX_VALUE).rows()).allSatisfy(result->assertThat(result.state()).isEqualTo(SaveNaverBookmarkImportBatchUseCase.State.SAVED));
    }
}
