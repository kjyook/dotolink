package com.pinpop.placeresolution.bookmarkimport;

import com.pinpop.placeresolution.application.port.in.*;
import com.pinpop.placeresolution.application.port.out.bookmarkimport.*;
import com.pinpop.placeresolution.application.service.bookmarkimport.NaverBookmarkImportService;
import java.time.*;
import java.util.*;
import java.util.concurrent.atomic.AtomicBoolean;
import org.junit.jupiter.api.*;
import static org.assertj.core.api.Assertions.*;
import static org.mockito.Mockito.*;
import static org.mockito.ArgumentMatchers.*;

class BookmarkImportResolutionTest {
    final UUID owner=UUID.randomUUID(),epoch=UUID.randomUUID();
    final BookmarkTokens tokens=mock(BookmarkTokens.class);
    final NeutralPlaceAccessUseCase access=mock(NeutralPlaceAccessUseCase.class);
    final NaverMapPlaceSearchUseCase searches=mock(NaverMapPlaceSearchUseCase.class);
    final NaverSelectionProofUseCase proofs=mock(NaverSelectionProofUseCase.class);
    final BookmarkAcquisition acquisition=mock(BookmarkAcquisition.class);
    final BookmarkImportTelemetry telemetry=mock(BookmarkImportTelemetry.class);
    final NaverBookmarkImportService service=new NaverBookmarkImportService(()->true,"test.v1",acquisition,tokens,access,searches,proofs,Clock.systemUTC(),System::nanoTime,Thread::sleep,telemetry);
    @BeforeEach void setup(){
        when(tokens.available()).thenReturn(true);when(access.state(owner)).thenReturn(new NeutralPlaceAccessUseCase.State(epoch,1,true,false));
        when(tokens.open(eq(owner),eq("item"),anyLong())).thenReturn(new BookmarkTokens.ItemClaims(1,owner,epoch,UUID.randomUUID(),UUID.randomUUID(),"합성카페","서울특별시 중구 세종대로 1",NaverBookmarkImportUseCase.Completeness.COMPLETE,NaverBookmarkImportUseCase.SelectionScope.COMPLETE_LIST,null,1,1,"test.v1","bookmark-import-match.v1",Instant.now(),Instant.now().plusSeconds(1800)));
    }
    NaverPlaceCandidate candidate(){
        var c=mock(NaverPlaceCandidate.class);when(c.name()).thenReturn("합성카페");when(c.roadAddress()).thenReturn("서울특별시 중구 세종대로 1");when(c.evidenceKind()).thenReturn(NaverPlaceCandidate.EvidenceKind.NAVER_LOCAL);
        when(c.identitySelection()).thenReturn(NaverPlaceCandidate.IdentitySelection.NEW);when(c.regionMatch()).thenReturn(NaverPlaceCandidate.Match.MATCHED);when(c.floorUnitMatch()).thenReturn(new NaverPlaceCandidate.FloorUnitMatch(NaverPlaceCandidate.Match.NOT_CONSTRAINED,NaverPlaceCandidate.Match.NOT_CONSTRAINED));return c;
    }
    NaverMapPlaceSearchUseCase.Response response(List<NaverMapPlaceSearchUseCase.Item> items){return new NaverMapPlaceSearchUseCase.Response("map-search.v3","NAVER_V1",epoch,UUID.randomUUID(),"OK",items,"selection",Instant.now().plusSeconds(300));}
    @Test void noMatchDifferentBranchAddressAndMultipleMatchesNeverMintSaveAuthorization(){
        var same=candidate();var other=candidate();when(other.roadAddress()).thenReturn("서울특별시 중구 세종대로 2");
        for(var items:List.<List<NaverMapPlaceSearchUseCase.Item>>of(List.of(),List.of(other),List.of(same,candidate()))){
            when(searches.search(any())).thenReturn(response(items));var result=service.resolve(owner,"item",Long.MAX_VALUE,()->false);assertThat(result.state()).isEqualTo(NaverBookmarkImportUseCase.ResolutionState.NEEDS_CHECK);assertThat(result.saveAuthorizationToken()).isNull();
        }
        verifyNoInteractions(proofs,acquisition);verify(tokens,never()).authorize(any(),any(),any(),any());
        verify(telemetry,times(3)).finished(eq(BookmarkImportTelemetry.Stage.LOCAL_PREPARATION),eq(BookmarkImportTelemetry.Outcome.NEEDS_CHECK),eq(BookmarkImportTelemetry.Reason.NO_UNIQUE_MATCH),anyLong(),eq(0));
    }
    @Test void identityRegionFloorOrUnitConflictCannotBeSelected(){
        for(int kind=0;kind<4;kind++){
            var c=candidate();if(kind==0)when(c.identitySelection()).thenReturn(NaverPlaceCandidate.IdentitySelection.CHOOSE_EXISTING_OR_NEW);
            if(kind==1)when(c.regionMatch()).thenReturn(NaverPlaceCandidate.Match.CONFLICTED);
            if(kind>=2)when(c.floorUnitMatch()).thenReturn(new NaverPlaceCandidate.FloorUnitMatch(kind==2?NaverPlaceCandidate.Match.CONFLICTED:NaverPlaceCandidate.Match.MATCHED,kind==3?NaverPlaceCandidate.Match.CONFLICTED:NaverPlaceCandidate.Match.MATCHED));
            when(searches.search(any())).thenReturn(response(List.of(c)));assertThat(service.resolve(owner,"item",Long.MAX_VALUE,()->false).state()).isEqualTo(NaverBookmarkImportUseCase.ResolutionState.NEEDS_CHECK);
        }verifyNoInteractions(proofs);
    }
    @Test void localPreparationDoesNotUseLooseMatchingToBypassExplicitBuildingOrFloorConflict() {
        var rights = mock(BookmarkDirectSaveAdmission.class);
        UUID approval = UUID.randomUUID();
        when(rights.localApproval("test.v1")).thenReturn(Optional.of(approval));
        var item = new BookmarkTokens.ItemClaims(2, owner, epoch, UUID.randomUUID(), UUID.randomUUID(),
                "합성카페", "서울특별시 중구 세종대로 1 2층", NaverBookmarkImportUseCase.Completeness.COMPLETE,
                NaverBookmarkImportUseCase.SelectionScope.COMPLETE_LIST, null, 1, 1, "test.v1",
                BookmarkTokens.DirectItemClaims.MATCHER, Instant.now(), Instant.now().plusSeconds(1800));
        var place = new com.pinpop.placeresolution.domain.bookmarkimport.NaverBookmarkPlace("902",
                com.pinpop.placeidentity.application.port.in.NaverPublicPlaceIdentity.fromProjection(item.name(), item.address(), null));
        var local = new BookmarkTokens.LocalItemClaims(new BookmarkTokens.DirectItemClaims(item, place), approval);
        when(tokens.openLocal(eq(owner), eq("local"), anyLong())).thenReturn(Optional.of(local));
        var localService = new NaverBookmarkImportService(() -> true, "test.v1", acquisition, tokens, access,
                searches, proofs, Clock.systemUTC(), System::nanoTime, millis -> {}, telemetry, rights, true);
        when(searches.searchBookmark(any(), any(), any())).thenAnswer(call -> {
            java.util.function.ToIntFunction<NaverPlaceObservation.Content> rank = call.getArgument(2);
            assertThat(rank.applyAsInt(localCandidate("서울특별시 중구 세종대로 2 3층 4층", null))).isZero();
            assertThat(rank.applyAsInt(localCandidate("서울특별시 중구 세종대로 1 2층", "서울특별시 중구 태평로1가 1 3층"))).isZero();
            assertThat(rank.applyAsInt(localCandidate("서울특별시 중구 세종대로 1 2층", null))).isEqualTo(2);
            return response(List.of());
        });
        assertThat(localService.resolve(owner, "local", Long.MAX_VALUE, () -> false).state())
                .isEqualTo(NaverBookmarkImportUseCase.ResolutionState.NEEDS_CHECK);
        verifyNoInteractions(proofs);
        verify(tokens, never()).authorizeLocal(any(), any(), any(), any());
    }

    private static NaverPlaceObservation.Content localCandidate(String road, String lot) {
        return new NaverPlaceObservation.Content("합성카페", null, NaverPlaceCandidate.LibraryCategory.CAFE,
                NaverPlaceCandidate.CATEGORY_POLICY_VERSION, road, lot, null, null, null, null,
                NaverPlaceCandidate.EvidenceKind.NAVER_LOCAL);
    }

    @Test void quotaStopsWithoutProofOrAuthorizationAndRetainsRetryAfter(){
        when(searches.search(any())).thenReturn(new NaverMapPlaceSearchUseCase.Rejected(NaverMapPlaceSearchUseCase.Code.SEARCH_CONCURRENCY_LIMITED,17));
        assertThatThrownBy(()->service.resolve(owner,"item",Long.MAX_VALUE,()->false)).isInstanceOfSatisfying(NaverBookmarkImportUseCase.Rejected.class,e->{assertThat(e.code()).isEqualTo(NaverBookmarkImportUseCase.Code.RATE_LIMITED);assertThat(e.retryAfterSeconds()).isEqualTo(17);});verifyNoInteractions(proofs,acquisition);
        verify(telemetry).finished(eq(BookmarkImportTelemetry.Stage.LOCAL_PREPARATION),eq(BookmarkImportTelemetry.Outcome.REJECTED),eq(BookmarkImportTelemetry.Reason.RATE_LIMITED),anyLong(),eq(0));
    }
    @Test void cancelledOrExpiredDispatchesNothingAndLateSearchCannotMintProof(){
        assertThatThrownBy(()->service.resolve(owner,"item",Long.MAX_VALUE,()->true)).isInstanceOf(NaverBookmarkImportUseCase.Rejected.class);
        assertThatThrownBy(()->service.resolve(owner,"item",System.nanoTime()-1,()->false)).isInstanceOf(NaverBookmarkImportUseCase.Rejected.class);verifyNoInteractions(searches,proofs);
        var cancelled=new AtomicBoolean();when(searches.search(any())).thenAnswer(c->{cancelled.set(true);return response(List.of(candidate()));});
        assertThatThrownBy(()->service.resolve(owner,"item",Long.MAX_VALUE,cancelled::get)).isInstanceOf(NaverBookmarkImportUseCase.Rejected.class);verifyNoInteractions(proofs);
    }
}
