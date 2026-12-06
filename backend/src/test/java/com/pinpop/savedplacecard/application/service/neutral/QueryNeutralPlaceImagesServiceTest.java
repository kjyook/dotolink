package com.pinpop.savedplacecard.application.service.neutral;
import java.util.*;
import com.pinpop.savedplacecard.application.port.in.query.imagesv1.*;
import com.pinpop.savedplacecard.application.port.out.neutral.*;
import com.pinpop.placeenrichment.application.port.in.query.ReadNeutralEnrichmentUseCase;
import com.pinpop.placeresolution.application.port.in.NeutralPlaceAccessUseCase;
import org.junit.jupiter.api.Test;
import static org.assertj.core.api.Assertions.*;
import static org.mockito.Mockito.*;
import static org.mockito.ArgumentMatchers.*;
class QueryNeutralPlaceImagesServiceTest {
    final UUID owner=UUID.randomUUID(),epoch=UUID.randomUUID(),card=UUID.randomUUID(),binding=UUID.randomUUID();
    final NeutralImageOwnerStore store=mock(NeutralImageOwnerStore.class);final NeutralPlaceAccessUseCase access=mock(NeutralPlaceAccessUseCase.class);final ReadNeutralEnrichmentUseCase images=mock(ReadNeutralEnrichmentUseCase.class);
    final NeutralPlaceTransactions tx=new NeutralPlaceTransactions(){public <T>T read(long d,java.util.function.Supplier<T>w){return w.get();}public <T>T write(long d,java.util.function.Supplier<T>w){throw new AssertionError("read only");}};
    final PlaceImageBatch.Query query=new PlaceImageBatch.Query(owner,List.of(card));
    QueryNeutralPlaceImagesService service(){return new QueryNeutralPlaceImagesService(tx,store,access,images,"https://cdn.pinpop.test");}
    @Test void everyBasicCardMustExistBeforeOptionalImageReads(){
        when(store.ownedActive(any(),any())).thenReturn(List.of());assertThat(service().query(query,true)).isEqualTo(QueryNeutralPlaceImagesUseCase.Rejected.NOT_FOUND);verifyNoInteractions(access,images);
    }
    @Test void naverHeaderIsRequiredAndLegacyCannotEnterNeutralRequest(){
        when(store.ownedActive(any(),any())).thenReturn(List.of(new NeutralImageOwnerStore.Card(card,"NAVER",epoch,binding)));
        assertThat(service().query(query,false)).isEqualTo(QueryNeutralPlaceImagesUseCase.Rejected.CONTRACT_REQUIRED);
        when(store.ownedActive(any(),any())).thenReturn(List.of(new NeutralImageOwnerStore.Card(card,"KAKAO",null,null)));
        assertThat(service().query(query,true)).isEqualTo(QueryNeutralPlaceImagesUseCase.Rejected.CONTRACT_RETIRED);
        assertThat(service().query(query,false)).isEqualTo(QueryNeutralPlaceImagesUseCase.Legacy.INSTANCE);verifyNoInteractions(access,images);
    }
    @Test void basicEpochAndRightsErrorsNeverBecomeSkipped(){
        when(store.ownedActive(any(),any())).thenReturn(List.of(new NeutralImageOwnerStore.Card(card,"NAVER",epoch,binding)));
        when(access.state(owner)).thenThrow(new NeutralPlaceAccessUseCase.Rejected(NeutralPlaceAccessUseCase.Code.PLACE_DATA_EPOCH_CHANGED));
        assertThat(service().query(query,true)).isEqualTo(QueryNeutralPlaceImagesUseCase.Rejected.EPOCH_CHANGED);
        doThrow(new NeutralPlaceAccessUseCase.Rejected(NeutralPlaceAccessUseCase.Code.PLACE_DATA_RIGHTS_UNAVAILABLE)).when(access).state(owner);
        assertThat(service().query(query,true)).isEqualTo(QueryNeutralPlaceImagesUseCase.Rejected.RIGHTS_UNAVAILABLE);verifyNoInteractions(images);
    }
    @Test void databaseFailureIsNotFoundOrSkippedNeither(){
        when(store.ownedActive(any(),any())).thenThrow(new IllegalStateException());assertThat(service().query(query,true)).isEqualTo(QueryNeutralPlaceImagesUseCase.Rejected.UNAVAILABLE);verifyNoInteractions(images);
    }
}
