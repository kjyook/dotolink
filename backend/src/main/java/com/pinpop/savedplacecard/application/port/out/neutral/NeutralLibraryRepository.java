package com.pinpop.savedplacecard.application.port.out.neutral;

import java.util.*;
import com.pinpop.savedplacecard.domain.libraryux.SavedPlaceLibraryModels.*;
/** Two core SQL statements in the caller's read snapshot; rights cover the whole active scope. */
public interface NeutralLibraryRepository {
    boolean hasNaver(UUID owner,boolean includeMapSaved);
    Scope neutralCount(Query query,Week continuation,CursorPosition after);
    List<Row> neutralList(Query query,Week week,CursorPosition after,AnchorName anchor,int maximumRows);
    final class InvalidAnchor extends RuntimeException { }
    record Scope(CountSnapshot counts,List<NeutralPlacePersistenceStore.Right> rights,boolean missingProjection,boolean staleEpoch){public Scope{rights=List.copyOf(rights);}}
    record Row(Item metadata,NeutralPlacePersistenceStore.Card naver,java.math.BigDecimal longitude,java.math.BigDecimal latitude,List<String> privateKeywords,String sourcePlatform,String sourceUrl){
        public Row{privateKeywords=List.copyOf(privateKeywords);}
        public Row(Item metadata,NeutralPlacePersistenceStore.Card naver,java.math.BigDecimal longitude,java.math.BigDecimal latitude){this(metadata,naver,longitude,latitude,metadata.displayKeywords(),null,null);}
    }
}
