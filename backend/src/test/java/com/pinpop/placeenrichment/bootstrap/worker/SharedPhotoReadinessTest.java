package com.pinpop.placeenrichment.bootstrap.worker;
import com.pinpop.placeenrichment.application.port.out.*;
import com.pinpop.placeenrichment.application.port.out.persistence.NeutralEnrichmentTransactions;
import com.pinpop.placeenrichment.bootstrap.neutral.SharedEnrichmentMaintenance;
import com.pinpop.placeenrichment.infrastructure.persistence.*;
import com.pinpop.placeimage.application.port.in.SharedPlaceImageWorkerUseCase;
import java.util.List;import java.util.function.Supplier;
import org.junit.jupiter.params.ParameterizedTest;import org.junit.jupiter.params.provider.CsvSource;
import static org.mockito.Mockito.*;
class SharedPhotoReadinessTest {
    @ParameterizedTest @CsvSource({"true,true,true,true,true","true,false,true,true,false","true,true,false,true,false","true,true,true,false,false","false,true,true,true,false"})
    void heartbeatRequiresWorkerCollectionCodecAndStorageWithoutChangingGeneralReadiness(boolean worker,boolean collect,boolean codec,boolean storage,boolean photos){
        var jobs=mock(JdbcSharedEnrichmentStore.class);when(jobs.ready()).thenReturn(true);
        var maintenance=mock(SharedEnrichmentMaintenanceStore.class);when(maintenance.claim()).thenReturn(List.of());when(maintenance.counts()).thenReturn(new long[3]);
        var config=mock(SharedEnrichmentConfiguration.class);when(config.workerEnabled()).thenReturn(worker);when(config.relayEnabled()).thenReturn(true);when(config.imageCollectionEnabled()).thenReturn(collect);when(config.profiles()).thenReturn(List.of());
        var images=mock(SharedPlaceImageWorkerUseCase.class);when(images.ready()).thenReturn(codec&&storage);
        var tx=new NeutralEnrichmentTransactions(){public <T>T read(Supplier<T> action){return action.get();}public <T>T write(Supplier<T> action){return action.get();}};
        try(var supervisor=new SharedEnrichmentMaintenance(jobs,maintenance,tx,config,()->images,()->true,SharedEnrichmentTelemetry.noop())){verify(maintenance,timeout(2000)).supervised(worker,photos);}
    }
}
