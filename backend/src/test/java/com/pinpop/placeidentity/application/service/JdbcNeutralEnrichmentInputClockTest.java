package com.pinpop.placeidentity.application.service;

import com.pinpop.placeidentity.application.port.in.*;
import com.pinpop.placeidentity.application.port.out.NeutralEnrichmentInputStore;
import com.pinpop.placeidentity.infrastructure.JdbcNeutralEnrichmentInputStore;
import java.lang.reflect.*;
import java.sql.ResultSet;
import java.time.*;
import java.util.*;
import java.util.concurrent.atomic.AtomicReference;
import org.junit.jupiter.api.Test;
import org.springframework.jdbc.core.RowMapper;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.transaction.support.TransactionSynchronizationManager;
import tools.jackson.databind.json.JsonMapper;
import static org.junit.jupiter.api.Assertions.*;
import static com.pinpop.placeidentity.application.port.in.NeutralPlaceContracts.*;

/** The real store and rights service see a deterministic expiry while the binding lock waits. */
class JdbcNeutralEnrichmentInputClockTest {
    @Test void aDifferentCurrentSourceExpiringDuringTheLockCannotAuthorizeDispatch() throws Exception {
        var before=Instant.parse("2026-10-17T00:00:00Z");var after=before.plusSeconds(1);
        var clock=new AtomicReference<>(before);
        var owner=UUID.randomUUID();var epoch=UUID.randomUUID();var binding=UUID.randomUUID();
        var input=UUID.randomUUID();var current=UUID.randomUUID();
        var originalProfile=profile(Source.NAVER_LOCAL,before,before.plusSeconds(3600));
        var currentProfile=profile(Source.NAVER_SERP_DISCOVERY,before,after);
        var original=projection(input,originalProfile,before);
        var latest=projection(current,currentProfile,before);
        JdbcClient jdbc=proxy(JdbcClient.class,(client,method,args)->{
            if(!method.getName().equals("sql"))throw new AssertionError(method.getName());
            String sql=(String)args[0];var parameters=new HashMap<String,Object>();
            return proxy(JdbcClient.StatementSpec.class,(statement,statementMethod,statementArgs)->{
                if(statementMethod.getName().equals("param")){parameters.put((String)statementArgs[0],statementArgs[1]);return statement;}
                if(!statementMethod.getName().equals("query"))throw new AssertionError(statementMethod.getName());
                Object mapper=statementArgs[0];
                return proxy(JdbcClient.MappedQuerySpec.class,(query,queryMethod,queryArgs)->{
                    Object value;
                    if(sql.contains("pg_advisory"))value=true;
                    else if(sql.contains("status from pinpop.auth_users"))value="ACTIVE";
                    else if(sql.startsWith("select date_trunc"))value=clock.get().atOffset(ZoneOffset.UTC);
                    else if(sql.contains("from pinpop.place_runtime_state"))value=true;
                    else if(sql.contains("from pinpop.place_identities")){clock.set(after);value=binding;}
                    else if(sql.contains("place_rights_purge_tombstones"))value=false;
                    else if(sql.startsWith("select neutral_observation_id"))value=current;
                    else if(sql.contains("from pinpop.place_observations")){
                        var projection=parameters.get("observation").equals(input)?original:latest;
                        var json=JsonMapper.builder().build();
                        var digest=java.security.MessageDigest.getInstance("SHA-256").digest(json.writeValueAsBytes(projection.rights()));
                        Object[] row={projection.id(),projection.name(),projection.roadAddress(),projection.lotAddress(),projection.category(),projection.evidenceKind(),json.writeValueAsString(projection.rights()),digest,true};
                        ResultSet result=proxy(ResultSet.class,(r,m,a)->{
                            if(a[0] instanceof Integer index)return row[index-1];
                            return switch((String)a[0]){
                                case "observed_at"->before.atOffset(ZoneOffset.UTC);
                                case "public_place_id","identity_scheme"->null;
                                default->throw new AssertionError(a[0]);
                            };
                        });
                        value=((RowMapper<?>)mapper).mapRow(result,0);
                    }else throw new AssertionError(sql);
                    return switch(queryMethod.getName()){
                        case "single"->value;case "optional"->Optional.ofNullable(value);case "list"->List.of(value);
                        default->throw new AssertionError(queryMethod.getName());
                    };
                });
            });
        });
        var service=new NeutralEnrichmentInputService(new JdbcNeutralEnrichmentInputStore(jdbc),()->Map.of(
                Source.NAVER_LOCAL,new NeutralEnrichmentInputService.Configuration(originalProfile,"fixture-account","fixture-app"),
                Source.NAVER_SERP_DISCOVERY,new NeutralEnrichmentInputService.Configuration(currentProfile,"fixture-account","fixture-app")),Clock.fixed(after,ZoneOffset.UTC));
        TransactionSynchronizationManager.setActualTransactionActive(true);
        try {
            var result=service.read(new ReadNeutralEnrichmentInputUseCase.Request(owner,epoch,binding,input,true));
            assertEquals(ReadNeutralEnrichmentInputUseCase.State.CAPABILITY_EXPIRED,result.state());
            assertNull(result.input());assertEquals(after,result.evaluatedAt());
        } finally { TransactionSynchronizationManager.setActualTransactionActive(false); }
    }
    private static PlaceRightsProfile profile(Source source,Instant now,Instant until){
        return new PlaceRightsProfile(source,"fixture-input","fixture-account","fixture-app","fixture-evidence","a".repeat(64),
                EnumSet.of(Capability.DISPLAY,Capability.MAP_DISPLAY,Capability.SELECTED_PROJECTION_PERSISTENCE,Capability.DERIVED_KEY_PERSISTENCE,Capability.THIRD_PARTY_EXTRACTION),
                NeutralEnrichmentInputServiceTest.FIELDS,now.minusSeconds(60),until,now.plusSeconds(7200),"fixture-deletion",false,false);
    }
    private static NeutralEnrichmentInputStore.Projection projection(UUID id,PlaceRightsProfile profile,Instant now){
        var right=profile.bind(NeutralEnrichmentInputServiceTest.FIELDS,now);
        return new NeutralEnrichmentInputStore.Projection(id,"합성 식당","서울특별시 종로구 종로 1",null,"FOOD",
                profile.source()==Source.NAVER_LOCAL?"NAVER_LOCAL":"SERP_ADDRESS_BLOCK",
                List.of(new NeutralEnrichmentInputStore.Right(right.source().name(),right.rightsProfileId(),right.rightsProfileDigest(),right.effectiveFieldAllowlist(),right.validUntil(),right.retentionDeadline())),true);
    }
    private static <T>T proxy(Class<T> type,InvocationHandler handler){
        return type.cast(Proxy.newProxyInstance(type.getClassLoader(),new Class<?>[]{type},handler));
    }
}
