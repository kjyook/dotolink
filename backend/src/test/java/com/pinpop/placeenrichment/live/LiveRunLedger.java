package com.pinpop.placeenrichment.live;

import com.pinpop.placeenrichment.application.port.out.persistence.NeutralEnrichmentJobPort;
import com.pinpop.placeenrichment.domain.persistence.NeutralEnrichmentCall;
import com.pinpop.placeimage.application.port.out.ImageFailure;
import java.io.*;
import java.lang.reflect.*;
import java.math.BigDecimal;
import java.nio.ByteBuffer;
import java.nio.channels.*;
import java.nio.file.*;
import java.nio.file.attribute.PosixFilePermissions;
import java.time.*;
import java.util.*;
import org.testcontainers.DockerClientFactory;

/** One file lock and durable conservative reservations across sequential attempts of the same plan. */
final class LiveRunLedger implements AutoCloseable {
 private final LiveRunPlan plan;
 private final FileChannel channel;
 private final FileLock lock;
 private final Map<String,Object> state;
 private final List<Map<String,Object>> reservations,attempts;
 private final Map<String,String> jobScopes;
 private String activeCase;
 private Map<String,Object> attempt;
 private LiveRunLedger(LiveRunPlan plan,FileChannel channel,FileLock lock,Map<String,Object> state) {
  this.plan=plan;this.channel=channel;this.lock=lock;this.state=state;
  reservations=maps(state.get("reservations"));attempts=maps(state.get("attempts"));jobScopes=(Map<String,String>)state.get("jobScopes");
 }
 static LiveRunLedger open(LiveRunPlan plan,Path root)throws Exception {
  boolean fresh=false;
  try{Files.createDirectory(plan.output,PosixFilePermissions.asFileAttribute(PosixFilePermissions.fromString("rwx------")));fresh=true;}catch(FileAlreadyExistsException existing){LiveRunPlan.require(Files.isDirectory(plan.output,LinkOption.NOFOLLOW_LINKS)&&plan.output.toRealPath().equals(plan.output));}
  Path lockPath=plan.output.resolve(".lock");LiveRunPlan.require(!Files.isSymbolicLink(lockPath)&&(!Files.exists(lockPath,LinkOption.NOFOLLOW_LINKS)||Files.isRegularFile(lockPath,LinkOption.NOFOLLOW_LINKS))&&Files.getPosixFilePermissions(plan.output).equals(PosixFilePermissions.fromString("rwx------")));
  var channel=FileChannel.open(lockPath,StandardOpenOption.CREATE,StandardOpenOption.WRITE);FileLock lock=null;
  try {
   lock=channel.tryLock();LiveRunPlan.require(lock!=null);
   String recordHash=LiveRunPlan.digest(Files.readAllBytes(root.resolve(plan.recordPath())));
   Map<String,Object> state;
   if(fresh) {
    Instant now=Instant.now();var deadline=now.plusSeconds(plan.maxSeconds);if(plan.deadline.isBefore(deadline))deadline=plan.deadline;
    state=new LinkedHashMap<>();state.put("schemaVersion","pinpop-live-run-ledger.v1");state.put("planSha256",plan.sha256);state.put("recordSha256",recordHash);state.put("approvalRef",LiveRunPlan.command(root,List.of("git","rev-parse","HEAD")).strip());state.put("firstStartedAt",now.toString());state.put("deadline",deadline.toString());state.put("reservations",new ArrayList<>());state.put("attempts",new ArrayList<>());state.put("jobScopes",new LinkedHashMap<>());
   } else {
    Path file=plan.output.resolve("ledger.json");LiveRunPlan.require(Files.isRegularFile(file,LinkOption.NOFOLLOW_LINKS)&&!Files.isSymbolicLink(file)&&Files.size(file)<=1048576);
    state=LiveRunPlan.JSON.readValue(Files.readAllBytes(file),LinkedHashMap.class);
    LiveRunPlan.require(state.keySet().equals(Set.of("schemaVersion","planSha256","recordSha256","approvalRef","firstStartedAt","deadline","reservations","attempts","jobScopes"))&&state.get("schemaVersion").equals("pinpop-live-run-ledger.v1")&&state.get("planSha256").equals(plan.sha256)&&state.get("recordSha256").equals(recordHash));
    LiveRunPlan.command(root,List.of("git","merge-base","--is-ancestor",state.get("approvalRef").toString(),"HEAD"));
   }
   var ledger=new LiveRunLedger(plan,channel,lock,state);ledger.validate();if(fresh)ledger.persist();
   for(var previous:ledger.attempts) {
    // An uncertain finalization must never silently turn successful paid collection into retry work.
    if("FINALIZATION_FAILED".equals(previous.get("status")))throw new IllegalStateException("receipt finalization is UNCONFIRMED; reconcile the sealed result before resuming");
    if("FINALIZING".equals(previous.get("status"))){ledger.recoverFinalizing(previous);continue;}
    if("CLOSED".equals(previous.get("cleanup")))continue;
    // A crashed JVM cannot prove that its Node/Chromium/codec/keytool children exited.
    // Only an explicit, ledger-bound operational cleanup confirmation permits recovery.
    Path confirmation=plan.output.resolve(previous.get("id").toString()).resolve("cleanup-confirmation.json");
    if(!Files.isRegularFile(confirmation,LinkOption.NOFOLLOW_LINKS)||Files.isSymbolicLink(confirmation))throw new IllegalStateException("owned OS child cleanup is UNCONFIRMED; verify cleanup before resuming this same approved plan");
    LiveRunPlan.require(Files.size(confirmation)<=4096);
    var proof=LiveRunPlan.JSON.readTree(Files.readAllBytes(confirmation));
    LiveRunPlan.require(proof.properties().stream().map(Map.Entry::getKey).collect(java.util.stream.Collectors.toSet()).equals(Set.of("attempt","planSha256","ledgerSha256","confirmedBy","confirmedAt","statement"))&&proof.path("attempt").asString().equals(previous.get("id"))&&proof.path("planSha256").asString().equals(plan.sha256)&&proof.path("ledgerSha256").asString().equals(LiveRunPlan.digest(Files.readAllBytes(plan.output.resolve("ledger.json"))))&&proof.path("confirmedBy").asString().matches("[A-Za-z0-9_.@-]{1,100}")&&proof.path("statement").asString().equals("OWNED_OS_CHILDREN_AND_TLS_FILES_REMOVED"));
    Instant confirmed=Instant.parse(proof.path("confirmedAt").asString());LiveRunPlan.require(!confirmed.isBefore(Instant.parse(previous.get("startedAt").toString()))&&!confirmed.isAfter(Instant.now()));
    Object session=previous.get("session");if(session!=null)cleanupSession(session.toString());
    previous.put("cleanupConfirmationSha256",LiveRunPlan.digest(Files.readAllBytes(confirmation)));previous.put("cleanup","CLOSED");previous.put("status","INTERRUPTED_RECONCILED");ledger.persist();
   }
   return ledger;
  }catch(Exception|Error failure){if(lock!=null)lock.release();channel.close();throw failure;}
 }
 synchronized Path beginAttempt()throws Exception {
  requireTime();LiveRunPlan.require(attempt==null&&attempts.size()<1000);
  String id=String.format(Locale.ROOT,"attempt-%04d",attempts.size()+1);Path output=Files.createDirectory(plan.output.resolve(id),PosixFilePermissions.asFileAttribute(PosixFilePermissions.fromString("rwx------")));
  attempt=new LinkedHashMap<>();attempt.put("id",id);attempt.put("startedAt",Instant.now().toString());attempt.put("status","RUNNING");attempt.put("cleanup","CLOSED");attempts.add(attempt);persist();return output;
 }
 synchronized void resourcesStarting() {
  LiveRunPlan.require(attempt!=null);attempt.put("ownerPid",ProcessHandle.current().pid());attempt.put("ownerStartedAt",ProcessHandle.current().info().startInstant().orElseThrow().toString());attempt.put("session",DockerClientFactory.SESSION_ID);attempt.put("cleanup","UNCONFIRMED");persist();
 }
 synchronized void bind(String caseId,UUID job) {
  LiveRunPlan.require(plan.inputs.stream().anyMatch(input->input.id().equals(caseId))&&jobScopes.putIfAbsent(job.toString(),caseId)==null);activeCase=caseId;persist();
 }
 NeutralEnrichmentJobPort guard(NeutralEnrichmentJobPort delegate) {
  return (NeutralEnrichmentJobPort)Proxy.newProxyInstance(NeutralEnrichmentJobPort.class.getClassLoader(),new Class<?>[]{NeutralEnrichmentJobPort.class},(proxy,method,args)->{
   if(method.getName().equals("reserveCall")) {
    UUID job=(UUID)args[0];var operation=(NeutralEnrichmentCall.Operation)args[3];var current=delegate.find(job,false).orElseThrow();
    BigDecimal usd=operation.paid()?current.pins().budget().maxDispatchUsd().get(operation):BigDecimal.ZERO;
    if(!reserve(jobScopes.get(job.toString()),"PROVIDER",operation.name(),usd,current.pins().budget().jobMaxUsd(),job.toString()))return new NeutralEnrichmentJobPort.Reservation(NeutralEnrichmentJobPort.ReservationStatus.BUDGET_EXHAUSTED,null);
   }
   try{return method.invoke(delegate,args);}catch(InvocationTargetException failure){throw failure.getCause();}
  });
 }
 synchronized void reserveImage() {
  if(!reserve(activeCase,"IMAGE","DOWNLOAD_ENCODE",BigDecimal.ZERO,BigDecimal.ONE,null))throw new ImageFailure(ImageFailure.Reason.CANCELLED);
 }
 synchronized boolean reserve(String caseId,String kind,String operation,BigDecimal usd,BigDecimal caseCap,String job) {
  requireTime();LiveRunPlan.require(attempt!=null&&caseId!=null&&plan.inputs.stream().anyMatch(input->input.id().equals(caseId)));
  long providers=reservations.stream().filter(row->row.get("kind").equals("PROVIDER")).count();long images=reservations.size()-providers;
  long caseCalls=reservations.stream().filter(row->row.get("case").equals(caseId)&&row.get("kind").equals("PROVIDER")).count();
  BigDecimal used=reservations.stream().map(row->new BigDecimal(row.get("reservedUsd").toString())).reduce(BigDecimal.ZERO,BigDecimal::add);
  BigDecimal own=reservations.stream().filter(row->row.get("case").equals(caseId)).map(row->new BigDecimal(row.get("reservedUsd").toString())).reduce(BigDecimal.ZERO,BigDecimal::add);
  if(kind.equals("PROVIDER")&&(providers>=160||caseCalls>=16||used.add(usd).compareTo(plan.maxUsd)>0||own.add(usd).compareTo(caseCap)>0)||kind.equals("IMAGE")&&images>=80)return false;
  var row=new LinkedHashMap<String,Object>();row.put("case",caseId);row.put("kind",kind);row.put("operation",operation);row.put("reservedUsd",usd.toPlainString());row.put("attempt",attempt.get("id"));row.put("jobId",job);row.put("at",Instant.now().toString());row.put("outcome","UNKNOWN_CONSERVATIVE_RESERVATION");reservations.add(row);
  persist();return true; // fsync precedes the production DB reservation and every external dispatch.
 }
 record Completion(Set<String> collected,Set<String> verified) {
  Completion { collected=Set.copyOf(collected);verified=Set.copyOf(verified);LiveRunPlan.require(collected.containsAll(verified)); }
  Set<String> gaps(){var gaps=new TreeSet<>(collected);gaps.removeAll(verified);return Set.copyOf(gaps);}
  boolean covers(Collection<String> fixed,Collection<String> current) {
   var complete=new HashSet<>(verified);complete.addAll(current);return complete.equals(Set.copyOf(fixed));
  }
 }
 synchronized Set<String> completedCases()throws Exception {return completedEvidence().collected();}
 synchronized Completion completedEvidence()throws Exception {
  var collected=new HashSet<String>();var verified=new HashSet<String>();
  var fixed=plan.inputs.stream().map(LiveRunPlan.Input::id).collect(java.util.stream.Collectors.toSet());
  for(var item:attempts) {
   if(item.get("receiptSha256")==null||!"FINISHED".equals(item.get("status"))||!"CLOSED".equals(item.get("cleanup")))continue;
   Path file=plan.output.resolve(item.get("id").toString()).resolve("receipt.json");LiveRunPlan.require(Files.isRegularFile(file,LinkOption.NOFOLLOW_LINKS)&&LiveRunPlan.digest(Files.readAllBytes(file)).equals(item.get("receiptSha256")));
   var receipt=LiveRunPlan.RECEIPTS.readTree(Files.readAllBytes(file));
   LiveRunPlan.require(Set.of("PASS","FAILED").contains(receipt.path("result").asString())&&receipt.path("executionCleanup").asString().equals("CLOSED"));
   boolean whole=receipt.path("result").asString().equals("PASS")||receipt.path("attemptVerification").asString().equals("PASS")&&receipt.path("nativePreview").asString().equals("PASS");
   for(var row:receipt.path("cases"))if(row.path("verification").asString().equals("PASS")) {
    String id=row.path("case").asString();LiveRunPlan.require(fixed.contains(id));collected.add(id);if(whole)verified.add(id);
   }
  }return new Completion(collected,verified);
 }
 synchronized void finishAttempt(Path output)throws Exception {
  if(attempt==null)return;
  Path file=output.resolve("receipt.json");
  try {
   if(attempt.get("session")!=null) {
    LiveRunPlan.require(Files.isRegularFile(file,LinkOption.NOFOLLOW_LINKS));
    var runtime=LiveRunPlan.RECEIPTS.readTree(Files.readAllBytes(file));
    LiveRunPlan.require(runtime.path("cleanup").asString().equals("CLOSED_OWN_DB_QUEUE_API_TLS_BROWSER_SESSIONS"));
   }
   if(attempt.get("session")!=null)cleanupSession(attempt.get("session").toString());
   attempt.put("cleanup","CLOSED");
   if(Files.isRegularFile(file,LinkOption.NOFOLLOW_LINKS)) {
    byte[] finalized=finalReceipt(Files.readAllBytes(file));
    attempt.put("receiptSha256",LiveRunPlan.digest(finalized));attempt.put("status","FINALIZING");persist();
    atomicReceipt(file,finalized);attempt.put("status","FINISHED");
   }else attempt.put("status","INTERRUPTED_RECONCILED");
   attempt.put("finishedAt",Instant.now().toString());persist();attempt=null;
  }catch(Exception|AssertionError failure) {
   attempt.put("cleanup","UNCONFIRMED");attempt.put("status","FINALIZATION_FAILED");attempt.remove("receiptSha256");
   try {
    var receipt=Files.isRegularFile(file,LinkOption.NOFOLLOW_LINKS)?(tools.jackson.databind.node.ObjectNode)LiveRunPlan.RECEIPTS.readTree(Files.readAllBytes(file)):LiveRunPlan.JSON.createObjectNode();
    receipt.put("result","FAILED");receipt.put("executionCleanup","UNCONFIRMED");receipt.put("finalizationFailure",failure.getClass().getSimpleName());atomicReceipt(file,receipt);
   }catch(Exception secondary){Files.deleteIfExists(file);}
   try{persist();}catch(RuntimeException unavailable){/* Existing pending/failed receipt is never PASS. */}
   throw failure;
  }
 }
 private void recoverFinalizing(Map<String,Object> previous)throws Exception {
  LiveRunPlan.require("CLOSED".equals(previous.get("cleanup"))&&previous.get("receiptSha256") instanceof String hash&&hash.matches("[a-f0-9]{64}"));
  Path file=plan.output.resolve(previous.get("id").toString()).resolve("receipt.json");
  LiveRunPlan.require(Files.isRegularFile(file,LinkOption.NOFOLLOW_LINKS)&&!Files.isSymbolicLink(file)&&Files.size(file)<=16777216);
  byte[] raw=Files.readAllBytes(file),finalized=finalReceipt(raw);
  // Only the two already authorized finalization fields may change before the sealed comparison.
  LiveRunPlan.require(previous.get("receiptSha256").equals(LiveRunPlan.digest(finalized)));
  var receipt=LiveRunPlan.RECEIPTS.readTree(finalized);
  if(previous.get("session")!=null)LiveRunPlan.require(receipt.path("cleanup").asString().equals("CLOSED_OWN_DB_QUEUE_API_TLS_BROWSER_SESSIONS"));
  if(!Arrays.equals(raw,finalized))atomicReceipt(file,finalized);
  previous.put("status","FINISHED");previous.put("finishedAt",Instant.now().toString());persist();
 }
 private static byte[] finalReceipt(byte[] raw)throws IOException {
  var parsed=LiveRunPlan.RECEIPTS.readTree(raw);LiveRunPlan.require(parsed instanceof tools.jackson.databind.node.ObjectNode);
  var receipt=(tools.jackson.databind.node.ObjectNode)parsed;
  LiveRunPlan.require(Set.of("PASS_PENDING_FINALIZATION","PASS","FAILED").contains(receipt.path("result").asString()));
  LiveRunPlan.require(!receipt.has("executionCleanup")||receipt.path("executionCleanup").asString().equals("CLOSED"));
  if(receipt.path("result").asString().equals("PASS_PENDING_FINALIZATION"))receipt.put("result","PASS");
  receipt.put("executionCleanup","CLOSED");return LiveRunPlan.RECEIPTS.writeValueAsBytes(receipt);
 }
 private static void atomicReceipt(Path file,tools.jackson.databind.JsonNode receipt)throws IOException {atomicReceipt(file,LiveRunPlan.RECEIPTS.writeValueAsBytes(receipt));}
 private static void atomicReceipt(Path file,byte[] bytes)throws IOException {
  Path temporary=Files.createTempFile(file.getParent(),".receipt-",".tmp",PosixFilePermissions.asFileAttribute(PosixFilePermissions.fromString("rw-------")));
  try{try(var channel=FileChannel.open(temporary,StandardOpenOption.WRITE)){var data=ByteBuffer.wrap(bytes);while(data.hasRemaining())channel.write(data);channel.force(true);}Files.move(temporary,file,StandardCopyOption.ATOMIC_MOVE,StandardCopyOption.REPLACE_EXISTING);try(var directory=FileChannel.open(file.getParent(),StandardOpenOption.READ)){directory.force(true);}}finally{Files.deleteIfExists(temporary);}
 }
 synchronized long remainingMillis(){return Math.max(0,Duration.between(Instant.now(),Instant.parse(state.get("deadline").toString())).toMillis());}
 synchronized Map<String,Object> summary(){return Map.of("firstStartedAt",state.get("firstStartedAt"),"deadline",state.get("deadline"),"attempts",attempts.size(),"reservations",List.copyOf(reservations),"approvalRef",state.get("approvalRef"));}
 private void requireTime(){LiveRunPlan.require(remainingMillis()>0&&!Thread.currentThread().isInterrupted());}
 private void validate() {
  LiveRunPlan.require(state.get("jobScopes") instanceof Map&&attempts.size()<=1000&&reservations.size()<=240&&remainingMillis()>0);
  Instant first=Instant.parse(state.get("firstStartedAt").toString());Instant expected=first.plusSeconds(plan.maxSeconds);if(plan.deadline.isBefore(expected))expected=plan.deadline;
  LiveRunPlan.require(Instant.parse(state.get("deadline").toString()).equals(expected)&&state.get("approvalRef").toString().matches("[a-f0-9]{40}"));
  jobScopes.forEach((job,scope)->LiveRunPlan.require(UUID.fromString(job).toString().equals(job)&&plan.inputs.stream().anyMatch(input->input.id().equals(scope))));
  Set<String> ids=new HashSet<>();for(var item:attempts){String id=item.get("id").toString();LiveRunPlan.require(id.matches("attempt-[0-9]{4}")&&ids.add(id)&&Set.of("CLOSED","UNCONFIRMED").contains(item.get("cleanup")));Object session=item.get("session");LiveRunPlan.require(session==null||UUID.fromString(session.toString()).toString().equals(session));}
  BigDecimal used=BigDecimal.ZERO;long calls=0,images=0;var byCase=new HashMap<String,Integer>();
  for(var row:reservations){String caseId=row.get("case").toString();LiveRunPlan.require(plan.inputs.stream().anyMatch(input->input.id().equals(caseId))&&ids.contains(row.get("attempt")));BigDecimal usd=new BigDecimal(row.get("reservedUsd").toString());LiveRunPlan.require(usd.signum()>=0&&usd.compareTo(BigDecimal.ONE)<=0&&usd.scale()<=12&&row.get("outcome").equals("UNKNOWN_CONSERVATIVE_RESERVATION")&&!Instant.parse(row.get("at").toString()).isAfter(Instant.parse(state.get("deadline").toString())));
   if(row.get("kind").equals("PROVIDER")){var operation=NeutralEnrichmentCall.Operation.valueOf(row.get("operation").toString());LiveRunPlan.require((operation.paid()?usd.signum()>0:usd.signum()==0)&&caseId.equals(jobScopes.get(row.get("jobId"))));}else LiveRunPlan.require(row.get("operation").equals("DOWNLOAD_ENCODE")&&row.get("jobId")==null);used=used.add(usd);if(row.get("kind").equals("PROVIDER")){calls++;LiveRunPlan.require(byCase.merge(caseId,1,Integer::sum)<=16);}else{LiveRunPlan.require(row.get("kind").equals("IMAGE")&&usd.signum()==0);images++;}}
  LiveRunPlan.require(calls<=160&&images<=80&&used.compareTo(plan.maxUsd)<=0);
 }
 private synchronized void persist() {
  try {
   byte[] bytes=LiveRunPlan.JSON.writeValueAsBytes(state);LiveRunPlan.require(bytes.length<=1048576);
   Path temporary=Files.createTempFile(plan.output,".ledger-",".tmp",PosixFilePermissions.asFileAttribute(PosixFilePermissions.fromString("rw-------")));
   try{try(var file=FileChannel.open(temporary,StandardOpenOption.WRITE)){var data=ByteBuffer.wrap(bytes);while(data.hasRemaining())file.write(data);file.force(true);}Files.move(temporary,plan.output.resolve("ledger.json"),StandardCopyOption.ATOMIC_MOVE,StandardCopyOption.REPLACE_EXISTING);try(var directory=FileChannel.open(plan.output,StandardOpenOption.READ)){directory.force(true);}}
   finally{Files.deleteIfExists(temporary);}
  }catch(IOException failure){throw new IllegalStateException("live ledger persistence unavailable");}
 }
 private static void cleanupSession(String session)throws Exception {
  LiveRunPlan.require(session.matches("[a-f0-9-]{36}"));var docker=DockerClientFactory.instance().client();
  var filter=Map.of("org.testcontainers.sessionId",session);for(var container:docker.listContainersCmd().withShowAll(true).withLabelFilter(filter).exec())docker.removeContainerCmd(container.getId()).withForce(true).withRemoveVolumes(true).exec();
  LiveRunPlan.require(docker.listContainersCmd().withShowAll(true).withLabelFilter(filter).exec().isEmpty());
 }
 private static List<Map<String,Object>> maps(Object value){LiveRunPlan.require(value instanceof List);return (List<Map<String,Object>>)value;}
 @Override public void close()throws Exception{lock.release();channel.close();}
}
