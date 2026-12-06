package com.pinpop.extractionjob.api;

import com.pinpop.extractionjob.application.port.in.ReadTikTokAdmissionUseCase;
import com.pinpop.extractionjob.application.port.in.ReadYoutubeAdmissionUseCase;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.support.StaticListableBeanFactory;
import org.springframework.mock.web.MockHttpServletRequest;
import tools.jackson.databind.json.JsonMapper;

import static org.assertj.core.api.Assertions.assertThat;

class ExtractionSourceCapabilitiesContractTest {
    private static final String SOURCE_CONTRACT = "X-PinPop-Source-Contract";

    @Test void oldSelectorsKeepTheTwoFieldResponseWhileSocialReadsRemainAvailableWhenOff() {
        var beans = new StaticListableBeanFactory();
        beans.addBean("tiktok", (ReadTikTokAdmissionUseCase) () -> true);
        beans.addBean("youtube", (ReadYoutubeAdmissionUseCase) () -> false);
        var controller = new ExtractionSourceCapabilitiesController(beans.getBeanProvider(ReadTikTokAdmissionUseCase.class),
                beans.getBeanProvider(ReadYoutubeAdmissionUseCase.class));
        var mapper = JsonMapper.builder().build();
        for (String selector : new String[]{"", "tiktok-v1"}) {
            var request = new MockHttpServletRequest();
            if (!selector.isEmpty()) request.addHeader(SOURCE_CONTRACT, selector);
            var response = controller.read(request);
            assertThat(response.getHeaders().getFirst(SOURCE_CONTRACT)).isNull();
            assertThat(mapper.writeValueAsString(response.getBody())).isEqualTo(
                    "{\"schemaVersion\":\"extraction-source-capabilities.v1\",\"tiktokAdmission\":\"ENABLED\"}");
        }
        var request = new MockHttpServletRequest();
        request.addHeader(SOURCE_CONTRACT, "social-v2");
        var response = controller.read(request);
        assertThat(response.getHeaders().getFirst(SOURCE_CONTRACT)).isEqualTo("social-v2");
        assertThat(response.getHeaders().getCacheControl()).isEqualTo("no-store");
        assertThat(mapper.writeValueAsString(response.getBody())).isEqualTo(
                "{\"schemaVersion\":\"extraction-source-capabilities.v2\",\"tiktokAdmission\":\"ENABLED\",\"youtubeAdmission\":\"DISABLED\"}");
        request.addHeader(SOURCE_CONTRACT, "social-v2");
        assertThat(controller.read(request).getStatusCode().value()).isEqualTo(400);
    }
}
