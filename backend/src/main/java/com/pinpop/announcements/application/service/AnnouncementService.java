package com.pinpop.announcements.application.service;

import static com.pinpop.announcements.application.port.in.AnnouncementUseCases.*;
import com.pinpop.announcements.application.port.in.AnnouncementUseCases;
import com.pinpop.announcements.application.port.in.AnnouncementValues;
import com.pinpop.announcements.application.port.out.AnnouncementStore;
import com.pinpop.auth.application.port.in.operator.OperatorAuthority;
import com.pinpop.auth.application.port.in.operator.OperatorAuthority.Capability;
import com.pinpop.auth.application.port.in.session.AuthSessionException;
import java.security.MessageDigest;
import java.time.Instant;
import java.util.List;
import java.util.UUID;
import java.util.function.BooleanSupplier;

public final class AnnouncementService implements AnnouncementUseCases {
    private final AnnouncementStore store; private final OperatorAuthority authority;
    private final BooleanSupplier serving,ops,writes;
    public AnnouncementService(AnnouncementStore store,OperatorAuthority authority,BooleanSupplier serving,BooleanSupplier ops,BooleanSupplier writes) {
        this.store=store;this.authority=authority;this.serving=serving;this.ops=ops;this.writes=writes;
    }
    @Override public Page<Summary> published(Query query) {
        enabled(serving); if(query.status()!=null || query.anchor()!=null&&query.anchor().pinned()==null) throw new Failure(Code.INVALID_CURSOR,Field.CURSOR);
        var rows=store.list(true,selection(query)); return new Page<>(rows.stream().limit(query.pageSize()).map(this::summary).toList(),rows.size()>query.pageSize());
    }
    @Override public Detail published(UUID id) { enabled(serving);var row=store.find(id,true,false).orElseThrow(()->new Failure(Code.NOT_FOUND));return new Detail(summary(row),row.body()); }
    @Override public Page<OperatorAnnouncement> operatorList(Actor actor,Query query) {
        operator(actor);if(query.anchor()!=null&&query.anchor().pinned()!=null) throw new Failure(Code.INVALID_CURSOR,Field.CURSOR);
        var rows=store.list(false,selection(query));return new Page<>(rows.stream().limit(query.pageSize()).map(this::operatorRow).toList(),rows.size()>query.pageSize());
    }
    @Override public Mutation create(Actor actor,Write request,Key key) {
        operator(actor);Instant now=store.now();byte[] hash=AnnouncementValues.fingerprint(AnnouncementValues.canonical(request));
        var old=replay(actor,"CREATE_ANNOUNCEMENT",null,key,hash,now);if(old!=null) return new Mutation(old.announcement(),old.revision());
        writable();if(request.status()!=Status.DRAFT) throw new Failure(Code.INVALID_REQUEST);
        UUID id=UUID.randomUUID();store.insert(new AnnouncementStore.Row(id,request.category().name(),request.title(),request.body(),request.pinned(),"DRAFT",1,null,now,now),actor.userId());
        finish(actor,"CREATE_ANNOUNCEMENT",null,key,hash,id,1,now);return new Mutation(id,1);
    }
    @Override public Mutation update(Actor actor,UUID id,Update request,Key key) {
        operator(actor);var row=store.find(id,false,true).orElseThrow(()->new Failure(Code.NOT_FOUND));Instant now=store.now();
        byte[] hash=AnnouncementValues.fingerprint(AnnouncementValues.canonical(request));
        var old=replay(actor,"UPDATE_ANNOUNCEMENT",id,key,hash,now);if(old!=null) return new Mutation(id,old.revision());
        writable();if(row.revision()!=request.expectedRevision()||row.revision()==9007199254740991L) throw new Failure(Code.REVISION_CONFLICT,Field.EXPECTED_REVISION);
        var w=request.write();Status previous=Status.valueOf(row.status());
        if(w.status()!=previous && !(previous==Status.DRAFT&&w.status()==Status.PUBLISHED || previous==Status.PUBLISHED&&w.status()==Status.WITHDRAWN || previous==Status.WITHDRAWN&&w.status()==Status.PUBLISHED)) throw new Failure(Code.INVALID_REQUEST);
        Instant published=w.status()==Status.PUBLISHED&&previous!=Status.PUBLISHED?now:row.publishedAt();long revision=row.revision()+1;
        store.update(new AnnouncementStore.Row(id,w.category().name(),w.title(),w.body(),w.pinned(),w.status().name(),revision,published,row.createdAt(),now),actor.userId());
        finish(actor,"UPDATE_ANNOUNCEMENT",id,key,hash,id,revision,now);return new Mutation(id,revision);
    }
    private void operator(Actor actor) {
        if(authority.lockAccounts(List.of(actor.userId())).get(actor.userId())!=OperatorAuthority.AccountState.ACTIVE) throw new AuthSessionException(AuthSessionException.Code.AUTH_ACCOUNT_DISABLED);
        enabled(ops);if(!authority.capabilities(actor.userId()).contains(Capability.ANNOUNCEMENT_MANAGE)) throw new Failure(Code.OPERATOR_FORBIDDEN);
    }
    private AnnouncementStore.Receipt replay(Actor actor,String action,UUID target,Key key,byte[] hash,Instant now) {
        var old=store.receipt(actor.userId(),action,target,key.value());
        if(old.isPresent()&&action.equals("CREATE_ANNOUNCEMENT")) store.find(old.get().announcement(),false,false).orElseThrow(()->new Failure(Code.NOT_FOUND));
        var time=AnnouncementValues.keyTime(key,now,old.isPresent());
        if(time==AnnouncementValues.KeyTime.INVALID) throw new Failure(Code.INVALID_IDEMPOTENCY_KEY,Field.IDEMPOTENCY_KEY);
        if(time==AnnouncementValues.KeyTime.EXPIRED) throw new Failure(Code.IDEMPOTENCY_EXPIRED,Field.IDEMPOTENCY_KEY);
        if(old.isPresent()) {
            if(!MessageDigest.isEqual(hash,old.get().fingerprint())) throw new Failure(Code.IDEMPOTENCY_CONFLICT,Field.IDEMPOTENCY_KEY);
            return old.get();
        }
        return null;
    }
    private void finish(Actor actor,String action,UUID target,Key key,byte[] hash,UUID id,long revision,Instant now) {
        store.receipt(new AnnouncementStore.Receipt(actor.userId(),action,target,key.value(),hash,key.issuedAt(),key.issuedAt().plusSeconds(86400),id,revision));
        store.audit(id,actor.userId(),action,revision,now);
    }
    private void writable() { if(!writes.getAsBoolean()) throw new Failure(Code.WRITE_DISABLED); }
    private static void enabled(BooleanSupplier flag) { if(!flag.getAsBoolean()) throw new Failure(Code.FEATURE_UNAVAILABLE); }
    private static AnnouncementStore.Selection selection(Query q) { return new AnnouncementStore.Selection(q.pageSize()+1,q.anchor()==null?null:q.anchor().pinned(),q.anchor()==null?null:q.anchor().at(),q.anchor()==null?null:q.anchor().id(),q.status()==null?null:q.status().name()); }
    private Summary summary(AnnouncementStore.Row r) { return new Summary(r.id(),Category.valueOf(r.category()),r.title(),r.pinned(),r.publishedAt(),r.updatedAt()); }
    private OperatorAnnouncement operatorRow(AnnouncementStore.Row r) { return new OperatorAnnouncement(r.id(),Category.valueOf(r.category()),r.title(),r.body(),r.pinned(),Status.valueOf(r.status()),r.revision(),r.publishedAt(),r.createdAt(),r.updatedAt()); }
}
