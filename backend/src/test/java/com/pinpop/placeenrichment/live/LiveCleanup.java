package com.pinpop.placeenrichment.live;

/** Processing failure and unconfirmed resource shutdown have different retry semantics. */
final class LiveCleanup {
 @FunctionalInterface interface Factory<T> { T create() throws Exception; }
 @FunctionalInterface interface Action { void close() throws Exception; }
 static final class Unconfirmed extends IllegalStateException { Unconfirmed(){super("owned runtime cleanup not confirmed");} }
 private int opened,closed;
 private boolean failed;
 <T extends AutoCloseable> Owned<T> own(Factory<T> factory)throws Exception {
  try{T value=factory.create();opened++;return new Owned<>(value,this);}catch(Exception|Error failure){failed=true;throw failure;}
 }
 void close(Action action)throws Exception {try{action.close();}catch(Exception|Error failure){failed=true;throw failure;}}
 void unconfirmed(){failed=true;}
 boolean confirmed(){return opened>0&&opened==closed&&!failed;}
 static final class Owned<T extends AutoCloseable> implements AutoCloseable {
  final T value;private final LiveCleanup owner;private boolean done;
  Owned(T value,LiveCleanup owner){this.value=value;this.owner=owner;}
  public void close()throws Exception {if(done)return;done=true;try{owner.close(value::close);}finally{owner.closed++;}}
 }
}
