package com.pinpop.placeresolution.bootstrap;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.Mockito.*;
import java.time.Clock;
import java.security.SecureRandom;
import java.util.Base64;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.support.DefaultListableBeanFactory;
import com.pinpop.savedplacecard.application.port.in.CheckSavedPlaceRecoveryReadinessUseCase;
import com.pinpop.placeresolution.application.service.KakaoLookupDispatcher;
import com.pinpop.providerconcurrency.application.port.in.ProviderConcurrencyCoordinator;
import com.pinpop.placeresolution.application.service.proof.*;

class ManualRecoveryReadinessTest {
    @Test void producerRequiresTheEnabledSaveGraphAndItsActualReplayReadinessBeforeAdmission() {
        var properties=new PlaceResolutionProperties();properties.setManualSearchEnabled(true);
        properties.getKakao().setEnabled(true);properties.getKakao().setRestApiKey("synthetic-key");
        var beans=new DefaultListableBeanFactory();
        var coordinator=mock(ProviderConcurrencyCoordinator.class);var dispatcher=mock(KakaoLookupDispatcher.class);
        var keys=PlaceSaveProofKeyring.parse("test="+Base64.getUrlEncoder().withoutPadding().encodeToString(new byte[32]),"test");
        var service=new PlaceResolutionApiBootstrapConfiguration().manualPlaceSearchUseCase(properties,coordinator,dispatcher,
            new ManualPlaceSearchProofService(keys,Clock.systemUTC(),new SecureRandom()),()->true,beans.getBeanProvider(CheckSavedPlaceRecoveryReadinessUseCase.class));
        assertThat(service.available()).isFalse();
        var ready=new java.util.concurrent.atomic.AtomicBoolean(false);
        beans.registerSingleton("saveReady",(CheckSavedPlaceRecoveryReadinessUseCase)ready::get);
        assertThat(service.available()).isFalse();ready.set(true);assertThat(service.available()).isTrue();
        verifyNoInteractions(coordinator,dispatcher);
    }
}
