package com.pinpop.opsobservability.application.service;

import com.pinpop.opsobservability.application.port.in.ProviderTelemetry;
import com.pinpop.opsobservability.application.port.out.ProviderMetricSink;
import com.pinpop.opsobservability.application.port.out.ProviderPriceLookup;
import java.math.BigDecimal;
import java.time.Clock;
import java.util.HashMap;
import java.util.Map;
import java.util.concurrent.atomic.AtomicBoolean;

/** One-shot, process-local observations, deliberately not an accounting ledger. */
public final class ProviderTelemetryService implements ProviderTelemetry {
    private final ProviderMetricSink sink;
    private final ProviderPriceLookup prices;
    private final Clock clock;
    public ProviderTelemetryService(ProviderMetricSink sink, ProviderPriceLookup prices, Clock clock) {
        this.sink = sink; this.prices = prices; this.clock = clock;
    }
    @Override public void activate(String provider, String operation, String model) {
        safely(() -> initialize(provider, operation, ProviderMetricSchema.model(provider, model)));
    }
    private void initialize(String p, String op, String model) {
        Map<String,String> labels = labels(p, op, model);
        if (ProviderMetricSchema.dispatch(p, op)) {
            emit(ProviderMetricSchema.DISPATCH, labels, 0);
            for (String outcome : ProviderMetricSchema.OUTCOMES) emit(ProviderMetricSchema.RESULT, extra(labels,"outcome",outcome),0);
        }
        if (ProviderMetricSchema.billable(p, op)) {
            for (String unit : ProviderMetricSchema.units(p,op)) emit(ProviderMetricSchema.USAGE,extra(labels,"unit",unit),0);
            for (String state : ProviderMetricSchema.STATES) emit(ProviderMetricSchema.COST,extra(labels,"state",state),0);
            if (p.equals("apify")) emit(ProviderMetricSchema.REPORTED,Map.of("provider",p,"operation",op),0);
            else {
                var zeros=new HashMap<String,BigDecimal>();
                for(String unit:ProviderMetricSchema.units(p,op)) zeros.put(unit,BigDecimal.ZERO);
                var applicable=prices.estimate(p,op,model,zeros,clock.instant());
                if(applicable!=null) for(String version:applicable.keySet()) emit(ProviderMetricSchema.ESTIMATED,extra(labels,"price_version",version),0);
            }
        }
    }
    @Override public Call open(String provider, String operation, String model) {
        String closedModel = ProviderMetricSchema.model(provider, model);
        activate(provider,operation,closedModel);
        Map<String,String> labels = labels(provider,operation,closedModel);
        return new Call() {
            private final AtomicBoolean dispatched = new AtomicBoolean(), result = new AtomicBoolean(), usage = new AtomicBoolean();
            @Override public void dispatched() {
                if (ProviderMetricSchema.dispatch(provider,operation) && dispatched.compareAndSet(false,true))
                    safely(() -> emit(ProviderMetricSchema.DISPATCH,labels,1));
            }
            @Override public void result(String outcome) {
                if (dispatched.get() && result.compareAndSet(false,true)) safely(() -> emit(ProviderMetricSchema.RESULT,
                        extra(labels,"outcome",ProviderMetricSchema.OUTCOMES.contains(outcome) ? outcome : "invalid_response"),1));
            }
            @Override public void usage(Map<String,BigDecimal> units, boolean complete, String state, BigDecimal reportedUsd) {
                if (!ProviderMetricSchema.billable(provider,operation) || !usage.compareAndSet(false,true)) return;
                safely(() -> recordUsage(labels,units,complete,state,reportedUsd));
            }
        };
    }
    private void recordUsage(Map<String,String> labels, Map<String,BigDecimal> units, boolean complete, String state, BigDecimal reported) {
        String provider=labels.get("provider"), operation=labels.get("operation");
        if ("resumed_unaccounted".equals(state)) { cost(labels,state); return; }
        Map<String,BigDecimal> known = new HashMap<>();
        if (units != null) for (var row : units.entrySet()) {
            if (!ProviderMetricSchema.units(provider,operation).contains(row.getKey()) || row.getValue()==null
                    || row.getValue().signum()<0 || !representable(row.getValue())) { complete=false; continue; }
            known.put(row.getKey(),row.getValue());
            emit(ProviderMetricSchema.USAGE,extra(labels,"unit",row.getKey()),row.getValue().doubleValue());
        }
        if (!complete || !known.keySet().equals(ProviderMetricSchema.units(provider,operation))) { cost(labels,"missing_usage"); return; }
        if (provider.equals("apify")) {
            if (reported==null || reported.signum()<0 || !representable(reported)) { cost(labels,"missing_usage"); return; }
            emit(ProviderMetricSchema.REPORTED,Map.of("provider",provider,"operation",operation),reported.doubleValue());
            cost(labels,"reported_provisional"); return;
        }
        if ("unsupported".equals(state) || labels.get("model").equals("other")) { cost(labels,"unsupported"); return; }
        Map<String,BigDecimal> costs = prices.estimate(provider,operation,labels.get("model"),known,clock.instant());
        if (costs==null || costs.isEmpty()) { cost(labels,"missing_price"); return; }
        // Validate the whole estimate before emitting any amount.
        if (costs.entrySet().stream().anyMatch(row -> !prices.versions().contains(row.getKey())
                || row.getValue().signum()<0 || !representable(row.getValue()))) { cost(labels,"missing_price"); return; }
        for (var row : costs.entrySet()) emit(ProviderMetricSchema.ESTIMATED,extra(labels,"price_version",row.getKey()),row.getValue().doubleValue());
        cost(labels,"estimated");
    }
    private static boolean representable(BigDecimal value) {
        double number=value.doubleValue();return Double.isFinite(number) && (value.signum()==0 || number>0);
    }
    private void cost(Map<String,String> labels,String state) { emit(ProviderMetricSchema.COST,extra(labels,"state",state),1); }
    private void emit(String name,Map<String,String> labels,double value) { if (ProviderMetricSchema.accepts(name,labels,prices.versions())) sink.increment(name,labels,value); }
    private static Map<String,String> labels(String p,String op,String model) { return Map.of("provider",p,"operation",op,"model",model); }
    private static Map<String,String> extra(Map<String,String> source,String key,String value) { var copy=new HashMap<>(source);copy.put(key,value);return Map.copyOf(copy); }
    private static void safely(Runnable task) { try { task.run(); } catch (RuntimeException ignored) { /* Observation must never alter provider behavior. */ } }
}
