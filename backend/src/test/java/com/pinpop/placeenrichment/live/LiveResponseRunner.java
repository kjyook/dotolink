package com.pinpop.placeenrichment.live;

import com.pinpop.placeenrichment.application.port.out.*;
import com.pinpop.placeenrichment.domain.persistence.*;
import com.pinpop.placeenrichment.infrastructure.messaging.RabbitPlaceEnrichmentTopology;
import com.pinpop.placeenrichment.infrastructure.naver.*;
import com.pinpop.placeimage.bootstrap.worker.LocalLiveImageRuntime;
import com.pinpop.placeimage.infrastructure.codec.ProcessImageCodec;
import com.pinpop.placeimage.application.port.out.ImageAssetProcessor;
import com.pinpop.savedplacecard.integration.MapVisitPostgresFixture;
import java.math.BigDecimal;
import java.net.*;
import java.net.http.*;
import java.nio.file.*;
import java.nio.file.attribute.PosixFilePermissions;
import java.time.*;
import java.time.temporal.ChronoUnit;
import java.util.*;
import java.util.concurrent.*;
import java.util.function.Function;
import org.springframework.amqp.core.*;
import org.springframework.amqp.rabbit.connection.CachingConnectionFactory;
import org.springframework.amqp.rabbit.core.RabbitAdmin;
import org.springframework.jdbc.support.JdbcTransactionManager;
import org.testcontainers.rabbitmq.RabbitMQContainer;

/** Explicit test JavaExec only. Default/check never starts DB, browser or provider. */
public final class LiveResponseRunner {
 record Case(String id,LiveStoredInputs.Input input,Integer expectedPhotos,boolean unavailable) { }
 private LiveResponseRunner() { }
 public static void main(String[] args) {
  try {execute(args);}catch(Exception|AssertionError failure){System.err.println("Live response verification failed: "+failure.getClass().getSimpleName());System.exit(1);}
 }
 static void execute(String[] args)throws Exception {
  if(args.length==0||args.length==1&&args[0].equals("--check")) {
   try(var resource=LiveResponseRunner.class.getResourceAsStream("/naver-direct-live-response/plan.example.json")) {
    if(resource==null)throw new IllegalStateException("plan schema fixture missing");LiveRunPlan.parse(resource.readNBytes(65537),Instant.parse("2026-01-01T00:00:00Z"));
   }
   System.out.println("check only: configuration/plan schema present; provider=0, DB=0, browser=0; live L1-L5 Pending");return;
  }
  Path root=Path.of("..").toRealPath();
  if(args.length<=2&&args.length>=1&&args[0].equals("--offline")) {
   Path output=args.length==2?Path.of(args[1]):Path.of("/private/tmp/pinpop-live-offline-"+UUID.randomUUID());
   requirePrivateOutput(output);Files.createDirectory(output,PosixFilePermissions.asFileAttribute(PosixFilePermissions.fromString("rwx------")));
   try(var upstream=new LiveOfflineProvider()) {
    List<Case> cases=List.of(new Case("photos-0",new LiveStoredInputs.Input("합성검증카페 0호점","서울 성동구 예시로 1"),0,false),new Case("photos-1",new LiveStoredInputs.Input("합성검증카페 1호점","서울 성동구 예시로 2"),1,false),new Case("photos-3",new LiveStoredInputs.Input("합성검증카페 3호점","서울 성동구 예시로 4"),3,false),new Case("unavailable",new LiveStoredInputs.Input("합성검증카페 오류점","서울 성동구 예시로 9"),0,true));
    for(var item:cases)upstream.register(item.input(),item.expectedPhotos(),item.unavailable());
    run(root,output,cases,offlineSettings(),LiveStoredInputs.offlineProfiles(),upstream.direct,upstream::images,null,null,null,upstream,null);
   }return;
  }
  if(args.length==3&&args[0].equals("--live")) {
   Path path=Path.of(args[2]);var plan=LiveRunPlan.read(path,Instant.now());plan.authorize(root,path,args[1]);
   try(var ledger=LiveRunLedger.open(plan,root)) {
    var recovery=ledger.completedEvidence();var previous=recovery.collected();Path output=ledger.beginAttempt();
    try {
     var cases=plan.inputs.stream().filter(item->!previous.contains(item.id())).map(item->new Case(item.id(),item.stored(),null,false)).toList();
     if(cases.isEmpty()) {
      var receipt=reusedOnlyReceipt(recovery,plan.inputs.stream().map(LiveRunPlan.Input::id).toList());
      Files.writeString(output.resolve("receipt.json"),LiveRunPlan.JSON.writeValueAsString(receipt)+"\n",StandardOpenOption.CREATE_NEW,StandardOpenOption.WRITE);
      if(receipt.get("result").equals("FAILED"))throw new IllegalStateException("prior Native verification remains incomplete; collected cases are not repeated");
     } else {
      var configuration=new LiveConfiguration(plan); // Credentials follow the merged Terminal gate and exclusive durable lease.
      try(var naverThreads=new ThreadPoolExecutor(2,2,0,TimeUnit.SECONDS,new ArrayBlockingQueue<>(2),Thread.ofPlatform().daemon().name("naver-live-http-",0).factory(),new ThreadPoolExecutor.AbortPolicy())) {
      var direct=new NaverDirectObservationAdapter(new NaverPublicHttpTransport(naverThreads),new NaverPublicPlaceParser(),Clock.systemUTC());
      run(root,output,cases,configuration.settings,configuration.rights,direct,codec->(url,budget)->{ledger.reserveImage();return codec.fetchAndEncodeNaverDirect(url,budget);},configuration,plan,path,null,ledger);
      }
     }
    } catch(Exception|AssertionError failure) {
     if(!Files.exists(output.resolve("receipt.json")))Files.writeString(output.resolve("receipt.json"),LiveRunPlan.JSON.writeValueAsString(Map.of("schemaVersion","pinpop-live-response-receipt.v1","mode","LIVE","result","FAILED","phase","BEFORE_RUNTIME","failure",failure.getClass().getSimpleName(),"fixedInputCount",10,"externalProviderCalls",0,"cleanup","NO_RUNTIME_STARTED","cases",List.of()))+"\n",StandardOpenOption.CREATE_NEW,StandardOpenOption.WRITE);
     throw failure;
    } finally{ledger.finishAttempt(output);}
   }return;
  }

  throw new IllegalArgumentException("use --check, --offline [new-private-output], or --live record plan");
 }
 static Map<String,Object> reusedOnlyReceipt(LiveRunLedger.Completion recovery,List<String> fixed) {
  var receipt=new LinkedHashMap<String,Object>();receipt.put("schemaVersion","pinpop-live-response-receipt.v1");receipt.put("mode","LIVE");
  receipt.put("result",recovery.covers(fixed,List.of())?"PASS_PENDING_FINALIZATION":"FAILED");receipt.put("fixedInputCount",fixed.size());
  receipt.put("reusedCases",new TreeSet<>(recovery.collected()));receipt.put("reusedVerificationGaps",new TreeSet<>(recovery.gaps()));
  receipt.put("cases",List.of());receipt.put("externalProviderCalls",0);receipt.put("cleanup","NO_RUNTIME_STARTED");return receipt;
 }
 private static void requirePrivateOutput(Path output)throws Exception {
  LiveRunPlan.require(output.isAbsolute()&&output.normalize().equals(output)&&output.getParent().equals(Path.of("/private/tmp"))&&output.getFileName().toString().matches("pinpop-live-[a-z0-9-]+")&&!Files.exists(output,LinkOption.NOFOLLOW_LINKS));
 }
 private static void run(Path root,Path output,List<Case> cases,NeutralEnrichmentConfigurationPort settings,
   Map<com.pinpop.placeresolution.application.port.in.NeutralPlaceAccessUseCase.Source,com.pinpop.placeresolution.application.service.NeutralPlaceAccessService.Configuration> rights,
   DirectPlaceObservationPort direct,Function<ProcessImageCodec,ImageAssetProcessor> offlineImages,LiveConfiguration configuration,LiveRunPlan plan,Path planPath,LiveOfflineProvider offline,LiveRunLedger ledger)throws Exception {
  Instant started=Instant.now();long began=System.nanoTime();boolean live=plan!=null;long limit=live?Math.min(plan.maxSeconds*1000L,Duration.between(started,plan.deadline).toMillis()):240000;
  if(ledger!=null)limit=ledger.remainingMillis();
  var recovery=ledger==null?new LiveRunLedger.Completion(Set.of(),Set.of()):ledger.completedEvidence();
  List<Map<String,Object>> rows=new ArrayList<>(),expected=new ArrayList<>();var receipt=new LinkedHashMap<String,Object>();
  receipt.put("reusedCases",new TreeSet<>(recovery.collected()));receipt.put("reusedVerificationGaps",new TreeSet<>(recovery.gaps()));
  receipt.put("schemaVersion","pinpop-live-response-receipt.v1");receipt.put("mode",live?"LIVE":"OFFLINE");receipt.put("startedAt",started.toString());receipt.put("sourceHead",LiveRunPlan.command(root,List.of("git","rev-parse","HEAD")).strip());receipt.put("fixedInputCount",live?10:cases.size());receipt.put("attemptInputCount",cases.size());receipt.put("planSha256",live?plan.sha256:null);receipt.put("providerRequestIdsAvailable",false);receipt.put("cases",rows);receipt.put("cleanup","NOT_CONFIRMED");
  var cleanup=new LiveCleanup();Path objects=Files.createDirectory(output.resolve("objects"));boolean pass=false,attemptPass=false;var main=Thread.currentThread();
  var watchdog=Executors.newSingleThreadScheduledExecutor(Thread.ofPlatform().daemon().name("live-response-deadline-",0).factory());
  var alarm=watchdog.schedule(main::interrupt,Math.max(1,limit),TimeUnit.MILLISECONDS);
  try {
   if(ledger!=null)ledger.resourcesStarting();
   try(var ownedDb=cleanup.own(()->new MapVisitPostgresFixture(31));var ownedRabbit=cleanup.own(()->new RabbitMQContainer("rabbitmq:4.1.4-management"));var ownedHttps=cleanup.own(LiveHttpsOrigin::new)) {
    var db=ownedDb.value;var rabbit=ownedRabbit.value;var https=ownedHttps.value;
    rabbit.start();LiveBrowserPreview.bundle(root,output,https);
    var stored=new LiveStoredInputs(db,rights);var manager=new JdbcTransactionManager(db.runtimeData);
    var connections=new CachingConnectionFactory(rabbit.getHost(),rabbit.getAmqpPort());connections.setUsername(rabbit.getAdminUsername());connections.setPassword(rabbit.getAdminPassword());
    try {
     var admin=new RabbitAdmin(connections);for(var item:RabbitPlaceEnrichmentTopology.declarables().getDeclarables()) {
      if(item instanceof Exchange value)admin.declareExchange(value);else if(item instanceof org.springframework.amqp.core.Queue value)admin.declareQueue(value);else if(item instanceof Binding value)admin.declareBinding(value);
     }
     try(var ownedImages=cleanup.own(()->new LocalLiveImageRuntime(db.jdbc,manager,objects,https::object,offlineImages));var ownedWorker=cleanup.own(()->new LiveWorkerPipeline(stored,manager,settings,direct,ownedImages.value.collector,connections,live?configuration.tavily:null,live?configuration.model:null,NeutralEnrichmentUsageCostPort.unknown(),ledger));var ownedApi=cleanup.own(()->new LiveOwnerApi(stored,manager,ownedWorker.value.inputs,settings,ownedWorker.value.transactions,https.origin()));var ownedHttp=cleanup.own(()->HttpClient.newBuilder().sslContext(https.clientTls()).followRedirects(HttpClient.Redirect.NEVER).build())) {
      var images=ownedImages.value;var worker=ownedWorker.value;var api=ownedApi.value;var http=ownedHttp.value;
      try {
      https.backend(api.origin);List<Map<String,Object>> cards=new ArrayList<>();int totalCalls=0,totalImageCandidates=0;
      for(var item:cases) {
       var row=new LinkedHashMap<String,Object>();row.put("case",item.id());row.put("name",item.input().name());row.put("address",item.input().address());row.put("verification","FAILED");rows.add(row);
       ensureDeadline(began,limit);if(live)plan.assertIdentity(root,planPath);
       int mark=worker.measurements.mark(),downloadMark=images.downloadEncodeAttempts.get();long caseStarted=System.nanoTime();
       var saved=stored.save(item.input(),worker.scheduler);if(ledger!=null)ledger.bind(item.id(),worker.job(saved).id());try {worker.deliver(saved);var job=worker.job(saved);LiveRunPlan.require(job.terminal());
       totalCalls+=job.calls().size();LiveRunPlan.require(job.calls().size()<=16&&totalCalls<=cases.size()*16);
       byte[] detail=call(http,https.origin(),"/api/v2/saved-place-card-details/"+saved.cardId(),"GET",null,api.ownerToken(),200);
       byte[] query=LiveRunPlan.JSON.writeValueAsBytes(Map.of("cardIds",List.of(saved.cardId().toString())));
       byte[] metadata=call(http,https.origin(),"/api/v2/saved-place-card-images/query","POST",query,api.ownerToken(),200);
       var imageRow=LiveRunPlan.JSON.readTree(metadata).path("items").get(0);List<Map<String,Object>> photos=new ArrayList<>(),photoReport=new ArrayList<>();
       for(var image:imageRow.path("images")) {
        URI url=URI.create(image.path("url").asString());LiveRunPlan.require(url.getScheme().equals("https")&&url.getAuthority().equals(https.origin().getAuthority())&&url.getRawQuery()==null&&url.getPath().matches("/place-images/v1/[0-9a-f-]{36}\\.webp"));
        var response=http.send(HttpRequest.newBuilder(url).timeout(Duration.ofSeconds(5)).GET().build(),HttpResponse.BodyHandlers.ofByteArray());Path file=objects.resolve(url.getRawPath().substring(1));
        LiveRunPlan.require(response.statusCode()==200&&Arrays.equals(Files.readAllBytes(file),response.body()));String digest=LiveRunPlan.digest(response.body());
        photos.add(Map.of("id",image.path("id").asString(),"url",url.toString(),"sha256",digest));photoReport.add(Map.of("id",image.path("id").asString(),"storedPath",output.relativize(file).toString(),"sha256",digest,"bytes",response.body().length,"width",image.path("width").asInt(),"height",image.path("height").asInt()));
       }
       LiveRunPlan.require(photos.size()<=3&&(!live?photos.size()==item.expectedPhotos():true));
       int downloads=images.downloadEncodeAttempts.get()-downloadMark;totalImageCandidates+=downloads;LiveRunPlan.require(downloads<=8&&totalImageCandidates<=cases.size()*8);
       var snapshot=worker.transactions.read(()->worker.repository.snapshot(job.id()).orElseThrow());var result=snapshot.result();var displayed=new HashSet<UUID>();result.fields().values().forEach(field->displayed.addAll(field.factIds()));
       var facts=result.facts().stream().filter(fact->displayed.contains(fact.id())).map(fact->fact.value()).toList();var origins=result.citations().stream().map(citation->citation.sourceOrigin()).distinct().toList();
       row.put("jobId",job.id());row.put("jobStatus",job.status().name());row.put("reason",job.terminalReason()==null?null:job.terminalReason().name());row.put("elapsedMillis",Duration.ofNanos(System.nanoTime()-caseStarted).toMillis());row.put("facts",result.facts().stream().map(fact->Map.of("id",fact.id(),"field",fact.field().name(),"value",fact.value(),"citationIds",fact.citationIds())).toList());
       row.put("fieldStates",result.fields());row.put("citations",result.citations());row.put("photos",photoReport);row.put("imageStatus",imageRow.path("status").asString());row.put("imageAttempts",downloads);row.put("measurements",worker.measurements.since(mark));row.put("reservedUsd",job.calls().stream().map(NeutralEnrichmentCall::reservedUsd).reduce(BigDecimal.ZERO,BigDecimal::add));row.put("accountedUsdUpperBound",job.calls().stream().map(NeutralEnrichmentCall::accountedUsd).reduce(BigDecimal.ZERO,BigDecimal::add));row.put("actualUsd",null);row.put("actualCostStatus","UNKNOWN_UNPRICED_USAGE");
       long beforeObjects=countFiles(objects);int beforeCalls=job.calls().size(),beforeDownloads=images.downloadEncodeAttempts.get(),beforeMeasurements=worker.measurements.mark();worker.replay(saved);
       LiveRunPlan.require(beforeObjects==countFiles(objects)&&beforeCalls==worker.job(saved).calls().size()&&beforeDownloads==images.downloadEncodeAttempts.get()&&beforeMeasurements==worker.measurements.mark());
       call(http,https.origin(),"/api/v2/saved-place-card-details/"+saved.cardId(),"GET",null,null,401);call(http,https.origin(),"/api/v2/saved-place-card-details/"+saved.cardId(),"GET",null,api.otherToken(),404);
       call(http,https.origin(),"/api/v2/saved-place-card-images/query","POST",query,null,401);call(http,https.origin(),"/api/v2/saved-place-card-images/query","POST",query,api.otherToken(),404);
       cards.add(Map.of("key",item.id(),"cardId",saved.cardId(),"dataEpoch",saved.epoch(),"label",item.input().name()));expected.add(Map.of("key",item.id(),"cardId",saved.cardId().toString(),"photos",photos,"facts",facts,"origins",origins,"requireSources",!live&&!item.unavailable()));row.put("verification","PASS");row.put("replayAdditionalCalls",0);
       } finally {
        row.put("measurements",worker.measurements.since(mark));row.put("imageAttempts",images.downloadEncodeAttempts.get()-downloadMark);
        try{var current=worker.job(saved);row.put("jobId",current.id());row.put("jobStatus",current.status().name());row.put("reason",current.terminalReason()==null?null:current.terminalReason().name());row.put("calls",LiveRunPlan.JSON.readTree(new com.pinpop.placeenrichment.infrastructure.persistence.NeutralEnrichmentJsonCodec().writeCalls(current.calls())));row.put("ledgerStatus","OBSERVED_DURABLE");}
        catch(RuntimeException unavailable){row.put("ledgerStatus","UNKNOWN");row.put("verification","FAILED");}
       }
      }
      receipt.put("reservedProviderCalls",totalCalls);receipt.put("imageAttempts",totalImageCandidates);receipt.put("workerAcknowledgements",worker.acknowledgements.get());
      if(offline!=null){receipt.put("externalProviderCalls",0);receipt.put("loopbackLogicalGets",offline.logicalGets.get());receipt.put("loopbackPhysicalGets",offline.physicalGets.get());receipt.put("loopbackImageGets",offline.imageGets.get());}
      https.bootstrap(LiveRunPlan.JSON.writeValueAsBytes(Map.of("origin",https.origin().toString(),"accessToken",api.ownerToken(),"principalEpoch",1,"cards",cards)));
      ensureDeadline(began,limit);boolean nativePass=LiveBrowserPreview.capture(root,output,https,expected,limit-Duration.ofNanos(System.nanoTime()-began).toMillis());receipt.put("nativePreview",nativePass?"PASS":"FAILED");
      attemptPass=nativePass&&rows.size()==cases.size()&&rows.stream().allMatch(row->"PASS".equals(row.get("verification")));
      pass=attemptPass&&(!live||recovery.covers(plan.inputs.stream().map(LiveRunPlan.Input::id).toList(),rows.stream().map(row->row.get("case").toString()).toList()));
      // Actual registered object files must all belong to the API's committed current sets.
      long referenced=rows.stream().mapToLong(row->((List<?>)row.get("photos")).size()).sum();LiveRunPlan.require(referenced==countFiles(objects));
      } finally{alarm.cancel(true);Thread.interrupted();}
     }
    } finally{cleanup.close(connections::destroy);}
    alarm.cancel(true);Thread.interrupted();
   }
   LiveRunPlan.require(System.nanoTime()-began<=TimeUnit.MILLISECONDS.toNanos(limit+30000));
   LiveRunPlan.require(cleanup.confirmed());
  } catch(Exception|AssertionError failure){pass=false;attemptPass=false;if(failure instanceof LiveCleanup.Unconfirmed)cleanup.unconfirmed();receipt.put("failure",failure.getClass().getSimpleName());throw failure;}
  finally {
   alarm.cancel(true);watchdog.shutdownNow();Thread.interrupted();receipt.put("cleanup",cleanup.confirmed()?"CLOSED_OWN_DB_QUEUE_API_TLS_BROWSER_SESSIONS":"UNCONFIRMED");
   var observed=rows.stream().map(row->row.get("case")).toList();for(var item:cases)if(!observed.contains(item.id()))rows.add(new LinkedHashMap<>(Map.of("case",item.id(),"name",item.input().name(),"address",item.input().address(),"verification","NOT_ATTEMPTED")));
   if(ledger!=null)receipt.put("cumulativeExecutionLedger",ledger.summary());
   receipt.put("knownReservedProviderCalls",rows.stream().filter(row->row.get("calls") instanceof tools.jackson.databind.JsonNode).mapToInt(row->((tools.jackson.databind.JsonNode)row.get("calls")).size()).sum());
   receipt.put("unknownLedgerCases",rows.stream().filter(row->!"OBSERVED_DURABLE".equals(row.get("ledgerStatus"))&&!"NOT_ATTEMPTED".equals(row.get("verification"))).count());
   receipt.put("jobStatusCounts",rows.stream().filter(row->row.get("jobStatus")!=null).collect(java.util.stream.Collectors.groupingBy(row->row.get("jobStatus").toString(),TreeMap::new,java.util.stream.Collectors.counting())));
   receipt.put("attemptVerification",attemptPass&&cleanup.confirmed()?"PASS":"FAILED");
   receipt.put("result",pass?(ledger==null?"PASS":"PASS_PENDING_FINALIZATION"):"FAILED");receipt.put("finishedAt",Instant.now().toString());receipt.put("elapsedMillis",Duration.ofNanos(System.nanoTime()-began).toMillis());receipt.put("retained","own WebP files, screenshots, sanitized receipt only; no provider HTML, original image URLs, prompt or credentials");
   Files.writeString(output.resolve("receipt.json"),LiveRunPlan.JSON.writeValueAsString(receipt)+"\n",StandardOpenOption.CREATE_NEW,StandardOpenOption.WRITE);
  }
  if(!pass)throw new IllegalStateException("native storage verification failed");
  System.out.println((live?"LIVE":"OFFLINE")+" verification complete; inputs="+cases.size()+"; artifacts="+output);
 }
 static void ensureDeadline(long began,long millis){LiveRunPlan.require(!Thread.currentThread().isInterrupted()&&System.nanoTime()-began<TimeUnit.MILLISECONDS.toNanos(millis));}
 private static long countFiles(Path root)throws Exception{try(var paths=Files.walk(root)){return paths.filter(Files::isRegularFile).count();}}
 static byte[] call(HttpClient http,URI origin,String path,String method,byte[] body,String token,int expected)throws Exception {
  var builder=HttpRequest.newBuilder(origin.resolve(path)).timeout(Duration.ofSeconds(20)).header("X-PinPop-Place-Contract","neutral-v2").header("X-PinPop-Enrichment-Projection","naver-direct-v1");
  if(token!=null)builder.header("Authorization","Bearer "+token);if(body!=null)builder.header("Content-Type","application/json");
  var response=http.send(builder.method(method,body==null?HttpRequest.BodyPublishers.noBody():HttpRequest.BodyPublishers.ofByteArray(body)).build(),HttpResponse.BodyHandlers.ofByteArray());
  LiveRunPlan.require(response.statusCode()==expected&&response.headers().firstValue("Cache-Control").orElse("").contains("no-store"));return response.body();
 }
 static NeutralEnrichmentConfigurationPort offlineSettings() {
  Instant now=Instant.now().truncatedTo(ChronoUnit.SECONDS);var profiles=List.of(new EnrichmentSourceProfile(EnrichmentSourceProfile.Source.NAVER_PUBLIC_HTML,"offline","offline","local-preview","synthetic-loopback-only","a".repeat(64),now.minusSeconds(60),now.plusSeconds(3600),now.plusSeconds(7200),"delete-disposable-database",Arrays.stream(EnrichmentSourceProfile.Capability.values()).sorted(Comparator.comparing(Enum::name)).toList(),List.of("address","businessHours","category","keywords","menus","name","parking","photoCandidates","prices"),List.of("address","name"),List.of("description","keywords")));
  var caps=new EnumMap<NeutralEnrichmentCall.Operation,BigDecimal>(NeutralEnrichmentCall.Operation.class);for(var op:NeutralEnrichmentCall.Operation.values())if(op.paid())caps.put(op,new BigDecimal("0.01"));
  var budget=new NeutralEnrichmentBudget("budget.v1","synthetic-offline-price",now.plusSeconds(3600),new BigDecimal("0.5"),caps,"gemini-3.5-flash-lite",8192,"MINIMAL");
  return new NeutralEnrichmentConfigurationPort(){public boolean admissionEnabled(){return true;}public boolean workerEnabled(){return true;}public boolean queryEnabled(){return true;}public List<EnrichmentSourceProfile> profiles(){return profiles;}public Optional<NeutralEnrichmentBudget> budget(){return Optional.of(budget);}};
 }
}
