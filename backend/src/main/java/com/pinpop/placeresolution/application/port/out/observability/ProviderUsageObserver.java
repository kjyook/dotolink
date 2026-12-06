package com.pinpop.placeresolution.application.port.out.observability;

import java.math.BigDecimal;
import java.util.Map;

/** Feature-owned numeric-only observation boundary. Observation failure is always isolated. */
public interface ProviderUsageObserver {
    default void activate(String operation, String model) { }
    default Call open(String operation, String model) { return new Call() { }; }
    interface Call {
        default void dispatched() { }
        default void result(String outcome) { }
        default void discovery(DiscoveryObservation observation) { }
        default void extractDetail(TavilyExtractDiagnostic detail) { }
        default void usage(Map<String, BigDecimal> units, boolean complete, String state, BigDecimal reportedUsd) { }
    }
    static ProviderUsageObserver noop() { return new ProviderUsageObserver() { }; }
    static ProviderUsageObserver safe(ProviderUsageObserver delegate) {
        return new ProviderUsageObserver() {
            @Override public void activate(String op,String model) {
                try { delegate.activate(op,model); } catch (RuntimeException ignored) { }
            }
            @Override public Call open(String op,String model) {
                Call call;
                try { call=delegate.open(op,model); } catch (RuntimeException ignored) { return new Call() { }; }
                if (call==null) return new Call() { };
                return new Call() {
                    @Override public void dispatched() { try { call.dispatched(); } catch(RuntimeException ignored) { } }
                    @Override public void result(String outcome) { try { call.result(outcome); } catch(RuntimeException ignored) { } }
                    @Override public void discovery(DiscoveryObservation observation) { try { call.discovery(observation); } catch(RuntimeException ignored) { } }
                    @Override public void extractDetail(TavilyExtractDiagnostic detail) { try { call.extractDetail(detail); } catch(RuntimeException ignored) { } }
                    @Override public void usage(Map<String,BigDecimal> units,boolean complete,String state,BigDecimal usd) {
                        try { call.usage(units,complete,state,usd); } catch(RuntimeException ignored) { }
                    }
                };
            }
        };
    }
}
