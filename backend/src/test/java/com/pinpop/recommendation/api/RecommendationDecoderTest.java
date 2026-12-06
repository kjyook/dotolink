package com.pinpop.recommendation.api;
import org.junit.jupiter.api.*;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;
import org.springframework.mock.web.MockHttpServletRequest;
import com.pinpop.recommendation.application.port.in.RecommendationUseCase.*;
import java.nio.charset.StandardCharsets;
import java.util.UUID;
import static org.assertj.core.api.Assertions.*;
class RecommendationDecoderTest {
    MockHttpServletRequest request(byte[] body){var r=new MockHttpServletRequest();r.setContentType("application/json");r.setContent(body);return r;}
    MockHttpServletRequest request(String body){return request(body.getBytes(StandardCharsets.UTF_8));}
    @Test void byteBoundaryUsesActualBytesRegardlessOfClaimedLength(){
        String json="{\"preferenceText\":\"한글\\n😀\"}";
        var normal=request(json+" ".repeat(8192-json.getBytes(StandardCharsets.UTF_8).length));
        assertThat(RecommendationDecoder.preference(normal)).isEqualTo("한글\n😀");
        var tooLarge=request("{\"preferenceText\":\"\"}"+" ".repeat(8192));tooLarge.addHeader("Content-Length","1");
        assertThatThrownBy(()->RecommendationDecoder.preference(tooLarge)).isInstanceOfSatisfying(RecommendationDecoder.Invalid.class,e->assertThat(e.status).isEqualTo(413));
    }
    @ParameterizedTest @ValueSource(strings={"[]","null","{}","{\"preferenceText\":1}","{\"preferenceText\":\"ok\"}{}","{\"preferenceText\":\"ok\",\"preferenceText\":\"other\"}","{\"preferenceText\":\"\\u0000\"}","{\"preferenceText\":\"\\ud800\"}","{\"preferenceText\":\"\\udc00\"}"})
    void invalidPreferenceBodiesAreRejected(String body){assertThatThrownBy(()->RecommendationDecoder.preference(request(body))).isInstanceOfSatisfying(RecommendationDecoder.Invalid.class,e->assertThat(e.status).isEqualTo(400));}
    @Test void malformedUtf8IsNotReplacedAndCodePointsDefineLength(){
        assertThatThrownBy(()->RecommendationDecoder.preference(request(new byte[]{(byte)0xc3,0x28}))).isInstanceOf(RecommendationDecoder.Invalid.class);
        assertThat(RecommendationDecoder.preference(request("{\"preferenceText\":\""+"😀".repeat(500)+"\"}"))).hasSize(1000);
        assertThatThrownBy(()->RecommendationDecoder.preference(request("{\"preferenceText\":\""+"😀".repeat(501)+"\"}"))).isInstanceOf(RecommendationDecoder.Invalid.class);
    }
    @Test void recommendationDefaultsAndLiteralFilters(){
        var input=RecommendationDecoder.recommendation(request("{\"query\":\" 카페 \",\"region\":\"서울_%\",\"category\":\"EXHIBITION\"}"),UUID.randomUUID(),Scope.MY_PLACES,Long.MAX_VALUE);
        assertThat(input.mode()).isEqualTo(Mode.PLACE);assertThat(input.query()).isEqualTo("카페");assertThat(input.region()).isEqualTo("서울_%");assertThat(input.category()).isEqualTo("EXHIBITION");
        for(String field:new String[]{"query","region"})assertThatThrownBy(()->RecommendationDecoder.recommendation(request("{\""+field+"\":\"\\u0000\"}"),UUID.randomUUID(),Scope.ALL_PLACES,Long.MAX_VALUE)).isInstanceOf(RecommendationDecoder.Invalid.class);
    }
}
