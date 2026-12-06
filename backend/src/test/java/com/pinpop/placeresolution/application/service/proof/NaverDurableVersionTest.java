package com.pinpop.placeresolution.application.service.proof;
import static org.assertj.core.api.Assertions.*;
import java.nio.charset.StandardCharsets;
import java.time.Clock;
import org.junit.jupiter.api.Test;
class NaverDurableVersionTest {
    final NaverDurableSourceService service=new NaverDurableSourceService(null,()->null,Clock.systemUTC());
    byte[] bytes(String value){return value.getBytes(StandardCharsets.UTF_8);}
    @Test void recognizesOldSchemaWithoutConvertingOrIssuingCurrentProof(){
        var old=bytes("{\"dataEpoch\":null,\"selection\":{},\"source\":{},\"observations\":[],\"rightsBindings\":[],\"snapshotReference\":null}");
        assertThat(service.supportsCurrent(old)).isFalse();
        assertThat(service.supportsCurrent(bytes("{\"schemaVersion\":\"naver-source-durable.v2\"}"))).isTrue();
    }
    @Test void malformedOrUnknownPayloadIsInvalidRatherThanOldProfileUnsupported(){
        for(String invalid:new String[]{"{}","[]","null","{", "{\"schemaVersion\":\"naver-source-durable.v3\"}","{\"schemaVersion\":\"naver-source-durable.v2\",\"schemaVersion\":\"naver-source-durable.v2\"}"})
            assertThatThrownBy(()->service.supportsCurrent(bytes(invalid))).isInstanceOf(IllegalArgumentException.class);
    }
}
