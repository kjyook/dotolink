package com.pinpop.placeenrichment.bootstrap.neutral;

import com.pinpop.placeenrichment.application.port.out.NeutralEnrichmentConfigurationPort;
import com.pinpop.placeenrichment.domain.persistence.EnrichmentSourceProfile;
import java.time.Instant;
import java.util.*;
import org.junit.jupiter.api.Test;
import static com.pinpop.placeenrichment.domain.persistence.EnrichmentSourceProfile.*;
import static org.assertj.core.api.Assertions.*;
import static org.mockito.Mockito.*;

class RecommendationPermissionConfigurationTest {
    @Test void sourceExportsFutureExplicitPermissionWindowAndExcludesLegacyProfile(){
        Instant from=Instant.parse("2099-01-01T00:00:00Z"),retention=from.plusSeconds(60),until=from.plusSeconds(120);
        var opted=profile("opted",from,until,retention,true);var legacy=profile("legacy",from,until,retention,false);
        var config=mock(NeutralEnrichmentConfigurationPort.class);when(config.profiles()).thenReturn(List.of(opted,legacy));
        var permissions=new NeutralEnrichmentPersistenceConfiguration.Composition(){}.recommendationSourcePermissions(config).permissions();
        assertThat(permissions).hasSize(1);var permission=permissions.getFirst();
        assertThat(permission.profileId()).isEqualTo("opted");assertThat(permission.revision()).isEqualTo(opted.revisionDigest());
        assertThat(permission.validFrom()).isEqualTo(from);assertThat(permission.validUntil()).isEqualTo(retention);
        assertThat(permission.activeAt(from.minusSeconds(1))).isFalse();assertThat(permission.activeAt(from)).isTrue();assertThat(permission.activeAt(retention)).isFalse();
    }
    private EnrichmentSourceProfile profile(String id,Instant from,Instant until,Instant retention,boolean opted){
        var capabilities=new ArrayList<>(List.of(Capability.MODEL_INPUT,Capability.PERSIST_DERIVED_PROJECTION,Capability.DISPLAY_PROJECTION));
        if(opted)capabilities.add(Capability.RECOMMENDATION_PUBLIC_INPUT);
        return new EnrichmentSourceProfile(Source.TAVILY_WEB,id,"account","app","synthetic-evidence","a".repeat(64),from,until,retention,"delete",
            capabilities.stream().sorted(Comparator.comparing(Enum::name)).toList(),List.of("keywords"),List.of(),List.of("description","keywords"));
    }
}
