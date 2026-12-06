package com.pinpop.placeimage.bootstrap;
import com.pinpop.placeimage.application.port.in.OpenSharedLocalImageMaintenanceUseCase;
/** Loaded only by the explicit provider-free local CLI. */
public final class SharedLocalImageMaintenanceFactory implements OpenSharedLocalImageMaintenanceUseCase {
    public Session open(){
        var env=new org.springframework.core.env.StandardEnvironment();env.setActiveProfiles("local-compose");
        if(!"LOCAL_VOLUME".equals(env.getProperty("PINPOP_SHARED_IMAGE_STORAGE_MODE","")))throw new IllegalStateException("local image mode required");
        var objects=SharedImageStorageFactory.create(env,com.pinpop.placeimage.infrastructure.storage.SharedImageWorkloadCredentials.Role.WORKER_WRITE);
        if(objects==null)throw new IllegalStateException("local images unavailable");
        return new Session(){public boolean ready(){return objects.ready();}public boolean delete(java.util.UUID id,java.time.Duration timeout){return objects.deleteAllVersions(id,timeout);}public void close(){objects.close();}};
    }
}
