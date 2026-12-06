package com.pinpop.placeenrichment.bootstrap.worker;
import static org.assertj.core.api.Assertions.*;
import java.io.*;
import java.net.*;
import java.net.http.*;
import java.nio.charset.StandardCharsets;
import java.nio.file.*;
import java.time.*;
import java.time.temporal.ChronoUnit;
import java.util.*;
import com.pinpop.placeenrichment.infrastructure.tavily.*;
import com.pinpop.modelinference.application.port.in.*;
import com.pinpop.providerconcurrency.application.port.in.*;
import java.util.concurrent.atomic.*;
import java.util.function.Supplier;
import java.math.BigDecimal;
import com.sun.net.httpserver.HttpServer;
import com.pinpop.placeenrichment.application.port.in.consume.*;
import com.pinpop.placeenrichment.application.port.in.scheduling.ScheduleNeutralEnrichmentUseCase;
import com.pinpop.placeenrichment.application.port.out.*;
import com.pinpop.placeenrichment.application.port.out.persistence.*;
import com.pinpop.placeenrichment.application.service.consumer.*;
import com.pinpop.placeenrichment.application.service.outbox.NeutralEnrichmentOutboxRelayService;
import com.pinpop.placeenrichment.application.service.scheduling.ScheduleNeutralEnrichmentService;
import com.pinpop.placeenrichment.application.service.query.ReadNeutralEnrichmentService;
import com.pinpop.placeenrichment.bootstrap.database.NeutralEnrichmentCatalogReadiness;
import com.pinpop.placeenrichment.domain.persistence.*;
import com.pinpop.placeenrichment.domain.mapfirst.NaverDirectIdentity;
import com.pinpop.placeenrichment.infrastructure.persistence.*;
import com.pinpop.placeenrichment.infrastructure.naver.*;
import com.pinpop.placeenrichment.infrastructure.messaging.*;
import com.pinpop.placeenrichment.worker.consumer.*;
import com.pinpop.placeenrichment.worker.messaging.*;
import com.pinpop.placeidentity.application.service.NeutralEnrichmentInputService;
import com.pinpop.placeidentity.infrastructure.JdbcNeutralEnrichmentInputStore;
import com.pinpop.placeimage.application.port.in.ReadNeutralPlaceImagesUseCase;
import com.pinpop.placeimage.bootstrap.worker.NeutralImageCollectionAdapter;
import com.pinpop.placeimage.bootstrap.database.NeutralImageTransactions;
import com.pinpop.placeimage.infrastructure.persistence.JdbcNeutralImageRepository;
import com.pinpop.placeimage.infrastructure.codec.ProcessImageCodec;
import com.pinpop.providerconcurrency.application.service.*;
import com.pinpop.savedplacecard.integration.*;
import com.pinpop.savedplacecard.application.port.in.query.*;
import com.pinpop.savedplacecard.application.port.in.query.imagesv1.*;
import com.pinpop.savedplacecard.application.service.neutral.*;
import com.pinpop.savedplacecard.bootstrap.neutral.TransactionTemplateNeutralPlaceTransactions;
import com.pinpop.savedplacecard.infrastructure.neutral.JdbcNeutralImageOwnerStore;
import com.pinpop.savedplacecard.api.query.*;
import com.pinpop.savedplacecard.api.query.imagesv1.PlaceImageBatchController;
import org.junit.jupiter.api.*;
import org.springframework.jdbc.support.JdbcTransactionManager;
import org.springframework.transaction.support.*;
import org.springframework.amqp.core.*;
import org.springframework.amqp.rabbit.connection.CachingConnectionFactory;
import org.springframework.amqp.rabbit.core.RabbitAdmin;
import org.springframework.beans.factory.support.StaticListableBeanFactory;
import org.springframework.test.web.servlet.*;
import org.springframework.test.web.servlet.setup.MockMvcBuilders;
import org.springframework.test.web.servlet.request.MockMvcRequestBuilders;
import org.springframework.test.util.ReflectionTestUtils;
import org.springframework.security.authentication.UsernamePasswordAuthenticationToken;
import org.testcontainers.rabbitmq.RabbitMQContainer;
import tools.jackson.databind.json.JsonMapper;
import java.util.concurrent.*;
import com.pinpop.placeenrichment.application.service.scheduling.ScheduleSharedEnrichmentService;
import com.pinpop.placeenrichment.application.service.query.*;
import com.pinpop.placeenrichment.application.service.outbox.SharedEnrichmentOutboxRelayService;
import com.pinpop.placeidentity.application.service.SharedPlaceInputService;
import com.pinpop.placeidentity.infrastructure.JdbcSharedPlaceInputStore;
import com.pinpop.placeimage.application.port.in.SharedPlaceImageWorkerUseCase;
import com.pinpop.placeimage.infrastructure.storage.*;
import com.pinpop.savedplacecard.api.SharedSavedPlaceEnrichmentController;
/** Actual V37 save/outbox/Rabbit/Worker/joint model adapter/local objects/owner HTTP, with legacy NULL execution compatibility. */
class SharedEnrichmentFlowIntegrationTest {
 static final JsonMapper JSON=JsonMapper.builder().build();
 @org.junit.jupiter.params.ParameterizedTest @org.junit.jupiter.params.provider.CsvSource({"false,false,false,NONE,16","true,false,false,NONE,16","false,true,false,NONE,16","false,false,true,NONE,16","false,false,false,MOBILE,16","false,false,false,SEARCH,16","false,false,false,V3,16","false,false,false,V4,16","false,false,false,MALFORMED,16","false,true,false,MALFORMED,16","false,false,false,NONE,0","false,false,false,NONE,1","false,false,false,NONE,3","false,false,false,SUMMARY_ONLY,0"})
 void realSaveAndJoinedOwnerObserveTextBeforePhotosAndKeepPhotosWhenRefreshFails(boolean legacy,boolean missingParking,boolean missingPrice,String rawMode,int keywordCount)throws Exception{
  boolean originalMinimal=rawMode.equals("V4"),originalJoint=rawMode.equals("V3"),rawResponse=rawMode.equals("MOBILE")||rawMode.equals("SEARCH");
  try(var db=NaverDirectEnrichmentFlowIntegrationTest.currentDatabase(48);var save=new NaverEnrichmentSaveFixture(db,true);var second=new NaverEnrichmentSaveFixture(db,save,true);var rabbit=new RabbitMQContainer("rabbitmq:4.1.4-management");var http=localHttp();var codec=new ProcessImageCodec();var concurrency=new BoundedProviderConcurrencyCoordinator(ProviderConcurrencyMode.PROVIDER_SCOPED,ignored->{})){
   rabbit.start();var connections=new CachingConnectionFactory(rabbit.getHost(),rabbit.getAmqpPort());connections.setUsername(rabbit.getAdminUsername());connections.setPassword(rabbit.getAdminPassword());
   var admin=new RabbitAdmin(connections);for(var item:RabbitPlaceEnrichmentTopology.declarables().getDeclarables()){if(item instanceof Exchange exchange)admin.declareExchange(exchange);else if(item instanceof org.springframework.amqp.core.Queue queue)admin.declareQueue(queue);else if(item instanceof Binding binding)admin.declareBinding(binding);}
   var manager=new JdbcTransactionManager(db.runtimeData);var template=new TransactionTemplate(manager);var store=new JdbcSharedEnrichmentStore(db.jdbc).withReadDataSource(db.runtimeData);
   NeutralEnrichmentTransactions tx=new NeutralEnrichmentTransactions(){public <T>T read(Supplier<T> work){return template.execute(st->work.get());}public <T>T write(Supplier<T> work){return template.execute(st->work.get());}};
   var policy=new SharedEnrichmentJsonCodec().readPolicy(new String(Objects.requireNonNull(getClass().getResourceAsStream("/place-enrichment/shared-v1/presets/team-shared-v1.json")).readAllBytes(),StandardCharsets.UTF_8));
   db.adminTx.execute(st->{var registry=new JdbcSharedUsePolicyState(db.admin);registry.prepare(0,policy);registry.activate(0,policy.digest());return true;});
   var ceilings=new EnumMap<NeutralEnrichmentCall.Operation,BigDecimal>(NeutralEnrichmentCall.Operation.class);for(var op:NeutralEnrichmentCall.Operation.values())if(op.paid())ceilings.put(op,new BigDecimal("0.01"));
   var budget=new NeutralEnrichmentBudget("budget.v1","synthetic-price",Instant.now().plusSeconds(3600).truncatedTo(ChronoUnit.SECONDS),new BigDecimal("0.50"),ceilings,"gemini-3.5-flash-lite",8192,"MINIMAL");
   var config=new SharedEnrichmentConfiguration(){public boolean queryEnabled(){return true;}public boolean admissionEnabled(){return true;}public boolean workerEnabled(){return true;}public boolean imageCollectionEnabled(){return true;}public List<SharedEnrichmentSourceProfile> profiles(){return policy.sources();}public Optional<SharedUsePolicy> policy(){return Optional.of(policy);}public Optional<NeutralEnrichmentBudget> budget(){return Optional.of(budget);}};
   var inputs=new SharedPlaceInputService(new JdbcSharedPlaceInputStore(db.jdbc),new SharedQueryInputPolicy(config,true),Clock.systemUTC());
   var scheduler=new ScheduleSharedEnrichmentService(store,config,inputs,new JdbcNeutralEnrichmentAdmission(db.jdbc));
   db.jdbc.sql("update pinpop.shared_place_enrichment_cleanup set worker_admission_ready=true,supervised_at=clock_timestamp(),cleaned_at=clock_timestamp() where image_id is null").update();
   var saved=save.saveShared(scheduler,UUID.randomUUID().toString());
   // This existing matrix verifies historical photo semantics across text/parser pins.
   db.admin.sql("update pinpop.shared_place_enrichment_jobs set photo_execution_policy=null,job_kind=null,reused_snapshot_id=null,processing_deadline=requested_at+interval '300 seconds'").update();
   // Simulate a pending pre-V36 row. Runtime cannot rewrite the saved execution pin.
   if(legacy)db.admin.sql("update pinpop.shared_place_enrichment_jobs set execution_profile=null").update();
   if(originalMinimal)db.admin.sql("update pinpop.shared_place_enrichment_jobs set execution_profile='naver-direct-joint.v2'").update();
   if(originalJoint)db.admin.sql("update pinpop.shared_place_enrichment_jobs set execution_profile='naver-direct-joint.v1'").update();
   var joined=second.saveShared(scheduler,UUID.randomUUID().toString());assertThat(saved.placeId()).isEqualTo(joined.placeId());assertThat(db.count("shared_place_enrichment_jobs")).isOne();
   UUID epoch=saved.dataEpoch(),place=saved.placeId();var job=store.active(place).orElseThrow();assertThat(job.executionProfile()).isEqualTo(legacy?null:originalJoint?SharedJointExecution.LEGACY_PROFILE:originalMinimal?SharedJointExecution.MINIMAL_PROFILE:SharedJointExecution.PROFILE);
   Path objects=Files.createTempDirectory("pinpop-shared-flow-").toRealPath();var writer=new LocalSharedImageObjectStore(objects,SharedImageWorkloadCredentials.Role.WORKER_WRITE);var objectReader=new LocalSharedImageObjectStore(objects,SharedImageWorkloadCredentials.Role.API_READ);
   var reader=new com.pinpop.placeenrichment.application.service.query.ReadSharedEnrichmentService(store,store,config,objectReader::ready);
   var service=new SharedSavedPlaceEnrichmentService(new TransactionTemplateNeutralPlaceTransactions(manager),new JdbcNeutralImageOwnerStore(db.jdbc),save.access(),reader,scheduler);
   var beans=new StaticListableBeanFactory();beans.addBean("shared",service);var imageBeans=new StaticListableBeanFactory();
   var controller=new SharedSavedPlaceEnrichmentController(beans.getBeanProvider(SharedSavedPlaceEnrichmentUseCase.class),new org.springframework.mock.env.MockEnvironment().withProperty("PINPOP_NATIVE_API_PUBLIC_ORIGIN","https://api.example.test"),imageBeans.getBeanProvider(com.pinpop.placeimage.application.port.in.ReadSharedImageObjectUseCase.class));
   var mvc=MockMvcBuilders.standaloneSetup(controller).build();var server=HttpServer.create(new InetSocketAddress("127.0.0.1",0),0);var threads=Executors.newVirtualThreadPerTaskExecutor();server.setExecutor(threads);URI origin=URI.create("http://127.0.0.1:"+server.getAddress().getPort());
   var calls=new AtomicInteger();var modelCalls=new AtomicInteger();var priceContextRequests=new AtomicInteger();var searches=new AtomicInteger();var extracts=new AtomicInteger();var images=new AtomicInteger();var failImages=new AtomicBoolean();var files=new TreeMap<String,byte[]>();var reached=new CountDownLatch(1);var release=new CountDownLatch(1);
   String raw="<html>RAW_FIXTURE 샘플카페 서울 세종대로 1 합성 라떼6000 매일 09:00-21:00 건물 뒤 주차장 이용<img src=\"https://images.example.org/raw-first.jpg\"></html>";
   String html=rawMode.equals("SEARCH")?raw:JointFlowModelFixture.search(!missingParking,!missingPrice);
   server.createContext("/naver",e->{calls.incrementAndGet();respond(e,200,html.getBytes(StandardCharsets.UTF_8),"text/html");});
   byte[] mobile=(rawMode.equals("MOBILE")?raw:(!legacy&&!originalJoint&&!originalMinimal?ReviewFlowModelFixture.mobile(JointFlowModelFixture.mobile(!missingParking,!missingPrice)):JointFlowModelFixture.mobile(!missingParking,!missingPrice))).getBytes(StandardCharsets.UTF_8);
   server.createContext("/restaurant/101/home",e->{calls.incrementAndGet();respond(e,200,mobile,"text/html;charset=UTF-8");});
   server.createContext("/model",e->{modelCalls.incrementAndGet();var input=JSON.readTree(e.getRequestBody().readAllBytes());assertThat(input.toString()).doesNotContain("privateNote","PRIVATE_NAME_SENTINEL","sourceInformation","photoCandidates");if(!rawResponse)assertThat(input.toString()).doesNotContain("images.example.org");
       if(missingPrice&&input.has("missingFields")){
           assertThat(input.required("missingFields").toString()).isEqualTo("[\"PRICE\"]");
           var menus=input.required("selectedMenus");assertThat(menus.size()).isOne();assertThat(menus.get(0).required("name").asString()).isEqualTo("합성 라떼");
           assertThat(menus.get(0).has("ref")).isFalse();priceContextRequests.incrementAndGet();
       }
       boolean currentPolicy=input.path("keywordPolicyVersion").asString().equals("naver-written-review-keywords.v4");
       boolean hasReviews=false;for(var document:input.path("documents"))if(document.path("reviewMaterial").path("visitorReviews").size()>0)hasReviews=true;
       String reply=rawMode.equals("MALFORMED")?malformedReply(input):currentPolicy?(input.has("missingFields")||hasReviews&&!rawResponse?ReviewFlowModelFixture.reply(input,rawMode.equals("SUMMARY_ONLY")?-1:keywordCount):ReviewFlowModelFixture.practicalReply(input)):JointFlowModelFixture.reply(input);
       respond(e,200,reply.getBytes(StandardCharsets.UTF_8),"application/json");});
   String web=missingPrice?"샘플카페 방문 후기. 합성 라떼 6500":"샘플카페 방문 후기. 주차 불가";
   if(rawMode.equals("MALFORMED"))web+="\n로그인 이용약관 개인정보처리방침";
   final String webBody=web;
   server.createContext("/search",e->{searches.incrementAndGet();var input=JSON.readTree(e.getRequestBody().readAllBytes());assertThat(input.path("max_results").asInt()).isEqualTo(10);assertThat(input.path("query").asString()).contains(missingPrice?"가격":"주차").doesNotContain("운영시간");respond(e,200,JSON.writeValueAsBytes(Map.of("results",List.of(Map.of("url","https://blog.naver.com/fixture/123","title",missingPrice?"샘플카페 메뉴 가격":"샘플카페 주차 안내","content",webBody,"score",0.9)),"usage",Map.of("credits",1))),"application/json");});
   server.createContext("/extract",e->{extracts.incrementAndGet();respond(e,200,JSON.writeValueAsBytes(Map.of("results",List.of(Map.of("url","https://blog.naver.com/fixture/123","raw_content",webBody)),"failed_results",List.of(),"usage",Map.of("credits",1))),"application/json");});
   server.createContext("/image",e->{images.incrementAndGet();var img=new java.awt.image.BufferedImage(640,480,java.awt.image.BufferedImage.TYPE_INT_RGB);var g=img.createGraphics();g.setColor(new java.awt.Color(e.getRequestURI().getQuery().hashCode()));g.fillRect(0,0,640,480);g.dispose();var out=new ByteArrayOutputStream();javax.imageio.ImageIO.write(img,"png",out);respond(e,200,out.toByteArray(),"image/png");});
   server.createContext("/api/",e->{try{var request=MockMvcRequestBuilders.post(e.getRequestURI()).content(e.getRequestBody().readAllBytes()).contentType("application/json").header("X-PinPop-Place-Contract","neutral-v2").header("X-PinPop-Enrichment-Contract",Optional.ofNullable(e.getRequestHeaders().getFirst("X-PinPop-Enrichment-Contract")).orElse("shared-place-v1")).principal(new UsernamePasswordAuthenticationToken(new PlaceImageBatch.Principal(UUID.fromString(e.getRequestHeaders().getFirst("X-Fixture-Owner"))),null,List.of()));var result=mvc.perform(request).andReturn();if(result.getRequest().isAsyncStarted()){result.getAsyncResult(5000);result=mvc.perform(MockMvcRequestBuilders.asyncDispatch(result)).andReturn();}var response=result.getResponse();e.getResponseHeaders().set("Cache-Control",response.getHeader("Cache-Control"));respond(e,response.getStatus(),response.getContentAsByteArray(),response.getContentType());}catch(Exception failure){respond(e,500,new byte[0],"text/plain");}});server.start();
   DirectPlaceObservationPort direct=new DirectPlaceObservationPort(){public com.pinpop.placeenrichment.domain.mapfirst.NaverPlaceObservation observe(com.pinpop.placeenrichment.domain.mapfirst.MapFirstSourceSelection.TargetProfile target,Set<String> fields,Duration remaining,NeutralEnrichmentCallAccess.Reservation reservation){return observe(target,fields,remaining,reservation,com.pinpop.placeenrichment.domain.mapfirst.NaverParserVersion.V2);}public com.pinpop.placeenrichment.domain.mapfirst.NaverPlaceObservation observe(com.pinpop.placeenrichment.domain.mapfirst.MapFirstSourceSelection.TargetProfile target,Set<String> fields,Duration remaining,NeutralEnrichmentCallAccess.Reservation reservation,com.pinpop.placeenrichment.domain.mapfirst.NaverParserVersion version){try{assertThat(TransactionSynchronizationManager.isActualTransactionActive()).isFalse();assertThat(version).isEqualTo(com.pinpop.placeenrichment.domain.mapfirst.NaverParserVersion.V2);reservation.beforeDispatch();var body=http.send(HttpRequest.newBuilder(origin.resolve("/naver")).GET().build(),HttpResponse.BodyHandlers.ofByteArray()).body();var parsed=new NaverPublicPlaceParser().parse(new String(body,StandardCharsets.UTF_8),target,Instant.now().truncatedTo(ChronoUnit.SECONDS),NaverDirectIdentity.searchUri(target.target()),fields,version);reservation.complete(new NeutralEnrichmentCallAccess.Observation(NeutralEnrichmentCall.Outcome.SUCCEEDED,1,1,null,null,null,null,null,1,body.length,body.length));return parsed;}catch(Exception failure){throw new IllegalStateException(failure);}}};
   SharedPlaceImageWorkerUseCase io=new SharedPlaceImageWorkerUseCase(){public boolean ready(){return true;}public boolean cleanupReady(){return true;}public Encoded process(URI uri,Duration timeout){reached.countDown();try{if(!release.await(10,TimeUnit.SECONDS))throw new IllegalStateException("fixture gate");}catch(InterruptedException e){Thread.currentThread().interrupt();throw new IllegalStateException(e);}if(failImages.get())throw new IllegalStateException("synthetic photo failure");try{var bytes=http.send(HttpRequest.newBuilder(origin.resolve("/image?file="+URLEncoder.encode(uri.getPath(),StandardCharsets.UTF_8))).GET().build(),HttpResponse.BodyHandlers.ofByteArray()).body();var encoded=codec.encode(bytes,timeout);return new Encoded(encoded.bytes(),encoded.width(),encoded.height());}catch(Exception failure){throw new IllegalStateException(failure);}}public String put(UUID id,byte[] bytes,Duration timeout){return writer.put(id,bytes,timeout);}public boolean delete(UUID id,Duration timeout){return writer.deleteAllVersions(id,timeout);}};
   var joint=new JointNaverLoopbackFixture(origin);
   RunStructuredPromptUseCase model=command->{
       assertThat(TransactionSynchronizationManager.isActualTransactionActive()).isFalse();
       try(var stage=((StageAdmissionResult.Granted)concurrency.acquireStage(new StageAdmissionCommand(command.admissionLease(),ProviderStage.GEMINI,System.nanoTime()+Duration.ofSeconds(10).toNanos(),()->false))).lease()){
           stage.bindExecutionOwner();stage.recordDispatch(1);String body=command.input().text().substring(command.input().text().indexOf('\n')+1);
           var wire=JSON.readTree(body);
           if(!legacy&&!originalJoint&&!originalMinimal&&!wire.has("items")){
               assertThat(command.profile().profileVersion()).isEqualTo("naver-written-review-keywords.v4");
               assertThat(wire.path("keywordPolicyVersion").asString()).isEqualTo("naver-written-review-keywords.v4");
               assertThat(body).doesNotContain("SELECTED_LABEL_SENTINEL","STAT_LABEL_SENTINEL","MERCHANT_TAG_SENTINEL","PRIVATE_REVIEW_AUTHOR","visitorReviewStats");
           }
           var result=http.send(HttpRequest.newBuilder(origin.resolve("/model")).timeout(Duration.ofSeconds(10)).POST(HttpRequest.BodyPublishers.ofString(body)).build(),HttpResponse.BodyHandlers.ofString());stage.complete("SUCCEEDED","NONE");
           assertThat(new com.pinpop.modelinference.infrastructure.schema.NetworkntModelOutputSchemaValidator().validate(command.profile().acceptanceSchemaJson(),result.body()).name()).isEqualTo("CONFORMS");
           return NeutralEnrichmentModelAdapterTest.success(result.body());
       }catch(IOException|InterruptedException failed){throw new IllegalStateException(failed);}
   };
   var bindings=new SharedEnrichmentWorkerCompositionTest.JointBindings(joint.adapter,model,new TavilyEndpoint(origin,null),new JdkTavilyHttpTransport(http));
   var workerContext=SharedEnrichmentWorkerCompositionTest.compose(false,store,config,tx,inputs,io,direct,concurrency,bindings);
   var diagnosticCounts=new java.util.concurrent.ConcurrentHashMap<com.pinpop.placeenrichment.domain.mapfirst.NaverMinimalModelOutput.Event,Integer>();
   workerContext.getBean(ConsumeSharedEnrichmentService.class).withObserver(new NeutralEnrichmentObserver(){public void minimalEvent(com.pinpop.placeenrichment.domain.mapfirst.NaverMinimalModelOutput.Event event,int count){diagnosticCounts.merge(event,count,Integer::sum);}});
   var consumer=workerContext.getBean(ConsumePlaceEnrichmentJobUseCase.class);
   assertThat(consumer).isInstanceOf(ProfiledPlaceEnrichmentConsumer.class);
   assertThat(workerContext.getBeansOfType(ConsumeSharedEnrichmentService.class)).hasSize(1);
   assertThat(workerContext.getBeansOfType(SharedEnrichmentImageStage.class)).hasSize(1);
   assertThat(calls).hasValue(0);assertThat(images).hasValue(0);
   try{
    files.put("pending-detail.json",query(http,origin,save.owner(),saved.cardId(),"DETAIL"));files.put("pending-summary.json",query(http,origin,save.owner(),saved.cardId(),"SUMMARY"));
    try(var publisher=new RabbitPlaceEnrichmentPublisher(connections)){assertThat(new SharedEnrichmentOutboxRelayService(store,tx,publisher).runOnce().published()).isOne();}
    try(var connection=connections.createConnection();var channel=connection.createChannel(false)){
     var delivery=channel.basicGet(RabbitPlaceEnrichmentTopology.PRIMARY_QUEUE,false);assertThat(delivery).isNotNull();var message=new Message(delivery.getBody(),new StrictPlaceEnrichmentMessagePropertiesConverter().toMessageProperties(delivery.getProps(),delivery.getEnvelope(),"UTF-8"));var wire=new PlaceEnrichmentRequestDecoder().decode(message);var decoded=new ConsumePlaceEnrichmentJobUseCase.Request(wire.jobId(),null,wire.requestedAt(),wire.profile());
     var future=threads.submit(()->consumer.consume(decoded));assertThat(reached.await(10,TimeUnit.SECONDS)).isTrue();files.put("text-detail.json",query(http,origin,save.owner(),saved.cardId(),"DETAIL"));release.countDown();assertThat(future.get(20,TimeUnit.SECONDS).outcome()).isEqualTo(ConsumePlaceEnrichmentJobUseCase.Outcome.ACK);assertThat(store.findJob(job.id(),false).orElseThrow().terminalAt()).isNotNull();assertThat(store.findJob(job.id(),false).orElseThrow().fence()).isPositive();assertThat(db.count("shared_place_enrichment_attempts")).isPositive();channel.basicAck(delivery.getEnvelope().getDeliveryTag(),false);
     assertThat(consumer.consume(decoded).outcome()).isEqualTo(ConsumePlaceEnrichmentJobUseCase.Outcome.ACK);assertThat(calls).hasValue(legacy||rawMode.equals("SEARCH")?1:2);
    }
    files.put("ready-detail.json",query(http,origin,save.owner(),saved.cardId(),"DETAIL"));files.put("ready-summary.json",query(http,origin,save.owner(),saved.cardId(),"SUMMARY"));var ready=JSON.readTree(files.get("ready-detail.json")).path("items").get(0);assertThat(ready.path("images").size()).isGreaterThanOrEqualTo(1);assertThat(ready.path("textValidity").path("displayUntil").isNull()).isTrue();
    var firstMaterial=store.readBatch(epoch,List.of(place)).get(place);var firstDiagnostics=Map.copyOf(diagnosticCounts);
    if(!legacy&&!rawResponse)assertThat(firstMaterial.graph().result().description()).isNotNull();
    if(rawMode.equals("SUMMARY_ONLY")){
        assertThat(db.count("shared_place_enrichment_snapshots")).isOne();
        assertThat(ready.required("enrichment").required("fieldSummaries").size()).isEqualTo(4);
        assertThat(ready.required("enrichment").required("practicalDetails").size()).isZero();
        assertThat(firstMaterial.graph().result().facts()).hasSize(4);
        assertThat(firstMaterial.graph().result().fields().values()).allSatisfy(field->assertThat(field.status().name()).isEqualTo("PARTIAL"));
        assertThat(firstMaterial.graph().result().keywords()).isEmpty();
    }
    if(rawMode.equals("MALFORMED")){
        var facts=firstMaterial.graph().result().facts();
        assertThat(facts.stream().filter(f->f.field()==com.pinpop.placeenrichment.domain.mapfirst.MapFirstTypes.Field.MENU)).extracting(f->f.value()).containsExactly("합성 라떼","합성 케이크","합성 차");
        assertThat(facts.stream().filter(f->f.field()==com.pinpop.placeenrichment.domain.mapfirst.MapFirstTypes.Field.PRICE)).extracting(f->f.value()).containsExactly("아이스 합성 라떼 (L) 6.0");
        var description=firstMaterial.graph().result().description();
        assertThat(description.text()).isEqualTo(String.join(" ",JointFlowModelFixture.INTRO));
        assertThat(java.text.Normalizer.isNormalized(description.text(),java.text.Normalizer.Form.NFC)).isTrue();
        assertThat(description.citationIds()).hasSize(1);
        if(missingParking)assertThat(facts.stream().filter(f->f.field()==com.pinpop.placeenrichment.domain.mapfirst.MapFirstTypes.Field.PARKING)).extracting(f->f.value()).containsExactly("주차 불가");
    }
    if(!legacy)assertThat(store.calls(job.id()).stream().filter(c->c.operation()==NeutralEnrichmentCall.Operation.MODEL_MAP)).hasSize(1);
    for(var sourceUse:firstMaterial.graph().sourceUses()){
        var actual=firstMaterial.uses().get(sourceUse);assertThat(actual.joint()).isEqualTo(!legacy);
        if(!legacy&&!rawResponse&&actual.profile().source()==EnrichmentSourceProfile.Source.NAVER_PUBLIC_HTML)
            assertThat(actual.fields()).contains("introduction").doesNotContain("name");
        else assertThat(actual.fields()).doesNotContain("introduction");
        if(!legacy&&actual.profile().source()==EnrichmentSourceProfile.Source.TAVILY_WEB)
            assertThat(actual.fields()).containsExactly(missingPrice?"prices":"parking");
    }
    var secondResponse=query(http,origin,second.owner(),joined.cardId(),"SUMMARY");assertThat(JSON.readTree(secondResponse).path("items").get(0).path("images").get(0).path("id").asString()).isEqualTo(ready.path("images").get(0).path("id").asString());
    assertThatThrownBy(()->service.query(UUID.randomUUID(),List.of(saved.cardId()))).isInstanceOf(SharedSavedPlaceEnrichmentUseCase.Rejected.class);
    for(var image:reader.read(epoch,List.of(place)).contents().get(place).images()){var grant=service.image(save.owner(),saved.cardId(),image.id());files.put(image.id()+".webp",objectReader.read(image.id(),grant.version(),Duration.ofSeconds(2)));}
    db.admin.sql("update pinpop.shared_place_enrichment_snapshots set researched_at=researched_at-interval '91 days',fresh_until=fresh_until-interval '91 days'").update();db.admin.sql("update pinpop.shared_place_image_assets set cache_collected_at=cache_collected_at-interval '91 days',cache_fresh_until=cache_fresh_until-interval '91 days'").update();db.jdbc.sql("update pinpop.shared_place_enrichment_cleanup set supervised_at=clock_timestamp(),cleaned_at=clock_timestamp() where image_id is null").update();
    var refresh=service.refresh(save.owner(),saved.cardId(),UUID.randomUUID());assertThat(refresh.decision()).isEqualTo("SCHEDULED");failImages.set(true);db.admin.sql("update pinpop.shared_place_enrichment_jobs set photo_execution_policy=null,job_kind=null,reused_snapshot_id=null,processing_deadline=requested_at+interval '300 seconds' where terminal_at is null").update();var next=store.active(place).orElseThrow();assertThat(consumer.consume(new ConsumePlaceEnrichmentJobUseCase.Request(next.id(),null,next.requestedAt(),ConsumePlaceEnrichmentJobUseCase.SHARED)).outcome()).isEqualTo(ConsumePlaceEnrichmentJobUseCase.Outcome.ACK);
    files.put("failed-detail.json",query(http,origin,save.owner(),saved.cardId(),"DETAIL"));files.put("failed-summary.json",query(http,origin,save.owner(),saved.cardId(),"SUMMARY"));var failed=JSON.readTree(files.get("failed-detail.json")).path("items").get(0);assertThat(failed.path("images")).isEqualTo(ready.path("images"));assertThat(failed.path("imageStatus").asString()).isEqualTo("FAILED");assertThat(failed.path("cacheState").asString()).isEqualTo("FRESH");assertThat(calls).hasValue(rawMode.equals("SEARCH")?2:legacy?3:4);
    assertThat(store.findJob(next.id(),false).orElseThrow().executionProfile()).isEqualTo(SharedJointExecution.PROFILE);
    var refreshedMaterial=store.readBatch(epoch,List.of(place)).get(place);
    for(var sourceUse:refreshedMaterial.graph().sourceUses())assertThat(refreshedMaterial.uses().get(sourceUse).joint()).isTrue();
    if(legacy)for(var image:refreshedMaterial.images())assertThat(refreshedMaterial.uses().get(image.sourceUse()).joint()).isFalse();
    assertThat(searches).hasValue(missingParking||missingPrice?2:0);assertThat(extracts).hasValue(missingParking||missingPrice?2:0);
    assertThat(priceContextRequests).hasValue(missingPrice?2:0);
    assertThat(modelCalls).hasValue(rawResponse?2:legacy?3:missingParking||missingPrice?6:4);
    if(!legacy&&!rawResponse){
        assertThat(ready.path("enrichment").path("graph").path("description").path("text").asString()).hasSizeGreaterThan(200);
        if(missingPrice){
            var facts=ready.path("enrichment").path("graph").path("facts");
            assertThat(facts).anySatisfy(f->{assertThat(f.path("field").asString()).isEqualTo("MENU");assertThat(f.path("value").asString()).isEqualTo("합성 라떼");});
            assertThat(facts).anySatisfy(f->{assertThat(f.path("field").asString()).isEqualTo("PRICE");assertThat(f.path("value").asString()).isEqualTo("합성 라떼 - 6,500원");});
        }
        if(!missingParking&&!missingPrice&&rawMode.equals("NONE")){
            assertThat(ready.required("enrichment").required("fieldSummaries").size()).isEqualTo(4);assertThat(firstMaterial.graph().result().keywords()).hasSize(keywordCount);
            for(var reason:List.of(com.pinpop.placeenrichment.domain.mapfirst.NaverMinimalModelOutput.Reason.KEYWORD_RAW_COUNT,com.pinpop.placeenrichment.domain.mapfirst.NaverMinimalModelOutput.Reason.KEYWORD_NORMALIZED_COUNT,com.pinpop.placeenrichment.domain.mapfirst.NaverMinimalModelOutput.Reason.KEYWORD_ADOPTED_COUNT))
                assertThat(firstDiagnostics).containsEntry(new com.pinpop.placeenrichment.domain.mapfirst.NaverMinimalModelOutput.Event(com.pinpop.placeenrichment.domain.mapfirst.NaverMinimalModelOutput.Stage.ROW,reason,com.pinpop.placeenrichment.domain.mapfirst.MapFirstTypes.Field.FEATURE_REVIEW),keywordCount);
            var structure=ready.required("enrichment").required("practicalDetails");assertThat(structure.required("MENU").size()).isEqualTo(3);assertThat(structure.required("PRICE").size()).isEqualTo(4);
            assertThat(structure.required("PRICE").get(3).required("menuName").asString()).isEqualTo("합성 주스");assertThat(structure.required("PRICE").get(3).required("priceText").asString()).isEqualTo("L 7.5");
            assertThat(structure.required("BUSINESS_HOURS").get(0).required("label").asString()).isEqualTo("매일");assertThat(structure.required("PARKING").get(0).required("value").asString()).contains("1시간 무료");
            assertThat(firstMaterial.graph().result().practicalDetails().fields().get(com.pinpop.placeenrichment.domain.mapfirst.MapFirstTypes.Field.PRICE)).hasSize(4);
            assertThat(ready.required("enrichment").required("graph").required("facts")).anySatisfy(f->{assertThat(f.path("field").asString()).isEqualTo("PRICE");assertThat(f.path("value").asString()).isEqualTo("추가 샷 500원");});
            assertThat(java.util.stream.StreamSupport.stream(ready.required("enrichment").required("graph").required("keywords").spliterator(),false).map(node->node.required("text").asString()).toList()).containsExactlyElementsOf(firstMaterial.graph().result().keywords().stream().map(com.pinpop.placeenrichment.domain.persistence.MapFirstSnapshot.Keyword::text).toList());
            assertThat(ready.path("images").size()).isEqualTo(3);
            files.put("legacy-detail.json",queryLegacy(http,origin,save.owner(),saved.cardId()));
            if(keywordCount==16)writeArtifacts(files,saved.cardId(),epoch);
        }
    }
   }finally{release.countDown();workerContext.close();joint.close();server.stop(0);threads.shutdownNow();connections.destroy();try(var paths=Files.walk(objects)){for(var path:paths.sorted(Comparator.reverseOrder()).toList())Files.deleteIfExists(path);}}
  }
 }
 /** Malformed upstream wire reaches the production schema/adapter/JDBC unchanged. No diagnostic response repair. */
 static String malformedReply(tools.jackson.databind.JsonNode input){
  if(input.has("items")){
   var reply=(tools.jackson.databind.node.ObjectNode)JSON.readTree(JointFlowModelFixture.reply(input));
   var sentences=new ArrayList<Object>();sentences.add(7);
   sentences.add(Map.of("text","알 수 없는 참조만 가진 문장입니다.","itemRefs",List.of("00000000-0000-0000-0000-000000000000")));
   for(var original:reply.required("sentences")){
    String text=java.text.Normalizer.normalize(original.required("text").asString(),java.text.Normalizer.Form.NFD);
    String ref=original.required("itemRefs").get(0).asString();
    var sentence=Map.of("text",text,"itemRefs",List.of("00000000-0000-0000-0000-000000000000",ref,ref));
    sentences.add(sentence);sentences.add(sentence);
   }
   reply.set("sentences",JSON.valueToTree(sentences));return JSON.writeValueAsString(reply);
  }
  if(!input.has("requestedFields"))return JointFlowModelFixture.reply(input);
  var reply=(tools.jackson.databind.node.ObjectNode)JSON.readTree(ReviewFlowModelFixture.practicalReply(input));
  String source=input.required("documents").get(0).required("sourceId").asString();
  String other=input.required("documents").get(1).required("sourceId").asString();
  var rows=new ArrayList<Object>();rows.add(7);rows.add(Map.of("field","INVALID_ENUM"));rows.add(Map.of("field","FEATURE_REVIEW","value","가".repeat(30),"sourceId",source));
  for(int i=0;i<3;i++)rows.add(Map.of("field","MENU","value",i==0?"합성 라떼":"다른 매장 메뉴"+i,"sourceId",other));
  for(var original:reply.required("facts")){
   var row=(tools.jackson.databind.node.ObjectNode)original.deepCopy();row.put("factId","duplicate-local-id");row.remove("menuRef");row.set("sourceIds",JSON.valueToTree(List.of("unused",source)));
   row.set("evidence",JSON.valueToTree(List.of(Map.of("sourceId",source,"ref","advisory-wrong-path","quote","advisory-not-exact"))));
   if(row.path("field").asString().equals("PRICE")){row.put("value","아이스 합성 라떼 (L) 6.0");row.put("amount",6000);}
   rows.add(row);
  }
  for(String value:List.of("합성 케이크","합성 차","합성 커피"))rows.add(Map.of("field","MENU","value",value,"sourceId",source));
  reply.set("facts",JSON.valueToTree(rows));reply.set("sources",JSON.valueToTree(List.of(Map.of("sourceId",other,"relation","UNRELATED"),Map.of("sourceId",source,"relation","TARGET","venueAddress",5),Map.of("sourceId","unused","relation","INVALID"))));
  reply.put("unusedExtraProperty",true);return JSON.writeValueAsString(reply);
 }
 static byte[] queryLegacy(HttpClient http,URI origin,UUID owner,UUID card)throws Exception{var response=http.send(HttpRequest.newBuilder(origin.resolve("/api/v2/saved-place-card-enrichment/query")).header("Content-Type","application/json").header("X-Fixture-Owner",owner.toString()).header("X-PinPop-Enrichment-Contract","shared-place-v1").POST(HttpRequest.BodyPublishers.ofByteArray(JSON.writeValueAsBytes(Map.of("cardIds",List.of(card),"projection","DETAIL")))).build(),HttpResponse.BodyHandlers.ofByteArray());assertThat(response.statusCode()).isEqualTo(200);var root=JSON.readTree(response.body());assertThat(root.required("schemaVersion").asString()).isEqualTo("pinpop-shared-place-enrichment.v1");assertThat(root.required("items").get(0).required("enrichment").has("fieldSummaries")).isFalse();return response.body();}
 static HttpClient localHttp(){return HttpClient.newBuilder().followRedirects(HttpClient.Redirect.NEVER).proxy(new ProxySelector(){public List<Proxy> select(URI target){if(!"127.0.0.1".equals(target.getHost()))throw new AssertionError("non-loopback transport denied");return List.of(Proxy.NO_PROXY);}public void connectFailed(URI target,SocketAddress address,IOException failure){throw new AssertionError("loopback transport failed");}}).build();}
 static byte[] query(HttpClient http,URI origin,UUID owner,UUID card,String projection)throws Exception{var response=http.send(HttpRequest.newBuilder(origin.resolve(SharedSavedPlaceEnrichmentController.QUERY)).header("X-PinPop-Enrichment-Contract","shared-place-v2").header("X-Fixture-Owner",owner.toString()).POST(HttpRequest.BodyPublishers.ofByteArray(JSON.writeValueAsBytes(Map.of("cardIds",List.of(card),"projection",projection)))).build(),HttpResponse.BodyHandlers.ofByteArray());assertThat(response.statusCode()).as(new String(response.body(),StandardCharsets.UTF_8)).isEqualTo(200);assertThat(response.headers().firstValue("Cache-Control").orElseThrow()).contains("no-store");return response.body();}
 static void respond(com.sun.net.httpserver.HttpExchange exchange,int status,byte[] bytes,String type)throws IOException{if(type!=null)exchange.getResponseHeaders().set("Content-Type",type);exchange.sendResponseHeaders(status,bytes.length==0?-1:bytes.length);exchange.getResponseBody().write(bytes);exchange.close();}
 static String git(String... args)throws Exception{var command=new ArrayList<>(List.of("git"));command.addAll(List.of(args));var process=new ProcessBuilder(command).redirectErrorStream(true).start();String result=new String(process.getInputStream().readAllBytes(),StandardCharsets.UTF_8).strip();if(process.waitFor()!=0)throw new IllegalStateException("git identity unavailable");return result;}
 static void writeArtifacts(Map<String,byte[]> files,UUID card,UUID epoch)throws Exception{Path directory=Path.of("build/shared-enrichment-flow");Files.createDirectories(directory);var hashes=new TreeMap<String,String>();for(var entry:files.entrySet()){Files.write(directory.resolve(entry.getKey()),entry.getValue());hashes.put(entry.getKey(),HexFormat.of().formatHex(java.security.MessageDigest.getInstance("SHA-256").digest(entry.getValue())));}Files.write(directory.resolve("manifest.json"),JSON.writeValueAsBytes(Map.of("schemaVersion","shared-enrichment-flow.v1","executionProfile",SharedJointExecution.PROFILE,"parser","naver-public-html.v5","sourceSha",git("rev-parse","HEAD"),"sourceDirty",!git("status","--porcelain","--untracked-files=all").isEmpty(),"generatedAt",Instant.now().toString(),"runId",UUID.randomUUID(),"cardId",card,"dataEpoch",epoch,"files",hashes)));}
}
