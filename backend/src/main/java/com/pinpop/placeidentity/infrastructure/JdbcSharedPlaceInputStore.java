package com.pinpop.placeidentity.infrastructure;
import com.pinpop.placeidentity.application.port.in.*;
import com.pinpop.placeidentity.application.port.out.SharedPlaceInputStore;
import java.time.OffsetDateTime;
import java.time.Instant;
import java.util.*;
import org.springframework.jdbc.core.simple.JdbcClient;
public final class JdbcSharedPlaceInputStore implements SharedPlaceInputStore {
    private final JdbcClient jdbc;
    public JdbcSharedPlaceInputStore(JdbcClient jdbc){this.jdbc=jdbc;}
    public boolean currentEpoch(UUID epoch){
        return jdbc.sql("select exists(select 1 from pinpop.place_runtime_state where singleton and epoch=:epoch and contract_profile='NAVER_V1')")
            .param("epoch",epoch).query(Boolean.class).single();
    }
    public Optional<ReadSharedPlaceInputUseCase.Input> cold(UUID id){return Optional.ofNullable(coldBatch(List.of(id)).get(id));}
    public Map<UUID,ReadSharedPlaceInputUseCase.Input> coldBatch(List<UUID> ids){
        if(ids.isEmpty())return Map.of();if(ids.size()>200)throw new IllegalArgumentException("input batch limit");
        var result=new LinkedHashMap<UUID,ReadSharedPlaceInputUseCase.Input>();
        jdbc.sql("""
            select p.id,p.normalized_title,p.address_kind,p.normalized_full_address,
              o.rights_profile_id,o.rights_profile_digest,o.effective_field_allowlist,o.valid_until,o.retention_deadline
            from pinpop.naver_public_places p join pinpop.naver_public_place_observations o on o.id=p.current_observation_id and o.public_place_id=p.id
            where p.id in (:ids) and p.key_version='naver-local-place.v1'
              and o.observed_at>clock_timestamp()-interval '24 hours'
              and o.observed_at<=clock_timestamp()
            """).param("ids",ids).query((row,n)->{
                UUID id=row.getObject("id",UUID.class);
                var tuple=new NaverPublicPlaceIdentity.Tuple(row.getString("normalized_title"),NaverPublicPlaceIdentity.AddressKind.valueOf(row.getString("address_kind")),row.getString("normalized_full_address"));
                var rights=new NeutralPlaceContracts.RightsBinding(NeutralPlaceContracts.Source.NAVER_LOCAL,row.getString("rights_profile_id"),
                    HexFormat.of().formatHex(row.getBytes("rights_profile_digest")),Arrays.asList((String[])row.getArray("effective_field_allowlist").getArray()),
                    row.getObject("valid_until",OffsetDateTime.class).toInstant(),row.getObject("retention_deadline",OffsetDateTime.class).toInstant());
                return new ReadSharedPlaceInputUseCase.Input(id,tuple.digest(),tuple.title(),tuple.fullAddress(),tuple.addressKind().name(),rights);
            }).list().forEach(input->result.put(input.publicPlaceId(),input));
        return result;
    }
    public Optional<String> category(UUID id){return jdbc.sql("""
        select o.library_category,o.rights_profile_id,o.rights_profile_digest,o.effective_field_allowlist,
          o.valid_until,o.retention_deadline from pinpop.naver_public_places p
        join pinpop.naver_public_place_observations o on o.id=p.current_observation_id and o.public_place_id=p.id
        where p.id=:id
          and o.effective_field_allowlist @> ARRAY['libraryCategory']::text[]
        """).param("id",id).query((row,n)->{
            var rights=new NeutralPlaceContracts.RightsBinding(NeutralPlaceContracts.Source.NAVER_LOCAL,row.getString(2),
                HexFormat.of().formatHex(row.getBytes(3)),Arrays.asList((String[])row.getArray(4).getArray()),
                row.getObject(5,OffsetDateTime.class).toInstant(),row.getObject(6,OffsetDateTime.class).toInstant());
            return NaverServicePolicy.active(rights,Instant.now())?row.getString(1):null;
        }).optional();}
}
