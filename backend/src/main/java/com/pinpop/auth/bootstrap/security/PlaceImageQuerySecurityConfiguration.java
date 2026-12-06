package com.pinpop.auth.bootstrap.security;

import com.pinpop.auth.api.security.AuthCookieWriter;
import com.pinpop.auth.api.security.AuthProblemWriter;
import com.pinpop.auth.api.security.AuthRequestSecurity;
import com.pinpop.auth.api.security.AuthSecurityCookies;
import com.pinpop.auth.application.port.in.session.AuthSessionException.Code;
import com.pinpop.auth.application.port.in.session.ResolveSessionUseCase;
import com.pinpop.runtime.bootstrap.ApiRuntime;
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.boot.autoconfigure.condition.ConditionalOnWebApplication;
import org.springframework.context.annotation.Bean;
import org.springframework.core.annotation.Order;
import org.springframework.security.config.annotation.web.builders.HttpSecurity;
import org.springframework.security.config.annotation.web.configurers.AbstractHttpConfigurer;
import org.springframework.security.config.http.SessionCreationPolicy;
import org.springframework.security.web.SecurityFilterChain;
import org.springframework.security.web.authentication.AnonymousAuthenticationFilter;

/** A disjoint exact POST matcher; the existing authentication policy is unchanged. */
@ApiRuntime
@ConditionalOnWebApplication(type = ConditionalOnWebApplication.Type.SERVLET)
public class PlaceImageQuerySecurityConfiguration {
    static final String PATH = "/api/v2/saved-place-card-images/query";
    static boolean matches(jakarta.servlet.http.HttpServletRequest request){
        String path=request.getRequestURI();
        String uuid="[0-9a-f]{8}-[0-9a-f]{4}-[0-9a-f]{4}-[0-9a-f]{4}-[0-9a-f]{12}";
        return "POST".equals(request.getMethod())&&(PATH.equals(path)||"/api/v2/saved-place-card-enrichment/query".equals(path)||
            path.matches("/api/v2/saved-place-cards/"+uuid+"/enrichment-refresh")) ||
            "GET".equals(request.getMethod())&&path.matches("/api/v2/saved-place-cards/"+uuid+"/enrichment/images/"+uuid);
    }
    @Bean @Order(0)
    SecurityFilterChain placeImageQuerySecurityFilterChain(HttpSecurity http,
            AuthRuntimeSettings settings, ObjectProvider<ResolveSessionUseCase> resolvers,
            AuthSecurityCookies cookies, AuthRequestSecurity requests,
            AuthProblemWriter problems, AuthCookieWriter cookieWriter) throws Exception {
        http.securityMatcher(PlaceImageQuerySecurityConfiguration::matches)
                .csrf(AbstractHttpConfigurer::disable).cors(AbstractHttpConfigurer::disable)
                .httpBasic(AbstractHttpConfigurer::disable).formLogin(AbstractHttpConfigurer::disable)
                .logout(AbstractHttpConfigurer::disable).requestCache(cache -> cache.disable())
                .sessionManagement(session -> session.sessionCreationPolicy(SessionCreationPolicy.STATELESS))
                .authorizeHttpRequests(authorize -> authorize.anyRequest().authenticated())
                .exceptionHandling(exceptions -> exceptions
                        .authenticationEntryPoint((request, response, failure) -> problems.write(request, response, Code.AUTH_ACCESS_MISSING))
                        .accessDeniedHandler((request, response, failure) -> problems.write(request, response, Code.AUTH_FORBIDDEN)))
                .addFilterBefore(new PlaceImageQueryAuthenticationFilter(settings, resolvers, cookies, requests,
                        problems, cookieWriter), AnonymousAuthenticationFilter.class);
        return http.build();
    }
}
