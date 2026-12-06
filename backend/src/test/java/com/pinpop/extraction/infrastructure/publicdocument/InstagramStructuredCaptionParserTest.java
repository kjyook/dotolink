package com.pinpop.extraction.infrastructure.publicdocument;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatExceptionOfType;

import com.pinpop.extraction.application.port.out.InputRouteKind;
import com.pinpop.extraction.application.port.out.NormalizedInstagramUrl;
import com.pinpop.extraction.application.port.out.PublicDocumentAcquisition.Detail;
import com.pinpop.extraction.infrastructure.publicdocument.InstagramMetadataCaptionParser.Rejected;
import java.util.List;
import java.util.concurrent.TimeUnit;
import org.junit.jupiter.api.Test;
import tools.jackson.databind.json.JsonMapper;
import tools.jackson.databind.node.ObjectNode;

class InstagramStructuredCaptionParserTest {
    private static final String CODE = "TestCode123";
    private static final String WEB_INFO = "xdt_api__v1__media__shortcode__web_info";
    private static final JsonMapper JSON = new JsonMapper();
    private static final String CAPTION = "  카페 오츠 ☕️\r\n주소 &amp;  ";
    private final InstagramMetadataCaptionParser parser = new InstagramMetadataCaptionParser();

    @Test void acceptsSupportedPrimaryObjectsWithoutIdsOrAuthorAndPreservesExactText() throws Exception {
        String post = media(1, CAPTION);
        assertThat(parse(document(xdt(post)), "p")).isEqualTo(CAPTION);
        assertThat(parse(document("{\"data\":" + xdt(media(2, CAPTION)) + "}"), "reel")).isEqualTo(CAPTION);
        assertThat(parse(document(webInfo(media(2, CAPTION))), "reels")).isEqualTo(CAPTION);
        assertThat(parse(document(xdt(post), xdt(post)), "p")).isEqualTo(CAPTION);
    }

    @Test void acceptsOnlyTheSupportedPolarisPathsWithMatchingOuterAndInnerIdentity() throws Exception {
        var envelope = InstagramOcrMediaLoopbackFixture.envelope();
        envelope.put("code", CODE);
        ((ObjectNode) envelope.path("if_not_gated_logged_out")).put("code", CODE);
        String direct = "{\"data\":{\"xig_polaris_media\":" + envelope + "}}";
        assertThat(parse(document(direct), "p")).isEqualTo(InstagramOcrMediaLoopbackFixture.CAPTION);
        String relay = InstagramOcrMediaLoopbackFixture.fullHtml(envelope)
                .replaceAll("<link[^>]*>|<meta[^>]*>", "");
        assertThat(parse(relay, "p")).isEqualTo(InstagramOcrMediaLoopbackFixture.CAPTION);

        reject(relay.replace("\"ScheduledServerJS\",\"handle\"", "\"ScheduledServerJS\",\"fetch\""), "p");
        reject(relay.replace("\"RelayPayload\",\"next\",null", "\"RelayPayload\",\"next\",false"), "p");
        reject(document(direct.replace("\"100_900\"", "\"200_900\"")), "p");
        reject(document(direct.replace("\"gating_ruling\":null,", "")), "p");
        reject(document(direct), "reel");
    }

    @Test void ignoresUnrelatedPathsExternalScriptsAndTemplates() {
        String post = media(1, CAPTION);
        reject(document("{\"recommended\":" + xdt(post) + "}"), "p");
        reject(document("{\"feed\":[" + xdt(post) + "]}"), "p");
        reject(document(xdt("{\"code\":\"" + CODE + "\",\"media_type\":8,\"carousel_media\":[" + post + "]}")), "p");
        reject(document(xdt(post)).replace("<script type=", "<script src='/post' type="), "p");
        reject(document(xdt(post)).replace("<script", "<template><script").replace("</script>", "</script></template>"), "p");
    }

    @Test void rejectsWrongIdentityConflictingCandidatesAndMultipleItems() {
        String post = media(1, CAPTION);
        String left = with(post, "\"id\":\"POLARIS_100\",\"user\":{\"username\":\"Author\"}");
        String right = with(post, "\"pk\":100,\"user\":{\"username\":\"author\"}");
        reject(document(xdt(post)), "reel");
        reject(document(xdt(post.replace(CODE, "testCode123"))), "p");
        reject(document(xdt(with(post, "\"shortcode\":null"))), "p");
        reject(document(xdt(with(post, "\"shortcode\":\"OtherCode\""))), "p");
        reject(document(xdt(with(post, "\"pk\":123.5"))), "p");
        reject(document(xdt(with(post, "\"pk\":100,\"id\":\"200_900\""))), "p");
        reject(document(xdt(with(left, canonical("other")))), "p");
        reject(document(xdt(left), xdt(right.replace("100", "200"))), "p");
        reject(document(xdt(left), xdt(right.replace("\"author\"", "\"other\""))), "p");
        reject(document(xdt(with(post, canonical("author"))), xdt(with(post, canonical("other")))), "p");
        reject(document(xdt(left), xdt(media(1, "another caption"))), "p");
        reject(document(xdt(post), webInfo(post + "," + post)), "p");
    }

    @Test void agreesOnProvidedIdentityAfterNormalization() throws Exception {
        String post = media(8, CAPTION);
        String left = with(post, "\"id\":\"POLARIS_100\",\"user\":{\"username\":\"Author\"}");
        String right = with(post, "\"pk\":100," + canonical("author"));
        assertThat(parse(document(xdt(left), webInfo(right)), "p")).isEqualTo(CAPTION);
    }

    @Test void rejectsInvalidJsonOrCaption() {
        String post = media(1, CAPTION);
        String captionPrefix = "{\"code\":\"" + CODE + "\",\"media_type\":1,\"caption\":";
        for (String invalid : List.of(
                xdt(post) + " {}",
                xdt(with(post, "\"code\":\"" + CODE + "\"")),
                "{\"extra\":" + "[".repeat(66) + "0" + "]".repeat(66) + ",\"xdt_shortcode_media\":" + post + "}",
                xdt(captionPrefix + "null}"),
                xdt(captionPrefix + "{\"text\":42}}"),
                xdt(captionPrefix + "{\"text\":\"\\ud800\"}}"),
                xdt(media(1, " \r\n ")),
                xdt(media(1, "captio…")),
                xdt(media(1, "captio… ")),
                xdt(media(1, "Log in • Instagram")),
                xdt(media(1, " Log in • Instagram ")),
                xdt(media(1, "가".repeat(6000))))) {
            reject(document(invalid), "p");
        }
    }

    @Test void restrictedRepresentativeObjectsKeepTheExistingRestrictedReason() {
        String post = media(1, CAPTION);
        for (String restricted : List.of(
                xdt(with(post, "\"user\":{\"is_private\":true}")),
                xdt(with(post, "\"gating_ruling\":{\"type\":\"LIMITED\"}")),
                "{\"data\":{\"xig_polaris_media\":" + InstagramOcrMediaLoopbackFixture.envelope()
                        .put("code", CODE).put("gating_ruling", "LIMITED") + "}}")) {
            assertThatExceptionOfType(Rejected.class).isThrownBy(() -> parse(document(restricted), "p"))
                    .satisfies(failure -> assertThat(failure.reason())
                            .isEqualTo(InstagramMetadataCaptionParser.Reason.RESTRICTED));
        }
    }

    private void reject(String html, String route) {
        assertThatExceptionOfType(Rejected.class).isThrownBy(() -> parse(html, route))
                .satisfies(failure -> assertThat(failure.detail()).isEqualTo(Detail.IDENTITY_TAG_MISSING));
    }

    private String parse(String html, String route) throws Rejected {
        var kind = switch (route) {
            case "p" -> InputRouteKind.POST;
            case "reel" -> InputRouteKind.REEL;
            default -> InputRouteKind.REELS;
        };
        var target = new NormalizedInstagramUrl("https://www.instagram.com/" + route + "/" + CODE + "/",
                "www.instagram.com", kind, CODE);
        return parser.parseWithPrimaryJson(html, target, System.nanoTime() + TimeUnit.SECONDS.toNanos(5)).caption();
    }

    static String document(String... scripts) {
        var html = new StringBuilder("<!doctype html><html><head></head><body>");
        for (String json : scripts) {
            html.append("<script type='application/json'>").append(json).append("</script>");
        }
        return html.append("</body></html>").toString();
    }

    static String xdt(String post) {
        return "{\"xdt_shortcode_media\":" + post + "}";
    }

    static String media(int type, String text) {
        return "{\"code\":\"" + CODE + "\",\"media_type\":" + type + ",\"caption\":{\"text\":"
                + JSON.writeValueAsString(text) + "}}";
    }

    private static String webInfo(String items) {
        return "{\"" + WEB_INFO + "\":{\"items\":[" + items + "]}}";
    }

    private static String with(String post, String fields) {
        return "{" + fields + "," + post.substring(1);
    }

    private static String canonical(String author) {
        return "\"seo_canonical_url\":\"https://www.instagram.com/" + author + "/p/" + CODE + "/\"";
    }
}
