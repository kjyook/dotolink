package com.pinpop.placeenrichment.bootstrap.local;
import com.pinpop.placeenrichment.infrastructure.persistence.*;
import com.pinpop.placeenrichment.domain.persistence.*;
import com.pinpop.placeenrichment.domain.persistence.SharedEnrichmentSourceProfile.*;
import com.pinpop.placeenrichment.worker.messaging.*;
import com.rabbitmq.client.*;
import org.springframework.jdbc.datasource.DriverManagerDataSource;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.jdbc.support.JdbcTransactionManager;
import org.springframework.transaction.support.TransactionTemplate;
import java.time.*;
import java.util.*;
/** Explicit developer preflight. No provider bindings, no admission, no new job or quota reservation. */
public final class SharedLocalRuntime {
    private static String env(String name){String value=System.getenv(name);if(value==null||value.isBlank())throw new IllegalStateException("LOCAL_INPUT_MISSING");return value;}
    public static void main(String[] args){try{
        if(args.length!=1||!Set.of("inspect","up","down").contains(args[0])||!"true".equals(env("PINPOP_SHARED_LOCAL_DEVELOPER_ENABLED")))throw new IllegalStateException("LOCAL_MODE_REQUIRED");
        String url=env("PINPOP_AUTH_DB_JDBC_URL");if(!url.equals("jdbc:postgresql://postgres:5432/pinpop"))throw new IllegalStateException("LOCAL_TARGET_REQUIRED");
        var ds=new DriverManagerDataSource(url,env("PINPOP_AUTH_DB_USERNAME"),env("PINPOP_AUTH_DB_PASSWORD"));var jdbc=JdbcClient.create(ds);var tx=new TransactionTemplate(new JdbcTransactionManager(ds));tx.setTimeout(10);
        var policies=new JdbcSharedUsePolicyState(jdbc);if(args[0].equals("inspect")){System.out.println(policies.read().revision());return;}
        var applied=policies.read();var target=args[0].equals("down")?(applied.pending()!=null?applied.pending():applied.active()):new SharedEnrichmentJsonCodec().readPolicy(env("PINPOP_SHARED_PLACE_ENRICHMENT_POLICY"));if(target==null)throw new IllegalStateException("POLICY_UNAVAILABLE");long expected=Long.parseLong(env("PINPOP_SHARED_LOCAL_EXPECTED_REVISION"));
        var application=new com.pinpop.placeenrichment.application.service.policy.ApplySharedUsePolicyService(policies,new com.pinpop.placeenrichment.application.port.out.persistence.NeutralEnrichmentTransactions(){public <T>T read(java.util.function.Supplier<T> work){return tx.execute(s->work.get());}public <T>T write(java.util.function.Supplier<T> work){return tx.execute(s->work.get());}});
        var jobs=new JdbcSharedEnrichmentStore(jdbc);var maintenance=new SharedEnrichmentMaintenanceStore(jdbc);
        if(!Boolean.TRUE.equals(tx.execute(s->{jdbc.sql("set local role pinpop_auth_runtime").update();return jobs.ready();})))throw new IllegalStateException("SHARED_SCHEMA_UNAVAILABLE");
        if(args[0].equals("up"))application.prepare(expected,target);
        // Every outstanding attempt retains its original deadline and conservative UNKNOWN amount.
        long end=System.nanoTime()+Duration.ofSeconds(335).toNanos();
        while(true){tx.execute(s->{int count;do{count=jobs.supervise();}while(count==100);maintenance.supervised(false);return null;});
            boolean active=jdbc.sql("select exists(select 1 from pinpop.shared_place_enrichment_jobs where terminal_at is null)").query(Boolean.class).single();if(!active)break;
            if(System.nanoTime()>=end)throw new IllegalStateException("SETTLEMENT_INCOMPLETE");Thread.sleep(1000);
        }
        // Other live pipelines have their own recovery authority: never blindly re-dispatch their pending work.
        if(jdbc.sql("select exists(select 1 from pinpop.neutral_place_enrichment_jobs where status in ('PENDING','PROCESSING','RETRY_WAIT'))").query(Boolean.class).single())throw new IllegalStateException("LEGACY_SETTLEMENT_REQUIRED");
        if(jdbc.sql("select exists(select 1 from pinpop.extraction_jobs where status in ('QUEUED','PROCESSING')) or exists(select 1 from pinpop.place_enrichment_jobs where status in ('PENDING','PROCESSING','RETRY_WAIT'))").query(Boolean.class).single())throw new IllegalStateException("OTHER_PIPELINE_SETTLEMENT_REQUIRED");
        try(var objects=java.util.ServiceLoader.load(com.pinpop.placeimage.application.port.in.OpenSharedLocalImageMaintenanceUseCase.class).findFirst().orElseThrow().open()){
            if(objects==null||!objects.ready())throw new IllegalStateException("LOCAL_STORAGE_UNAVAILABLE");
            tx.execute(s->{
                // A notebook cannot promise a hard external deletion while powered off.
                for(var source:target.sources())for(boolean image:new boolean[]{false,true}){var g=image?source.images():source.information();if(g.retentionLimit()!=null&&g.retentionLimit().mode()!=Mode.NONE)
                    jdbc.sql("update pinpop.shared_place_enrichment_source_uses set revoked_at=coalesce(revoked_at,date_trunc('second',clock_timestamp())) where source=:source and purpose=:purpose").param("source",source.source().name()).param("purpose",image?"IMAGE":"GRAPH").update();}
                if(target.localQueryInput().retentionLimit()!=null&&target.localQueryInput().retentionLimit().mode()!=Mode.NONE)jdbc.sql("update pinpop.shared_place_enrichment_roots set canonical_name=null,canonical_address=null,address_kind=null,input_rights=null where input_rights is not null").update();
                maintenance.suppress(target.sources());return null;
            });
            long cleanupEnd=System.nanoTime()+Duration.ofSeconds(35).toNanos();
            while(true){var pending=tx.execute(s->maintenance.claim());for(var deletion:pending){boolean absent=objects.delete(deletion.image(),Duration.ofSeconds(5));tx.execute(s->{maintenance.complete(deletion,absent);return null;});}
                long backlog=maintenance.counts()[1];if(backlog==0)break;if(System.nanoTime()>=cleanupEnd)throw new IllegalStateException("LOCAL_CLEANUP_INCOMPLETE");Thread.sleep(200);
            }
        }
        acknowledgeTerminal(jdbc);
        if(args[0].equals("up"))application.activate(expected,target.digest());tx.execute(s->{maintenance.cleaned();return null;});
        System.out.println("shared-local: preflight complete (provider calls=0)");
    }catch(Exception e){System.err.println("shared-local: preflight FAILED_CLOSED");System.exit(70);}}
    private static void acknowledgeTerminal(JdbcClient jdbc)throws Exception{
        var factory=new ConnectionFactory();factory.setHost("rabbitmq");factory.setPort(5672);factory.setVirtualHost("/pinpop");factory.setUsername(env("PINPOP_RABBITMQ_USERNAME"));factory.setPassword(env("PINPOP_RABBITMQ_PASSWORD"));factory.setAutomaticRecoveryEnabled(false);factory.setConnectionTimeout(5000);factory.setHandshakeTimeout(5000);
        try(var connection=factory.newConnection();var channel=connection.createChannel()){
            String queue="pinpop.place-enrichment.v1.primary";
            // On first start no queue exists. Passive probe uses a disposable channel, so a missing queue is harmless.
            boolean exists;var probe=connection.createChannel();
            try{try{probe.queueDeclarePassive(queue);exists=true;}catch(java.io.IOException missing){var reason=probe.getCloseReason();if(reason==null||!(reason.getReason() instanceof AMQP.Channel.Close close)||close.getReplyCode()!=404)throw missing;exists=false;}}
            finally{probe.abort();} // Passive 404 already closes the channel; close() would throw again.
            if(!exists)return;
            int bound=channel.queueDeclarePassive(queue).getMessageCount();if(bound>1000)throw new IllegalStateException("LOCAL_QUEUE_BOUND");
            var converter=new StrictPlaceEnrichmentMessagePropertiesConverter();var decoder=new PlaceEnrichmentRequestDecoder();
            for(int i=0;i<bound;i++){var delivery=channel.basicGet(queue,false);if(delivery==null)break;boolean terminal=false;
                try{var properties=converter.toMessageProperties(delivery.getProps(),delivery.getEnvelope(),"UTF-8");var request=decoder.decode(new org.springframework.amqp.core.Message(delivery.getBody(),properties));
                    if(request.profile().equals("shared-place-enrichment.v1"))terminal=jdbc.sql("select exists(select 1 from pinpop.shared_place_enrichment_jobs where id=:id and requested_at=:at and terminal_at is not null)").param("id",request.jobId()).param("at",request.requestedAt().atOffset(ZoneOffset.UTC)).query(Boolean.class).single();
                    else if(request.profile().equals("naver-direct-enrichment.v1"))terminal=jdbc.sql("select exists(select 1 from pinpop.neutral_place_enrichment_jobs where id=:id and requested_at=:at and status in ('READY','PARTIAL','EMPTY','FAILED','SKIPPED'))").param("id",request.jobId()).param("at",request.requestedAt().atOffset(ZoneOffset.UTC)).query(Boolean.class).single();
                }catch(RuntimeException malformed){/* Unknown/malformed delivery is retained, never acknowledged as successful. */}
                if(!terminal){channel.basicNack(delivery.getEnvelope().getDeliveryTag(),false,true);throw new IllegalStateException("LOCAL_QUEUE_UNCONFIRMED");}channel.basicAck(delivery.getEnvelope().getDeliveryTag(),false);
            }
        }
    }
}
