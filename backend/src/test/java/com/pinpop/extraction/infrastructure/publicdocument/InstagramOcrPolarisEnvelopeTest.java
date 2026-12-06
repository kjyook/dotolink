package com.pinpop.extraction.infrastructure.publicdocument;

import static com.pinpop.extraction.infrastructure.publicdocument.InstagramOcrMediaLoopbackFixture.*;
import static org.assertj.core.api.Assertions.*;

import com.pinpop.extraction.application.port.in.InputRouteKind;
import com.pinpop.extraction.application.port.in.InstagramOcrMediaUseCase;
import com.pinpop.extraction.application.port.in.NormalizedInstagramUrl;
import java.time.Duration;
import java.util.List;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.function.Consumer;
import java.util.stream.IntStream;
import java.util.stream.Stream;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.Arguments;
import org.junit.jupiter.params.provider.MethodSource;
import tools.jackson.databind.json.JsonMapper;
import tools.jackson.databind.node.ObjectNode;

class InstagramOcrPolarisEnvelopeTest {
    private static final JsonMapper JSON = JsonMapper.builder().build();

    @Test void fullRelayHtmlBindsNinePhotosBeforeAnyDownloadAndKeepsSignedQueries() throws Exception {
        try (var fixture = new InstagramOcrMediaLoopbackFixture(fullHtml(envelope()));
             var opened = fixture.source().open(command(new AtomicBoolean()))) {
            assertThat(opened.status()).isEqualTo(InstagramOcrMediaUseCase.SourceStatus.VERIFIED);
            assertThat(opened.captionState()).isEqualTo(InstagramOcrMediaUseCase.CaptionState.PRESENT);
            assertThat(opened.caption()).isEqualTo(CAPTION);
            assertThat(opened.coverage()).isEqualTo(InstagramOcrMediaUseCase.Coverage.COMPLETE);
            assertThat(opened.ordinals()).containsExactlyElementsOf(IntStream.rangeClosed(1, 9).boxed().toList());
            assertThat(fixture.photoRequests()).isEmpty();
            for (int ordinal = 1; ordinal <= 9; ordinal++) {
                var photo = opened.photos().next().orElseThrow();
                assertThat(photo.ordinal()).isEqualTo(ordinal);
                assertThat(photo.attempts()).isOne();
                assertThat(photo.omission()).isNull();
                assertThat(photo.bytes()).containsExactly(fixture.image());
            }
            assertThat(opened.photos().next()).isEmpty();
            assertThat(fixture.htmlRequests()).isOne();
            assertThat(fixture.photoRequests()).containsExactlyElementsOf(IntStream.rangeClosed(1, 9)
                    .mapToObj(i -> "/photo/" + i + "?sig=synthetic%2F%2B%3D").toList());
            assertThat(fixture.credentialHeaders()).isZero();
        }
    }

    @ParameterizedTest(name = "{0}") @MethodSource("rejectedEnvelopes")
    void invalidGateIdentityOrMediaCannotStartPhotoDownloads(String name, Consumer<ObjectNode> mutate) throws Exception {
        var envelope = envelope();
        mutate.accept(envelope);
        try (var fixture = new InstagramOcrMediaLoopbackFixture(fullHtml(envelope));
             var opened = fixture.source().open(command(new AtomicBoolean()))) {
            assertThat(opened.photos()).as(name).isNull();
            assertThat(fixture.photoRequests()).isEmpty();
        }
    }

    static Stream<Arguments> rejectedEnvelopes() {
        return Stream.of(
                rejected("missing gate", n -> n.remove("gating_ruling")),
                rejected("object gate", n -> n.putObject("gating_ruling")),
                rejected("string gate", n -> n.put("gating_ruling", "login_required")),
                rejected("false gate", n -> n.put("gating_ruling", false)),
                rejected("missing inner", n -> n.remove("if_not_gated_logged_out")),
                rejected("null inner", n -> n.putNull("if_not_gated_logged_out")),
                rejected("array inner", n -> n.putArray("if_not_gated_logged_out")),
                rejected("outer type", n -> n.put("__typename", "OtherMedia")),
                rejected("inner type", n -> inner(n).put("__typename", "XIGPolarisImageMedia")),
                rejected("inner media type", n -> inner(n).put("media_type", 1)),
                rejected("outer code", n -> n.put("code", "OtherPost")),
                rejected("inner code", n -> inner(n).put("code", "OtherPost")),
                rejected("outer extra shortcode", n -> n.put("shortcode", "OtherPost")),
                rejected("inner extra shortcode", n -> inner(n).put("shortcode", "OtherPost")),
                rejected("malformed shortcode", n -> inner(n).put("shortcode", 4)),
                rejected("outer pk/id conflict", n -> n.put("pk", "200")),
                rejected("inner pk/id conflict", n -> inner(n).put("id", "POLARIS_200")),
                rejected("different normalized post", n -> inner(n).put("pk", "200").put("id", "200_900")),
                rejected("missing post ids", n -> { n.remove("pk"); n.remove("id"); }),
                rejected("malformed post id", n -> n.put("id", "opaque")),
                rejected("private user", n -> ((ObjectNode) inner(n).get("user")).put("is_private", true)),
                rejected("invalid author", n -> ((ObjectNode) inner(n).get("user")).put("username", "not an account")),
                rejected("inner canonical target", n -> inner(n).put("seo_canonical_url", URL.replace(CODE, "OtherPost"))),
                rejected("inner canonical author", n -> inner(n).put("seo_canonical_url", URL.replace("/p/", "/wrong_author/p/"))),
                rejected("outer canonical target", n -> n.put("seo_canonical_url", URL.replace(CODE, "OtherPost"))),
                rejected("malformed canonical", n -> inner(n).put("seo_canonical_url", 123)),
                rejected("duplicate child", n -> ((ObjectNode) inner(n).path("carousel_media").get(1))
                        .put("pk", "101").put("id", "POLARIS_101")));
    }

    @Test void onlyExactPropertyOutsideExcludedGraphsSuppliesPrimaryAuthority() throws Exception {
        for (String key : List.of("recommendations", "suggested", "related_posts", "feed", "comments")) {
            var data = JSON.createObjectNode();
            data.putObject(key).set("xig_polaris_media", envelope());
            assertNoManifest(htmlWithData(data));
        }
        var data = JSON.createObjectNode();
        data.set("XIG_POLARIS_MEDIA", envelope());
        assertNoManifest(htmlWithData(data));
        data = JSON.createObjectNode();
        data.set("arbitrary_matching_code", envelope());
        assertNoManifest(htmlWithData(data));
        data = JSON.createObjectNode();
        data.set("arbitrary_media", inner(envelope()));
        assertNoManifest(htmlWithData(data));
    }

    @Test void duplicateEnvelopesCannotHidePostChildOrCaptionConflicts() throws Exception {
        var first = envelope();
        var second = envelope();
        second.put("pk", "200").put("id", "200_900");
        inner(second).put("pk", "200").put("id", "POLARIS_200");
        assertNoManifest(duplicates(first, second));
        second = envelope();
        ((ObjectNode) inner(second).path("carousel_media").get(0)).put("pk", "301").put("id", "301_900");
        assertNoManifest(duplicates(first, second));
        second = envelope();
        ((ObjectNode) inner(second).path("caption")).put("text", "conflicting caption");
        try (var fixture = new InstagramOcrMediaLoopbackFixture(duplicates(first, second));
             var opened = fixture.source().open(command(new AtomicBoolean()))) {
            assertThat(opened.captionState()).isEqualTo(InstagramOcrMediaUseCase.CaptionState.UNAVAILABLE);
            assertThat(fixture.photoRequests()).isEmpty();
        }
        assertNoManifest(duplicates(first, JSON.createObjectNode().put("gating_ruling", "restricted")));
    }

    @Test void missingCaptionStaysUnavailableAndMixedCarouselKeepsOriginalPositionsAndPartialCoverage() throws Exception {
        var envelope = envelope();
        inner(envelope).remove("caption");
        inner(envelope).put("carousel_media_count", 12);
        ((ObjectNode) inner(envelope).path("carousel_media").get(1)).put("media_type", 2);
        try (var fixture = new InstagramOcrMediaLoopbackFixture(fullHtml(envelope));
             var opened = fixture.source().open(command(new AtomicBoolean()))) {
            assertThat(opened.captionState()).isEqualTo(InstagramOcrMediaUseCase.CaptionState.UNAVAILABLE);
            assertThat(opened.caption()).isNull();
            assertThat(opened.coverage()).isEqualTo(InstagramOcrMediaUseCase.Coverage.PARTIAL);
            assertThat(opened.ordinals()).containsExactly(1, 3, 4, 5, 6, 7, 8, 9);
            assertThat(fixture.photoRequests()).isEmpty();
        }
    }

    @Test void malformedDuplicateDeepOversizedAndRestrictedDocumentsStayClosed() throws Exception {
        String valid = fullHtml(envelope());
        assertNoManifest(valid.replace("\"gating_ruling\":null", "\"gating_ruling\":null,\"gating_ruling\":{}"));
        assertNoManifest(valid.replace("\"gating_ruling\":null", "\"gating_ruling\":null trailing"));
        var deeplyNested = JSON.createObjectNode();
        deeplyNested.set("xig_polaris_media", envelope());
        assertNoManifest(htmlForScript("[".repeat(66) + deeplyNested + "]".repeat(66)));
        assertNoManifest(valid.replace("</body>", "x".repeat(2 * 1024 * 1024) + "</body>"));
        assertNoManifest(valid.replace("<head>", "<head><title>Login • Instagram</title>"));
        assertNoManifest(valid.replace("</html>", ""));
        assertNoManifest(valid.replace(URL, URL.replace(CODE, "OtherPost")));
        assertNoManifest(valid.replace("<meta property=\"og:url\" content=\"" + URL,
                "<meta property=\"og:url\" content=\"" + URL.replace("/p/", "/wrong_author/p/")));
    }

    @Test void cancellationBeforeAcquisitionMakesNoHttpRequests() throws Exception {
        try (var fixture = new InstagramOcrMediaLoopbackFixture(fullHtml(envelope()));
             var opened = fixture.source().open(command(new AtomicBoolean(true)))) {
            assertThat(opened.photos()).isNull();
            assertThat(fixture.htmlRequests()).isZero();
            assertThat(fixture.photoRequests()).isEmpty();
        }
    }

    private static Arguments rejected(String name, Consumer<ObjectNode> change) { return Arguments.of(name, change); }
    private static ObjectNode inner(ObjectNode outer) { return (ObjectNode) outer.get("if_not_gated_logged_out"); }
    private static String duplicates(ObjectNode first, ObjectNode second) {
        var data = JSON.createArrayNode();
        data.addObject().set("xig_polaris_media", first);
        data.addObject().set("xig_polaris_media", second);
        return htmlWithData(data);
    }
    private static void assertNoManifest(String html) throws Exception {
        try (var fixture = new InstagramOcrMediaLoopbackFixture(html);
             var opened = fixture.source().open(command(new AtomicBoolean()))) {
            assertThat(opened.photos()).isNull();
            assertThat(fixture.photoRequests()).isEmpty();
        }
    }
    private static InstagramOcrMediaUseCase.Command command(AtomicBoolean cancelled) {
        return new InstagramOcrMediaUseCase.Command(new NormalizedInstagramUrl(URL, "www.instagram.com",
                InputRouteKind.POST, CODE), Duration.ofSeconds(5), cancelled::get);
    }
}
