package com.pinpop.placeenrichment.bootstrap.local;

import com.pinpop.placeenrichment.bootstrap.neutral.SharedEnrichmentSettings;
import com.pinpop.placeenrichment.bootstrap.outbox.PlaceEnrichmentApiFlagGuardConfiguration;
import com.pinpop.placeenrichment.bootstrap.outbox.PlaceEnrichmentWorkerFlagGuardConfiguration;
import java.nio.file.*;
import java.time.Duration;
import java.util.*;
import java.util.concurrent.TimeUnit;
import java.util.regex.Pattern;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.springframework.mock.env.MockEnvironment;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.json.JsonMapper;
import static org.assertj.core.api.Assertions.*;

/** Actual compiled/helper-processed dotenv and Compose environments feed the existing guards. */
class SharedLocalComposeRoleTest {
    @TempDir Path temporary;
    private static final JsonMapper JSON = JsonMapper.builder().build();
    private static final String RENDER = """
        import importlib.util,json,sys
        from pathlib import Path
        source,root=map(Path,sys.argv[1:])
        spec=importlib.util.spec_from_file_location('role_fixture',source/'infra/local/shared-enrichment/local.py')
        local=importlib.util.module_from_spec(spec);spec.loader.exec_module(local)
        local.ROOT=root;local.DIRECTORY=root/'secrets/shared-enrichment';local.CONFIG=local.DIRECTORY/'local-config.json'
        local.PROJECT='pinpop-role-config-fixture'
        original=local.run
        def run(argv,environment=None,capture=False):
            if 'sharedLocalCompile' in argv:
                # Java invoked the real compiler directly before this process. Avoid nested Gradle.
                assert argv[0]==str(root/'backend/gradlew')
                assert '-PlocalConfig='+str(local.CONFIG) in argv
                return None
            assert argv[:2]==['docker','compose'] and argv[-3:]==['config','--format','json']
            return original(argv,environment,capture)
        local.run=run
        local.compile_config() # Production provider-off upper bound, over the real compiler output.
        model=json.loads(local.compose('config','--format','json',capture=True))
        print(json.dumps({role:model['services'][role]['environment'] for role in ['api','worker']}))
        """;

    @Test void enabledAndDisabledActualComposeRespectApiAndWorkerFlags() throws Exception {
        verify(render(false, true), false);
        verify(render(true, true), true);
    }

    @Test void providerOptInPreservesExplicitRootFlagsInsteadOfEnablingThem() throws Exception {
        verify(render(true, false), false);
    }

    private JsonNode render(boolean allowProviders, boolean rootFlags) throws Exception {
        Path source=Path.of("..").toRealPath();
        Path root=Files.createDirectory(temporary.resolve(UUID.randomUUID().toString())).toRealPath();
        Path overlay=Path.of("infra/local/shared-enrichment/compose.yml");
        Files.createDirectories(root.resolve(overlay).getParent());
        Files.copy(source.resolve("docker-compose.dev.yml"),root.resolve("docker-compose.dev.yml"));
        Files.copy(source.resolve(overlay),root.resolve(overlay));
        Path output=Files.createDirectories(root.resolve("secrets/shared-enrichment"));
        Path config=output.resolve("local-config.json");
        SharedLocalConfigCompiler.atomic(config,"""
            {"schemaVersion":"pinpop-shared-enrichment-local.v1","preset":"team-shared-v1","overrides":{},"allowRealProviders":%s}
            """.formatted(allowProviders));
        SharedLocalConfigCompiler.main(new String[]{config.toString(),output.toString()});

        // Populate required names from source, without reading checkout dotenv or host credentials.
        var values=new TreeMap<String,String>();
        var required=Pattern.compile("\\$\\{([A-Z_0-9]+):\\?").matcher(Files.readString(source.resolve("docker-compose.dev.yml")));
        while(required.find())values.put(required.group(1),"synthetic-role-fixture");
        values.put("PINPOP_WEB_PUBLIC_ORIGIN","http://127.0.0.1:3000");
        values.put("PINPOP_SHARED_PLACE_ENRICHMENT_ENABLED","true");
        values.put("PINPOP_NAVER_TAVILY_API_KEY","synthetic-tavily-key");
        for(String flag:List.of("EXTRACTION_PROVIDERS_ENABLED","APIFY_ENABLED","MODEL_INFERENCE_ENABLED",
                "PLACE_RESOLUTION_ENABLED","PINPOP_PLACE_ENRICHMENT_SCHEDULING_ENABLED",
                "PINPOP_PLACE_ENRICHMENT_NAVER_DIRECT_ADMISSION_ENABLED","PINPOP_PLACE_ENRICHMENT_RELAY_ENABLED",
                "PINPOP_PLACE_ENRICHMENT_CONSUMER_ENABLED","PINPOP_PLACE_ENRICHMENT_TAVILY_ENABLED",
                "PINPOP_PLACE_ENRICHMENT_NAVER_DIRECT_WORKER_ENABLED","PINPOP_PLACE_IMAGES_COLLECTION_ENABLED",
                "EXTRACTION_JOBS_ACCEPTING_ENABLED","EXTRACTION_JOBS_WORKER_ENABLED"))
            values.put(flag,Boolean.toString(rootFlags));
        StringBuilder dotenv=new StringBuilder();
        values.forEach((key,value)->dotenv.append(key).append('=').append(value).append('\n'));
        SharedLocalConfigCompiler.atomic(root.resolve(".env.local"),dotenv.toString());
        var processBuilder=new ProcessBuilder("python3","-B","-c",RENDER,source.toString(),root.toString());
        // Prove the production helper does not accept exported feature/provider overrides.
        processBuilder.environment().put("EXTRACTION_JOBS_WORKER_ENABLED",Boolean.toString(!rootFlags));
        processBuilder.environment().put("PINPOP_PLACE_ENRICHMENT_TAVILY_ENABLED",Boolean.toString(!rootFlags));
        Path stdout=root.resolve("render.json"),stderr=root.resolve("render-error.txt");
        var process=processBuilder.redirectOutput(stdout.toFile()).redirectError(stderr.toFile()).start();
        try {
            assertThat(process.waitFor(Duration.ofSeconds(45).toMillis(),TimeUnit.MILLISECONDS)).as("synthetic Compose config completed").isTrue();
            assertThat(process.exitValue()).as("synthetic Compose render exit").isZero();
            return JSON.readTree(Files.readString(stdout));
        } finally { if(process.isAlive())process.destroyForcibly(); }
    }

    private static void verify(JsonNode roles, boolean enabled) {
        for(String role:List.of("api","worker")) {
            JsonNode values=roles.get(role);
            var env=new MockEnvironment()
                .withProperty("pinpop.shared-place-enrichment.enabled",values.get("PINPOP_SHARED_PLACE_ENRICHMENT_ENABLED").asString())
                .withProperty("pinpop.shared-place-enrichment.policy",values.get("PINPOP_SHARED_PLACE_ENRICHMENT_POLICY").asString());
            for(String key:values.propertyNames()) {
                String value=values.get(key).asString();
                if(key.startsWith("PINPOP_PLACE_ENRICHMENT_")) {
                    String suffix=key.substring("PINPOP_PLACE_ENRICHMENT_".length()).toLowerCase(Locale.ROOT).replace('_','-');
                    if(suffix.equals("tavily-enabled"))suffix="tavily.enabled";
                    env.setProperty("pinpop.place-enrichment."+suffix,value);
                }
                if(key.equals("PINPOP_PLACE_IMAGES_COLLECTION_ENABLED"))env.setProperty("pinpop.place-images.collection-enabled",value);
            }
            assertThat(values.get("EXTRACTION_JOBS_ACCEPTING_ENABLED").asString()).isEqualTo(Boolean.toString(enabled&&role.equals("api")));
            assertThat(values.get("EXTRACTION_PROVIDERS_ENABLED").asString()).isEqualTo(Boolean.toString(enabled));
            if(role.equals("worker")) {
                assertThat(values.get("TAVILY_API_KEY").asString()).isEqualTo("synthetic-tavily-key");
                assertThat(values.get("EXTRACTION_JOBS_WORKER_ENABLED").asString()).isEqualTo(Boolean.toString(enabled));
                assertThatCode(()->new PlaceEnrichmentWorkerFlagGuardConfiguration(env)).doesNotThrowAnyException();
            } else {
                assertThat(values.has("TAVILY_API_KEY")).isFalse();
                assertThatCode(()->new PlaceEnrichmentApiFlagGuardConfiguration(env)).doesNotThrowAnyException();
            }
            var settings=new SharedEnrichmentSettings(env);
            assertThat(settings.queryEnabled()).isTrue();
            assertThat(settings.admissionEnabled()).isEqualTo(enabled&&role.equals("api"));
            assertThat(settings.workerEnabled()).isEqualTo(enabled&&role.equals("worker"));
            assertThat(settings.relayEnabled()).isEqualTo(enabled&&role.equals("worker"));
            assertThat(settings.imageCollectionEnabled()).isEqualTo(enabled&&role.equals("worker"));
        }
    }
}
