package com.pinpop.extraction.infrastructure.publicdocument;

import com.pinpop.extraction.application.port.out.*;
import java.nio.file.*;
import java.nio.file.attribute.PosixFilePermissions;
import java.net.URI;
import java.time.*;
import java.util.*;
import java.util.concurrent.TimeUnit;
import java.security.MessageDigest;
import tools.jackson.databind.json.JsonMapper;
import tools.jackson.core.StreamReadFeature;

/** Explicit direct-only, one pass. No Spring, credential, database, model or fallback binding. */
public final class InstagramDirectAcquisitionProbe {
    static final String INPUT_SHA="6c2b5b00fb4b5926af66902d00c70d8c815d1a8e6b39e3598ea4b2887a2dd631";
    static final JsonMapper JSON=JsonMapper.builder().enable(StreamReadFeature.STRICT_DUPLICATE_DETECTION).build();
    private InstagramDirectAcquisitionProbe() { }
    public static void main(String[] args) throws Exception {
        // Missing arguments are a dry run and can never reach the transport.
        if(args.length!=7){System.out.println("direct_probe dry_run=true calls=0");return;}
        if(!Set.of("dry-run","live").contains(args[0])||!Set.of("before","after").contains(args[5])
                ||!args[4].matches("[0-9a-f]{40}")||!args[6].matches("[a-z0-9-]{1,40}"))
            throw new IllegalArgumentException("invalid closed probe arguments");
        var targets=targets(Path.of(args[1]),args[2]);
        if(args[0].equals("dry-run")){System.out.println("direct_probe dry_run=true inputs="+targets.size()+" calls=0");return;}
        // One new private directory is the no-silent-replay marker, before any external GET.
        Path out=Path.of(args[3]);Files.createDirectory(out,PosixFilePermissions.asFileAttribute(PosixFilePermissions.fromString("rwx------")));
        var header=new LinkedHashMap<String,Object>();
        header.put("phase",args[5]);header.put("source",args[4]);header.put("manifestSHA256",args[2]);
        header.put("networkClass",args[6]);header.put("startedAt",Instant.now().toString());
        header.put("planned",targets.size());header.put("paidProviderCalls",0);header.put("databaseCalls",0);
        header.put("adapterClassSHA256",classHash(InstagramPublicDocumentAcquisition.class));
        header.put("parserClassSHA256",classHash(InstagramMetadataCaptionParser.class));
        write(out.resolve("start.json"),header);
        var rows=new ArrayList<Map<String,Object>>();int gets=0;long last=0;
        try(var transport=new InstagramPublicDocumentAcquisition(Clock.systemUTC())) {
            for(int i=0;i<targets.size();i++) {
                if(last!=0){long remaining=TimeUnit.SECONDS.toNanos(1)-(System.nanoTime()-last);if(remaining>0)TimeUnit.NANOSECONDS.sleep(remaining);}
                last=System.nanoTime();
                var result=transport.acquire(new PublicDocumentAcquisition.Command(targets.get(i),Duration.ofSeconds(5),()->false));
                gets+=result.physicalGets();if(gets>150)throw new IllegalStateException("physical GET bound violated");
                var row=new LinkedHashMap<String,Object>();row.put("index",i+1);row.put("observedAt",Instant.now().toString());
                row.put("outcome",result.outcome().name());row.put("reason",result.reason().name());
                row.put("detail",result.detail().name());row.put("location",result.location().name());
                row.put("taskTerminated",result.taskTerminated());row.put("physicalGets",result.physicalGets());
                row.put("durationMillis",result.durationNanos()/1_000_000.0);rows.add(row);
                write(out.resolve(String.format(Locale.ROOT,"row-%03d.json",i+1)),row);
                System.out.println("direct_probe index="+(i+1)+" outcome="+result.outcome()+" reason="+result.reason()+" detail="+result.detail()+" location="+result.location());
                if(!result.taskTerminated()||result.outcome()==PublicDocumentAcquisition.Outcome.RATE_LIMITED||result.outcome()==PublicDocumentAcquisition.Outcome.BLOCKED||result.reason()==PublicDocumentAcquisition.Reason.LOGIN_SHELL||Thread.currentThread().isInterrupted())break;
            }
        }
        var end=new LinkedHashMap<String,Object>(header);end.put("finishedAt",Instant.now().toString());
        end.put("observed",rows.size());end.put("notOffered",targets.size()-rows.size());end.put("physicalGets",gets);end.put("rows",rows);
        write(out.resolve("result.json"),end);
    }
    static List<NormalizedInstagramUrl> targets(Path manifest,String expected) throws Exception {
        byte[] bytes=Files.readAllBytes(manifest);
        if(bytes.length>65536||!INPUT_SHA.equals(expected)||!sha(bytes).equals(expected))throw new IllegalArgumentException("manifest binding rejected");
        var tree=JSON.readTree(bytes);if(!tree.isArray()||tree.size()!=50)throw new IllegalArgumentException("expected fixed50");
        var targets=new ArrayList<NormalizedInstagramUrl>();var seen=new HashSet<String>();
        for(var item:tree){
            if(!item.isObject()||item.size()!=1||!item.path("url").isTextual())throw new IllegalArgumentException("invalid manifest row");
            URI uri=URI.create(item.path("url").asString());
            if(!"https".equals(uri.getScheme())||!"www.instagram.com".equals(uri.getHost())||uri.getRawUserInfo()!=null||uri.getPort()!=-1)
                throw new IllegalArgumentException("manifest target rejected");
            var match=java.util.regex.Pattern.compile("/(p|reel|reels)/([A-Za-z0-9_-]{5,64})/").matcher(uri.getRawPath());
            if(!match.matches())throw new IllegalArgumentException("manifest path rejected");
            String code=match.group(2),url="https://www.instagram.com/"+match.group(1)+"/"+code+"/";
            if(!seen.add(url))throw new IllegalArgumentException("duplicate source");
            targets.add(new NormalizedInstagramUrl(url,"www.instagram.com",match.group(1).equals("p")?InputRouteKind.POST:match.group(1).equals("reel")?InputRouteKind.REEL:InputRouteKind.REELS,code));
        }
        return List.copyOf(targets);
    }
    static String classHash(Class<?> type)throws Exception {try(var in=type.getResourceAsStream(type.getSimpleName()+".class")){return sha(Objects.requireNonNull(in).readAllBytes());}}
    static String sha(byte[] bytes)throws Exception{return HexFormat.of().formatHex(MessageDigest.getInstance("SHA-256").digest(bytes));}
    static void write(Path path,Object value)throws Exception{Files.writeString(path,JSON.writeValueAsString(value)+"\n",StandardOpenOption.CREATE_NEW);Files.setPosixFilePermissions(path,PosixFilePermissions.fromString("rw-------"));}
}
