package com.pinpop.savedplacecard.application.service.bookmarkimport;

import com.pinpop.savedplacecard.application.port.in.*;
import com.pinpop.savedplacecard.application.port.in.enrichmentintent.EnrichmentIntentUseCase;
import com.pinpop.savedplacecard.application.port.out.enrichmentintent.EnrichmentIntentTelemetry;
import com.pinpop.placeresolution.application.port.in.NaverBookmarkImportUseCase;
import com.pinpop.placeidentity.application.port.in.NeutralPlaceContracts.ContractRevision;
import java.nio.charset.StandardCharsets;
import java.util.*;
import java.util.function.LongSupplier;
import static com.pinpop.savedplacecard.application.port.in.SaveNaverBookmarkImportBatchUseCase.*;

/** No aggregate transaction. Each row returns only after its own commit. */
public final class SaveNaverBookmarkImportBatchService implements SaveNaverBookmarkImportBatchUseCase {
    private final SaveNaverMapPlaceUseCase saves;
    private final EnrichmentIntentUseCase intents;
    private final LongSupplier nanos;
    private final EnrichmentIntentTelemetry telemetry;
    private final SaveNaverBookmarkDirectRowService directSaves;
    public SaveNaverBookmarkImportBatchService(SaveNaverMapPlaceUseCase saves,EnrichmentIntentUseCase intents,LongSupplier nanos){
        this(saves,intents,nanos,EnrichmentIntentTelemetry.noop());
    }
    public SaveNaverBookmarkImportBatchService(SaveNaverMapPlaceUseCase saves,EnrichmentIntentUseCase intents,LongSupplier nanos,EnrichmentIntentTelemetry telemetry){
        this(saves,intents,nanos,telemetry,null);
    }
    public SaveNaverBookmarkImportBatchService(SaveNaverMapPlaceUseCase saves,EnrichmentIntentUseCase intents,LongSupplier nanos,
            EnrichmentIntentTelemetry telemetry,SaveNaverBookmarkDirectRowService directSaves){
        this.saves=saves;this.intents=intents;this.nanos=nanos;this.telemetry=EnrichmentIntentTelemetry.safe(telemetry);
        this.directSaves=directSaves;
    }
    public Result save(UUID owner,List<Row> rows,long deadline) {
        preflight(owner,rows);
        if(intents==null||!intents.available())throw new SaveNaverMapPlaceUseCase.Rejected(SaveNaverMapPlaceUseCase.Code.UNAVAILABLE);
        long bounded=Math.min(deadline,nanos.getAsLong()+30_000_000_000L);
        var result=new ArrayList<Item>();Reason stop=null;
        for(var row:rows) {
            long remaining=bounded-nanos.getAsLong();
            if(stop!=null||remaining<=3_000_000_000L){
                Reason reason=stop==null?Reason.DEADLINE_EXCEEDED:stop;
                result.add(failed(row,State.NOT_ATTEMPTED,reason));
                telemetry.row(EnrichmentIntentTelemetry.RowOutcome.NOT_ATTEMPTED,EnrichmentIntentTelemetry.RowReason.valueOf(reason.name()),0);continue;
            }
            long started=nanos.getAsLong();int before=result.size();
            try {
                long rowDeadline=Math.min(bounded-2_000_000_000L,nanos.getAsLong()+8_000_000_000L);
                var saved=saveRow(owner,row,rowDeadline);
                result.add(new Item(row.itemId(),saved.outcome()==SavePlaceCardBatchResult.Outcome.ALREADY_SAVED?State.ALREADY_SAVED:State.SAVED,saved.cardId(),saved.placeId(),saved.revision(),null,null));
            } catch(SaveNaverMapPlaceUseCase.Rejected rejected) {
                if(result.isEmpty()&&Set.of(SaveNaverMapPlaceUseCase.Code.UNAVAILABLE,SaveNaverMapPlaceUseCase.Code.PLACE_DATA_EPOCH_EXPIRED,SaveNaverMapPlaceUseCase.Code.PLACE_CAPABILITY_UNAVAILABLE).contains(rejected.code()))throw rejected;
                Reason reason=rejected.code()==SaveNaverMapPlaceUseCase.Code.PLACE_CONTRACT_REQUIRED?Reason.REQUEST_INVALID:Reason.valueOf(rejected.code().name());
                boolean unknown=reason==Reason.UNAVAILABLE;
                result.add(failed(row,unknown?State.UNKNOWN:State.REJECTED,reason));
                if(unknown||reason==Reason.PLACE_DATA_EPOCH_EXPIRED||reason==Reason.PLACE_CAPABILITY_UNAVAILABLE)stop=reason;
            } catch(NaverBookmarkImportUseCase.Rejected rejected) {
                if(result.isEmpty()&&Set.of(NaverBookmarkImportUseCase.Code.IMPORT_DISABLED,NaverBookmarkImportUseCase.Code.IMPORT_ACCESS_DENIED,NaverBookmarkImportUseCase.Code.EPOCH_CHANGED).contains(rejected.code()))throw rejected;
                Reason reason=switch(rejected.code()){case TOKEN_INVALID->Reason.TOKEN_INVALID;case SNAPSHOT_EXPIRED->Reason.SNAPSHOT_EXPIRED;
                    case IMPORT_ACCESS_DENIED->Reason.IMPORT_ACCESS_DENIED;case EPOCH_CHANGED->Reason.EPOCH_CHANGED;default->Reason.UNAVAILABLE;};
                result.add(failed(row,reason==Reason.UNAVAILABLE?State.UNKNOWN:State.REJECTED,reason));
                if(reason==Reason.IMPORT_ACCESS_DENIED||reason==Reason.EPOCH_CHANGED||reason==Reason.UNAVAILABLE)stop=reason;
            } catch(RuntimeException unconfirmed) {result.add(failed(row,State.UNKNOWN,Reason.UNAVAILABLE));stop=Reason.UNAVAILABLE;}
            finally {
                Item observed=result.size()>before?result.getLast():null;
                telemetry.row(observed==null?EnrichmentIntentTelemetry.RowOutcome.ABORTED:EnrichmentIntentTelemetry.RowOutcome.valueOf(observed.state().name()),
                        observed==null||observed.reason()==null?null:EnrichmentIntentTelemetry.RowReason.valueOf(observed.reason().name()),nanos.getAsLong()-started);
            }
        }
        // One optional read after all commits; status projection must not consume a second per saved row.
        var cards=result.stream().map(Item::cardId).filter(Objects::nonNull).distinct().toList();
        if(intents!=null&&!cards.isEmpty()&&bounded-nanos.getAsLong()>2_000_000_000L)try{
            var statuses=new HashMap<UUID,EnrichmentIntentUseCase.Status>();
            for(var status:intents.query(owner,cards,Math.min(bounded-1_000_000_000L,nanos.getAsLong()+1_000_000_000L)))statuses.put(status.cardId(),status);
            for(int n=0;n<result.size();n++){var item=result.get(n);if(item.cardId()!=null)result.set(n,new Item(item.itemId(),item.state(),item.cardId(),item.placeId(),item.revision(),item.reason(),statuses.get(item.cardId())));}
        }catch(RuntimeException unavailable){/* Projection failure cannot undo a confirmed save. */}
        return new Result("naver-bookmark-save-batch.v1",result);
    }
    private SaveNaverMapPlaceUseCase.Saved saveRow(UUID owner,Row row,long deadline) {
        if(directSaves!=null) {
            var direct=directSaves.saveIfDirect(owner,row,deadline);
            if(direct.isPresent())return direct.orElseThrow();
        }
        return saves.save(new SaveNaverMapPlaceUseCase.Command(owner,row.saveProof(),row.candidateId(),row.idempotencyKey(),
                row.identityChoice(),deadline,ContractRevision.NEUTRAL_V2,false,
                new SaveNaverMapPlaceUseCase.ImportAuthorization(row.itemId(),row.saveAuthorizationToken())));
    }
    private static Item failed(Row row,State state,Reason reason){return new Item(row.itemId(),state,null,null,null,reason,null);}
    private static void preflight(UUID owner,List<Row> rows) {
        if(owner==null||rows==null||rows.isEmpty()||rows.size()>10)throw invalid();
        var ids=new HashSet<UUID>();var keys=new HashSet<String>();
        for(var r:rows){
            if(r==null||r.itemId()==null||!ids.add(r.itemId())||r.idempotencyKey()==null||!r.idempotencyKey().matches("[0-9a-f]{8}-[0-9a-f]{4}-4[0-9a-f]{3}-[89ab][0-9a-f]{3}-[0-9a-f]{12}")||!keys.add(r.idempotencyKey()))throw invalid();
            text(r.saveAuthorizationToken(),32768);text(r.saveProof(),135168);text(r.candidateId(),1024);
            var c=r.identityChoice();if(c!=null&&!("NEW".equals(c.kind())&&c.placeId()==null&&c.cardId()==null&&c.expectedRevision()==0
                ||"EXISTING".equals(c.kind())&&c.placeId()!=null&&c.cardId()!=null&&c.expectedRevision()>0&&c.expectedRevision()<=9007199254740991L))throw invalid();
        }
    }
    private static void text(String s,int max){if(s==null||s.isBlank()||s.getBytes(StandardCharsets.UTF_8).length>max)throw invalid();for(int i=0;i<s.length();i++){char c=s.charAt(i);if(Character.isISOControl(c)||Character.isHighSurrogate(c)&&(i+1>=s.length()||!Character.isLowSurrogate(s.charAt(++i)))||Character.isLowSurrogate(c))throw invalid();}}
    private static SaveNaverMapPlaceUseCase.Rejected invalid(){return new SaveNaverMapPlaceUseCase.Rejected(SaveNaverMapPlaceUseCase.Code.REQUEST_INVALID);}
}
