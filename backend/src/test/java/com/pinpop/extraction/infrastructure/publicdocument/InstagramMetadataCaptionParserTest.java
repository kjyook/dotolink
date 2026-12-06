package com.pinpop.extraction.infrastructure.publicdocument;

import com.pinpop.extraction.application.port.out.InputRouteKind;
import com.pinpop.extraction.application.port.out.NormalizedInstagramUrl;
import java.time.Duration;
import java.util.List;
import org.junit.jupiter.api.Test;
import static org.assertj.core.api.Assertions.*;

class InstagramMetadataCaptionParserTest {
    private static final String URL = "https://www.instagram.com/p/TestCode123/";
    private static final NormalizedInstagramUrl TARGET = new NormalizedInstagramUrl(URL, "www.instagram.com", InputRouteKind.POST, "TestCode123");
    private final InstagramMetadataCaptionParser parser = new InstagramMetadataCaptionParser();

    @Test void preservesExactCaptionWithQuotesWhitespaceCrLfEmojiAndOneEntityDecode() throws Exception {
        String caption = "  서울: \"식당\"\r\n🧑‍🍳♥️ &amp; & <tag> '끝'  ";
        assertThat(parse(document(caption)).caption()).isEqualTo(caption);
        String numeric = document("🧑").replace("🧑", "&#x1F9D1;");
        assertThat(parse(numeric).caption()).isEqualTo("🧑");
    }
    @Test void acceptsLongCaptionAndRealTagVariationsButNotTextInsideScriptsOrTemplates() throws Exception {
        String caption = "가🧑 ".repeat(500) + "끝";
        String html = document(caption).replace("<head>", "<head><script async defer src='asset.js'>const s=\"<meta name='description' content='bad'>\";</script><!-- <meta name='description'> --><template><meta name='description' content='bad'></template>");
        assertThat(parse(html).caption()).isEqualTo(caption);
        assertThat(parse(document("caption").replace("<meta name=\"description\"", "<META NAME = 'description'")).caption()).isEqualTo("caption");
    }
    @Test void bindsOptionalUsernameAndExactShortcode() throws Exception {
        assertThat(parse(document("caption").replace(URL, "https://www.instagram.com/test.author/p/TestCode123/")).caption()).isEqualTo("caption");
        for (String wrong : List.of("https://www.instagram.com/other/p/TestCode123/", "https://www.instagram.com/stories/TestCode123/", "https://www.instagram.com/p/Different/", "https://www.instagram.com.attacker.test/p/TestCode123/", "https://user@www.instagram.com/p/TestCode123/", "https://www.instagram.com/p/%54estCode123/"))
            rejected(document("caption").replace(URL,wrong), InstagramMetadataCaptionParser.Reason.TARGET_MISMATCH);
        assertThat(parse(document("caption").replace(URL, URL+"?img_index=1#shared")).caption()).isEqualTo("caption");
    }
    @Test void sameShortcodeRouteAliasesRequireEveryIdentityAndKeepExactCaption() throws Exception {
        String caption="  원문: \"이름\"\r\n끝 🧑‍🍳  ";
        for(String input:List.of("p","reel","reels"))for(String metadata:List.of("p","reel","reels")) {
            var kind=switch(input){case "p"->InputRouteKind.POST;case "reel"->InputRouteKind.REEL;default->InputRouteKind.REELS;};
            var target=new NormalizedInstagramUrl(URL.replace("/p/","/"+input+"/"),"www.instagram.com",kind,"TestCode123");
            var parsed=parser.parse(document(caption).replace(URL,URL.replace("/p/","/"+metadata+"/")),target,System.nanoTime()+Duration.ofSeconds(5).toNanos());
            assertThat(parsed.caption()).isEqualTo(caption);
            assertThat(parsed.routeAlias()).isEqualTo(!input.equals(metadata));
        }
        String alias=document("caption").replace(URL,URL.replace("/p/","/reel/"));
        for(String conflicting:List.of("https://www.instagram.com/p/Different/","https://www.instagram.com/other/reels/TestCode123/","https://attacker.test/reel/TestCode123/"))
            rejected(alias.replace("</head>","<meta property='og:url' content='"+conflicting+"'></head>"),InstagramMetadataCaptionParser.Reason.TARGET_MISMATCH);
        assertThat(InstagramMetadataCaptionParser.PROFILE).isEqualTo("SERVER_META_CAPTION_EN_V2");
    }
    @Test void acceptsExactRawCaptionFromPostMetadataWithOptionalAccountPath() throws Exception {
        String text = "  카페 오츠 &amp; ☕️\r\n둘째 줄: \"주소\"  ";
        String page = rawDocument(text).replace("property='og:url' content='" + URL,
                "property='og:url' content='https://www.instagram.com/Test.Author/p/TestCode123/");
        var result = parse(page);
        assertThat(result.caption()).isEqualTo(text);
        assertThat(result.format()).isEqualTo(com.pinpop.extraction.application.port.out.PublicDocumentAcquisition.CaptionFormat.RAW);
        assertThat(parse(page.replace("name=\"description\"", "name=\"unused\"")).caption()).isEqualTo(text);
        assertThat(parse(document(text).replace(wrappedAttribute(text), attribute(text))).caption()).isEqualTo(text);
        rejected(page.replace("Test.Author/p/TestCode123", "Test.Author/p/OtherCode123"),
                InstagramMetadataCaptionParser.Reason.TARGET_MISMATCH);
        rejected(page.replace("</head>", "<meta property='og:url' content='https://www.instagram.com/other/p/TestCode123/'></head>"),
                InstagramMetadataCaptionParser.Reason.TARGET_MISMATCH);
        rejected(page.replace(URL, "https://www.instagram.com/Test.Author/p/TestCode123/"),
                InstagramMetadataCaptionParser.Reason.TARGET_MISMATCH);
    }

    @Test void mixedCaptionFormatsMustAgreeOnTextAndKnownAuthor() throws Exception {
        String text = "카페 오츠\n대구";
        String page = document(text).replace("property=\"og:description\" content=\"" + wrappedAttribute(text),
                "property=\"og:description\" content=\"" + attribute(text));
        assertThat(parse(page).caption()).isEqualTo(text);
        rejected(page.replace("property=\"og:description\" content=\"", "property=\"og:description\" content=\"다른 장소 "),
                InstagramMetadataCaptionParser.Reason.UNSUPPORTED_METADATA);
        rejected(page.replace("property='og:url' content='" + URL,
                "property='og:url' content='https://www.instagram.com/other/p/TestCode123/"),
                InstagramMetadataCaptionParser.Reason.TARGET_MISMATCH);
    }

    @Test void rawGenericDescriptionNeedsIndependentSupportAndCannotHideTruncation() {
        String page = rawDocument("원문형 캡션");
        String descriptionOnly = page.replace("property=\"og:description\"", "property=\"unused\"");
        rejected(descriptionOnly, InstagramMetadataCaptionParser.Reason.UNSUPPORTED_METADATA);
        String dualTag = "<meta name='description' property='twitter:description' content='원문형 캡션'>";
        rejected(descriptionOnly.replace("</head>", dualTag + "</head>"),
                InstagramMetadataCaptionParser.Reason.UNSUPPORTED_METADATA);
        rejected(descriptionOnly.replace("name=\"description\"", "name=\"description\" property=\"twitter:description\"")
                .replace("</head>", dualTag + "</head>"), InstagramMetadataCaptionParser.Reason.UNSUPPORTED_METADATA);
        assertThatCode(() -> parse(descriptionOnly.replace("</head>",
                "<meta name='twitter:description' content='원문형 캡션'></head>"))).doesNotThrowAnyException();
        rejected(descriptionOnly.replace("</head>", "<meta name='description' content='원문형 캡션'></head>"),
                InstagramMetadataCaptionParser.Reason.UNSUPPORTED_METADATA);
        for (String text : List.of("", "Instagram", "원문…", "원문...", "test.author on October 18, 2024: \"닫히지 않은 원문")) {
            rejected(rawDocument(text), InstagramMetadataCaptionParser.Reason.UNSUPPORTED_METADATA);
        }
        rejected(page.replace("</head>", "<meta name='instagram:caption:truncated' content='true'></head>"),
                InstagramMetadataCaptionParser.Reason.INCOMPLETE_DOCUMENT);
        rejected(page.replace("<head>", "<head><title>Login • Instagram</title>"),
                InstagramMetadataCaptionParser.Reason.LOGIN_SHELL);
    }
    @Test void acceptsLiveOnDateWrapperAndStatisticsVariantsWithoutChangingCaption() throws Exception {
        String caption="  소개: \"첫 줄\"\r\n둘째 줄 🧑‍🍳 & 끝  ";
        String html=document(caption).replace("test.author - October", "test.author on October");
        assertThat(parse(html).caption()).isEqualTo(caption);
        assertThat(parse(html.replace("123 likes, 4 comments - ","1 like - ")).caption()).isEqualTo(caption);
        assertThat(parse(html.replace("123 likes, 4 comments - ","")).caption()).isEqualTo(caption);
        assertThat(parse(html.replace("&quot;.","&quot;")).caption()).isEqualTo(caption);
    }
    @Test void toleratesRedundantOrMissingChannelsButRejectsContradictoryCaptionsAndTargets() throws Exception {
        String html = document("caption");
        assertThat(parse(html.replace("<meta name=\"description\"", "<meta name=\"description\" NAME='description'")).caption()).isEqualTo("caption");
        assertThat(parse(html.replace("</head>","<link rel='canonical' href='"+URL+"'></head>")).caption()).isEqualTo("caption");
        rejected(html.replace("</head>","<meta property='og:description' content='bad'></head>"), InstagramMetadataCaptionParser.Reason.UNSUPPORTED_METADATA);
        assertThat(parse(html.replace("name=\"description\"", "name=\"absent\"")).caption()).isEqualTo("caption");
        assertThat(parse(html.replace("property='og:url'", "property='unused'")).caption()).isEqualTo("caption");
        rejected(html.replace("<meta name=\"description\"", "<meta name=\"description\" NAME='different'"), InstagramMetadataCaptionParser.Reason.UNSUPPORTED_METADATA);
        rejected(html.replace("</head>","<link rel='canonical' href='https://www.instagram.com/p/OtherCode123/'></head>"), InstagramMetadataCaptionParser.Reason.TARGET_MISMATCH);
        rejected(html.replace("name=\"description\"", "name=\"absent\"").replace("property=\"og:description\"", "property=\"absent\""), InstagramMetadataCaptionParser.Reason.UNSUPPORTED_METADATA);
        rejected(html.replace("property=\"og:description\" content=\"", "property=\"og:description\" content=\"conflict"), InstagramMetadataCaptionParser.Reason.UNSUPPORTED_METADATA);
        rejected(html.replace("</head>","<meta name='twitter:description' content='different'></head>"), InstagramMetadataCaptionParser.Reason.UNSUPPORTED_METADATA);
    }
    @Test void bodyPresentationMarkupDoesNotInvalidateValidHeadCaption() throws Exception {
        String body="<p>first<p>second<svg><path d='M0 0'/></svg><input disabled>"+"<div>".repeat(80)+"text";
        assertThat(parse(document("caption").replace("<div></div>",body)).caption()).isEqualTo("caption");
        assertThat(parse(document("caption").replace("<div></div>","<div data-extra='&unknown;'><br/>R&B</div>")).caption()).isEqualTo("caption");
    }
    @Test void rejectsBrokenDocumentsUnsupportedWrappersAndExplicitPartialMarkers() {
        String html = document("caption");
        rejected(html.substring(0,html.length()-7),InstagramMetadataCaptionParser.Reason.INCOMPLETE_DOCUMENT);
        rejected(html.replace("</head>","<meta name='instagram:caption:truncated' content='true'></head>"),InstagramMetadataCaptionParser.Reason.INCOMPLETE_DOCUMENT);
        for(String caption:List.of("","caption…","caption...\r\n")) rejected(document(caption),InstagramMetadataCaptionParser.Reason.UNSUPPORTED_METADATA);
        for(String date:List.of("February 30, 2024","October 18, 0000","Oktober 18, 2024"))
            rejected(html.replace("October 18, 2024",date),InstagramMetadataCaptionParser.Reason.UNSUPPORTED_METADATA);
    }
    @Test void rejectsInvalidEncodingAndBoundsUtf8WithoutTruncating() {
        for(String entity:List.of("&#0;","&#xD800;","&#x110000;","&#9999999999999999999999999999;"))
            rejected(document("marker").replace("marker",entity),InstagramMetadataCaptionParser.Reason.INVALID_ENCODING);
        rejected(document("\u0000"),InstagramMetadataCaptionParser.Reason.INVALID_ENCODING);
        rejected(document("\ud800"),InstagramMetadataCaptionParser.Reason.INVALID_ENCODING);
        rejected(document("가".repeat(5500)),InstagramMetadataCaptionParser.Reason.CAPTION_LIMIT);
    }
    @Test void unsupportedHeadContainersNeverSupplyDocumentMetadata() {
        for(String container:List.of("div","svg","textarea"))
            rejected(document("caption").replace("<head>","<head><"+container+">").replace("</head>","</"+container+"></head>"),InstagramMetadataCaptionParser.Reason.INCOMPLETE_DOCUMENT);
    }
    @Test void ambiguousNumericAndNamedReferencesAreRejectedWithoutChangingLiteralAmpersands() throws Exception {
        for(String entity:List.of("&#65","&#x41","&#X41","&#128;","&#x80;","&#;","&#x;"))
            rejected(document("marker").replace("marker",entity),InstagramMetadataCaptionParser.Reason.INVALID_ENCODING);
        for(String entity:List.of("&amp","&quot"))
            rejected(document("marker").replace("marker",entity),InstagramMetadataCaptionParser.Reason.UNSUPPORTED_METADATA);
        assertThat(parse(document("marker").replace("marker","R&B &unknown;")).caption()).isEqualTo("R&B &unknown;");
        assertThat(parse(document("marker").replace("marker","A & B")).caption()).isEqualTo("A & B");
        assertThat(parse(document("&#65 &amp")).caption()).isEqualTo("&#65 &amp");
    }
    @Test void optionalPreviewUsesExistingCdnPolicyWithoutChangingCaption() throws Exception {
        String html = document("caption");
        assertThat(parse(html).previewUrl()).isNull();
        assertThat(parse(html.replace("</head>","<meta property='og:image' content='https://attacker.test/p.jpg'></head>")).previewUrl()).isNull();
        String cdn="https://scontent.cdninstagram.com/example.jpg";
        assertThat(parse(html.replace("</head>","<meta property='og:image' content='"+cdn+"'></head>")).previewUrl()).isEqualTo(cdn);
    }
    @Test void knownAccessMarkersNeverProduceAcceptedCaption() {
        for(String title:List.of("Page Not Found • Instagram","This Account is Private • Instagram","Challenge • Instagram"))
            rejected(document("caption").replace("<head>","<head><title>"+title+"</title>"),InstagramMetadataCaptionParser.Reason.RESTRICTED);
        rejected(document("caption").replace("<head>","<head><title>Login • Instagram</title>"),InstagramMetadataCaptionParser.Reason.LOGIN_SHELL);
        rejected(document("caption").replace("<body>","<body>This account is priv&#97;te"),InstagramMetadataCaptionParser.Reason.RESTRICTED);
        rejected(document("caption").replace("<body>","<body>Complete the CAPTCHA to continue"),InstagramMetadataCaptionParser.Reason.RESTRICTED);
    }
    @Test void checksDeadlineAndDoesNotExposeRawCaptionInDiagnostics() throws Exception {
        assertThatThrownBy(()->parser.parse(document("private-sentinel"),TARGET,System.nanoTime()-1)).isInstanceOf(InstagramMetadataCaptionParser.Rejected.class).hasMessage("DEADLINE");
        assertThat(parse(document("private-sentinel")).toString()).doesNotContain("private-sentinel");
    }
    private InstagramMetadataCaptionParser.Parsed parse(String html) throws Exception {return parser.parse(html,TARGET,System.nanoTime()+Duration.ofSeconds(5).toNanos());}
    private void rejected(String html,InstagramMetadataCaptionParser.Reason reason) {
        assertThatThrownBy(()->parse(html)).isInstanceOf(InstagramMetadataCaptionParser.Rejected.class).hasMessage(reason.name());
    }
    static String document(String caption) {
        return metadataDocument(wrappedAttribute(caption));
    }
    static String rawDocument(String caption) {
        return metadataDocument(attribute(caption));
    }
    private static String wrappedAttribute(String caption) {
        return attribute("123 likes, 4 comments - test.author - October 18, 2024: \"" + caption + "\".");
    }
    private static String attribute(String text) {
        return text.replace("&","&amp;").replace("\"","&quot;").replace("<","&lt;");
    }
    private static String metadataDocument(String attr) {
        return "<!doctype html><html><head><link rel='canonical' href='"+URL+"'><meta property='og:url' content='"+URL+"'><meta name=\"description\" content=\""+attr+"\"><meta property=\"og:description\" content=\""+attr+"\"></head><body><div></div></body></html>";
    }
}
