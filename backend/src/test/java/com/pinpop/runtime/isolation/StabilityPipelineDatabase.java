package com.pinpop.runtime.isolation;

import com.pinpop.placeenrichment.application.port.out.*;
import com.pinpop.placeenrichment.application.port.out.persistence.*;
import com.pinpop.placeenrichment.application.service.scheduling.ScheduleSharedEnrichmentService;
import com.pinpop.placeenrichment.application.service.query.ReadSharedEnrichmentJobOutcomesService;
import com.pinpop.placeenrichment.domain.persistence.*;
import com.pinpop.placeenrichment.infrastructure.persistence.*;
import com.pinpop.placeidentity.application.port.in.*;
import com.pinpop.placeresolution.application.service.NeutralPlaceAccessService;
import com.pinpop.placeresolution.infrastructure.neutral.JdbcNeutralPlaceAuthorityStore;
import com.pinpop.savedplacecard.application.port.out.neutral.NeutralPlaceTransactions;
import com.pinpop.savedplacecard.application.service.enrichmentintent.EnrichmentIntentService;
import com.pinpop.savedplacecard.infrastructure.enrichmentintent.JdbcEnrichmentIntentStore;
import com.pinpop.savedplacecard.infrastructure.neutral.JdbcNeutralPlacePersistenceStore;
import com.zaxxer.hikari.*;
import java.math.BigDecimal;
import java.security.MessageDigest;
import java.time.*;
import java.util.*;
import java.util.concurrent.ConcurrentHashMap;
import java.util.function.Supplier;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.jdbc.datasource.DriverManagerDataSource;
import org.springframework.jdbc.support.JdbcTransactionManager;
import org.springframework.transaction.support.TransactionTemplate;
import tools.jackson.databind.json.JsonMapper;

/** Fresh, locally migrated V54 only. The launcher owns this isolated loopback namespace. */
final class StabilityPipelineDatabase implements AutoCloseable {
    static final JsonMapper JSON=JsonMapper.builder().build();
    final HikariDataSource pool;
    final JdbcClient jdbc,admin;
    final JdbcTemplate template;
    final JdbcTransactionManager manager;
    final TransactionTemplate transactions,adminTransactions;
    final JdbcSharedEnrichmentStore store;
    final JdbcEnrichmentIntentStore intents;
    final NeutralPlaceAccessService access;
    final UUID epoch;
    final Map<UUID,NaverPublicPlaceIdentity.Tuple> identities=new ConcurrentHashMap<>();
    final List<SharedEnrichmentSourceProfile> profiles;
    final SharedEnrichmentConfiguration config;
    final ReadSharedPlaceInputUseCase inputs;
    final NeutralEnrichmentTransactions tx;
    final EnrichmentIntentService intentService;

    StabilityPipelineDatabase() {
        var settings=new HikariConfig();
        settings.setJdbcUrl("jdbc:postgresql://127.0.0.1:5432/pinpop");
        settings.setUsername("pinpop_auth_runtime");settings.setPassword("stability-local-runtime");
        settings.setMaximumPoolSize(5);settings.setMinimumIdle(0);settings.setConnectionTimeout(500);
        pool=new HikariDataSource(settings);jdbc=JdbcClient.create(pool);template=new JdbcTemplate(pool);
        manager=new JdbcTransactionManager(pool);transactions=new TransactionTemplate(manager);
        var administration=new DriverManagerDataSource("jdbc:postgresql://127.0.0.1:5432/pinpop","pinpop_migrator","stability-local-admin");
        admin=JdbcClient.create(administration);adminTransactions=new TransactionTemplate(new JdbcTransactionManager(administration));
        if(admin.sql("SELECT max(version::integer) FROM public.flyway_schema_history WHERE success").query(Integer.class).single()!=54)
            throw new AssertionError("fresh migrated V54 required");
        admin.sql("UPDATE pinpop.place_runtime_state SET producer_enabled=true WHERE singleton").update();
        epoch=admin.sql("SELECT epoch FROM pinpop.place_runtime_state WHERE singleton").query(UUID.class).single();
        access=new NeutralPlaceAccessService(new JdbcNeutralPlaceAuthorityStore(template),()->true,Clock.systemUTC());
        store=new JdbcSharedEnrichmentStore(jdbc);intents=new JdbcEnrichmentIntentStore(jdbc);
        var grant=new SharedEnrichmentSourceProfile.Grant(SharedEnrichmentSourceProfile.Use.ENABLED,true,null,
                new SharedEnrichmentSourceProfile.Retention(SharedEnrichmentSourceProfile.Mode.NONE,null,null));
        var stopped=new SharedEnrichmentSourceProfile.Grant(SharedEnrichmentSourceProfile.Use.STOPPED,false,null,null);
        profiles=List.of(new SharedEnrichmentSourceProfile(EnrichmentSourceProfile.Source.NAVER_PUBLIC_HTML,grant,grant),
                new SharedEnrichmentSourceProfile(EnrichmentSourceProfile.Source.TAVILY_WEB,stopped,stopped));
        var policy=new SharedUsePolicy(new SharedEnrichmentSourceProfile.Grant(SharedEnrichmentSourceProfile.Use.ENABLED,false,null,
                new SharedEnrichmentSourceProfile.Retention(SharedEnrichmentSourceProfile.Mode.NONE,null,null)),profiles);
        adminTransactions.executeWithoutResult(status->{var state=new JdbcSharedUsePolicyState(admin);state.prepare(0,policy);state.activate(0,policy.digest());});
        var costs=new EnumMap<NeutralEnrichmentCall.Operation,BigDecimal>(NeutralEnrichmentCall.Operation.class);
        for(var operation:NeutralEnrichmentCall.Operation.values())if(operation.paid())costs.put(operation,new BigDecimal("0.01"));
        var budget=new NeutralEnrichmentBudget("budget.v1","synthetic-stability",Instant.parse("2090-01-01T00:00:00Z"),
                new BigDecimal("0.5"),costs,"gemini-3.5-flash-lite",8192,"MINIMAL");
        config=new SharedEnrichmentConfiguration(){
            public boolean queryEnabled(){return true;}public boolean admissionEnabled(){return true;}
            public boolean deferredAdmissionEnabled(){return true;}public boolean workerEnabled(){return true;}
            public boolean imageCollectionEnabled(){return true;}
            public List<SharedEnrichmentSourceProfile> profiles(){return profiles;}
            public Optional<NeutralEnrichmentBudget> budget(){return Optional.of(budget);}
        };
        inputs=new ReadSharedPlaceInputUseCase(){
            public Optional<Input> cold(UUID expected,UUID place){
                var value=identities.get(place);if(!epoch.equals(expected)||value==null)return Optional.empty();
                return Optional.of(new Input(place,value.digest(),value.title(),value.fullAddress(),"ROAD",
                        NaverServicePolicy.bind(NeutralPlaceContracts.Source.NAVER_LOCAL,List.of("name","roadAddress")),
                        new QueryRights("e".repeat(64),store.now(),null,null)));
            }
            public boolean current(UUID expected,Input input){return epoch.equals(expected)&&input!=null&&input.permitted()&&identities.containsKey(input.publicPlaceId());}
        };
        tx=new NeutralEnrichmentTransactions(){public <T>T read(Supplier<T> action){return transactions.execute(s->action.get());}public <T>T write(Supplier<T> action){return transactions.execute(s->action.get());}};
        var bounded=new NeutralPlaceTransactions(){
            public <T>T read(long deadline,Supplier<T> action){return run(deadline,action);}
            public <T>T write(long deadline,Supplier<T> action){return run(deadline,action);}
            private <T>T run(long deadline,Supplier<T> action){
                var transaction=new TransactionTemplate(manager);transaction.setTimeout(2);
                return transaction.execute(status->{
                    long millis=Math.min(2000,(deadline-System.nanoTime())/1_000_000);
                    if(millis<=0)throw new IllegalStateException("fixture DB deadline");
                    jdbc.sql("SELECT set_config('statement_timeout',:t,true),set_config('lock_timeout',:t,true)").param("t",millis+"ms").query().singleRow();
                    T value=action.get();if(System.nanoTime()>=deadline)throw new IllegalStateException("fixture DB deadline");return value;
                });
            }
        };
        var scheduler=new ScheduleSharedEnrichmentService(store,config,inputs,new JdbcNeutralEnrichmentAdmission(jdbc));
        intentService=new EnrichmentIntentService(intents,new JdbcNeutralPlacePersistenceStore(jdbc),bounded,access,scheduler,
                new ReadSharedEnrichmentJobOutcomesService(store),()->true,()->true,()->true,System::nanoTime,()->0,
                com.pinpop.savedplacecard.application.port.out.enrichmentintent.EnrichmentIntentTelemetry.noop()).withDeferredProduction(()->true);
        heartbeat();
    }

    UUID owner(){UUID owner=UUID.randomUUID();admin.sql("INSERT INTO pinpop.auth_users(id,status,created_at,updated_at) VALUES(:id,'ACTIVE',clock_timestamp(),clock_timestamp())").param("id",owner).update();return owner;}
    record Saved(UUID owner,UUID card,UUID place){}
    Saved save(UUID owner,int index)throws Exception{
        var identity=NaverPublicPlaceIdentity.fromProjection("자원검증카페 "+index+" "+UUID.randomUUID(),"서울특별시 강남구 합성로 34",null);
        UUID place=identity.publicId().value();identities.put(place,identity);
        UUID rights=UUID.randomUUID(),observation=UUID.randomUUID(),binding=UUID.randomUUID(),card=UUID.randomUUID(),source=UUID.randomUUID();
        var right=NaverServicePolicy.bind(NeutralPlaceContracts.Source.NAVER_LOCAL,NaverServicePolicy.fields(NeutralPlaceContracts.Source.NAVER_LOCAL));
        byte[] bindings=JSON.writeValueAsBytes(List.of(new com.pinpop.savedplacecard.application.port.out.neutral.NeutralPlacePersistenceStore.Right(
                right.source().name(),right.rightsProfileId(),right.rightsProfileDigest(),right.effectiveFieldAllowlist(),right.validUntil(),right.retentionDeadline())));
        byte[] digest=MessageDigest.getInstance("SHA-256").digest(bindings);
        adminTransactions.executeWithoutResult(status->{
            admin.sql("INSERT INTO pinpop.naver_public_places(id,key_version,normalized_title,address_kind,normalized_full_address) VALUES(:id,:version,:name,'ROAD',:address)")
                    .param("id",place).param("version",NaverPublicPlaceIdentity.KEY_VERSION).param("name",identity.title()).param("address",identity.fullAddress()).update();
            admin.sql("INSERT INTO pinpop.place_observation_rights(id,owner_id,data_epoch,binding_digest,bindings,valid_until,retention_deadline,created_at) VALUES(:id,:owner,:epoch,:digest,cast(:bindings as jsonb),:until,:retain,clock_timestamp())")
                    .param("id",rights).param("owner",owner).param("epoch",epoch).param("digest",digest).param("bindings",new String(bindings,java.nio.charset.StandardCharsets.UTF_8))
                    .param("until",right.validUntil().atOffset(ZoneOffset.UTC)).param("retain",right.retentionDeadline().atOffset(ZoneOffset.UTC)).update();
            admin.sql("INSERT INTO pinpop.place_identities(id,owner_id,data_epoch,status,current_observation_id,created_at,updated_at,public_place_id) VALUES(:id,:owner,:epoch,'CONFIRMED',:obs,clock_timestamp(),clock_timestamp(),:public)")
                    .param("id",binding).param("owner",owner).param("epoch",epoch).param("obs",observation).param("public",place).update();
            admin.sql("""
                INSERT INTO pinpop.place_observations(id,owner_id,data_epoch,place_id,rights_id,evidence_kind,observation_digest,observed_at,name,road_address,library_category,category_policy_version,created_at,identity_scheme)
                VALUES(:id,:owner,:epoch,:binding,:rights,'NAVER_LOCAL',decode(repeat('ac',32),'hex'),date_trunc('second',clock_timestamp()),:name,:address,'FOOD','saved-place-library-category.v2',clock_timestamp(),'NAVER_LOCAL_PUBLIC_V1')
                """).param("id",observation).param("owner",owner).param("epoch",epoch).param("binding",binding).param("rights",rights).param("name",identity.title()).param("address",identity.fullAddress()).update();
            admin.sql("INSERT INTO pinpop.user_sources(id,user_id,platform,normalized_url,resolved_content_type) VALUES(:id,:owner,'INSTAGRAM',:url,'POST')")
                    .param("id",source).param("owner",owner).param("url","https://www.instagram.com/p/Stability"+index+"/").update();
            admin.sql("""
                INSERT INTO pinpop.user_place_cards(id,user_id,storage_state,representative_source_id,saved_at,last_saved_at,updated_at,revision,place_origin,data_epoch,neutral_place_id,neutral_observation_id,neutral_rights_id)
                VALUES(:id,:owner,'ACTIVE',:source,clock_timestamp(),clock_timestamp(),clock_timestamp(),1,'NAVER',:epoch,:binding,:obs,:rights)
                """).param("id",card).param("owner",owner).param("source",source).param("epoch",epoch).param("binding",binding).param("obs",observation).param("rights",rights).update();
            admin.sql("""
                INSERT INTO pinpop.user_place_card_sources(card_id,source_id,user_id,place_origin,linked_at,data_epoch,neutral_place_id,neutral_observation_id,neutral_rights_id,ai_annotation)
                VALUES(:card,:source,:owner,'NAVER',clock_timestamp(),:epoch,:binding,:obs,:rights,'{"schemaVersion":"saved-place-card-source-annotation.neutral.v1","origin":"USER_SELECTED"}')
                """).param("card",card).param("source",source).param("owner",owner).param("epoch",epoch).param("binding",binding).param("obs",observation).param("rights",rights).update();
        });
        tx.write(()->{intents.lockOwner(owner);intentService.recordSaved(owner,epoch,card,place,"a".repeat(64),NaverServicePolicy.cap(right,Instant.MAX));return true;});
        return new Saved(owner,card,place);
    }
    void heartbeat(){
        admin.sql("INSERT INTO pinpop.shared_place_enrichment_cleanup(id,image_id,object_key,due_at,supervised_at,cleaned_at) VALUES('00000000-0000-4000-8000-000000000001',null,null,'2000-01-01Z',clock_timestamp(),clock_timestamp()) ON CONFLICT DO NOTHING").update();
        admin.sql("UPDATE pinpop.shared_place_enrichment_cleanup SET worker_admission_ready=true,photo_worker_ready=true,supervised_at=clock_timestamp(),cleaned_at=clock_timestamp() WHERE image_id IS NULL").update();
    }
    long scalar(String sql){return admin.sql(sql).query(Long.class).single();}
    @Override public void close(){pool.close();}
}
