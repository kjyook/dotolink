package com.pinpop.auth.bootstrap.account;

import java.net.http.HttpClient;
import java.time.Duration;

import com.pinpop.auth.application.port.in.account.AccountWithdrawalUseCase;
import com.pinpop.auth.application.port.out.account.KakaoUnlinkPort;
import com.pinpop.auth.application.port.out.crypto.AuthCryptoPort;
import com.pinpop.auth.application.port.out.persistence.AuthPersistencePort;
import com.pinpop.auth.application.port.out.persistence.AuthTransactionPort;
import com.pinpop.auth.application.port.out.persistence.AuthUnlinkPersistencePort;
import com.pinpop.auth.application.service.account.AccountWithdrawalService;
import com.pinpop.auth.infrastructure.kakao.account.JdkKakaoUnlinkAdapter;
import com.pinpop.runtime.bootstrap.ApiRuntime;

import org.springframework.boot.autoconfigure.condition.ConditionalOnWebApplication;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Conditional;

/** Composes account withdrawal only on an auth DB-capable API. */
@ApiRuntime
@Conditional(AuthApiServingAccountCondition.class)
@ConditionalOnWebApplication(type = ConditionalOnWebApplication.Type.SERVLET)
public class AuthApiAccountBootstrapConfiguration {

	@Bean
	KakaoUnlinkPort kakaoUnlinkPort(KakaoAdminCredential credential) {
		HttpClient client = HttpClient.newBuilder()
				.connectTimeout(Duration.ofSeconds(3))
				.followRedirects(HttpClient.Redirect.NEVER)
				.build();
		return new JdkKakaoUnlinkAdapter(client, credential.headerValue());
	}

	@Bean
	AccountWithdrawalUseCase accountWithdrawalUseCase(AuthTransactionPort transactions,
			AuthPersistencePort persistence, AuthUnlinkPersistencePort unlink,
			AuthCryptoPort crypto, KakaoUnlinkPort provider,
            org.springframework.beans.factory.ObjectProvider<com.pinpop.auth.application.port.out.oauth.AppleAccountProviderPort> apple,
            org.springframework.beans.factory.ObjectProvider<com.pinpop.auth.infrastructure.observability.WithdrawalObservationContext> contexts,
            org.springframework.beans.factory.ObjectProvider<com.pinpop.auth.application.port.out.observation.AuthObservationPort> observations) {
        return new AccountWithdrawalService(transactions, persistence, unlink, crypto, provider,
                new com.pinpop.auth.infrastructure.observability.ObservedApiAppleAccountPort(
                        apple.getIfAvailable(com.pinpop.auth.application.port.out.oauth.AppleAccountProviderPort::unavailable),
                        contexts::getIfAvailable, observations.getIfAvailable(() -> ignored -> { })), ignored -> { });
	}

    @Bean
    com.pinpop.auth.application.port.in.login.AppleRevocationReadiness appleRevocationReadiness(
            AccountWithdrawalUseCase withdrawal,
            org.springframework.beans.factory.ObjectProvider<com.pinpop.auth.bootstrap.login.AppleLoginSettings> settings,
            org.springframework.beans.factory.ObjectProvider<com.pinpop.auth.infrastructure.observability.JdbcAppleTokenReferenceReader> readers,
            org.springframework.beans.factory.ObjectProvider<com.pinpop.auth.application.port.out.oauth.AppleAccountProviderPort> provider) {
        return () -> {
            try {
                var configured = settings.getIfAvailable(); var reader = readers.getIfAvailable();
                return withdrawal != null && provider.getIfAvailable() != null && configured != null
                        && configured.credential() != null && reader != null && reader.read().unreadable() == 0;
            } catch (RuntimeException failure) { return false; }
        };
    }
}
