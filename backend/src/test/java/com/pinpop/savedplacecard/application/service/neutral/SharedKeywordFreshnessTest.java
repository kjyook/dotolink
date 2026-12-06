package com.pinpop.savedplacecard.application.service.neutral;

import static org.assertj.core.api.Assertions.*;
import static org.mockito.Mockito.*;
import com.pinpop.placeenrichment.application.port.in.query.*;
import com.pinpop.placeenrichment.domain.persistence.SharedEnrichmentPolicy;
import com.pinpop.placeresolution.application.port.in.NeutralPlaceAccessUseCase;
import com.pinpop.savedplacecard.application.port.in.NeutralSavedPlaceProjection;
import com.pinpop.savedplacecard.application.port.in.query.ReadNeutralSavedPlaceUseCase;
import com.pinpop.savedplacecard.application.port.out.neutral.*;
import java.time.*;
import java.util.*;
import java.util.function.Supplier;
import org.junit.jupiter.api.*;

class SharedKeywordFreshnessTest {
    static final Instant NOW=Instant.parse("2030-05-01T12:00:00Z");
    static final UUID OWNER=UUID.randomUUID(),CARD=UUID.randomUUID(),EPOCH=UUID.randomUUID(),PLACE=UUID.randomUUID();
    static final long DEADLINE=Long.MAX_VALUE;
    final ReadSharedEnrichmentUseCase shared=mock(ReadSharedEnrichmentUseCase.class);
    final NeutralImageOwnerStore owners=mock(NeutralImageOwnerStore.class);
    final NeutralPlaceAccessUseCase access=mock(NeutralPlaceAccessUseCase.class);
    final NeutralPlacePersistenceStore store=mock(NeutralPlacePersistenceStore.class);
    ReadNeutralSavedPlaceService reader;
    @BeforeEach void setup(){
        NeutralPlaceTransactions tx=new NeutralPlaceTransactions(){public <T>T read(long end,Supplier<T> work){return work.get();}public <T>T write(long end,Supplier<T> work){return work.get();}};
        reader=spy(new ReadNeutralSavedPlaceService(tx,store,access).withSharedEnrichment(shared,owners));
        doReturn(Optional.of(mock(NeutralSavedPlaceProjection.class))).when(reader).read(OWNER,CARD,DEADLINE);
        sourceKeywords(List.of());
        when(access.state(OWNER)).thenReturn(new NeutralPlaceAccessUseCase.State(EPOCH,1,false,false));
        when(owners.publicIds(OWNER,EPOCH,List.of(CARD))).thenReturn(Map.of(CARD,PLACE));
    }
    void sourceKeywords(List<String> words){
        var information=new com.pinpop.savedplacecard.domain.SavedPlaceSourceInformation("https://www.instagram.com/p/KeywordFixture/","게시글 정보",words);
        when(store.detailMetadata(OWNER,CARD)).thenReturn(Optional.of(new NeutralPlacePersistenceStore.DetailMetadata(NOW,NOW,NOW,1,List.of(),information)));
    }
    @Test void selectedSourceSurvivesAbsentStaleAndUnboundSharedAndPrecedesFreshDuplicates(){
        sourceKeywords(List.of("원문","주차"));
        content(NOW.minusSeconds(1),NOW.plusSeconds(1),true);
        assertThat(reader.sharedKeywords(OWNER,CARD,DEADLINE)).containsExactly("원문","주차","브런치");
        content(NOW.minusSeconds(1),NOW,true);
        assertThat(reader.sharedKeywords(OWNER,CARD,DEADLINE)).containsExactly("원문","주차");
        content(NOW.minusSeconds(1),null,false);
        assertThat(reader.sharedKeywords(OWNER,CARD,DEADLINE)).containsExactly("원문","주차");
        when(owners.publicIds(OWNER,EPOCH,List.of(CARD))).thenReturn(Map.of());
        assertThat(reader.sharedKeywords(OWNER,CARD,DEADLINE)).containsExactly("원문","주차");
    }
    void content(Instant researched,Instant freshUntil,boolean graph){
        var keywords=List.of(new ReadNeutralEnrichmentUseCase.Keyword(UUID.randomUUID(),"주차",List.of()),
                new ReadNeutralEnrichmentUseCase.Keyword(UUID.randomUUID(),"브런치",List.of()),
                new ReadNeutralEnrichmentUseCase.Keyword(UUID.randomUUID(),"주차",List.of()));
        var value=graph?new ReadNeutralEnrichmentUseCase.Enrichment("PARTIAL",SharedEnrichmentPolicy.ALGORITHM,researched,"SOURCE_INCOMPLETE",Map.of(),List.of(),List.of(),keywords,List.of(),List.of(),null):null;
        var item=new ReadSharedEnrichmentUseCase.Content(PLACE,UUID.randomUUID(),"1","1","FRESH","PARTIAL","EMPTY",null,researched,freshUntil,null,null,null,List.of(),value,new ReadNeutralEnrichmentUseCase.Freshness(NOW,List.of()));
        when(shared.read(EPOCH,List.of(PLACE))).thenReturn(new ReadSharedEnrichmentUseCase.Batch(NOW,Map.of(PLACE,item)));
    }
    @Test void fullKeywordsRemainAvailableBetweenPrivateThirtyDaysAndSharedNinetyDays(){
        for(int age:List.of(31,45,89)){
            var researched=NOW.minus(Duration.ofDays(age));content(researched,researched.plus(SharedEnrichmentPolicy.FRESHNESS),true);
            assertThat(reader.sharedKeywords(OWNER,CARD,DEADLINE)).as("shared graph age %s days",age).containsExactly("주차","브런치");
        }
    }
    @Test void freshnessBoundaryUsesTheAuthoritativeBatchClockAndIsExclusive(){
        var researched=NOW.minus(Duration.ofDays(89));
        for(var until:List.of(NOW.plusNanos(1),NOW,NOW.minusNanos(1))){
            content(researched,until,true);
            assertThat(reader.sharedKeywords(OWNER,CARD,DEADLINE)).isEqualTo(until.isAfter(NOW)?List.of("주차","브런치"):List.of());
        }
    }
    @Test void shorterSourceFreshnessSuppressesKeywordsEvenWhenTheGraphIsRecentlyCollected(){
        content(NOW.minus(Duration.ofDays(7)),NOW,true);
        assertThat(reader.sharedKeywords(OWNER,CARD,DEADLINE)).isEmpty();
    }
    @Test void absentGraphOrFreshnessCannotReturnKeywords(){
        content(NOW.minusSeconds(1),NOW.plusSeconds(1),false);assertThat(reader.sharedKeywords(OWNER,CARD,DEADLINE)).isEmpty();
        content(NOW.minusSeconds(1),null,true);assertThat(reader.sharedKeywords(OWNER,CARD,DEADLINE)).isEmpty();
    }
    @Test void ownedCardCheckPrecedesAnySharedLookup(){
        doThrow(new ReadNeutralSavedPlaceUseCase.NotFound()).when(reader).read(OWNER,CARD,DEADLINE);
        assertThatThrownBy(()->reader.sharedKeywords(OWNER,CARD,DEADLINE)).isInstanceOf(ReadNeutralSavedPlaceUseCase.NotFound.class);
        verifyNoInteractions(shared,owners);
    }
    @Test void aCardWithoutAPublicBindingDoesNotReadSharedContent(){
        when(owners.publicIds(OWNER,EPOCH,List.of(CARD))).thenReturn(Map.of());
        assertThat(reader.sharedKeywords(OWNER,CARD,DEADLINE)).isEmpty();verifyNoInteractions(shared);
    }
}
