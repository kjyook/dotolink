package com.pinpop.placeimage.bootstrap;
import com.pinpop.placeimage.infrastructure.storage.*;
import java.nio.file.Path;
import java.time.*;
import org.springframework.core.env.Environment;
import software.amazon.awssdk.auth.credentials.*;
import software.amazon.awssdk.regions.Region;
import software.amazon.awssdk.services.s3.S3Client;
/** Explicit workload credentials only. Dev bindings additionally require container isolation. */
public final class SharedImageStorageFactory {
    private SharedImageStorageFactory(){}
    public static com.pinpop.placeimage.application.port.out.SharedImageObjectStore create(Environment env,SharedImageWorkloadCredentials.Role role){
        try {return configured(env,role);}catch(RuntimeException unavailable){return null;}
    }
    private static com.pinpop.placeimage.application.port.out.SharedImageObjectStore configured(Environment env,SharedImageWorkloadCredentials.Role role){
        if("LOCAL_VOLUME".equals(env.getProperty("PINPOP_SHARED_IMAGE_STORAGE_MODE",""))){
            if(!java.util.Arrays.asList(env.getActiveProfiles()).contains("local-compose")||!"true".equals(env.getProperty("PINPOP_SHARED_LOCAL_DEVELOPER_ENABLED","false")))return null;
            String path=env.getProperty("PINPOP_SHARED_LOCAL_IMAGE_DIRECTORY","");if(path.isBlank())return null;
            return new LocalSharedImageObjectStore(Path.of(path),role);
        }
        if(!"S3".equals(env.getProperty("PINPOP_SHARED_IMAGE_STORAGE_MODE","S3")))return null;
        String mode=env.getProperty("PINPOP_SHARED_IMAGE_CREDENTIAL_MODE","");
        AwsCredentialsProvider credentials;
        if(mode.equals("WORKLOAD_FILE")){
            if(!"true".equals(env.getProperty("PINPOP_SHARED_IMAGE_WORKLOAD_ISOLATED","false")))return null;
            String path=env.getProperty("PINPOP_SHARED_IMAGE_WORKLOAD_CREDENTIALS_FILE","");
            if(path.isBlank())return null;
            credentials=new SharedImageWorkloadCredentials(Path.of(path),role,Clock.systemUTC());
        }else if(mode.equals("TASK_ROLE")){
            // An explicitly bound ECS task role, without any fallback to EC2 instance metadata.
            if(env.getProperty("AWS_CONTAINER_CREDENTIALS_RELATIVE_URI","").isBlank())return null;
            credentials=ContainerCredentialsProvider.builder().build();
        }else return null;
        String bucket=env.getProperty("PINPOP_SHARED_PLACE_IMAGES_BUCKET","");
        String region=env.getProperty("PINPOP_PLACE_IMAGES_REGION","");
        if(bucket.isBlank()||region.isBlank())return null;
        var client=S3Client.builder().region(Region.of(region)).credentialsProvider(credentials)
            .overrideConfiguration(c->c.apiCallTimeout(Duration.ofSeconds(role==SharedImageWorkloadCredentials.Role.WORKER_WRITE?30:5)).apiCallAttemptTimeout(Duration.ofSeconds(role==SharedImageWorkloadCredentials.Role.WORKER_WRITE?30:5)).retryPolicy(software.amazon.awssdk.core.retry.RetryPolicy.none())).build();
        try{return new S3SharedImageObjectStore(client,bucket,role,credentials);}
        catch(RuntimeException invalid){client.close();return null;}
    }
}
