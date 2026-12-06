package com.pinpop.savedplacecard.integration;
import java.util.*;
import com.pinpop.savedplacecard.application.port.in.*;
import com.pinpop.savedplacecard.application.service.neutral.*;
import com.pinpop.savedplacecard.bootstrap.neutral.TransactionTemplateNeutralPlaceTransactions;
import com.pinpop.savedplacecard.infrastructure.neutral.JdbcNeutralPlacePersistenceStore;
import com.pinpop.placeenrichment.application.port.in.scheduling.ScheduleNeutralEnrichmentUseCase;
import com.pinpop.placeidentity.application.service.NeutralEnrichmentInputService;
import com.pinpop.placeidentity.application.port.in.NeutralPlaceContracts;
import org.springframework.jdbc.support.JdbcTransactionManager;
/** Reuses the signed synthetic candidate flow; the database and all HTTP endpoints are disposable. */
public final class NaverEnrichmentSaveFixture implements AutoCloseable {
    private final NaverMapSaveIntegrationTest.Flow flow;
    private final MapVisitPostgresFixture db;
    private final MapVisitPostgresFixture previousDatabase;
    private final boolean fixedPolicy;
    private com.pinpop.placeresolution.application.port.in.NaverPlaceCandidate candidate;
    private com.pinpop.placeresolution.application.port.in.NaverSelectionProofUseCase.Issued proof;
    public NaverEnrichmentSaveFixture(MapVisitPostgresFixture db)throws Exception{this(db,null);}
    public NaverEnrichmentSaveFixture(MapVisitPostgresFixture db,NaverEnrichmentSaveFixture existing)throws Exception{this(db,existing,false);}
    public NaverEnrichmentSaveFixture(MapVisitPostgresFixture db,boolean fixedPolicy)throws Exception{this(db,null,fixedPolicy);}
    public NaverEnrichmentSaveFixture(MapVisitPostgresFixture db,NaverEnrichmentSaveFixture existing,boolean fixedPolicy)throws Exception{
        this.db=db;this.fixedPolicy=fixedPolicy;previousDatabase=NaverMapSaveIntegrationTest.database;NaverMapSaveIntegrationTest.database=db;
        try{flow=existing==null?new NaverMapSaveIntegrationTest.Flow(true,null,fixedPolicy):new NaverMapSaveIntegrationTest.Flow(false,existing.flow.configuredProfiles,fixedPolicy);}
        catch(Exception|Error failed){if(fixedPolicy)NaverMapSaveIntegrationTest.database=previousDatabase;throw failed;}
    }
    public UUID owner(){return flow.owner;}
    public com.pinpop.placeresolution.application.port.in.NeutralPlaceAccessUseCase access(){return flow.access;}
    public ReadNeutralSavedPlaceService reader(){return flow.reader;}
    public Map<NeutralPlaceContracts.Source,NeutralEnrichmentInputService.Configuration> inputProfiles(){
        var result=new EnumMap<NeutralPlaceContracts.Source,NeutralEnrichmentInputService.Configuration>(NeutralPlaceContracts.Source.class);
        flow.profiles.get().forEach((k,v)->result.put(NeutralPlaceContracts.Source.valueOf(k.name()),new NeutralEnrichmentInputService.Configuration(v.profile(),v.account(),v.app())));return Map.copyOf(result);
    }
    public com.pinpop.savedplacecard.application.port.in.query.ReadNeutralLibraryUseCase.Page library(com.pinpop.placeenrichment.application.port.in.query.ReadNeutralEnrichmentUseCase reader){
        return NaverNeutralLibraryIntegrationTest.reader(flow).withEnrichment(reader).read(NaverNeutralLibraryIntegrationTest.query(flow,"CARD_LIST_V2","ALL",50,null),NaverMapSaveIntegrationTest.deadline());
    }
    public void revokeBaseRights(){flow.profiles.set(Map.of());}
    public void restoreBaseRights(){flow.profiles.set(flow.configuredProfiles);}
    public void category(String value){flow.responseCategory.set(value);}
    public void prepare(){var search=flow.search();candidate=(com.pinpop.placeresolution.application.port.in.NaverPlaceCandidate)search.results().getFirst();proof=flow.compose(search,candidate);}
    public SaveNaverMapPlaceUseCase.Saved save(ScheduleNeutralEnrichmentUseCase scheduler,String key){
        if(proof==null)prepare();var saves=new SaveNaverMapPlaceService(new TransactionTemplateNeutralPlaceTransactions(new JdbcTransactionManager(db.runtimeData)),
            new JdbcNeutralPlacePersistenceStore(db.jdbc),flow.proofs,flow.access,flow.identities,com.pinpop.myhome.application.port.in.RecordMyHomeActivityUseCase.disabled(),scheduler);
        return saves.save(new SaveNaverMapPlaceUseCase.Command(flow.owner,proof.saveProof(),candidate.candidateId(),key,null,NaverMapSaveIntegrationTest.deadline()));
    }
    public SaveNaverMapPlaceUseCase.Saved saveShared(com.pinpop.placeenrichment.application.port.in.scheduling.ScheduleSharedEnrichmentUseCase scheduler,String key){
        if(proof==null)prepare();var saves=new SaveNaverMapPlaceService(new TransactionTemplateNeutralPlaceTransactions(new JdbcTransactionManager(db.runtimeData)),new JdbcNeutralPlacePersistenceStore(db.jdbc),flow.proofs,flow.access,flow.identities,com.pinpop.myhome.application.port.in.RecordMyHomeActivityUseCase.disabled(),ScheduleNeutralEnrichmentUseCase.disabled()).withSharedEnrichment(scheduler);
        return saves.save(new SaveNaverMapPlaceUseCase.Command(flow.owner,proof.saveProof(),candidate.candidateId(),key,null,NaverMapSaveIntegrationTest.deadline(),NeutralPlaceContracts.ContractRevision.NEUTRAL_V2,true));
    }
    @Override public void close(){try{flow.close();}finally{if(fixedPolicy)NaverMapSaveIntegrationTest.database=previousDatabase;}}
}
