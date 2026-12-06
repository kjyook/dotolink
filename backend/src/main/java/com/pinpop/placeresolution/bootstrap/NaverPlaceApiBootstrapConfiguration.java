package com.pinpop.placeresolution.bootstrap;

import com.pinpop.extraction.application.port.in.SocialSourceContract;
import com.pinpop.placeresolution.application.port.in.PlaceResolutionSourcePolicy;
import com.pinpop.runtime.bootstrap.ApiRuntime;
import com.pinpop.placeresolution.application.service.proof.PlaceSaveProofKeyring;
import com.pinpop.providerconcurrency.application.port.in.ProviderConcurrencyCoordinator;
import java.time.Clock;
import java.security.SecureRandom;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Import;

@ApiRuntime
@Import({com.pinpop.placeresolution.api.NaverManualPlaceSearchController.class,com.pinpop.placeresolution.api.NaverMapPlaceSearchController.class,com.pinpop.placeresolution.api.NaverSelectionProofController.class,com.pinpop.placeresolution.api.NaverPlaceCandidateResolutionController.class})
public class NaverPlaceApiBootstrapConfiguration {
    @Bean
    PlaceResolutionSourcePolicy placeResolutionSourcePolicy() {
        return new PlaceResolutionSourcePolicyAdapter();
    }

    @Bean
    com.pinpop.placeresolution.application.port.in.NaverSelectionProofUseCase naverSelectionProofUseCase(NaverPlaceProperties properties,PlaceResolutionProperties legacy,
            com.pinpop.placeresolution.application.port.in.NeutralPlaceAccessUseCase access,com.pinpop.placeresolution.application.port.in.NaverCandidateAuthorityUseCase identities,
            org.springframework.beans.factory.ObjectProvider<javax.sql.DataSource> sources,
            org.springframework.beans.factory.ObjectProvider<com.pinpop.extractionjob.application.port.in.ReadNaverExtractionSourceUseCase> readers,
            com.pinpop.placeresolution.application.port.in.NaverDurableSourceUseCase projections){
        var keys=legacy.getSaveProof();
        var sourceReader = sourceReader(readers, projections);
        var authority=new com.pinpop.placeresolution.application.port.out.neutral.NeutralProofAuthority(){
            public java.util.Optional<String> committedSelectionDigest(java.util.UUID owner,java.util.UUID epoch,String kind,java.util.UUID context,long revision,String candidate,long deadline){
                var data=sources.getIfAvailable();if(data==null)throw new IllegalStateException("neutral persistence unavailable");
                return new com.pinpop.placeresolution.infrastructure.neutral.JdbcNeutralProofAuthority(new org.springframework.jdbc.core.JdbcTemplate(data),sourceReader).committedSelectionDigest(owner,epoch,kind,context,revision,candidate,deadline);
            }
            public Source source(java.util.UUID owner,java.util.UUID epoch,java.util.UUID job,long revision,long deadline){return sourceReader.read(owner,epoch,job,revision,deadline);}
        };
        return new com.pinpop.placeresolution.application.service.proof.NaverSelectionProofService(PlaceSaveProofKeyring.parse(keys.getKeys(),keys.getActiveKid()),Clock.systemUTC(),new SecureRandom(),access,identities,authority);
    }
    private static com.pinpop.placeresolution.application.port.out.neutral.NeutralProofAuthority.SourceReader sourceReader(
            org.springframework.beans.factory.ObjectProvider<com.pinpop.extractionjob.application.port.in.ReadNaverExtractionSourceUseCase> readers,
            com.pinpop.placeresolution.application.port.in.NaverDurableSourceUseCase projections) {
        return (owner,epoch,job,revision,deadline)->{
            var reader=readers.getIfAvailable();if(reader==null)return null;var result=reader.readSource(owner,epoch,job,revision,deadline,SocialSourceContract.SOCIAL_V2);if(result==null)return null;
            if (result.youtube()) {
                var value = projections.openYoutube(owner, epoch, result.projection(), deadline);
                return new com.pinpop.placeresolution.application.port.out.neutral.NeutralProofAuthority.Source(
                        value.source().canonicalUrl(), result.resultDigest(), result.expiresAt(), value.places().stream()
                        .map(place -> new com.pinpop.placeresolution.application.port.out.neutral.NeutralProofAuthority.Entry(
                                place.placeContextId(), place.placeName().value(), place.branchHint().value(), place.addressHint().value(),
                                place.effectiveRegion() == null ? place.regionHint().value() : place.effectiveRegion().displayText(),
                                place.contextHint().value(), false)).toList());
            }
            if (result.tiktok()) {
                var value = projections.openTikTok(owner, epoch, result.projection(), deadline);
                return new com.pinpop.placeresolution.application.port.out.neutral.NeutralProofAuthority.Source(
                        value.source().canonicalUrl(), result.resultDigest(), result.expiresAt(), value.places().stream()
                        .map(place -> new com.pinpop.placeresolution.application.port.out.neutral.NeutralProofAuthority.Entry(
                                place.placeContextId(), place.placeName().value(), place.branchHint().value(), place.addressHint().value(),
                                place.effectiveRegion() == null ? place.regionHint().value() : place.effectiveRegion().displayText(),
                                place.contextHint().value(), value.isOcrEntry(place.placeContextId()))).toList());
            }
            var value=projections.open(owner,epoch,result.projection(),deadline);
            return new com.pinpop.placeresolution.application.port.out.neutral.NeutralProofAuthority.Source(value.source().normalizedUrl(),result.resultDigest(),result.expiresAt(),value.selection().places().stream()
                    .map(p->new com.pinpop.placeresolution.application.port.out.neutral.NeutralProofAuthority.Entry(p.placeContextId(),p.placeName().value(),p.branchHint().value(),p.addressHint().value(),(p.effectiveRegion()==null?p.regionHint().value():p.effectiveRegion().displayText()),p.contextHint().value(),value.isOcrEntry(p.placeContextId()))).toList());
        };
    }

    @Bean
    com.pinpop.placeresolution.application.service.NaverMapPlaceSearchService naverMapPlaceSearchUseCase(NaverPlaceProperties properties,
            com.pinpop.paidadmission.application.port.in.SyncExtractionAdmission paid,ProviderConcurrencyCoordinator concurrency,
            com.pinpop.placeresolution.application.service.NaverDiscoveryDispatcher dispatcher,com.pinpop.placeresolution.application.port.in.NeutralPlaceAccessUseCase access,
            com.pinpop.placeresolution.application.port.in.NaverCandidateAuthorityUseCase identities,com.pinpop.placeresolution.application.port.in.NaverSelectionProofUseCase proofs,
            org.springframework.beans.factory.ObjectProvider<com.pinpop.extractionjob.application.port.in.ReadNaverExtractionSourceUseCase> readers,
            com.pinpop.placeresolution.application.port.in.NaverDurableSourceUseCase projections) {
        return new com.pinpop.placeresolution.application.service.NaverMapPlaceSearchService(
                properties::isEnabled,paid,concurrency,dispatcher,access,identities,proofs,Clock.systemUTC())
                .withManualSources(sourceReader(readers, projections));
    }

}
