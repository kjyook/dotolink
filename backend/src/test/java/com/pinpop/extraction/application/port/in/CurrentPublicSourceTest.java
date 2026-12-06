package com.pinpop.extraction.application.port.in;

import java.time.Instant;
import org.junit.jupiter.api.Test;
import static org.assertj.core.api.Assertions.*;

class CurrentPublicSourceTest {
    @Test void bothParserVersionsKeepTheSamePublicMethodCoverageAndOriginalTarget() {
        var target=new NormalizedInstagramUrl("https://www.instagram.com/p/TestCode123/","www.instagram.com",InputRouteKind.POST,"TestCode123");
        for(var version:CurrentPublicSource.ServerHtml.values()) {
            var source=new CurrentPublicSource(target,Caption.fromRawText("synthetic caption"),ResolvedContentType.UNKNOWN,null,Instant.EPOCH,version);
            assertThat(source.method()).isEqualTo(CurrentPublicSource.Method.SERVER_PUBLIC_HTML_V1);
            assertThat(source.target()).isEqualTo(target);
            assertThat(source.cleanup()).isEqualTo(CurrentPublicSource.CleanupDisposition.NOT_REQUIRED_NO_REMOTE_ARTIFACT);
            assertThat(source.toString()).doesNotContain("TestCode123","synthetic caption");
        }
        assertThat(CurrentPublicSource.ServerHtml.values()).containsExactly(CurrentPublicSource.ServerHtml.SERVER_META_CAPTION_EN_V1,CurrentPublicSource.ServerHtml.SERVER_META_CAPTION_EN_V2,CurrentPublicSource.ServerHtml.SERVER_META_CAPTION_RAW_V1);
    }
}
