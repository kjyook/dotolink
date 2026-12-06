package com.pinpop.runtime.isolation;

import static org.assertj.core.api.Assertions.assertThat;
import com.pinpop.PinpopBackendApplication;
import com.pinpop.placeidentity.bootstrap.DisposableNaverDatabase;
import com.pinpop.placeresolution.bootstrap.NaverPlaceProperties;
import com.pinpop.savedplacecard.bootstrap.database.libraryux.SavedPlaceLibraryV9CatalogReadiness;
import java.util.Base64;
import java.util.LinkedHashMap;
import java.util.Map;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;
import org.springframework.boot.WebApplicationType;
import org.springframework.boot.builder.SpringApplicationBuilder;
import org.springframework.boot.health.contributor.HealthIndicator;
import org.springframework.boot.health.contributor.Status;

/** Full API composition with fresh/upgrade V32, Library UX and Visit on; every external provider stays off. */
class NaverApiRuntimeBootIntegrationTest {
    @ParameterizedTest @ValueSource(booleans={false,true})
    void actualV32ApiStartsWithLibraryAndVisitEnabledAndNoLegacyProviderCredentials(boolean upgrade) throws Exception {
        try (var db = new DisposableNaverDatabase()) {
            if (upgrade) db.migrate(31);
            db.migrate(32); db.provision();
            var values = new LinkedHashMap<String,String>();
            values.put("server.port", "0");
            values.put("PINPOP_PLACE_PROFILE", "NAVER_V1");
            values.put("pinpop.auth.enabled", "true");
            values.put("pinpop.auth.serving-enabled", "true");
            values.put("pinpop.auth.db.jdbc-url", "jdbc:postgresql://127.0.0.1:"+db.postgres.getMappedPort(5432)+"/pinpop");
            var runtime = (org.springframework.jdbc.datasource.DriverManagerDataSource) db.runtime;
            values.put("pinpop.auth.db.username", runtime.getUsername());
            values.put("pinpop.auth.db.password", runtime.getPassword());
            for (String capability : new String[] {"saved-place-card", "saved-place-card-query", "saved-place-card-detail-v2",
                    "saved-place-card-library-v2", "saved-place-library-ux", "saved-place-visit"}) values.put("pinpop."+capability+".enabled", "true");
            values.put("PINPOP_WEB_PUBLIC_ORIGIN", "http://127.0.0.1:18080");
            values.put("PINPOP_AUTH_TERMS_VERSION", "terms-fixture");
            values.put("PINPOP_AUTH_PRIVACY_VERSION", "privacy-fixture");
            values.put("PINPOP_KAKAO_LOGIN_ADMIN_KEY", "fixture-admin");
            String[][] keys = {{"CREDENTIAL_DIGEST","credential"},{"BINDING_HMAC","binding"},{"LOGIN_ATTEMPT","attempt"},{"PII","pii"},{"RETRY_ENVELOPE","retry"}};
            for (int i=0;i<keys.length;i++) {
                values.put("PINPOP_AUTH_"+keys[i][0]+"_KEYS", keys[i][1]+"="+key(i+1));
                values.put("PINPOP_AUTH_"+keys[i][0]+"_ACTIVE_KID", keys[i][1]);
            }
            values.put("PINPOP_AUTH_SUBJECT_LOOKUP_KEY_V1", key(8));
            values.put("pinpop.saved-place-card-query.cursor.keys", "cursor="+key(9));
            values.put("pinpop.saved-place-card-query.cursor.active-kid", "cursor");
            values.put("pinpop.placeresolution.save-proof.keys", "proof="+key(10));
            values.put("pinpop.placeresolution.save-proof.active-kid", "proof");
            values.put("pinpop.placeresolution.naver.enabled", "false");
            values.put("pinpop.paid-extraction.enabled", "false");
            values.put("pinpop.extraction.providers-enabled", "false");
            values.put("pinpop.extraction.apify.enabled", "false");
            values.put("pinpop.modelinference.enabled", "false");
            values.put("pinpop.placeresolution.kakao.enabled", "false");
            values.put("pinpop.place-enrichment.scheduling-enabled", "false");
            try (var context = new SpringApplicationBuilder(PinpopBackendApplication.class)
                    .web(WebApplicationType.SERVLET).profiles("api","test")
                    .run(values.entrySet().stream().map(e -> "--"+e.getKey()+"="+e.getValue()).toArray(String[]::new))) {
                assertThat(context.getBean("postgresqlAuthHealthIndicator", HealthIndicator.class).health().getStatus()).isEqualTo(Status.UP);
                assertThat(context.getBean(SavedPlaceLibraryV9CatalogReadiness.class).isReady()).isTrue();
                assertThat(context.containsBean("savedPlaceVisitMutationUseCases")).isTrue();
                assertThat(context.getBean(NaverPlaceProperties.class).isEnabled()).isFalse();
                assertThat(context.getBeansOfType(javax.sql.DataSource.class)).hasSize(1);
                assertThat(context.getEnvironment().getProperty("pinpop.placeresolution.kakao.rest-api-key", "")).isEmpty();
                assertThat(context.getEnvironment().getProperty("pinpop.placeresolution.naver.local-client-id", "")).isEmpty();
            }
        }
    }
    private static String key(int marker) { byte[] bytes=new byte[32]; java.util.Arrays.fill(bytes,(byte)marker); return Base64.getUrlEncoder().withoutPadding().encodeToString(bytes); }
}
