package com.pinpop.placeenrichment.infrastructure.naver;

import java.net.*;
import java.time.Clock;
import java.util.concurrent.*;
import com.pinpop.placeenrichment.application.port.out.DirectPlaceEvidencePort;
import org.apache.hc.client5.http.DnsResolver;

/** Test-only routing. Production still owns URL validation, bounded transport and both decoders. */
public final class JointNaverLoopbackFixture implements AutoCloseable {
    private final ExecutorService executor;
    public final DirectPlaceEvidencePort adapter;
    public final com.pinpop.placeenrichment.application.port.out.DirectPlaceObservationPort legacy;
    public JointNaverLoopbackFixture(URI origin){this(origin,target->origin.resolve("/naver"));}
    public JointNaverLoopbackFixture(URI origin,java.util.function.Function<com.pinpop.placeenrichment.domain.mapfirst.MapFirstSourceSelection.TargetProfile,URI> search){
        this(origin,search,2);
    }
    public JointNaverLoopbackFixture(URI origin,java.util.function.Function<com.pinpop.placeenrichment.domain.mapfirst.MapFirstSourceSelection.TargetProfile,URI> search,int capacity){
        if(capacity!=2&&capacity!=4)throw new IllegalArgumentException("closed fixture capacity");
        if(!"127.0.0.1".equals(origin.getHost())||!"http".equals(origin.getScheme()))throw new IllegalArgumentException("loopback only");
        executor=new ThreadPoolExecutor(capacity,capacity,0,TimeUnit.SECONDS,new ArrayBlockingQueue<>(capacity),new ThreadPoolExecutor.AbortPolicy());
        var transport=new NaverPublicHttpTransport(executor,uri->{
            if(!"http".equals(uri.getScheme())||!origin.getAuthority().equals(uri.getAuthority())||uri.getUserInfo()!=null)
                throw new java.io.IOException("non-loopback denied");
        },new DnsResolver(){public InetAddress[] resolve(String host)throws UnknownHostException{
            if(!"127.0.0.1".equals(host))throw new UnknownHostException("loopback only");return new InetAddress[]{InetAddress.getByName(host)};
        }public String resolveCanonicalHostname(String host){return host;}},capacity);
        adapter=new NaverJointObservationAdapter(transport,Clock.systemUTC(),search,id->origin.resolve("/restaurant/"+id+"/home"));
        legacy=new NaverDirectObservationAdapter(transport,new NaverPublicPlaceParser(),Clock.systemUTC());
    }
    public void close(){executor.shutdownNow();}
}
