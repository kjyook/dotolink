package com.pinpop.extractionjob.bootstrap;

import com.pinpop.extractionjob.api.NativeShareGrantAuthenticationFilter;
import com.pinpop.extractionjob.application.port.in.NativeExtractionAccessUseCase;
import com.pinpop.runtime.bootstrap.ApiRuntime;
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.boot.autoconfigure.condition.ConditionalOnWebApplication;
import org.springframework.context.annotation.Bean;
import org.springframework.core.annotation.Order;
import org.springframework.security.config.annotation.web.builders.HttpSecurity;
import org.springframework.security.config.annotation.web.configurers.AbstractHttpConfigurer;
import org.springframework.security.config.http.SessionCreationPolicy;
import org.springframework.security.web.SecurityFilterChain;
import org.springframework.security.web.authentication.AnonymousAuthenticationFilter;

@ApiRuntime
@ConditionalOnWebApplication(type = ConditionalOnWebApplication.Type.SERVLET)
public class NativeShareIngressSecurityConfiguration {

	@Bean
	@Order(1)
	SecurityFilterChain nativeShareIngressSecurityFilterChain(HttpSecurity http,
			ObjectProvider<NativeExtractionAccessUseCase> access) throws Exception {
		NativeShareGrantAuthenticationFilter filter =
				new NativeShareGrantAuthenticationFilter(access);
		http.securityMatcher(request -> "POST".equals(request.getMethod())
				&& java.util.Set.of("/api/v1/native-share-ingestions", "/api/v2/native-share-ingestions", "/api/v3/native-share-ingestions").contains(request.getRequestURI()))
				.csrf(AbstractHttpConfigurer::disable).cors(AbstractHttpConfigurer::disable)
				.httpBasic(AbstractHttpConfigurer::disable).formLogin(AbstractHttpConfigurer::disable)
				.logout(AbstractHttpConfigurer::disable).requestCache(cache -> cache.disable())
				.sessionManagement(session -> session.sessionCreationPolicy(SessionCreationPolicy.STATELESS))
				.authorizeHttpRequests(authorize -> authorize.anyRequest().permitAll())
				.addFilterBefore(filter, AnonymousAuthenticationFilter.class);
		return http.build();
	}
}
