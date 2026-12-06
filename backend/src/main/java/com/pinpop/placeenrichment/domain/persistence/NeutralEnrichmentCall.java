package com.pinpop.placeenrichment.domain.persistence;

import java.math.BigDecimal;
import java.util.*;
import static com.pinpop.placeenrichment.domain.persistence.NeutralEnrichmentResult.*;

/** A committed reservation consumes its slot even when dispatch or usage is unknown. */
public record NeutralEnrichmentCall(Operation operation, int ordinal, Outcome outcome, long durationMillis,
        Integer actualCallCount, BigDecimal tavilyCredits, Long promptTokens, Long outputTokens,
        Long totalTokens, Long thinkingTokens, BigDecimal reservedUsd, BigDecimal actualUsd, List<UUID> sourceUseIds) {
    public enum Operation {
        NAVER_DIRECT_HTTP(1), TAVILY_SEARCH(1), TAVILY_EXTRACT_BASIC(1), TAVILY_EXTRACT_ADVANCED(3),
        MODEL_MAP(4), MODEL_SELECTION(1), MODEL_WEB(4), MODEL_DESCRIPTION(1);
        private final int maxDispatch;
        Operation(int maxDispatch) { this.maxDispatch=maxDispatch; }
        public int maxDispatch() { return maxDispatch; }
        public boolean model() { return name().startsWith("MODEL_"); }
        public boolean paid() { return this != NAVER_DIRECT_HTTP; }
    }
    public enum Outcome { UNKNOWN, SUCCEEDED, DISABLED, MISCONFIGURED, TIMED_OUT, RATE_LIMITED, TRANSPORT_FAILED,
        INVALID_OUTPUT, RESPONSE_TOO_LARGE, SAFETY_BLOCKED, CANCELLED, POLICY_REJECTED, CLIENT_ERROR, SERVER_ERROR }
    public NeutralEnrichmentCall {
        Objects.requireNonNull(operation); Objects.requireNonNull(outcome);
        require(ordinal >= 0 && ordinal < 16 && durationMillis >= 0 && durationMillis <= 240000);
        require(actualCallCount == null || actualCallCount == 0 || actualCallCount == 1);
        sourceUseIds=ids(sourceUseIds,1,2);
        amount(reservedUsd); if (actualUsd != null) amount(actualUsd);
        require(operation.paid() ? reservedUsd.signum() > 0 : reservedUsd.signum() == 0);
        if (actualUsd != null) require(actualUsd.compareTo(reservedUsd) <= 0);
        if (outcome == Outcome.UNKNOWN) require(actualCallCount == null && durationMillis == 0 && actualUsd == null);
        if (!Objects.equals(actualCallCount,1)) require(tavilyCredits == null && promptTokens == null
            && outputTokens == null && totalTokens == null && thinkingTokens == null && actualUsd == null);
        if (tavilyCredits != null) require(tavilyCredits.signum() >= 0 && tavilyCredits.compareTo(BigDecimal.valueOf(100)) <= 0);
        for (Long tokens : Arrays.asList(promptTokens,outputTokens,totalTokens,thinkingTokens)) require(tokens == null || tokens >= 0);
        if (operation.model()) require(tavilyCredits == null);
        else require(promptTokens == null && outputTokens == null && totalTokens == null && thinkingTokens == null);
        if (operation == Operation.NAVER_DIRECT_HTTP) require(tavilyCredits == null && (actualUsd == null || actualUsd.signum() == 0));
    }
    public static NeutralEnrichmentCall reserve(Operation operation, int ordinal, BigDecimal upperBound, List<UUID> sources) {
        return new NeutralEnrichmentCall(operation,ordinal,Outcome.UNKNOWN,0,null,null,null,null,null,null,upperBound,null,sources);
    }
    public BigDecimal accountedUsd() { return actualUsd == null ? reservedUsd : actualUsd; }
    static void amount(BigDecimal value) { require(value != null && value.signum() >= 0 && value.compareTo(BigDecimal.ONE) <= 0 && value.scale() <= 12); }
    public static void requireLedger(List<NeutralEnrichmentCall> calls, BigDecimal cap) {
        require(calls.size() <= 16); amount(cap); var counts=new EnumMap<Operation,Integer>(Operation.class);
        BigDecimal used=BigDecimal.ZERO;
        for (int i=0;i<calls.size();i++) {
            var call=calls.get(i); require(call.ordinal()==i);
            require(counts.merge(call.operation(),1,Integer::sum) <= call.operation().maxDispatch()); used=used.add(call.accountedUsd());
        }
        require(used.compareTo(cap) <= 0);
    }
    @Override public String toString() { return "NeutralEnrichmentCall["+operation+","+outcome+"]"; }
}
