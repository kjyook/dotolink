package com.pinpop.auth.bootstrap.login;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.Mockito.*;
import com.pinpop.auth.api.login.KakaoNativeLoginController;
import com.pinpop.auth.api.security.AuthJsonRequestDecoder;
import com.pinpop.auth.api.security.AuthRequestSecurity;
import com.pinpop.auth.application.port.in.login.KakaoNativeLoginUseCase;
import com.pinpop.auth.application.port.in.session.AuthSessionException;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.support.DefaultListableBeanFactory;
import com.pinpop.auth.bootstrap.security.AuthRuntimeSettings;
import org.springframework.mock.web.MockHttpServletRequest;
import org.springframework.mock.web.MockHttpServletResponse;
import java.util.Map;

class KakaoNativeLoginSettingsTest {
    @Test void capabilityUsesExistingAuthLoginAndNativeReadinessWithoutAnotherSetting() throws Exception {
        var service = mock(KakaoNativeLoginUseCase.class);
        var beans = new DefaultListableBeanFactory(); beans.registerSingleton("native", service);
        for (int mask=0; mask<8; mask++) {
            var runtime = mock(AuthRuntimeSettings.class);
            when(runtime.enabled()).thenReturn((mask&1)!=0);
            when(runtime.loginEnabled()).thenReturn((mask&2)!=0);
            when(runtime.nativeEnabled()).thenReturn((mask&4)!=0);
            var settings = new KakaoNativeLoginBootstrapConfiguration().kakaoNativeHttpSettings(runtime);
            var controller = new KakaoNativeLoginController(settings, mock(AuthRequestSecurity.class),
                    new AuthJsonRequestDecoder(), beans.getBeanProvider(KakaoNativeLoginUseCase.class));
            assertThat(((Map<?,?>) controller.capabilities(new MockHttpServletRequest(), new MockHttpServletResponse()))
                    .get("enabled")).isEqualTo(mask==7);
        }
        verifyNoInteractions(service);
    }
    @Test void capabilityRequiresEveryAdmissionAndAnAvailableService() throws Exception {
        var service = mock(KakaoNativeLoginUseCase.class);
        var beans = new DefaultListableBeanFactory(); beans.registerSingleton("native", service);
        for (int mask=0; mask<4; mask++) {
            var controller = new KakaoNativeLoginController(new KakaoNativeLoginController.HttpSettings(
                    (mask&1)!=0, (mask&2)!=0), mock(AuthRequestSecurity.class),
                    new AuthJsonRequestDecoder(), beans.getBeanProvider(KakaoNativeLoginUseCase.class));
            var response = new MockHttpServletResponse();
            assertThat(((Map<?,?>) controller.capabilities(new MockHttpServletRequest(), response)).get("enabled")).isEqualTo(mask==3);
            assertThat(response.getHeader("Cache-Control")).contains("no-store");
            if (mask != 3) assertThatThrownBy(() -> controller.start(new MockHttpServletRequest(), new MockHttpServletResponse()))
                    .isInstanceOf(AuthSessionException.class);
        }
        verifyNoInteractions(service);
        var missing = new KakaoNativeLoginController(new KakaoNativeLoginController.HttpSettings(true,true),
                mock(AuthRequestSecurity.class), new AuthJsonRequestDecoder(), new DefaultListableBeanFactory().getBeanProvider(KakaoNativeLoginUseCase.class));
        assertThat(((Map<?,?>) missing.capabilities(new MockHttpServletRequest(),new MockHttpServletResponse())).get("enabled")).isEqualTo(false);
    }
}
