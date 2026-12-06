package com.pinpop.extractionjob.benchmark.comparison;

import java.io.*;
import java.net.*;
import java.net.http.*;
import java.nio.file.*;
import java.nio.file.attribute.PosixFilePermissions;
import java.time.Duration;
import java.util.*;
import java.util.function.LongSupplier;
import com.pinpop.extractionjob.benchmark.CapacityComparisonProviders;
import com.pinpop.extraction.infrastructure.apify.*;
import com.pinpop.modelinference.infrastructure.gemini.*;
import com.pinpop.placeresolution.infrastructure.kakao.*;
import org.springframework.beans.factory.config.BeanPostProcessor;
import tools.jackson.databind.ObjectMapper;

/** Strict synthetic launcher. Excluded from the operator's closed comparison.jar. */
public final class ComparisonLoopbackRuntime {
    public static void main(String[] args)throws Exception {
        if((args.length!=1&&args.length!=2)||!Set.of("api","worker").contains(args[0]))throw new IllegalArgumentException("fixture role");
        var fault=args.length==2?ComparisonFaultScripts.parse(args[1]):ComparisonFaultScripts.Case.NORMAL;
        var diagnostic=System.err;System.setOut(new PrintStream(OutputStream.nullOutputStream()));System.setErr(new PrintStream(OutputStream.nullOutputStream()));
        Path directory=null;
        try(var channel=ComparisonChannel.inherited(args[0]);var client=HttpClient.newBuilder().connectTimeout(Duration.ofSeconds(2)).followRedirects(HttpClient.Redirect.NEVER).build()){
            directory=Path.of(channel.binding().path("targets").path("proofDirectory").asText());
            for(var captured:channel.binding().path("providers")){
                var key=new ObjectMapper().readTree(captured.asText()).path("credential").asText();
                if(!key.equals("synthetic-fixture")&&!key.equals("{\"clientId\":\"synthetic-fixture\",\"clientSecret\":\"synthetic-fixture\"}"))throw new IllegalArgumentException("fixture keys only");
            }
            var plan=new ObjectMapper().readTree("""
                {"providerConcurrentCap":{"apify":4,"gemini":2,"naver-local":4,"tavily":4},
                 "providerDelayMillis":{"apify":40,"gemini":40,"naver-local":25,"tavily":25}}
                """);
            var entered=directory.resolve("fixture-"+channel.binding().path("generation").asLong()+"-STOP_BACKLOG-entered.json");
            var release=directory.resolve("fixture-"+channel.binding().path("generation").asLong()+"-STOP_BACKLOG-release");
            Runnable beforeCreate=()->{
                if(fault!=ComparisonFaultScripts.Case.STOP_BACKLOG)return;
                try{
                    if(!Files.exists(entered)){Files.writeString(entered,"{\"entered\":true}",StandardOpenOption.CREATE_NEW);Files.setPosixFilePermissions(entered,PosixFilePermissions.fromString("rw-------"));}
                    long until=System.nanoTime()+java.util.concurrent.TimeUnit.SECONDS.toNanos(8);
                    while(!Files.exists(release)&&System.nanoTime()<until)Thread.sleep(10);
                    if(!Files.exists(release))throw new IllegalStateException("finite fixture latch elapsed");
                }catch(InterruptedException e){Thread.currentThread().interrupt();throw new IllegalStateException("fixture interrupted");}
                catch(IOException e){throw new IllegalStateException("fixture marker unavailable");}
            };
            try(var providers=new CapacityComparisonProviders(plan,beforeCreate,fault)){
                try{ComparisonRuntime.execute(args[0],channel,context->context.getBeanFactory().addBeanPostProcessor(new Transports(client,providers.origin())));}
                finally{var summary=directory.resolve("fixture-provider-counts-"+channel.binding().path("generation").asLong()+"-"+args[0]+".json");
                Files.write(summary,new ObjectMapper().writeValueAsBytes(Map.of("role",args[0],"faultCase",fault.name(),"calls",providers.counts(),"maxOverlap",providers.maxima())),StandardOpenOption.CREATE_NEW);
                Files.setPosixFilePermissions(summary,PosixFilePermissions.fromString("rw-------"));}
            }
        }catch(Throwable failure){
            var safe=new StringBuilder();for(var cause=failure;cause!=null;cause=cause.getCause()){
                safe.append(cause.getClass().getName()).append('\n');Arrays.stream(cause.getStackTrace()).limit(5).forEach(frame->safe.append(frame).append('\n'));
            }
            diagnostic.print(safe);if(directory!=null){var p=directory.resolve("fixture-failure-"+args[0]+".txt");Files.writeString(p,safe);Files.setPosixFilePermissions(p,PosixFilePermissions.fromString("rw-------"));}System.exit(1);
        }
    }
    private record Transports(HttpClient client,URI origin)implements BeanPostProcessor {
        @Override public Object postProcessAfterInitialization(Object bean,String name){return switch(name){
            case "apifyHttpTransport" -> (ApifyHttpTransport)(request,cap)->new JdkApifyHttpTransport(client).send(map(request,Set.of("api.apify.com")),cap);
            case "geminiHttpTransport" -> (GeminiHttpTransport)(request,cap)->new JdkGeminiHttpTransport(client).send(map(request,Set.of("generativelanguage.googleapis.com")),cap);
            case "kakaoHttpTransport" -> new KakaoHttpTransport(){
                private final JdkKakaoHttpTransport delegate=new JdkKakaoHttpTransport(client);
                public KakaoBoundedResponse send(HttpRequest r,int c)throws IOException,InterruptedException,KakaoResponseTooLargeException,KakaoTransportProtocolException{return delegate.send(map(r,Set.of("naverapihub.apigw.ntruss.com","api.tavily.com")),c);}
                public KakaoBoundedResponse send(HttpRequest r,int c,long d,LongSupplier n)throws IOException,InterruptedException,KakaoResponseTooLargeException,KakaoTransportProtocolException{return delegate.send(map(r,Set.of("naverapihub.apigw.ntruss.com","api.tavily.com")),c,d,n);}
                public KakaoBoundedResponse send(HttpRequest r,int c,long d,LongSupplier n,Runnable b)throws IOException,InterruptedException,KakaoResponseTooLargeException,KakaoTransportProtocolException{return delegate.send(map(r,Set.of("naverapihub.apigw.ntruss.com","api.tavily.com")),c,d,n,b);}
            };
            default -> bean;
        };}
        private HttpRequest map(HttpRequest request,Set<String> hosts)throws IOException{
            URI uri=request.uri();if(!uri.getScheme().equals("https")||!hosts.contains(uri.getHost())||uri.getPort()!=-1||uri.getUserInfo()!=null||uri.getFragment()!=null)throw new IOException("nonfixture route denied");
            var mapped=HttpRequest.newBuilder(URI.create(origin+uri.getRawPath()+(uri.getRawQuery()==null?"":"?"+uri.getRawQuery())))
                .method(request.method(),request.bodyPublisher().orElse(HttpRequest.BodyPublishers.noBody()));
            request.timeout().ifPresent(mapped::timeout);request.headers().map().forEach((key,values)->{if(!Set.of("host","content-length").contains(key.toLowerCase(Locale.ROOT)))values.forEach(v->mapped.header(key,v));});return mapped.build();
        }
    }
    private ComparisonLoopbackRuntime(){}
}
