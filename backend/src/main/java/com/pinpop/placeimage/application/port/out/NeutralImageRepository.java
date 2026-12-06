package com.pinpop.placeimage.application.port.out;

import java.net.URI;
import java.time.Instant;
import java.util.*;

/** Joins the caller's short DB transaction. Image download/upload always happens outside it. */
public interface NeutralImageRepository {
    record Scope(UUID ownerId,UUID dataEpoch,UUID ownerBindingId) {
        public Scope {Objects.requireNonNull(ownerId);Objects.requireNonNull(dataEpoch);Objects.requireNonNull(ownerBindingId);}
    }
    record Claim(UUID id,UUID jobId,Scope scope,long fence,Instant expiresAt,String policyVersion) {
        public Claim(UUID id,UUID jobId,Scope scope,long fence,Instant expiresAt){this(id,jobId,scope,fence,expiresAt,"naver-direct-images.v1");}
        public Claim{if(!validPolicy(policyVersion))throw new IllegalArgumentException("invalid image policy pin");}
    }
    private static boolean validPolicy(String value){return "naver-direct-images.v1".equals(value)||"naver-direct-images.v2".equals(value);}
    record PendingAsset(UUID id,UUID sourceUseId,String objectKey,String sourceOrigin,String pageDigest,
            String contentHash,int candidateOrder,int width,int height,int inputBytes,int outputBytes,String policyVersion) {
        public PendingAsset(UUID id,UUID sourceUseId,String objectKey,String sourceOrigin,String pageDigest,String contentHash,
                int candidateOrder,int width,int height,int inputBytes,int outputBytes){
            this(id,sourceUseId,objectKey,sourceOrigin,pageDigest,contentHash,candidateOrder,width,height,inputBytes,outputBytes,"naver-direct-images.v1");
        }
        public PendingAsset {
            Objects.requireNonNull(id);Objects.requireNonNull(sourceUseId);
            if(!validPolicy(policyVersion) || !("place-images/v1/"+id+".webp").equals(objectKey) || pageDigest==null || !pageDigest.matches("[0-9a-f]{64}")
                || contentHash==null || !contentHash.matches("[0-9a-f]{64}") || sourceOrigin==null || sourceOrigin.length()>253
                || !sourceOrigin.matches("https://[a-z0-9][a-z0-9.-]*")
                || URI.create(sourceOrigin).getHost()==null || candidateOrder<1 || candidateOrder>8
                || width<1 || width>1280 || height<1 || height>1280 || inputBytes<1 || inputBytes>8388608 || outputBytes<1 || outputBytes>1048576)
                throw new IllegalArgumentException("invalid neutral image metadata");
        }
        @Override public String toString(){return "PendingAsset[<redacted>]";}
    }
    enum FinishReason { COLLECTED, NO_IMAGE, CANCELLED, PERSISTENCE, CAPABILITY_EXPIRED, STALE_TARGET, FAILED }
    record Current(ImageRepository.ReadState status,UUID jobId,UUID inputObservationId,
            Instant retentionDeadline,List<UUID> sourceUseIds,List<ImageRepository.StoredAsset> images) {
        public Current {Objects.requireNonNull(status);sourceUseIds=List.copyOf(sourceUseIds);images=List.copyOf(images);
            if(images.size()>3 || sourceUseIds.size()>2 || !images.isEmpty() && (jobId==null || inputObservationId==null || retentionDeadline==null || sourceUseIds.isEmpty()))
                throw new IllegalArgumentException("invalid neutral image set");}
    }
    Optional<Claim> claim(Scope scope,UUID jobId);
    boolean reserve(Claim claim,PendingAsset asset);
    boolean uploaded(Claim claim,UUID assetId);
    boolean finish(Claim claim,List<UUID> assets,FinishReason reason);
    boolean recoverExpired(Scope scope,UUID jobId);
    default boolean settled(Scope scope,UUID jobId) {throw new IllegalStateException("image settlement query unavailable");}
    /** Returns set-owned rights references; consumer must authorize these, not the latest text job. */
    Map<UUID,Current> current(UUID ownerId,UUID epoch,Collection<UUID> bindingIds);
}
