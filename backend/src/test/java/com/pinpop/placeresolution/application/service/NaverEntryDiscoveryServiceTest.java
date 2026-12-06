package com.pinpop.placeresolution.application.service;

import static org.assertj.core.api.Assertions.*;
import static org.mockito.Mockito.*;
import static org.mockito.ArgumentMatchers.*;
import com.pinpop.placeresolution.application.port.out.discovery.PlaceDiscovery;
import com.pinpop.placeresolution.application.port.out.lookup.NaverPlaceLookupFailure.Diagnostic;
import com.pinpop.providerconcurrency.application.port.in.AdmissionLease;
import com.pinpop.placeresolution.domain.region.NaverRegionComparison;
import org.junit.jupiter.api.Test;
import java.util.List;
import java.math.BigDecimal;
import java.util.concurrent.atomic.AtomicInteger;

class NaverEntryDiscoveryServiceTest {
    @Test void instagramOcrUsesLocalityOnlyForRetrievalAndKeepsDistinctExactBranches() {
        var dispatcher = mock(NaverDiscoveryDispatcher.class);
        var near = place("두모망 본점", "서울 마포구 양화로 10");
        var elsewhere = place("두모망 본점", "서울 서대문구 연희로 10");
        var wrongBranch = place("두모망 별관", "서울 마포구 양화로 11");
        when(dispatcher.dispatch(any(), eq(PlaceDiscovery.Kind.NAMED_SEARCH), eq("합정 두모망"), isNull(), anyLong(), any(), any()))
                .thenReturn(delivered(near, elsewhere, wrongBranch, near));
        var service = new NaverEntryDiscoveryService(dispatcher);
        var result = service.discoverOcr(mock(AdmissionLease.class), "두모망", "본점", null, null, "합정", false,
                Long.MAX_VALUE, () -> false, () -> true, ignored -> false);
        assertThat(result.candidates()).extracting(NaverEntryDiscoveryService.Candidate::place)
                .containsExactly(near, elsewhere);
        assertThat(result.candidates()).allSatisfy(candidate ->
                assertThat(candidate.region()).isEqualTo(NaverRegionComparison.Match.NOT_CONSTRAINED));
        assertThat(result.counts().duplicateIdentity()).isOne();
        verify(dispatcher).dispatch(any(), eq(PlaceDiscovery.Kind.NAMED_SEARCH), eq("합정 두모망"), isNull(), anyLong(), any(), any());
        verifyNoMoreInteractions(dispatcher);
    }

    @Test void instagramOcrRejectsExplicitDistrictConflictWithOrWithoutFirstLevel() {
        var dispatcher = mock(NaverDiscoveryDispatcher.class);
        var supported = place("두모망", "서울 마포구 양화로 10");
        var conflict = place("두모망", "서울 서대문구 연희로 10");
        when(dispatcher.dispatch(any(), eq(PlaceDiscovery.Kind.NAMED_SEARCH), eq("마포구 두모망"), isNull(), anyLong(), any(), any()))
                .thenReturn(delivered(conflict, supported));
        var result = new NaverEntryDiscoveryService(dispatcher).discoverOcr(mock(AdmissionLease.class),
                "두모망", null, "마포구", null, "마포구", false, Long.MAX_VALUE, () -> false, () -> true, ignored -> false);
        assertThat(result.candidates()).extracting(NaverEntryDiscoveryService.Candidate::place).containsExactly(supported);
    }

    @Test void instagramOcrNameOnlyDoesNotRetryAnEmptyOrFailedSearch() {
        var dispatcher = mock(NaverDiscoveryDispatcher.class);
        var failure = new Diagnostic(Diagnostic.Stage.NAVER_LOCAL, Diagnostic.Code.TRANSPORT_TIMEOUT, true);
        when(dispatcher.dispatch(any(), eq(PlaceDiscovery.Kind.NAMED_SEARCH), eq("두모망"), isNull(), anyLong(), any(), any()))
                .thenReturn(delivered(), new PlaceDiscovery.Failed(failure));
        var service = new NaverEntryDiscoveryService(dispatcher);
        var lease = mock(AdmissionLease.class);
        assertThat(service.discoverOcr(lease, "두모망", null, null, null, null, false,
                Long.MAX_VALUE, () -> false, () -> true, ignored -> false).outcome())
                .isEqualTo(NaverEntryDiscoveryService.Outcome.ZERO_RESULTS);
        assertThat(service.discoverOcr(lease, "두모망", null, null, null, null, false,
                Long.MAX_VALUE, () -> false, () -> true, ignored -> false).diagnostic()).isEqualTo(failure);
        verify(dispatcher, times(2)).dispatch(any(), eq(PlaceDiscovery.Kind.NAMED_SEARCH), eq("두모망"), isNull(), anyLong(), any(), any());
        verifyNoMoreInteractions(dispatcher);
    }

    @Test void nameOnlyEntryKeepsDecoratedProviderNameWithoutInventingARegion() {
        var dispatcher=mock(NaverDiscoveryDispatcher.class);
        var observed=place("반지공방 아뜰리에호수 대구","대구 중구 동성로 20");
        when(dispatcher.dispatch(any(),eq(PlaceDiscovery.Kind.NAMED_SEARCH),eq("아뜰리에호수"),isNull(),anyLong(),any()))
            .thenReturn(delivered(observed));

        var result=new NaverEntryDiscoveryService(dispatcher).discover(mock(AdmissionLease.class),"아뜰리에호수",null,null,null,null,Long.MAX_VALUE,()->false);

        assertThat(result.candidates()).singleElement().satisfies(candidate->{
            assertThat(candidate.place().name()).isEqualTo(observed.name());
            assertThat(candidate.region()).isEqualTo(NaverRegionComparison.Match.NOT_CONSTRAINED);
        });
        assertThat(result.observed()).isOne();
        assertThat(result.counts().total()).isZero();
        verify(dispatcher,times(1)).dispatch(any(),eq(PlaceDiscovery.Kind.NAMED_SEARCH),eq("아뜰리에호수"),isNull(),anyLong(),any());
    }

    @Test void nameOnlyEntryPrefersExactNameOverContainedNamesRegardlessOfOrder() {
        var exact=place("아뜰리에호수","대구 중구 동성로 21");
        var decorated=place("반지공방 아뜰리에호수 대구","대구 중구 동성로 20");
        for(boolean reverse:List.of(false,true)) {
            var dispatcher=mock(NaverDiscoveryDispatcher.class);
            when(dispatcher.dispatch(any(),eq(PlaceDiscovery.Kind.NAMED_SEARCH),eq("아뜰리에호수"),isNull(),anyLong(),any()))
                .thenReturn(reverse?delivered(decorated,exact):delivered(exact,decorated));

            var result=new NaverEntryDiscoveryService(dispatcher).discover(mock(AdmissionLease.class),"아뜰리에호수",null,null,null,null,Long.MAX_VALUE,()->false);

            assertThat(result.candidates()).singleElement().satisfies(candidate->{
                assertThat(candidate.place().name()).isEqualTo(exact.name());
                assertThat(candidate.region()).isEqualTo(NaverRegionComparison.Match.NOT_CONSTRAINED);
            });
            assertThat(result.observed()).isEqualTo(2);
            assertThat(result.counts().total()).isOne();
            verify(dispatcher,times(1)).dispatch(any(),eq(PlaceDiscovery.Kind.NAMED_SEARCH),eq("아뜰리에호수"),isNull(),anyLong(),any());
        }
    }

    @Test void fallbackCanUseTheCaptionsExplicitTownEvenWhenTheRoadDoesNotMatch() {
        var dispatcher=mock(NaverDiscoveryDispatcher.class);
        var place=new PlaceDiscovery.Place("키츠네","대구 중구 다른길 20","대구 중구 덕산동 200",null,null,null,null,null);
        when(dispatcher.dispatch(any(),eq(PlaceDiscovery.Kind.NAMED_SEARCH),anyString(),nullable(String.class),anyLong(),any())).thenReturn(delivered(place));
        var result=new NaverEntryDiscoveryService(dispatcher).discover(mock(AdmissionLease.class),"키츠네",null,"대구 중구 달구벌대로 2109-17","덕산동",null,Long.MAX_VALUE,()->false);
        assertThat(result.candidates()).hasSize(1);assertThat(result.counts().total()).isZero();
    }
    @Test void exactRoadAddressWinsOverAnotherContainedNameOnTheSameRoadRegardlessOfOrder() {
        var exact=new PlaceDiscovery.Place("키츠네","대구광역시 중구 달구벌대로 2109-17 1층","대구광역시 중구 덕산동 127-10 1층",null,null,null,null,null);
        var other=new PlaceDiscovery.Place("메종키츠네 더현대 대구","대구광역시 중구 달구벌대로 2077 더현대 대구 5층","대구광역시 중구 계산동2가 200 더현대 대구 5층",null,null,null,null,null);
        for(boolean reverse:List.of(false,true)) {
            var result=named("키츠네",null,"대구 중구 달구벌대로 2109-17",reverse?new PlaceDiscovery.Place[]{other,exact}:new PlaceDiscovery.Place[]{exact,other});
            assertThat(result.candidates()).singleElement().satisfies(c->assertThat(c.place().name()).isEqualTo("키츠네"));
            assertThat(result.observed()).isEqualTo(2);assertThat(result.counts().total()).isOne();
            assertThat(result.outcome()).isEqualTo(NaverEntryDiscoveryService.Outcome.CANDIDATES);
        }
    }
    @Test void exactLotAndExplicitUnitArePreferredWithoutPromotingMissingOrDifferentUnits() {
        var result=named("키츠네",null,"대구 중구 덕산동 127-10 1층 101호",
            place("키츠네","대구 중구 덕산동 127-10 2층 201호"),place("키츠네","대구 중구 덕산동 127-10"),place("키츠네","대구 중구 덕산동 127-10 1층 101호"));
        assertThat(result.candidates()).singleElement().satisfies(c->assertThat(c.place().lotAddress()).endsWith("1층 101호"));
        assertThat(result.observed()).isEqualTo(3);assertThat(result.counts().total()).isEqualTo(2);
    }
    @Test void missingExactAddressFallsBackToTheRoadOrTownAndThenPrefersAnExactName() {
        var road=named("키츠네",null,"대구 중구 달구벌대로 2109-17",
            new PlaceDiscovery.Place("메종키츠네 더현대 대구","대구 중구 달구벌대로 2077",null,null,null,null,null,null),
            new PlaceDiscovery.Place("키츠네","대구 중구 달구벌대로 2108",null,null,null,null,null,null),
            new PlaceDiscovery.Place("키츠네","대구 중구 동성로 20",null,null,null,null,null,null));
        assertThat(road.candidates()).singleElement().satisfies(c->assertThat(c.place().roadAddress()).endsWith("2108"));
        assertThat(road.observed()).isEqualTo(3);assertThat(road.counts().total()).isEqualTo(2);
        var town=named("키츠네",null,"대구 중구 덕산동 127-10",place("메종키츠네","대구 중구 덕산동 200"));
        assertThat(town.candidates()).hasSize(1);
        assertThat(named("키츠네",null,"대구 중구 달구벌대로 2109-17",new PlaceDiscovery.Place("키츠네","대구 중구 동성로 20",null,null,null,null,null,null)).candidates()).isEmpty();
    }
    @Test void addressPriorityComesBeforeExactNameAndNeverOverridesAnExplicitBranch() {
        var broad=new PlaceDiscovery.Place("반지공방 아뜰리에호수 대구","대구 중구 동성로 20",null,null,null,null,null,null);
        var exactName=new PlaceDiscovery.Place("아뜰리에호수","대구 중구 동성로 21",null,null,null,null,null,null);
        var result=named("아뜰리에호수",null,"대구 중구 동성로 20",exactName,broad);
        assertThat(result.candidates()).singleElement().satisfies(c->assertThat(c.place().name()).isEqualTo(broad.name()));
        assertThat(named("아뜰리에호수","성수점","대구 중구 동성로 20",broad).candidates()).isEmpty();
    }
    @Test void trulyAmbiguousExactAddressesAreNotReducedToTheFirstResult() {
        var result=named("키츠네",null,"대구 중구 덕산동 127-10",place("키츠네","대구 중구 덕산동 127-10 1층"),place("키츠네","대구 중구 덕산동 127-10 2층"));
        assertThat(result.candidates()).hasSize(2);assertThat(result.counts().total()).isZero();
    }
    private static NaverEntryDiscoveryService.Lookup named(String name,String branch,String address,PlaceDiscovery.Place... places) {
        var dispatcher=mock(NaverDiscoveryDispatcher.class);
        when(dispatcher.dispatch(any(),eq(PlaceDiscovery.Kind.NAMED_SEARCH),anyString(),nullable(String.class),anyLong(),any())).thenReturn(delivered(places));
        var result=new NaverEntryDiscoveryService(dispatcher).discover(mock(AdmissionLease.class),name,branch,address,"대구",null,Long.MAX_VALUE,()->false);
        assertThat(result.observed()).isEqualTo(result.candidates().size()+result.counts().total());
        verify(dispatcher,times(1)).dispatch(any(),eq(PlaceDiscovery.Kind.NAMED_SEARCH),anyString(),nullable(String.class),anyLong(),any());
        return result;
    }
    @Test void containedSourceNameKeepsDecoratedCandidateButStillRejectsConflictingAddressAndBranch() {
        var dispatcher=mock(NaverDiscoveryDispatcher.class);var lease=mock(AdmissionLease.class);
        var local=place("반지공방 아뜰리에호수 대구","대구 중구 공평동 82-8");
        when(dispatcher.dispatch(any(),eq(PlaceDiscovery.Kind.NAMED_SEARCH),anyString(),anyString(),anyLong(),any())).thenReturn(delivered(local));
        var service=new NaverEntryDiscoveryService(dispatcher);
        var result=service.discover(lease,"아뜰리에호수",null,"대구 중구 공평동 82-8","대구",null,Long.MAX_VALUE,()->false);
        assertThat(result.outcome()).isEqualTo(NaverEntryDiscoveryService.Outcome.CANDIDATES);
        assertThat(result.candidates()).singleElement().satisfies(candidate->assertThat(candidate.place().name()).isEqualTo(local.name()));
        assertThat(result.counts().total()).isZero();
        var branch=service.discover(lease,"아뜰리에호수","성수점","대구 중구 공평동 82-8","대구",null,Long.MAX_VALUE,()->false);
        assertThat(branch.outcome()).isEqualTo(NaverEntryDiscoveryService.Outcome.FILTERED_OUT);
        var address=service.discover(lease,"아뜰리에호수",null,"서울 성동구 성수동 1","서울",null,Long.MAX_VALUE,()->false);
        assertThat(address.outcome()).isEqualTo(NaverEntryDiscoveryService.Outcome.FILTERED_OUT);
        assertThat(address.counts().regionAddressConflict()).isOne();
    }
    @Test void namedEnglishLabelKeepsTheProviderNameAndRejectsAnotherBranchOrAddress() {
        var dispatcher=mock(NaverDiscoveryDispatcher.class);var lease=mock(AdmissionLease.class);
        var local=place("이지지 커피(egg coffee)","대구 중구 동덕로 84-7");
        when(dispatcher.dispatch(any(),eq(PlaceDiscovery.Kind.NAMED_SEARCH),anyString(),anyString(),anyLong(),any())).thenReturn(delivered(local));
        var service=new NaverEntryDiscoveryService(dispatcher);
        var result=service.discover(lease,"이지지커피",null,"대구 중구 동덕로 84-7","대구",null,Long.MAX_VALUE,()->false);
        assertThat(result.outcome()).isEqualTo(NaverEntryDiscoveryService.Outcome.CANDIDATES);
        assertThat(result.candidates()).singleElement().satisfies(candidate->{
            assertThat(candidate.place().name()).isEqualTo("이지지 커피(egg coffee)");
            assertThat(candidate.region()).isEqualTo(NaverRegionComparison.Match.MATCHED);
        });
        assertThat(result.observed()).isOne();assertThat(result.counts().total()).isZero();
        var branch=service.discover(lease,"이지지커피","성수점","대구 중구 동덕로 84-7","대구",null,Long.MAX_VALUE,()->false);
        assertThat(branch.outcome()).isEqualTo(NaverEntryDiscoveryService.Outcome.FILTERED_OUT);
        assertThat(branch.counts().regionMismatch()).isOne();
        var address=service.discover(lease,"이지지커피",null,"서울 성동구 성수동 1","서울",null,Long.MAX_VALUE,()->false);
        assertThat(address.outcome()).isEqualTo(NaverEntryDiscoveryService.Outcome.FILTERED_OUT);
        assertThat(address.counts().regionAddressConflict()).isOne();
    }
    @Test void namedExactRoadBuildingOverridesTownNicknameButNeverAnExplicitBranchMismatch() {
        var dispatcher=mock(NaverDiscoveryDispatcher.class);var lease=mock(AdmissionLease.class);
        var local=new PlaceDiscovery.Place("언덕집 대구교동점","대구광역시 중구 동성로12길 82 언덕집","대구광역시 중구 공평동 100-1 언덕집",null,null,null,null,null);
        when(dispatcher.dispatch(any(),eq(PlaceDiscovery.Kind.NAMED_SEARCH),anyString(),anyString(),anyLong(),any())).thenReturn(delivered(local));
        var result=new NaverEntryDiscoveryService(dispatcher).discover(lease,"언덕집",null,"대구 중구 동성로12길 82","대구 중구 교동",null,Long.MAX_VALUE,()->false);
        assertThat(result.outcome()).isEqualTo(NaverEntryDiscoveryService.Outcome.CANDIDATES);
        assertThat(result.candidates()).singleElement().satisfies(candidate->assertThat(candidate.region()).isEqualTo(NaverRegionComparison.Match.MATCHED));
        verify(dispatcher,times(1)).dispatch(eq(lease),eq(PlaceDiscovery.Kind.NAMED_SEARCH),eq("언덕집 대구 중구"),eq("대구 중구 동성로12길 82"),anyLong(),any());
        var wrongBranch=new NaverEntryDiscoveryService(dispatcher).discover(lease,"언덕집","성수점","대구 중구 동성로12길 82","대구 중구 교동",null,Long.MAX_VALUE,()->false);
        assertThat(wrongBranch.outcome()).isEqualTo(NaverEntryDiscoveryService.Outcome.FILTERED_OUT);
        assertThat(wrongBranch.candidates()).isEmpty();
    }
    @Test void sameDiscoveredNameWithTwoMatchingListingsNeverChoosesTheFirstPrivateLink() {
        var dispatcher=mock(NaverDiscoveryDispatcher.class);var lease=mock(AdmissionLease.class);
        var first=new PlaceDiscovery.Place("카페든",null,"대구 중구 공평동 82-8",null,null,null,"https://map.naver.com/p/entry/place/11","11");
        var second=new PlaceDiscovery.Place("카페든",null,"대구 중구 공평동 82-8",null,null,null,"https://map.naver.com/p/entry/place/22","22");
        when(dispatcher.dispatch(any(),eq(PlaceDiscovery.Kind.ADDRESS_CANDIDATES),anyString(),anyString(),anyLong(),any())).thenReturn(delivered(first,second));
        when(dispatcher.dispatch(any(),eq(PlaceDiscovery.Kind.NAMED_SEARCH),anyString(),isNull(),anyLong(),any())).thenReturn(delivered(place("카페든","대구 중구 공평동 82-8")));
        var r=new NaverEntryDiscoveryService(dispatcher).discover(lease,null,null,"대구 중구 공평동 82-8",null,"카페",Long.MAX_VALUE,()->false);
        assertThat(r.candidates()).hasSize(1);assertThat(r.candidates().getFirst().serpMapLink()).isFalse();assertThat(r.candidates().getFirst().place().observedPlaceUrl()).isNull();
        verify(dispatcher,times(1)).dispatch(any(),eq(PlaceDiscovery.Kind.NAMED_SEARCH),anyString(),isNull(),anyLong(),any());
    }
    @Test void duplicateLocalTupleWithALinkOnlyOnAnotherDiscoveryNeverLosesTheCandidate() {
        for(boolean linkedFirst:List.of(false,true)) {
            var dispatcher=mock(NaverDiscoveryDispatcher.class);var lease=mock(AdmissionLease.class);
            var plain=new PlaceDiscovery.Place("카페든",null,"대구 중구 공평동 82-8",null,null,null,null,null);
            var linked=new PlaceDiscovery.Place("카페 든",null,"대구 중구 공평동 82-8",null,null,null,"https://map.naver.com/p/entry/place/11","11");
            when(dispatcher.dispatch(any(),eq(PlaceDiscovery.Kind.ADDRESS_CANDIDATES),anyString(),anyString(),anyLong(),any())).thenReturn(linkedFirst?delivered(linked,plain):delivered(plain,linked));
            when(dispatcher.dispatch(any(),eq(PlaceDiscovery.Kind.NAMED_SEARCH),anyString(),isNull(),anyLong(),any())).thenReturn(delivered(place("카페든","대구 중구 공평동 82-8")));
            var result=new NaverEntryDiscoveryService(dispatcher).discover(lease,null,null,"대구 중구 공평동 82-8",null,"카페",Long.MAX_VALUE,()->false);
            assertThat(result.outcome()).isEqualTo(NaverEntryDiscoveryService.Outcome.CANDIDATES);assertThat(result.candidates()).hasSize(1);
            assertThat(result.observed()).isEqualTo(2);assertThat(result.counts().duplicateIdentity()).isOne();
            var candidate=result.candidates().getFirst();assertThat(candidate.place().name()).isEqualTo("카페든");
            assertThat(candidate.serpMapLink()).isEqualTo(linkedFirst);
            assertThat(candidate.place().observedPlaceUrl()).isEqualTo(linkedFirst?linked.observedPlaceUrl():null);
            assertThat(result.counts().total()+result.candidates().size()).isEqualTo(2);
            verify(dispatcher,times(2)).dispatch(any(),eq(PlaceDiscovery.Kind.NAMED_SEARCH),anyString(),isNull(),anyLong(),any());
        }
    }
    @Test void aLaterAmbiguousNameCannotDonateItsUrlToAnEarlierUnlinkedUniqueName() {
        var dispatcher=mock(NaverDiscoveryDispatcher.class);var lease=mock(AdmissionLease.class);
        var unique=new PlaceDiscovery.Place("카페든 공평점",null,"대구 중구 공평동 82-8",null,null,null,null,null);
        var ambiguous=new PlaceDiscovery.Place("카페든",null,"대구 중구 공평동 82-8",null,null,null,"https://map.naver.com/p/entry/place/11","11");
        var first=place("카페든 공평점","대구 중구 공평동 82-8");var second=place("카페든 중앙점","대구 중구 공평동 82-8");
        when(dispatcher.dispatch(any(),eq(PlaceDiscovery.Kind.ADDRESS_CANDIDATES),anyString(),anyString(),anyLong(),any())).thenReturn(delivered(unique,ambiguous));
        when(dispatcher.dispatch(any(),eq(PlaceDiscovery.Kind.NAMED_SEARCH),eq("카페든 공평점 대구 중구"),isNull(),anyLong(),any())).thenReturn(delivered(first));
        when(dispatcher.dispatch(any(),eq(PlaceDiscovery.Kind.NAMED_SEARCH),eq("카페든 대구 중구"),isNull(),anyLong(),any())).thenReturn(delivered(first,second));
        var result=new NaverEntryDiscoveryService(dispatcher).discover(lease,null,null,"대구 중구 공평동 82-8",null,"카페",Long.MAX_VALUE,()->false);
        assertThat(result.outcome()).isEqualTo(NaverEntryDiscoveryService.Outcome.CANDIDATES);assertThat(result.candidates()).hasSize(2);
        assertThat(result.candidates()).allSatisfy(c->{assertThat(c.serpMapLink()).isFalse();assertThat(c.place().observedPlaceUrl()).isNull();});
        assertThat(result.observed()).isEqualTo(3);assertThat(result.counts().duplicateIdentity()).isOne();
        assertThat(result.counts().total()+result.candidates().size()).isEqualTo(3);
    }
    @Test void unqueryableChildNeverDiscardsAnotherNamesVerifiedCandidatesRegardlessOfOrder() {
        for(boolean longFirst:List.of(false,true)) {
            var dispatcher=mock(NaverDiscoveryDispatcher.class);String longName="가".repeat(180);
            var shortPlace=place("카페든","대구 중구 공평동 82-8");var longPlace=place(longName,"대구 중구 공평동 82-8");
            when(dispatcher.dispatch(any(),eq(PlaceDiscovery.Kind.ADDRESS_CANDIDATES),anyString(),anyString(),anyLong(),any())).thenReturn(longFirst?delivered(longPlace,shortPlace):delivered(shortPlace,longPlace));
            when(dispatcher.dispatch(any(),eq(PlaceDiscovery.Kind.NAMED_SEARCH),eq("카페든 대구 중구"),isNull(),anyLong(),any())).thenReturn(delivered(shortPlace));
            var r=new NaverEntryDiscoveryService(dispatcher).discover(mock(AdmissionLease.class),null,null,"대구 중구 공평동 82-8",null,"카페",Long.MAX_VALUE,()->false);
            assertThat(r.candidates()).hasSize(1);assertThat(r.observed()).isOne();verify(dispatcher,times(1)).dispatch(any(),eq(PlaceDiscovery.Kind.NAMED_SEARCH),anyString(),isNull(),anyLong(),any());
        }
        var dispatcher=mock(NaverDiscoveryDispatcher.class);
        when(dispatcher.dispatch(any(),eq(PlaceDiscovery.Kind.ADDRESS_CANDIDATES),anyString(),anyString(),anyLong(),any())).thenReturn(delivered(place("가".repeat(180),"대구 중구 공평동 82-8")));
        var r=new NaverEntryDiscoveryService(dispatcher).discover(mock(AdmissionLease.class),null,null,"대구 중구 공평동 82-8",null,"카페",Long.MAX_VALUE,()->false);
        assertThat(r.outcome()).isEqualTo(NaverEntryDiscoveryService.Outcome.QUERY_TOO_LONG);verify(dispatcher,never()).dispatch(any(),eq(PlaceDiscovery.Kind.NAMED_SEARCH),anyString(),isNull(),anyLong(),any());
    }
    @Test void childDeadlinePreservesAlreadyObservedPartitionEvenWhenEveryDocumentWasRejected() {
        for(boolean retain:List.of(false,true)) {
            var dispatcher=mock(NaverDiscoveryDispatcher.class);long deadline=System.nanoTime()+3_000_000_000L;
            when(dispatcher.dispatch(any(),eq(PlaceDiscovery.Kind.ADDRESS_CANDIDATES),anyString(),anyString(),anyLong(),any())).thenReturn(delivered(place("카페든","대구 중구 공평동 82-8"),place("다음","대구 중구 공평동 82-8")));
            when(dispatcher.dispatch(any(),eq(PlaceDiscovery.Kind.NAMED_SEARCH),eq("카페든 대구 중구"),isNull(),anyLong(),any())).thenReturn(delivered(place("카페든",retain?"대구 중구 공평동 82-8":"대구 중구 공평동 99")));
            when(dispatcher.dispatch(any(),eq(PlaceDiscovery.Kind.NAMED_SEARCH),eq("다음 대구 중구"),isNull(),anyLong(),any())).thenReturn(new PlaceDiscovery.Cancelled());
            var r=new NaverEntryDiscoveryService(dispatcher).discoverSource(mock(AdmissionLease.class),null,null,
                    "대구 중구 공평동 82-8",null,"카페",deadline,()->false,()->true);
            assertThat(r.deadlineReached()).isTrue();assertThat(r.observed()).isOne();assertThat(r.outcome()).isEqualTo(retain?NaverEntryDiscoveryService.Outcome.CANDIDATES:NaverEntryDiscoveryService.Outcome.FILTERED_OUT);
            assertThat(r.counts().total()+r.candidates().size()).isOne();
        }
    }
    @Test void namedExactTownAddressExcludesWeakerAddressesAndKnownConflicts() {
        var dispatcher=mock(NaverDiscoveryDispatcher.class);var lease=mock(AdmissionLease.class);
        when(dispatcher.dispatch(eq(lease),eq(PlaceDiscovery.Kind.NAMED_SEARCH),eq("헤이트커피 대구 중구"),eq("대구 중구 교동 1"),anyLong(),any())).thenReturn(
                delivered(place("헤이트커피","대구 중구 교동 1"),place("헤이트커피","대구 중구 삼덕동 2"),new PlaceDiscovery.Place("헤이트커피","대구 중구 동성로 20",null,null,null,null,null,null),place("다른커피","대구 중구 교동 1")));
        var result=new NaverEntryDiscoveryService(dispatcher).discover(lease,"헤이트커피",null,"대구 중구 교동 1",null,null,Long.MAX_VALUE,()->false);
        assertThat(result.candidates()).hasSize(1);assertThat(result.filtered()).isEqualTo(3);assertThat(result.observed()).isEqualTo(4);
        assertThat(result.candidates().stream().map(NaverEntryDiscoveryService.Candidate::region)).containsExactly(NaverRegionComparison.Match.MATCHED);
        verify(dispatcher,times(1)).dispatch(any(),any(),any(),any(),anyLong(),any());
    }
    @Test void addressWithoutCategoryUsesOnlyTheAddressThenRechecksTheDiscoveredName() {
        for(String hint:new String[]{null,"","카페","카페 맛집","다른 단서"}) {
            var dispatcher=mock(NaverDiscoveryDispatcher.class);var lease=mock(AdmissionLease.class);
            String address="대구 중구 경상감영길 190 2층";
            var evidence=new PlaceDiscovery.Place("발견한 장소",address,null,"부동산",null,null,null,null);
            var local=new PlaceDiscovery.Place("발견한 장소",address,null,"술집>요리주점",null,null,null,null);
            when(dispatcher.dispatch(eq(lease),eq(PlaceDiscovery.Kind.ADDRESS_CANDIDATES),eq(address),eq(address),anyLong(),any())).thenReturn(delivered(evidence));
            when(dispatcher.dispatch(eq(lease),eq(PlaceDiscovery.Kind.NAMED_SEARCH),eq("발견한 장소 대구 중구"),isNull(),anyLong(),any())).thenReturn(delivered(local));
            var result=new NaverEntryDiscoveryService(dispatcher).discover(lease,null,null,address,"대구 교동",hint,Long.MAX_VALUE,()->false);
            assertThat(result.outcome()).isEqualTo(NaverEntryDiscoveryService.Outcome.CANDIDATES);
            assertThat(result.candidates()).singleElement().satisfies(c->{
                assertThat(c.place().providerCategoryRaw()).isEqualTo("술집>요리주점");
                assertThat(c.floor()).isEqualTo(NaverRegionComparison.Match.MATCHED);
            });
            assertThat(result.observed()).isOne();assertThat(result.counts().total()).isZero();
            verify(dispatcher,times(2)).dispatch(any(),any(),anyString(),nullable(String.class),anyLong(),any());
        }
    }
    @Test void addressCategoryEligibilityUsesLocalHierarchyAndNeverSerpCategoryOrName() {
        for(String category:new String[]{"카페,디저트>카페","음식점>한식","술집>요리주점","음식점>패밀리레스토랑","술집>바(BAR)","술집>이자카야","음식점>치킨","카페,디저트>베이커리","부동산>중개업","쇼핑>카페용품","문화>전시관","팝업스토어",null,"","카페&gt;용품"}) {
            boolean eligible=category!=null&&(category.startsWith("음식점>")||category.startsWith("술집>")||category.startsWith("카페,디저트>"));
            var dispatcher=mock(NaverDiscoveryDispatcher.class);String address="대구 중구 경상감영길 190 2층";
            var evidence=new PlaceDiscovery.Place("카페맛집",address,null,"카페",null,null,null,null);
            var local=new PlaceDiscovery.Place("카페맛집",address,null,category,null,null,null,null);
            when(dispatcher.dispatch(any(),eq(PlaceDiscovery.Kind.ADDRESS_CANDIDATES),anyString(),anyString(),anyLong(),any())).thenReturn(delivered(evidence));
            when(dispatcher.dispatch(any(),eq(PlaceDiscovery.Kind.NAMED_SEARCH),anyString(),isNull(),anyLong(),any())).thenReturn(delivered(local));
            var result=new NaverEntryDiscoveryService(dispatcher).discover(mock(AdmissionLease.class),null,null,address,null,null,Long.MAX_VALUE,()->false);
            assertThat(result.outcome()).as("category=%s",category).isEqualTo(eligible?NaverEntryDiscoveryService.Outcome.CANDIDATES:NaverEntryDiscoveryService.Outcome.FILTERED_OUT);
            assertThat(result.candidates()).hasSize(eligible?1:0);assertThat(result.observed()).isOne();
            assertThat(result.counts().regionMismatch()).isEqualTo(eligible?0:1);assertThat(result.counts().malformedDocument()).isZero();
            assertThat(result.counts().total()+result.candidates().size()).isOne();assertThat(result.diagnostic()).isNull();
        }
    }
    @Test void addressMixedCategoriesRetainEligibleCandidateAndAccountForAllLocalDocuments() {
        var dispatcher=mock(NaverDiscoveryDispatcher.class);String address="대구 중구 경상감영길 190 2층";
        var cafe=new PlaceDiscovery.Place("장소 교동점",address,null,"카페",null,null,null,null);
        var office=new PlaceDiscovery.Place("장소 중구점",address,null,"서비스>사무실",null,null,null,null);
        var wrongBuilding=new PlaceDiscovery.Place("장소 중앙점","대구 중구 경상감영길 191 2층",null,"음식점",null,null,null,null);
        when(dispatcher.dispatch(any(),eq(PlaceDiscovery.Kind.ADDRESS_CANDIDATES),anyString(),anyString(),anyLong(),any())).thenReturn(delivered(new PlaceDiscovery.Place("장소",address,null,null,null,null,null,null)));
        when(dispatcher.dispatch(any(),eq(PlaceDiscovery.Kind.NAMED_SEARCH),anyString(),isNull(),anyLong(),any())).thenReturn(delivered(office,cafe,wrongBuilding));
        var result=new NaverEntryDiscoveryService(dispatcher).discover(mock(AdmissionLease.class),null,null,address,null,null,Long.MAX_VALUE,()->false);
        assertThat(result.candidates()).singleElement().satisfies(c->assertThat(c.place()).isEqualTo(cafe));
        assertThat(result.observed()).isEqualTo(3);assertThat(result.counts().regionMismatch()).isOne();assertThat(result.counts().regionAddressConflict()).isOne();
        assertThat(result.counts().total()+result.candidates().size()).isEqualTo(3);
    }
    @Test void captionAddressKeepsEligibleLocalCategoriesInDiscoveryOrderAndRetainsExistingLimits() {
        var dispatcher = mock(NaverDiscoveryDispatcher.class);
        var lease = mock(AdmissionLease.class);
        String address = "대구 중구 경상감영길 190";
        var hotel = observed("장소 호텔", address, "숙박>관광호텔");
        var food = observed("장소 식당", address, "음식점>한식");
        var cafe = observed("장소 카페", address, "카페,디저트>카페");
        var exhibition = observed("전시관 교동점 미술관", address, "문화>미술관");
        var popup = observed("전시관 교동점 팝업", address, "쇼핑>팝업스토어");
        var otherHotel = observed("전시관 교동점 호텔", address, "숙박>호텔");
        when(dispatcher.dispatch(eq(lease), eq(PlaceDiscovery.Kind.ADDRESS_CANDIDATES), eq(address), eq(address), anyLong(), any()))
                .thenReturn(delivered(observed("장소", address, null), observed("전시관 교동점", address, null),
                        observed("세번째", address, "호텔"), observed("네번째", address, null)));
        when(dispatcher.dispatch(eq(lease), eq(PlaceDiscovery.Kind.NAMED_SEARCH), eq("장소 대구 중구"), isNull(), anyLong(), any()))
                .thenReturn(delivered(hotel, food, cafe, observed("장소 용품점", address, "호텔>호텔용품"),
                        observed("장소 지점", "대구 중구 경상감영길 191", "호텔")));
        when(dispatcher.dispatch(eq(lease), eq(PlaceDiscovery.Kind.NAMED_SEARCH), eq("전시관 교동점 대구 중구"), isNull(), anyLong(), any()))
                .thenReturn(delivered(exhibition, popup, otherHotel, exhibition, observed("전시관 중앙점", address, "호텔")));
        when(dispatcher.dispatch(eq(lease), eq(PlaceDiscovery.Kind.NAMED_SEARCH), eq("세번째 대구 중구"), isNull(), anyLong(), any()))
                .thenReturn(delivered(observed("세번째 호텔", address, null), observed("세번째 숙소", address, "숙박"),
                        observed("세번째 비즈니스호텔", address, "숙박&gt;비즈니스호텔"),
                        observed("세번째 카페", address, "카페"), observed("세번째 식당", address, "음식점")));

        var result = new NaverEntryDiscoveryService(dispatcher)
                .discoverSource(lease, null, null, address, null, "호텔", Long.MAX_VALUE, () -> false, () -> true);

        assertThat(result.outcome()).isEqualTo(NaverEntryDiscoveryService.Outcome.CANDIDATES);
        assertThat(result.candidates()).extracting(NaverEntryDiscoveryService.Candidate::place)
                .containsExactly(hotel, food, cafe, exhibition, popup);
        assertThat(result.observed()).isEqualTo(15);
        assertThat(result.counts().regionMismatch()).isEqualTo(4);
        assertThat(result.counts().regionAddressConflict()).isOne();
        assertThat(result.counts().duplicateIdentity()).isOne();
        assertThat(result.counts().candidateLimit()).isEqualTo(4);
        assertThat(result.counts().total()).isEqualTo(10);
        assertThat(result.limitReached()).isTrue();
        verify(dispatcher).dispatch(eq(lease), eq(PlaceDiscovery.Kind.ADDRESS_CANDIDATES), eq(address), eq(address), anyLong(), any());
        verify(dispatcher, times(3)).dispatch(eq(lease), eq(PlaceDiscovery.Kind.NAMED_SEARCH), anyString(), isNull(), anyLong(), any());
        verifyNoMoreInteractions(dispatcher);
    }
    @Test void addressSingletonEvidenceRequiresCompleteResponsesBeforeEligibilityFiltering() {
        String address = "대구 중구 경상감영길 190";
        var addressListing = observed("미술관", address, "카페");
        var gallery = observed("미술관", address, "문화,예술>미술관");
        var elsewhere = observed("미술관", "대구 중구 경상감영길 191", "문화,예술>미술관");
        var competitor = observed("서점", address, "쇼핑,유통>서점");
        var leisure = observed("미술관", address, "스포츠,오락>볼링장");
        var localTruncated = new PlaceDiscovery.Delivered(List.of(gallery), List.of(), 1, 0, null, 2);
        var localMalformed = new PlaceDiscovery.Delivered(List.of(gallery), List.of(), 2, 1, null);
        assertThat(addressResult(address, delivered(addressListing), delivered(gallery, elsewhere)).uniqueSourceAddress()).isTrue();
        assertThat(addressResult(address, delivered(addressListing), delivered(leisure)).uniqueSourceAddress()).isTrue();
        for (var local : List.of(localTruncated, localMalformed, delivered(gallery, competitor))) {
            var result = addressResult(address, delivered(addressListing), local);
            assertThat(result.candidates()).hasSize(1);
            assertThat(result.uniqueSourceAddress()).isFalse();
        }
        assertThat(addressResult(address, delivered(addressListing, addressListing), delivered(gallery)).uniqueSourceAddress()).isFalse();
        var decorated = observed("미술관 교동점", address, "문화,예술>미술관");
        assertThat(addressResult(address, delivered(addressListing), delivered(decorated)).uniqueSourceAddress()).isFalse();
    }

    @Test void anotherListingWithConflictingRoadAndLotEvidenceIsNotADifferentBuilding() {
        String address = "서울 중구 태평로1가 1";
        String lot = "서울특별시 중구 태평로1가 1";
        String road = "서울특별시 중구 세종대로 1";
        var listing = new PlaceDiscovery.Place("미술관", road, lot, null, null, null, null, null);
        var gallery = new PlaceDiscovery.Place("미술관", road, lot, "문화,예술>미술관", null, null, null, null);
        var competitor = new PlaceDiscovery.Place("서점", road, "서울특별시 중구 태평로1가 2",
                "쇼핑,유통>서점", null, null, null, null);
        for (var result : List.of(addressResult(address, delivered(listing), delivered(gallery, competitor)),
                addressResult(address, delivered(observed("미술관", address, null)), delivered(gallery, competitor)))) {
            assertThat(result.candidates()).hasSize(1);
            assertThat(result.uniqueSourceAddress()).isFalse();
        }
    }

    @Test void incompatibleFloorOrUnitBetweenVerifiedListingAndLocalPreventsAutomaticSave() {
        String address = "서울 중구 태평로1가 1";
        String road = "서울특별시 중구 세종대로 1";
        for (var listing : List.of(observed("미술관", address + " 2층", null), observed("미술관", address, null))) {
            var gallery = new PlaceDiscovery.Place("미술관", road + " 3층 301호", address + " 3층 302호",
                    "문화,예술>미술관", null, null, null, null);
            var result = addressResult(address, delivered(listing), delivered(gallery));
            assertThat(result.candidates()).hasSize(1);
            assertThat(result.uniqueSourceAddress()).isFalse();
        }
        var listing = observed("미술관", address + " 2층", null);
        var gallery = observed("미술관", address + " 3층", "문화,예술>미술관");
        assertThat(addressResult(address, delivered(listing), delivered(gallery)).uniqueSourceAddress()).isFalse();
    }

    private static NaverEntryDiscoveryService.Lookup addressResult(String address,
            PlaceDiscovery.Delivered addressResult, PlaceDiscovery.Delivered local) {
        var dispatcher = mock(NaverDiscoveryDispatcher.class);
        when(dispatcher.dispatch(any(), eq(PlaceDiscovery.Kind.ADDRESS_CANDIDATES), eq(address), eq(address), anyLong(), any()))
                .thenReturn(addressResult);
        when(dispatcher.dispatch(any(), eq(PlaceDiscovery.Kind.NAMED_SEARCH), anyString(), isNull(), anyLong(), any()))
                .thenReturn(local);
        return new NaverEntryDiscoveryService(dispatcher).discoverSource(mock(AdmissionLease.class),
                null, null, address, null, null, Long.MAX_VALUE, () -> false, () -> true);
    }

    @Test void captionAddressCancellationBetweenLookupsDiscardsPreviouslyRetainedHotel() {
        var dispatcher = mock(NaverDiscoveryDispatcher.class);
        var cancelled = new java.util.concurrent.atomic.AtomicBoolean();
        String address = "대구 중구 경상감영길 190";
        when(dispatcher.dispatch(any(), eq(PlaceDiscovery.Kind.ADDRESS_CANDIDATES), eq(address), eq(address), anyLong(), any()))
                .thenReturn(delivered(observed("첫 장소", address, null), observed("둘째 장소", address, null)));
        when(dispatcher.dispatch(any(), eq(PlaceDiscovery.Kind.NAMED_SEARCH), eq("첫 장소 대구 중구"), isNull(), anyLong(), any()))
                .thenAnswer(invocation -> {
                    cancelled.set(true);
                    return delivered(observed("첫 장소", address, "숙박>호텔"));
                });

        var result = new NaverEntryDiscoveryService(dispatcher).discoverSource(mock(AdmissionLease.class),
                null, null, address, null, null, Long.MAX_VALUE, cancelled::get, () -> true);

        assertThat(result.outcome()).isEqualTo(NaverEntryDiscoveryService.Outcome.CANCELLED);
        assertThat(result.candidates()).isEmpty();
        verify(dispatcher, times(1)).dispatch(any(), eq(PlaceDiscovery.Kind.NAMED_SEARCH), anyString(), isNull(), anyLong(), any());
    }
    @Test void namedSearchKeepsNonFoodPlacesAndMissingCategory() {
        for(String category:new String[]{null,"문화>전시관","부동산"}) {
            var dispatcher=mock(NaverDiscoveryDispatcher.class);
            when(dispatcher.dispatch(any(),eq(PlaceDiscovery.Kind.NAMED_SEARCH),anyString(),nullable(String.class),anyLong(),any())).thenReturn(delivered(new PlaceDiscovery.Place("찾은 장소",null,"대구 중구 공평동 82-8",category,null,null,null,null)));
            var result=new NaverEntryDiscoveryService(dispatcher).discover(mock(AdmissionLease.class),"찾은 장소",null,"대구 중구 공평동 82-8",null,null,Long.MAX_VALUE,()->false);
            assertThat(result.candidates()).hasSize(1);
            verify(dispatcher,times(1)).dispatch(any(),any(),anyString(),nullable(String.class),anyLong(),any());
        }
    }
    @Test void sourceAddressUsesLocalCoreAndKeepsFloorConflictWithoutGeocoding() {
        var dispatcher=mock(NaverDiscoveryDispatcher.class);var lease=mock(AdmissionLease.class);var attempts=new AtomicInteger();
        var discovery=new PlaceDiscovery.Place("우드리버브","대구 중구 국채보상로102길 60 1층",null,"SERP category",null,null,"https://map.naver.com/p/entry/place/2014361488","2014361488");
        when(dispatcher.dispatch(eq(lease),eq(PlaceDiscovery.Kind.ADDRESS_CANDIDATES),eq("대구 중구 국채보상로102길 60 1층"),anyString(),anyLong(),any())).thenReturn(delivered(discovery));
        var local=new PlaceDiscovery.Place("우드리버브","대구광역시 중구 국채보상로102길 60 2층",null,"음식점>카페,디저트",null,"https://example.test",null,null);
        when(dispatcher.dispatch(eq(lease),eq(PlaceDiscovery.Kind.NAMED_SEARCH),eq("우드리버브 대구 중구"),isNull(),anyLong(),any())).thenReturn(delivered(local));
        var result=new NaverEntryDiscoveryService(dispatcher).discover(lease,null,null,"대구 중구 국채보상로102길 60 1층",null,"카페",Long.MAX_VALUE,()->false,()->{attempts.incrementAndGet();return true;});
        assertThat(result.outcome()).isEqualTo(NaverEntryDiscoveryService.Outcome.CANDIDATES);assertThat(result.candidates()).hasSize(1);
        var c=result.candidates().getFirst();assertThat(c.floor()).isEqualTo(NaverRegionComparison.Match.CONFLICTED);assertThat(c.place().providerCategoryRaw()).isEqualTo("음식점>카페,디저트");assertThat(c.place().roadAddress()).endsWith("2층");assertThat(c.place().coordinate()).isNull();assertThat(c.serpMapLink()).isTrue();
        assertThat(result.diagnostic()).isNull();assertThat(attempts).hasValue(1);verify(dispatcher,never()).dispatch(any(),eq(PlaceDiscovery.Kind.ADDRESS_LOCATION),anyString(),nullable(String.class),anyLong(),any());
    }
    @Test void distinctDiscoveryNamesAreLimitedToThreeAndChildFailurePreservesValidatedCandidatesAndCounts() {
        var dispatcher=mock(NaverDiscoveryDispatcher.class);var lease=mock(AdmissionLease.class);
        when(dispatcher.dispatch(any(),eq(PlaceDiscovery.Kind.ADDRESS_CANDIDATES),anyString(),anyString(),anyLong(),any())).thenReturn(delivered(place("카페든","대구 중구 공평동 82-8"),place("카페든","대구 중구 공평동 82-8"),place("둘째","대구 중구 공평동 82-8"),place("셋째","대구 중구 공평동 82-8"),place("넷째","대구 중구 공평동 82-8")));
        when(dispatcher.dispatch(any(),eq(PlaceDiscovery.Kind.NAMED_SEARCH),eq("카페든 대구 중구"),isNull(),anyLong(),any())).thenReturn(delivered(place("카페든","대구 중구 공평동 82-8"),place("카페든","대구 중구 공평동 82-8"),place("카페든","대구 중구 공평동 99")));
        var failure=new Diagnostic(Diagnostic.Stage.NAVER_LOCAL,Diagnostic.Code.TRANSPORT_TIMEOUT,true);
        when(dispatcher.dispatch(any(),eq(PlaceDiscovery.Kind.NAMED_SEARCH),eq("둘째 대구 중구"),isNull(),anyLong(),any())).thenReturn(new PlaceDiscovery.Failed(failure));
        when(dispatcher.dispatch(any(),eq(PlaceDiscovery.Kind.NAMED_SEARCH),eq("셋째 대구 중구"),isNull(),anyLong(),any())).thenReturn(delivered(new PlaceDiscovery.Place("셋째","대구 중구 동성로 20",null,null,null,null,null,null)));
        var result=new NaverEntryDiscoveryService(dispatcher).discover(lease,null,null,"대구 중구 공평동 82-8",null,"카페",Long.MAX_VALUE,()->false);
        assertThat(result.candidates()).hasSize(1);assertThat(result.observed()).isEqualTo(4);assertThat(result.counts().duplicateIdentity()).isOne();assertThat(result.counts().regionAddressConflict()).isOne();assertThat(result.counts().regionUnverifiable()).isOne();assertThat(result.diagnostic()).isEqualTo(failure);
        assertThat(result.observed()).isEqualTo(result.counts().total()+result.candidates().size());verify(dispatcher,times(3)).dispatch(any(),eq(PlaceDiscovery.Kind.NAMED_SEARCH),anyString(),isNull(),anyLong(),any());verify(dispatcher,never()).dispatch(any(),eq(PlaceDiscovery.Kind.ADDRESS_LOCATION),anyString(),nullable(String.class),anyLong(),any());
    }
    @Test void namedBranchConflictNeverFallsBackToAdditionalSearch() {
        var dispatcher=mock(NaverDiscoveryDispatcher.class);var lease=mock(AdmissionLease.class);
        when(dispatcher.dispatch(any(),eq(PlaceDiscovery.Kind.NAMED_SEARCH),anyString(),nullable(String.class),anyLong(),any())).thenReturn(delivered(place("스타벅스 대구역점","대구 중구 교동 1")));
        var result=new NaverEntryDiscoveryService(dispatcher).discover(lease,"스타벅스","교동점",null,"대구 중구",null,Long.MAX_VALUE,()->false);
        assertThat(result.outcome()).isEqualTo(NaverEntryDiscoveryService.Outcome.FILTERED_OUT);assertThat(result.candidates()).isEmpty();verify(dispatcher,times(1)).dispatch(any(),any(),any(),nullable(String.class),anyLong(),any());
    }
    @Test void missingLocalAuthorityCannotReturnTheSerpDiscoveryAsSelectable() {
        var dispatcher=mock(NaverDiscoveryDispatcher.class);
        when(dispatcher.dispatch(any(),eq(PlaceDiscovery.Kind.ADDRESS_CANDIDATES),anyString(),anyString(),anyLong(),any())).thenReturn(delivered(new PlaceDiscovery.Place("카페든",null,"대구 중구 공평동 82-8",null,null,null,"https://map.naver.com/p/entry/place/2050558048","2050558048")));
        var found=new NaverEntryDiscoveryService(dispatcher).discoverSource(mock(AdmissionLease.class),null,null,"대구 중구 공평동 82-8",null,"카페",Long.MAX_VALUE,()->false,()->false);
        assertThat(found.candidates()).isEmpty();assertThat(found.outcome()).isEqualTo(NaverEntryDiscoveryService.Outcome.UNAVAILABLE);verify(dispatcher,never()).dispatch(any(),eq(PlaceDiscovery.Kind.NAMED_SEARCH),anyString(),nullable(String.class),anyLong(),any());
    }
    private static PlaceDiscovery.Place observed(String name, String address, String category) {
        return new PlaceDiscovery.Place(name, address, null, category, null, null, null, null);
    }
    private static PlaceDiscovery.Place place(String name,String lot){return new PlaceDiscovery.Place(name,null,lot,"카페",new PlaceDiscovery.Coordinate(new BigDecimal("128.6"),new BigDecimal("35.87"),PlaceDiscovery.CoordinateKind.NAVER_POI),null,null,null);}
    private static PlaceDiscovery.Delivered delivered(PlaceDiscovery.Place... places){return new PlaceDiscovery.Delivered(List.of(places),List.of(),places.length,0,null);}
}
