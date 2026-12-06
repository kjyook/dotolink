package com.pinpop.placeenrichment.live;

import com.pinpop.placeenrichment.application.port.out.*;
import com.pinpop.placeenrichment.domain.mapfirst.MapFirstTypes.Field;
import com.pinpop.placeenrichment.domain.mapfirst.NaverPlaceObservation;
import com.pinpop.placeenrichment.domain.persistence.NeutralEnrichmentCall.Operation;
import java.math.BigDecimal;
import java.util.*;

/** Closed production observer values only; never captures a response, URL, prompt, key or exception. */
final class LiveMeasurements implements NeutralEnrichmentObserver {
 private final List<Map<String,Object>> values=new ArrayList<>();
 public synchronized void call(Operation op,NeutralEnrichmentCallAccess.Observation value,BigDecimal reserved) {
  var row=new LinkedHashMap<String,Object>();row.put("kind","call");row.put("operation",op.name());row.put("outcome",value.outcome().name());row.put("durationMillis",value.durationMillis());
  row.put("actualCallCount",value.actualCallCount());row.put("physicalGets",value.physicalGets());row.put("wireBytes",value.wireBytes());row.put("decodedBytes",value.decodedBytes());
  row.put("tavilyCredits",value.tavilyCredits());row.put("promptTokens",value.promptTokens());row.put("outputTokens",value.outputTokens());row.put("totalTokens",value.totalTokens());row.put("thinkingTokens",value.thinkingTokens());row.put("reservedUsd",reserved);values.add(Collections.unmodifiableMap(row));
 }
 public synchronized void acquisition(NaverPlaceObservation.Layout layout,NaverPlaceObservation.ParseStatus status,NaverPlaceObservation.Failure failure,Set<Field> missing) {
  values.add(Map.of("kind","acquisition","layout",layout.name(),"parseStatus",status.name(),"reason",failure.name(),"missing",missing.stream().map(Enum::name).sorted().toList()));
 }
 public synchronized void selection(int returned,int accepted,int naver,int tavily,int excluded) {
  values.add(Map.of("kind","selection","sourceReturned",returned,"sourceAccepted",accepted,"naverCandidates",naver,"tavilyCandidates",tavily,"metadataExcluded",excluded));
 }
 synchronized int mark(){return values.size();}
 synchronized List<Map<String,Object>> since(int mark){return List.copyOf(values.subList(mark,values.size()));}
}
