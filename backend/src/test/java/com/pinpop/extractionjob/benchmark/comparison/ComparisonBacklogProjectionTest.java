package com.pinpop.extractionjob.benchmark.comparison;

import java.util.*;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;
import tools.jackson.databind.ObjectMapper;
import static org.junit.jupiter.api.Assertions.*;

class ComparisonBacklogProjectionTest {
    @ParameterizedTest @ValueSource(ints={0,1,6})
    void actualRuntimeProjectionDisablesOnlyZeroAndKeepsAValidInactiveCap(int backlog)throws Exception {
        var json=new ObjectMapper();String source="a".repeat(40),epoch=UUID.randomUUID().toString();
        var owners=new ArrayList<String>();for(int i=0;i<12;i++)owners.add(UUID.randomUUID().toString());
        var secrets=new HashMap<String,String>();for(String key:ComparisonRuntimeSettings.SECRET_PROPERTIES)secrets.put(key,"synthetic-unused");
        var target=Map.of("id","n1","targetId","target-n1","database","fixture","databaseOid",1,
            "port",20003,"systemIdentifier","1","epoch",epoch,"vhost","/w5-fixture","ipcGeneration",1,"cacheStateSha256","b".repeat(64));
        var manifest=Map.of("synthetic",true);var sessions=List.of("/synthetic/session.json");
        var global=new HashMap<String,Object>();global.putAll(Map.of("version",3,"campaign",UUID.randomUUID().toString(),"owners",owners,
            "proofDirectory","/synthetic/proof","apiPort",20001,"workerPort",20002,"db",Map.of("role","pinpop_auth_runtime","password","fixture"),
            "rabbit",Map.of("port",20004,"managementPort",20005,"username","fixture","password","fixture","clusterName","fixture"),"secrets",secrets));
        global.putAll(Map.of("providerSettings",Map.of("actorBuild","0.0.798","actorMaxUsd","0.01","model","gemini-3.5-flash-lite"),
            "sourceRef",source,"servicePolicy","pinpop-naver-service-policy-v1-v32","arms",List.of(target),"stateDirectory","/synthetic/state",
            "capacityScope","w5_synthetic","capacityGeneration",1,"planPath","/synthetic/plan.json","planSha256","c".repeat(64),"manifest",manifest));
        global.putAll(Map.of("budgetCaps",Map.of(),"admin",Map.of(),"quotaCheckpoint","/synthetic/quota.json","sessionPaths",sessions,
            "psqlPath","/synthetic/psql","psql",Map.of(),"schemaHistorySha256","d".repeat(64)));
        var arm=Map.of("id","n1","targetId","target-n1","consumers",1,"apifyCap",4,"backlogCap",backlog,"cacheFlights",false);
        var comparison=Map.of("schemaVersion",32,"servicePolicy","pinpop-naver-service-policy-v1-v32","profile","NAVER_V1","placeContract","neutral-v2",
            "budgetCaps",Map.of("apify",100,"gemini",100,"kakao",1000,"naverLocal",3000,"naverGeocode",0,"tavilyBasicCredits",1000));
        var settings=new ComparisonRuntimeSettings(json.valueToTree(Map.of("targets",global,"arm",arm,"comparison",comparison,
            "candidate",source,"generation",1,"manifest",manifest,"role","api","sessions",sessions,"providers",Map.of())));
        var properties=settings.properties(false);
        assertEquals(backlog!=0,properties.get("pinpop.extraction-jobs.backlog-enabled"));
        assertEquals(backlog==0?6:backlog,properties.get("pinpop.extraction-jobs.backlog-cap"));
        assertEquals(1,properties.get("pinpop.extraction-jobs.consumers"));assertEquals(4,properties.get("pinpop.apify-capacity.max-runs"));
        assertEquals(false,properties.get("pinpop.placeresolution.source-context-cache.flights-enabled"));
        assertEquals(false,properties.get("pinpop.place-enrichment.naver-direct-admission-enabled"));
    }
}
