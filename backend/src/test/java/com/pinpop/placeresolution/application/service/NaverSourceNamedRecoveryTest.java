package com.pinpop.placeresolution.application.service;

import com.pinpop.placeresolution.application.port.out.discovery.PlaceDiscovery;
import com.pinpop.placeresolution.application.port.out.diagnostics.PlaceExtractionDiagnostics.*;
import com.pinpop.placeresolution.domain.region.NaverNamedQueryPlan;
import com.pinpop.providerconcurrency.application.port.in.AdmissionLease;
import org.junit.jupiter.api.Test;
import java.util.List;
import java.util.ArrayList;
import java.util.concurrent.atomic.AtomicInteger;
import static org.assertj.core.api.Assertions.*;
import static org.mockito.Mockito.*;
import static org.mockito.ArgumentMatchers.*;

class NaverSourceNamedRecoveryTest {
    @Test void internalAttemptTotalsUseTheOutboundPortAndObserverFailureCannotChangeCandidates() {
        var diagnostics = mock(com.pinpop.placeresolution.application.port.out.diagnostics.PlaceExtractionDiagnostics.class);
        doThrow(new IllegalStateException("synthetic observer failure")).when(diagnostics).namedSearchAttempts(2, 1);
        var calls = new ArrayList<String>();
        var service = new NaverEntryDiscoveryService(dispatcher(calls, delivered(),
                delivered(place("산수다락", "대구 중구 교동 10"))), diagnostics);
        var result = service.discoverSource(mock(AdmissionLease.class), "산수다락", null,
                null, "대구", null, Long.MAX_VALUE, () -> false, () -> true);
        assertThat(result.candidates()).hasSize(1);
        assertThat(result.observed()).isOne();
        verify(diagnostics).namedSearchAttempts(2, 1);
        partition(result);
    }

    @Test void sourceRegionUsesOnlyThisAddressOrExplicitCityWithoutInferringATown() {
        String[][] cases = {
            {"서울 용산구 한강로 35-1", "부산", "서울 용산구 동문동 소주방"},
            {"수원시 영통구 교동 10", null, "수원시 영통구 동문동 소주방"},
            {"교동 10", "수원시 영통구", "수원시 동문동 소주방"},
            {null, "양평군 양평읍", "동문동 소주방"},
            {null, "교동", "동문동 소주방"}, {null, "합정역", "동문동 소주방"},
            {null, "중구", "동문동 소주방"}, {null, "대구 중구 교동", "대구 동문동 소주방"},
            {"대구 교동 10", "대구 중구", "대구 동문동 소주방"}
        };
        for (String[] c : cases) {
            var plan = NaverNamedQueryPlan.sourceEntry("동문동 소주방", c[0], c[1]);
            assertThat(plan.query()).isEqualTo(c[2]);
            assertThat(plan.addressEvidence()).isEqualTo(c[0]); assertThat(plan.regionEvidence()).isEqualTo(c[1]);
        }
        assertThat(NaverNamedQueryPlan.entry("동문동 소주방",null,"교동").query()).isEqualTo("동문동 소주방 교동");
    }

    @Test void zeroSearchDropsRegionButPreservesOriginalStrongAddressValidation() {
        var calls = new ArrayList<String>();
        var dispatcher = dispatcher(calls, delivered(), delivered(
                place("동문동소주방", "부산 중구 교동 10"), place("동문동 소주방", "대구 중구 교동 10")));
        var result = source(dispatcher, "동문동 소주방", null, "대구 중구 교동 10", "교동");
        assertThat(calls).containsExactly("대구 중구 동문동 소주방", "동문동소주방");
        assertThat(result.observed()).isEqualTo(2); assertThat(result.candidates()).hasSize(1);
        assertThat(result.counts().regionAddressConflict()).isOne(); partition(result);
    }

    @Test void exactAndContainedNamesSurviveTheSameAddressTierInProviderOrder() {
        for (String address : new String[]{null, "서울 서대문구 연희로 10", "서울 서대문구 연희로 99"}) {
            var exact = place("프로토콜", "서울 서대문구 연희로 10");
            var branch = place("프로토콜 연희점", "서울 서대문구 연희로 10");
            for (boolean reverse : List.of(false,true)) {
                var values = reverse ? new PlaceDiscovery.Place[]{branch,exact} : new PlaceDiscovery.Place[]{exact,branch};
                var calls = new ArrayList<String>();
                var result = source(dispatcher(calls,delivered(values)), "프로토콜", null, address, null);
                assertThat(result.candidates()).extracting(c->c.place().name()).containsExactly(values[0].name(),values[1].name());
                assertThat(calls).hasSize(1); partition(result);
            }
        }
    }

    @Test void addressTierIgnoresSeparateBranchMetadataAndKeepsTheNameGuard() {
        var calls = new ArrayList<String>();
        var result = source(dispatcher(calls, delivered(place("프로토콜", "서울 서대문구 연희로 11"),
                place("프로토콜 연희점", "서울 서대문구 연희로 10"),
                place("다른업체", "서울 서대문구 연희로 10"))), "프로토콜", "연희점", "서울 서대문구 연희로 10", null);
        assertThat(result.candidates()).extracting(c->c.place().name()).containsExactly("프로토콜 연희점"); partition(result);
        var wrong = source(dispatcher(new ArrayList<>(),delivered(place("프로토콜 성수점", "서울 서대문구 연희로 10"))),
                "프로토콜", "연희점", "서울 서대문구 연희로 10", null);
        assertThat(wrong.candidates()).extracting(c->c.place().name()).containsExactly("프로토콜 성수점"); partition(wrong);
    }

    @Test void ordinaryFilteredResultsAndIdenticalNameQueryDoNotRetry() {
        var calls = new ArrayList<String>();
        source(dispatcher(calls, delivered(place("다른업체", "대구 중구 교동 10"))), "없는이름", null, null, "대구");
        assertThat(calls).hasSize(1);
        calls.clear(); source(dispatcher(calls,delivered()), "없는이름", null, null, null);
        assertThat(calls).containsExactly("없는이름");
    }

    @Test void secondPassHasItsOwnPublicDenominatorAndRechecksAuthorization() {
        var calls = new ArrayList<String>(); var authorizations = new AtomicInteger();
        var dispatcher = dispatcher(calls, delivered(),delivered(place("산수다락", "대구 중구 교동 10")));
        var result = new NaverEntryDiscoveryService(dispatcher).discoverSource(mock(AdmissionLease.class),
                "산수다락", null,null,"대구",null,Long.MAX_VALUE,()->false,()->authorizations.incrementAndGet()<2);
        assertThat(result.outcome()).isEqualTo(NaverEntryDiscoveryService.Outcome.UNAVAILABLE);
        assertThat(calls).hasSize(1); assertThat(authorizations).hasValue(2);
    }

    @Test void mixedLanguageAliasCanRecoverOnlyAtTheExactBuildingWithoutChangingNameOrBranch() {
        var calls = new ArrayList<String>();
        var result = source(dispatcher(calls, delivered(), delivered(place("플래드카페 서울숲", "서울 성동구 왕십리로 10"))),
                "플래드 PLAD",null,"서울 성동구 왕십리로 10",null);
        assertThat(calls).containsExactly("서울 성동구 플래드 PLAD", "플래드");
        assertThat(result.candidates()).hasSize(1); partition(result);
        var wrong = source(dispatcher(new ArrayList<>(),delivered(),delivered(place("플래드카페 성수점","서울 성동구 왕십리로 10"))),
                "플래드 PLAD","서울숲점","서울 성동구 왕십리로 10",null);
        assertThat(wrong.candidates()).extracting(c->c.place().name()).containsExactly("플래드카페 성수점"); partition(wrong);
    }

    @Test void explicitCityOrCountyConflictsDoNotNeedAnInferredProvinceOnEitherSearchPass() {
        for (boolean retry : List.of(false,true)) {
            for (String[] region : new String[][]{{"수원시","경기도 수원시 영통구 봉영로 10","경기도 용인시 기흥구 봉영로 10"},
                    {"양평군","경기도 양평군 양평읍 시민로 10","경기도 가평군 가평읍 시민로 10"}}) {
                var calls=new ArrayList<String>();
                var candidates=delivered(place("나무카페",region[2]),place("나무카페",region[1]));
                var result=source(dispatcher(calls,retry?new PlaceDiscovery.Result[]{delivered(),candidates}
                        :new PlaceDiscovery.Result[]{candidates}),"나무카페",null,retry&&region[0].endsWith("군")?region[1]:null,region[0]);
                assertThat(result.candidates()).extracting(c->c.place().roadAddress()).containsExactly(region[1]);
                assertThat(result.counts().regionAddressConflict()).isOne();
                assertThat(calls).hasSize(retry?2:1);partition(result);
            }
        }
        // Missing observed levels remain unknown, and the manual API keeps its previous policy.
        assertThat(NaverNamedQueryPlan.sourceAdministrativeConflict(null,"수원시","봉영로 10",null)).isFalse();
        var manual=new NaverEntryDiscoveryService(dispatcher(new ArrayList<>(),delivered(place("나무카페","경기도 용인시 봉영로 10"))))
                .discover(mock(AdmissionLease.class),"나무카페",null,null,"수원시",null,Long.MAX_VALUE,()->false,()->true);
        assertThat(manual.candidates()).hasSize(1);
    }

    @Test void attachedCityRecoveryRetainsOriginalAddressAndRejectsOtherRoads() {
        var calls = new ArrayList<String>();
        String address = "전남광주 동구 무등로415번길 15 101호";
        var result = source(dispatcher(calls,
                delivered(place("산수다락", "서울 종로구 사직로 10")),
                delivered(place("산수다락", "광주 동구 무등로415번길 15 101호"),
                        place("산수다락", "광주 동구 문화전당로 10"))),
                "산수다락", null, address, null);
        assertThat(calls).containsExactly("산수다락", "광주 동구 산수다락");
        assertThat(result.candidates()).extracting(c -> c.place().roadAddress())
                .containsExactly("광주 동구 무등로415번길 15 101호");
        partition(result);
    }


    @Test void automaticBranchMetadataNeverFiltersAnyAddresslessBranchOrTheExactAddress() {
        for(String address:new String[]{null,"대구 중구 동문동 4-19"}) {
            var result=source(dispatcher(new ArrayList<>(),delivered(
                    place("헤이트커피","대구 중구 동문동 4-19"),
                    place("헤이트커피 교동점","대구 중구 동문동 4-19"),
                    place("헤이트커피 강남점","대구 중구 동문동 4-19"))),
                    "헤이트커피","교동점",address,"대구");
            assertThat(result.candidates()).hasSize(3); partition(result);
        }
        var manual=new NaverEntryDiscoveryService(dispatcher(new ArrayList<>(),delivered(place("헤이트커피","대구 중구 동문동 4-19"))))
                .discover(mock(AdmissionLease.class),"헤이트커피","교동점","대구 중구 동문동 4-19","대구",null,Long.MAX_VALUE,()->false,()->true);
        assertThat(manual.candidates()).isEmpty();
    }

    @Test void eachPassClassifiesOneTerminalReasonAndKeepsThePublicPartition() {
        var events=new ArrayList<NamedLookupPass>();
        Capture capture=new Capture(){public void namedLookupPass(NamedLookupPass p){events.add(p);}};
        var service=new NaverEntryDiscoveryService(dispatcher(new ArrayList<>(),delivered(
                place("다른업체","부산 중구 동문동 4-19"),
                place("헤이트커피","부산 중구 동문동 4-19"),
                place("헤이트커피 별관","대구 중구 동문동 9"),
                place("헤이트커피","대구 중구 동문동 4-19"),
                place("헤이트커피","대구 중구 동문동 4-19"))));
        var result=service.discoverSource(mock(AdmissionLease.class),"헤이트커피","교동점","대구 중구 동문동 4-19","대구",null,
                Long.MAX_VALUE,()->false,()->true,capture,4);
        assertThat(events).hasSize(1);var pass=events.getFirst();
        assertThat(pass.entryOrdinal()).isEqualTo(4);assertThat(pass.passOrdinal()).isOne();
        assertThat(pass.branchPolicy()).isEqualTo("NOT_APPLIED");
        assertThat(pass.queryBasis()).isEqualTo(NamedQueryBasis.ADDRESS_ADMIN);
        assertThat(pass.rejectionCounts()).containsEntry(NamedRejectionReason.NAME_MISMATCH,1)
                .containsEntry(NamedRejectionReason.ADDRESS_CONFLICT,1)
                .containsEntry(NamedRejectionReason.ADDRESS_TIER_MISMATCH,1)
                .containsEntry(NamedRejectionReason.DUPLICATE_IDENTITY,1);
        assertThat(result.counts().regionMismatch()).isEqualTo(2);partition(result);
    }

    @Test void retryUsesSeparateEntryPassDiagnosticsAndAnObserverCannotChangeTheResult() {
        var events=new ArrayList<NamedLookupPass>();
        Capture capture=new Capture(){public void namedLookupPass(NamedLookupPass p){events.add(p);throw new IllegalStateException("synthetic observer");}};
        var service=new NaverEntryDiscoveryService(dispatcher(new ArrayList<>(),delivered(),delivered(place("페이지커피하우스","대구 중구 동성로 10"))));
        var result=service.discoverSource(mock(AdmissionLease.class),"페이지커피",null,null,"대구",null,Long.MAX_VALUE,()->false,()->true,capture,7);
        assertThat(result.candidates()).hasSize(1);assertThat(events).hasSize(2);
        assertThat(events).extracting(NamedLookupPass::entryOrdinal).containsOnly(7);
        assertThat(events).extracting(NamedLookupPass::passOrdinal).containsExactly(1,2);
        assertThat(events).extracting(NamedLookupPass::queryBasis).containsExactly(NamedQueryBasis.EXPLICIT_CITY,NamedQueryBasis.NAME_ONLY);
        assertThat(events).extracting(NamedLookupPass::observed).containsExactly(0,1);
        var unavailable=new NaverEntryDiscoveryService(dispatcher(new ArrayList<>(),new PlaceDiscovery.Unavailable()));
        unavailable.discoverSource(mock(AdmissionLease.class),"페이지커피",null,null,"대구",null,Long.MAX_VALUE,()->false,()->true,capture,7);
        var cancelled=new NaverEntryDiscoveryService(dispatcher(new ArrayList<>(),new PlaceDiscovery.Cancelled()));
        cancelled.discoverSource(mock(AdmissionLease.class),"페이지커피",null,null,"대구",null,Long.MAX_VALUE,()->false,()->true,capture,7);
        assertThat(events).hasSize(2);
        assertThatThrownBy(()->new NamedLookupPass(0,1,NamedQueryBasis.NAME_ONLY,2,1,java.util.Map.of()))
                .isInstanceOf(IllegalArgumentException.class);
    }

    @Test void adapterRejectedDocumentsRemainStructuralAndAreIncludedInObservedCount() {
        var events=new ArrayList<NamedLookupPass>();
        var delivery=new PlaceDiscovery.Delivered(List.of(place("페이지커피","대구 중구 동성로 10")),List.of(),2,1,null);
        var service=new NaverEntryDiscoveryService(dispatcher(new ArrayList<>(),delivery));
        var result=service.discoverSource(mock(AdmissionLease.class),"페이지커피",null,null,"대구",null,Long.MAX_VALUE,()->false,()->true,
                new Capture(){public void namedLookupPass(NamedLookupPass p){events.add(p);}},0);
        assertThat(events.getFirst().rejectionCounts()).containsEntry(NamedRejectionReason.MALFORMED_DOCUMENT,1);
        partition(result);
    }

    @Test void reverseContainsPreservesSearchAndConfirmedCandidate() {
        var calls=new ArrayList<String>();
        var found=source(dispatcher(calls,delivered(place("오얏키친","서울 마포구 망원로 10"))),
                "망원 오얏키친",null,null,null);
        assertThat(calls).containsExactly("망원 오얏키친");
        assertThat(found.candidates()).hasSize(1);
        assertThat(found.candidates().getFirst().requiresConfirmation()).isFalse();
    }
    @Test void reorderedNameReturnsOnlyOriginalTopOneAsUnverifiedWithOriginalCounts() {
        var first=place("샤론 성수","서울 성동구 왕십리로 10");
        var found=source(dispatcher(new ArrayList<>(),delivered(first,place("다른샤론","서울 성동구 왕십리로 20"))),
                "성수 샤론",null,null,null);
        assertThat(found.candidates()).hasSize(1);
        assertThat(found.candidates().getFirst().place()).isEqualTo(first);
        assertThat(found.candidates().getFirst().requiresConfirmation()).isTrue();
        assertThat(found.candidates().getFirst().confirmationRejections().total()).isEqualTo(2);
        assertThat(found.counts().total()).isOne(); partition(found);
    }
    @Test void malformedOriginalFirstIsNeverReplacedBySecondOrRecoveryFirst() {
        var second=place("다른업체","서울 성동구 왕십리로 10");
        var found=source(dispatcher(new ArrayList<>(),new PlaceDiscovery.Delivered(List.of(second),List.of(),2,1,null,2,null)),
                "성수 샤론",null,null,null);
        assertThat(found.candidates()).isEmpty();
        var emptyFirst=source(dispatcher(new ArrayList<>(),delivered(),delivered(second)),"성수 샤론",null,null,"서울");
        assertThat(emptyFirst.candidates()).isEmpty();
    }
    private static NaverEntryDiscoveryService.Lookup source(NaverDiscoveryDispatcher d,String name,String branch,String address,String region) {
        return new NaverEntryDiscoveryService(d).discoverSource(mock(AdmissionLease.class),name,branch,address,region,null,Long.MAX_VALUE,()->false,()->true);
    }
    private static NaverDiscoveryDispatcher dispatcher(List<String> queries,PlaceDiscovery.Result... responses) {
        var d=mock(NaverDiscoveryDispatcher.class);
        when(d.dispatch(any(),eq(PlaceDiscovery.Kind.NAMED_SEARCH),anyString(),nullable(String.class),anyLong(),any()))
                .thenAnswer(call->{queries.add(call.getArgument(2));return responses[queries.size()-1];});
        return d;
    }
    private static PlaceDiscovery.Place place(String name,String address) {
        return new PlaceDiscovery.Place(name,address,address,"음식점>카페",null,null,null,null);
    }
    private static PlaceDiscovery.Delivered delivered(PlaceDiscovery.Place... places) {
        return new PlaceDiscovery.Delivered(List.of(places),List.of(),places.length,0,null);
    }
    private static void partition(NaverEntryDiscoveryService.Lookup result) {
        assertThat(result.observed()).isLessThanOrEqualTo(5).isEqualTo(result.candidates().size()+result.counts().total());
    }
}
