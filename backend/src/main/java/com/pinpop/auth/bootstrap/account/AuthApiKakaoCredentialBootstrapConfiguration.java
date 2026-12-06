package com.pinpop.auth.bootstrap.account;

import com.pinpop.runtime.bootstrap.ApiRuntime;

import org.springframework.boot.autoconfigure.condition.ConditionalOnWebApplication;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Conditional;
import org.springframework.core.env.Environment;

/** Shares the Admin credential across serving withdrawal and unlink ingress capabilities. */
@ApiRuntime
@ConditionalOnWebApplication(type = ConditionalOnWebApplication.Type.SERVLET)
@Conditional(AuthApiKakaoCredentialCondition.class)
public class AuthApiKakaoCredentialBootstrapConfiguration {

	@Bean
	KakaoAdminCredential kakaoAdminCredential(Environment environment) {
		return new KakaoAdminCredential(
				environment.getProperty("PINPOP_KAKAO_LOGIN_ADMIN_KEY"));
	}
}
