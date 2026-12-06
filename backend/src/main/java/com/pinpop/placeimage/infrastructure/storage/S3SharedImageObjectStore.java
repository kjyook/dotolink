package com.pinpop.placeimage.infrastructure.storage;
import com.pinpop.placeimage.application.port.out.SharedImageObjectStore;
import java.time.*;
import java.util.*;
import software.amazon.awssdk.auth.credentials.AwsCredentialsProvider;
import software.amazon.awssdk.core.sync.RequestBody;
import software.amazon.awssdk.services.s3.S3Client;
import software.amazon.awssdk.services.s3.model.*;
/** A fixed private prefix and explicit role; no CDN URL, redirect or default credentials. */
public final class S3SharedImageObjectStore implements SharedImageObjectStore,AutoCloseable {
    private final S3Client client;private final String bucket;private final SharedImageWorkloadCredentials.Role role;
    private final AwsCredentialsProvider credentials;
    private final java.util.concurrent.ScheduledThreadPoolExecutor aborts=new java.util.concurrent.ScheduledThreadPoolExecutor(1,Thread.ofPlatform().daemon().name("shared-image-deadline").factory());
    public S3SharedImageObjectStore(S3Client client,String bucket,SharedImageWorkloadCredentials.Role role,AwsCredentialsProvider credentials){
        if(bucket==null||!bucket.matches("[a-z0-9][a-z0-9.-]{1,61}[a-z0-9]"))throw failure();
        this.client=Objects.requireNonNull(client);this.bucket=bucket;this.role=role;this.credentials=credentials;aborts.setRemoveOnCancelPolicy(true);
    }
    private record CredentialState(String signature,long generation,boolean denied){}
    private CredentialState credentialState;
    private String credentialSignature(){return signature(credentials.resolveCredentials());}
    private String signature(software.amazon.awssdk.auth.credentials.AwsCredentials c){String token=c instanceof software.amazon.awssdk.auth.credentials.AwsSessionCredentials session?session.sessionToken():"";try{return java.util.HexFormat.of().formatHex(java.security.MessageDigest.getInstance("SHA-256").digest((c.accessKeyId()+"\n"+c.secretAccessKey()+"\n"+token).getBytes(java.nio.charset.StandardCharsets.UTF_8)));}catch(java.security.NoSuchAlgorithmException e){throw failure();}}
    private record Binding(software.amazon.awssdk.auth.credentials.AwsCredentials value,String signature,long generation){}
    private synchronized Binding binding(){var value=credentials.resolveCredentials();String signature=signature(value);if(credentialState==null||!credentialState.signature().equals(signature))credentialState=new CredentialState(signature,credentialState==null?1:Math.addExact(credentialState.generation(),1),false);return new Binding(value,signature,credentialState.generation());}
    public synchronized boolean ready(){try{binding();return !credentialState.denied();}catch(RuntimeException unavailable){return false;}}
    private synchronized void markDenied(Binding binding){if(credentialState!=null&&credentialState.generation()==binding.generation())credentialState=new CredentialState(binding.signature(),binding.generation(),true);}
    private void denied(Exception error,Binding binding){if(error instanceof S3Exception s3&&s3.statusCode()==403)markDenied(binding);}
    private synchronized Binding require(SharedImageWorkloadCredentials.Role expected,Duration budget){if(role!=expected||budget==null||budget.isNegative()||budget.isZero())throw failure();var binding=binding();if(credentialState.denied())throw failure();return binding;}
    private static String key(UUID id){if(id==null||id.version()!=4||id.variant()!=2)throw failure();return "shared-place-images/v1/"+id+".webp";}
    private static Duration bounded(Duration budget){return budget.compareTo(Duration.ofSeconds(5))>0?Duration.ofSeconds(5):budget;}
    public byte[] read(UUID id,String version,Duration budget){
        var binding=require(SharedImageWorkloadCredentials.Role.API_READ,budget);Duration timeout=bounded(budget);long deadline=System.nanoTime()+timeout.toNanos();
        try(var stream=client.getObject(GetObjectRequest.builder().bucket(bucket).key(key(id)).versionId(version)
                .overrideConfiguration(c->c.credentialsProvider(software.amazon.awssdk.auth.credentials.StaticCredentialsProvider.create(binding.value())).apiCallTimeout(timeout).apiCallAttemptTimeout(timeout)).build())){
            var abort=aborts.schedule(stream::abort,Math.max(0,deadline-System.nanoTime()),java.util.concurrent.TimeUnit.NANOSECONDS);
            try{
                Long size=stream.response().contentLength();
                if(size==null||size<1||size>1048576||!"image/webp".equals(stream.response().contentType())){stream.abort();throw failure();}
                byte[] bytes=stream.readNBytes(1048577);
                if(System.nanoTime()>=deadline||bytes.length!=size||!webp(bytes)){stream.abort();throw failure();}return bytes;
            }finally{abort.cancel(false);}
        }catch(Exception unavailable){denied(unavailable,binding);throw failure();}
    }
    public String put(UUID id,byte[] bytes,Duration budget){
        var binding=require(SharedImageWorkloadCredentials.Role.WORKER_WRITE,budget);if(!webp(bytes))throw failure();Duration timeout=budget.compareTo(Duration.ofSeconds(30))>0?Duration.ofSeconds(30):budget;
        try{
            String version=client.putObject(PutObjectRequest.builder().bucket(bucket).key(key(id)).contentType("image/webp").cacheControl("private, no-store")
                .overrideConfiguration(c->c.credentialsProvider(software.amazon.awssdk.auth.credentials.StaticCredentialsProvider.create(binding.value())).apiCallTimeout(timeout).apiCallAttemptTimeout(timeout)).build(),RequestBody.fromBytes(bytes)).versionId();
            if(version==null||version.isBlank()||version.equals("null"))throw failure();
            return version;
        }catch(RuntimeException unavailable){denied(unavailable,binding);throw failure();}
    }
    public boolean deleteAllVersions(UUID id,Duration budget){
        var binding=require(SharedImageWorkloadCredentials.Role.WORKER_WRITE,budget);String key=key(id);long end=System.nanoTime()+bounded(budget).toNanos();
        // Work remains on the durable queue if an exact key has more than this bounded page.
        try{
            var page=client.listObjectVersions(ListObjectVersionsRequest.builder().bucket(bucket).prefix(key).maxKeys(100)
                .overrideConfiguration(c->c.credentialsProvider(software.amazon.awssdk.auth.credentials.StaticCredentialsProvider.create(binding.value())).apiCallTimeout(bounded(budget)).apiCallAttemptTimeout(bounded(budget))).build());
            var versions=new ArrayList<ObjectIdentifier>();
            for(var v:page.versions())if(key.equals(v.key()))versions.add(ObjectIdentifier.builder().key(key).versionId(v.versionId()).build());else throw failure();
            for(var v:page.deleteMarkers())if(key.equals(v.key()))versions.add(ObjectIdentifier.builder().key(key).versionId(v.versionId()).build());else throw failure();
            if(versions.isEmpty())return !page.isTruncated();
            Duration remaining=Duration.ofNanos(Math.max(0,end-System.nanoTime()));if(remaining.isZero())return false;
            var result=client.deleteObjects(DeleteObjectsRequest.builder().bucket(bucket).delete(Delete.builder().objects(versions).quiet(true).build())
                .overrideConfiguration(c->c.credentialsProvider(software.amazon.awssdk.auth.credentials.StaticCredentialsProvider.create(binding.value())).apiCallTimeout(bounded(remaining)).apiCallAttemptTimeout(bounded(remaining))).build());
            if(result.errors().stream().anyMatch(error->Set.of("AccessDenied","InvalidAccessKeyId","ExpiredToken","TokenRefreshRequired","SignatureDoesNotMatch").contains(error.code())))markDenied(binding);
            // An additional listing on the next tick confirms absence, including any late upload.
            return false;
        }catch(RuntimeException unavailable){denied(unavailable,binding);throw failure();}
    }
    private static boolean webp(byte[] bytes){return bytes!=null&&bytes.length>=12&&bytes.length<=1048576&&bytes[0]=='R'&&bytes[1]=='I'&&bytes[2]=='F'&&bytes[3]=='F'&&bytes[8]=='W'&&bytes[9]=='E'&&bytes[10]=='B'&&bytes[11]=='P';}
    private static IllegalStateException failure(){return new IllegalStateException("shared image storage unavailable");}
    public void close(){aborts.shutdownNow();client.close();}
}
