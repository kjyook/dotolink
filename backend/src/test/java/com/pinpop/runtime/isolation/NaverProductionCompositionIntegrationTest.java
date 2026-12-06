package com.pinpop.runtime.isolation;
import static org.assertj.core.api.Assertions.*;
import java.util.*;
import javax.sql.DataSource;
import com.pinpop.PinpopBackendApplication;
import com.pinpop.auth.bootstrap.database.AuthSchemaRequirement;
import com.pinpop.placeidentity.bootstrap.DisposableNaverDatabase;
import com.pinpop.placeidentity.bootstrap.PlaceIdentitySchemaRequirement;
import org.junit.jupiter.api.Test;
import org.springframework.boot.WebApplicationType;
import org.springframework.boot.builder.SpringApplicationBuilder;
import org.springframework.boot.health.contributor.*;
import org.springframework.context.ConfigurableApplicationContext;
/** Production composition; only disposable DB credentials and default-off Worker Rabbit are synthetic. */
class NaverProductionCompositionIntegrationTest {
    @Test void currentFreshAndUpgradedV30UseTheActualApiPoolAndWorkerKeepsItsDefaultOffBoundary()throws Exception {
        for(boolean upgrade:List.of(false,true))try(var db=new DisposableNaverDatabase();var endpoint=new LoopbackDatabaseEndpoint(db.postgres.getHost(),db.postgres.getMappedPort(5432))) {
            if(upgrade){db.migrate(29);db.provision();}db.migrate(30);db.provision();
            var properties=new LinkedHashMap<String,String>();properties.put("server.port","0");properties.put("spring.main.banner-mode","off");properties.put("logging.level.root","ERROR");properties.put("pinpop.auth.enabled","true");properties.put("pinpop.auth.serving-enabled","true");properties.put("pinpop.auth.db.jdbc-url",endpoint.jdbcUrl());properties.put("pinpop.auth.db.username","pinpop_auth_runtime");properties.put("pinpop.auth.db.password",((org.springframework.jdbc.datasource.DriverManagerDataSource)db.runtime).getPassword());properties.put("pinpop.saved-place-card.enabled","true");properties.put("PINPOP_PLACE_PROFILE","NAVER_V1");properties.put("pinpop.saved-place-visit.enabled","true");properties.put("pinpop.saved-place-courses.enabled","true");properties.put("PINPOP_WEB_PUBLIC_ORIGIN","http://127.0.0.1:18080");properties.put("PINPOP_AUTH_TERMS_VERSION","terms-v1");properties.put("PINPOP_AUTH_PRIVACY_VERSION","privacy-v1");properties.put("PINPOP_KAKAO_LOGIN_ADMIN_KEY","synthetic-test-admin");
            int marker=1;String key;
            for(String prefix:List.of("CREDENTIAL_DIGEST","BINDING_HMAC","LOGIN_ATTEMPT","PII","RETRY_ENVELOPE")){byte[] bytes=new byte[32];Arrays.fill(bytes,(byte)marker++);key=Base64.getUrlEncoder().withoutPadding().encodeToString(bytes);properties.put("PINPOP_AUTH_"+prefix+"_KEYS","test="+key);properties.put("PINPOP_AUTH_"+prefix+"_ACTIVE_KID","test");}byte[] subject=new byte[32];Arrays.fill(subject,(byte)99);properties.put("PINPOP_AUTH_SUBJECT_LOOKUP_KEY_V1",Base64.getUrlEncoder().withoutPadding().encodeToString(subject));
            var actualConnections=new org.springframework.jdbc.datasource.DriverManagerDataSource(properties.get("pinpop.auth.db.jdbc-url"),"pinpop_auth_runtime",properties.get("pinpop.auth.db.password"));
            assertThat(new com.pinpop.savedplacecard.bootstrap.database.visitv1.SavedPlaceVisitCatalogReadiness(org.springframework.jdbc.core.simple.JdbcClient.create(actualConnections)).isReady()).as("unwrapped production-equivalent visit connections").isTrue();
            try(var api=new SpringApplicationBuilder(PinpopBackendApplication.class,ReadinessDiagnostics.class).web(WebApplicationType.SERVLET).profiles("api","test").run(args(properties))) {
                assertThat(api.getBeansOfType(DataSource.class)).hasSize(1);assertThat(api.getBean("postgresqlAuthHealthIndicator",HealthIndicator.class).health().getStatus()).isEqualTo(Status.UP);assertThat(api.getBeansOfType(PlaceIdentitySchemaRequirement.class)).hasSize(1);assertThat(api.containsBean("savedPlaceCourseUseCase")).isTrue();
                var legacy=api.getBean(com.pinpop.savedplacecard.application.port.in.SavePlaceCardBatchUseCase.class);var writes=(java.util.function.BooleanSupplier)org.springframework.test.util.ReflectionTestUtils.getField(legacy,"legacyProviderWrites");assertThat(writes.getAsBoolean()).isFalse();
                assertThat(api.getBean(com.pinpop.placeresolution.bootstrap.NaverPlaceProperties.class).isEnabled()).isFalse();
            }
            try(var worker=new SpringApplicationBuilder(PinpopBackendApplication.class,WorkerRuntimeIsolationTest.RabbitStubConfiguration.class).web(WebApplicationType.SERVLET).profiles("worker","test").run("--server.port=0","--logging.level.root=ERROR","--spring.main.banner-mode=off","--PINPOP_RABBITMQ_PASSWORD=__synthetic_test__")) {
                assertThat(worker.getBeansOfType(DataSource.class)).isEmpty();assertThat(worker.getBeansOfType(PlaceIdentitySchemaRequirement.class)).hasSize(1);
                // Probe the Worker's actual contributed inventory using the fixture connection; no runtime pool is added.
                var requirements=List.copyOf(worker.getBeansOfType(AuthSchemaRequirement.class).values());assertThat(health(db.runtime,requirements).getStatus()).isEqualTo(Status.UP);
            }
        }
    }
    /** Keep the owned plaintext fixture on loopback while exercising the unchanged production pool/TLS policy. */
    private static final class LoopbackDatabaseEndpoint implements AutoCloseable {
        private final java.net.ServerSocket listener=new java.net.ServerSocket(0,16,java.net.InetAddress.getByName("127.0.0.1"));
        private final java.util.concurrent.ExecutorService tasks=java.util.concurrent.Executors.newVirtualThreadPerTaskExecutor();
        private final Set<java.net.Socket> sockets=java.util.concurrent.ConcurrentHashMap.newKeySet();
        private volatile boolean closing;
        LoopbackDatabaseEndpoint(String host,int port)throws java.io.IOException {
            tasks.submit(()->{
                while(!closing) {
                    java.net.Socket client=null,server=null;
                    try {
                        client=listener.accept();
                        if(closing||sockets.size()>=32){client.close();continue;}
                        server=new java.net.Socket();sockets.add(client);sockets.add(server);
                        server.connect(new java.net.InetSocketAddress(host,port),5000);
                        if(closing){closePair(client,server);continue;}
                        var inbound=client;var upstream=server;
                        tasks.submit(()->copy(inbound,upstream));tasks.submit(()->copy(upstream,inbound));
                    } catch(java.io.IOException|java.util.concurrent.RejectedExecutionException error) {
                        closePair(client,server);
                        if(!closing)throw new IllegalStateException("owned PostgreSQL loopback forwarding failed",error);
                    }
                }
            });
        }
        String jdbcUrl(){return "jdbc:postgresql://127.0.0.1:"+listener.getLocalPort()+"/pinpop";}
        private void copy(java.net.Socket from,java.net.Socket to) {
            try {from.getInputStream().transferTo(to.getOutputStream());}
            catch(java.io.IOException closedConnection){/* PostgreSQL or the pool may close either half. */}
            finally {closePair(from,to);}
        }
        private void closePair(java.net.Socket first,java.net.Socket second) {
            for(var socket:new java.net.Socket[]{first,second})if(socket!=null){try{socket.close();}catch(java.io.IOException ignored){}sockets.remove(socket);}
        }
        @Override public void close()throws Exception {
            closing=true;listener.close();for(var socket:sockets.toArray(java.net.Socket[]::new))closePair(socket,null);
            tasks.shutdownNow();assertThat(tasks.awaitTermination(6,java.util.concurrent.TimeUnit.SECONDS)).isTrue();
            assertThat(sockets).isEmpty();
        }
    }
    @org.springframework.boot.test.context.TestConfiguration(proxyBeanMethods=false)
    static class ReadinessDiagnostics {
        @org.springframework.context.annotation.Bean static org.springframework.beans.factory.config.BeanPostProcessor diagnoseReadiness(){return new org.springframework.beans.factory.config.BeanPostProcessor(){
            @Override public Object postProcessAfterInitialization(Object bean,String name){if(name.equals("postgresqlAuthHealthIndicator")){var result=((HealthIndicator)bean).health();assertThat(result.getStatus()).as("actual production health: %s",result.getDetails()).isEqualTo(Status.UP);}return bean;}
        };}
    }
    static String[] args(Map<String,String> properties){return properties.entrySet().stream().map(e->"--"+e.getKey()+"="+e.getValue()).toArray(String[]::new);}
    static Health health(DataSource source,List<AuthSchemaRequirement> requirements)throws Exception {var type=Class.forName("com.pinpop.auth.bootstrap.database.PostgresqlAuthHealthIndicator");var ctor=type.getDeclaredConstructor(DataSource.class,List.class);ctor.setAccessible(true);var value=ctor.newInstance(source,requirements);var method=type.getDeclaredMethod("health");method.setAccessible(true);return (Health)method.invoke(value);}
}
