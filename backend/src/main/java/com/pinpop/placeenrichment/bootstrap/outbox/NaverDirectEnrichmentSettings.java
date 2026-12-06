package com.pinpop.placeenrichment.bootstrap.outbox;

import java.nio.charset.StandardCharsets;
import java.util.*;
import org.springframework.core.env.Environment;
import com.pinpop.placeenrichment.application.port.out.NeutralEnrichmentConfigurationPort;
import com.pinpop.placeenrichment.domain.persistence.*;
import com.pinpop.placeenrichment.infrastructure.persistence.NeutralEnrichmentJsonCodec;

/** Optional profile and budget parse failure closes enrichment, without changing basic place capabilities. */
public final class NaverDirectEnrichmentSettings implements NeutralEnrichmentConfigurationPort {
    private final boolean admission,worker,query;
    private final List<EnrichmentSourceProfile> profiles;
    private final NeutralEnrichmentBudget budget;
    public NaverDirectEnrichmentSettings(Environment environment) {
        var flags=PlaceEnrichmentFeatureFlags.from(environment);
        admission=flags.scheduling()&&flags.naverDirectAdmission(); worker=flags.consumer()&&flags.naverDirectWorker(); query=flags.naverDirectQuery();
        var json=new NeutralEnrichmentJsonCodec(); List<EnrichmentSourceProfile> parsed=List.of(); NeutralEnrichmentBudget money=null;
        String source=environment.getProperty("pinpop.place-enrichment.naver-direct-source-profiles","");
        String rawBudget=environment.getProperty("pinpop.place-enrichment.naver-direct-budget","");
        try { if(!source.isEmpty() && source.getBytes(StandardCharsets.UTF_8).length<=65536) parsed=json.readProfiles(source); }
        catch(IllegalArgumentException invalid) { parsed=List.of(); }
        try { if(!rawBudget.isEmpty() && rawBudget.getBytes(StandardCharsets.UTF_8).length<=8192) money=json.readBudget(rawBudget); }
        catch(IllegalArgumentException invalid) { money=null; }
        profiles=List.copyOf(parsed);budget=money;
    }
    @Override public boolean admissionEnabled() { return admission; }
    @Override public boolean workerEnabled() { return worker; }
    @Override public boolean queryEnabled() { return query; }
    @Override public List<EnrichmentSourceProfile> profiles() { return profiles; }
    @Override public Optional<NeutralEnrichmentBudget> budget() { return Optional.ofNullable(budget); }
    @Override public String toString() { return "NaverDirectEnrichmentSettings[redacted]"; }
}
