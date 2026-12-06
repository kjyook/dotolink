package com.pinpop.extractionjob.benchmark.comparison;

import java.nio.file.*;
import java.nio.file.attribute.PosixFilePermissions;
import java.nio.charset.StandardCharsets;
import java.io.IOException;
import java.time.Duration;
import java.util.*;
import java.util.concurrent.TimeUnit;
import com.pinpop.auth.infrastructure.crypto.JdkAuthCrypto;
import com.pinpop.auth.infrastructure.persistence.JdbcAuthPersistenceAdapter;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.jdbc.datasource.DriverManagerDataSource;
import org.testcontainers.containers.GenericContainer;
import org.testcontainers.containers.startupcheck.OneShotStartupCheckStrategy;
import org.testcontainers.containers.wait.strategy.AbstractWaitStrategy;
import org.testcontainers.utility.MountableFile;
import tools.jackson.databind.*;

/** Preparation only: fresh W5-owned clusters, real Flyway, no provider configuration or API/Worker start. */
public final class ComparisonOperatorTargets implements AutoCloseable {
    private static final ObjectMapper JSON=new ObjectMapper();
    private final List<GenericContainer<?>> owned=new ArrayList<>();
    private final Map<GenericContainer<?>,String> ownedIds=new IdentityHashMap<>();
    private final Path root,directory;
    private final SourceSnapshot source;
    private int cleanupAttempts;
    private final String network, password=UUID.randomUUID().toString(), runtimePassword=UUID.randomUUID().toString();
    private ComparisonOperatorTargets(Path root,Path directory,String keeper)throws Exception{
        require(keeper.matches("[0-9a-f]{64}"));this.root=root;this.directory=directory;this.network="container:"+keeper;
        this.source=captureCommittedInputs(root,directory.resolve("source-inputs"));
    }
    public static void main(String[] args)throws Exception {
        // The bootstrap is a separate root container with the Docker socket. The paid keeper has neither.
        if(args.length!=4||!"0".equals(System.getProperty("user.name"))&&!"root".equals(System.getProperty("user.name")))throw new IllegalArgumentException("owned preparation arguments differ");
        Path root=Path.of(args[0]).toRealPath(),directory=Path.of(args[1]).toRealPath(),planPath=Path.of(args[3]).toRealPath();
        require(Files.isDirectory(directory)&&!Files.exists(directory.resolve("targets.json")));
        try(var preparation=new ComparisonOperatorTargets(root,directory,args[2])){
            Path capturedPlan=captureLivePlan(preparation.source,Files.readAllBytes(planPath),directory.resolve("captured-plan.json"));
            var plan=JSON.readTree(Files.readAllBytes(capturedPlan));
            var targets=preparation.create(plan,capturedPlan);
            preparation.source.assertUnchanged();
            ComparisonOwnedTargets.write(directory.resolve("targets.json"),targets);
            ComparisonOwnedTargets.write(directory.resolve("owned-preparation.json"),Map.of("version",1,"schemaVersion",32,"sourceRef",targets.get("sourceRef"),
                "campaign",targets.get("campaign"),"migrationMethod","actual-flyway-13-target32","arms",plan.path("arms").size(),"providerCalls",0,"providerCredentialReads",0,"apiWorkerStarts",0));
            System.out.println("W5 owned target32 prepared; provider calls=0; awaiting scoped cleanup.");
            // Resource lifetime is explicit. The operator's cleanup stops only this preparation container.
            var hook=new Thread(preparation::close,"w5-owned-cleanup");Runtime.getRuntime().addShutdownHook(hook);
            try {while(!Files.exists(directory.resolve("cleanup.requested")))Thread.sleep(1000);}
            finally {Runtime.getRuntime().removeShutdownHook(hook);}
        }
    }
    private GenericContainer<?> start(String image,String... command){
        var container=new GenericContainer<>(image).withNetworkMode(network)
            .waitingFor(new AbstractWaitStrategy(){@Override protected void waitUntilReady(){}});
        if(command.length>0)container.withCommand(command);owned.add(container);return container;
    }
    private Map<String,Object> create(JsonNode plan,Path planPath)throws Exception {
        var campaign=UUID.randomUUID();var owners=new ArrayList<String>();var sessionPaths=new ArrayList<String>();
        Path state=privateDirectory("state"),proof=privateDirectory("proof");
        for(int i=0;i<12;i++){owners.add(UUID.randomUUID().toString());Path path=state.resolve("session-"+i+".json");ComparisonOwnedTargets.write(path,Map.of("version",0,"ownerId",owners.get(i),"issueInFlight",false));sessionPaths.add(path.toString());}
        Path checkpoint=state.resolve("quota.json");ComparisonOwnedTargets.write(checkpoint,Map.of("version",3,"campaign",campaign.toString(),"armId",JSON.nullNode(),"windows",List.of()));
        var secrets=new TreeMap<String,String>();for(String name:ComparisonRuntimeSettings.SECRET_PROPERTIES)secrets.put(name,name.endsWith("ACTIVE_KID")?"fixture":name.endsWith("KEY_V1")?key():"fixture="+key());
        var crypto=new JdkAuthCrypto(new JdkAuthCrypto.Configuration(secrets.get("PINPOP_AUTH_CREDENTIAL_DIGEST_KEYS"),"fixture",secrets.get("PINPOP_AUTH_BINDING_HMAC_KEYS"),"fixture",secrets.get("PINPOP_AUTH_SUBJECT_LOOKUP_KEY_V1"),secrets.get("PINPOP_AUTH_LOGIN_ATTEMPT_KEYS"),"fixture",secrets.get("PINPOP_AUTH_PII_KEYS"),"fixture",secrets.get("PINPOP_AUTH_RETRY_ENVELOPE_KEYS"),"fixture"));
        String rabbitPassword=UUID.randomUUID().toString(),rabbitUser="w5",clusterName="pinpop-w5-"+campaign;
        var rabbit=start("rabbitmq:4.1.4-management","sh","-ec",
            "install -d -m 0750 -o rabbitmq -g rabbitmq /var/lib/rabbitmq; printf '%s' \"$RABBITMQ_ERLANG_COOKIE\" > /var/lib/rabbitmq/.erlang.cookie; chown rabbitmq:rabbitmq /var/lib/rabbitmq/.erlang.cookie; chmod 600 /var/lib/rabbitmq/.erlang.cookie; exec /usr/local/bin/docker-entrypoint.sh rabbitmq-server")
            .withEnv("RABBITMQ_DEFAULT_USER",rabbitUser).withEnv("RABBITMQ_DEFAULT_PASS",rabbitPassword)
            .withEnv("RABBITMQ_ERLANG_COOKIE",UUID.randomUUID().toString()).withEnv("RABBITMQ_NODENAME","w5@localhost");rabbit.start();
        await(()->rabbit.execInContainer("rabbitmqctl","--timeout","10","set_cluster_name",clusterName).getExitCode()==0,90);
        var rows=new ArrayList<Object>();var admins=new ArrayList<Object>();var evidence=new ArrayList<Object>();String historyHash=null;
        for(var arm:plan.path("arms")){
            int port=55321+rows.size();var pg=start("postgres:18.4-trixie","postgres","-p",Integer.toString(port))
                .withEnv("POSTGRES_DB","pinpop").withEnv("POSTGRES_USER","pinpop_migrator").withEnv("POSTGRES_PASSWORD",password);pg.start();
            String jdbcUrl="jdbc:postgresql://127.0.0.1:"+port+"/pinpop";
            var ds=new DriverManagerDataSource(jdbcUrl,"pinpop_migrator",password);await(()->{try(var c=ds.getConnection()){return c.isValid(2);}},90);
            flyway(jdbcUrl,"migrate",false);flyway(jdbcUrl,"validate",false);
            pg.copyFileToContainer(MountableFile.forHostPath(source.directory().resolve("infra/postgresql/runtime")),"/opt/pinpop/runtime");
            for(int i=0;i<2;i++)exec(pg,Map.of("PGHOST","127.0.0.1","PGPORT",Integer.toString(port),"PGDATABASE","pinpop","PGUSER","pinpop_migrator","PGPASSWORD",password,"PINPOP_AUTH_DB_PASSWORD",runtimePassword),"sh","/opt/pinpop/runtime/provision-auth-runtime.sh");
            pg.copyFileToContainer(MountableFile.forHostPath(source.directory().resolve("infra/postgresql/tests/naver-service-policy-v32-catalog.sql")),"/tmp/w5-v32-catalog.sql");
            exec(pg,Map.of("PGPASSWORD",password),"psql","-X","-v","ON_ERROR_STOP=1","-h","127.0.0.1","-p",Integer.toString(port),"-U","pinpop_migrator","-d","pinpop","-f","/tmp/w5-v32-catalog.sql");
            JsonNode repeat=JSON.readTree(flyway(jdbcUrl,"migrate",true));require(repeat.path("success").asBoolean()&&repeat.path("migrationsExecuted").asInt(-1)==0);
            var jdbc=JdbcClient.create(ds);var history=jdbc.sql("SELECT version::integer AS version,script,checksum,success FROM public.flyway_schema_history WHERE version IS NOT NULL ORDER BY version::integer").query((rs,n)->{
                var row=new LinkedHashMap<String,Object>();row.put("version",rs.getInt(1));row.put("script",rs.getString(2));row.put("checksum",rs.getInt(3));row.put("success",rs.getBoolean(4));return row;}).list();
            require(history.size()==32);for(int i=0;i<32;i++)require(history.get(i).get("version").equals(i+1)&&Boolean.TRUE.equals(history.get(i).get("success")));
            require(history.getLast().get("checksum").equals(820299522));
            String hash=ComparisonRuntime.sha(JSON.writeValueAsBytes(history));if(historyHash==null)historyHash=hash;else require(historyHash.equals(hash));
            require(jdbc.sql("SELECT count(*) FROM pinpop.paid_extraction_budget_windows").query(Integer.class).single()==0);
            String targetId=arm.path("targetId").asText();require(targetId.matches("[a-z0-9-]{1,100}"));
            jdbc.sql("COMMENT ON DATABASE pinpop IS 'pinpop-w5:"+campaign+":target32:"+targetId+"'").update();
            new JdbcAuthPersistenceAdapter(jdbc).ensureAndReadSubjectLookupSentinel(crypto.subjectLookupSentinel());
            for(int slot=0;slot<12;slot++){
                UUID owner=UUID.fromString(owners.get(slot));jdbc.sql("INSERT INTO pinpop.auth_users(id,status,created_at,updated_at)VALUES(:id,'ACTIVE',now(),now())").param("id",owner).update();
                byte[] lookup=new byte[32];Arrays.fill(lookup,(byte)(slot+1));
                jdbc.sql("INSERT INTO pinpop.auth_oauth_identities(id,user_id,provider,subject_lookup_hmac,subject_lookup_key_id,subject_ciphertext,subject_key_id,subject_nonce,created_at) VALUES(:id,:owner,'kakao',:lookup,'subject-lookup-v1',:cipher,'fixture',:nonce,now())").param("id",UUID.randomUUID()).param("owner",owner).param("lookup",lookup).param("cipher",new byte[16]).param("nonce",new byte[12]).update();
                jdbc.sql("INSERT INTO pinpop.auth_policy_acceptances(id,user_id,terms_version,privacy_version,acceptance_source,accepted_at)VALUES(:id,:owner,'pilot-terms-v1','pilot-privacy-v1','PINPOP_DIRECT',now())").param("id",UUID.randomUUID()).param("owner",owner).update();
            }
            UUID epoch=jdbc.sql("SELECT epoch FROM pinpop.place_runtime_state WHERE singleton").query(UUID.class).single();
            require(jdbc.sql("UPDATE pinpop.place_runtime_state SET producer_enabled=true WHERE singleton AND contract_profile='NAVER_V1'").update()==1);
            require(jdbc.sql("UPDATE pinpop.apify_run_capacity SET account_scope='w5_naver_v32',capacity=4,generation=1,activated_at=clock_timestamp() WHERE singleton").update()==1);
            require(jdbc.sql("UPDATE pinpop.apify_run_capacity SET dispatch_enabled=true WHERE singleton").update()==1);
            String vhost="/w5-"+arm.path("id").asText();require(rabbit.execInContainer("rabbitmqctl","add_vhost",vhost).getExitCode()==0);
            require(rabbit.execInContainer("rabbitmqctl","set_permissions","-p",vhost,rabbitUser,".*",".*",".*").getExitCode()==0);
            var row=new LinkedHashMap<String,Object>();row.put("id",arm.path("id").asText());row.put("targetId",targetId);row.put("database","pinpop");row.put("port",port);
            row.put("databaseOid",jdbc.sql("SELECT oid::bigint FROM pg_database WHERE datname=current_database()").query(Long.class).single());
            row.put("systemIdentifier",jdbc.sql("SELECT system_identifier::text FROM pg_control_system()").query(String.class).single());row.put("epoch",epoch.toString());row.put("vhost",vhost);row.put("ipcGeneration",rows.size()+1);
            row.put("cacheStateSha256",ComparisonRuntime.sha("{\"sourceContext\":0,\"sourceFlights\":0,\"publicPlaces\":0,\"publicObservations\":0}".getBytes(StandardCharsets.UTF_8)));rows.add(row);
            admins.add(Map.of("id",arm.path("id").asText(),"port",port,"database","pinpop","role","pinpop_migrator","password",password));
            evidence.add(Map.of("armId",arm.path("id").asText(),"historySha256",hash,"migrations",32,"repeatMigrations",0,"runtimeProvisionRuns",2,"catalog","Pass","initialBudgetRows",0,"containerId",pg.getContainerId()));
        }
        Path admin=directory.resolve("admin.json");ComparisonOwnedTargets.write(admin,Map.of("version",3,"campaign",campaign.toString(),"targets",admins));
        Path manifest=directory.resolve("manifest.json");require(Files.isRegularFile(manifest));
        var manifestNode=JSON.readTree(Files.readAllBytes(manifest));require(manifestNode.isArray()&&manifestNode.size()==35);
        Path psql=Path.of("/usr/lib/postgresql/16/bin/psql").toRealPath();
        var target=new LinkedHashMap<String,Object>();target.put("version",3);target.put("campaign",campaign.toString());target.put("owners",owners);target.put("proofDirectory",proof.toString());
        target.put("apiPort",58080);target.put("workerPort",58081);target.put("db",Map.of("role","pinpop_auth_runtime","password",runtimePassword));
        target.put("rabbit",Map.of("port",5672,"managementPort",15672,"username",rabbitUser,"password",rabbitPassword,"clusterName",clusterName));
        target.put("secrets",secrets);target.put("providerSettings",Map.of("actorBuild","0.0.798","actorMaxUsd","0.01","model","gemini-3.5-flash-lite"));
        target.put("sourceRef",source.ref());target.put("servicePolicy","pinpop-naver-service-policy-v1-v32");target.put("arms",rows);target.put("stateDirectory",state.toString());
        target.put("capacityScope","w5_naver_v32");target.put("capacityGeneration",1);target.put("planPath",planPath.toString());target.put("planSha256",ComparisonRuntime.sha(Files.readAllBytes(planPath)));
        target.put("manifest",Map.of("path",manifest.toString(),"sha256",ComparisonRuntime.sha(Files.readAllBytes(manifest)),"count",35));
        target.put("budgetCaps",Map.of("apify",100,"gemini",100,"kakao",1000,"naverLocal",3000,"naverGeocode",0,"tavilyBasicCredits",1000));
        target.put("admin",ComparisonOwnedTargets.artifact(admin));target.put("quotaCheckpoint",checkpoint.toString());target.put("sessionPaths",sessionPaths);
        target.put("psqlPath",psql.toString());target.put("psql",ComparisonOwnedTargets.artifact(psql));target.put("schemaHistorySha256",historyHash);
        source.assertUnchanged();
        ComparisonOwnedTargets.write(directory.resolve("migration-evidence.json"),Map.of("version",1,"method","actual-flyway-13-target32","sourceRef",target.get("sourceRef"),"targets",evidence,"providerCalls",0,
            "inputMethod","committed-git-blobs","inputs",source.files()));
        return target;
    }
    private String flyway(String jdbc,String action,boolean json)throws Exception {
        var args=new ArrayList<>(List.of("-url="+jdbc,"-user=pinpop_migrator","-password="+password,"-target=32"));if(json)args.add("-outputType=json");args.add(action);
        try(var flyway=new GenericContainer<>("flyway/flyway:13.0.0").withNetworkMode(network)
            .withCopyFileToContainer(MountableFile.forHostPath(source.directory().resolve("infra/postgresql/sql")),"/flyway/sql")
            .withCopyFileToContainer(MountableFile.forHostPath(source.directory().resolve("infra/postgresql/conf/flyway.conf")),"/flyway/conf/flyway.conf")
            .withCommand(args.toArray(String[]::new)).withStartupCheckStrategy(new OneShotStartupCheckStrategy().withTimeout(Duration.ofSeconds(120)))){
            flyway.start();return flyway.getLogs();
        }
    }
    private static void exec(GenericContainer<?> container,Map<String,String> env,String... command)throws Exception {
        var args=new ArrayList<String>(List.of("env"));env.forEach((key,value)->args.add(key+"="+value));args.addAll(List.of(command));require(container.execInContainer(args.toArray(String[]::new)).getExitCode()==0);
    }
    private interface Probe{boolean ready()throws Exception;}
    private static void await(Probe probe,int seconds)throws Exception{long deadline=System.nanoTime()+TimeUnit.SECONDS.toNanos(seconds);do{try{if(probe.ready())return;}catch(Exception ignored){}Thread.sleep(250);}while(System.nanoTime()<deadline);throw new IllegalStateException("owned target readiness unavailable");}
    private Path privateDirectory(String name)throws Exception{return Files.createDirectory(directory.resolve(name),PosixFilePermissions.asFileAttribute(PosixFilePermissions.fromString("rwx------")));}
    private static String key(){byte[] value=new byte[32];new java.security.SecureRandom().nextBytes(value);return Base64.getUrlEncoder().withoutPadding().encodeToString(value);}
    static void validateLivePlan(JsonNode plan){
        int count=plan.path("jobs").isArray()?plan.path("jobs").size():-1;
        require(count==99||count==105||count==210);
        int rows=count==99?33:35,repetitions=count==210?2:1;
        var arms=new ArrayList<Object>();var jobs=new ArrayList<Object>();
        for(int repetition=1;repetition<=repetitions;repetition++)for(int consumers:List.of(1,2,4)){
            String id="n"+consumers+"-a4-off-r"+repetition;
            arms.add(Map.of("id",id,"consumers",consumers,"apifyCap",4,"backlogCap",count==99?0:6,"cacheFlights",false,"repetition",repetition,"scenario","capacity","targetId","target-"+id));
            for(int i=0;i<rows;i++)jobs.add(Map.of("index",i,"resultProfile","NAVER_V1","ownerSlot",i%12,"armId",id,"ordinal",i,"offsetMs",i<10?0:(i-9)*5000));
        }
        require(plan.equals(JSON.valueToTree(Map.of("version",3,"arms",arms,"jobs",jobs))));
    }
    static Path captureLivePlan(SourceSnapshot source,byte[] bytes,Path output)throws Exception{
        source.assertUnchanged();validateLivePlan(JSON.readTree(bytes));
        Files.write(output,bytes,StandardOpenOption.CREATE_NEW);
        Files.setPosixFilePermissions(output,PosixFilePermissions.fromString("rw-------"));
        source.assertUnchanged();return output;
    }
    record SourceSnapshot(Path root,Path directory,String ref,List<Map<String,Object>> files){
        void assertUnchanged()throws Exception{
            require(ref.equals(new String(gitBytes(root,"rev-parse","HEAD"),StandardCharsets.UTF_8).strip()));
            require(gitBytes(root,"status","--porcelain=v1","--untracked-files=normal").length==0);
        }
    }
    static SourceSnapshot captureCommittedInputs(Path root,Path output)throws Exception{
        require(gitBytes(root,"status","--porcelain=v1","--untracked-files=normal").length==0);
        String ref=new String(gitBytes(root,"rev-parse","HEAD"),StandardCharsets.UTF_8).strip();require(ref.matches("[0-9a-f]{40}"));
        var snapshot=new SourceSnapshot(root,output,ref,new ArrayList<>());
        String tree=new String(gitBytes(root,"ls-tree","-rz","--full-tree",ref,"--","infra/postgresql/sql","infra/postgresql/runtime","infra/postgresql/conf/flyway.conf","infra/postgresql/tests/naver-service-policy-v32-catalog.sql"),StandardCharsets.UTF_8);
        require(!tree.isEmpty());Files.createDirectory(output);
        for(String entry:tree.split("\0")){
            int tab=entry.indexOf('\t');require(tab>0);String[] mode=entry.substring(0,tab).split(" ");String name=entry.substring(tab+1);
            require(mode.length==3&&Set.of("100644","100755").contains(mode[0])&&mode[1].equals("blob")&&mode[2].matches("[0-9a-f]{40}"));
            Path path=output.resolve(name).normalize();require(path.startsWith(output)&&!name.contains("\\"));
            byte[] bytes=gitBytes(root,"cat-file","blob",mode[2]);Files.createDirectories(path.getParent());Files.write(path,bytes,StandardOpenOption.CREATE_NEW);
            Files.setPosixFilePermissions(path,PosixFilePermissions.fromString(mode[0].equals("100755")?"rwxr-xr-x":"rw-r--r--"));
            snapshot.files().add(Map.of("path",name,"sha256",ComparisonRuntime.sha(bytes)));
        }
        for(String prefix:List.of("infra/postgresql/sql/","infra/postgresql/runtime/","infra/postgresql/conf/flyway.conf","infra/postgresql/tests/naver-service-policy-v32-catalog.sql"))
            require(snapshot.files().stream().anyMatch(file->file.get("path").toString().startsWith(prefix)));
        snapshot.assertUnchanged();return snapshot;
    }
    private static byte[] gitBytes(Path root,String... args)throws Exception{
        var command=new ArrayList<String>(List.of("/usr/bin/git","--no-pager","-C",root.toString()));command.addAll(List.of(args));
        var process=new ProcessBuilder(command).redirectError(ProcessBuilder.Redirect.DISCARD).start();
        byte[] bytes=process.getInputStream().readNBytes(16*1024*1024+1);
        if(bytes.length>16*1024*1024||!process.waitFor(5,TimeUnit.SECONDS)){process.destroyForcibly();throw new IOException("owned source lookup unavailable");}
        require(process.exitValue()==0);return bytes;
    }
    interface OwnedHandle{String id();void stop();boolean absent(String capturedId);}
    record CleanupResult(List<Map<String,Object>> observations,List<RuntimeException> failures){boolean complete(){return failures.isEmpty();}}
    static CleanupResult cleanupOwned(List<OwnedHandle> resources){
        var observations=new ArrayList<Map<String,Object>>();var failures=new ArrayList<RuntimeException>();
        for(int i=resources.size()-1;i>=0;i--){
            var resource=resources.get(i);var row=new LinkedHashMap<String,Object>();String id=resource.id();row.put("containerId",id);boolean absent=false;
            try{resource.stop();row.put("stop","returned");}catch(RuntimeException error){failures.add(error);row.put("stop",error.getClass().getName());}
            try{require(id!=null&&id.matches("[0-9a-f]{64}"));absent=resource.absent(id);if(!absent)throw new IllegalStateException("owned container remains");}
            catch(RuntimeException error){failures.add(error);row.put("verificationFailure",error.getClass().getName());}
            row.put("absent",absent);observations.add(row);
        }
        return new CleanupResult(observations,failures);
    }
    private static void require(boolean condition){if(!condition)throw new IllegalStateException("owned W5 preparation unconfirmed");}
    @Override public synchronized void close(){
        var handles=owned.stream().map(container->new OwnedHandle(){
            public String id(){return ownedIds.computeIfAbsent(container,GenericContainer::getContainerId);}
            public void stop(){container.close();}
            public boolean absent(String capturedId){try{org.testcontainers.DockerClientFactory.instance().client().inspectContainerCmd(capturedId).exec();return false;}
                catch(com.github.dockerjava.api.exception.NotFoundException missing){return true;}}
        }).map(handle->(OwnedHandle)handle).toList();
        var result=cleanupOwned(handles);
        try{ComparisonOwnedTargets.write(directory.resolve("owned-cleanup-"+(++cleanupAttempts)+".json"),Map.of("version",1,"status",result.complete()?"Complete":"UNKNOWN","containers",result.observations(),"providerCalls",0));}
        catch(Exception error){var failure=new IllegalStateException("owned cleanup evidence unavailable",error);result.failures().forEach(failure::addSuppressed);throw failure;}
        if(!result.complete()){var failure=new IllegalStateException("owned cleanup incomplete; preserve container identities and evidence");result.failures().forEach(failure::addSuppressed);throw failure;}
    }
}
