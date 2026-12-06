package com.pinpop.extractionjob.bootstrap;

import com.pinpop.runtime.bootstrap.WorkerRuntime;
import com.pinpop.extractionjob.application.port.in.*;
import com.pinpop.extractionjob.application.port.out.*;
import com.pinpop.extractionjob.application.service.NaverExtractionSourceService;
import com.pinpop.extractionjob.infrastructure.persistence.*;
import org.springframework.context.annotation.Bean;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.jdbc.support.JdbcTransactionManager;
import org.springframework.transaction.support.TransactionTemplate;
import tools.jackson.databind.ObjectMapper;

@WorkerRuntime
@ConditionalOnProperty(name={"pinpop.extraction-jobs.enabled","pinpop.placeresolution.naver.enabled","pinpop.saved-place-card.enabled"},havingValue="true")
public class ExtractionAutoSaveAuthorityConfiguration {
    @Bean ReadNaverExtractionSourceUseCase autoSaveNaverSource(JdbcClient jdbc,ExtractionDataCipher cipher,ObjectMapper mapper,
            ExtractionJobSettings settings,NaverResultAuthority authority){
        return new NaverExtractionSourceService(new JdbcExtractionJobResultService(jdbc,cipher,mapper,settings.retentionAuthorized())
            .withNaverAuthority(authority),authority);
    }
    @Bean CheckExtractionSelectionAuthorityUseCase autoSaveSelectionAuthority(JdbcClient jdbc,JdbcTransactionManager manager,ExtractionJobSettings settings){
        return new JdbcExtractionSelectionAuthority(jdbc,settings::retentionAuthorized,new TransactionTemplate(manager));
    }
}
