package com.pinpop.placeenrichment.live;

import java.nio.charset.StandardCharsets;
import java.nio.file.*;
import java.util.*;
import java.util.concurrent.TimeUnit;

/** Only the renderer is adapted; owner JSON and image URLs are never rewritten. */
final class LiveBrowserPreview {
 private static final String DIRECTORY="frontend/apps/native/src/features/saved-place-card-detail/live-enrichment-preview/";
 static void bundle(Path root,Path output,LiveHttpsOrigin origin)throws Exception {
  Path temporary=output.resolve("preview-bundle.js");String nonce=UUID.randomUUID().toString();Path acknowledgement=output.resolve(".bundle-cleanup-"+nonce);
  try {
   Process child=process(root,List.of("node",root.resolve(DIRECTORY+"bundle.cjs").toString(),temporary.toString(),nonce)).start();
   try{if(!child.waitFor(60,TimeUnit.SECONDS)||child.exitValue()!=0)throw new IllegalStateException("native bundle failed");}
   finally{try{stop(child);confirmChildClosed(child,acknowledgement,nonce,"BUNDLE",false);}finally{discardPrivateFile(acknowledgement);}}
   if(Files.size(temporary)>16777216)throw new IllegalStateException("native bundle limit");
   origin.preview("/preview.js",Files.readAllBytes(temporary));
  }finally{discardPrivateFile(temporary);}
  String html="<!doctype html><meta charset=\"UTF-8\"><meta name=\"viewport\" content=\"width=device-width,initial-scale=1\"><style>html,body,#root{height:100%;margin:0}*{box-sizing:border-box}</style><div id=\"root\"></div><script>globalThis.process={env:{NODE_ENV:\"production\"},platform:\"web\"};globalThis.global=globalThis;</script><script type=\"module\" src=\"/preview.js\"></script>";
  origin.preview("/",html.getBytes(StandardCharsets.UTF_8));
 }
 static boolean capture(Path root,Path output,LiveHttpsOrigin origin,List<Map<String,Object>> expected,long remainingMillis)throws Exception {
  String nonce=UUID.randomUUID().toString();Path acknowledgement=output.resolve(".browser-cleanup-"+nonce);
  Process child=process(root,List.of("node",root.resolve(DIRECTORY+"browser.cjs").toString(),origin.origin().toString(),output.toString(),nonce)).start();
  try {
   try(var input=child.getOutputStream()){input.write(LiveRunPlan.JSON.writeValueAsBytes(expected));}
   return child.waitFor(Math.max(1,Math.min(120000,remainingMillis)),TimeUnit.MILLISECONDS)&&child.exitValue()==0;
  }finally{
   try{stop(child);confirmBrowserClosed(child,acknowledgement,nonce);}
   finally{discardPrivateFile(acknowledgement);}
  }
 }
 private static void stop(Process child)throws Exception {
  try{var owned=new ArrayList<ProcessHandle>();owned.add(child.toHandle());owned.addAll(child.toHandle().descendants().toList());stopOwned(owned,5000,10000);}
  catch(Exception failure){throw new LiveCleanup.Unconfirmed();}
 }
 /** A census is best-effort cleanup, never proof that no reparented or late child survived. */
 static void confirmBrowserClosed(Process child,Path acknowledgement,String nonce)throws LiveCleanup.Unconfirmed {
  confirmChildClosed(child,acknowledgement,nonce,"BROWSER",true);
 }
 static void confirmChildClosed(Process child,Path acknowledgement,String nonce,String kind,boolean allowVerificationFailure)throws LiveCleanup.Unconfirmed {
  try {
   if(Thread.currentThread().isInterrupted()||child.isAlive()||(child.exitValue()!=0&&(!allowVerificationFailure||child.exitValue()!=1))
     ||!Files.isRegularFile(acknowledgement,LinkOption.NOFOLLOW_LINKS)||Files.size(acknowledgement)>128
     ||!Files.readString(acknowledgement,StandardCharsets.UTF_8).equals(kind+"_CLOSED "+nonce+" "+child.pid()+"\n"))throw new LiveCleanup.Unconfirmed();
  }catch(Exception failure){throw new LiveCleanup.Unconfirmed();}
 }
 private static void discardPrivateFile(Path acknowledgement)throws LiveCleanup.Unconfirmed {
  try{Files.deleteIfExists(acknowledgement);}catch(Exception failure){throw new LiveCleanup.Unconfirmed();}
 }
 /** One monotonic budget includes both graceful and asynchronous forced termination. */
 static void stopOwned(List<ProcessHandle> owned,long graceMillis,long totalMillis)throws LiveCleanup.Unconfirmed {
  long deadline=System.nanoTime()+TimeUnit.MILLISECONDS.toNanos(totalMillis);
  try {
   var exited=java.util.concurrent.CompletableFuture.allOf(owned.stream().map(ProcessHandle::onExit).toArray(java.util.concurrent.CompletableFuture[]::new));
   owned.stream().filter(ProcessHandle::isAlive).forEach(ProcessHandle::destroy);
   try{exited.get(Math.max(1,Math.min(TimeUnit.MILLISECONDS.toNanos(graceMillis),deadline-System.nanoTime())),TimeUnit.NANOSECONDS);}
   catch(java.util.concurrent.TimeoutException slow){/* Force is followed by an actual exit wait below. */}
   owned.stream().filter(ProcessHandle::isAlive).forEach(ProcessHandle::destroyForcibly);
   exited.get(Math.max(1,deadline-System.nanoTime()),TimeUnit.NANOSECONDS);
   if(owned.stream().anyMatch(ProcessHandle::isAlive))throw new LiveCleanup.Unconfirmed();
  }catch(InterruptedException interrupted){
   try{for(var child:owned)try{if(child.isAlive())child.destroyForcibly();}catch(RuntimeException unavailable){/* Retain UNCONFIRMED even when a force request is denied. */}}
   finally{Thread.currentThread().interrupt();}
   throw new LiveCleanup.Unconfirmed();
  }catch(Exception failure){throw new LiveCleanup.Unconfirmed();}
 }
 private static ProcessBuilder process(Path root,List<String> args) {
  var builder=new ProcessBuilder(args).directory(root.toFile()).redirectOutput(ProcessBuilder.Redirect.DISCARD).redirectError(ProcessBuilder.Redirect.DISCARD);
  String path=System.getenv("PATH"),browsers=System.getenv("PLAYWRIGHT_BROWSERS_PATH");builder.environment().clear();
  if(path!=null)builder.environment().put("PATH",path);if(browsers!=null)builder.environment().put("PLAYWRIGHT_BROWSERS_PATH",browsers);
  builder.environment().put("TMPDIR","/private/tmp");return builder;
 }
}
