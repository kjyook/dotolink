package com.pinpop.extractionjob.bootstrap;

import static org.assertj.core.api.Assertions.*;
import static org.mockito.Mockito.*;
import com.pinpop.extractioncompletion.bootstrap.ExtractionCompletionConfiguration;
import com.pinpop.extractionjob.bootstrap.*;
import com.pinpop.extractionjob.application.port.in.*;
import com.pinpop.extractionjob.application.port.out.*;
import com.pinpop.placeresolution.application.port.in.*;
import com.pinpop.savedplacecard.application.port.in.*;
import com.pinpop.savedplacecard.bootstrap.neutral.AutomaticPlaceSaveWorkerConfiguration;
import org.junit.jupiter.api.Test;
import org.springframework.boot.test.context.runner.ApplicationContextRunner;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.jdbc.support.JdbcTransactionManager;

class AutomaticSaveWorkerCompositionTest {
    private ApplicationContextRunner graph(String profile){return new ApplicationContextRunner()
        .withPropertyValues("spring.profiles.active="+profile,"pinpop.extraction-jobs.enabled=true","pinpop.placeresolution.naver.enabled=true","pinpop.saved-place-card.enabled=true","pinpop.myhome.enabled=true")
        .withUserConfiguration(AutomaticPlaceSaveWorkerConfiguration.class,ExtractionCompletionConfiguration.class,ExtractionAutoSaveAuthorityConfiguration.class,com.pinpop.myhome.bootstrap.MyHomeAutomaticSaveWorkerConfiguration.class)
        .withBean(JdbcClient.class,()->mock(JdbcClient.class)).withBean(JdbcTransactionManager.class,()->mock(JdbcTransactionManager.class))
        .withBean(ExtractionDataCipher.class,()->mock(ExtractionDataCipher.class)).withBean(tools.jackson.databind.ObjectMapper.class,()->tools.jackson.databind.json.JsonMapper.builder().build())
        .withBean(ExtractionJobSettings.class,()->mock(ExtractionJobSettings.class)).withBean(NaverResultAuthority.class,()->mock(NaverResultAuthority.class))
        .withBean(NeutralPlaceAccessUseCase.class,()->mock(NeutralPlaceAccessUseCase.class)).withBean(NaverCandidateAuthorityUseCase.class,()->mock(NaverCandidateAuthorityUseCase.class))
        .withBean(NaverDurableSourceUseCase.class,()->mock(NaverDurableSourceUseCase.class));}
    @Test void workerHasInternalSaveAndReadAuthorityWithoutPublicSaveProofOrResultGraph(){
        graph("worker").run(c->{
            assertThat(c).hasNotFailed().hasSingleBean(AutomaticallySaveNaverPlacesUseCase.class).hasSingleBean(ExtractionAutoSavePort.class)
                .hasSingleBean(ReadNaverExtractionSourceUseCase.class).hasSingleBean(CheckExtractionSelectionAuthorityUseCase.class)
                .hasSingleBean(com.pinpop.myhome.application.port.in.RecordMyHomeActivityUseCase.class)
                .doesNotHaveBean(SaveNaverPlaceBatchUseCase.class).doesNotHaveBean(SaveNaverMapPlaceUseCase.class)
                .doesNotHaveBean(NaverSelectionProofUseCase.class).doesNotHaveBean(ExtractionJobResultUseCase.class)
                .doesNotHaveBean(com.pinpop.savedplacecard.application.port.in.query.ReadNeutralLibraryUseCase.class)
                .doesNotHaveBean(NaverMapPlaceSearchUseCase.class);
        });
        graph("api").run(c->assertThat(c).hasNotFailed().doesNotHaveBean(AutomaticallySaveNaverPlacesUseCase.class).doesNotHaveBean(ExtractionAutoSavePort.class));
    }
}
