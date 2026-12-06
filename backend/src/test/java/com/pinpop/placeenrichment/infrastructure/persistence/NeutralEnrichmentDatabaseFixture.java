package com.pinpop.placeenrichment.infrastructure.persistence;

import java.nio.file.Path;
import java.time.*;
import java.util.*;
import java.math.BigDecimal;
import java.util.function.Supplier;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.jdbc.datasource.DriverManagerDataSource;
import org.springframework.jdbc.support.JdbcTransactionManager;
import org.springframework.transaction.support.TransactionTemplate;
import org.springframework.transaction.support.TransactionSynchronizationManager;
import org.testcontainers.postgresql.PostgreSQLContainer;
import org.testcontainers.utility.MountableFile;
import com.pinpop.placeenrichment.domain.persistence.*;
import com.pinpop.placeenrichment.domain.persistence.EnrichmentSourceProfile.*;
import com.pinpop.placeenrichment.domain.persistence.NeutralEnrichmentCall.Operation;
import com.pinpop.placeenrichment.application.port.out.persistence.NeutralEnrichmentSchedulingPort.*;
import com.pinpop.placeimage.infrastructure.persistence.JdbcNeutralImageRepository;

final class NeutralEnrichmentDatabaseFixture implements AutoCloseable {
    final PostgreSQLContainer postgres;
    NeutralEnrichmentDatabaseFixture(){this(org.testcontainers.utility.DockerImageName.parse("postgres:18.4-trixie"));}
    NeutralEnrichmentDatabaseFixture(org.testcontainers.utility.DockerImageName image){
        postgres=new PostgreSQLContainer(image).withDatabaseName("pinpop").withUsername("pinpop_migrator").withPassword("neutral-v31-fixture-admin");
    }
    JdbcClient admin,runtime;TransactionTemplate adminTx,tx;JdbcNeutralEnrichmentRepository repository;JdbcNeutralImageRepository images;
    void start() throws Exception { start(31); }
    void start(int version) throws Exception {
        postgres.start();var ds=new DriverManagerDataSource(postgres.getJdbcUrl(),postgres.getUsername(),postgres.getPassword());
        admin=JdbcClient.create(ds);adminTx=new TransactionTemplate(new JdbcTransactionManager(ds));
        flyway(version,"migrate");
        provision();var rd=new DriverManagerDataSource(postgres.getJdbcUrl(),"pinpop_auth_runtime","neutral-v31-fixture-runtime");
        runtime=JdbcClient.create(rd);tx=new TransactionTemplate(new JdbcTransactionManager(rd));repository=new JdbcNeutralEnrichmentRepository(runtime);images=new JdbcNeutralImageRepository(runtime,TransactionSynchronizationManager::isActualTransactionActive);
    }
    void flyway(int version,String command) {
        if(!Set.of(29,30,31,32,33,34,35,36,37,38,39,40,41,44,45,46,47,48,49,50,51,61,62).contains(version)||!Set.of("migrate","validate").contains(command))throw new IllegalArgumentException("fixture command");
        try(var flyway=new org.testcontainers.containers.GenericContainer<>("flyway/flyway:13.0.0")
            .withNetworkMode("container:"+postgres.getContainerId())
            .withCopyFileToContainer(MountableFile.forHostPath(Path.of("..","infra","postgresql","sql").toAbsolutePath()),"/flyway/sql")
            .withCommand("-url=jdbc:postgresql://localhost:5432/pinpop","-user=pinpop_migrator","-password=neutral-v31-fixture-admin",
                "-outOfOrder=false","-cleanDisabled=true","-target="+version,command)
            .withStartupCheckStrategy(new org.testcontainers.containers.startupcheck.OneShotStartupCheckStrategy().withTimeout(Duration.ofSeconds(90)))){flyway.start();}
    }
    void provision() throws Exception {
        postgres.copyFileToContainer(MountableFile.forHostPath(Path.of("..","infra","postgresql","runtime","provision-auth-runtime.sql").toAbsolutePath()),"/tmp/provision.sql");
        var result=postgres.execInContainer("sh","-c","PINPOP_AUTH_DB_PASSWORD=neutral-v31-fixture-runtime psql -X -v ON_ERROR_STOP=1 -U pinpop_migrator -d pinpop -f /tmp/provision.sql");
        if(result.getExitCode()!=0)throw new AssertionError("runtime provision failed: "+result.getStderr());
    }
    <T>T inTx(Supplier<T> action){return tx.execute(s->action.get());}
    record Seed(NeutralEnrichmentScope scope,UUID observation,UUID rights,UUID card){}
    Seed seed(){return seed(UUID.randomUUID());}
    Seed seed(UUID epoch){return seed(epoch,UUID.randomUUID());}
    Seed seed(UUID epoch,UUID owner){
        var scope=new NeutralEnrichmentScope(owner,epoch,UUID.randomUUID());UUID observation=UUID.randomUUID(),rights=UUID.randomUUID(),card=UUID.randomUUID(),source=UUID.randomUUID();
        adminTx.executeWithoutResult(s->{
            admin.sql("insert into pinpop.auth_users(id,status,created_at,updated_at) values(:id,'ACTIVE',clock_timestamp(),clock_timestamp()) ON CONFLICT DO NOTHING").param("id",scope.ownerId()).update();
            admin.sql("""
                insert into pinpop.place_observation_rights(id,owner_id,data_epoch,binding_digest,bindings,valid_until,retention_deadline,created_at)
                values(:id,:owner,:epoch,decode(repeat('ab',32),'hex'),
                  '[{"source":"NAVER_LOCAL","rightsProfileId":"synthetic-v31","rightsProfileDigest":"aaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaa","effectiveFieldAllowlist":["name","roadAddress"],"validUntil":"2100-01-01T00:00:00Z","retentionDeadline":"2100-01-01T00:00:00Z"}]',
                  '2100-01-01Z','2100-01-01Z','2026-01-01Z')
                """).param("id",rights).param("owner",scope.ownerId()).param("epoch",scope.dataEpoch()).update();
            admin.sql("insert into pinpop.place_identities(id,owner_id,data_epoch,status,current_observation_id,created_at,updated_at) values(:id,:owner,:epoch,'CONFIRMED',:obs,clock_timestamp(),clock_timestamp())")
                .param("id",scope.ownerBindingId()).param("owner",scope.ownerId()).param("epoch",scope.dataEpoch()).param("obs",observation).update();
            observation(scope,rights,observation,"합성 식당");
            admin.sql("insert into pinpop.user_sources(id,user_id,platform,normalized_url,resolved_content_type) values(:id,:owner,'INSTAGRAM','https://www.instagram.com/p/synthetic-v31-'||CAST(:id AS text)||'/','POST')")
                .param("id",source).param("owner",scope.ownerId()).update();
            admin.sql("""
                insert into pinpop.user_place_cards(id,user_id,storage_state,representative_source_id,saved_at,last_saved_at,updated_at,revision,place_origin,data_epoch,neutral_place_id,neutral_observation_id,neutral_rights_id)
                values(:id,:owner,'ACTIVE',:source,clock_timestamp(),clock_timestamp(),clock_timestamp(),1,'NAVER',:epoch,:place,:obs,:rights)
                """).param("id",card).param("owner",scope.ownerId()).param("source",source).param("epoch",scope.dataEpoch()).param("place",scope.ownerBindingId()).param("obs",observation).param("rights",rights).update();
            admin.sql("""
                insert into pinpop.user_place_card_sources(card_id,source_id,user_id,linked_at,ai_annotation,place_origin,data_epoch,neutral_place_id,neutral_observation_id,neutral_rights_id)
                values(:card,:source,:owner,clock_timestamp(),'{"schemaVersion":"saved-place-card-source-annotation.neutral.v1","origin":"USER_SELECTED"}','NAVER',:epoch,:place,:obs,:rights)
                """).param("card",card).param("source",source).param("owner",scope.ownerId()).param("epoch",scope.dataEpoch()).param("place",scope.ownerBindingId()).param("obs",observation).param("rights",rights).update();
        });return new Seed(scope,observation,rights,card);
    }
    UUID adopt(Seed seed){UUID id=UUID.randomUUID();adminTx.executeWithoutResult(s->{observation(seed.scope(),seed.rights(),id,"합성 식당 새 관측");
        admin.sql("update pinpop.user_place_cards set neutral_observation_id=:id where id=:card").param("id",id).param("card",seed.card()).update();
        admin.sql("update pinpop.place_identities set current_observation_id=:id where id=:place").param("id",id).param("place",seed.scope().ownerBindingId()).update();});return id;}
    private void observation(NeutralEnrichmentScope s,UUID rights,UUID id,String name){admin.sql("""
        insert into pinpop.place_observations(id,owner_id,data_epoch,place_id,rights_id,evidence_kind,observation_digest,observed_at,name,road_address,library_category,category_policy_version,created_at)
        values(:id,:owner,:epoch,:place,:rights,'NAVER_LOCAL',decode(repeat('ac',32),'hex'),date_trunc('second',clock_timestamp()),:name,'서울특별시 강남구 합성로 31','FOOD','saved-place-library-category.v2',clock_timestamp())
        """).param("id",id).param("owner",s.ownerId()).param("epoch",s.dataEpoch()).param("place",s.ownerBindingId()).param("rights",rights).param("name",name).update();}
    static EnrichmentSourceProfile profile(Source source){return profile(source,Instant.parse("2090-01-01T00:00:00Z"));}
    static EnrichmentSourceProfile profile(Source source,Instant retention){return new EnrichmentSourceProfile(source,"synthetic-v31","fixture-account","fixture-app","synthetic-only","ab".repeat(32),
        Instant.parse("2026-01-01T00:00:00Z"),Instant.parse("2090-01-01T00:00:00Z"),retention,"operator-before-deadline",
        Arrays.stream(Capability.values()).filter(c->c!=Capability.RECOMMENDATION_PUBLIC_INPUT).sorted(Comparator.comparing(Enum::name)).toList(),
        List.of("address","businessHours","category","keywords","menus","name","parking","photoCandidates","prices"),
        source==Source.NAVER_PUBLIC_HTML?List.of("address","name"):List.of("address","missingFields","name","selectedUrls"),List.of("description","keywords"));}
    static EnrichmentSourceProfile recommendationProfile(Source source){
        var p=profile(source);var capabilities=new ArrayList<>(p.capabilities());capabilities.add(Capability.RECOMMENDATION_PUBLIC_INPUT);
        return new EnrichmentSourceProfile(p.source(),p.profileId(),p.accountBinding(),p.appBinding(),p.evidenceReference(),p.evidenceDigest(),p.validFrom(),p.validUntil(),p.retentionDeadline(),p.deletionObligation(),
            capabilities.stream().sorted(Comparator.comparing(Enum::name)).toList(),p.fieldAllowlist(),p.queryInputFieldAllowlist(),p.derivedOutputFieldAllowlist());
    }
    static NeutralEnrichmentBudget budget(BigDecimal maximum,BigDecimal perCall){
        var caps=new EnumMap<Operation,BigDecimal>(Operation.class);for(var op:Operation.values())if(op.paid())caps.put(op,perCall);
        return new NeutralEnrichmentBudget("budget.v1","synthetic-price-v31",Instant.parse("2090-01-01T00:00:00Z"),maximum,caps,"gemini-3.5-flash-lite",8192,"MINIMAL");}
    static NeutralEnrichmentPins pins(){return pins(List.of(profile(Source.NAVER_PUBLIC_HTML),profile(Source.TAVILY_WEB)),budget(new BigDecimal("0.5"),new BigDecimal("0.01")));}
    static NeutralEnrichmentPins pins(List<EnrichmentSourceProfile> profiles,NeutralEnrichmentBudget b){return new NeutralEnrichmentPins(NeutralEnrichmentResult.POLICY,NeutralEnrichmentPins.PARSER,NeutralEnrichmentPins.IMAGE,NeutralEnrichmentPins.DESCRIPTION,
        Instant.parse("2080-01-01T00:00:00Z"),profiles,b);}
    NeutralEnrichmentJob schedule(Seed seed){return inTx(()->repository.schedule(new ScheduleCommand(UUID.randomUUID(),UUID.randomUUID(),seed.scope(),seed.observation(),pins(),false))).job();}
    NeutralEnrichmentJob claim(NeutralEnrichmentJob job){return inTx(()->repository.claimDue(job.id(),UUID.randomUUID(),UUID.randomUUID()).orElseThrow());}
    @Override public void close(){postgres.close();}
}
