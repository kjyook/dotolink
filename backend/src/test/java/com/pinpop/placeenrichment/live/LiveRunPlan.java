package com.pinpop.placeenrichment.live;

import java.io.*;
import java.math.BigDecimal;
import java.nio.charset.StandardCharsets;
import java.nio.file.*;
import java.security.MessageDigest;
import java.time.*;
import java.util.*;
import java.util.concurrent.TimeUnit;
import tools.jackson.core.*;
import tools.jackson.core.json.JsonFactory;
import tools.jackson.databind.*;
import tools.jackson.databind.json.JsonMapper;

/** Test-run authority only. The existing merged Terminal gate runs before any provider key is read. */
final class LiveRunPlan {
 static final String FEATURE="naver-direct-live-response-repair";
 static final JsonMapper RECEIPTS=JsonMapper.builder(JsonFactory.builder().enable(StreamReadFeature.STRICT_DUPLICATE_DETECTION).streamReadConstraints(StreamReadConstraints.builder().maxNestingDepth(32).maxStringLength(16384).maxNumberLength(64).build()).build()).enable(DeserializationFeature.FAIL_ON_TRAILING_TOKENS).build();
 static final Set<String> PROVIDERS=Set.of("search.naver.com","api.tavily.com","generativelanguage.googleapis.com");
 static final JsonMapper JSON=JsonMapper.builder(JsonFactory.builder().enable(StreamReadFeature.STRICT_DUPLICATE_DETECTION)
  .streamReadConstraints(StreamReadConstraints.builder().maxNestingDepth(8).maxStringLength(4096).maxNumberLength(32).build()).build())
  .enable(DeserializationFeature.FAIL_ON_TRAILING_TOKENS).build();
 record Input(String id,String name,String address) {
  Input {require(id!=null&&id.matches("[a-z][a-z0-9-]{0,31}"));safe(name,200);safe(address,400);}
  LiveStoredInputs.Input stored(){return new LiveStoredInputs.Input(name,address);}
 }
 final String id,sourceRef,account,app,profilesSha256,baseRightsSha256,budgetSha256;
 final List<Input> inputs;
 final Instant deadline;
 final int maxSeconds;
 final BigDecimal maxUsd;
 final Path output;
 final String sha256;
 private LiveRunPlan(JsonNode n,byte[] bytes,Instant now) {
  keys(n,"schemaVersion","executionId","sourceRef","account","app","profilesSha256","baseRightsSha256","budgetSha256","inputs","providerHosts","maxProviderCalls","maxImageCandidates","maxUsd","deadline","maxSeconds","output");
  require(text(n,"schemaVersion").equals("pinpop-live-response-run.v1"));
  id=text(n,"executionId");require(id.matches("[a-z0-9]+(?:-[a-z0-9]+)*")&&id.length()<=100);
  sourceRef=hash(n,"sourceRef",40);account=text(n,"account");app=text(n,"app");safe(account,256);safe(app,256);
  profilesSha256=hash(n,"profilesSha256",64);baseRightsSha256=hash(n,"baseRightsSha256",64);budgetSha256=hash(n,"budgetSha256",64);
  require(n.path("inputs").isArray()&&n.path("inputs").size()==10);
  var rows=new ArrayList<Input>();for(var row:n.path("inputs")){keys(row,"id","name","address");rows.add(new Input(text(row,"id"),text(row,"name"),text(row,"address")));}
  require(rows.stream().map(Input::id).distinct().count()==10&&rows.stream().map(r->r.stored().name()+"\n"+r.stored().address()).distinct().count()==10);inputs=List.copyOf(rows);
  require(n.path("providerHosts").isArray()&&n.path("providerHosts").size()==PROVIDERS.size());
  var hosts=new HashSet<String>();for(var host:n.path("providerHosts")){require(host.isString());hosts.add(host.asString());}require(hosts.equals(PROVIDERS));
  require(integer(n,"maxProviderCalls")==160&&integer(n,"maxImageCandidates")==80);
  String usd=text(n,"maxUsd");require(usd.matches("(?:0|[1-9][0-9]?)(?:\\.[0-9]{1,12})?"));maxUsd=new BigDecimal(usd);require(maxUsd.signum()>0&&maxUsd.compareTo(BigDecimal.TEN)<=0);
  String until=text(n,"deadline");require(until.matches("[0-9]{4}-[0-9]{2}-[0-9]{2}T[0-9]{2}:[0-9]{2}:[0-9]{2}Z"));deadline=Instant.parse(until);require(deadline.isAfter(now));
  maxSeconds=integer(n,"maxSeconds");require(maxSeconds>=60&&maxSeconds<=1800);
  output=Path.of(text(n,"output"));require(output.toString().equals("/private/tmp/pinpop-live-response-"+id));
  sha256=digest(bytes);
 }
 static LiveRunPlan parse(byte[] bytes,Instant now) {
  try{require(bytes.length>0&&bytes.length<=65536);return new LiveRunPlan(JSON.readTree(bytes),bytes,now);}
  catch(RuntimeException invalid){throw new IllegalArgumentException("invalid live run plan");}
 }
 static LiveRunPlan read(Path path,Instant now)throws IOException {
  require(path.isAbsolute()&&path.normalize().equals(path)&&path.startsWith(Path.of("/private/tmp")));
  require(!Files.isSymbolicLink(path)&&Files.isRegularFile(path,LinkOption.NOFOLLOW_LINKS)&&path.toRealPath().equals(path));
  try(var stream=Files.newInputStream(path)){return parse(stream.readNBytes(65537),now);}
 }
 String recordPath(){return "docs/executions/"+FEATURE+"/"+id+".md";}
 String command(Path path){return "./gradlew naverLiveResponse --args='--live "+recordPath()+" "+path+"'";}
 void authorize(Path root,Path path,String record)throws Exception {
  require(record.equals(recordPath())&&path.toString().matches("/private/tmp/[A-Za-z0-9/_-]+\\.json"));
  String gate=command(root,List.of("bash","scripts/harness/validate-executions.sh","--require-merged-approved",record));
  require(gate.lines().anyMatch(line->line.equals("merged approval gate passed"))&&gate.lines().anyMatch(line->line.equals("approved execution command: "+command(path))));
  String content=Files.readString(root.resolve(record),StandardCharsets.UTF_8);
  require(content.lines().anyMatch(line->line.startsWith("Execution scope: ")&&Arrays.asList(line.substring(17).split("; ")).contains("plan-sha256="+sha256)));
  command(root,List.of("git","merge-base","--is-ancestor",sourceRef,"HEAD"));
  command(root,List.of("git","diff","--quiet",sourceRef,"HEAD","--","backend","frontend","infra/postgresql","package.json","pnpm-lock.yaml","pnpm-workspace.yaml"));
  assertIdentity(root,path);
 }
 void assertIdentity(Path root,Path path)throws Exception {
  require(Instant.now().isBefore(deadline)&&read(path,Instant.now()).sha256.equals(sha256));
  require(command(root,List.of("git","rev-parse","HEAD")).strip().equals(command(root,List.of("git","rev-parse","origin/develop")).strip()));
  require(command(root,List.of("git","status","--porcelain=v1","--untracked-files=all")).isEmpty());
 }
 static String command(Path root,List<String> args)throws Exception {
  var builder=new ProcessBuilder(args).directory(root.toFile()).redirectErrorStream(true);
  // Gate/Git never need provider credentials; forward only the tool path and temporary directory.
  String path=System.getenv("PATH");builder.environment().clear();if(path!=null)builder.environment().put("PATH",path);
  builder.environment().put("TMPDIR","/private/tmp");
  var output=Files.createTempFile("pinpop-live-gate-",".log");
  try {
   Process child=builder.redirectOutput(output.toFile()).start();
   try{if(!child.waitFor(60,TimeUnit.SECONDS)||child.exitValue()!=0)throw new IllegalStateException("live execution authority check failed");}
   finally{if(child.isAlive())child.destroyForcibly();}
   require(Files.size(output)<=1048576);return Files.readString(output,StandardCharsets.UTF_8);
  } finally{Files.deleteIfExists(output);}
 }
 static String digest(byte[] bytes) {
  try{return HexFormat.of().formatHex(MessageDigest.getInstance("SHA-256").digest(bytes));}catch(java.security.NoSuchAlgorithmException impossible){throw new IllegalStateException("SHA-256 unavailable");}
 }
 static void keys(JsonNode n,String...allowed){require(n.isObject());var actual=new HashSet<String>();n.properties().forEach(e->actual.add(e.getKey()));require(actual.equals(Set.of(allowed)));}
 static String text(JsonNode n,String key){require(n.path(key).isString());return n.path(key).asString();}
 static String hash(JsonNode n,String key,int count){String value=text(n,key);require(value.matches("[a-f0-9]{"+count+"}"));return value;}
 static int integer(JsonNode n,String key){var value=n.path(key);require(value.isIntegralNumber()&&value.canConvertToInt());return value.asInt();}
 static void safe(String value,int max){require(value!=null&&!value.isBlank()&&value.length()<=max&&value.codePoints().noneMatch(Character::isISOControl));}
 static void require(boolean value){if(!value)throw new IllegalArgumentException("live run precondition failed");}
 @Override public String toString(){return "LiveRunPlan[<redacted>]";}
}
