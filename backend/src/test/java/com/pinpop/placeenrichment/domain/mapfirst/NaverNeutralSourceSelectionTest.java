package com.pinpop.placeenrichment.domain.mapfirst;

import java.net.URI;
import java.time.*;
import java.util.*;
import java.util.stream.Stream;
import org.junit.jupiter.api.*;
import com.pinpop.placeenrichment.domain.mapfirst.MapFirstTypes.*;
import com.pinpop.placeenrichment.domain.mapfirst.MapFirstSourceSelection.*;
import com.pinpop.placeenrichment.domain.mapfirst.MapFirstEvidence.*;
import static com.pinpop.placeenrichment.domain.mapfirst.NaverNeutralSourceSelection.*;
import static org.assertj.core.api.Assertions.*;

class NaverNeutralSourceSelectionTest {
    static final Instant NOW = Instant.parse("2026-10-18T00:00:00Z");
    static final TargetProfile TARGET = new TargetProfile(new Target("합성카페 성수점", "서울 성동구 예시로 7", null, "CAFE", NOW), "성수점");
    static final String NAME = "합성카페 성수점", TEXT = NAME + "\n서울 성동구 예시로 7\n주차 불가";
    static final URI URL = URI.create("https://blog.example.org/post");
    static SearchSource source(int order, URI url, String text, SourceTier tier) {
        return new SearchSource(new SourceDocument("web-" + order, url, NAME, text, null, order), PageKind.DETAIL, tier, SourceCoverage.PARTIAL, ExplicitIdentity.none());
    }
    static SearchSource source(String text) { return source(0, URL, text, SourceTier.EDITORIAL); }
    record Case(String name, String title, String body, Qualification qualification) { }
    @TestFactory Stream<DynamicTest> candidateAndAdoptionBoundaries() {
        var cases = List.of(
            new Case("actual identity", NAME, TEXT, Qualification.VERIFIED),
            new Case("administrative alias", NAME, TEXT.replace("서울", "서울특별시"), Qualification.VERIFIED),
            new Case("compact address", NAME, TEXT.replace("서울 성동구 예시로 7", "서울성동구예시로7"), Qualification.VERIFIED),
            new Case("hidden and nonbreaking spaces", NAME, TEXT.replace("성수점", "성\u200b수점").replace("예시로 7", "예시로\u00a07"), Qualification.VERIFIED),
            new Case("one line Search summary", NAME, TEXT.replace('\n', ' '), Qualification.VERIFIED),
            new Case("no address is an Extract candidate", NAME, "주차 후기를 정리했다", Qualification.EXTRACT_CANDIDATE),
            new Case("body-only observed identity", "", TEXT, Qualification.VERIFIED),
            new Case("actual body needs a name", NAME, "서울 성동구 예시로 7\n주차 불가", Qualification.EXTRACT_CANDIDATE),
            new Case("building prefix", NAME, TEXT.replace("예시로 7", "예시로 70"), Qualification.REJECTED),
            new Case("building suffix", NAME, TEXT.replace("예시로 7", "예시로 7-1"), Qualification.REJECTED),
            new Case("different region on same road", NAME, TEXT.replace("서울 성동구", "부산 중구"), Qualification.REJECTED),
            new Case("explicit other branch", NAME, TEXT.replace("성수점", "강남점"), Qualification.REJECTED),
            new Case("unheaded branches cannot share facts", NAME, TEXT + "\n합성카페 강남점\n서울 강남구 검토로 9\n주차 가능", Qualification.REJECTED),
            new Case("unheaded other venue at same building", NAME, TEXT + "\n다른카페 강남점\n서울 성동구 예시로 7\n주차 가능", Qualification.REJECTED),
            new Case("target section is independently verified", NAME, "# " + NAME + "\n" + TEXT + "\n# 합성카페 강남점\n서울 강남구 검토로 9\n주차 가능", Qualification.VERIFIED),
            new Case("generic field headings keep target information", NAME, "# " + NAME + "\n" + TEXT + "\n# 메뉴\n라떼 6000원\n# 주차\n불가", Qualification.VERIFIED),
            new Case("ordinary introductory heading", NAME, "# 방문 후기\n" + TEXT, Qualification.VERIFIED),
            new Case("actual access block", NAME, TEXT + "\n로그인이 필요합니다", Qualification.REJECTED),
            new Case("ordinary blog footer", NAME, TEXT + "\n로그인\n개인정보처리방침", Qualification.VERIFIED),
            new Case("parking destination does not prove venue address", NAME, NAME + "\n# 주차\n서울 성동구 예시로 7\n주차 불가", Qualification.EXTRACT_CANDIDATE),
            new Case("partial region remains unverified", NAME, NAME + "\n예시로 7\n주차 불가", Qualification.EXTRACT_CANDIDATE),
            new Case("two explicit regions conflict", NAME, TEXT + "\n주소: 부산 중구 예시로 7", Qualification.REJECTED),
            new Case("same-line second address conflicts", NAME, NAME + "\n주소: 서울 성동구 예시로 7 / 부산 중구 예시로 7\n주차 불가", Qualification.REJECTED),
            new Case("same-line address belongs to another venue", NAME, NAME + "\n다른카페 강남점: 서울 성동구 예시로 7\n주차 가능", Qualification.REJECTED),
            new Case("bare other venue without its address is still mixed", NAME, TEXT + "\n다른카페 강남점\n주차 가능", Qualification.REJECTED),
            new Case("plain parking heading is not venue identity", NAME, NAME + "\n주차 안내\n서울 성동구 예시로 7\n주차 가능", Qualification.EXTRACT_CANDIDATE),
            new Case("a later owned store address can verify", NAME, NAME + "\n주차 안내\n서울 강남구 검토로 9\n매장 주소\n서울 성동구 예시로 7\n주차 불가", Qualification.VERIFIED),
            new Case("list title does not become candidate", "성수 맛집 추천 3곳 " + NAME, TEXT, Qualification.REJECTED)
        );
        return cases.stream().map(c -> DynamicTest.dynamicTest(c.name, () -> assertThat(inspect(TARGET, URL, c.title, c.body, PageKind.DETAIL).qualification()).isEqualTo(c.qualification)));
    }
    @Test void busanAliasAndSpacingAreOnlyComparisonNotEvidenceRewriting() {
        var target = new TargetProfile(new Target("검토피자 본점", "부산 중구 검토로 31", null, "RESTAURANT", NOW), "본점");
        String raw = "검토피자 본점\n부산광역시 중구 검토로31\n주차 불가";
        var inspected = inspect(target, URL, "검토피자 본점", raw, PageKind.DETAIL);
        assertThat(inspected.verified()).isTrue(); assertThat(inspected.text()).isEqualTo(raw);
        assertThat(inspected.toString()).doesNotContain("검토피자", "검토로");
    }
    @Test void onlyIndividualPostsMayBeUnverifiedCandidatesAndNeitherBlogHostIsOfficial() {
        for (String host : List.of("blog.naver.com", "m.blog.naver.com")) {
            assertThat(inspect(TARGET, URI.create("https://" + host + "/writer"), NAME, "주차 후기", PageKind.DETAIL).candidate()).isFalse();
            var post = source(0, URI.create("https://" + host + "/writer/123"), NAME + "\n주차 후기", SourceTier.OTHER);
            assertThat(inspect(TARGET, post).qualification()).isEqualTo(Qualification.EXTRACT_CANDIDATE);
            assertThat(tier(post)).isEqualTo(SourceTier.EDITORIAL);
        }
        for (String path : List.of("/", "/search", "/category/food", "/tags", "/archive", "/index.html"))
            assertThat(inspect(TARGET, URI.create("https://blog.example.org" + path), NAME, "주차 후기", PageKind.DETAIL).candidate()).as(path).isFalse();
    }
    @Test void verifiedSourcesPrecedeCandidatesAndMissingFieldSuitabilityIsKept() {
        var candidate = source(0, URI.create("https://m.blog.naver.com/writer/123"), NAME + "\n주차 후기", SourceTier.OTHER);
        var verified = source(1, URL, TEXT + "\n검토 1", SourceTier.OTHER);
        var editorial = source(2, URI.create("https://blog.naver.com/writer/456"), TEXT + "\n검토 2", SourceTier.OTHER);
        var irrelevant = source(3, URI.create("https://official.example.org/menu"), NAME + "\n서울 성동구 예시로 7\n메뉴 라떼 6000원", SourceTier.OFFICIAL_STORE);
        assertThat(select(TARGET, List.of(candidate, verified, editorial, irrelevant), Set.of(Field.PARKING), NOW))
            .containsExactly(editorial, verified, candidate);
    }
    @Test void selectThreeDeduplicatesUrlBodyAndMobileDesktopArticleGroup() {
        var a = source(0, URI.create("https://blog.naver.com/writer/123"), TEXT, SourceTier.OTHER);
        var mobile = source(1, URI.create("https://m.blog.naver.com/writer/123?utm_source=test"), TEXT + "\n검토", SourceTier.OTHER);
        var bodyCopy = source(2, URI.create("https://copy.example.org/post"), TEXT, SourceTier.OTHER);
        var b = source(3, URI.create("https://other.example.org/post"), TEXT + "\n검토 3", SourceTier.OTHER);
        var c = source(4, URI.create("https://third.example.org/post"), TEXT + "\n검토 4", SourceTier.OTHER);
        var d = source(5, URI.create("https://fourth.example.org/post"), TEXT + "\n검토 5", SourceTier.OTHER);
        assertThat(select(TARGET, List.of(a, mobile, bodyCopy, b, c, d), Set.of(Field.PARKING), NOW)).containsExactly(a, b, c);
    }
    @Test void noAddressSearchCannotSeedFactsButReturnedBodyCanVerifyTheSameSource() {
        var candidate = source(NAME + "\n주차 후기를 정리했다");
        assertThat(usable(TARGET, MapFirstEvidenceSet.snippet(candidate))).isEmpty();
        var result = completeExtract(TARGET, candidate, new ProviderResult(URL, URL, null, null, "", TEXT, SourceCoverage.PARTIAL), ExtractDepth.BASIC, null);
        assertThat(result.outcome()).isEqualTo(SourceAcquisitionOutcome.EXTRACT_USABLE);
        assertThat(result.evidence().layers()).singleElement().satisfies(layer -> { assertThat(layer.title()).isEmpty(); assertThat(layer.text()).isEqualTo(TEXT); });
        assertThat(result.source().explicitIdentity()).isEqualTo(ExplicitIdentity.none());
    }
    @Test void actualExtractConflictBlockAndMissingNameCannotReviveOlderVerifiedSearch() {
        var search = source(TEXT);
        for (String body : List.of(TEXT.replace("성수점", "강남점"), TEXT.replace("예시로 7", "예시로 70"),
                TEXT.replace("서울 성동구", "부산 중구"), TEXT + "\naccess denied", "서울 성동구 예시로 7\n주차 불가")) {
            var result = completeExtract(TARGET, search, new ProviderResult(URL, URL, null, null, "", body, SourceCoverage.PARTIAL), ExtractDepth.BASIC, null);
            assertThat(result.outcome()).isEqualTo(SourceAcquisitionOutcome.CONTENT_INVALID); assertThat(result.evidence()).isNull();
        }
        assertThat(usable(TARGET, MapFirstEvidenceSet.snippet(search))).isPresent();
    }
    @Test void actualParkingOnlyContentWithOrdinaryFooterIsUsable() {
        String body = TEXT + "\n로그인\n개인정보처리방침";
        var result = completeExtract(TARGET, source(TEXT), new ProviderResult(URL, URL, null, null, NAME, body, SourceCoverage.PARTIAL), ExtractDepth.BASIC, null);
        assertThat(result.outcome()).isEqualTo(SourceAcquisitionOutcome.EXTRACT_USABLE);
        assertThat(result.evidence().containsQuote("주차 불가")).isTrue();
    }
    @Test void finalUrlBindingDoesNotAcceptAnotherHostOrRequestedUrl() {
        var search = source(TEXT);
        for (var result : List.of(
            new ProviderResult(URL, URL, URI.create("https://another.example.org/post"), URL, NAME, TEXT, SourceCoverage.PARTIAL),
            new ProviderResult(URI.create("https://blog.example.org/unrequested"), URL, null, null, NAME, TEXT, SourceCoverage.PARTIAL)))
            assertThat(completeExtract(TARGET, search, result, ExtractDepth.BASIC, null).evidence()).isNull();
        assertThat(completeExtract(TARGET, search, new ProviderResult(URL, URL, URI.create("https://blog.example.org/canonical"), null, NAME, TEXT, SourceCoverage.PARTIAL), ExtractDepth.BASIC, null).outcome())
            .isEqualTo(SourceAcquisitionOutcome.EXTRACT_USABLE);
    }
    @Test void mixedVenueScopeReachesQuotesAndModelDocumentWithoutOtherFactsOrOlderSnippet() {
        String mixed = "# " + NAME + "\n" + TEXT + "\n# 메뉴\n라떼 6000원\n# 다른카페 강남점\n서울 강남구 검토로 9\n주차 가능";
        var result = completeExtract(TARGET, source(NAME + "\n주차 후기를 정리했다"), new ProviderResult(URL, URL, null, null, NAME, mixed, SourceCoverage.PARTIAL), ExtractDepth.BASIC, null);
        assertThat(result.evidence().layers()).hasSize(1);
        assertThat(result.evidence().containsQuote("라떼 6000원")).isTrue();
        assertThat(result.evidence().containsQuote("주차 가능")).isFalse();
        assertThat(result.source().document().text()).doesNotContain("다른카페", "검토로");
        assertThat(MapFirstEvidence.modelDocument(TARGET, result, 0).text()).doesNotContain("다른카페", "주차 가능");
    }
    @Test void sourceAndEvidenceMismatchIsNotAcceptedByTheServiceGate() {
        var other = source(TEXT.replace("성수점", "강남점"));
        var acquired = new SourceAcquisition(other, SourceAcquisitionOutcome.EXTRACT_USABLE, SourceCoverage.PARTIAL, "test", List.of(new Attempt(ExtractDepth.BASIC, AttemptOutcome.SUCCESS, null, Duration.ZERO)),
            new LayeredEvidence("web-0", URL, List.of(new EvidenceLayer(EvidenceLayerKind.EXTRACT, NAME, TEXT, null, SourceCoverage.PARTIAL)), false));
        assertThat(usable(TARGET, acquired)).isEmpty();
    }
    @Test void evidenceIdAndUrlMustBothMatchTheSelectedSource() {
        for (boolean wrongId : List.of(false, true)) {
            var acquired = new SourceAcquisition(source(TEXT), SourceAcquisitionOutcome.EXTRACT_USABLE, SourceCoverage.PARTIAL, "test",
                List.of(new Attempt(ExtractDepth.BASIC, AttemptOutcome.SUCCESS, null, Duration.ZERO)),
                new LayeredEvidence(wrongId ? "web-other" : "web-0", wrongId ? URL : URI.create("https://other.example.org/post"),
                    List.of(new EvidenceLayer(EvidenceLayerKind.EXTRACT, NAME, TEXT, null, SourceCoverage.PARTIAL)), false));
            assertThat(usable(TARGET, acquired)).isEmpty();
        }
    }
    @Test void commentLoginChromeDoesNotInvalidateActualArticleAndIsNeverEvidence() {
        for (String newline : List.of("\n", "\r\n", "\r", "\u2028")) for (String chrome : List.of("# 댓글\n댓글을 작성하려면 로그인이 필요합니다", "댓글은 로그인 후 이용 가능합니다", "댓글 3개", "댓글3개", "댓글 (3개)", "Comments (3)", "댓글: 3건")) {
            String body = (TEXT + "\n" + chrome + "\n주차 가능").replace("\n", newline);
            var inspected = inspect(TARGET, URL, NAME, body, PageKind.DETAIL);
            assertThat(inspected.verified()).as(newline + chrome).isTrue(); assertThat(inspected.wholePage()).isFalse();
            assertThat(inspected.text()).isEqualTo((TEXT + "\n").replace("\n", newline));
            var acquired = completeExtract(TARGET, source(TEXT), new ProviderResult(URL, URL, null, null, NAME, body, SourceCoverage.PARTIAL), ExtractDepth.BASIC, null);
            assertThat(acquired.evidence().containsQuote("주차 불가")).isTrue();
            assertThat(acquired.evidence().containsQuote("주차 가능")).isFalse();
            assertThat(MapFirstEvidence.modelDocument(TARGET, acquired, 0).text()).doesNotContain("로그인", "댓글");
        }
    }
    @Test void numericRoadNamesKeepTheirWholeNameAndBuildingBoundary() {
        for (String road : List.of("대종로480번길", "거동1길")) {
            var target = new TargetProfile(new Target(NAME, "대전 중구 " + road + " 15", null, "CAFE", NOW), "성수점");
            for (String spacing : List.of(" ", "")) {
                String body = NAME + "\n대전광역시 중구 " + road + spacing + "15\n주차 불가";
                assertThat(inspect(target, URL, NAME, body, PageKind.DETAIL).verified()).as(body).isTrue();
                assertThat(inspect(target, URL, NAME, body.replace(spacing + "15", spacing + "150"), PageKind.DETAIL).candidate()).isFalse();
            }
        }
    }
    @Test void shortOtherVenueLabelsCannotHideBehindMarkdownOrFactSeparators() {
        for (String label : List.of("다른카페 강남점:", "다른카페 강남점: 주차 가능", "다른카페 강남점 | 주차 가능", "- 다른카페 강남점",
                "1. 다른카페 강남점", "**다른카페 강남점**", "다른카페 강남점 주차 안내", "다른카페 강남점의 주차 안내")) {
            assertThat(inspect(TARGET, URL, NAME, TEXT + "\n" + label + "\n주차 가능", PageKind.DETAIL).candidate()).as(label).isFalse();
        }
        assertThat(inspect(TARGET, URL, NAME, TEXT + "\n주변의 다른카페 강남점도 방문했지만 이곳의 주차는 불가예요", PageKind.DETAIL).verified()).isTrue();
    }
    @Test void sourceCapAndPracticalFieldMaskAreFailClosed() {
        assertThatThrownBy(() -> select(TARGET, List.of(source(TEXT)), Set.of(), NOW)).isInstanceOf(IllegalArgumentException.class);
        assertThatThrownBy(() -> select(TARGET, List.of(source(TEXT)), Set.of(Field.FEATURE_REVIEW), NOW)).isInstanceOf(IllegalArgumentException.class);
        assertThatThrownBy(() -> select(TARGET, Collections.nCopies(11, source(TEXT)), Set.of(Field.PARKING), NOW)).isInstanceOf(IllegalArgumentException.class);
    }
    @Test void anUnavailableAddressKindStillRejectsExplicitForeignRegions() {
        var lotOnly=new TargetProfile(new Target(NAME,null,"서울 성동구 성수동 12", "CAFE",NOW),"성수점");
        for (String foreign : List.of("부산 해운대구 검토동 9", "부산해운대구검토동9", "부산광역시해운대구검토동9", "서울 강남구 검토동 9", "서울강남구검토동9", "서울특별시강남구검토동9")) {
            assertThat(inspect(TARGET,URL,NAME,TEXT+"\n지번 주소: "+foreign,PageKind.DETAIL).candidate()).as(foreign).isFalse();
        }
        for(String road:List.of("부산 해운대구 검토로 9","부산해운대구검토로9","서울강남구검토로9","서울특별시강남구검토로9"))
            assertThat(inspect(lotOnly,URL,NAME,NAME+"\n서울 성동구 성수동 12\n도로명 주소: "+road,PageKind.DETAIL).candidate()).as(road).isFalse();
        assertThat(inspect(TARGET,URL,NAME,TEXT+"\n지번 주소: 서울 성동구 성수동 12",PageKind.DETAIL).verified()).isTrue();
        for(String road:List.of("예시로 7","세종대로7","부산로7","남구로7","연구로7","도구로7","동구청로7","남구청로7","장군로7","서울 성동구 예시로 7","서울성동구예시로7"))
            assertThat(inspect(lotOnly,URL,NAME,NAME+"\n서울 성동구 성수동 12\n도로명 주소: "+road,PageKind.DETAIL).verified()).as(road).isTrue();
        assertThat(inspect(TARGET,URL,NAME,NAME+"\n지번 주소: 서울 성동구 성수동 12\n주차 불가",PageKind.DETAIL).qualification()).isEqualTo(Qualification.EXTRACT_CANDIDATE);
    }
    @Test void aDistinctMissingFieldCannotBeCrowdedOutByRepeatedCoverage() {
        var sources=new ArrayList<SearchSource>();
        for(int i=0;i<3;i++)sources.add(source(i,URI.create("https://blog"+i+".example.org/post"),TEXT+"\n메뉴 안내\n후기 "+i,SourceTier.EDITORIAL));
        var price=source(3,URI.create("https://price.example.org/post"),NAME+"\n서울 성동구 예시로 7\n가격 6,000원",SourceTier.EDITORIAL);
        sources.add(price);
        assertThat(select(TARGET,sources,Set.of(Field.MENU,Field.PRICE,Field.PARKING),NOW)).hasSize(3).contains(price).startsWith(sources.getFirst(),price);
        var official=source(4,URI.create("https://official.example.org/post"),NAME+"\n서울 성동구 예시로 7\n메뉴 안내",SourceTier.OFFICIAL_STORE);
        assertThat(select(TARGET,List.of(sources.getFirst(),official,price),Set.of(Field.MENU,Field.PRICE,Field.PARKING),NOW)).startsWith(official,sources.getFirst()).contains(price);
    }
    @Test void ownedAddressBeforeParkingMetadataIsDistinctFromAParkingDestination() {
        for(String line:List.of("주소: 서울 성동구 예시로 7 / 주차 가능", "매장 위치: 서울 성동구 예시로 7 | 주차 불가", "서울 성동구 예시로 7 ; 주차 가능"))
            assertThat(inspect(TARGET,URL,NAME,NAME+"\n"+line,PageKind.DETAIL).verified()).as(line).isTrue();
        for(String line:List.of("주차장 주소: 서울 성동구 예시로 7", "서울 성동구 예시로 7 주차장 이용", "서울 성동구 예시로 7 / 공영 주차장 이용", "서울 성동구 예시로 7 | 공영주차장", "서울 성동구 예시로 7 ; 인근 주차장 이용", "인근 주차: 서울 성동구 예시로 7"))
            assertThat(inspect(TARGET,URL,NAME,NAME+"\n"+line,PageKind.DETAIL).qualification()).as(line).isEqualTo(Qualification.EXTRACT_CANDIDATE);
    }

    @Test void aRegionRepeatedInsideItsDistrictKeepsTheActualTokenBoundary() {
        for(boolean compact:List.of(false,true))for(boolean roadTarget:List.of(false,true)) {
            String road="부산 부산진구 예시로 7",lot="부산 부산진구 검토동 5";
            var target=new TargetProfile(new Target(NAME,roadTarget?road:null,roadTarget?null:lot,"CAFE",NOW),"성수점");
            String corresponding=(roadTarget?lot:road);if(compact)corresponding=corresponding.replace(" ","");
            String body=NAME+"\n"+(roadTarget?road:lot)+"\n"+(roadTarget?"지번 주소: ":"도로명 주소: ")+corresponding+"\n주차 불가";
            assertThat(inspect(target,URL,NAME,body,PageKind.DETAIL).verified()).as(compact+":"+roadTarget).isTrue();
        }
    }

    @TestFactory Stream<DynamicTest> exactAddressOwnersMayEndWithOneOrdinaryParticle() {
        return Stream.of("", NAME).flatMap(title -> Stream.of("은", "는", "이", "가", "을", "를", "의", "도", "만", "에", "에서").map(particle ->
            DynamicTest.dynamicTest(title + particle, () -> {
                String body = NAME + particle + " 서울 성동구 예시로 7\n주차 불가";
                var inspected = inspect(TARGET, URL, title, body, PageKind.DETAIL);
                assertThat(inspected.verified()).isTrue(); assertThat(inspected.text()).isEqualTo(body);
            })));
    }
    @Test void grammaticalOwnerSuffixDoesNotRelaxTheWholeNameOrBranch() {
        for (String title : List.of("", NAME)) for (String owner : List.of(NAME + "은하수", NAME + "만두", NAME + "만 다른카페", NAME + "과 다른카페", "합성카페 강남점은", "다른카페는", "다른카페도")) {
            assertThat(inspect(TARGET, URL, title, owner + " 서울 성동구 예시로 7\n주차 불가", PageKind.DETAIL).candidate()).as(title + owner).isFalse();
        }
        var nameEndingWithParticle = new TargetProfile(new Target("정상카페는", "서울 성동구 예시로 7", null, "CAFE", NOW), null);
        assertThat(inspect(nameEndingWithParticle, URL, "정상카페는", "정상카페는 서울 성동구 예시로 7\n주차 불가", PageKind.DETAIL).verified()).isTrue();
    }
    @TestFactory Stream<DynamicTest> fullAndCompactRoadAndLotAddressesAcceptBoundedGrammar() {
        var targets = List.of(TARGET,
            new TargetProfile(new Target(NAME, "대전 중구 대종로480번길 15", null, "CAFE", NOW), "성수점"),
            new TargetProfile(new Target(NAME, null, "서울 성동구 성수동 12", "CAFE", NOW), "성수점"),
            new TargetProfile(new Target(NAME, "서울 성동구 예시로 7-1", null, "CAFE", NOW), "성수점"));
        return targets.stream().flatMap(target -> Stream.of(false, true).flatMap(compact -> Stream.of("에", "에서", "입니다").map(suffix ->
            DynamicTest.dynamicTest(target.target().roadAddress() + "/" + target.target().lotAddress() + compact + suffix, () -> {
                String address = Objects.toString(target.target().roadAddress(), target.target().lotAddress());
                if (compact) address = address.replace(" ", "");
                String body = NAME + "\n" + address + suffix + " 있습니다\n주차 불가";
                var inspected = inspect(target, URL, NAME, body, PageKind.DETAIL);
                assertThat(inspected.verified()).as(body).isTrue(); assertThat(inspected.text()).isEqualTo(body);
            }))));
    }
    @Test void grammaticalAddressSuffixNeverAcceptsAnotherBuildingOrLongerWord() {
        for (String address : List.of("서울 성동구 예시로 70에", "서울성동구예시로70에서", "서울 성동구 예시로 7-1에",
                "서울 성동구 예시로 7에이스", "서울성동구예시로7에서바로", "서울 성동구 예시로 7입니다2"))
            assertThat(inspect(TARGET, URL, NAME, NAME + "\n" + address + " 있습니다\n주차 불가", PageKind.DETAIL).verified()).as(address).isFalse();
        var hyphenated = new TargetProfile(new Target(NAME, "서울 성동구 예시로 7-1", null, "CAFE", NOW), "성수점");
        assertThat(inspect(hyphenated, URL, NAME, NAME + "\n서울성동구예시로7-10에서 있습니다\n주차 불가", PageKind.DETAIL).verified()).isFalse();
    }
    @Test void listAndBlockTitlesAreRejectedEvenWithCachedTargetFacts() {
        for (String title : List.of("카페 추천", "성수 카페 추천 - " + NAME, "서울 식당 추천 | " + NAME,
                "카페 목록 " + NAME, "음식점 리스트 " + NAME, "서울맛집추천 - " + NAME,
                "Access denied", "로그인이 필요합니다", NAME + " - CAPTCHA")) {
            assertThat(inspect(TARGET, URL, title, TEXT, PageKind.DETAIL).candidate()).as(title).isFalse();
            var result = completeExtract(TARGET, source(TEXT), new ProviderResult(URL, URL, null, null, title, TEXT, SourceCoverage.PARTIAL), ExtractDepth.BASIC, null);
            assertThat(result.outcome()).as(title).isEqualTo(SourceAcquisitionOutcome.CONTENT_INVALID);
            assertThat(result.evidence()).isNull();
        }
        for (String title : List.of("합성카페 추천 메뉴", NAME + " 추천 메뉴"))
            assertThat(inspect(TARGET, URL, title, TEXT, PageKind.DETAIL).verified()).as(title).isTrue();
    }
    @Test void identityOnlyExtractPreservesStrictSearchFactsAndActualSearchDate() {
        var search = new SearchSource(new SourceDocument("web-0", URL, NAME, TEXT, "2026-10-16", 0),
            PageKind.DETAIL, SourceTier.EDITORIAL, SourceCoverage.PARTIAL, ExplicitIdentity.none());
        for (String extra : List.of("", "\n방문 후기")) {
            var result = completeExtract(TARGET, search, new ProviderResult(URL, URL, null, null, NAME,
                NAME + "\n서울 성동구 예시로 7" + extra, SourceCoverage.PARTIAL), ExtractDepth.BASIC, "2026-10-17");
            assertThat(result.outcome()).isEqualTo(SourceAcquisitionOutcome.SEARCH_ONLY_USABLE);
            assertThat(result.evidence().layers()).singleElement().satisfies(layer -> {
                assertThat(layer.kind()).isEqualTo(EvidenceLayerKind.SEARCH); assertThat(layer.publishedDate()).isEqualTo("2026-10-16");
            });
            assertThat(result.source().document().publishedDate()).isEqualTo("2026-10-16");
            assertThat(result.evidence().containsQuote("주차 불가")).isTrue();
            assertThat(MapFirstEvidence.modelDocument(TARGET, result, 0).text()).contains("주차 불가");
        }
        var candidate = source(NAME + "\n주차 후기");
        var verifiedExtract = completeExtract(TARGET, candidate, new ProviderResult(URL, URL, null, null, NAME,
            NAME + "\n서울 성동구 예시로 7", SourceCoverage.PARTIAL), ExtractDepth.BASIC, null);
        assertThat(verifiedExtract.outcome()).isEqualTo(SourceAcquisitionOutcome.EXTRACT_USABLE);
        assertThat(verifiedExtract.evidence().layers()).allSatisfy(layer -> assertThat(layer.kind()).isEqualTo(EvidenceLayerKind.EXTRACT));
        assertThat(completeExtract(TARGET, search, new ProviderResult(URL, URL, null, null, NAME, TEXT, SourceCoverage.BLOCKED), ExtractDepth.BASIC, null).outcome())
            .isEqualTo(SourceAcquisitionOutcome.CONTENT_INVALID);
    }
    @Test void naverPostViewAndPathPermalinksDeduplicateWithoutChangingRequestedUrls() {
        var first = source(0, URI.create("https://blog.naver.com/writer/123"), TEXT + "\n원글", SourceTier.OTHER);
        var otherPost = source(2, URI.create("https://blog.naver.com/writer/456"), TEXT + "\n다른 글", SourceTier.OTHER);
        var otherAuthor = source(3, URI.create("https://blog.naver.com/other/123"), TEXT + "\n다른 작성자", SourceTier.OTHER);
        for (String duplicate : List.of("https://m.blog.naver.com/PostView.naver?blogId=writer&logNo=123&from=postView",
                "https://blog.naver.com/PostView.naver?logNo=123&blogId=writer", "https://blog.naver.com/writer/123/?utm_source=test")) {
            var copy = source(1, URI.create(duplicate), TEXT + "\n다른 요약", SourceTier.OTHER);
            assertThat(select(TARGET, List.of(first, copy, otherPost, otherAuthor), Set.of(Field.PARKING), NOW)).containsExactly(first, otherPost, otherAuthor);
            assertThat(copy.document().url().toString()).isEqualTo(duplicate);
        }
        for (String distinct : List.of("https://blog.naver.com/PostView.naver?blogId=other&logNo=123",
                "https://blog.naver.com/PostView.naver?blogId=writer&logNo=456", "https://blog.naver.com/PostView.naver?blogId=writer&blogId=other&logNo=123",
                "https://blog.naver.com/PostView.naver?blogId=writer&logNo=123&logNo=456", "https://blog.naver.com/PostView.naver?blogId=writer%2Fother&logNo=123",
                "https://blog.naver.com/PostView.naver?blogId=writer&logNo=123%26logNo%3D456", "https://blog.naver.com/writer/123?logNo=456",
                "https://blog.naver.com.evil.example/PostView.naver?blogId=writer&logNo=123",
                "https://www.blog.naver.com/PostView.naver?blogId=writer&logNo=123", "https://www.blog.naver.com/writer/123", "https://www.m.blog.naver.com/writer/123")) {
            var separate = source(1, URI.create(distinct), TEXT + "\n개별 요약", SourceTier.OTHER);
            assertThat(select(TARGET, List.of(first, separate), Set.of(Field.PARKING), NOW)).as(distinct).containsExactly(first, separate);
        }
    }

    @Test void grammaticalBranchRecoveryAlsoRejectsUnscopedForeignBranchesAndVenues() {
        for (String title : List.of("", NAME)) for (String particle : List.of("만", "은", "도"))
            for (String other : List.of("합성카페 강남점", "다른카페 강남점")) for (boolean reverse : List.of(false, true)) {
                String targetLine = NAME + particle, otherLine = other + particle;
                String body = (reverse ? otherLine + "\n" + targetLine : targetLine + "\n" + otherLine)
                    + "\n서울 성동구 예시로 7\n주차 불가";
                assertThat(inspect(TARGET, URL, title, body, PageKind.DETAIL).candidate()).as(title + body).isFalse();
            }
    }

}
