package com.pinpop.placeimage.bootstrap.query;
import com.pinpop.runtime.bootstrap.ApiRuntime;
import com.pinpop.placeimage.application.port.in.ReadSharedImageObjectUseCase;
import com.pinpop.placeimage.infrastructure.storage.*;
import org.springframework.context.annotation.Bean;
import org.springframework.core.env.Environment;
/** API role has no image fetching/codec/provider/write capability. */
@ApiRuntime
public class SharedImageQueryConfiguration {
    @Bean(destroyMethod="close") SharedImageReader sharedImageReader(Environment environment){
        return new SharedImageReader("true".equals(environment.getProperty("pinpop.place-images.query-enabled","false")),com.pinpop.placeimage.bootstrap.SharedImageStorageFactory.create(environment,SharedImageWorkloadCredentials.Role.API_READ));
    }
    public static final class SharedImageReader implements ReadSharedImageObjectUseCase,AutoCloseable{
        private final com.pinpop.placeimage.application.port.out.SharedImageObjectStore store;private final boolean enabled;
        SharedImageReader(boolean enabled,com.pinpop.placeimage.application.port.out.SharedImageObjectStore store){this.enabled=enabled;this.store=store;}
        public boolean ready(){return enabled&&store!=null&&store.ready();}
        public byte[] read(java.util.UUID imageId,String version,java.time.Duration budget){
            if(!ready())throw new IllegalStateException("shared image read unavailable");return store.read(imageId,version,budget);
        }
        public void close(){if(store!=null)store.close();}
    }
}
