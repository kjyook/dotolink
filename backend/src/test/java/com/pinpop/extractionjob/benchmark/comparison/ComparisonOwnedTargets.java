package com.pinpop.extractionjob.benchmark.comparison;

import java.nio.file.*;
import java.nio.file.attribute.PosixFilePermissions;
import java.nio.charset.StandardCharsets;
import java.time.Instant;
import java.util.*;
import java.util.concurrent.TimeUnit;
import java.util.zip.CRC32;
import com.pinpop.auth.infrastructure.crypto.JdkAuthCrypto;
import com.pinpop.auth.infrastructure.persistence.JdbcAuthPersistenceAdapter;
import com.pinpop.placeidentity.application.port.in.*;
import static com.pinpop.placeidentity.application.port.in.NeutralPlaceContracts.*;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.jdbc.datasource.DriverManagerDataSource;
import org.testcontainers.postgresql.PostgreSQLContainer;
import org.testcontainers.rabbitmq.RabbitMQContainer;
import org.testcontainers.utility.MountableFile;
import tools.jackson.databind.*;

/** Owned, finite fixture resources only. A separate cluster keeps the real auth DB contract `pinpop`. */
public final class ComparisonOwnedTargets implements AutoCloseable {
    private static final ObjectMapper JSON=new ObjectMapper();
    private final List<PostgreSQLContainer> clusters=new ArrayList<>();
    private final RabbitMQContainer rabbit=new RabbitMQContainer("rabbitmq:4.1.4-management");
    public final Path directory;
    private final Path root;
    private final String password=UUID.randomUUID().toString(),runtimePassword=UUID.randomUUID().toString();
    public ComparisonOwnedTargets(Path root,Path directory){this.root=root;this.directory=directory;}
    public Map<String,Object> create(JsonNode plan,Path planPath)throws Exception {return create(plan,planPath,ComparisonFaultScripts.Case.NORMAL);}
    public Map<String,Object> create(JsonNode plan,Path planPath,ComparisonFaultScripts.Case fault)throws Exception {
        var campaign=UUID.randomUUID();var owners=new ArrayList<String>();var sessionPaths=new ArrayList<String>();
        var state=privateDirectory("state");var proof=privateDirectory("proof");
        for(int i=0;i<12;i++){owners.add(UUID.randomUUID().toString());var path=state.resolve("session-"+i+".json");write(path,Map.of("version",0,"ownerId",owners.get(i),"issueInFlight",false));sessionPaths.add(path.toString());}
        var checkpoint=state.resolve("quota.json");write(checkpoint,Map.of("version",3,"campaign",campaign.toString(),"armId",JSON.nullNode(),"windows",List.of()));
        Map<String,String> secrets=new TreeMap<>();for(String name:ComparisonRuntimeSettings.SECRET_PROPERTIES)secrets.put(name,name.endsWith("ACTIVE_KID")?"fixture":name.endsWith("KEY_V1")?key():"fixture="+key());
        var crypto=new JdkAuthCrypto(new JdkAuthCrypto.Configuration(secrets.get("PINPOP_AUTH_CREDENTIAL_DIGEST_KEYS"),"fixture",secrets.get("PINPOP_AUTH_BINDING_HMAC_KEYS"),"fixture",secrets.get("PINPOP_AUTH_SUBJECT_LOOKUP_KEY_V1"),secrets.get("PINPOP_AUTH_LOGIN_ATTEMPT_KEYS"),"fixture",secrets.get("PINPOP_AUTH_PII_KEYS"),"fixture",secrets.get("PINPOP_AUTH_RETRY_ENVELOPE_KEYS"),"fixture"));
        rabbit.start();String clusterName="pinpop-w5-"+campaign;require(rabbit.execInContainer("rabbitmqctl","set_cluster_name",clusterName).getExitCode()==0);
        var rows=new ArrayList<Object>();var admins=new ArrayList<Object>();String historyHash=null;
        for(var arm:plan.path("arms")){
            var pg=new PostgreSQLContainer("postgres:18.4-trixie").withDatabaseName("pinpop").withUsername("pinpop_migrator").withPassword(password).withEnv("PINPOP_AUTH_DB_PASSWORD",runtimePassword);
            clusters.add(pg);pg.start();var ds=new DriverManagerDataSource(pg.getJdbcUrl(),pg.getUsername(),pg.getPassword());var jdbc=JdbcClient.create(ds);
            var history=new ArrayList<Object>();
            try(var files=Files.list(root.resolve("infra/postgresql/sql"));var connection=ds.getConnection()){
                var selected=files.filter(p->p.getFileName().toString().matches("V[0-9]+__.*\\.sql")).filter(p->version(p)<=32).sorted(Comparator.comparingInt(ComparisonOwnedTargets::version)).toList();
                require(selected.size()==32);jdbc.sql("CREATE TABLE public.flyway_schema_history(version text,script text,checksum integer,success boolean NOT NULL)").update();
                for(int i=0;i<selected.size();i++){
                    Path p=selected.get(i);require(version(p)==i+1);String sql=Files.readString(p);try(var statement=connection.createStatement()){statement.execute(sql);}
                    var crc=new CRC32();sql.lines().forEach(line->crc.update(line.getBytes(StandardCharsets.UTF_8)));int checksum=(int)crc.getValue();
                    jdbc.sql("INSERT INTO public.flyway_schema_history VALUES(:version,:script,:checksum,true)").param("version",Integer.toString(i+1)).param("script",p.getFileName().toString()).param("checksum",checksum).update();
                    // Ordered objects match the exact actual catalog query in the Node preflight.
                    var h=new LinkedHashMap<String,Object>();h.put("version",i+1);h.put("script",p.getFileName().toString());h.put("checksum",checksum);h.put("success",true);history.add(h);
                }
            }
            String hash=ComparisonRuntime.sha(JSON.writeValueAsBytes(history));if(historyHash==null)historyHash=hash;else require(historyHash.equals(hash));
            pg.copyFileToContainer(MountableFile.forHostPath(root.resolve("infra/postgresql/runtime/provision-auth-runtime.sql")),"/tmp/w5-provision.sql");
            var provision=pg.execInContainer("psql","-X","-v","ON_ERROR_STOP=1","-U","pinpop_migrator","-d","pinpop","-f","/tmp/w5-provision.sql");require(provision.getExitCode()==0);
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
            jdbc.sql("UPDATE pinpop.place_runtime_state SET producer_enabled=true WHERE singleton AND contract_profile='NAVER_V1'").update();
            jdbc.sql("UPDATE pinpop.apify_run_capacity SET account_scope='w5_synthetic',capacity=:cap,generation=1,activated_at=clock_timestamp() WHERE singleton").param("cap",arm.path("apifyCap").asInt()).update();
            jdbc.sql("UPDATE pinpop.apify_run_capacity SET dispatch_enabled=true WHERE singleton").update();
            String vhost="/w5-"+arm.path("id").asText();require(rabbit.execInContainer("rabbitmqctl","add_vhost",vhost).getExitCode()==0);
            require(rabbit.execInContainer("rabbitmqctl","set_permissions","-p",vhost,rabbit.getAdminUsername(),".*",".*",".*").getExitCode()==0);
            var row=new LinkedHashMap<String,Object>();row.put("id",arm.path("id").asText());row.put("targetId",targetId);row.put("database","pinpop");
            row.put("databaseOid",jdbc.sql("SELECT oid::bigint FROM pg_catalog.pg_database WHERE datname=current_database()").query(Long.class).single());
            row.put("port",pg.getMappedPort(5432));row.put("systemIdentifier",jdbc.sql("SELECT system_identifier::text FROM pg_catalog.pg_control_system()").query(String.class).single());
            row.put("epoch",epoch.toString());row.put("vhost",vhost);row.put("ipcGeneration",rows.size()+1);row.put("cacheStateSha256",ComparisonRuntime.sha("{\"sourceContext\":0,\"sourceFlights\":0,\"publicPlaces\":0,\"publicObservations\":0}".getBytes(StandardCharsets.UTF_8)));rows.add(row);
            admins.add(Map.of("id",arm.path("id").asText(),"port",pg.getMappedPort(5432),"database","pinpop","role","pinpop_migrator","password",password));
        }
        var admin=directory.resolve("admin.json");write(admin,Map.of("version",3,"campaign",campaign.toString(),"targets",admins));
        Instant now=Instant.now().truncatedTo(java.time.temporal.ChronoUnit.MILLIS);
        var inputs=new ArrayList<Object>();for(int i=0;i<35;i++)inputs.add(Map.of("url",fault==ComparisonFaultScripts.Case.NORMAL?"https://www.instagram.com/p/Bench"+(i==4?"Address":i==5?"Empty":"Success")+String.format(Locale.ROOT,"%03d",i)+"/":ComparisonFaultScripts.source(fault,i),"rightsReference","synthetic-no-live-permission","rightsExpiresAt",now.plusSeconds(90000).toString()));
        var manifest=directory.resolve("manifest.json");write(manifest,inputs);
        var target=new LinkedHashMap<String,Object>();target.put("version",3);target.put("campaign",campaign.toString());target.put("owners",owners);target.put("proofDirectory",proof.toString());target.put("apiPort",port());int workerPort=port();while(workerPort==(int)target.get("apiPort"))workerPort=port();target.put("workerPort",workerPort);
        target.put("db",Map.of("role","pinpop_auth_runtime","password",runtimePassword));target.put("rabbit",Map.of("port",rabbit.getAmqpPort(),"managementPort",rabbit.getMappedPort(15672),"username",rabbit.getAdminUsername(),"password",rabbit.getAdminPassword(),"clusterName",clusterName));
        target.put("secrets",secrets);target.put("providerSettings",Map.of("actorBuild","0.0.798","actorMaxUsd","0.05","model","gemini-3.5-flash-lite"));target.put("sourceRef",sourceRef(root));target.put("servicePolicy","pinpop-naver-service-policy-v1-v32");
        // The closed fourteen-arm inventory is hashed, not repeated in every 16-KiB BIND.
        if(rows.size()>3){var armFile=directory.resolve("arm-targets.json");write(armFile,rows);var descriptor=new LinkedHashMap<String,Object>(artifact(armFile));descriptor.put("count",rows.size());target.put("arms",descriptor);}else target.put("arms",rows);
        target.put("stateDirectory",state.toString());target.put("capacityScope","w5_synthetic");target.put("capacityGeneration",1);target.put("planPath",planPath.toString());target.put("planSha256",ComparisonRuntime.sha(Files.readAllBytes(planPath)));target.put("manifest",Map.of("path",manifest.toString(),"sha256",ComparisonRuntime.sha(Files.readAllBytes(manifest)),"count",35));
        target.put("budgetCaps",Map.of("apify",100,"gemini",100,"kakao",1000,"naverLocal",3000,"naverGeocode",0,"tavilyBasicCredits",1000));target.put("admin",artifact(admin));target.put("quotaCheckpoint",checkpoint.toString());target.put("sessionPaths",sessionPaths);
        var psql=fixturePsql();target.put("psqlPath",psql.toString());target.put("psql",artifact(psql));target.put("schemaHistorySha256",historyHash);return target;
    }
    /** Original production check plus its exact catalog difference, with content-free output. */
    public Map<String,Object> sourceReadinessEvidence()throws Exception{
        var pg=clusters.getFirst();var data=new DriverManagerDataSource(pg.getJdbcUrl(),"pinpop_auth_runtime",runtimePassword);
        var type=com.pinpop.placeresolution.bootstrap.PlaceResolutionBootstrapConfiguration.class;
        var ready=type.getDeclaredMethod("sourceContextCacheSchemaReady",javax.sql.DataSource.class);ready.setAccessible(true);
        boolean originalReady=(Boolean)ready.invoke(null,data);
        var field=type.getDeclaredField("CACHE_PRIVILEGE_SQL");field.setAccessible(true);
        String sql=((String)field.get(null)).replace("select count(*) from difference","select object_kind,relation_name,column_name,privilege_type from difference order by 1,2,3,4");
        var requirement=new com.pinpop.placeresolution.bootstrap.database.SourceContextCacheSchemaRequirement();
        var columns=new ArrayList<com.pinpop.auth.bootstrap.database.AuthSchemaRequirement.ColumnPrivilege>(requirement.requiredColumnPrivileges());
        var differences=new ArrayList<Object>();
        try(var c=data.getConnection()){
            c.setAutoCommit(false);c.setReadOnly(true);var versions=new HashSet<String>();
            try(var q=c.createStatement();var rows=q.executeQuery("SELECT version FROM public.flyway_schema_history WHERE success")){while(rows.next())versions.add(rows.getString(1));}
            for(var v:requirement.requiredMigrationVersionedColumnPrivileges())if(versions.contains(v.activationMigrationVersion()))columns.add(v.columnPrivilege());
            try(var q=c.prepareStatement(sql)){
                q.setQueryTimeout(2);q.setArray(1,c.createArrayOf("text",requirement.requiredRelations().toArray(String[]::new)));
                q.setArray(2,c.createArrayOf("text",requirement.requiredTablePrivileges().stream().map(v->v.relation()+"|"+v.privilege()).toArray(String[]::new)));
                q.setArray(3,c.createArrayOf("text",columns.stream().map(v->v.relation()+"|"+v.column()+"|"+v.privilege()).distinct().toArray(String[]::new)));
                try(var rows=q.executeQuery()){while(rows.next()){require(differences.size()<32);differences.add(Map.of("kind",rows.getString(1),"relation",rows.getString(2),"column",rows.getString(3),"privilege",rows.getString(4)));}}
            }c.rollback();
        }
        return Map.of("originalCacheSchemaReady",originalReady,"catalogDifferences",differences,"targetVersion",32,"providerCalls",0);
    }
    public void verifyFiveReservationsOnly(){
        var pg=clusters.get(1);var data=new DriverManagerDataSource(pg.getJdbcUrl(),"pinpop_auth_runtime",runtimePassword);
        var jdbc=JdbcClient.create(data);var policy=new com.pinpop.paidadmission.domain.PaidAdmissionPolicy(true,20,1,12,100,100,1000,3000,0,1000);
        var original=new com.pinpop.paidadmission.infrastructure.persistence.JdbcPaidProviderBudget(jdbc,policy);
        var transaction=new org.springframework.transaction.support.TransactionTemplate(new org.springframework.jdbc.support.JdbcTransactionManager(data));
        var vector=new com.pinpop.paidadmission.application.port.out.PaidProviderBudget.Vector(1,1,0,30,0,10);
        for(int attempt=0;attempt<6;attempt++){boolean accepted=Boolean.TRUE.equals(transaction.execute(status->original.reserve(vector).accepted()));require(accepted==(attempt<5));}
        require(jdbc.sql("SELECT apify_used FROM pinpop.paid_extraction_budget_windows ORDER BY window_started_at DESC LIMIT 1").query(Integer.class).single()==100);
    }
    private static String sourceRef(Path root)throws Exception{
        var process=new ProcessBuilder("/usr/bin/git","-C",root.toString(),"rev-parse","HEAD").redirectError(ProcessBuilder.Redirect.DISCARD).start();
        require(process.waitFor(5,TimeUnit.SECONDS));String value=new String(process.getInputStream().readAllBytes(),StandardCharsets.UTF_8).strip();
        require(process.exitValue()==0&&value.matches("[0-9a-f]{40}"));return value;
    }
    private Path fixturePsql()throws Exception {
        Path docker=null;for(var entry:System.getenv("PATH").split(java.io.File.pathSeparator)){var p=Path.of(entry,"docker");if(Files.isExecutable(p)){docker=p.toRealPath();break;}}require(docker!=null);
        var process=new ProcessBuilder(docker.toString(),"context","inspect","--format","{{.Endpoints.docker.Host}}").redirectError(ProcessBuilder.Redirect.DISCARD).start();require(process.waitFor(5,TimeUnit.SECONDS));String endpoint=new String(process.getInputStream().readAllBytes(),StandardCharsets.UTF_8).strip();require(process.exitValue()==0&&endpoint.startsWith("unix://"));
        StringBuilder body=new StringBuilder("#!/bin/sh\n[ \"$PGHOST\" = 127.0.0.1 ] && [ \"$PGDATABASE\" = pinpop ] && [ \"$PGUSER\" = pinpop_migrator ] || exit 9\ncase \"$PGPORT\" in\n");
        for(var pg:clusters)body.append(pg.getMappedPort(5432)).append(") w5_container=").append(quote(pg.getContainerId())).append(";;\n");body.append("*) exit 9;;\nesac\nexec ").append(quote(docker.toString())).append(" --host ").append(quote(endpoint)).append(" exec -i -e PGHOST=127.0.0.1 -e PGPORT=5432 -e PGDATABASE -e PGUSER -e PGPASSWORD -e PGPASSFILE -e PGSSLMODE -e PGGSSENCMODE -e PGCONNECT_TIMEOUT -e PGAPPNAME -e PGOPTIONS \"$w5_container\" psql \"$@\"\n");
        var path=directory.resolve("psql");Files.createFile(path,PosixFilePermissions.asFileAttribute(PosixFilePermissions.fromString("rwx------")));Files.writeString(path,body);return path;
    }
    public static Map<String,Object> artifact(Path path)throws Exception{return Map.of("path",path.toString(),"sha256",ComparisonRuntime.sha(Files.readAllBytes(path)));}
    public static void write(Path path,Object value)throws Exception{Files.createFile(path,PosixFilePermissions.asFileAttribute(PosixFilePermissions.fromString("rw-------")));Files.write(path,JSON.writeValueAsBytes(value));}
    private Path privateDirectory(String name)throws Exception{return Files.createDirectory(directory.resolve(name),PosixFilePermissions.asFileAttribute(PosixFilePermissions.fromString("rwx------")));}
    private static String key(){byte[] bytes=new byte[32];new java.security.SecureRandom().nextBytes(bytes);return Base64.getUrlEncoder().withoutPadding().encodeToString(bytes);}
    private static int version(Path path){return Integer.parseInt(path.getFileName().toString().split("__")[0].substring(1));}
    private static int port()throws Exception{try(var socket=new java.net.ServerSocket(0)){return socket.getLocalPort();}}
    private static String quote(String text){return "'"+text.replace("'","'\\''")+"'";}
    private static void require(boolean value){if(!value)throw new IllegalStateException("owned fixture preparation unconfirmed");}
    @Override public void close(){for(var pg:clusters)pg.close();rabbit.close();}
}
