package com.pinpop.placeenrichment.live;

import com.pinpop.auth.application.port.in.session.*;
import com.pinpop.auth.application.port.out.persistence.AuthTransactionPort;
import com.pinpop.auth.application.service.session.*;
import com.pinpop.auth.infrastructure.crypto.JdkAuthCrypto;
import com.pinpop.auth.infrastructure.persistence.JdbcAuthPersistenceAdapter;
import com.pinpop.auth.bootstrap.security.*;
import com.pinpop.savedplacecard.application.port.in.query.ReadNeutralSavedPlaceUseCase;
import com.pinpop.savedplacecard.application.service.neutral.ReadNeutralSavedPlaceService;
import com.pinpop.savedplacecard.bootstrap.neutral.TransactionTemplateNeutralPlaceTransactions;
import com.pinpop.savedplacecard.infrastructure.neutral.JdbcNeutralPlacePersistenceStore;
import com.pinpop.savedplacecard.bootstrap.api.query.SavedPlaceCardQueryApiBootstrapConfiguration;
import com.pinpop.savedplacecard.bootstrap.query.imagesv1.PlaceImageBatchConfiguration;
import com.pinpop.placeimage.bootstrap.query.NeutralImageQueryConfiguration;
import com.pinpop.placeimage.application.port.in.ReadNeutralPlaceImagesUseCase;
import com.pinpop.placeenrichment.application.port.in.query.ReadNeutralEnrichmentUseCase;
import com.pinpop.placeenrichment.application.service.query.ReadNeutralEnrichmentService;
import com.pinpop.placeenrichment.application.port.out.NeutralEnrichmentConfigurationPort;
import com.pinpop.placeenrichment.application.port.out.persistence.NeutralEnrichmentTransactions;
import com.pinpop.placeenrichment.infrastructure.persistence.JdbcNeutralEnrichmentRepository;
import com.pinpop.placeenrichment.bootstrap.database.NeutralEnrichmentCatalogReadiness;
import com.pinpop.placeidentity.application.port.in.ReadNeutralEnrichmentInputUseCase;
import java.net.URI;
import java.security.SecureRandom;
import java.time.Clock;
import java.util.*;
import java.util.function.Supplier;
import org.springframework.boot.*;
import org.springframework.boot.autoconfigure.EnableAutoConfiguration;
import org.springframework.boot.jdbc.autoconfigure.DataSourceAutoConfiguration;
import org.springframework.boot.security.autoconfigure.UserDetailsServiceAutoConfiguration;
import org.springframework.boot.web.server.context.WebServerApplicationContext;
import org.springframework.context.ConfigurableApplicationContext;
import org.springframework.context.annotation.*;
import org.springframework.context.support.GenericApplicationContext;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.jdbc.support.JdbcTransactionManager;

/** Real Boot HTTP with production security chains and a production opaque native session. */
final class LiveOwnerApi implements AutoCloseable {
    @org.springframework.boot.test.context.TestConfiguration(proxyBeanMethods=false)
    @EnableAutoConfiguration(exclude={DataSourceAutoConfiguration.class, UserDetailsServiceAutoConfiguration.class})
    @Import({AuthSecurityBootstrapConfiguration.class, PlaceImageQuerySecurityConfiguration.class,
        SavedPlaceCardQueryApiBootstrapConfiguration.class, PlaceImageBatchConfiguration.class, NeutralImageQueryConfiguration.class})
    static class Api { }
    final ConfigurableApplicationContext context;
    final URI origin;
    private String ownerToken, otherToken;
    LiveOwnerApi(LiveStoredInputs stored, JdbcTransactionManager manager, ReadNeutralEnrichmentInputUseCase inputs,
            NeutralEnrichmentConfigurationPort settings, NeutralEnrichmentTransactions transactions, URI imageOrigin) {
        var db=stored.db;var persistence=new JdbcAuthPersistenceAdapter(db.jdbc);
        AuthTransactionPort authTx=new AuthTransactionPort() {
            public <T>T required(Supplier<T> work){return db.tx.execute(status->work.get());}
            public void required(Runnable work){db.tx.executeWithoutResult(status->work.run());}
        };
        var crypto=new JdkAuthCrypto(new JdkAuthCrypto.Configuration(keyring(),"local",keyring(),"local",key(),keyring(),"local",keyring(),"local",keyring(),"local"));
        var policy=new SessionPolicy("terms-v1","privacy-v1");
        var sessions=new SessionAccessService(authTx,persistence,persistence,crypto,policy);
        var issuer=new SessionIssuanceService(authTx,persistence,persistence,crypto);
        var lifecycle=new SessionLifecycleService(authTx,persistence,persistence,policy);
        ownerToken=issue(stored.owner,issuer,sessions,lifecycle);otherToken=issue(stored.otherOwner,issuer,sessions,lifecycle);
        var app=new SpringApplication(Api.class);app.setWebApplicationType(WebApplicationType.SERVLET);
        Map<String,Object> localSettings=Map.ofEntries(
            Map.entry("server.address","127.0.0.1"),Map.entry("server.port","0"),Map.entry("spring.main.banner-mode","off"),
            Map.entry("pinpop.auth.enabled","true"),Map.entry("pinpop.auth.serving-enabled","true"),Map.entry("PINPOP_NATIVE_AUTH_ENABLED","true"),
            Map.entry("PINPOP_WEB_PUBLIC_ORIGIN",imageOrigin.toString()),Map.entry("PINPOP_AUTH_TERMS_VERSION","terms-v1"),Map.entry("PINPOP_AUTH_PRIVACY_VERSION","privacy-v1"),
            Map.entry("pinpop.saved-place-card-detail-v2.enabled","true"),Map.entry("pinpop.place-images.query-enabled","true"),
            Map.entry("pinpop.place-images.public-origin",imageOrigin.toString()),Map.entry("logging.level.root","WARN"),
            Map.entry("logging.level.com.pinpop.placeenrichment.mapfirst.diagnostic","OFF"));
        app.setDefaultProperties(localSettings);
        app.addInitializers(application->{
            var c=(GenericApplicationContext)application;
            c.getEnvironment().getPropertySources().addFirst(new org.springframework.core.env.MapPropertySource("live-owned-local-settings",localSettings));
            c.registerBean("liveJdbc",JdbcClient.class,()->db.jdbc);c.registerBean("liveManager",JdbcTransactionManager.class,()->manager);
            c.registerBean("liveSessionAccess",ResolveSessionUseCase.class,()->sessions);
            c.registerBean("livePlaceAccess",com.pinpop.placeresolution.application.port.in.NeutralPlaceAccessUseCase.class,()->stored.access);
            c.registerBean("liveEnrichment",ReadNeutralEnrichmentUseCase.class,()->new ReadNeutralEnrichmentService(settings,
                ()->new NeutralEnrichmentCatalogReadiness(db.jdbc).queryReady(),new JdbcNeutralEnrichmentRepository(db.jdbc),inputs,transactions,
                c.getBean(ReadNeutralPlaceImagesUseCase.class),Clock.systemUTC()));
            c.registerBean("liveSavedPlaces",ReadNeutralSavedPlaceUseCase.class,()->new ReadNeutralSavedPlaceService(
                new TransactionTemplateNeutralPlaceTransactions(manager),new JdbcNeutralPlacePersistenceStore(db.jdbc),stored.access).withEnrichment(c.getBean(ReadNeutralEnrichmentUseCase.class)));
        });
        context=app.run();origin=URI.create("http://127.0.0.1:"+((WebServerApplicationContext)context).getWebServer().getPort());
    }
    private static String issue(UUID owner,SessionIssuanceService issuer,SessionAccessService access,SessionLifecycleService lifecycle) {
        var grant=issuer.issue(new IssueSessionUseCase.IssueSessionCommand(owner,IssueSessionUseCase.Channel.NATIVE,false));
        var principal=access.resolve(new ResolveSessionUseCase.ResolveAccessCommand(grant.accessToken(),ResolveSessionUseCase.CredentialSource.BEARER,false,null)).principal();
        lifecycle.accept(principal,"terms-v1","privacy-v1",true);lifecycle.confirm(principal);return grant.accessToken();
    }
    String ownerToken(){return ownerToken;}String otherToken(){return otherToken;}
    private static String key(){byte[] bytes=new byte[32];new SecureRandom().nextBytes(bytes);return Base64.getUrlEncoder().withoutPadding().encodeToString(bytes);}
    private static String keyring(){return "local="+key();}
    @Override public void close(){ownerToken=null;otherToken=null;context.close();}
}
