package com.pinpop.placeimage.infrastructure.persistence;

import com.pinpop.placeimage.application.port.out.*;
import com.pinpop.placeimage.domain.ImageLimits;
import java.sql.*;
import java.time.*;
import java.util.*;
import java.util.function.Supplier;
import org.springframework.jdbc.core.simple.JdbcClient;

/** SQL adapter. Bootstrap composes each mutation into one short transaction. */
public final class JdbcImageRepository implements ImageRepository {
    private final JdbcClient jdbc;
    public JdbcImageRepository(JdbcClient jdbc) {
        this.jdbc = Objects.requireNonNull(jdbc);
    }
    @Override public Optional<Claim> claim(UUID placeId, UUID deliveryId, Duration remaining) {
        return database(() -> {
            // FK validates shared provider identity; no personal-place IDs can acquire a run.
            jdbc.sql("insert into pinpop.provider_place_image_state(provider_place_fk,fence,updated_at) values(:p,0,clock_timestamp()) on conflict do nothing")
                .param("p",placeId).update();
            var state = jdbc.sql("select fence,active_run_id from pinpop.provider_place_image_state where provider_place_fk=:p for update")
                .param("p",placeId).query((r,n) -> new State(r.getLong(1), r.getObject(2, UUID.class))).single();
            if (state.active != null) {
                if (jdbc.sql("select exists(select 1 from pinpop.provider_place_image_runs where id=:id and state='PROCESSING' and lease_until>clock_timestamp())")
                        .param("id",state.active).query(Boolean.class).single()) return Optional.empty();
                jdbc.sql("update pinpop.provider_place_image_runs set state='ABANDONED',reason='EXPIRED',updated_at=clock_timestamp() where id=:id and state='PROCESSING'")
                    .param("id",state.active).update();
                jdbc.sql("update pinpop.provider_place_image_state set active_run_id=null,updated_at=clock_timestamp() where provider_place_fk=:p")
                    .param("p",placeId).update();
            }
            // Recovery is URL-free and precedes deduplication; the same delivery never starts new image I/O.
            if (jdbc.sql("select exists(select 1 from pinpop.provider_place_image_runs where provider_place_fk=:p and delivery_id=:d)")
                    .param("p",placeId).param("d",deliveryId).query(Boolean.class).single()) return Optional.empty();
            UUID id = UUID.randomUUID(); long fence = Math.addExact(state.fence, 1);
            Instant until = jdbc.sql("""
                insert into pinpop.provider_place_image_runs(id,provider_place_fk,delivery_id,fence,state,lease_until,saved_count,reason,created_at,updated_at)
                values(:id,:p,:d,:f,'PROCESSING',clock_timestamp()+interval '45 seconds',0,'PENDING',clock_timestamp(),clock_timestamp()) returning lease_until
                """).param("id",id).param("p",placeId).param("d",deliveryId).param("f",fence)
                .query((r,n) -> r.getObject(1,OffsetDateTime.class).toInstant()).single();
            jdbc.sql("update pinpop.provider_place_image_state set fence=:f,active_run_id=:id,updated_at=clock_timestamp() where provider_place_fk=:p")
                .param("f",fence).param("id",id).param("p",placeId).update();
            return Optional.of(new Claim(id,placeId,fence,until));
        });
    }
    @Override public boolean recoverExpired(UUID placeId, UUID deliveryId, Duration remaining) {
        return database(() -> {
            var abandoned = jdbc.sql("""
                select r.id from pinpop.provider_place_image_state s
                join pinpop.provider_place_image_runs r on r.id=s.active_run_id
                where s.provider_place_fk=:p and r.delivery_id=:d
                  and r.state='PROCESSING' and r.lease_until<=clock_timestamp()
                for update of s
                """).param("p",placeId).param("d",deliveryId).query(UUID.class).optional();
            if (abandoned.isEmpty()) return false;
            UUID id = abandoned.get();
            jdbc.sql("update pinpop.provider_place_image_runs set state='ABANDONED',reason='EXPIRED',updated_at=clock_timestamp() where id=:id and state='PROCESSING' and lease_until<=clock_timestamp()")
                .param("id",id).update();
            return jdbc.sql("update pinpop.provider_place_image_state set active_run_id=null,updated_at=clock_timestamp() where provider_place_fk=:p and active_run_id=:id")
                .param("p",placeId).param("id",id).update() == 1;
        });
    }
    private record State(long fence, UUID active) { }
    private boolean owns(Claim claim) {
        return jdbc.sql("""
            select s.provider_place_fk from pinpop.provider_place_image_state s
            join pinpop.provider_place_image_runs r on r.id=s.active_run_id
            where s.provider_place_fk=:p and s.active_run_id=:id and s.fence=:f
              and r.state='PROCESSING' and r.lease_until>clock_timestamp() for update of s
            """).param("p",claim.placeId()).param("id",claim.id()).param("f",claim.fence()).query(UUID.class).optional().isPresent();
    }
    @Override public boolean reserve(Claim claim, PendingAsset a, Duration remaining) {
        return database(() -> {
            if (!owns(claim)) return false;
            jdbc.sql("""
                insert into pinpop.provider_place_images(id,provider_place_fk,run_id,object_key,source_origin,source_digest,selection_path,candidate_order,
                  width,height,byte_count,content_hash,state,collected_at,policy_version)
                values(:id,:p,:r,:key,:origin,decode(:digest,'hex'),:path,:ord,:w,:h,:bytes,decode(:hash,'hex'),'RESERVED',clock_timestamp(),:policy)
                """).param("id",a.id()).param("p",claim.placeId()).param("r",claim.id()).param("key",a.objectKey())
                .param("origin",a.sourceOrigin()).param("digest",a.sourceDigest()).param("path",a.selectionPath()).param("ord",a.candidateOrder())
                .param("w",a.width()).param("h",a.height()).param("bytes",a.bytes()).param("hash",a.contentHash()).param("policy",ImageLimits.POLICY).update();
            return true;
        });
    }
    @Override public boolean uploaded(Claim claim, UUID imageId, Duration remaining) {
        return database(() -> owns(claim) && jdbc.sql("update pinpop.provider_place_images set state='UPLOADED' where id=:a and run_id=:r and state='RESERVED'")
            .param("a",imageId).param("r",claim.id()).update() == 1);
    }
    @Override public boolean finish(Claim claim, List<UUID> images, String reason, Duration remaining) {
        return database(() -> {
            if (images == null || images.size() > ImageLimits.STORED || new HashSet<>(images).size() != images.size()) throw new IllegalArgumentException("ASSETS");
            if (!owns(claim)) return false;
            for (int i=0; i<images.size(); i++) {
                int changed = jdbc.sql("update pinpop.provider_place_images set display_order=:position where id=:a and run_id=:r and state='UPLOADED' and display_order is null")
                    .param("position",i+1).param("a",images.get(i)).param("r",claim.id()).update();
                if (changed != 1) throw new IllegalArgumentException("ASSET_STATE");
            }
            if (!images.isEmpty()) {
                int hashes = jdbc.sql("select count(distinct content_hash) from pinpop.provider_place_images where run_id=:r and display_order is not null")
                    .param("r",claim.id()).query(Integer.class).single();
                if (hashes != images.size()) throw new IllegalArgumentException("DUPLICATE_CONTENT");
                jdbc.sql("update pinpop.provider_place_image_state set current_run_id=:r where provider_place_fk=:p")
                    .param("r",claim.id()).param("p",claim.placeId()).update();
            }
            String state = images.isEmpty() ? ("NO_IMAGE".equals(reason) ? "EMPTY" : "FAILED") : "READY";
            jdbc.sql("update pinpop.provider_place_image_runs set state=:s,saved_count=:count,reason=:reason,updated_at=clock_timestamp() where id=:r")
                .param("s",state).param("count",images.size()).param("reason",reason).param("r",claim.id()).update();
            jdbc.sql("update pinpop.provider_place_image_state set active_run_id=null,updated_at=clock_timestamp() where provider_place_fk=:p")
                .param("p",claim.placeId()).update();
            return true;
        });
    }
    @Override public Map<UUID,Current> current(Collection<UUID> ids) {
        if (ids.isEmpty()) return Map.of();
        if (ids.size()>50) throw new IllegalArgumentException("PLACE_IDS");
        try {
            var assets = new LinkedHashMap<UUID,List<StoredAsset>>();
            var states = new HashMap<UUID, ReadState>();
            for (UUID id : ids) assets.put(id,new ArrayList<>());
            jdbc.sql("""
                select s.provider_place_fk,
                  case when r.state='PROCESSING' and r.lease_until>clock_timestamp() then 'PENDING'
                       when r.state in ('PROCESSING','ABANDONED','FAILED') then 'FAILED'
                       when r.state='EMPTY' then 'EMPTY' when r.state='READY' then 'READY'
                       else 'NOT_COLLECTED' end image_status,
                  i.id,i.object_key,i.display_order,i.width,i.height,i.byte_count,i.collected_at
                from pinpop.provider_place_image_state s
                left join pinpop.provider_place_image_runs r on r.provider_place_fk=s.provider_place_fk and r.fence=s.fence
                left join pinpop.provider_place_images i on i.run_id=s.current_run_id and i.display_order is not null
                where s.provider_place_fk in (:ids) order by s.provider_place_fk,i.display_order
                """).param("ids",ids).query((r,n) -> {
                    UUID place = r.getObject(1,UUID.class);
                    states.put(place, ReadState.valueOf(r.getString(2)));
                    UUID id = r.getObject(3,UUID.class);
                    if(id!=null) assets.get(place).add(new StoredAsset(id,r.getString(4),r.getInt(5),r.getInt(6),r.getInt(7),r.getInt(8),r.getObject(9,OffsetDateTime.class).toInstant()));
                    return true;
                }).list();
            var result = new LinkedHashMap<UUID,Current>();
            assets.forEach((id,list) -> result.put(id,new Current(states.getOrDefault(id, ReadState.NOT_COLLECTED),list)));
            return Map.copyOf(result);
        } catch (RuntimeException failure) { throw new ImageFailure(ImageFailure.Reason.PERSISTENCE); }
    }
    private <T> T database(Supplier<T> action) {
        try { return action.get(); }
        catch (RuntimeException failure) { throw new ImageFailure(ImageFailure.Reason.PERSISTENCE); }
    }
}
