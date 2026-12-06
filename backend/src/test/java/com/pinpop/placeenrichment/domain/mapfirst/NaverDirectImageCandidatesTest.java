package com.pinpop.placeenrichment.domain.mapfirst;

import java.net.URI;
import java.time.Instant;
import java.util.*;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;
import com.pinpop.placeenrichment.domain.mapfirst.NaverDirectImageCandidates.*;
import com.pinpop.placeenrichment.domain.mapfirst.NaverPlaceObservation.*;
import com.pinpop.placeenrichment.domain.mapfirst.MapFirstImageCandidates.Layer;
import com.pinpop.placeenrichment.domain.mapfirst.MapFirstImageCandidates.Basis;
import com.pinpop.placeenrichment.domain.mapfirst.MapFirstTypes.*;
import com.pinpop.placeenrichment.domain.mapfirst.MapFirstSourceSelection.TargetProfile;
import static org.assertj.core.api.Assertions.*;
import static com.pinpop.placeenrichment.domain.mapfirst.NaverDirectImageCandidates.capture;
import static com.pinpop.placeenrichment.domain.mapfirst.NaverDirectImageCandidates.clip;
import static com.pinpop.placeenrichment.domain.mapfirst.NaverDirectImageCandidates.sticker;

class NaverDirectImageCandidatesTest {
    private static final Instant NOW = Instant.parse("2026-10-17T00:00:00Z");
    private static final TargetProfile TARGET = new TargetProfile(new Target("합성카페 성수점", "서울 성동구 예시로 7", null, "CAFE", NOW), "성수점");
    private static final URI PAGE = URI.create("https://blog.example.org/target");
    private static Variant v(String file) { return new Variant(URI.create("https://images.example.org/" + file), false, null, null); }
    private static ImageInput image(String file, String description) { return new ImageInput(List.of(v(file)), description, false); }
    private static Page page(String body, List<ImageInput> images) { return capture(PAGE, Layer.EXTRACT, body, images, TARGET, true); }
    private static String markup(String file, String caption) { return "![" + caption + "](https://images.example.org/" + file + ")\n"; }
    private static Selection select(Page... pages) { return NaverDirectImageCandidates.select(null, List.of(new AcceptedPage(PAGE, 0)), List.of(pages)); }
    private static NaverPlaceObservation naver(Photo... photos) {
        return naver(List.of(photos), List.of());
    }
    private static NaverPlaceObservation naver(List<Photo> photos, List<ObservedVariantGroup> observed) {
        Map<Field, Evidence> fields = new EnumMap<>(Field.class); NaverPlaceObservation.FIELDS.forEach(f -> fields.put(f, Evidence.unknown()));
        return new NaverPlaceObservation(Layout.LIST_ONLY, ParseStatus.VALID, Failure.NONE, List.of(), fields, MenuApplicability.FOOD,
            List.of(), photos, observed, NOW, "a".repeat(64));
    }
    @Test void progressiveSelectionPrefersOutputSizedObservedVariants() {
        var original = new Variant(v("original.jpg").url(), true, 4000, 3000);
        var justAbove = new Variant(v("medium.jpg").url(), false, 1200, 1600);
        var below = new Variant(v("small.jpg").url(), false, 900, 600);
        var narrow = new Variant(v("strip.jpg").url(), false, 200, 1280);
        try (var observation = naver(new Photo(List.of(original, below, narrow, justAbove), "실내", 0));
             var selection = NaverDirectImageCandidates.selectProgressive(List.of(observation), List.of(), List.of());
             var legacy = NaverDirectImageCandidates.selectJoint(List.of(observation), List.of(), List.of(), true)) {
            assertThat(selection.candidates()).singleElement().satisfies(candidate ->
                assertThat(candidate.variants()).containsExactly(justAbove.url(), original.url()));
            assertThat(legacy.candidates()).singleElement().satisfies(candidate ->
                assertThat(candidate.url()).isEqualTo(original.url()));
        }
    }

    @Test void progressiveSelectionTreatsGroupAndConflictingDimensionsAsUnknown() {
        var unbound = new Variant(v("alias.jpg").url(), false, 2000, 1400, false);
        var thumbnail = new Variant(v("thumbnail.jpg").url(), false, 320, 200);
        var unknownOriginal = new Variant(v("original.jpg").url(), true, 2000, 1400, false);
        var shortNormal = new Variant(v("800.jpg").url(), false, 800, 600);
        var longNormal = new Variant(v("1000.jpg").url(), false, 1000, 800);
        var conflictedNormal = new Variant(longNormal.url(), false, 200, 200);
        try (var observation = naver(
                new Photo(List.of(unbound, thumbnail, unknownOriginal), "실내", 0),
                new Photo(List.of(shortNormal, longNormal), "음식", 1));
             var selection = NaverDirectImageCandidates.selectProgressive(List.of(observation), List.of(), List.of())) {
            assertThat(selection.candidates()).extracting(NaverDirectImageCandidates.Candidate::url).containsExactly(unknownOriginal.url(), longNormal.url());
        }
        try (var observation = naver(new Photo(List.of(shortNormal, longNormal, conflictedNormal), "음식", 0));
             var selection = NaverDirectImageCandidates.selectProgressive(List.of(observation), List.of(), List.of())) {
            assertThat(selection.candidates()).extracting(NaverDirectImageCandidates.Candidate::url).containsExactly(shortNormal.url());
        }
    }

    @Test void progressiveSmallCandidateIsOnlyMarkedWhenEachDownloadHasKnownDimensions() {
        var small = new Variant(v("small.jpg").url(), false, 400, 319);
        var unknown = new Variant(v("unknown.jpg").url(), true, null, null);
        var other = new Variant(v("other.jpg").url(), false, 300, 200);
        try (var observation = naver(new Photo(List.of(small, unknown), "실내", 0));
             var result = NaverDirectImageCandidates.selectProgressive(List.of(observation), List.of(), List.of())) {
            assertThat(result.candidates().getFirst().knownFallbackOnly()).isFalse();
        }
        try (var observation = naver(new Photo(List.of(small, other), "실내", 0));
             var result = NaverDirectImageCandidates.selectProgressive(List.of(observation), List.of(), List.of())) {
            assertThat(result.candidates().getFirst().knownFallbackOnly()).isTrue();
        }
    }

    @Test void sourceConfirmationRequiresMatchingPageAndUndisputedTarget() {
        String road = "서울 성동구 예시로 7";
        try (var observation = naver(new Photo(List.of(v("photo.jpg")), "실내", 0));
             var evidence = new NaverJointEvidence("101", List.of(new NaverJointEvidence.Document("naver-search",
                 "https://search.naver.com", "a".repeat(64), NOW, List.of())), observation, Failure.NONE, Failure.NONE)) {
            var target = new NaverMinimalModelOutput.SourceDecision("naver-search", NaverJointModelOutput.Relation.TARGET, road, "101");
            assertThat(evidence.confirmsPhotoSource(observation, decision(List.of(target), Set.of()), road)).isTrue();
            assertThat(evidence.confirmsPhotoSource(observation, decision(List.of(), Set.of()), road)).isFalse();
            assertThat(evidence.confirmsPhotoSource(observation,
                decision(List.of(target), Set.of("naver-search")), road)).isFalse();
            for (var unrelated : List.of(
                    new NaverMinimalModelOutput.SourceDecision("naver-mobile", NaverJointModelOutput.Relation.TARGET, road, "101"),
                    new NaverMinimalModelOutput.SourceDecision("naver-search", NaverJointModelOutput.Relation.UNKNOWN, road, "101"),
                    new NaverMinimalModelOutput.SourceDecision("naver-search", NaverJointModelOutput.Relation.SAME_BRAND_OTHER_BRANCH, road, "101"),
                    new NaverMinimalModelOutput.SourceDecision("naver-search", NaverJointModelOutput.Relation.TARGET, road, "109"),
                    new NaverMinimalModelOutput.SourceDecision("naver-search", NaverJointModelOutput.Relation.TARGET, "서울 성동구 예시로 9", "101"))) {
                assertThat(evidence.confirmsPhotoSource(observation, decision(List.of(unrelated), Set.of()), road)).isFalse();
            }
        }
    }

    private static NaverMinimalModelOutput decision(List<NaverMinimalModelOutput.SourceDecision> sources, Set<String> disputes) {
        return new NaverMinimalModelOutput(MenuApplicability.FOOD, List.of(), sources, List.of(), List.of(),
            Map.of(), Map.of(), Map.of(), disputes);
    }

    @Test void progressiveTiesPreferOriginalThenObservationOrderAndKeepExclusions() {
        var first = new Variant(v("first.jpg").url(), false, 1280, 320);
        var next = new Variant(v("next.jpg").url(), false, 320, 1280);
        var original = new Variant(v("original.jpg").url(), true, 1280, 720);
        var rejected = new Variant(v("menu-board.jpg").url(), false, 1280, 720);
        try (var observation = naver(new Photo(List.of(first, next, original), "실내", 0),
                new Photo(List.of(rejected), "메뉴판", 1));
             var selection = NaverDirectImageCandidates.selectProgressive(List.of(observation), List.of(), List.of())) {
            assertThat(selection.candidates()).singleElement().satisfies(candidate ->
                assertThat(candidate.variants()).containsExactly(original.url(), first.url()));
        }
    }

    @Test void originSeparatesPortsAndSchemesAndRejectsMalformedAuthority() {
        assertThat(NaverDirectImageCandidates.cohortOrigin(URI.create("https://EXAMPLE.com/another?q=1")))
            .isEqualTo("https://example.com:443");
        assertThat(NaverDirectImageCandidates.cohortOrigin(URI.create("https://example.com:8443/a")))
            .isEqualTo("https://example.com:8443");
        assertThat(NaverDirectImageCandidates.cohortOrigin(URI.create("http://example.com/a")))
            .isEqualTo("http://example.com:80");
        assertThat(NaverDirectImageCandidates.cohortOrigin(URI.create("https://example.com:-1/a"))).isNull();
        assertThat(NaverDirectImageCandidates.cohortOrigin(URI.create("https://example.com:/a"))).isNull();
        assertThat(NaverDirectImageCandidates.cohortOrigin(URI.create("https://bücher.example/a")))
            .isEqualTo("https://xn--bcher-kva.example:443");
    }

    @Test void invalidOriginCannotExcludeAnAliasAtAValidSiteInScopedMode() {
        var invalid = URI.create("https://invalid.example:0/post");
        var valid = new AcceptedPage(PAGE, 1);
        var accepted = List.of(new AcceptedPage(invalid, 0), valid);
        try (var rejected = capture(invalid, Layer.EXTRACT, "", List.of(image("shared.jpg", "로고")), TARGET, true);
             var source = page("", List.of(image("shared.jpg", "실내")));
             var old = NaverDirectImageCandidates.selectJoint(List.of(), accepted, List.of(rejected, source));
             var scoped = NaverDirectImageCandidates.selectJoint(List.of(), accepted, List.of(rejected, source), true)) {
            assertThat(old.candidates()).isEmpty();
            assertThat(scoped.candidates()).singleElement().satisfies(candidate -> {
                assertThat(candidate.url()).isEqualTo(v("shared.jpg").url());
                assertThat(candidate.cohortOrigin()).isEqualTo("https://blog.example.org:443");
            });
        }
    }

    @ParameterizedTest
    @ValueSource(booleans = {false, true})
    void scopedCandidatesDoNotBorrowRepresentativesOrAlternatesFromOtherProviders(boolean webOriginal) {
        var shared = new Variant(v("shared.jpg").url(), false, 640, 640);
        var webOnly = new Variant(v("web-only.jpg").url(), webOriginal, 320, 320);
        var accepted = List.of(new AcceptedPage(PAGE, 0));
        try (var naver = naver(new Photo(List.of(shared), "실내", 0));
             var source = page("", List.of(new ImageInput(List.of(shared, webOnly), "실내", false)));
             var legacy = NaverDirectImageCandidates.selectJoint(List.of(naver), accepted, List.of(source));
             var scoped = NaverDirectImageCandidates.selectJoint(List.of(naver), accepted, List.of(source), true)) {
            assertThat(legacy.candidates()).singleElement().satisfies(candidate ->
                assertThat(candidate.variants()).containsExactlyInAnyOrder(shared.url(), webOnly.url()));
            assertThat(scoped.candidates()).singleElement().satisfies(candidate -> {
                assertThat(candidate.source()).isEqualTo(Source.NAVER);
                assertThat(candidate.url()).isEqualTo(shared.url());
                assertThat(candidate.variants()).containsExactly(shared.url());
            });
        }
    }

    @Test void foreignAliasCanDeduplicateButCannotJoinDistinctNaverUrlsForRecovery() {
        var first = v("naver-first.jpg");
        var second = v("naver-second.jpg");
        var accepted = List.of(new AcceptedPage(PAGE, 0));
        try (var naver = naver(new Photo(List.of(first), "실내", 0), new Photo(List.of(second), "실내", 1));
             var source = page("", List.of(new ImageInput(List.of(first, second), "실내", false)));
             var legacy = NaverDirectImageCandidates.selectJoint(List.of(naver), accepted, List.of(source));
             var scoped = NaverDirectImageCandidates.selectJoint(List.of(naver), accepted, List.of(source), true)) {
            assertThat(legacy.candidates()).singleElement().satisfies(candidate ->
                assertThat(candidate.variants()).containsExactly(first.url(), second.url()));
            assertThat(scoped.candidates()).singleElement().satisfies(candidate ->
                assertThat(candidate.variants()).containsExactly(first.url()));
        }
    }

    @Test void exactPriorityTupleUsesNaverUnknownBeforeWebKnownAndKnownArrayBeforeUnknownBody() {
        try (var naver = naver(new Photo(List.of(v("naver-unknown.jpg")), null, 0));
             var page = page(markup("body-unknown.jpg", "") + markup("body-known.jpg", "음식"), List.of(image("array-known.jpg", "실내"), image("array-unknown.jpg", null)));
             var result = NaverDirectImageCandidates.select(naver, List.of(new AcceptedPage(PAGE, 0)), List.of(page))) {
            assertThat(result.candidates().stream().map(c -> c.url().getPath())).containsExactly("/naver-unknown.jpg", "/body-known.jpg", "/array-known.jpg", "/body-unknown.jpg", "/array-unknown.jpg");
            assertThat(result.candidates().getFirst().source()).isEqualTo(Source.NAVER);
            assertThat(result.candidates().get(2).basis()).isEqualTo(Basis.PAGE_IMAGES);
        }
    }
    @Test void knownArrayCanDisplaceNinthUnknownBodyButExistingBodyDoesNotDisableArray() {
        StringBuilder body = new StringBuilder(); for (int i = 0; i < 9; i++) body.append(markup("body-" + i + ".jpg", ""));
        try (var page = page(body.toString(), List.of(image("array.jpg", "실내"))); var result = select(page)) {
            assertThat(result.candidates()).hasSize(8); assertThat(result.candidates().getFirst().url().getPath()).isEqualTo("/array.jpg");
            assertThat(result.candidates().getLast().url().getPath()).isEqualTo("/body-6.jpg");
        }
    }
    @Test void targetBoundUnknownSurvivesButOtherStoreAndLinkCardCannotResurrectThroughArray() {
        String body = "# 합성카페 성수점\n서울 성동구 예시로 7\n" + markup("target.jpg", "")
            + "## 메뉴\n" + markup("nested-target.jpg", "")
            + "# 다른카페 강남점\n서울 강남구 다른로 3\n" + markup("other.jpg", "다른카페 음식");
        try (var page = capture(PAGE, Layer.EXTRACT, body, List.of(image("other.jpg", null), image("target.jpg", null), image("unbound.jpg", "사진")), TARGET, false);
             var result = select(page)) {
            assertThat(result.candidates().stream().map(c -> c.url().getPath())).containsExactly("/target.jpg", "/nested-target.jpg");
            assertThat(page.text()).doesNotContain("다른카페", "other.jpg", "target.jpg", "다른카페 음식");
        }
        try (var page = page("<div class=\"link-card\"><img src=\"https://images.example.org/card.jpg\" alt=\"실내\"></div>", List.of(image("card.jpg", null))); var result = select(page)) {
            assertThat(result.candidates()).isEmpty();
        }
    }
    @Test void descriptionsAreDirectOnlyAndHiddenWhitespaceIsNormalized() {
        String body = "미쉐린 인증을 받은 음식, 메뉴 소개와 주차 안내\n" + markup("food.jpg", "미쉐린 메뉴 파스타")
            + markup("reject.jpg", "메\u200b뉴\u00a0판") + markup("price.jpg", "price\u200c-list") + markup("certificate.jpg", "");
        try (var page = page(body, List.of(image("reject.jpg", null))); var result = select(page)) {
            assertThat(result.candidates().stream().map(c -> c.url().getPath())).containsExactly("/food.jpg");
            assertThat(page.text()).contains("미쉐린 인증을 받은 음식, 메뉴 소개와 주차 안내");
        }
    }
    @Test void directCaptionAndSignedUrlAreNotModelTextButSameWordsInFactsRemain() {
        String signed = "https://images.example.org/photo.jpg?signature=PRIVATE_SENTINEL";
        try (var page = page("주차 불가\n<figure><img src=\"" + signed + "\"><figcaption>주차 불가</figcaption></figure>", List.of())) {
            assertThat(page.text()).doesNotContain("PRIVATE_SENTINEL", "figcaption");
            assertThat(page.text().split("주차 불가", -1)).hasSize(2);
        }
    }
    @ParameterizedTest @ValueSource(strings = {"https://storep-phinf.pstatic.net/ogq_abc-123/original_2.png", "https://storep-phinf.pstatic.net/bcosall_01/original_17.gif"})
    void confirmedStickerPatternsAreExcluded(String url) {
        assertThat(sticker(URI.create(url))).isTrue();
        try (var page = page("", List.of(new ImageInput(List.of(new Variant(URI.create(url), false, null, null)), null, false))); var result = select(page)) {
            assertThat(result.candidates()).isEmpty();
        }
    }
    @ParameterizedTest @ValueSource(strings = {"https://storep-phinf.pstatic.net/cafe/original_2.png", "https://cdn.example.org/ogq_abc/original_2.png", "https://storep-phinf.pstatic.net/ogq_abc/photo_2.png", "https://storep-phinf.pstatic.net/bcosall_02/original_17.gif"})
    void stickerRuleDoesNotBlockWholeCdnOrUnconfirmedPatterns(String url) { assertThat(sticker(URI.create(url))).isFalse(); }
    @ParameterizedTest @ValueSource(strings = {"https://clip-service-phinf.pstatic.net/a.jpg", "https://CLIP-SERVICE-PHINF.PSTATIC.NET/a.png", "https://clip-service-phinf.pstatic.net./a.jpg"})
    void exactClipHostExcludesEveryExplicitAlias(String url) {
        Variant clip = new Variant(URI.create(url), false, null, null), ordinary = v("ordinary-alias.jpg");
        assertThat(clip(URI.create(url))).isTrue();
        try (var page = page(markup("ordinary-alias.jpg", "실내"), List.of(new ImageInput(List.of(ordinary, clip), "음식", false), image("next.jpg", "음식"))); var result = select(page)) {
            assertThat(result.candidates().stream().map(c -> c.url().getPath())).containsExactly("/next.jpg");
        }
    }
    @ParameterizedTest @ValueSource(strings = {"https://clip-service-phinf.pstatic.net.example.org/a.jpg", "https://postfiles.pstatic.net/clip/a.png", "https://cdn.example.org/clip.jpg?host=clip-service-phinf.pstatic.net", "https://clip-service-phinf-pstatic.net/a.png"})
    void clipWordsAndOrdinaryPngHostsRemainEligible(String url) {
        assertThat(clip(URI.create(url))).isFalse();
        try (var page = page("", List.of(new ImageInput(List.of(new Variant(URI.create(url), false, null, null)), null, false))); var result = select(page)) {
            assertThat(result.candidates()).singleElement().satisfies(c -> assertThat(c.url()).isEqualTo(URI.create(url)));
        }
    }
    @Test void providedOriginalWinsAcrossBodyAndArrayVariantGroupWithoutUrlRewriting() {
        Variant small = new Variant(URI.create("https://images.example.org/photo.jpg?type=w80_blur"), false, 80, 80);
        Variant original = new Variant(URI.create("https://images.example.org/photo.jpg?type=original&sig=x"), true, null, null);
        try (var page = page("![실내](" + small.url() + ")", List.of(new ImageInput(List.of(small, original), "실내", false))); var result = select(page)) {
            assertThat(result.candidates()).hasSize(1); assertThat(result.candidates().getFirst().url()).isEqualTo(original.url());
        }
        try (var page = page("", List.of(new ImageInput(List.of(small, new Variant(v("large.jpg").url(), false, 1280, 720)), null, false))); var result = select(page)) {
            assertThat(result.candidates().getFirst().url().getPath()).isEqualTo("/large.jpg");
        }
    }
    @Test void rejectionPropagatesThroughExplicitVariantsAndTransitiveDuplicates() {
        var a = v("a.jpg"); var b = v("b.jpg"); var c = v("c.jpg");
        try (var page = page("", List.of(new ImageInput(List.of(a), "메뉴판", false), new ImageInput(List.of(a, b), null, false), new ImageInput(List.of(b, c), "실내", false))); var result = select(page)) {
            assertThat(result.candidates()).isEmpty();
        }
        try (var page = page("", List.of(new ImageInput(List.of(a), null, false), new ImageInput(List.of(a, b), null, false), new ImageInput(List.of(b, c), "실내", false))); var result = select(page)) {
            assertThat(result.candidates()).hasSize(1);
        }
    }
    @Test void onlyAcceptedPageAndOriginalSearchOrderMatterAndCloseReleasesEveryUrl() {
        URI second = URI.create("https://blog.example.org/second");
        var a = page(markup("a.jpg", "실내"), List.of()); var b = capture(second, Layer.SEARCH, markup("b.jpg", "음식"), List.of(), TARGET, true);
        var result = NaverDirectImageCandidates.select(null, List.of(new AcceptedPage(PAGE, 5), new AcceptedPage(second, 1)), List.of(a, b));
        assertThat(result.candidates().stream().map(c -> c.url().getPath())).containsExactly("/b.jpg", "/a.jpg");
        var copy = result.candidates(); result.close(); a.close(); b.close();
        assertThat(copy).allSatisfy(candidate -> assertThat(candidate.url()).isNull());
        assertThat(result.candidates()).isEmpty(); assertThat(a.source()).isNull(); assertThat(a.text()).isNull();
    }

    @Test void observedNegativeGroupsDenyTavilyDuplicatesAfterAllSourceAliasesAreJoined() {
        var a = v("negative.jpg"); var b = v("bridge.jpg"); var c = v("transitive.jpg");
        for (boolean reverse : List.of(false, true)) {
            List<Photo> photos = new ArrayList<>(List.of(new Photo(List.of(b, c), "실내", 0),
                new Photo(List.of(v("ordinary.png")), null, 1)));
            List<ImageInput> images = new ArrayList<>(List.of(new ImageInput(List.of(a, b), "음식", false),
                new ImageInput(List.of(c), "실내", false), image("web-normal.jpg", "음식")));
            if (reverse) { Collections.reverse(photos); Collections.reverse(images); }
            try (var naver = naver(photos, List.of(new ObservedVariantGroup(List.of(a), true)));
                 var page = page("", images);
                 var result = NaverDirectImageCandidates.select(naver, List.of(new AcceptedPage(PAGE, 0)), List.of(page))) {
                assertThat(result.candidates().stream().map(candidate -> candidate.url().getPath()))
                    .containsExactly("/ordinary.png", "/web-normal.jpg");
                assertThat(result.metadataExcludedCount()).isEqualTo(1);
            }
        }
    }
    @Test void negativeOnlyObservationCannotBeRevivedByTavilyWhenNaverHasNoNormalPhotos() {
        try (var naver = naver(List.of(), List.of(new ObservedVariantGroup(List.of(v("clip-alias.jpg")), true)));
             var page = page(markup("clip-alias.jpg", "음식"), List.of());
             var result = NaverDirectImageCandidates.select(naver, List.of(new AcceptedPage(PAGE, 0)), List.of(page))) {
            assertThat(result.candidates()).isEmpty();
        }
    }
    @Test void deliveryLocalNegativeGroupsAreImmutableBoundedRedactedAndReleasedOnClose() {
        List<Variant> aliases = new ArrayList<>(List.of(v("signed.jpg?signature=PRIVATE_NEGATIVE")));
        var group = new ObservedVariantGroup(aliases, true); aliases.clear();
        List<ObservedVariantGroup> groups = new ArrayList<>(List.of(group));
        var observation = naver(List.of(new Photo(List.of(v("normal.jpg")), null, 0)), groups); groups.clear();
        assertThat(observation.observedVariantGroups()).containsExactly(group);
        assertThat(group.variants()).hasSize(1);
        assertThatThrownBy(() -> group.variants().clear()).isInstanceOf(UnsupportedOperationException.class);
        assertThatThrownBy(() -> observation.observedVariantGroups().clear()).isInstanceOf(UnsupportedOperationException.class);
        assertThat(group.toString() + observation).doesNotContain("PRIVATE_NEGATIVE", "signed.jpg", "https://");
        assertThatThrownBy(() -> new ObservedVariantGroup(List.of(), true)).isInstanceOf(IllegalArgumentException.class);
        assertThatThrownBy(() -> new ObservedVariantGroup(Collections.nCopies(20001, v("a.jpg")), true))
            .isInstanceOf(IllegalArgumentException.class);
        assertThatThrownBy(() -> naver(List.of(), Collections.nCopies(20001, group))).isInstanceOf(IllegalArgumentException.class);
        observation.close(); observation.close();
        assertThat(observation.photos()).isEmpty(); assertThat(observation.observedVariantGroups()).isEmpty();
    }
    @Test void legacyConstructorAndEmptyFailureObservationsHaveNoNegativeGroups() {
        Map<Field, Evidence> fields = new EnumMap<>(Field.class);
        NaverPlaceObservation.FIELDS.forEach(f -> fields.put(f, Evidence.unknown()));
        try (var legacy = new NaverPlaceObservation(Layout.LIST_ONLY, ParseStatus.VALID, Failure.NONE, List.of(), fields,
                MenuApplicability.FOOD, List.of(), List.of(), NOW, "a".repeat(64))) {
            assertThat(legacy.observedVariantGroups()).isEmpty();
        }
        for (Failure failure : Failure.values()) if (failure != Failure.NONE) {
            try (var empty = NaverPlaceObservation.empty(failure, NOW)) { assertThat(empty.observedVariantGroups()).isEmpty(); }
        }
        assertThatThrownBy(() -> new NaverPlaceObservation(Layout.NONE, ParseStatus.UNKNOWN, Failure.NOT_FOUND,
            List.of(), fields, MenuApplicability.UNKNOWN, List.of(), List.of(),
            List.of(new ObservedVariantGroup(List.of(v("a.jpg")), true)), NOW, null)).isInstanceOf(IllegalArgumentException.class);
    }

    @Test void schemeAndHostCaseShareRejectionButPathQueryAndFetchUrlRemainExact() {
        Variant denied = new Variant(URI.create("HTTPS://IMAGES.EXAMPLE.ORG/Photo.JPG?Sig=AbC&x=1"), false, null, null);
        List<String> retained = List.of("https://images.example.org/photo.JPG?Sig=AbC&x=1",
            "https://images.example.org/Photo.JPG?Sig=abc&x=1", "https://images.example.org/Photo.JPG?x=1&Sig=AbC");
        List<ImageInput> images = new ArrayList<>();
        images.add(new ImageInput(List.of(new Variant(URI.create("https://images.example.org/Photo.JPG?Sig=AbC&x=1"), false, null, null)), "실내", false));
        for (String url : retained) images.add(new ImageInput(List.of(new Variant(URI.create(url), false, null, null)), "음식", false));
        try (var naver = naver(List.of(), List.of(new ObservedVariantGroup(List.of(denied), true)));
             var page = page("", images);
             var selected = NaverDirectImageCandidates.select(naver, List.of(new AcceptedPage(PAGE, 0)), List.of(page))) {
            assertThat(selected.candidates().stream().map(c -> c.url().toString())).containsExactlyElementsOf(retained);
        }
    }
}
