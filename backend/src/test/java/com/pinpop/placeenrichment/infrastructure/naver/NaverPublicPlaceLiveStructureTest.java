package com.pinpop.placeenrichment.infrastructure.naver;

import java.time.Instant;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;
import com.pinpop.placeenrichment.domain.mapfirst.*;
import com.pinpop.placeenrichment.domain.mapfirst.MapFirstSourceSelection.TargetProfile;
import com.pinpop.placeenrichment.domain.mapfirst.MapFirstTypes.Target;
import static org.assertj.core.api.Assertions.*;

/** Observed namespace/record shapes with synthetic values; no live response is retained. */
class NaverPublicPlaceLiveStructureTest {
    private static final TargetProfile TARGET = new TargetProfile(new Target("합성카페 성수점", "서울 성동구 예시로 7", null, "CAFE", Instant.EPOCH), "성수점");
    private static final String BASE = "\"id\":\"101\",\"name\":\"<mark>합성카페</mark> 성수점\",\"roadAddress\":\"서울특별시 성동구 예시로 7\",\"imageUrl\":\"https://images.example.org/store.jpg\"";
    private NaverPlaceObservation parse(String html) {
        return new NaverPublicPlaceParser().parse(html, TARGET, Instant.EPOCH, NaverDirectIdentity.searchUri(TARGET.target()));
    }
    private static String script(String namespace, String entries) {
        return "<script>" + namespace + " = {\"ROOT_QUERY\":{" + entries + "}};</script>";
    }
    private static String detail(String base) {
        return "\"placeDetail\":{\"base\":{" + base + "}}";
    }

    @ParameterizedTest @ValueSource(strings = {"naver.search.ext.loc.salt.__APOLLO_STATE__", "naver.search.ext.nmb.salt.__APOLLO_STATE__"})
    void readsPrimaryNamespaceWithoutAReplacementWrapper(String namespace) {
        String entry = namespace.contains(".loc.")
            ? "\"placeList\":{\"businesses\":{\"items\":[{" + BASE + "}]}}" : detail(BASE);
        try (var result = parse(script(namespace, entry))) {
            assertThat(result.usable()).isTrue();
            assertThat(result.photos()).hasSize(1);
        }
    }
    @Test void recommendationGraphCannotPoisonOrSupplyThePrimaryPlace() {
        String recommendation = script("naver.search.ext.rbp.salt.__APOLLO_STATE__", detail("\"__typename\":\"PlaceDetailBase\",\"category\":\"카페\""));
        try (var result = parse(script("naver.search.ext.nmb.salt.__APOLLO_STATE__", detail(BASE)) + recommendation)) {
            assertThat(result.usable()).isTrue(); assertThat(result.photos()).hasSize(1);
        }
        assertThat(parse(script("naver.search.ext.rbp.salt.__APOLLO_STATE__", detail(BASE))).failure()).isEqualTo(NaverPlaceObservation.Failure.NOT_FOUND);
        assertThat(parse(script("naver.search.ext.nmb.salt.__APOLLO_STATE__", detail(BASE))
            + "<script>naver.search.ext.rbp.salt.__APOLLO_STATE__ = {broken};</script>").usable()).isTrue();
    }
    @Test void skipsIdentitylessSummaryButRejectsMalformedIdentifiedOrConflictingRecords() {
        String summary = "\"placeDetail({})\":{\"base\":{\"__typename\":\"PlaceDetailBase\",\"category\":\"카페\"}}";
        assertThat(parse(script("naver.search.ext.nmb.salt.__APOLLO_STATE__", detail(BASE) + "," + summary)).usable()).isTrue();
        assertThat(parse(script("naver.search.ext.nmb.salt.__APOLLO_STATE__", detail(BASE.replace("\"101\"", "\"bad\"")))).failure()).isEqualTo(NaverPlaceObservation.Failure.INVALID_RESPONSE);
        String conflict = "\"placeDetail({})\":{\"base\":{" + BASE.replace("예시로 7", "예시로 9") + "}}";
        assertThat(parse(script("naver.search.ext.nmb.salt.__APOLLO_STATE__", detail(BASE) + "," + conflict)).failure()).isEqualTo(NaverPlaceObservation.Failure.IDENTITY_UNVERIFIED);
    }
    @Test void abbreviatedAddressNeedsThisRecordsRegionNotTheQueryOrAnotherRecord() {
        String abbreviated = BASE.replace("서울특별시 성동구 예시로 7", "예시로 7");
        assertThat(parse(script("naver.search.ext.loc.salt.__APOLLO_STATE__", detail(abbreviated))).failure()).isEqualTo(NaverPlaceObservation.Failure.IDENTITY_UNVERIFIED);
        assertThat(parse(script("naver.search.ext.loc.salt.__APOLLO_STATE__", detail(abbreviated + ",\"commonAddress\":\"서울특별시 성동구\""))).usable()).isTrue();
        String unrelated = ",\"other\":{\"commonAddress\":\"서울 성동구\"}";
        assertThat(parse(script("naver.search.ext.loc.salt.__APOLLO_STATE__", detail(abbreviated) + unrelated)).failure()).isEqualTo(NaverPlaceObservation.Failure.IDENTITY_UNVERIFIED);
        assertThat(parse(script("naver.search.ext.loc.salt.__APOLLO_STATE__", detail(BASE + ",\"commonAddress\":\"서울 광진구\""))).failure()).isEqualTo(NaverPlaceObservation.Failure.IDENTITY_UNVERIFIED);
    }
    @Test void rejectsArbitraryNamespaceAndFakeAssignmentsInStringsOrComments() {
        assertThat(parse(script("other.naver.search.ext.loc.salt.__APOLLO_STATE__", detail(BASE))).failure()).isEqualTo(NaverPlaceObservation.Failure.NOT_FOUND);
        String quoted = "<script>const x = 'naver.search.ext.nmb.salt.__APOLLO_STATE__ = {}'; // naver.search.ext.loc.salt.__APOLLO_STATE__ = {}\n</script>";
        assertThat(parse(quoted).failure()).isEqualTo(NaverPlaceObservation.Failure.NOT_FOUND);
        assertThat(parse("<script>naver.search.ext.nmb.salt.__APOLLO_STATE__ = {broken};</script>").failure()).isEqualTo(NaverPlaceObservation.Failure.INVALID_RESPONSE);
    }
    @ParameterizedTest @ValueSource(strings = {"other.\n", "other. /* gap */ ", "other . // gap\n", "other.\t", "other.\u00A0", "other.\uFEFF", "other.\u202F", "other.\u2028"})
    void ignoresWhitespaceAndCommentsWhenRejectingDottedPrefixes(String prefix) {
        assertThat(parse(script(prefix + "naver.search.ext.nmb.salt.__APOLLO_STATE__", detail(BASE))).failure()).isEqualTo(NaverPlaceObservation.Failure.NOT_FOUND);
        assertThat(parse(script(prefix + "__APOLLO_STATE__", detail(BASE))).failure()).isEqualTo(NaverPlaceObservation.Failure.NOT_FOUND);
    }
    @Test void unsupportedExecutableScriptCannotProvidePartialAuthority() {
        String unsupported = script("other.x; /* gap */ naver.search.ext.nmb.salt.__APOLLO_STATE__", detail(BASE));
        assertThat(parse(unsupported).failure()).isEqualTo(NaverPlaceObservation.Failure.NOT_FOUND);
        assertThat(parse(unsupported + script("naver.search.ext.nmb.salt.__APOLLO_STATE__", detail(BASE))).usable()).isTrue();
        assertThat(parse(script("var __APOLLO_STATE__", detail(BASE))).usable()).isTrue();
    }
    @Test void completeRoadAddressIsNotPrefixedAgainByCommonAddress() {
        var target = new TargetProfile(new Target("합성카페 성수점", "경기 성남시 분당구 검토로 7", null, "CAFE", Instant.EPOCH), "성수점");
        String base = BASE.replace("서울특별시 성동구 예시로 7", "경기 성남시 분당구 검토로 7");
        for (String suffix : new String[]{"", ",\"commonAddress\":\"경기도 성남시 분당구\""})
            try (var result = new NaverPublicPlaceParser().parse(script("naver.search.ext.nmb.salt.__APOLLO_STATE__", detail(base + suffix)), target, Instant.EPOCH, NaverDirectIdentity.searchUri(target.target()))) {
                assertThat(result.usable()).isTrue();
            }
    }

    @Test void ignoresOnlyCertainlyNoncandidatePartialSummaries() {
        for (String name : new String[]{"다른식당", "<mark>다른식당</mark>", ""}) {
            String auxiliary = ",\"placeDetail({})\":{\"base\":{\"name\":\"" + name + "\"}}";
            assertThat(parse(script("naver.search.ext.nmb.salt.__APOLLO_STATE__", detail(BASE) + auxiliary)).usable()).isTrue();
        }
        for (String name : new String[]{"합성카페 성수점", "합성카페 강남점", "<span>다른식당</span>"}) {
            String auxiliary = ",\"placeDetail({})\":{\"base\":{\"name\":\"" + name + "\"}}";
            assertThat(parse(script("naver.search.ext.nmb.salt.__APOLLO_STATE__", detail(BASE) + auxiliary)).failure()).isEqualTo(NaverPlaceObservation.Failure.INVALID_RESPONSE);
        }
    }
    @ParameterizedTest @ValueSource(strings = {
        "const pattern = /PATTERN/g;", "function f() { return /PATTERN/; }", "if (true) /PATTERN/.test('');",
        "label: while (true) { break label\n/PATTERN/; }", "async function f() { for await (const item of items) /PATTERN/.test(''); }",
        "export default /PATTERN/;", "const value = new (/PATTERN/.constructor)();",
        "let i=1; const q=i++ / /PATTERN/.source.length;", "let i=1; const q=i-- / /PATTERN/.source.length;",
        "const q=function(){} / /PATTERN/.source.length;", "const q=class{} / /PATTERN/.source.length;",
        "label: {} /PATTERN/;", "switch(1){case 1:{} /PATTERN/;break;}",
        "const q=(() => {}) / /PATTERN/.source.length;", "const q=(true ? {} : {}) / /PATTERN/.source.length;",
        "export default function(){} /PATTERN/;", "export default class{} /PATTERN/;",
        "const q=true ? 1 : class{} / /PATTERN/.source.length;",
        "function* g(){yield\nfunction f(){} /PATTERN/.test('');}",
        "label:{break label\nfunction f(){} /PATTERN/;}",
        "while(true){continue\nfunction f(){} /PATTERN/;}",
        "debugger\nfunction f(){} /PATTERN/;", "debugger\n{} /PATTERN/;",
        "label:{break label\n{} /PATTERN/;}", "function* g(){yield\n{} /PATTERN/;}",
        "const q={x:async function(){} / /PATTERN/.source.length};",
        "class X{x=async function(){} / /PATTERN/.source.length;}",
        "const q={x:2 * function(){} / /PATTERN/.source.length};",
        "const q={...function(){} / /PATTERN/.source.length};"})
    void regexLiteralsCannotSupplyAPlace(String program) {
        String json = "{\"ROOT_QUERY\":{" + detail("\"id\":\"101\",\"name\":\"합성카페 성수점\",\"roadAddress\":\"서울 성동구 예시로 7\"") + "}}";
        String html = "<script type=\"module\">" + program.replace("PATTERN", "[;] naver.search.ext.nmb.salt.__APOLLO_STATE__ = " + json) + "</script>";
        assertThat(parse(html).failure()).isEqualTo(NaverPlaceObservation.Failure.NOT_FOUND);
        assertThat(parse(html + script("naver.search.ext.nmb.salt.__APOLLO_STATE__", detail(BASE))).usable()).isTrue();
    }
    @Test void dynamicTemplatesFailClosedWithoutReadingNestedTemplateData() {
        String data = script("naver.search.ext.nmb.salt.__APOLLO_STATE__", detail(BASE))
            .replace("<script>", "").replace("</script>", "");
        String dynamic = "<script>const x = `${`" + data + "`}`;</script>";
        assertThat(parse(dynamic).failure()).isEqualTo(NaverPlaceObservation.Failure.NOT_FOUND);
        assertThat(parse(dynamic + script("naver.search.ext.nmb.salt.__APOLLO_STATE__", detail(BASE))).usable()).isTrue();
        assertThat(parse("<script>const x=`plain`;" + data + "</script>").failure()).isEqualTo(NaverPlaceObservation.Failure.NOT_FOUND);
    }
    @Test void incompleteScriptsCannotKeepAnEarlierPartialAuthority() {
        String first = script("naver.search.ext.nmb.salt.__APOLLO_STATE__", detail(BASE)).replace("</script>", "");
        String conflicting = script("naver.search.ext.nmb.salt.__APOLLO_STATE__", detail(BASE.replace("예시로 7", "예시로 9"))).replace("<script>", "");
        for (String unsupported : new String[]{"const x=`${1}`;", "/* unfinished", "const x=/unfinished", "const x='unfinished", "if (", "const x=[1,", "const x=1];"}) {
            String incomplete = first + unsupported + "</script>";
            assertThat(parse(incomplete).failure()).as(unsupported).isEqualTo(NaverPlaceObservation.Failure.NOT_FOUND);
            assertThat(parse(incomplete + script("naver.search.ext.nmb.salt.__APOLLO_STATE__", detail(BASE))).usable()).isTrue();
        }
        assertThat(parse(first + "const x=`${1}`;" + conflicting).failure()).isEqualTo(NaverPlaceObservation.Failure.NOT_FOUND);
    }
    @Test void unsupportedJavaScriptCannotAuthorizeAnEmbeddedAssignment() {
        for (String before : new String[]{"const width = 12 / 2; ", "const width = {x:2} / 2; ", "const width = ({x:2}) / 2; ", "const pattern = /[/]data/; ",
            "let i=1; const q=i++ / 2; ", "let i=1; const q=i-- / 2; ", "let i=1; const q=i++/*gap*/ / 2; ",
            "const of=2; const q=of / 2; ", "const q=function(){} / 2; ", "const q=class{} / 2; ",
            "const q=true ? {} : {} / 2; ", "const q=async function(){} / 2; ", "const q=(() => {}) / 2; ", "const q={class:1}; ", "const q={function:1}; ",
            "class Example { class=1; } ", "class Example { function=1; } ",
            "const q={function(){}} / 2; ", "const q={get function(){return 1;}} / 2; ",
            "const q={x:function(){}} / 2; ", "const q={x:class{}} / 2; ", "const q={x:async function(){} / 2}; ",
            "class X{x=async function(){} / 2;} ", "const q={x:2 * function(){} / 2}; ",
            "const q={...function(){} / 2}; ", "const q={async function(){}} / 2; ",
            "const q={*function(){}} / 2; "})
        {
            String unsupported = script(before + "naver.search.ext.nmb.salt.__APOLLO_STATE__", detail(BASE));
            assertThat(parse(unsupported).failure()).as(before).isEqualTo(NaverPlaceObservation.Failure.NOT_FOUND);
            assertThat(parse(unsupported + script("naver.search.ext.nmb.salt.__APOLLO_STATE__", detail(BASE))).usable()).isTrue();
        }
    }

    @ParameterizedTest @ValueSource(strings = {"__APOLLO_STATE__", "APOLLO_STATE__", "window.__APOLLO_STATE__", "window.APOLLO_STATE__",
        "naver.search.ext.loc.salt.__APOLLO_STATE__", "naver.search.ext.nmb.salt.__APOLLO_STATE__"})
    void acceptsOnlyCompleteLiteralDataAssignments(String marker) {
        String complete = script(marker, detail(BASE));
        assertThat(parse(complete).usable()).isTrue();
        assertThat(parse(complete.replace(" = ", " /* gap */ = /* gap */ ")).usable()).isTrue();
        assertThat(parse(complete.replace(" = ", "\uFEFF=\uFEFF")).usable()).isTrue();
        assertThat(parse(complete.replace(";</script>", "</script>")).usable()).isTrue();
        for (String declaration : new String[]{"var ", "let ", "const "}) {
            String declared = script(declaration + marker, detail(BASE));
            assertThat(parse(script(declaration.strip() + "\uFEFF" + marker, detail(BASE))).usable()).isEqualTo(marker.indexOf('.') < 0);
            assertThat(parse(declared).usable()).isEqualTo(marker.indexOf('.') < 0);
        }
    }
    @Test void completeDataScriptStillRejectsSameIdAddressConflict() {
        String first = script("naver.search.ext.loc.salt.__APOLLO_STATE__", detail(BASE)).replace("</script>", "");
        String conflict = script("naver.search.ext.nmb.salt.__APOLLO_STATE__", detail(BASE.replace("예시로 7", "예시로 9"))).replace("<script>", "");
        assertThat(parse(first + conflict).failure()).isEqualTo(NaverPlaceObservation.Failure.IDENTITY_UNVERIFIED);
    }

    @Test void idBoundOperationCannotHideMissingOrConflictingDetailIdentity() {
        String list = "\"placeList\":{\"businesses\":{\"items\":[{" + BASE + "}]}}";
        for (String damaged : new String[]{"{}", "{\"base\":{}}", "{\"base\":{\"name\":\"다른식당\"}}",
            "{\"base\":{\"__typename\":\"OtherBase\"}}", "{\"base\":{" + BASE.replace("\"101\"", "\"202\"") + "}}"}) {
            String entry = "\"placeDetail({\\\"id\\\":\\\"101\\\"})\":" + damaged;
            assertThat(parse(script("naver.search.ext.nmb.salt.__APOLLO_STATE__", list + "," + entry)).failure())
                .as(damaged).isEqualTo(NaverPlaceObservation.Failure.INVALID_RESPONSE);
        }
        for (String args : new String[]{"{\"id\":null}", "{\"id\":\"bad\"}", "{\"id\":true}", "{\"id\":\"101\",\"id\":\"202\"}", "[]", "broken"}) {
            String key = "placeDetail(" + args + ")";
            String entry = tools.jackson.databind.json.JsonMapper.builder().build().writeValueAsString(key) + ":{\"base\":{" + BASE + "}}";
            assertThat(parse(script("naver.search.ext.nmb.salt.__APOLLO_STATE__", list + "," + entry)).failure())
                .as(args).isEqualTo(NaverPlaceObservation.Failure.INVALID_RESPONSE);
        }
        String valid = "\"placeDetail({\\\"id\\\":101})\":{\"base\":{" + BASE + "}}";
        assertThat(parse(script("naver.search.ext.nmb.salt.__APOLLO_STATE__", valid)).usable()).isTrue();
        for (String conflict : new String[]{"예시로 9", "예시로 70"})
            assertThat(parse(script("naver.search.ext.nmb.salt.__APOLLO_STATE__", list + "," + valid.replace("예시로 7", conflict))).failure())
                .isEqualTo(NaverPlaceObservation.Failure.IDENTITY_UNVERIFIED);
        assertThat(parse(script("naver.search.ext.nmb.salt.__APOLLO_STATE__", list + "," + valid.replace("성수점", "강남점"))).failure())
            .isEqualTo(NaverPlaceObservation.Failure.IDENTITY_UNVERIFIED);
        assertThat(parse(script("naver.search.ext.nmb.salt.__APOLLO_STATE__", list + ",\"placeDetail({})\":{\"base\":{\"name\":\"다른식당\"}}" )).usable()).isTrue();
    }
    @Test void partialDistrictAndSingleLevelRegionsAreParsedFromThisRecordOnly() {
        for (String observed : new String[]{"분당구 검토로 7", "성남시 분당구 검토로 7"}) {
            var target = new TargetProfile(new Target("합성카페 성수점", "경기 성남시 분당구 검토로 7", null, "CAFE", Instant.EPOCH), "성수점");
            String base = BASE.replace("서울특별시 성동구 예시로 7", observed) + ",\"commonAddress\":\"경기도 성남시 분당구\"";
            assertThat(new NaverPublicPlaceParser().parse(script("naver.search.ext.nmb.salt.__APOLLO_STATE__", detail(base)), target, Instant.EPOCH, NaverDirectIdentity.searchUri(target.target())).usable()).isTrue();
        }
        var sejong = new TargetProfile(new Target("합성카페 성수점", "세종 한누리대로 2130", null, "CAFE", Instant.EPOCH), "성수점");
        String base = BASE.replace("서울특별시 성동구 예시로 7", "한누리대로 2130") + ",\"commonAddress\":\"세종특별자치시\"";
        assertThat(new NaverPublicPlaceParser().parse(script("naver.search.ext.nmb.salt.__APOLLO_STATE__", detail(base)), sejong, Instant.EPOCH, NaverDirectIdentity.searchUri(sejong.target())).usable()).isTrue();
        assertThat(new NaverPublicPlaceParser().parse(script("naver.search.ext.nmb.salt.__APOLLO_STATE__", detail(base.replace("세종특별자치시", "부산광역시"))), sejong, Instant.EPOCH, NaverDirectIdentity.searchUri(sejong.target())).usable()).isFalse();
    }


    @ParameterizedTest @ValueSource(strings = {"loc", "nmb"})
    void wholeBootstrapUsesTheSamePlaceIdentityFieldsAndPhotos(String namespace) {
        String fields = ",\"placeMenus\":{\"items\":[{\"name\":\"합성라떼\",\"badges\":[\"repr\"],\"price\":{\"priceType\":\"fixed\",\"displayText\":\"6,000원\"}}]},"
            + "\"parkingInfo\":{\"description\":\"매장 앞 무료 주차 가능\"},"
            + "\"newBusinessHours\":[{\"businessHours\":[{\"day\":\"매일\",\"businessHours\":{\"start\":\"09:00\",\"end\":\"21:00\"},\"showEndsNextDay\":false,\"breakHours\":[],\"lastOrderTimes\":[]}]}]";
        String entry = namespace.equals("loc") ? "\"placeList\":{\"businesses\":{\"items\":[{" + BASE + fields + "}]}}"
            : "\"placeDetail\":{\"base\":{" + BASE + "}" + fields + "}";
        String state = "{\"ROOT_QUERY\":{" + entry + "}}";
        try (var result = parse(NaverApolloStateTest.envelope(namespace, state))) {
            assertThat(result.usable()).isTrue(); assertThat(result.photos()).hasSize(1);
            assertThat(result.fields().values()).allSatisfy(value -> assertThat(value.status()).isEqualTo(
                com.pinpop.placeenrichment.domain.persistence.NeutralEnrichmentResult.FieldStatus.PRESENT));
            assertThat(result.fields().get(com.pinpop.placeenrichment.domain.mapfirst.MapFirstTypes.Field.MENU).values()).containsExactly("대표 합성라떼");
            assertThat(result.fields().get(com.pinpop.placeenrichment.domain.mapfirst.MapFirstTypes.Field.PRICE).values()).containsExactly("합성라떼: 6,000원");
        }
        assertThat(parse(NaverApolloStateTest.envelope(namespace, state.replace("예시로 7", "예시로 9"))).failure())
            .isEqualTo(NaverPlaceObservation.Failure.IDENTITY_UNVERIFIED);
        assertThat(parse(NaverApolloStateTest.envelope(namespace, state.replace("성수점", "강남점"))).usable()).isFalse();
    }

}
