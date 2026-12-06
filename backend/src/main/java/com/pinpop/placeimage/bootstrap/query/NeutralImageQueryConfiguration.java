package com.pinpop.placeimage.bootstrap.query;

import java.util.*;
import com.pinpop.runtime.bootstrap.ApiRuntime;
import com.pinpop.placeimage.application.port.in.ReadNeutralPlaceImagesUseCase;
import com.pinpop.placeimage.bootstrap.database.NeutralImageDatabaseReadiness;
import com.pinpop.placeimage.infrastructure.persistence.JdbcNeutralImageRepository;
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.context.annotation.Bean;
import org.springframework.core.env.Environment;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.transaction.support.TransactionSynchronizationManager;

/** Always composable, including query-off. No codec or object-storage client in the API. */
@ApiRuntime
public class NeutralImageQueryConfiguration {
    @Bean ReadNeutralPlaceImagesUseCase readNeutralPlaceImages(ObjectProvider<JdbcClient> database,Environment environment){
        return (owner,epoch,bindings)->{
            var jdbc=database.getIfAvailable();
            if(!environment.getProperty("pinpop.place-images.query-enabled",Boolean.class,false)||jdbc==null||!new NeutralImageDatabaseReadiness(jdbc).queryReady()) {
                var skipped=new LinkedHashMap<UUID,ReadNeutralPlaceImagesUseCase.Current>();
                bindings.forEach(id->skipped.put(id,new ReadNeutralPlaceImagesUseCase.Current("SKIPPED",null,null,null,List.of(),List.of())));return Map.copyOf(skipped);
            }
            var values=new JdbcNeutralImageRepository(jdbc,TransactionSynchronizationManager::isActualTransactionActive).current(owner,epoch,bindings);
            var result=new LinkedHashMap<UUID,ReadNeutralPlaceImagesUseCase.Current>();
            values.forEach((id,value)->result.put(id,new ReadNeutralPlaceImagesUseCase.Current(value.status().name(),value.jobId(),value.inputObservationId(),value.retentionDeadline(),value.sourceUseIds(),
                value.images().stream().map(a->new ReadNeutralPlaceImagesUseCase.Asset(a.id(),a.objectKey(),a.order(),a.width(),a.height())).toList())));
            return Map.copyOf(result);
        };
    }
}
