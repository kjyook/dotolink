package com.pinpop.placeimage.infrastructure.storage;
import com.sun.net.httpserver.*;
import java.net.*;
import java.nio.charset.StandardCharsets;
import java.time.*;
import java.util.*;
import java.util.concurrent.*;
import java.util.concurrent.atomic.*;
import org.junit.jupiter.api.*;
import static org.assertj.core.api.Assertions.*;
import software.amazon.awssdk.auth.credentials.*;
import software.amazon.awssdk.regions.Region;
import software.amazon.awssdk.services.s3.S3Client;
class SharedImageObjectLoopbackTest {
 HttpServer server;ExecutorService executor;String origin;AtomicInteger calls=new AtomicInteger();List<String> paths=new CopyOnWriteArrayList<>();
 volatile Runnable beforeForbidden=()->{};
 volatile int mode=0;volatile boolean deleted=false;UUID id=UUID.randomUUID();
 final byte[] webp="RIFF0000WEBPsynthetic".getBytes(StandardCharsets.US_ASCII);
 @BeforeEach void start()throws Exception{
  server=HttpServer.create(new InetSocketAddress(InetAddress.getLoopbackAddress(),0),0);executor=Executors.newCachedThreadPool();server.setExecutor(executor);server.createContext("/",this::handle);server.start();origin="http://127.0.0.1:"+server.getAddress().getPort();
 }
 @AfterEach void stop(){server.stop(0);executor.shutdownNow();}
 private void handle(HttpExchange e)throws java.io.IOException{
  calls.incrementAndGet();paths.add(e.getRequestMethod()+" "+e.getRequestURI());e.getRequestBody().readAllBytes();
  try{
   if(mode==1){e.getResponseHeaders().set("Location","http://127.0.0.1:1/forbidden");e.sendResponseHeaders(302,-1);return;}
   if(mode==2){e.getResponseHeaders().set("Content-Type","image/webp");e.sendResponseHeaders(200,1048577);e.getResponseBody().write(new byte[1048577]);return;}
   if(mode==3){beforeForbidden.run();e.sendResponseHeaders(403,-1);return;}
   String q=e.getRequestURI().getRawQuery();
   if(q!=null&&q.contains("versions")){
    assertThat(q).contains("max-keys=100");assertThat(q).contains(id.toString());
    String key="shared-place-images/v1/"+id+".webp";
    String rows=deleted?"":"<Version><Key>"+key+"</Key><VersionId>v1</VersionId></Version><DeleteMarker><Key>"+key+"</Key><VersionId>delete-1</VersionId></DeleteMarker>";
    byte[] bytes=("<ListVersionsResult xmlns=\"http://s3.amazonaws.com/doc/2006-03-01/\"><IsTruncated>false</IsTruncated>"+rows+"</ListVersionsResult>").getBytes(StandardCharsets.UTF_8);e.getResponseHeaders().set("Content-Type","application/xml");e.sendResponseHeaders(200,bytes.length);e.getResponseBody().write(bytes);
   }else if(e.getRequestMethod().equals("POST")){
    deleted=mode!=4;byte[] bytes=(mode==4?"<DeleteResult><Error><Key>shared-place-images/v1/"+id+".webp</Key><Code>AccessDenied</Code></Error></DeleteResult>":"<DeleteResult xmlns=\"http://s3.amazonaws.com/doc/2006-03-01/\"/>").getBytes(StandardCharsets.UTF_8);e.sendResponseHeaders(200,bytes.length);e.getResponseBody().write(bytes);
   }else if(e.getRequestMethod().equals("PUT")){e.getResponseHeaders().set("x-amz-version-id","v1");e.sendResponseHeaders(200,-1);}
   else{assertThat(q).contains("versionId=v1");e.getResponseHeaders().set("Content-Type","image/webp");e.sendResponseHeaders(200,webp.length);e.getResponseBody().write(webp);}
  }finally{e.close();}
 }
 private S3SharedImageObjectStore store(SharedImageWorkloadCredentials.Role role){
  var credentials=StaticCredentialsProvider.create(AwsBasicCredentials.create("SYNTHETICACCESSKEY1","synthetic-secret-000000000000000000000000"));
  var client=S3Client.builder().region(Region.AP_NORTHEAST_2).endpointOverride(URI.create(origin)).forcePathStyle(true).credentialsProvider(credentials)
    .overrideConfiguration(c->c.retryPolicy(software.amazon.awssdk.core.retry.RetryPolicy.none())).build();
  return new S3SharedImageObjectStore(client,"synthetic-private-images",role,credentials);
 }
 @Test void forbiddenObjectCapabilityClosesReadinessAndNeverFollowsRedirect(){
  try(var api=store(SharedImageWorkloadCredentials.Role.API_READ)){
   assertThat(api.ready()).isTrue();mode=3;assertThatThrownBy(()->api.read(id,"v1",Duration.ofSeconds(1))).hasMessage("shared image storage unavailable");assertThat(api.ready()).isFalse();int count=calls.get();assertThatThrownBy(()->api.read(id,"v1",Duration.ofSeconds(1))).isInstanceOf(IllegalStateException.class);assertThat(calls.get()).isEqualTo(count);
  }
 }
 @Test void actualLoopbackReadWriteRolesVersionDeleteAndBoundedBytes(){
  try(var api=store(SharedImageWorkloadCredentials.Role.API_READ);var worker=store(SharedImageWorkloadCredentials.Role.WORKER_WRITE)){
   assertThatThrownBy(()->api.put(id,webp,Duration.ofSeconds(1))).hasNoCause();assertThatThrownBy(()->worker.read(id,"v1",Duration.ofSeconds(1))).hasNoCause();assertThat(calls).hasValue(0);
   assertThat(worker.put(id,webp,Duration.ofSeconds(1))).isEqualTo("v1");assertThat(api.read(id,"v1",Duration.ofSeconds(1))).isEqualTo(webp);
   assertThat(worker.deleteAllVersions(id,Duration.ofSeconds(1))).isFalse();assertThat(worker.deleteAllVersions(id,Duration.ofSeconds(1))).isTrue();
   assertThat(paths).allSatisfy(path->assertThat(path).contains("/synthetic-private-images"));
   mode=2;assertThatThrownBy(()->api.read(id,"v1",Duration.ofSeconds(1))).hasMessage("shared image storage unavailable").hasNoCause();
   mode=1;assertThatThrownBy(()->api.read(id,"v1",Duration.ofMillis(300))).hasMessage("shared image storage unavailable").hasNoCause();
  }
 }
 @Test void oldInFlightForbiddenDoesNotLatchRotatedCredentialsAndBatchAccessDeniedClosesCleanup(){
  var old=AwsBasicCredentials.create("SYNTHETICOLDKEY1","synthetic-old-secret");var next=AwsBasicCredentials.create("SYNTHETICNEWKEY2","synthetic-new-secret");var current=new AtomicReference<software.amazon.awssdk.auth.credentials.AwsCredentials>(old);AwsCredentialsProvider credentials=current::get;
  var client=S3Client.builder().region(Region.AP_NORTHEAST_2).endpointOverride(URI.create(origin)).forcePathStyle(true).credentialsProvider(credentials).overrideConfiguration(c->c.retryPolicy(software.amazon.awssdk.core.retry.RetryPolicy.none())).build();
  try(var api=new S3SharedImageObjectStore(client,"synthetic-private-images",SharedImageWorkloadCredentials.Role.API_READ,credentials)){
   mode=3;beforeForbidden=()->current.set(next);assertThatThrownBy(()->api.read(id,"v1",Duration.ofSeconds(1))).isInstanceOf(IllegalStateException.class);assertThat(api.ready()).isTrue();mode=0;assertThat(api.read(id,"v1",Duration.ofSeconds(1))).isEqualTo(webp);
  }
  mode=4;try(var worker=store(SharedImageWorkloadCredentials.Role.WORKER_WRITE)){assertThat(worker.deleteAllVersions(id,Duration.ofSeconds(1))).isFalse();assertThat(worker.ready()).isFalse();int count=calls.get();assertThatThrownBy(()->worker.deleteAllVersions(id,Duration.ofSeconds(1))).isInstanceOf(IllegalStateException.class);assertThat(calls.get()).isEqualTo(count);}
 }

 @Test void oldForbiddenCompletingAfterNewForbiddenCannotReopenTheNewCredential()throws Exception{
  var old=AwsBasicCredentials.create("SYNTHETICOLDKEY1","synthetic-old-secret");var next=AwsBasicCredentials.create("SYNTHETICNEWKEY2","synthetic-new-secret");var current=new AtomicReference<software.amazon.awssdk.auth.credentials.AwsCredentials>(old);AwsCredentialsProvider credentials=current::get;var entered=new CountDownLatch(1);var release=new CountDownLatch(1);var first=new AtomicBoolean(true);mode=3;
  beforeForbidden=()->{if(first.compareAndSet(true,false)){entered.countDown();try{release.await(3,TimeUnit.SECONDS);}catch(InterruptedException e){Thread.currentThread().interrupt();}}};
  var client=S3Client.builder().region(Region.AP_NORTHEAST_2).endpointOverride(URI.create(origin)).forcePathStyle(true).credentialsProvider(credentials).overrideConfiguration(c->c.retryPolicy(software.amazon.awssdk.core.retry.RetryPolicy.none())).build();
  try(var api=new S3SharedImageObjectStore(client,"synthetic-private-images",SharedImageWorkloadCredentials.Role.API_READ,credentials);var threads=Executors.newSingleThreadExecutor()){
   var pending=threads.submit(()->api.read(id,"v1",Duration.ofSeconds(3)));assertThat(entered.await(2,TimeUnit.SECONDS)).isTrue();current.set(next);assertThatThrownBy(()->api.read(id,"v1",Duration.ofSeconds(1))).isInstanceOf(IllegalStateException.class);assertThat(api.ready()).isFalse();release.countDown();assertThatThrownBy(()->pending.get(3,TimeUnit.SECONDS)).isInstanceOf(ExecutionException.class);assertThat(api.ready()).isFalse();
  }finally{release.countDown();}
 }

}
