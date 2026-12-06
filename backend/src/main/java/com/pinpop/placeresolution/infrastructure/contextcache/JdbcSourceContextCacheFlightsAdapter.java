package com.pinpop.placeresolution.infrastructure.contextcache;

import javax.sql.DataSource;
import com.pinpop.placeresolution.application.port.out.contextcache.*;

/** Also retained in flag/cache-off mode to guard unresolved keys; no connection at construction. */
public final class JdbcSourceContextCacheFlightsAdapter implements SourceContextCacheFlights,AutoCloseable {
    private final JdbcSourceContextCacheAdapter delegate;
    private final boolean ownsDelegate;
    public JdbcSourceContextCacheFlightsAdapter(DataSource dataSource,JdbcSourceContextCacheAdapter cache) {
        ownsDelegate=cache==null; delegate=ownsDelegate?new JdbcSourceContextCacheAdapter(dataSource):cache;
    }
    @Override public boolean ready(boolean required,long budget) {return delegate.flightReady(required,budget);}
    @Override public Claim claim(SourceContextCacheKey key,boolean enabled,long wait,long budget) {
        return delegate.claimFlight(key,enabled,wait,budget);
    }
    @Override public State state(Handle handle,long budget) { return delegate.flightState(handle,budget); }
    @Override public boolean settle(Handle handle,State state,long budget) { return delegate.finishFlight(handle,state,budget); }
    @Override public SourceContextCacheResult publish(Handle handle,SourceContextCacheWrite write,long budget) {
        return delegate.publishFlight(handle,write,budget);
    }
    @Override public void close() { if(ownsDelegate) delegate.close(); }
}
