package com.pinpop.extractionjob.bootstrap;

import java.net.URI;
import java.time.Clock;
import java.util.UUID;
import com.pinpop.apifycapacity.application.port.in.SharedRunCapacity;
import com.pinpop.extractionjob.application.service.ExtractionJobWorkerService;
import com.pinpop.extractionjob.application.port.in.RunExtractionJobUseCase;
import com.pinpop.placeresolution.application.port.in.PreparedAsyncPlaceCandidateResolution;

/** Owned child JVM: real current Worker/checkpoint/HTTP; synthetic credential and projection only. */
public final class ParallelExtractionCrashProcess {
    public static void main(String[] args) throws Exception {
        var db=new ParallelExtractionDatabaseFixture();
        // Child borrows ONLY the parent's disposable DB; it never starts/stops a container or applies SQL.
        var source=new com.zaxxer.hikari.HikariDataSource(); source.setJdbcUrl(args[0]);
        source.setUsername("pinpop_auth_runtime"); source.setPassword("offline-w3-runtime"); source.setMaximumPoolSize(2);
        db.runtime=source; db.jdbc=org.springframework.jdbc.core.simple.JdbcClient.create(source);
        db.manager=new org.springframework.jdbc.support.JdbcTransactionManager(source);
        db.tx=new org.springframework.transaction.support.TransactionTemplate(db.manager); db.tx.setTimeout(3);
        byte[] key=new byte[32]; java.util.Arrays.fill(key,(byte)19);
        db.cipher=new com.pinpop.extractionjob.infrastructure.crypto.AesGcmExtractionDataCipher(java.util.Map.of("data-w3",key),"data-w3",new java.security.SecureRandom());
        db.keys=new com.pinpop.extractionjob.infrastructure.crypto.InMemoryExtractionDigestKeys(java.util.Map.of("digest-w3",key),"digest-w3");
        try(source;var context=db.capacityContext(1)) {
            var capacity=context.getBean(SharedRunCapacity.class);
            var client=new com.pinpop.extraction.infrastructure.apify.ApifyClient(URI.create(args[1]),
                    new com.pinpop.extraction.infrastructure.apify.LoopbackOnlyApifyHttpTransport(new com.pinpop.extraction.infrastructure.apify.JdkApifyHttpTransport(
                        java.net.http.HttpClient.newBuilder().followRedirects(java.net.http.HttpClient.Redirect.NEVER).build())),
                    new tools.jackson.databind.ObjectMapper(),Clock.systemUTC(),System::nanoTime,ignored->{},(id,remaining)-> {
                        var permit=capacity.workerPermit(UUID.fromString(id));
                        return new com.pinpop.extraction.application.port.out.RemoteRunCapacity.Permit() {
                            public boolean start(){return permit.start();} public void notCreated(){permit.notCreated();}
                            public void finish(boolean confirmed){permit.finish(confirmed);} public void close(){permit.close();}
                        };
                    });
            var worker=new ExtractionJobWorkerService(db.workerStore(),command->{
                client.acquire(command.requestId(),((com.pinpop.extraction.application.port.out.InstagramUrlValidation.Valid)
                    com.pinpop.extraction.application.port.out.InstagramUrlValidation.validate(command.rawUrl())).url(),
                    new com.pinpop.extraction.infrastructure.apify.ApifyConfiguration("offline-w3","1.2.3",new java.math.BigDecimal("0.05")));
                return new PreparedAsyncPlaceCandidateResolution(PreparedAsyncPlaceCandidateResolution.Outcome.NO_CANDIDATE,false,null,null);
            },Clock.systemUTC(),capacity).withRunAdmission(new DrainingWorkerRunAdmission(1));
            if(worker.run(UUID.fromString(args[2]))!=RunExtractionJobUseCase.Outcome.ACK) throw new IllegalStateException("restart did not settle");
        }
    }
}
