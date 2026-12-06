package com.pinpop.extractionjob.benchmark.comparison;

import java.io.IOException;
import java.math.BigDecimal;
import java.nio.ByteBuffer;
import java.nio.file.*;
import java.nio.file.attribute.PosixFilePermissions;
import java.util.*;

import com.pinpop.placeresolution.infrastructure.context.SourceContextProtocolV3;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.ObjectMapper;

/** Closed configuration projection from the supervisor's captured private BIND. */
final class ComparisonRuntimeSettings {
    static final Set<String> SECRET_PROPERTIES = Set.of(
            "PINPOP_AUTH_CREDENTIAL_DIGEST_KEYS", "PINPOP_AUTH_CREDENTIAL_DIGEST_ACTIVE_KID",
            "PINPOP_AUTH_BINDING_HMAC_KEYS", "PINPOP_AUTH_BINDING_HMAC_ACTIVE_KID", "PINPOP_AUTH_SUBJECT_LOOKUP_KEY_V1",
            "PINPOP_AUTH_LOGIN_ATTEMPT_KEYS", "PINPOP_AUTH_LOGIN_ATTEMPT_ACTIVE_KID", "PINPOP_AUTH_PII_KEYS", "PINPOP_AUTH_PII_ACTIVE_KID",
            "PINPOP_AUTH_RETRY_ENVELOPE_KEYS", "PINPOP_AUTH_RETRY_ENVELOPE_ACTIVE_KID",
            "EXTRACTION_JOBS_DATA_KEYRING", "EXTRACTION_JOBS_DIGEST_KEYRING",
            "PINPOP_PLACE_SAVE_PROOF_KEYS", "PINPOP_PLACE_SAVE_PROOF_ACTIVE_KID");
    private static final ObjectMapper JSON = new ObjectMapper();
    private final JsonNode targets;
    private final Map<String, String> providerKeys = new HashMap<>();
    private final Set<String> zeroHttp = new HashSet<>();
    private boolean capVerified, noOverage;
    private final JsonNode arm, comparison;
    ComparisonRuntimeSettings(JsonNode binding) throws IOException {
        JsonNode global=binding.path("targets");arm=binding.path("arm");comparison=binding.path("comparison");
        exact(global,"version","campaign","owners","proofDirectory","apiPort","workerPort","db","rabbit","secrets","providerSettings","sourceRef","servicePolicy","arms",
          "stateDirectory","capacityScope","capacityGeneration","planPath","planSha256","manifest","budgetCaps","admin","quotaCheckpoint","sessionPaths","psqlPath","psql","schemaHistorySha256");
        exact(global.path("db"),"role","password");exact(global.path("rabbit"),"port","managementPort","username","password","clusterName");
        require(global.path("version").asInt()==3 && comparison.path("schemaVersion").asInt()==32
            && text(global,"sourceRef").matches("[0-9a-f]{40}") && text(global,"sourceRef").equals(text(binding,"candidate"))
            && text(global,"servicePolicy").equals("pinpop-naver-service-policy-v1-v32")
            && text(comparison,"servicePolicy").equals(text(global,"servicePolicy"))
            && comparison.path("profile").asText().equals("NAVER_V1")&&comparison.path("placeContract").asText().equals("neutral-v2"));
        var matches=new ArrayList<JsonNode>();for(var value:armTargets(global.path("arms")))if(value.path("id").equals(arm.path("id"))&&value.path("targetId").equals(arm.path("targetId")))matches.add(value);
        require(matches.size()==1);JsonNode selected=matches.getFirst();
        exact(selected,"id","targetId","database","databaseOid","port","systemIdentifier","epoch","vhost","ipcGeneration","cacheStateSha256");
        var projected=(tools.jackson.databind.node.ObjectNode)global.deepCopy();
        var db=(tools.jackson.databind.node.ObjectNode)global.path("db").deepCopy();db.set("database",selected.path("database"));db.set("databaseOid",selected.path("databaseOid"));db.set("port",selected.path("port"));db.set("systemIdentifier",selected.path("systemIdentifier"));projected.set("db",db);
        var rabbit=(tools.jackson.databind.node.ObjectNode)global.path("rabbit").deepCopy();rabbit.set("vhost",selected.path("vhost"));projected.set("rabbit",rabbit);
        projected.set("epoch",selected.path("epoch"));projected.set("ipcGeneration",selected.path("ipcGeneration"));targets=projected;
        require(selected.path("ipcGeneration").asLong()==binding.path("generation").asLong());
        UUID.fromString(text(targets,"campaign"));UUID.fromString(text(targets,"epoch"));
        require(targets.path("owners").isArray()&&targets.path("owners").size()==12&&port(targets,"apiPort")!=port(targets,"workerPort"));
        require(text(db,"database").matches("[a-z][a-z0-9_]{0,62}")&&text(db,"role").equals("pinpop_auth_runtime"));port(db,"port");
        require(text(rabbit,"vhost").matches("/w5-[a-z0-9-]{1,100}"));port(rabbit,"port");port(rabbit,"managementPort");
        exact(targets.path("secrets"),SECRET_PROPERTIES.toArray(String[]::new));
        var settings=targets.path("providerSettings");exact(settings,"actorBuild","actorMaxUsd","model");
        require(text(settings,"actorBuild").matches("[0-9]+\\.[0-9]+\\.[0-9]+")&&text(settings,"model").equals(SourceContextProtocolV3.MODEL)&&cap().signum()>0);
        require(JSON.writeValueAsString(global.path("manifest")).equals(JSON.writeValueAsString(binding.path("manifest"))));
        require(!binding.path("role").asText().equals("api")||global.path("sessionPaths").equals(binding.path("sessions")));
        if(binding.path("role").asText().equals("worker")){
            exact(binding.path("providers"),"apify","gemini","naver-local","tavily");
            for(String provider:List.of("apify","gemini","naver-local","tavily")){
                JsonNode captured=JSON.readTree(text(binding.path("providers"),provider));exact(captured,"credential","accountEvidence");
                providerKeys.put(provider,text(captured,"credential"));var evidence=captured.path("accountEvidence");
                require(evidence.path("version").asInt()==3&&evidence.path("httpAdditionalChargeZeroVerified").isBoolean());
                if(evidence.path("httpAdditionalChargeZeroVerified").asBoolean())zeroHttp.add(provider);
                else require(provider.equals("gemini")&&evidence.path("profile").asText().equals(ComparisonGeminiBilling.PROFILE)&&modelBillingSupported());
                if(provider.equals("apify")){capVerified=evidence.path("actorHardCapVerified").asBoolean(false);noOverage=evidence.path("actorNoOverageVerified").asBoolean(false);}
            }
        }else require(binding.path("providers").isObject()&&binding.path("providers").isEmpty());
    }
    static JsonNode armTargets(JsonNode value)throws IOException{
        if(value.isArray()){require(value.size()>0&&value.size()<=210);return value;}
        exact(value,"path","sha256","count");Path path=Path.of(text(value,"path"));
        require(path.isAbsolute()&&path.toRealPath().equals(path)&&text(value,"sha256").matches("[0-9a-f]{64}")&&value.path("count").isInt()&&value.path("count").asInt()>0&&value.path("count").asInt()<=210);
        long uid=new com.sun.security.auth.module.UnixSystem().getUid();
        require(Files.isRegularFile(path,LinkOption.NOFOLLOW_LINKS)&&((Number)Files.getAttribute(path,"unix:nlink",LinkOption.NOFOLLOW_LINKS)).intValue()==1
            &&((Number)Files.getAttribute(path,"unix:uid",LinkOption.NOFOLLOW_LINKS)).longValue()==uid
            &&Files.getPosixFilePermissions(path).equals(PosixFilePermissions.fromString("rw-------"))
            &&((Number)Files.getAttribute(path.getParent(),"unix:uid")).longValue()==uid
            &&Files.getPosixFilePermissions(path.getParent()).equals(PosixFilePermissions.fromString("rwx------")));
        try(var channel=Files.newByteChannel(path,Set.of(StandardOpenOption.READ,LinkOption.NOFOLLOW_LINKS))){
            require(channel.size()<=65536);var buffer=ByteBuffer.allocate(65537);while(channel.read(buffer)>0){}require(buffer.position()<=65536);
            var raw=Arrays.copyOf(buffer.array(),buffer.position());require(ComparisonRuntime.sha(raw).equals(text(value,"sha256")));
            var rows=JSON.readTree(raw);require(rows.isArray()&&rows.size()==value.path("count").asInt());return rows;
        }
    }
    void configureNaver(com.pinpop.placeresolution.bootstrap.NaverPlaceProperties properties,boolean worker)throws IOException{
        properties.setEnabled(true);properties.setGeocodeClientId("");properties.setGeocodeClientSecret("");
        if(worker){var credential=JSON.readTree(providerKeys.get("naver-local"));exact(credential,"clientId","clientSecret");
            properties.setLocalClientId(text(credential,"clientId"));properties.setLocalClientSecret(text(credential,"clientSecret"));properties.setTavilyApiKey(providerKeys.get("tavily"));}
        else{properties.setLocalClientId("");properties.setLocalClientSecret("");properties.setTavilyApiKey("");}
    }
    JsonNode targets() { return targets; }
    Map<String, String> providerKeys() { return Map.copyOf(providerKeys); }
    private static boolean modelBillingSupported() {
        return SourceContextProtocolV3.MODEL.equals("gemini-3.5-flash-lite")
                && com.pinpop.modelinference.infrastructure.gemini.GeminiProtocol.MAX_OUTPUT_TOKENS == 8192;
    }
    ComparisonAcquisitionPolicy.Billing billing() { return new ComparisonAcquisitionPolicy.Billing(zeroHttp, capVerified, noOverage); }
    BigDecimal cap() { return new BigDecimal(targets.path("providerSettings").path("actorMaxUsd").asText()); }
    String build() { return targets.path("providerSettings").path("actorBuild").asText(); }
    List<UUID> owners() {
        var result = new ArrayList<UUID>(); targets.path("owners").forEach(value -> result.add(UUID.fromString(value.asText())));
        if (new HashSet<>(result).size() != 12) throw new IllegalStateException("pilot owners differ"); return List.copyOf(result);
    }
    Map<String, Object> properties(boolean worker) throws IOException {
        var result = new LinkedHashMap<String, Object>();
        result.put("server.address", "127.0.0.1"); result.put("server.port", port(targets, worker ? "workerPort" : "apiPort"));
        result.put("spring.main.banner-mode", "off"); result.put("logging.level.root", "OFF");
        result.put("pinpop.auth.enabled", true); result.put("pinpop.auth.serving-enabled", !worker);
        result.put("pinpop.auth.operations-enabled", false); result.put("pinpop.auth.kakao.unlink-ingress-enabled", false);
        result.put("PINPOP_KAKAO_LOGIN_ENABLED", false); result.put("PINPOP_KAKAO_SYNC_ENABLED", false); result.put("PINPOP_NATIVE_AUTH_ENABLED", false);
        // Serving auth also constructs account withdrawal. That unrelated provider
        // is blocked by the required API hook, and receives no real Admin credential.
        if (!worker) result.put("PINPOP_KAKAO_LOGIN_ADMIN_KEY", "pilot-disabled-account-unlink");
        result.put("PINPOP_AUTH_TERMS_VERSION", "pilot-terms-v1"); result.put("PINPOP_AUTH_PRIVACY_VERSION", "pilot-privacy-v1");
        result.put("PINPOP_WEB_PUBLIC_ORIGIN", "http://127.0.0.1:" + port(targets, "apiPort"));
        var db = targets.path("db");
        result.put("pinpop.auth.db.jdbc-url", "jdbc:postgresql://127.0.0.1:" + port(db, "port") + "/" + text(db,"database"));
        result.put("pinpop.auth.db.username", "pinpop_auth_runtime"); result.put("pinpop.auth.db.password", text(db, "password"));
        for (String key : SECRET_PROPERTIES) result.put(key, text(targets.path("secrets"), key));
        var rabbit = targets.path("rabbit");
        result.put("PINPOP_RABBITMQ_HOST", "127.0.0.1"); result.put("PINPOP_RABBITMQ_PORT", port(rabbit, "port"));
        result.put("PINPOP_RABBITMQ_VHOST", text(rabbit,"vhost")); result.put("PINPOP_RABBITMQ_USERNAME", text(rabbit, "username"));
        result.put("PINPOP_RABBITMQ_PASSWORD", text(rabbit, "password")); result.put("PINPOP_RABBITMQ_TLS_ENABLED", false);
        result.put("pinpop.extraction-jobs.enabled", true); result.put("pinpop.extraction-jobs.accepting-enabled", !worker);
        result.put("pinpop.extraction-jobs.worker-enabled", worker); result.put("pinpop.extraction-jobs.delivery-enabled", true);
        result.put("pinpop.extraction-jobs.push-enabled", false); result.put("pinpop.extraction-jobs.retention-authorized", true);
        result.put("pinpop.extraction-jobs.retention-profile", "private-extraction-result-24h-v1");
        result.put("pinpop.paid-extraction.enabled", true); result.put("pinpop.provider-concurrency.mode", "provider-scoped");
        result.put("pinpop.placeresolution.enabled", true); result.put("pinpop.placeresolution.quality-enabled", true);
        result.put("pinpop.placeresolution.source-context-cache.enabled", true); result.put("pinpop.placeresolution.manual-search-enabled", false);
        result.put("pinpop.saved-place-card.enabled", false);
        result.put("pinpop.place-images.collection-enabled",false);result.put("pinpop.place-images.query-enabled",false);
        for(String flag:List.of("scheduling-enabled","map-first-admission-enabled","map-first-worker-enabled",
                "naver-direct-admission-enabled","naver-direct-worker-enabled","naver-direct-query-enabled",
                "relay-enabled","consumer-enabled","tavily.enabled"))result.put("pinpop.place-enrichment."+flag,false);
        result.put("pinpop.place-enrichment.naver-direct-source-profiles","");
        result.put("pinpop.place-enrichment.naver-direct-budget","");
        result.put("pinpop.extraction.providers-enabled", worker); result.put("pinpop.extraction.apify.enabled", worker);
        result.put("pinpop.modelinference.enabled", worker); result.put("pinpop.placeresolution.kakao.enabled", false);
        result.put("pinpop.placeresolution.naver.enabled",true);result.put("PINPOP_PLACE_PROFILE","NAVER_V1");
        if (worker) {
            result.put("pinpop.extraction.apify.api-token", providerKeys.get("apify"));
            result.put("pinpop.extraction.apify.actor-build", build()); result.put("pinpop.extraction.apify.max-total-charge-usd", cap());
            result.put("pinpop.modelinference.gemini.api-key", providerKeys.get("gemini"));
            result.put("pinpop.modelinference.gemini.base-uri", "https://generativelanguage.googleapis.com");

        }
        result.put("pinpop.extraction-jobs.consumers",arm.path("consumers").asInt());
        int backlog=arm.path("backlogCap").asInt();require(backlog>=0&&backlog<=6);
        result.put("pinpop.extraction-jobs.backlog-enabled",backlog!=0);result.put("pinpop.extraction-jobs.backlog-cap",backlog==0?6:backlog);
        result.put("pinpop.apify-capacity.enabled",true);result.put("pinpop.apify-capacity.account-scope",text(targets,"capacityScope"));
        result.put("pinpop.apify-capacity.generation",targets.path("capacityGeneration").asLong());result.put("pinpop.apify-capacity.max-runs",arm.path("apifyCap").asInt());
        result.put("pinpop.placeresolution.source-context-cache.flights-enabled",arm.path("cacheFlights").asBoolean());
        var caps=comparison.path("budgetCaps");require(caps.path("apify").asInt()==100&&caps.path("gemini").asInt()==100&&caps.path("kakao").asInt()==1000&&caps.path("naverGeocode").asInt()==0);
        result.put("pinpop.paid-extraction.budget.naver-local-hourly-limit",caps.path("naverLocal").asInt());
        result.put("pinpop.paid-extraction.budget.naver-geocode-hourly-limit",0);result.put("pinpop.paid-extraction.budget.tavily-basic-credit-hourly-limit",caps.path("tavilyBasicCredits").asInt());
        return result;
    }
    static String text(JsonNode object, String key) throws IOException {
        var value = object.path(key); require(value.isString() && !value.asText().isBlank()); return value.asText();
    }
    static int port(JsonNode object, String key) throws IOException {
        var value = object.path(key); require(value.isIntegralNumber() && value.asInt() > 1024 && value.asInt() <= 65535); return value.asInt();
    }
    static void exact(JsonNode value, String... fields) throws IOException {
        var names = new HashSet<String>(); value.properties().forEach(entry -> names.add(entry.getKey()));
        require(value.isObject() && names.equals(Set.of(fields)));
    }
    static void require(boolean value) throws IOException { if (!value) throw new IOException("pilot runtime binding differs"); }
    @Override public String toString() { return "ComparisonRuntimeSettings[redacted]"; }
}
