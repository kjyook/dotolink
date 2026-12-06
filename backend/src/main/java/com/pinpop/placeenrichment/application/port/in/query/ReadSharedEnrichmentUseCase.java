package com.pinpop.placeenrichment.application.port.in.query;
import java.time.Instant;
import java.util.*;
/** Only an owned-card adapter may expose these projections; a public UUID is not authorization. */
public interface ReadSharedEnrichmentUseCase {
    interface ReadLease extends AutoCloseable {void close();}
    default ReadLease beginRead(){return ()->{};}
    default List<String> libraryProfileRevisions(){throw new IllegalStateException("shared library unavailable");}
    Batch read(UUID epoch,List<UUID> publicIds);
    record Batch(Instant evaluatedAt,Map<UUID,Content> contents){}
    record Image(UUID id,int width,int height,int order,Instant displayUntil,String objectVersion){}
    record Content(UUID publicPlaceId,UUID incarnationId,String generation,String publicationRevision,String cacheState,
                   String textStatus,String imageStatus,Instant textDisplayUntil,Instant researchedAt,Instant freshUntil,Instant displayUntil,
                   Instant retryAfter,Instant processingDeadline,List<Image> images,ReadNeutralEnrichmentUseCase.Enrichment graph,ReadNeutralEnrichmentUseCase.Freshness freshness,
                   Map<String,ReadNeutralEnrichmentUseCase.FieldSummary> fieldSummaries,Map<String,List<ReadNeutralEnrichmentUseCase.PracticalDetail>> practicalDetails) {
        public Content(UUID publicPlaceId,UUID incarnationId,String generation,String publicationRevision,String cacheState,
                String textStatus,String imageStatus,Instant textDisplayUntil,Instant researchedAt,Instant freshUntil,Instant displayUntil,
                Instant retryAfter,Instant processingDeadline,List<Image> images,ReadNeutralEnrichmentUseCase.Enrichment graph,ReadNeutralEnrichmentUseCase.Freshness freshness,
                Map<String,ReadNeutralEnrichmentUseCase.FieldSummary> fieldSummaries){
            this(publicPlaceId,incarnationId,generation,publicationRevision,cacheState,textStatus,imageStatus,textDisplayUntil,researchedAt,freshUntil,displayUntil,retryAfter,processingDeadline,images,graph,freshness,fieldSummaries,Map.of());
        }
        public Content(UUID publicPlaceId,UUID incarnationId,String generation,String publicationRevision,String cacheState,
                String textStatus,String imageStatus,Instant textDisplayUntil,Instant researchedAt,Instant freshUntil,Instant displayUntil,
                Instant retryAfter,Instant processingDeadline,List<Image> images,ReadNeutralEnrichmentUseCase.Enrichment graph,ReadNeutralEnrichmentUseCase.Freshness freshness){
            this(publicPlaceId,incarnationId,generation,publicationRevision,cacheState,textStatus,imageStatus,textDisplayUntil,researchedAt,
                freshUntil,displayUntil,retryAfter,processingDeadline,images,graph,freshness,Map.of());
        }
        public Content {images=List.copyOf(images);fieldSummaries=Map.copyOf(fieldSummaries);
            var copy=new LinkedHashMap<String,List<ReadNeutralEnrichmentUseCase.PracticalDetail>>();practicalDetails.forEach((key,value)->copy.put(key,List.copyOf(value)));practicalDetails=Map.copyOf(copy);}
        public static Content absent(UUID id){return new Content(id,null,"0","0",id==null?"SKIPPED":"NOT_COLLECTED",
            id==null?"SKIPPED":"NOT_COLLECTED",id==null?"SKIPPED":"NOT_COLLECTED",null,null,null,null,null,null,List.of(),null,null);}
    }
}
