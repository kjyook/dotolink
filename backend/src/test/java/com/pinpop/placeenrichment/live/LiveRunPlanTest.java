package com.pinpop.placeenrichment.live;

import java.nio.file.*;
import java.time.Instant;
import java.util.*;
import java.util.function.Consumer;
import java.util.stream.Stream;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.MethodSource;
import tools.jackson.databind.node.*;
import static org.assertj.core.api.Assertions.*;

class LiveRunPlanTest {
 static final Instant NOW=Instant.parse("2026-10-19T00:00:00Z");
 static ObjectNode example()throws Exception {
  try(var input=LiveRunPlanTest.class.getResourceAsStream("/naver-direct-live-response/plan.example.json")) {
   if(input==null)throw new AssertionError("fixture missing");return (ObjectNode)LiveRunPlan.JSON.readTree(input.readAllBytes());
  }
 }
 // The fixed live envelope also applies to fixtures; Linux CI must prepare its parent explicitly.
 static Path fixtureTemporaryRoot()throws Exception {
  Path directory=Path.of("/private/tmp");Files.createDirectories(directory);
  if(!Files.isDirectory(directory,LinkOption.NOFOLLOW_LINKS)||!directory.toRealPath().equals(directory)||!Files.isWritable(directory))throw new IllegalStateException("unit fixtures require canonical writable /private/tmp");
  return directory;
 }
 static LiveRunPlan plan(ObjectNode json){return LiveRunPlan.parse(LiveRunPlan.JSON.writeValueAsBytes(json),NOW);}
 @Test void fixedExampleHasTenInputsAndImmutableProviderEnvelope()throws Exception {
  var value=plan(example());assertThat(value.inputs).hasSize(10);assertThat(value.maxUsd.toPlainString()).isEqualTo("5.00");assertThat(value.maxSeconds).isEqualTo(1800);
  assertThat(value.recordPath()).isEqualTo("docs/executions/naver-direct-live-response-repair/example-not-an-approval.md");
  assertThatThrownBy(()->value.inputs.clear()).isInstanceOf(UnsupportedOperationException.class);
 }
 static Stream<Consumer<ObjectNode>> invalid() {
  return Stream.of(
   n->n.put("maxProviderCalls",161),n->n.put("maxProviderCalls",16.0),n->n.put("maxImageCandidates",81),n->n.put("maxUsd","0"),n->n.put("maxUsd","10.000000000001"),n->n.put("maxUsd","1e-2"),n->n.put("maxUsd",5),n->n.put("deadline","2026-01-01T00:00:00Z"),n->n.put("deadline","2027-02-30T00:00:00Z"),n->n.put("deadline","2027-01-01T00:00:00.5Z"),n->n.put("maxSeconds",1801),n->n.put("maxSeconds",59),n->n.put("sourceRef","A".repeat(40)),n->n.put("account","bad\naccount"),n->n.put("output","/tmp/wrong"),n->n.put("unexpected","not allowed"),
   n->((ArrayNode)n.get("inputs")).remove(0),n->((ObjectNode)n.get("inputs").get(1)).put("id",n.get("inputs").get(0).get("id").asString()),
   n->{var first=n.get("inputs").get(0);var second=(ObjectNode)n.get("inputs").get(1);second.put("name",first.get("name").asString()+"\u00a0");second.put("address",first.get("address").asString()+"\u00a0");},
   n->((ArrayNode)n.get("providerHosts")).set(0,LiveRunPlan.JSON.getNodeFactory().stringNode("evil.example")),
   n->((ArrayNode)n.get("providerHosts")).add("api.tavily.com"));
 }
 @ParameterizedTest @MethodSource("invalid") void rejectsChangedScopeAndAmbiguousValues(Consumer<ObjectNode> change)throws Exception {
  var input=example();change.accept(input);assertThatThrownBy(()->plan(input)).isInstanceOf(IllegalArgumentException.class).hasMessage("invalid live run plan");
 }
 @Test void rejectsDuplicateKeysTrailingJsonAndOversizedBytes()throws Exception {
  String json=LiveRunPlan.JSON.writeValueAsString(example());
  for(String bad:List.of(json+" {}","{\"executionId\":\"duplicate\","+json.substring(1)))assertThatThrownBy(()->LiveRunPlan.parse(bad.getBytes(java.nio.charset.StandardCharsets.UTF_8),NOW)).isInstanceOf(IllegalArgumentException.class);
  assertThatThrownBy(()->LiveRunPlan.parse(new byte[65537],NOW)).isInstanceOf(IllegalArgumentException.class);
 }
 @Test void defaultAndCheckNeverStartRuntimeAndLiveFailsBeforeAuthority()throws Exception {
  LiveResponseRunner.execute(new String[0]);LiveResponseRunner.execute(new String[]{"--check"});
  assertThatThrownBy(()->LiveResponseRunner.execute(new String[]{"--live"})).isInstanceOf(IllegalArgumentException.class);
  assertThatThrownBy(()->LiveResponseRunner.execute(new String[]{"--offline","/not-a-private-owned-directory"})).isInstanceOf(IllegalArgumentException.class);
 }
 @Test void wrongRecordCannotReachExecutionOrCreateOutput()throws Exception {
  Path directory=Files.createTempDirectory(fixtureTemporaryRoot(),"pinpop-live-plan-test-");Path file=directory.resolve("plan.json");
  try{var input=example();String id="guard-"+UUID.randomUUID();input.put("executionId",id);input.put("output","/private/tmp/pinpop-live-response-"+id);Files.write(file,LiveRunPlan.JSON.writeValueAsBytes(input));
   assertThatThrownBy(()->LiveResponseRunner.execute(new String[]{"--live","docs/executions/wrong/record.md",file.toString()})).isInstanceOf(IllegalArgumentException.class);
   assertThat(Files.exists(Path.of(input.get("output").asString()))).isFalse();
  }finally{Files.deleteIfExists(file);Files.delete(directory);}
 }
 @Test void deadlineAndInterruptNeverAdmitFurtherWork() {
  assertThatThrownBy(()->LiveResponseRunner.ensureDeadline(System.nanoTime()-1_000_000,0)).isInstanceOf(IllegalArgumentException.class);
  Thread.currentThread().interrupt();try{assertThatThrownBy(()->LiveResponseRunner.ensureDeadline(System.nanoTime(),1000)).isInstanceOf(IllegalArgumentException.class);}finally{Thread.interrupted();}
 }
}
