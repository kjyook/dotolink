package com.pinpop.placeenrichment.domain.mapfirst;

import static com.pinpop.placeenrichment.domain.mapfirst.MapFirstImageCandidates.*;
import static org.assertj.core.api.Assertions.*;

import java.net.URI;
import java.util.ArrayList;
import java.util.List;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;

class MapFirstImageCandidatesTest {
    private static final URI A = URI.create("https://example.org/a"), B = URI.create("https://example.org/b");
    private static ImageInput image(String name) { return new ImageInput("https://images.example.org/" + name, null); }
    private static Page page(URI source, Layer layer, String body, ImageInput... images) {
        return capture(source, layer, body, List.of(images));
    }
    private static List<String> urls(Selection selection) {
        return selection.candidates().stream().map(candidate -> candidate.url().toString()).toList();
    }

    @Test void bodyWinsWithoutToppingUpFromArrays() {
        Page extract = page(A, Layer.EXTRACT, "장소 설명 ![실내](https://images.example.org/room.jpg)", image("fallback.jpg"));
        try (Selection result = select(List.of(A), List.of(extract))) {
            assertThat(result.basis()).isEqualTo(Basis.BODY);
            assertThat(urls(result)).containsExactly("https://images.example.org/room.jpg");
        }
    }

    @Test void fallbackUsesAcceptedPageOrderThenExtractBeforeSearchThenArrayOrder() {
        var pages = List.of(page(B, Layer.SEARCH, "본문", image("b-search.jpg")),
                page(A, Layer.SEARCH, "본문", image("a-search.jpg")),
                page(B, Layer.EXTRACT, "본문", image("b-extract.jpg")),
                page(A, Layer.EXTRACT, "본문", image("a-extract-1.jpg"), image("a-extract-2.jpg")));
        try (Selection result = select(List.of(A, B), pages)) {
            assertThat(result.basis()).isEqualTo(Basis.PAGE_IMAGES);
            assertThat(urls(result)).containsExactly("https://images.example.org/a-extract-1.jpg", "https://images.example.org/a-extract-2.jpg",
                    "https://images.example.org/a-search.jpg", "https://images.example.org/b-extract.jpg", "https://images.example.org/b-search.jpg");
        }
    }

    @Test void oneBodyImageOnLaterPageDisablesFallbackForEveryPage() {
        try (Selection result = select(List.of(A, B), List.of(page(A, Layer.EXTRACT, "본문", image("a.jpg")),
                page(B, Layer.SEARCH, "![음식](https://images.example.org/b.jpg)", image("other.jpg"))))) {
            assertThat(result.basis()).isEqualTo(Basis.BODY);
            assertThat(urls(result)).containsExactly("https://images.example.org/b.jpg");
        }
    }

    @Test void rejectedBodyUrlCannotReenterThroughDescriptionlessArrayOrAnotherPage() {
        try (Selection result = select(List.of(A, B), List.of(page(A, Layer.EXTRACT,
                "![인증패](https://images.example.org/IMG.jpg#body)", image("room.jpg")),
                page(B, Layer.SEARCH, "본문", image("IMG.jpg#array"), image("food.jpg"))))) {
            assertThat(result.basis()).isEqualTo(Basis.PAGE_IMAGES);
            assertThat(urls(result)).containsExactly("https://images.example.org/room.jpg", "https://images.example.org/food.jpg");
        }
    }

    @Test void knownArrayRejectionAlsoWinsOverAnEarlierUnlabelledBodyReference() {
        try (Selection result = select(List.of(A), List.of(page(A, Layer.EXTRACT,
                "![](https://images.example.org/IMG.jpg)", image("good.jpg")),
                page(A, Layer.SEARCH, "본문", new ImageInput("https://images.example.org/IMG.jpg", "menu-board"))))) {
            assertThat(urls(result)).containsExactly("https://images.example.org/good.jpg");
        }
    }

    @ParameterizedTest
    @ValueSource(strings = {"메뉴판", "가격표", "인증서", "인증패", "상장", "로고", "아이콘", "배너",
            "menu-board", "PRICE_LIST", "ＣＥＲＴＩＦＩＣＡＴＥ", "award plaque", "LOGO", "icon", "banner"})
    void excludesDirectMetadataButDoesNotNeedVision(String description) {
        try (Selection result = select(List.of(A), List.of(page(A, Layer.SEARCH, "본문",
                new ImageInput("https://images.example.org/random.jpg", description), image("IMG_1234.jpg"))))) {
            assertThat(urls(result)).containsExactly("https://images.example.org/IMG_1234.jpg");
        }
    }

    @Test void filenameDecodingAndEnglishBoundariesDoNotReadQueryAsDescription() {
        var inputs = List.of(image("%EB%A9%94%EB%89%B4%ED%8C%90.jpg"), image("menu-board.jpg"),
                image("IMG.jpg?file=menu-board&signature=synthetic"), image("menu.jpg"), image("award.jpg"),
                new ImageInput("https://images.example.org/room.jpg", "미쉐린 블루리본 iconic catalogotype"));
        try (Selection result = select(List.of(A), List.of(capture(A, Layer.EXTRACT, "본문", inputs)))) {
            assertThat(urls(result)).containsExactly("https://images.example.org/IMG.jpg?file=menu-board&signature=synthetic",
                    "https://images.example.org/menu.jpg", "https://images.example.org/award.jpg", "https://images.example.org/room.jpg");
        }
    }

    @Test void queryBytesArePreservedAndOnlyFragmentIsIgnoredForImageIdentity() {
        try (Selection result = select(List.of(A), List.of(page(A, Layer.SEARCH, "본문", image("x.jpg?sig=a%2Fb&n=1#first"),
                image("x.jpg?sig=a%2Fb&n=1#second"), image("x.jpg?sig=a%2fb&n=1"), image("x.jpg?n=1&sig=a%2Fb"))))) {
            assertThat(urls(result)).containsExactly("https://images.example.org/x.jpg?sig=a%2Fb&n=1#first",
                    "https://images.example.org/x.jpg?sig=a%2fb&n=1", "https://images.example.org/x.jpg?n=1&sig=a%2Fb");
        }
    }

    @Test void eightIsOneGlobalFilteredLimitAndUnacceptedPagesHaveNoInfluence() {
        List<ImageInput> inputs = new ArrayList<>();
        inputs.add(image("menu-board.jpg"));
        for (int i = 0; i < 12; i++) inputs.add(image("photo" + i + ".jpg"));
        var foreign = page(URI.create("https://unselected.example.org/"), Layer.EXTRACT, "![상장](https://images.example.org/photo0.jpg)");
        try (Selection result = select(List.of(A, B), List.of(foreign, capture(A, Layer.SEARCH, "본문", inputs),
                page(B, Layer.EXTRACT, "본문", image("b.jpg"))))) {
            assertThat(result.candidates()).hasSize(8);
            assertThat(result.candidates().getFirst().sourcePage()).isEqualTo(A);
            assertThat(urls(result).getFirst()).endsWith("photo0.jpg");
            assertThat(urls(result).getLast()).endsWith("photo7.jpg");
        }
    }

    @Test void markdownInlineReferenceAndHtmlImagesKeepPositionAndRemoveRawImageMetadata() {
        String body = "설명 ![실내](<https://images.example.org/room(1).jpg?sig=synthetic> \"좌석\")\n"
                + "![음식][plate]\n<img src=\"https://images.example.org/front.jpg\" alt=\"외관\">\n"
                + "[plate]: https://images.example.org/food.jpg \"식탁\"\n메뉴 아메리카노";
        Page captured = page(A, Layer.EXTRACT, body);
        try (Selection result = select(List.of(A), List.of(captured))) {
            assertThat(urls(result)).containsExactly("https://images.example.org/room(1).jpg?sig=synthetic",
                    "https://images.example.org/food.jpg", "https://images.example.org/front.jpg");
            assertThat(captured.text()).contains("설명", "메뉴 아메리카노")
                    .doesNotContain("images.example.org", "synthetic", "좌석", "식탁", "외관");
            assertThat(result.toString()).doesNotContain("images.example.org");
            assertThat(result.candidates().getFirst().toString()).doesNotContain("synthetic");
        }
    }

    @ParameterizedTest
    @ValueSource(strings = {
        "![실내](https://images.example.org/photo.jpg?sig=parser-sentinel \"실내 (창가\")",
        "![실내](<https://images.example.org/photo(1.jpg?sig=parser-sentinel>)",
        "<img alt=\"실내 > 창가\" src=\"https://images.example.org/photo.jpg?sig=parser-sentinel\">",
        "<img title='실내 > 창가' src='https://images.example.org/photo.jpg?sig=parser-sentinel'>"
    })
    void quotedDelimitersCannotLeaveImageUrlsInText(String markdown) {
        Page captured = page(A, Layer.EXTRACT, "가격 아메리카노 5,000원 " + markdown);
        try (Selection result = select(List.of(A), List.of(captured))) {
            assertThat(result.basis()).isEqualTo(Basis.BODY);
            assertThat(result.candidates()).hasSize(1);
            assertThat(captured.text()).contains("가격 아메리카노 5,000원").doesNotContain("parser-sentinel", "images.example.org", "창가");
        }
    }
    @Test void directlyBoundFigureCaptionRejectsImageWithoutReentryButNotNearbyParagraphs() {
        Page captured = page(A, Layer.EXTRACT,
                "메뉴판 안내 문단 <figure><img src='https://images.example.org/IMG.jpg'><figcaption><b>메뉴판</b> 사진</figcaption></figure>"
                + "<figure><figcaption>음식</figcaption><img src='https://images.example.org/food.jpg'></figure>", image("IMG.jpg"));
        try (Selection result = select(List.of(A), List.of(captured))) {
            assertThat(urls(result)).containsExactly("https://images.example.org/food.jpg");
            assertThat(captured.text()).contains("메뉴판 안내 문단").doesNotContain("<figcaption>", "images.example.org");
        }
    }

    @Test void rejectedWireUrlsAreRedactedAndAlreadyDecodedSignatureIsUnchanged() {
        String rejected = "http://images.example.org/private.jpg?sig=discard-sentinel";
        String signed = "https://images.example.org/IMG.jpg?a=1&amp;sig=literal%2Fb";
        Page captured = page(A, Layer.SEARCH, "아메리카노 5,000원 " + rejected,
                new ImageInput(rejected, null), new ImageInput(signed, null));
        try (Selection result = select(List.of(A), List.of(captured))) {
            assertThat(captured.text()).doesNotContain("discard-sentinel");
            assertThat(urls(result)).containsExactly(signed);
        }
    }

    @Test void unsupportedAndMalformedImageFieldsDoNotFailTextAndClosingReleasesCandidates() {
        Page captured = page(A, Layer.SEARCH, "아메리카노 5,000원", new ImageInput("bad%zz", ""),
                new ImageInput("http://images.example.org/a.jpg", null), new ImageInput("https://user:secret@images.example.org/a.jpg", null), image("ok.jpg"));
        Selection result = select(List.of(A), List.of(captured));
        assertThat(captured.text()).isEqualTo("아메리카노 5,000원");
        assertThat(result.candidates()).hasSize(1);
        result.close();
        assertThat(result.candidates()).isEmpty();
        assertThat(select(List.of(), List.of(captured)).basis()).isEqualTo(Basis.NONE);
    }
    @ParameterizedTest
    @ValueSource(strings = {
        "[photo]: https://images.example.org/IMG.jpg?sig=reference-sentinel (창가)",
        "[photo]:\n  https://images.example.org/IMG.jpg?sig=reference-sentinel\n  \"창가\"",
        "[photo]: <https://images.example.org/IMG.jpg?sig=reference-sentinel>\n  (창가)",
        "[photo]: https://images.example.org/IMG.jpg?sig=reference-sentinel '창가\n좌석'"
    })
    void multilineReferenceDefinitionsStripRawUrlsAndDirectTitles(String definition) {
        Page captured = page(A, Layer.EXTRACT, "주차 가능 ![실내][photo]\n\n" + definition);
        try (Selection result = select(List.of(A), List.of(captured))) {
            assertThat(result.basis()).isEqualTo(Basis.BODY);
            assertThat(urls(result)).containsExactly("https://images.example.org/IMG.jpg?sig=reference-sentinel");
            assertThat(captured.text()).contains("주차 가능").doesNotContain("reference-sentinel", "창가", "좌석");
        }
    }
    @Test void multilineReferenceRejectionCannotReturnThroughImageArray() {
        Page captured = page(A, Layer.EXTRACT,
            "영업시간 안내 ![photo]\n\n[photo]:\n https://images.example.org/IMG.jpg\n (메뉴판)", image("IMG.jpg"));
        try (Selection result = select(List.of(A), List.of(captured))) {
            assertThat(result.candidates()).isEmpty();
            assertThat(captured.text()).contains("영업시간 안내").doesNotContain("images.example.org", "메뉴판");
        }
    }

    @ParameterizedTest
    @ValueSource(strings = {"(월요일 휴무)", "(메뉴판은 별도 제공)", "\"메뉴판 안내\""})
    void blankLineAfterReferenceDoesNotConsumeOrFilterByNextParagraph(String paragraph) {
        Page captured = page(A, Layer.EXTRACT, "![photo]\n\n[photo]: https://images.example.org/photo.jpg\n\n" + paragraph);
        try (Selection result = select(List.of(A), List.of(captured))) {
            assertThat(result.basis()).isEqualTo(Basis.BODY);
            assertThat(captured.text()).contains(paragraph);
        }
    }

    @ParameterizedTest
    @ValueSource(strings = {"\n", "\r\n", "\r"})
    void multilineTitleFilteringTreatsLineEndingFormatsEqually(String newline) {
        Page captured = page(A, Layer.EXTRACT, "![photo]\n\n[photo]: https://images.example.org/photo.jpg (menu" + newline + "board)");
        try (Selection result = select(List.of(A), List.of(captured))) {
            assertThat(result.candidates()).isEmpty();
            assertThat(captured.text()).doesNotContain("menu", "board", "images.example.org");
        }
    }

    @ParameterizedTest
    @ValueSource(strings = {"&amp;", "&#38;", "&#x26;"})
    void redactsEquivalentHtmlSpellingsWithoutChangingDownloadOrUnrelatedText(String encodedAmpersand) {
        String signed = "https://images.example.org/photo.jpg?a=1&sig=encoded-sentinel";
        String encoded = signed.replace("&", encodedAmpersand);
        Page captured = page(A, Layer.SEARCH, "영업시간 &amp; 안내 " + encoded, new ImageInput(signed, null));
        try (Selection result = select(List.of(A), List.of(captured))) {
            assertThat(urls(result)).containsExactly(signed);
            assertThat(captured.text()).contains("영업시간 &amp; 안내").doesNotContain("encoded-sentinel", "images.example.org");
            assertThat(captured.redact("제목 " + encoded.replace("sig", "&#x73;ig"))).isEqualTo("제목 ");
        }
    }
    @ParameterizedTest
    @ValueSource(strings = {"foo\\]", "foo\\[bar\\]"})
    void escapedReferenceLabelsKeepCandidatesAndRemoveDefinitionUrls(String label) {
        Page captured = page(A, Layer.EXTRACT, "주차 가능 ![실내][" + label + "]\n\n[" + label
                + "]: https://images.example.org/photo.jpg?sig=escaped-label-sentinel");
        try (Selection result = select(List.of(A), List.of(captured))) {
            assertThat(result.basis()).isEqualTo(Basis.BODY);
            assertThat(urls(result)).containsExactly("https://images.example.org/photo.jpg?sig=escaped-label-sentinel");
            assertThat(captured.text()).contains("주차 가능").doesNotContain("escaped-label-sentinel", "images.example.org");
        }
    }

    @ParameterizedTest
    @ValueSource(strings = {"&", "&amp;", "&#38;", "&#x26;"})
    void overlappingUnsignedAndSignedUrlsAreRedactedInEitherProviderOrder(String ampersand) {
        String unsigned = "https://images.example.org/photo.jpg";
        String signed = unsigned + "?a=1&sig=overlap-sentinel";
        for (var images : List.of(List.of(new ImageInput(unsigned, null), new ImageInput(signed, null)),
                List.of(new ImageInput(signed, null), new ImageInput(unsigned, null)))) {
            Page captured = capture(A, Layer.SEARCH, "안내 " + signed.replace("&", ampersand) + " 끝", images);
            assertThat(captured.text()).isEqualTo("안내  끝");
            assertThat(captured.redact("제목 " + signed.replace("&", ampersand))).isEqualTo("제목 ");
        }
    }
    @ParameterizedTest
    @ValueSource(strings = {"&#38;", "&#x26;", "&#X26;"})
    void numericEntitiesAreDecodedForMarkupUrlsBeforeFragmentDedup(String ampersand) {
        String signed = "https://images.example.org/photo.jpg?a=1&sig=numeric-sentinel";
        String encoded = signed.replace("&", ampersand);
        for (String markup : List.of("![실내](" + encoded + ")", "<img src='" + encoded + "' alt='실내'>")) {
            Page captured = page(A, Layer.EXTRACT, "안내 " + markup);
            try (Selection result = select(List.of(A), List.of(captured))) {
                assertThat(urls(result)).containsExactly(signed);
                assertThat(result.candidates().getFirst().url().getRawFragment()).isNull();
                assertThat(captured.text()).doesNotContain("numeric-sentinel", "images.example.org");
            }
        }
    }
    @Test void responsiveImageReferencesKeepBodyOrderAndRedactEveryVariant() {
        String first = "https://images.example.org/a.jpg?a=1&sig=responsive-sentinel";
        String second = "https://images.example.org/b.jpg?sig=comma,sentinel";
        String third = "https://images.example.org/c.jpg?sig=fallback-sentinel";
        Page captured = page(A, Layer.EXTRACT, "안내 <picture><source srcset='" + first.replace("&", "&#38;")
                + " 1x, " + second + " 2x'><img src='" + third + "'></picture> 끝", image("array.jpg"));
        try (Selection result = select(List.of(A), List.of(captured))) {
            assertThat(result.basis()).isEqualTo(Basis.BODY);
            assertThat(urls(result)).containsExactly(first, second, third);
            assertThat(captured.text()).contains("안내", "끝").doesNotContain("sentinel", "images.example.org", "srcset");
        }
    }
    @Test void responsiveVariantsUseDirectCaptionAndCannotReenterThroughArray() {
        Page captured = page(A, Layer.EXTRACT,
                "안내 <figure><picture><source srcset='https://images.example.org/a.jpg 1x, https://images.example.org/b.jpg 2x'>"
                + "<img src='https://images.example.org/c.jpg'></picture><figcaption>메뉴판</figcaption></figure>",
                image("a.jpg"), image("b.jpg"), image("c.jpg"));
        try (Selection result = select(List.of(A), List.of(captured))) {
            assertThat(result.candidates()).isEmpty();
            assertThat(captured.text()).contains("안내").doesNotContain("메뉴판", "images.example.org");
        }
    }
    @Test void imageSrcsetUsesAltAndStillKeepsGlobalCandidateLimit() {
        Page denied = page(A, Layer.EXTRACT, "<img alt='메뉴판' srcset='https://images.example.org/a.jpg 1x, https://images.example.org/b.jpg 2x'>",
                image("a.jpg"), image("b.jpg"));
        assertThat(select(List.of(A), List.of(denied)).candidates()).isEmpty();
        String variants = java.util.stream.IntStream.rangeClosed(1, 12)
                .mapToObj(index -> "https://images.example.org/" + index + ".jpg " + index + "x").collect(java.util.stream.Collectors.joining(", "));
        try (Selection result = select(List.of(A), List.of(page(A, Layer.EXTRACT, "<source srcset='" + variants + "'>")))) {
            assertThat(result.candidates()).hasSize(8);
            assertThat(urls(result).getLast()).endsWith("/8.jpg");
        }
    }

    @org.junit.jupiter.api.Test
    void exposesOnlyDistinctAcceptedMetadataExclusionCountsAfterReleasingCandidates() {
        var accepted = java.net.URI.create("https://place.example/details");
        var ignored = java.net.URI.create("https://other.example/details");
        String image = "https://images.example/private.jpg?sig=COUNT_SENTINEL";
        var page = MapFirstImageCandidates.capture(accepted, MapFirstImageCandidates.Layer.EXTRACT,
                "![메뉴판](" + image + "#body) ![interior](https://images.example/room.jpg)",
                java.util.List.of(new MapFirstImageCandidates.ImageInput(image + "#array", null),
                        new MapFirstImageCandidates.ImageInput("https://images.example/certificate.jpg", null)));
        var unaccepted = MapFirstImageCandidates.capture(ignored, MapFirstImageCandidates.Layer.EXTRACT,
                "![가격표](https://images.example/ignored.jpg)", java.util.List.of());
        var selection = MapFirstImageCandidates.select(java.util.List.of(accepted), java.util.List.of(page, unaccepted));
        org.assertj.core.api.Assertions.assertThat(selection.metadataExcludedCount()).isEqualTo(2);
        org.assertj.core.api.Assertions.assertThat(selection.basis()).isEqualTo(MapFirstImageCandidates.Basis.BODY);
        org.assertj.core.api.Assertions.assertThat(selection.candidates()).hasSize(1);
        selection.close();
        org.assertj.core.api.Assertions.assertThat(selection.candidates()).isEmpty();
        org.assertj.core.api.Assertions.assertThat(selection.metadataExcludedCount()).isEqualTo(2);
        org.assertj.core.api.Assertions.assertThat(selection.toString()).doesNotContain("COUNT_SENTINEL", "private.jpg", "메뉴판");
        org.assertj.core.api.Assertions.assertThat(MapFirstImageCandidates.empty().metadataExcludedCount()).isZero();
    }

    @org.junit.jupiter.api.Test
    void distinguishesNoCandidateFromAllCandidatesExcludedWithoutChangingFallback() {
        var source = java.net.URI.create("https://place.example/details");
        var excluded = MapFirstImageCandidates.capture(source, MapFirstImageCandidates.Layer.SEARCH, "text",
                java.util.List.of(new MapFirstImageCandidates.ImageInput("https://images.example/item.jpg", "인증패")));
        var selection = MapFirstImageCandidates.select(java.util.List.of(source), java.util.List.of(excluded));
        org.assertj.core.api.Assertions.assertThat(selection.basis()).isEqualTo(MapFirstImageCandidates.Basis.NONE);
        org.assertj.core.api.Assertions.assertThat(selection.candidates()).isEmpty();
        org.assertj.core.api.Assertions.assertThat(selection.metadataExcludedCount()).isEqualTo(1);
        selection.close();
        org.assertj.core.api.Assertions.assertThat(selection.metadataExcludedCount()).isEqualTo(1);
    }
}
