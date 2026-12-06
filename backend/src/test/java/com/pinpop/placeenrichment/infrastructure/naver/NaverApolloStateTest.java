package com.pinpop.placeenrichment.infrastructure.naver;

import java.util.Collections;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;
import static org.assertj.core.api.Assertions.*;

/** Observed complete envelope with synthetic literals; no live payload or executable fixture. */
class NaverApolloStateTest {
    private static final String STATE = "{\"ROOT_QUERY\":{\"value\":\"primary\"}}";

    static String envelope(String namespace, String state) {
        boolean detail = namespace.equals("nmb"); String p = "naver.search.ext." + namespace;
        String before = """
            (typeof window.naver === "undefined") && (window.naver = {});
            var naver = typeof naver === "object" ? naver : {};
            naver.place = naver.place || {};
            naver.place.salt = naver.place.salt || {};
            naver.place.salt.config = naver.place.salt.config || {"locale":"ko","features":{"enabled":true}};
            """;
        if (detail) before += "naver.place.salt.bookingWidget = {\"enabled\":true};\n";
        for (String path : new String[]{"naver.search", "naver.search.ext", p, p + ".area_plus", p + ".salt"})
            before += path + " = " + path + " || {};\n";
        before += p + ".salt.matchPath = '/synthetic';\n" + p + ".salt.laimAreaId = 'synthetic';\n";
        if (detail) before += p + ".salt.laimAreaIdAddInfo = '';\n";
        before += p + ".salt.nlu = '';\n" + p + ".salt.query = 'synthetic'" + (detail ? "" : " || {}") + ";\n";
        if (!detail) before += p + ".salt.nickname = '';\n" + p + ".salt.userId = '';\n"
            + p + ".salt.__PROFILE_STATE__ = {\"enabled\":true};\n" + p + ".salt.__PLACE_STATE__ = {};\n";
        before += p + ".salt.location = {\"region\":\"synthetic\"} || {};\n" + p + ".salt.entryParam = '';\n";
        if (!detail) before += p + ".salt.staticMapVersion = 'synthetic';\n";
        String after = ";\n";
        if (detail) after += p + ".salt.__PLACE_STATE__ = {};\n" + p + ".salt.__LOCATION_STATE__ = undefined || {};\n"
            + p + ".salt.__PROFILE_STATE__ = {\"enabled\":true} || {};\n";
        String loaders = String.join(",", Collections.nCopies(detail ? 38 : 13, "\"https://loader.invalid/synthetic.js\""));
        after += """
            (function(urls) {
              var newUrls = urls;
              if (!(newUrls && newUrls.length > 0)) return;
              for (var i = 0; i < newUrls.length; i++) {
                nhn.common.load_js(newUrls[i], function(){}, false);
              }
            })([""" + loaders + "])" + (detail ? "\n" : ";\n")
            + "nhn.common.load_js('https://loader.invalid/final.js', function(){}, true);";
        return "<html><script>" + before + p + ".salt.__APOLLO_STATE__ = " + state + after + "</script></html>";
    }

    @ParameterizedTest @ValueSource(strings = {"loc", "nmb"})
    void wholeObservedEnvelopeReturnsOnlyThePrimaryLiteral(String namespace) {
        var states = NaverApolloState.read(envelope(namespace, STATE));
        assertThat(states).hasSize(1);
        assertThat(states.getFirst().root().get("value").asString()).isEqualTo("primary");
        assertThat(NaverApolloState.read(envelope(namespace, STATE)
            .replace("\"locale\":\"ko\"", "\"ROOT_QUERY\":{\"value\":\"config-not-authority\"}")))
            .singleElement().satisfies(state -> assertThat(state.root().get("value").asString()).isEqualTo("primary"));
    }
    @ParameterizedTest @ValueSource(strings = {"loc", "nmb"})
    void acceptsTriviaAndOnlyTheObservedLoaderAutomaticSemicolonBoundary(String namespace) {
        String html = envelope(namespace, STATE).replace("(typeof", "( /* complete */ typeof")
            .replace(" === ", " /* gap */ === /* gap */ ").replace("\"undefined\"", "'undefined'");
        assertThat(NaverApolloState.read(html)).hasSize(1);
        assertThat(NaverApolloState.read(html.replace("true);</script>", "true)</script>"))).hasSize(1);
        if (namespace.equals("nmb")) {
            assertThat(NaverApolloState.read(html.replace("])\nnhn", "])nhn"))).isEmpty();
            assertThat(NaverApolloState.read(html.replace("])\nnhn", "]) /* no newline */ nhn"))).isEmpty();
            assertThat(NaverApolloState.read(html.replace("])\nnhn", "]) /*\n gap */ nhn"))).hasSize(1);
        }
    }
    @ParameterizedTest @ValueSource(strings = {
        "other.naver.search.ext.nmb", "naver.search.ext.rbp", "naver.search.ext.nmb.extra"})
    void arbitraryOrRecommendationNamespaceCannotSupplyAuthority(String namespace) {
        assertThat(NaverApolloState.read(envelope("nmb", STATE).replace("naver.search.ext.nmb", namespace))).isEmpty();
    }
    @Test void rejectsUnknownOrConflictingCodeAnywhereInTheEnvelope() {
        String html = envelope("nmb", STATE);
        for (String program : new String[]{
            html.replace("var naver =", "other(); var naver ="),
            html.replace(".salt.entryParam = '';", ".salt.unknown = '';"),
            html.replace(".salt.entryParam = '';", ".salt.entryParam = ''; naver.search.ext.nmb.salt.query = '';"),
            html.replace("</script>", "naver.search.ext.nmb.salt.__APOLLO_STATE__ = " + STATE + ";</script>"),
            html.replace("</script>", "other();</script>"), html.replace("</script>", "/* unfinished</script>"),
            html.replace("function(){}, false", "function(){other();}, false"),
            html.replace("newUrls.length > 0", "newUrls.length > dynamic"),
            html.replace("i++", "i += 1"), html.replace("nhn.common.load_js", "other.load_js"),
            html.replace("function(){}, true", "function(){}, false"),
            html.replace(".salt.__APOLLO_STATE__ = " + STATE, ".salt.__APOLLO_STATE__ = " + STATE + " || {}"),
            html.replace(".salt.__PROFILE_STATE__ =", ".salt.query =")})
            assertThat(NaverApolloState.read(program)).as(program.substring(0, Math.min(100, program.length()))).isEmpty();
    }
    @Test void fakeMarkersInsideExecutableProgramsAreNotSearched() {
        String script = envelope("nmb", STATE).replace("<html><script>", "").replace("</script></html>", "");
        for (String wrapper : new String[]{"function f(){" + script + "}", "if(false){" + script + "}",
            "const fake = `" + script + "`;", "/* " + script + " */", "const fake = /marker/;" + script})
            assertThat(NaverApolloState.read("<script>" + wrapper + "</script>")).isEmpty();
        String metadata = envelope("nmb", STATE).replace(".salt.nlu = '';", ".salt.nlu = 'naver.search.ext.nmb.salt.__APOLLO_STATE__ = {}';");
        assertThat(NaverApolloState.read(metadata)).singleElement().satisfies(state ->
            assertThat(state.root().get("value").asString()).isEqualTo("primary"));
    }
    @Test void primaryMustBeStrictLiteralAndRetainsDuplicateAndDepthLimits() {
        for (String state : new String[]{"JSON.parse('{}')", "load()", "undefined", "[]", "{broken}",
            "{\"ROOT_QUERY\":{},\"ROOT_QUERY\":{}}", "{\"deep\":" + "[".repeat(33) + "0" + "]".repeat(33) + "}"})
            assertThatThrownBy(() -> NaverApolloState.read(envelope("nmb", state))).isInstanceOf(IllegalArgumentException.class);
        assertThatThrownBy(() -> NaverApolloState.read("x".repeat(6 * 1024 * 1024 + 1))).isInstanceOf(IllegalArgumentException.class);
        String nodes = "{\"ROOT_QUERY\":{},\"many\":[" + String.join(",", Collections.nCopies(20000, "0")) + "]}";
        assertThatThrownBy(() -> NaverApolloState.read(envelope("nmb", nodes))).isInstanceOf(IllegalArgumentException.class);
        String metadataNodes = envelope("nmb", STATE).replace("{\"enabled\":true};", nodes + ";");
        assertThatThrownBy(() -> NaverApolloState.read(metadataNodes)).isInstanceOf(IllegalArgumentException.class);
    }
    @Test void loaderLiteralBoundAndInvalidStringsFailClosed() {
        String html = envelope("nmb", STATE);
        String old = String.join(",", Collections.nCopies(38, "\"https://loader.invalid/synthetic.js\""));
        assertThat(NaverApolloState.read(html.replace(old, String.join(",", Collections.nCopies(256, "'literal'"))))).hasSize(1);
        assertThat(NaverApolloState.read(html.replace(old, String.join(",", Collections.nCopies(257, "'literal'"))))).isEmpty();
        for (String literal : new String[]{"`dynamic`", "other()", "'broken\\q'", "'broken\\u１２３４'", "'raw\nnewline'", "'unterminated"})
            assertThat(NaverApolloState.read(html.replace("'https://loader.invalid/final.js'", literal))).isEmpty();
    }
    @Test void legacyAndReferenceSafetyRemainUnchanged() {
        String valid = "{\"ROOT_QUERY\":{\"__ref\":\"Query:1\"},\"Query:1\":{\"value\":\"resolved\"}}";
        for (String html : new String[]{"<script>var __APOLLO_STATE__ = " + valid + ";</script>", envelope("loc", valid)})
            assertThat(NaverApolloState.read(html).getFirst().root().get("value").asString()).isEqualTo("resolved");
        for (String broken : new String[]{"{\"ROOT_QUERY\":{\"__ref\":\"missing\"}}",
            "{\"ROOT_QUERY\":{\"__ref\":\"Query:1\"},\"Query:1\":{\"__ref\":\"Query:1\"}}",
            "{\"ROOT_QUERY\":{\"__ref\":\"Query:1\",\"extra\":true}}"})
            assertThatThrownBy(() -> NaverApolloState.read(envelope("nmb", broken)).getFirst().root()).isInstanceOf(IllegalArgumentException.class);
    }

    @ParameterizedTest @ValueSource(strings = {"loc", "nmb"})
    void postfixIncrementRejectsLineTerminatorsIncludingInsideComments(String namespace) {
        String html = envelope(namespace, STATE);
        for (String gap : new String[]{"\n", "\r", Character.toString(0x2028), Character.toString(0x2029),
            "/*\n*/", "/*\r*/", "/*" + Character.toString(0x2028) + "*/", "/*" + Character.toString(0x2029) + "*/"})
            assertThat(NaverApolloState.read(html.replace("i++", "i" + gap + "++"))).isEmpty();
        for (String gap : new String[]{" ", "\t", "/* same line */"})
            assertThat(NaverApolloState.read(html.replace("i++", "i" + gap + "++"))).hasSize(1);
    }
    @ParameterizedTest @ValueSource(strings = {"loc", "nmb"})
    void bootstrapTriviaAcceptsOnlyJavascriptWhitespaceAndKeepsLegacyBehavior(String namespace) {
        String html = envelope(namespace, STATE);
        for (int control = 0x1c; control <= 0x1f; control++) {
            String gap = Character.toString(control);
            assertThat(NaverApolloState.read(html.replace("var naver =", "var" + gap + "naver ="))).isEmpty();
            assertThat(NaverApolloState.read(html.replace("(typeof window", "(typeof " + gap + "window"))).isEmpty();
            assertThat(NaverApolloState.read(html.replace("<script>", "<script>" + gap))).isEmpty();
            assertThat(NaverApolloState.read("<script>var" + gap + "__APOLLO_STATE__ = " + STATE + ";</script>"))
                .as("legacy data-only whitespace is unchanged").hasSize(1);
        }
        for (String gap : new String[]{"\t", "\n", "\r", "\f", Character.toString(0x0b), Character.toString(0xa0),
            Character.toString(0xfeff), Character.toString(0x2028), Character.toString(0x2029)})
            assertThat(NaverApolloState.read(html.replace("var naver =", "var" + gap + "naver ="))).hasSize(1);
    }

}
