package com.pinpop.extractionjob.benchmark.comparison;

import java.util.*;
import com.pinpop.placeresolution.application.port.out.contextcache.*;

/** Observe only leader-owned original handles. Followers never settle another invocation's flight. */
final class ComparisonFlights implements SourceContextCacheFlights,AutoCloseable {
    private record Owned(ComparisonInvocation.Token token,boolean terminal){}
    private final SourceContextCacheFlights original;
    private final ComparisonInvocation invocations;
    private final Map<Handle,Owned> handles=Collections.synchronizedMap(new IdentityHashMap<>());
    ComparisonFlights(SourceContextCacheFlights original,ComparisonInvocation invocations){this.original=original;this.invocations=invocations;}
    @Override public boolean ready(boolean required,long remaining){return original.ready(required,remaining);}
    @Override public Claim claim(SourceContextCacheKey key,boolean enabled,long wait,long remaining){
        var token=invocations.currentThread();Claim result=original.claim(key,enabled,wait,remaining);
        if(result instanceof Leader leader){if(handles.put(leader.handle(),new Owned(token,false))!=null)throw invalid();invocations.flightOpened(token);}
        return result;
    }
    @Override public State state(Handle handle,long remaining){return original.state(handle,remaining);}
    @Override public boolean settle(Handle handle,State state,long remaining){
        Owned owner=owned(handle);boolean result=original.settle(handle,state,remaining);
        if(result&&(state==State.COMPLETED||state==State.NOT_STARTED))terminal(handle,owner);
        return result;
    }
    @Override public SourceContextCacheResult publish(Handle handle,SourceContextCacheWrite write,long remaining){
        Owned owner=owned(handle);var result=original.publish(handle,write,remaining);
        // This original adapter atomically commits the cache winner and COMPLETED in one transaction.
        if(result instanceof SourceContextCacheResult.Found)terminal(handle,owner);return result;
    }
    private Owned owned(Handle handle){Owned owner=handles.get(handle);if(owner==null||owner.token()!=invocations.currentThread())throw invalid();return owner;}
    private void terminal(Handle handle,Owned owner){synchronized(handles){var actual=handles.get(handle);if(actual!=null&&!actual.terminal()){
        handles.put(handle,new Owned(owner.token(),true));invocations.flightSettled(owner.token());}}}
    @Override public void close()throws Exception{if(original instanceof AutoCloseable closeable)closeable.close();}
    private static IllegalStateException invalid(){return new IllegalStateException("comparison original flight ownership differs");}
}
