package com.pinpop.myhome.bootstrap;

import com.pinpop.runtime.bootstrap.WorkerRuntime;
import com.pinpop.myhome.application.port.in.RecordMyHomeActivityUseCase;
import com.pinpop.myhome.application.service.RecordMyHomeActivityService;
import com.pinpop.myhome.infrastructure.JdbcMyHomeActivityStore;
import org.springframework.context.annotation.Bean;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.jdbc.core.simple.JdbcClient;

@WorkerRuntime
@ConditionalOnProperty(name={"pinpop.myhome.enabled","pinpop.extraction-jobs.enabled","pinpop.saved-place-card.enabled"},havingValue="true")
public class MyHomeAutomaticSaveWorkerConfiguration {
    @Bean RecordMyHomeActivityUseCase recordMyHomeAutomaticSaveActivity(JdbcClient jdbc){
        return new RecordMyHomeActivityService(new JdbcMyHomeActivityStore(jdbc));
    }
    @Bean com.pinpop.auth.bootstrap.database.AuthSchemaRequirement automaticSaveMyHomeSchema(){return new MyHomeSchemaRequirement();}
}
