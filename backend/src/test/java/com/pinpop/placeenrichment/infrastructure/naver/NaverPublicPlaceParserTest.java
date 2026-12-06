package com.pinpop.placeenrichment.infrastructure.naver;

import java.net.URI;
import java.nio.charset.StandardCharsets;
import java.time.Instant;
import java.util.*;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;
import com.pinpop.placeenrichment.domain.mapfirst.*;
import com.pinpop.placeenrichment.domain.mapfirst.MapFirstTypes.*;
import com.pinpop.placeenrichment.domain.mapfirst.MapFirstSourceSelection.TargetProfile;
import com.pinpop.placeenrichment.domain.mapfirst.NaverPlaceObservation.*;
import com.pinpop.placeenrichment.domain.persistence.NeutralEnrichmentResult.FieldStatus;
import static org.assertj.core.api.Assertions.*;

class NaverPublicPlaceParserTest {
    static final Instant NOW = Instant.parse("2026-10-17T00:00:00Z");
    static final TargetProfile TARGET = new TargetProfile(new Target("합성카페 성수점", "서울 성동구 예시로 7", null, "CAFE", NOW), "성수점");
    private final NaverPublicPlaceParser parser = new NaverPublicPlaceParser();
    private NaverPlaceObservation parse(String html) { return parser.parse(html, TARGET, NOW, NaverDirectIdentity.searchUri(TARGET.target())); }
    static String fixture(String name) throws Exception {
        try (var stream = NaverPublicPlaceParserTest.class.getResourceAsStream("/placeenrichment/naver-direct-v1/" + name + ".html")) {
            return new String(Objects.requireNonNull(stream).readAllBytes(), StandardCharsets.UTF_8);
        }
    }
    @Test void sufficientListDoesNotNeedDetailOrRepresentativenessForPracticalCompletion() throws Exception {
        try (var observed = parse(fixture("list-complete"))) {
            assertThat(observed.layout()).isEqualTo(Layout.LIST_ONLY);
            assertThat(observed.parseStatus()).isEqualTo(ParseStatus.VALID);
            assertThat(observed.unverifiedFields()).isEmpty();
            assertThat(observed.fields().values()).allSatisfy(value -> assertThat(value.status()).isEqualTo(FieldStatus.PRESENT));
            assertThat(observed.fields().get(Field.MENU).values()).containsExactly("대표 합성 케이크", "합성 라떼");
            assertThat(observed.fields().get(Field.PRICE).values()).contains("합성 라떼: 6,000원 (큰 잔)");
            assertThat(observed.fields().get(Field.PARKING).values().getFirst()).contains("옆 건물", "구매 시 1시간 무료");
            assertThat(observed.fields().get(Field.BUSINESS_HOURS).values().getFirst()).contains("1층", "매일", "휴게 15:00–16:00", "라스트오더 20:30", "공휴일");
            assertThat(observed.photos()).hasSize(2);
            assertThat(observed.photos().getFirst().variants()).hasSize(2);
            assertThat(observed.photos().get(1).description()).isNull();
            assertThat(observed.toString()).doesNotContain("합성", "http");
        }
    }
    @Test void parserDistinguishesSharedPhotoSizeFromDimensionsOfOneObservedUrl() {
        String original = "https://images.example.org/original.jpg";
        String thumbnail = "https://images.example.org/thumbnail.jpg";
        String medium = "https://images.example.org/medium.jpg";
        var row = Map.<String, Object>of("originalUrl", original, "url", thumbnail, "width", 4000, "height", 3000,
            "variants", List.of(Map.of("url", medium, "width", 1600, "height", 1200)));
        try (var observed = parse(photoHtml(List.of(row), null));
             var selected = NaverDirectImageCandidates.selectProgressive(List.of(observed), List.of(), List.of())) {
            assertThat(observed.photos().getFirst().variants()).hasSize(3);
            assertThat(observed.photos().getFirst().variants().stream().filter(Variant::dimensionsBoundToUrl))
                .extracting(Variant::url).containsExactly(URI.create(medium));
            assertThat(selected.candidates()).singleElement().satisfies(photo ->
                assertThat(photo.variants()).containsExactly(URI.create(medium), URI.create(original)));
        }
    }

    @Test void targetDetailReferencesHaveEquivalentFactsAndAreReleased() throws Exception {
        var observed = parse(fixture("detail-refs"));
        assertThat(observed.layout()).isEqualTo(Layout.DETAIL_ONLY);
        assertThat(observed.fields().values()).allSatisfy(value -> assertThat(value.status()).isEqualTo(FieldStatus.PRESENT));
        observed.close(); assertThat(observed.photos()).isEmpty();
    }
    @Test void currentStatusAndUnrelatedParkingProseRemainUnknown() throws Exception {
        var observed = parse(fixture("list-incomplete"));
        assertThat(observed.usable()).isTrue();
        assertThat(observed.fields().get(Field.MENU).status()).isEqualTo(FieldStatus.PRESENT);
        assertThat(observed.fields().get(Field.PARKING).status()).isEqualTo(FieldStatus.UNKNOWN);
        assertThat(observed.fields().get(Field.BUSINESS_HOURS).status()).isEqualTo(FieldStatus.UNKNOWN);
    }
    @ParameterizedTest @ValueSource(strings = {"주차 여부 미확인", "주차 정보는 매장에 문의해주세요", "주차 가능 여부 안내 없음"})
    void uncertainParkingCannotMakeListOnlyReady(String description) throws Exception {
        var observed = parse(fixture("list-complete").replace("주차 가능. 옆 건물 주차장 이용, 구매 시 1시간 무료.", description));
        assertThat(observed.fields().get(Field.PARKING).status()).isEqualTo(FieldStatus.UNKNOWN);
        assertThat(observed.fields().get(Field.PARKING).values()).isEmpty();
        assertThat(observed.fields().get(Field.MENU).status()).isEqualTo(FieldStatus.PRESENT);
        assertThat(observed.fields().get(Field.BUSINESS_HOURS).status()).isEqualTo(FieldStatus.PRESENT);
    }
    @ParameterizedTest @ValueSource(strings = {"주차: 건물 지하 2층", "주차 위치: 매장 뒤편 전용 주차장"})
    void explicitParkingLocationSatisfiesThePracticalField(String description) throws Exception {
        var observed = parse(fixture("list-complete").replace("주차 가능. 옆 건물 주차장 이용, 구매 시 1시간 무료.", description));
        assertThat(observed.fields().get(Field.PARKING).status()).isEqualTo(FieldStatus.PRESENT);
        assertThat(observed.fields().get(Field.PARKING).values()).containsExactly(description);
    }
    @Test void parkingAvailabilityWithUnconfirmedConditionsRemainsPartial() throws Exception {
        var observed = parse(fixture("list-complete").replace("주차 가능. 옆 건물 주차장 이용, 구매 시 1시간 무료.", "주차 가능. 무료 여부는 문의해주세요."));
        assertThat(observed.fields().get(Field.PARKING).status()).isEqualTo(FieldStatus.PARTIAL);
        assertThat(observed.fields().get(Field.PARKING).values()).containsExactly("주차 가능. 무료 여부는 문의해주세요.");
    }
    @Test void brokenMenuReferenceDoesNotEraseIndependentFieldsOrValidMenu() throws Exception {
        String source = fixture("detail-refs").replace("{\"__ref\":\"Menu:2\"}", "{\"__ref\":\"Missing:2\"}");
        var observed = parse(source);
        assertThat(observed.parseStatus()).isEqualTo(ParseStatus.PARTIAL);
        assertThat(observed.unverifiedFields()).containsExactly(Field.MENU, Field.PRICE);
        assertThat(observed.fields().get(Field.MENU).status()).isEqualTo(FieldStatus.PARTIAL);
        assertThat(observed.fields().get(Field.MENU).values()).containsExactly("합성 라떼");
        assertThat(observed.fields().get(Field.PARKING).status()).isEqualTo(FieldStatus.PRESENT);
        assertThat(observed.fields().get(Field.BUSINESS_HOURS).status()).isEqualTo(FieldStatus.PRESENT);
    }
    @Test void unresolvedParkingRefAndMissingHourConditionsAreLocal() throws Exception {
        String source = fixture("list-complete").replace("\"basicParking\":null", "\"basicParking\":{\"__ref\":\"cycle\"}")
            .replace("\"lastOrderTimes\":[{\"type\":\"음료\",\"time\":\"20:30\"}],", "");
        var observed = parse(source);
        assertThat(observed.unverifiedFields()).containsExactly(Field.BUSINESS_HOURS, Field.PARKING);
        assertThat(observed.fields().get(Field.MENU).status()).isEqualTo(FieldStatus.PRESENT);
        assertThat(observed.fields().get(Field.BUSINESS_HOURS).status()).isEqualTo(FieldStatus.PARTIAL);
    }
    @Test void sojuOnlyDoesNotSatisfyRestaurantAndAbsenceOfBadgeDoesNotInvalidateFood() throws Exception {
        var source = fixture("list-complete").replace("합성 라떼", "소주").replace("합성 케이크", "맥주");
        assertThat(parse(source).fields().get(Field.MENU).status()).isEqualTo(FieldStatus.UNKNOWN);
        assertThat(parse(fixture("list-complete").replace("[\"repr\"]", "[]")).fields().get(Field.MENU).status()).isEqualTo(FieldStatus.PRESENT);
    }
    @Test void explicitNoParkingAndOvernightAndFloorHoursKeepConditions() throws Exception {
        String source = fixture("list-complete").replace("주차 가능. 옆 건물 주차장 이용, 구매 시 1시간 무료.", "주차 불가")
            .replace("21:00", "01:00").replace("20:30", "00:30").replace("\"showEndsNextDay\":false", "\"showEndsNextDay\":true");
        var observed = parse(source);
        assertThat(observed.fields().get(Field.PARKING).values()).containsExactly("주차 불가");
        assertThat(observed.fields().get(Field.BUSINESS_HOURS).status()).isEqualTo(FieldStatus.PRESENT);
        assertThat(observed.fields().get(Field.BUSINESS_HOURS).values().getFirst()).contains("익일 종료", "1층", "00:30");
    }
    @Test void currentStatusForAnotherFloorCannotBeCompletedByTheFirstFloorsSchedule() throws Exception {
        String source = fixture("list-complete").replace("\"newBusinessHours\":[", "\"newBusinessHours\":[{\"name\":\"2층\",\"businessStatusDescription\":\"오늘 20:00 마감\"},");
        assertThat(source).isNotEqualTo(fixture("list-complete"));
        var observed = parse(source);
        assertThat(observed.fields().get(Field.BUSINESS_HOURS).status()).isEqualTo(FieldStatus.PARTIAL);
        assertThat(observed.unverifiedFields()).contains(Field.BUSINESS_HOURS);
        assertThat(observed.fields().get(Field.BUSINESS_HOURS).values().getFirst()).contains("1층");
        assertThat(observed.fields().get(Field.MENU).status()).isEqualTo(FieldStatus.PRESENT);
    }
    @Test void partialWeekAndUnsupportedPriceTypeAreNotPresent() throws Exception {
        var observed = parse(fixture("list-complete").replace("매일", "월~금").replace("\"priceType\":\"fixed\"", "\"priceType\":\"unknown\""));
        assertThat(observed.fields().get(Field.BUSINESS_HOURS).status()).isEqualTo(FieldStatus.PARTIAL);
        assertThat(observed.fields().get(Field.PRICE).status()).isEqualTo(FieldStatus.UNKNOWN);
        assertThat(observed.unverifiedFields()).containsExactly(Field.BUSINESS_HOURS, Field.PRICE);
    }
    @Test void otherBranchOtherStoreOldAddressAndAmbiguousIdsRejectEveryPhotoAndFact() throws Exception {
        String original = fixture("list-complete");
        for (String source : List.of(original.replace("성수점", "강남점"), original.replace("합성카페", "다른카페"), original.replace("예시로 7", "예시로 9"),
            original.replace("\"adBusinesses\"", "\"unused\"").replace("{\"__ref\":\"PlaceListBusinessesItem:101\"}",
                "{\"__ref\":\"PlaceListBusinessesItem:101\"},{\"id\":\"102\",\"name\":\"합성카페 성수점\",\"roadAddress\":\"서울 성동구 예시로 7\"}"))) {
            var observed = parse(source); assertThat(observed.usable()).isFalse(); assertThat(observed.photos()).isEmpty();
        }
    }
    @Test void rootScopeIgnoresAdsRecommendationsAndUnrelatedState() throws Exception {
        var observed = parse(fixture("list-complete"));
        assertThat(observed.usable()).isTrue();
        assertThat(observed.photos().stream().flatMap(p -> p.variants().stream()).map(v -> v.url().getPath()))
            .doesNotContain("/advert.jpg", "/unrelated.jpg");
        assertThat(parse(fixture("list-complete").replace("placeList(", "recommendations(")).usable()).isFalse();
    }
    @ParameterizedTest @ValueSource(strings = {"{broken}", "{\"ROOT_QUERY\":{},\"ROOT_QUERY\":{}}", "{\"ROOT_QUERY\":{\"__ref\":\"loop\"},\"loop\":{\"__ref\":\"loop\"}}"})
    void malformedDuplicateAndIdentityCyclesRejectAll(String json) {
        var observed = parse("<script>window.__APOLLO_STATE__ = " + json + ";</script>");
        assertThat(observed.failure()).isEqualTo(Failure.INVALID_RESPONSE); assertThat(observed.photos()).isEmpty();
    }
    @Test void stringsCommentsAndNonobjectAssignmentsAreNotExecuted() throws Exception {
        assertThat(parse("<script>let x = 'APOLLO_STATE__ = {}'; // APOLLO_STATE__ = {}\n</script>").usable()).isFalse();
        assertThat(parse("<script>APOLLO_STATE__ = evil()</script>").failure()).isEqualTo(Failure.INVALID_RESPONSE);
        assertThat(parse("<html>검색 공통 UI</html>").failure()).isEqualTo(Failure.NOT_FOUND);
        assertThat(parse("<html><div id=\"captcha\">challenge</div></html>").failure()).isEqualTo(Failure.ACCESS_BLOCKED);
    }
    @Test void strictDepthAndNodeCapsRejectBeforeSelection() {
        assertThat(parse("<script>APOLLO_STATE__ = {\"nested\":" + "[".repeat(33) + "0" + "]".repeat(33) + "}</script>").failure()).isEqualTo(Failure.INVALID_RESPONSE);
        assertThat(parse("<script>APOLLO_STATE__ = {\"nodes\":[" + "0,".repeat(20000) + "0]}</script>").failure()).isEqualTo(Failure.INVALID_RESPONSE);
    }
    @Test void categoryApplicabilityIsConservative() {
        assertThat(NaverPublicPlaceParser.applicability("카페,디저트")).isEqualTo(MenuApplicability.FOOD);
        assertThat(NaverPublicPlaceParser.applicability("미술관")).isEqualTo(MenuApplicability.NON_FOOD);
        assertThat(NaverPublicPlaceParser.applicability("팝업스토어")).isEqualTo(MenuApplicability.UNKNOWN);
    }
    @Test void hiddenWhitespaceAndFixedAliasesAreComparisonOnly() throws Exception {
        var observed = parse(fixture("list-complete").replace("합성카페 성수점", "합성\u200b카페\u00a0성수점"));
        assertThat(observed.usable()).isTrue();
        assertThat(NaverDirectIdentity.addressMatches("전남 고흥군 예시길 1", "전라남도 고흥군 예시길 1")).isTrue();
        assertThat(NaverDirectIdentity.addressMatches("서울 성동구 예시로 7 2층", "서울특별시 성동구 예시로 7 3층")).isFalse();
        assertThat(NaverDirectIdentity.query(TARGET.target())).isEqualTo("합성카페 성수점 서울 성동구");
        assertThat(NaverDirectIdentity.query(TARGET.target())).doesNotContain("예시로", "7");
    }
    private static String photoHtml(List<Map<String,Object>> photos, String primary) {
        var base = new LinkedHashMap<String,Object>(Map.of("id", "12345", "name", "합성카페 성수점", "roadAddress", "서울 성동구 예시로 7", "category", "카페", "photos", photos));
        if (primary != null) base.put("imageUrl", primary);
        return "<script>window.__APOLLO_STATE__=" + tools.jackson.databind.json.JsonMapper.builder().build().writeValueAsString(Map.of("ROOT_QUERY", Map.of("placeList", Map.of("businesses", List.of(base))))) + ";</script>";
    }
    @Test void explicitMovingMediaIsExcludedAcrossAllObservedFieldsAndFallbackAliases() {
        String alias = "https://images.example.org/alias.jpg";
        for (String key : List.of("type", "mediaType", "contentType")) for (String kind : List.of("clip", "CLIP", "video", "VIDEO", "video/mp4")) {
            var moving = new LinkedHashMap<String,Object>(Map.of("originalUrl", alias, "url", "https://images.example.org/thumb.jpg", "description", "음식"));
            moving.put(key, kind);
            try (var observed = parse(photoHtml(List.of(moving), alias))) {
                assertThat(observed.usable()).isTrue(); assertThat(observed.photos()).as(key + kind).isEmpty();
            }
        }
    }
    @Test void clipGroupCannotReturnThroughAnotherRowTransitiveAliasOrPrimaryImage() {
        String a = "https://images.example.org/a.jpg", b = "https://images.example.org/b.jpg", c = "https://images.example.org/c.jpg";
        var rows = List.<Map<String,Object>>of(Map.of("type", "clip", "url", a), Map.of("url", a, "originalUrl", b), Map.of("url", b, "originalUrl", c));
        try (var observed = parse(photoHtml(rows, c))) { assertThat(observed.usable()).isTrue(); assertThat(observed.photos()).isEmpty(); }
        var withNext = new ArrayList<Map<String,Object>>(rows); withNext.add(Map.of("url", "https://postfiles.pstatic.net/clip-scene.png", "description", "음식과 간판"));
        try (var observed = parse(photoHtml(withNext, c))) {
            assertThat(observed.photos()).singleElement().satisfies(photo -> { assertThat(photo.order()).isEqualTo(3); assertThat(photo.description()).isEqualTo("음식과 간판"); });
        }
    }
    @Test void exactClipHostAndNormalTypesPreserveNextUnknownPhoto() {
        var rows = List.<Map<String,Object>>of(
            Map.of("originalUrl", "https://images.example.org/alias.jpg", "url", "https://CLIP-SERVICE-PHINF.PSTATIC.NET/clip.jpg", "description", "음식"),
            Map.of("type", "photo", "url", "https://postfiles.pstatic.net/scene.png"),
            Map.of("url", "https://images.example.org/clip-scene.png?type=clip", "contentType", "image/png"));
        try (var observed = parse(photoHtml(rows, null))) {
            assertThat(observed.photos()).hasSize(2); assertThat(observed.photos()).allSatisfy(photo -> assertThat(photo.description()).isNull());
            try (var selected = NaverDirectImageCandidates.select(observed, List.of(), List.of())) {
                assertThat(selected.candidates().stream().map(c -> c.url().getPath())).containsExactly("/scene.png", "/clip-scene.png");
            }
        }
    }

    @Test void clipUrlOnlyExclusionsNeverInventMovingMediaMetadata() {
        String original="https://images.example.org/original.jpg",clip="https://clip-service-phinf.pstatic.net/clip.jpg",next="https://images.example.org/next.jpg";
        var photos=List.<Map<String,Object>>of(
            Map.of("type","photo","originalUrl",original,"url",clip),
            Map.of("type","photo","originalUrl",original,"url","http://clip-service-phinf.pstatic.net/clip.jpg"),
            Map.of("type","photo","url",original,"variants",List.of(Map.of("url",clip,"width","invalid"))),
            Map.of("type","photo","url",original,"variants",List.of(Map.of("url",clip,"contentType","image/jpeg")))
        );
        for(var photo:photos) try(var observed=parse(photoHtml(List.of(photo,Map.of("url",original),Map.of("url",next)),original));
                var selected=NaverDirectImageCandidates.select(observed,List.of(),List.of())) {
            assertThat(observed.usable()).isTrue();
            assertThat(observed.observedVariantGroups().stream().filter(ObservedVariantGroup::rejected)).singleElement()
                .satisfies(group->assertThat(group.rejectionReasons()).containsExactly(ImageExclusionReason.CLIP_URL));
            assertThat(selected.candidates()).singleElement().satisfies(value->assertThat(value.url().toString()).isEqualTo(next));
            assertThat(selected.exclusionCounts()).containsExactlyEntriesOf(Map.of(ImageExclusionReason.CLIP_URL,1));
        }
    }
    @Test void movingMetadataAndClipUrlsKeepOnlyTheirActualGroupReasons() {
        String original="https://images.example.org/original.jpg",clip="https://clip-service-phinf.pstatic.net/clip.jpg";
        for(boolean clipUrl:List.of(false,true)) for(boolean variant:List.of(false,true)) {
            Map<String,Object> moving=Map.of("originalUrl",original,"url",clipUrl?clip:original,"mediaType","video/mp4");
            Map<String,Object> photo=variant?Map.of("type","photo","url",original,"variants",List.of(moving)):moving;
            var expected=clipUrl?Set.of(ImageExclusionReason.MOVING_MEDIA,ImageExclusionReason.CLIP_URL):Set.of(ImageExclusionReason.MOVING_MEDIA);
            try(var observed=parse(photoHtml(List.of(photo),original));var selected=NaverDirectImageCandidates.select(observed,List.of(),List.of())) {
                assertThat(observed.usable()).isTrue();assertThat(selected.candidates()).isEmpty();
                assertThat(selected.exclusions()).singleElement().satisfies(value->assertThat(value.reasons()).isEqualTo(expected));
                assertThat(selected.exclusionCounts().keySet()).isEqualTo(expected);
            }
        }
    }

    @Test void unsafeClipThumbnailStillExcludesItsSafeExplicitOriginal() {
        String original = "https://images.example.org/original.jpg";
        for (String thumbnail : List.of("http://clip-service-phinf.pstatic.net/clip.jpg", "https://CLIP-SERVICE-PHINF.PSTATIC.NET./clip.jpg")) {
            try (var observed = parse(photoHtml(List.of(Map.of("originalUrl", original, "url", thumbnail)), original))) {
                assertThat(observed.usable()).isTrue(); assertThat(observed.photos()).isEmpty();
            }
        }
    }

    @Test void malformedOptionalVariantsCannotEraseAlreadyObservedVideoOwnership() {
        String original = "https://images.example.org/original.jpg";
        try (var observed = parse(photoHtml(List.of(Map.of("type", "clip", "originalUrl", original, "variants", Map.of("__ref", "AbsentImage:1"))), original))) {
            assertThat(observed.usable()).isTrue(); assertThat(observed.photos()).isEmpty();
        }
    }

    @Test void malformedSiblingVariantCannotHideNegativeGroupAliases() {
        String a="https://images.example.org/a.jpg", b="https://images.example.org/b.jpg", next="https://postfiles.pstatic.net/normal.png";
        for (boolean topVideo : List.of(false,true)) for (boolean badFirst : List.of(false,true)) {
            Map<String,Object> broken=Map.of("__ref","MissingVariant:1");
            Map<String,Object> known=topVideo?Map.of("url",b):Map.of("url",b,"originalUrl","https://clip-service-phinf.pstatic.net/c.jpg");
            var row=new LinkedHashMap<String,Object>(Map.of("type",topVideo?"video":"photo","url",a,"variants",badFirst?List.of(broken,known):List.of(known,broken)));
            try (var observed=parse(photoHtml(List.of(row,Map.of("url",b),Map.of("url",next)),b))) {
                assertThat(observed.usable()).isTrue();
                try(var selected=NaverDirectImageCandidates.select(observed,List.of(),List.of())) {
                    assertThat(selected.candidates()).singleElement().satisfies(c->assertThat(c.url().toString()).isEqualTo(next));
                }
            }
        }
    }
    @Test void movingVariantTypeAndImageUrlJoinTheWholeExplicitGroup() {
        String original="https://images.example.org/original.jpg", alias="https://images.example.org/alias.jpg";
        for(String key:List.of("type","mediaType","contentType")) {
            var variant=new LinkedHashMap<String,Object>(Map.of("imageUrl",alias));variant.put(key,"video/mp4");
            try(var observed=parse(photoHtml(List.of(Map.of("url",original,"variants",List.of(variant)),Map.of("url",alias)),alias))) {
                assertThat(observed.usable()).isTrue();assertThat(observed.photos()).isEmpty();
            }
        }
    }


    @Test void parsedNegativeComponentsReachTavilyWithoutLosingTransitiveOrMalformedMetadataAliases() {
        String a = "https://images.example.org/a.jpg", b = "https://images.example.org/b.jpg", c = "https://images.example.org/c.jpg";
        URI page = URI.create("https://blog.example.org/target");
        for (boolean reverse : List.of(false, true)) for (boolean malformedDescription : List.of(false, true)) {
            var moving = new LinkedHashMap<String,Object>(Map.of("url", a, "originalUrl", b, "mediaType", "video/mp4"));
            moving.put("description", malformedDescription ? Map.of("bad", "not text") : "음식");
            var rows = new ArrayList<Map<String,Object>>(List.of(moving, Map.of("url", b, "originalUrl", c),
                Map.of("url", "https://postfiles.pstatic.net/ordinary.png", "description", "실내"),
                Map.of("url", "https://images.example.org/unknown.jpg")));
            if (reverse) Collections.reverse(rows);
            try (var observed = parse(photoHtml(rows, c));
                 var web = NaverDirectImageCandidates.capture(page, MapFirstImageCandidates.Layer.EXTRACT,
                    "# 합성카페 성수점\n서울 성동구 예시로 7\n![음식](" + c + ")\n"
                    + "# 다른카페 강남점\n서울 강남구 다른로 3\n![음식](https://images.example.org/other.jpg)",
                    List.of(), TARGET, false);
                 var selected = NaverDirectImageCandidates.select(observed,
                    List.of(new NaverDirectImageCandidates.AcceptedPage(page, 0)), List.of(web))) {
                assertThat(observed.usable()).isTrue();
                assertThat(observed.observedVariantGroups().stream().filter(ObservedVariantGroup::rejected)).singleElement().satisfies(group ->
                    assertThat(group.variants().stream().map(v -> v.url().toString())).containsExactlyInAnyOrder(a, b, c));
                assertThat(selected.candidates().stream().map(candidate -> candidate.url().getPath()))
                    .containsExactly("/ordinary.png", "/unknown.jpg");
            }
        }
    }
    @Test void observationCloseDropsNegativeUrlsAndForeignVenueMediaCannotContaminateTarget() {
        String a = "https://images.example.org/target.jpg";
        String html = photoHtml(List.of(Map.of("url", a)), null);
        String foreign = "{\"id\":\"777\",\"name\":\"다른카페 강남점\",\"roadAddress\":\"서울 강남구 다른로 3\","
            + "\"photos\":[{\"url\":\"" + a + "\",\"mediaType\":\"clip\"}]}";
        html = html.replace("\"businesses\":[", "\"businesses\":[" + foreign + ",");
        try (var observed = parse(html)) {
            assertThat(observed.photos()).hasSize(1); assertThat(observed.observedVariantGroups()).allMatch(group -> !group.rejected());
        }
        var observed = parse(photoHtml(List.of(Map.of("url", a, "type", "clip")), null));
        assertThat(observed.observedVariantGroups()).hasSize(1); observed.close();
        assertThat(observed.photos()).isEmpty(); assertThat(observed.observedVariantGroups()).isEmpty();
    }

    @Test void ineligiblePhotoStillCarriesObservedAliasesForLaterCrossSourceMediaRejection() {
        String a = "https://images.example.org/a.jpg", b = "https://images.example.org/b.jpg";
        URI page = URI.create("https://blog.example.org/target");
        for (String bad : List.of("description", "caption", "alt", "category", "variants")) {
            var bridge = new LinkedHashMap<String,Object>(Map.of("url", a, "originalUrl", b)); bridge.put(bad, 123);
            try (var observed = parse(photoHtml(List.of(bridge), null));
                 var web = NaverDirectImageCandidates.capture(page, MapFirstImageCandidates.Layer.EXTRACT, "",
                    List.of(new NaverDirectImageCandidates.ImageInput(List.of(
                        new Variant(URI.create(a), false, null, null),
                        new Variant(URI.create("https://clip-service-phinf.pstatic.net/video.jpg"), false, null, null)), "음식", false),
                        new NaverDirectImageCandidates.ImageInput(List.of(new Variant(URI.create(b), false, null, null)), "실내", false)), TARGET, true);
                 var selected = NaverDirectImageCandidates.select(observed,
                    List.of(new NaverDirectImageCandidates.AcceptedPage(page, 0)), List.of(web))) {
                assertThat(observed.usable()).isTrue(); assertThat(observed.photos()).as(bad).isEmpty();
                assertThat(observed.observedVariantGroups()).singleElement().satisfies(group -> {
                    assertThat(group.rejected()).isFalse();
                    assertThat(group.variants().stream().map(v -> v.url().toString())).containsExactlyInAnyOrder(a, b);
                });
                assertThat(selected.candidates()).as(bad).isEmpty();
            }
        }
    }
    @Test void laterSameTargetPhotoListsContributeNegativesWithoutChangingPositiveListPriority() {
        String a = "https://images.example.org/a.jpg", ordinary = "https://images.example.org/preferred.jpg";
        URI page = URI.create("https://blog.example.org/target");
        for (boolean emptyPrimary : List.of(false, true)) {
            List<Map<String,Object>> primary = emptyPrimary ? List.of() : List.of(Map.of("url", ordinary));
            String html = photoHtml(List.of(Map.of("url", a, "type", "video"),
                Map.of("url", "https://images.example.org/later-normal.jpg")), a);
            String top = tools.jackson.databind.json.JsonMapper.builder().build().writeValueAsString(primary);
            html = html.replace("\"photos\":", "\"topPhotos\":" + top + ",\"photos\":");
            try (var observed = parse(html);
                 var web = NaverDirectImageCandidates.capture(page, MapFirstImageCandidates.Layer.EXTRACT,
                    "![음식](" + a + ")", List.of(), TARGET, true);
                 var selected = NaverDirectImageCandidates.select(observed,
                    List.of(new NaverDirectImageCandidates.AcceptedPage(page, 0)), List.of(web))) {
                assertThat(observed.usable()).isTrue();
                assertThat(observed.observedVariantGroups().stream().filter(ObservedVariantGroup::rejected)).hasSize(1);
                assertThat(selected.candidates().stream().map(c -> c.url().toString()))
                    .containsExactlyElementsOf(emptyPrimary ? List.of() : List.of(ordinary));
            }
        }
    }
}
