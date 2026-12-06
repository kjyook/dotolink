package com.pinpop.extractionjob.benchmark.comparison;

import java.sql.SQLException;
import java.io.*;
import java.nio.file.*;
import java.time.Duration;
import java.util.*;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.springframework.dao.DataIntegrityViolationException;
import tools.jackson.databind.ObjectMapper;
import static org.junit.jupiter.api.Assertions.*;

class ComparisonDiagnosticsTest {
    @TempDir Path directory;
    private static final ObjectMapper JSON=new ObjectMapper();
    private static final String SECRET="private-caption https://example.invalid/private token-secret";
    @Test void firstTransportFailureSurvivesSecondarySettlementFailureWithoutContent() throws Exception {
        var trace=trace();
        var original=new java.net.http.HttpTimeoutException(SECRET);
        var cleanup=new IOException(SECRET);
        var grant=JSON.readTree("{\"opId\":\"fixture\",\"holdId\":\"fixture\",\"remainingMs\":1000}");
        var admission=new ComparisonHttpAdmission((type,fields,key,timeout,clean)->grant,
                (type,fields)->{throw cleanup;},()->3,()->1,()->false,null,trace);
        var policy=new ComparisonProviderTransports.Policy(){
            public ComparisonHttpAdmission.Operation authorize(String provider,java.net.http.HttpRequest request){return ComparisonHttpAdmission.Operation.CREATE;}
            public ComparisonProviderTransports.Facts response(ComparisonHttpAdmission.Operation operation,ComparisonHttpAdmission.Lease lease,int status,byte[]body){throw new AssertionError();}
        };
        var transport=new ComparisonProviderTransports(admission,policy).apify((request,limit)->{throw original;});
        var caught=assertThrows(java.net.http.HttpTimeoutException.class,()->transport.send(java.net.http.HttpRequest.newBuilder(
                java.net.URI.create("https://example.invalid/private")).timeout(Duration.ofSeconds(2)).POST(java.net.http.HttpRequest.BodyPublishers.noBody()).build(),1024));
        assertSame(original,caught);assertSame(cleanup,caught.getSuppressed()[0]);
        var record=JSON.readTree(Files.readString(firstFailure()));
        assertEquals("HTTP_SEND",record.path("failure").path("stage").asText());
        assertEquals("java.net.http.HttpTimeoutException",record.path("exception").path("causes").get(0).asText());
        assertTrue(record.path("state").path("sent").asBoolean());
        assertFalse(record.path("state").path("responseReturned").asBoolean());
        assertFalse(Files.readString(firstFailure()).contains(SECRET));
        assertEquals(java.nio.file.attribute.PosixFilePermissions.fromString("rw-------"),Files.getPosixFilePermissions(firstFailure()));
    }
    @Test void channelWriteKeepsActualCauseAndTimeoutHasSeparateReason() throws Exception {
        var trace=trace();var original=new IOException(SECRET);
        try(var channel=channel(new OutputStream(){public void write(int value)throws IOException{throw original;}})){
            channel.diagnostics(trace);
            var caught=assertThrows(IOException.class,()->channel.send("HELLO",Map.of()));
            assertSame(original,caught.getCause());
        }
        var record=JSON.readTree(Files.readString(firstFailure()));
        assertEquals("CHANNEL_WRITE",record.path("reason").asText());
        assertFalse(Files.readString(firstFailure()).contains(SECRET));
        Files.delete(firstFailure());
        try(var channel=channel(new ByteArrayOutputStream())){
            channel.diagnostics(trace());
            var caught=assertThrows(IOException.class,()->channel.request("HTTP_REQUEST",Map.of("jobSeq",4),"fixture",Duration.ofMillis(1),false));
            assertInstanceOf(java.util.concurrent.TimeoutException.class,caught.getCause());
        }
        assertEquals("CHANNEL_TIMEOUT",JSON.readTree(Files.readString(firstFailure())).path("reason").asText());
    }
    @Test void projectionIsBoundedAndDoesNotUseMessagesOrStack() throws Exception {
        var failure=new IOException(SECRET,new IllegalStateException(SECRET));
        failure.addSuppressed(new RuntimeException(SECRET));
        String encoded=JSON.writeValueAsString(ComparisonFailureTrace.exception(failure));
        assertTrue(encoded.contains("java.io.IOException"));assertTrue(encoded.contains("java.lang.IllegalStateException"));
        assertTrue(encoded.contains("java.lang.RuntimeException"));assertFalse(encoded.contains(SECRET));
        var trace=trace();trace.failure(ComparisonFailureTrace.Stage.RESPONSE,ComparisonFailureTrace.Reason.ACTOR_NOT_SETTLED,
                4,ComparisonHttpAdmission.Operation.OBSERVE,429,failure,Map.of("capValid",false));
        byte[] first=Files.readAllBytes(firstFailure());
        trace.failure(ComparisonFailureTrace.Stage.CHANNEL_RECEIVE,ComparisonFailureTrace.Reason.CHANNEL_READ,
                -1,null,null,new EOFException(SECRET),Map.of());
        assertArrayEquals(first,Files.readAllBytes(firstFailure()));
        trace.stop();
        assertTrue(JSON.readTree(Files.readString(directory.resolve("stop-1-worker.json"))).path("failureAlreadyObserved").asBoolean());
    }
    @Test void sentButUnconfirmedResponsePublishesNullUsageInsteadOfThrowing() throws Exception {
        var settled=new java.util.concurrent.atomic.AtomicReference<Map<String,?>>();
        var admission=new ComparisonHttpAdmission((type,fields,key,timeout,clean)->JSON.readTree(
                "{\"opId\":\"fixture\",\"holdId\":\"fixture\",\"remainingMs\":1000}"),
                (type,fields)->settled.set(fields),()->3,()->1,()->false);
        try(var lease=admission.acquire(ComparisonHttpAdmission.Operation.CREATE,java.net.http.HttpRequest.newBuilder(
                java.net.URI.create("https://example.invalid/private")).timeout(Duration.ofSeconds(2)).POST(java.net.http.HttpRequest.BodyPublishers.noBody()).build())){
            lease.beginSend();
        }
        assertNotNull(settled.get());assertTrue((Boolean)settled.get().get("sent"));
        assertFalse((Boolean)settled.get().get("ended"));
        assertTrue(settled.get().containsKey("usageMicrounits"));assertNull(settled.get().get("usageMicrounits"));
        assertNull(settled.get().get("chargedMicrousd"));assertEquals("unknown",settled.get().get("remoteStarted"));
    }
    @Test void failedSignalSupplierCannotReplaceOriginalAcquisitionException() throws Exception {
        var signalFailed=new java.util.concurrent.atomic.AtomicBoolean();
        var original=new UncheckedIOException(new IOException(SECRET));
        var endpoint=new ComparisonEndpointPolicy(Map.of("apify","fixture","gemini","fixture","naver-local","fixture","tavily","fixture"),
                "0.0.798",new java.math.BigDecimal("0.01"),"gemini-3.5-flash-lite");
        String url="https://www.instagram.com/p/Fixture001/";
        var policy=new ComparisonAcquisitionPolicy(endpoint,new ComparisonAcquisitionPolicy.Billing(Set.of("apify"),true,true),
                new java.math.BigDecimal("0.01"),(type,fields)->{},(type,fields,key,timeout,cleanup)->{throw new AssertionError();},
                ()->{if(signalFailed.get())throw new IllegalStateException("signal failed");return 0;},
                List.of(new ComparisonAcquisitionPolicy.Input(url,true,java.time.Instant.now().plusSeconds(3600))),
                java.time.Clock.systemUTC(),directory.toRealPath(),trace());
        var delegate=new com.pinpop.extraction.application.port.out.CaptionAcquisition(){
            public com.pinpop.extraction.application.port.out.CaptionAcquisitionResult acquire(String id,com.pinpop.extraction.application.port.out.NormalizedInstagramUrl target,Context context){throw new AssertionError();}
            public com.pinpop.extraction.application.port.out.CaptionAcquisitionResult acquire(String id,com.pinpop.extraction.application.port.out.NormalizedInstagramUrl target,Context context,com.pinpop.extraction.application.port.out.CaptionAcquisitionProfile profile){
                try {
                    assertNull(policy.response(ComparisonHttpAdmission.Operation.GENERATE,null,429,new byte[0]).confirmedChargeMicrousd());
                }catch(IOException unexpected){throw new AssertionError(unexpected);}
                signalFailed.set(true);throw original;
            }
        };
        var target=new com.pinpop.extraction.application.port.out.NormalizedInstagramUrl(url,"www.instagram.com",com.pinpop.extraction.application.port.out.InputRouteKind.POST,"Fixture001");
        var caught=assertThrows(UncheckedIOException.class,()->policy.wrap(delegate).acquire("fixture",target,null,
                com.pinpop.extraction.application.port.out.CaptionAcquisitionProfile.CAPTION_WITH_PUBLIC_DERIVED_CACHE_V1));
        assertSame(original,caught);
        var record=JSON.readTree(Files.readString(firstFailure()));
        assertEquals(0,record.path("failure").path("jobSeq").asInt());
        assertEquals("java.io.UncheckedIOException",record.path("exception").path("causes").get(0).asText());
        assertFalse(Files.readString(firstFailure()).contains(SECRET));
    }
    private ComparisonFailureTrace trace()throws IOException{return new ComparisonFailureTrace(directory.toRealPath(),"00000000-0000-0000-0000-000000000001","worker",1,"a".repeat(64));}
    private Path firstFailure(){return directory.resolve("first-failure-1-worker.json");}
    private ComparisonChannel channel(OutputStream output)throws Exception{
        var bytes=new ByteArrayOutputStream();var binding=new LinkedHashMap<String,Object>();
        binding.put("type","BIND");binding.put("nonce","fixture");binding.put("generation",1);binding.put("sequence",1);
        binding.put("candidate","a".repeat(40));binding.put("planDigest","a".repeat(64));binding.put("role","worker");
        for(var key:List.of("manifest","targets","sessions","providers","comparison","arm"))binding.put(key,Map.of());
        binding.put("failurePolicy","naver-parallel-comparison-v3");
        ComparisonChannel.writeFrame(new DataOutputStream(bytes),binding);
        return new ComparisonChannel(new ByteArrayInputStream(bytes.toByteArray()),output,"worker");
    }
    @Test void databaseFailureRetainsOnlyStructuredStateAndConstraint() throws Exception {
        String secret="private-caption https://example.invalid/private token-secret";
        var failure=new StructuredSQLException(secret,"23514","extraction_jobs_naver_result_check");
        var diagnostic=ComparisonDetailedDiagnostics.databaseFailure(new DataIntegrityViolationException(secret,failure));
        assertEquals("23514",diagnostic.get("sqlState"));assertEquals("extraction_jobs_naver_result_check",diagnostic.get("constraint"));
        assertEquals(java.util.Set.of("sqlState","constraint"),diagnostic.keySet());
        assertFalse(new ObjectMapper().writeValueAsString(diagnostic).contains(secret));
        var invalid=ComparisonDetailedDiagnostics.databaseFailure(new StructuredSQLException(secret,secret,secret));
        assertNull(invalid.get("sqlState"));assertNull(invalid.get("constraint"));
        assertNull(ComparisonDetailedDiagnostics.databaseFailure(new RuntimeException(secret)));
    }
    public static class StructuredSQLException extends SQLException {
        private final ServerMetadata metadata;
        StructuredSQLException(String message,String state,String constraint){super(message,state);metadata=new ServerMetadata(constraint);}
        public ServerMetadata getServerErrorMessage(){return metadata;}
    }
    public record ServerMetadata(String name){public String getConstraint(){return name;}}
}
