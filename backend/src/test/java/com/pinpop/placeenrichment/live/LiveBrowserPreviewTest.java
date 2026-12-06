package com.pinpop.placeenrichment.live;

import java.util.*;
import java.util.concurrent.*;
import java.util.concurrent.atomic.AtomicBoolean;
import org.junit.jupiter.api.Test;
import static org.assertj.core.api.Assertions.*;
import static org.mockito.Mockito.*;

class LiveBrowserPreviewTest {
 private record Child(ProcessHandle handle,AtomicBoolean alive,CompletableFuture<ProcessHandle> exit) {}
 private static Child child() {
  var handle=mock(ProcessHandle.class);var alive=new AtomicBoolean(true);var exit=new CompletableFuture<ProcessHandle>();
  when(handle.isAlive()).thenAnswer(call->alive.get());when(handle.onExit()).thenReturn(exit);return new Child(handle,alive,exit);
 }
 @Test void rootAndDescendantAreAwaitedAfterAsynchronousForce()throws Exception {
  var root=child();var descendant=child();
  try(var exits=Executors.newSingleThreadScheduledExecutor()) {
   for(var child:List.of(root,descendant))when(child.handle.destroyForcibly()).thenAnswer(call->{
    exits.schedule(()->{child.alive.set(false);child.exit.complete(child.handle);},20,TimeUnit.MILLISECONDS);return true;
   });
   LiveBrowserPreview.stopOwned(List.of(root.handle,descendant.handle),5,2000);
   assertThat(root.exit.isDone()).isTrue();assertThat(descendant.exit.isDone()).isTrue();
   verify(root.handle).destroyForcibly();verify(descendant.handle).destroyForcibly();
  }
 }
 @Test void survivingForcedChildRemainsUnconfirmedWithinOneDeadline() {
  var root=child();long began=System.nanoTime();
  assertThatThrownBy(()->LiveBrowserPreview.stopOwned(List.of(root.handle),5,80)).isInstanceOf(LiveCleanup.Unconfirmed.class);
  verify(root.handle).destroyForcibly();assertThat(TimeUnit.NANOSECONDS.toMillis(System.nanoTime()-began)).isLessThan(2000);
 }
 @Test void gracefulExitDoesNotForceAlreadyStoppedChildren()throws Exception {
  var root=child();when(root.handle.destroy()).thenAnswer(call->{root.alive.set(false);root.exit.complete(root.handle);return true;});
  LiveBrowserPreview.stopOwned(List.of(root.handle),5,80);verify(root.handle,never()).destroyForcibly();
 }
 @Test void interruptionForcesOwnedChildrenAndRestoresTheFlag() {
  var root=child();Thread.currentThread().interrupt();
  try{assertThatThrownBy(()->LiveBrowserPreview.stopOwned(List.of(root.handle),5,80)).isInstanceOf(LiveCleanup.Unconfirmed.class);assertThat(Thread.currentThread().isInterrupted()).isTrue();verify(root.handle).destroyForcibly();}
  finally{Thread.interrupted();}
 }
 @Test void deniedForceStillReportsUnconfirmedAndRestoresInterrupt() {
  var root=child();when(root.handle.destroyForcibly()).thenThrow(new SecurityException("fixture denied"));Thread.currentThread().interrupt();
  try{assertThatThrownBy(()->LiveBrowserPreview.stopOwned(List.of(root.handle),5,80)).isInstanceOf(LiveCleanup.Unconfirmed.class);assertThat(Thread.currentThread().isInterrupted()).isTrue();}
  finally{Thread.interrupted();}
 }

 @Test void cleanOwnerAcknowledgementIsBoundToThisNodeAndRun(@org.junit.jupiter.api.io.TempDir java.nio.file.Path output)throws Exception {
  var child=mock(Process.class);when(child.pid()).thenReturn(42L);when(child.exitValue()).thenReturn(0);
  String nonce=UUID.randomUUID().toString();var ack=output.resolve("ack");java.nio.file.Files.writeString(ack,"BROWSER_CLOSED "+nonce+" 42\n");
  LiveBrowserPreview.confirmBrowserClosed(child,ack,nonce);
  when(child.exitValue()).thenReturn(1);LiveBrowserPreview.confirmBrowserClosed(child,ack,nonce); // UI failure can still have proven cleanup.
 }
 @Test void anExitedNodeAndEmptyCensusDoNotProveBrowserCleanup(@org.junit.jupiter.api.io.TempDir java.nio.file.Path output) {
  var child=mock(Process.class);when(child.pid()).thenReturn(42L);
  assertThatThrownBy(()->LiveBrowserPreview.confirmBrowserClosed(child,output.resolve("missing"),UUID.randomUUID().toString())).isInstanceOf(LiveCleanup.Unconfirmed.class);
 }
 @Test void staleAcknowledgementOrForcedNodeExitCannotAuthorizeRetry(@org.junit.jupiter.api.io.TempDir java.nio.file.Path output)throws Exception {
  var child=mock(Process.class);when(child.pid()).thenReturn(42L);String nonce=UUID.randomUUID().toString();var ack=output.resolve("ack");
  java.nio.file.Files.writeString(ack,"BROWSER_CLOSED "+UUID.randomUUID()+" 42\n");
  assertThatThrownBy(()->LiveBrowserPreview.confirmBrowserClosed(child,ack,nonce)).isInstanceOf(LiveCleanup.Unconfirmed.class);
  java.nio.file.Files.writeString(ack,"BROWSER_CLOSED "+nonce+" 43\n");
  assertThatThrownBy(()->LiveBrowserPreview.confirmBrowserClosed(child,ack,nonce)).isInstanceOf(LiveCleanup.Unconfirmed.class);
  java.nio.file.Files.writeString(ack,"BROWSER_CLOSED "+nonce+" 42\n");when(child.exitValue()).thenReturn(143);
  assertThatThrownBy(()->LiveBrowserPreview.confirmBrowserClosed(child,ack,nonce)).isInstanceOf(LiveCleanup.Unconfirmed.class);
 }
 @Test void liveNodeOrSymlinkAcknowledgementRemainUnconfirmed(@org.junit.jupiter.api.io.TempDir java.nio.file.Path output)throws Exception {
  var child=mock(Process.class);when(child.pid()).thenReturn(42L);String nonce=UUID.randomUUID().toString();var actual=output.resolve("actual");java.nio.file.Files.writeString(actual,"BROWSER_CLOSED "+nonce+" 42\n");
  var ack=java.nio.file.Files.createSymbolicLink(output.resolve("ack"),actual);
  assertThatThrownBy(()->LiveBrowserPreview.confirmBrowserClosed(child,ack,nonce)).isInstanceOf(LiveCleanup.Unconfirmed.class);
  when(child.isAlive()).thenReturn(true);
  assertThatThrownBy(()->LiveBrowserPreview.confirmBrowserClosed(child,actual,nonce)).isInstanceOf(LiveCleanup.Unconfirmed.class);
 }
 @Test void bundleRequiresItsOwnKindAndNaturalSuccess(@org.junit.jupiter.api.io.TempDir java.nio.file.Path output)throws Exception {
  var child=mock(Process.class);when(child.pid()).thenReturn(42L);String nonce=UUID.randomUUID().toString();var ack=output.resolve("ack");
  java.nio.file.Files.writeString(ack,"BUNDLE_CLOSED "+nonce+" 42\n");LiveBrowserPreview.confirmChildClosed(child,ack,nonce,"BUNDLE",false);
  assertThatThrownBy(()->LiveBrowserPreview.confirmBrowserClosed(child,ack,nonce)).isInstanceOf(LiveCleanup.Unconfirmed.class);
  when(child.exitValue()).thenReturn(1);
  assertThatThrownBy(()->LiveBrowserPreview.confirmChildClosed(child,ack,nonce,"BUNDLE",false)).isInstanceOf(LiveCleanup.Unconfirmed.class);
 }
}
