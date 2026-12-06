package com.pinpop.support.application.service;

import static com.pinpop.support.application.port.in.SupportUseCases.*;
import com.pinpop.support.application.port.in.SupportUseCases;
import com.pinpop.support.application.port.in.SupportValues;
import com.pinpop.support.application.port.in.SupportMaintenanceUseCase;
import com.pinpop.support.application.port.out.SupportStore;
import com.pinpop.auth.application.port.in.operator.OperatorAuthority;
import com.pinpop.auth.application.port.in.operator.OperatorAuthority.Capability;
import com.pinpop.auth.application.port.in.session.AuthSessionException;
import java.security.MessageDigest;
import java.security.SecureRandom;
import java.time.Duration;
import java.time.Instant;
import java.time.temporal.ChronoUnit;
import java.util.List;
import java.util.Objects;
import java.util.UUID;
import java.util.function.BooleanSupplier;

/** Ordering here is intentional: subject locks, fresh authority, target lock, then receipt/children. */
public final class SupportService implements SupportUseCases, SupportMaintenanceUseCase {
    private final SupportStore store;
    private final OperatorAuthority authority;
    private final BooleanSupplier serving, writes, ops, opsWrites, delivery;
    private final SecureRandom random = new SecureRandom();
    public SupportService(SupportStore store, OperatorAuthority authority, BooleanSupplier serving, BooleanSupplier writes,
        BooleanSupplier ops, BooleanSupplier opsWrites, BooleanSupplier delivery) {
        this.store=Objects.requireNonNull(store); this.authority=Objects.requireNonNull(authority);
        this.serving=serving; this.writes=writes; this.ops=ops; this.opsWrites=opsWrites; this.delivery=delivery;
    }
    @Override public TicketReceipt create(Actor actor, Create request, Key key) {
        active(actor, null); enabled(serving); Instant now=store.now();
        byte[] hash=SupportValues.fingerprint(SupportValues.canonical(request));
        var old=replay(actor,Action.CREATE_TICKET,null,key,hash,now);
        if(old!=null) return receipt(required(old.ticketId(),actor.userId(),false));
        enabledWrite(writes); if(!store.maintenanceReady(now)) throw new Failure(Code.TEMPORARILY_UNAVAILABLE);
        Instant hour=now.truncatedTo(ChronoUnit.HOURS), day=now.truncatedTo(ChronoUnit.DAYS);
        long hourly=store.acceptedSince(actor.userId(),hour), daily=store.acceptedSince(actor.userId(),day);
        if(hourly>=5 || daily>=20) {
            Instant until=hourly>=5?hour.plus(1,ChronoUnit.HOURS):day.plus(1,ChronoUnit.DAYS);
            if(daily>=20 && day.plus(1,ChronoUnit.DAYS).isAfter(until)) until=day.plus(1,ChronoUnit.DAYS);
            throw new Failure(Code.RATE_LIMITED,null,Math.max(1,(Duration.between(now,until).toMillis()+999)/1000));
        }
        UUID id=UUID.randomUUID(); boolean inserted=false;
        for(int i=0;i<3 && !inserted;i++) inserted=store.insertTicket(id,number(),actor.userId(),request.category().name(),request.title(),request.body(),diagnostics(request.diagnostics()),now);
        if(!inserted) throw new Failure(Code.TEMPORARILY_UNAVAILABLE);
        store.insertOutbox(UUID.randomUUID(),id,now); store.audit(id,actor.userId(),Action.CREATE_TICKET.name(),now);
        save(actor,Action.CREATE_TICKET,null,key,hash,id,201,null,null,null);
        return receipt(required(id,actor.userId(),false));
    }
    @Override public Page<TicketSummary> ownerTickets(Actor actor, Query query) {
        active(actor,null); enabled(serving);
        if(query.category()!=null||query.reviewState()!=null||query.replyState()!=null||query.ticketNumber()!=null) throw new Failure(Code.INVALID_REQUEST);
        var rows=store.tickets(actor.userId(),selection(query));
        return new Page<>(rows.stream().limit(query.pageSize()).map(this::summary).toList(),rows.size()>query.pageSize());
    }
    @Override public TicketDetail ownerTicket(Actor actor,UUID id) { active(actor,null); enabled(serving); return detail(required(id,actor.userId(),false)); }
    @Override public List<String> operatorCapabilities(Actor actor) {
        active(actor,null); enabled(ops); return authority.capabilities(actor.userId()).stream().map(Capability::wire).sorted().toList();
    }
    @Override public Page<OperatorTicketSummary> operatorTickets(Actor actor,Query query) {
        active(actor,null); enabled(ops); capability(actor,false);
        var rows=store.tickets(null,selection(query));
        return new Page<>(rows.stream().limit(query.pageSize()).map(t->new OperatorTicketSummary(summary(t),review(t).state(),DeliveryState.valueOf(t.deliveryState()))).toList(),rows.size()>query.pageSize());
    }
    @Override public OperatorTicketDetail operatorTicket(Actor actor,UUID id) {
        operator(actor,id,false); var t=required(id,null,false);
        return new OperatorTicketDetail(detail(t),review(t),new Delivery(DeliveryState.valueOf(t.deliveryState()),t.attempts(),t.manualAttempts(),
            t.lastFailure()==null?null:DeliveryFailure.valueOf(t.lastFailure()),t.nextAttemptAt(),t.sentAt()),t.replyActor());
    }
    @Override public Reply publishReply(Actor actor,UUID id,ReplyWrite request,Key key) {
        operator(actor,id,true); var t=required(id,null,true); Instant now=store.now(); live(t,now);
        byte[] hash=SupportValues.fingerprint(SupportValues.canonical(request));
        var old=replay(actor,Action.PUBLISH_REPLY,id,key,hash,now);
        if(old!=null) return reply(required(id,null,false));
        enabledWrite(opsWrites); if(t.replyBody()!=null) throw new Failure(Code.REPLY_ALREADY_EXISTS);
        store.insertReply(id,actor.userId(),request.body(),now); store.audit(id,actor.userId(),Action.PUBLISH_REPLY.name(),now);
        save(actor,Action.PUBLISH_REPLY,id,key,hash,id,201,now,null,null); return new Reply(request.body(),now);
    }
    @Override public Acknowledgement acknowledge(Actor actor,UUID id,Key key) {
        operator(actor,id,true); var t=required(id,null,true); Instant now=store.now(); live(t,now);
        byte[] hash=SupportValues.fingerprint(SupportValues.canonicalEmpty());
        var old=replay(actor,Action.ACKNOWLEDGE_TICKET,id,key,hash,now);
        if(old!=null) return new Acknowledgement(id,old.timestamp());
        enabledWrite(opsWrites); Instant at=t.reviewedAt();
        if(at==null) { at=now; store.acknowledge(id,actor.userId(),now); store.audit(id,actor.userId(),Action.ACKNOWLEDGE_TICKET.name(),now); }
        save(actor,Action.ACKNOWLEDGE_TICKET,id,key,hash,id,200,at,null,null); return new Acknowledgement(id,at);
    }
    @Override public NotificationRetry retryNotification(Actor actor,UUID id,Key key) {
        operator(actor,id,true); var t=required(id,null,true); Instant now=store.now(); live(t,now);
        byte[] hash=SupportValues.fingerprint(SupportValues.canonicalEmpty());
        var old=replay(actor,Action.RETRY_NOTIFICATION,id,key,hash,now);
        if(old!=null) return new NotificationRetry(id,old.eventId(),old.attemptNumber(),old.timestamp());
        enabledWrite(opsWrites); if(!delivery.getAsBoolean()) throw new Failure(Code.FEATURE_UNAVAILABLE);
        var outbox=store.lockOutbox(id); now=store.now(); live(t,now);
        if(!outbox.state().equals("FAILED")||outbox.requestedRetries()>=3||outbox.attempts()>=9) throw new Failure(Code.NOTIFICATION_RETRY_NOT_ALLOWED);
        Instant after=outbox.lastAttemptAt()==null?now:outbox.lastAttemptAt().plusSeconds(60);
        if(outbox.cooldownUntil()!=null && outbox.cooldownUntil().isAfter(after)) after=outbox.cooldownUntil();
        if(after.isAfter(now)) throw new Failure(Code.RATE_LIMITED,null,Math.max(1,(Duration.between(now,after).toMillis()+999)/1000));
        int ordinal=outbox.requestedRetries()+1;
        store.enqueueRetry(id,now); store.audit(id,actor.userId(),Action.RETRY_NOTIFICATION.name(),now);
        save(actor,Action.RETRY_NOTIFICATION,id,key,hash,id,202,now,outbox.id(),ordinal);
        return new NotificationRetry(id,outbox.id(),ordinal,now);
    }
    @Override public Sweep sweep() { var s=store.sweep(); return new Sweep(s.tickets(),s.receipts(),s.announcementAudits(),s.capabilityAudits(),s.completedAt()); }
    private void active(Actor actor,UUID owner) {
        var subjects=owner==null?List.of(actor.userId()):List.of(actor.userId(),owner);
        var accounts=authority.lockAccounts(subjects);
        if(accounts.get(actor.userId())!=OperatorAuthority.AccountState.ACTIVE) throw new AuthSessionException(AuthSessionException.Code.AUTH_ACCOUNT_DISABLED);
    }
    private void operator(Actor actor,UUID id,boolean write) {
        var owner=store.owner(id); active(actor,owner.orElse(null)); enabled(ops); capability(actor,write);
    }
    private void capability(Actor actor,boolean write) {
        var caps=authority.capabilities(actor.userId());
        if(!caps.contains(Capability.SUPPORT_MANAGE) && (write||!caps.contains(Capability.SUPPORT_READ))) throw new Failure(Code.OPERATOR_FORBIDDEN);
    }
    private SupportStore.Ticket required(UUID id,UUID owner,boolean lock) {
        var t=store.ticket(id,owner,lock).orElseThrow(()->new Failure(Code.NOT_FOUND)); live(t,store.now()); return t;
    }
    private static void live(SupportStore.Ticket t,Instant now) { if(!t.expiresAt().isAfter(now)) throw new Failure(Code.NOT_FOUND); }
    private SupportStore.Receipt replay(Actor actor,Action action,UUID target,Key key,byte[] hash,Instant now) {
        var old=store.receipt(actor.userId(),action.name(),target,key.value());
        if(old.isPresent()&&action==Action.CREATE_TICKET) required(old.get().ticketId(),actor.userId(),false);
        var time=SupportValues.keyTime(key,now,old.isPresent());
        if(time==SupportValues.KeyTime.INVALID) throw new Failure(Code.INVALID_IDEMPOTENCY_KEY,Field.IDEMPOTENCY_KEY);
        if(time==SupportValues.KeyTime.EXPIRED) throw new Failure(Code.IDEMPOTENCY_EXPIRED,Field.IDEMPOTENCY_KEY);
        if(old.isPresent()) {
            if(!MessageDigest.isEqual(old.get().fingerprint(),hash)) throw new Failure(Code.IDEMPOTENCY_CONFLICT,Field.IDEMPOTENCY_KEY);
            return old.get();
        }
        return null;
    }
    private void save(Actor actor,Action action,UUID target,Key key,byte[] hash,UUID ticket,int status,Instant at,UUID event,Integer attempt) {
        store.receipt(new SupportStore.Receipt(actor.userId(),action.name(),target,key.value(),hash,key.issuedAt(),key.issuedAt().plus(24,ChronoUnit.HOURS),ticket,status,at,event,attempt));
    }
    private static void enabled(BooleanSupplier flag) { if(!flag.getAsBoolean()) throw new Failure(Code.FEATURE_UNAVAILABLE); }
    private static void enabledWrite(BooleanSupplier flag) { if(!flag.getAsBoolean()) throw new Failure(Code.WRITE_DISABLED); }
    private static SupportStore.Selection selection(Query q) { return new SupportStore.Selection(q.pageSize()+1,q.anchor()==null?null:q.anchor().receivedAt(),q.anchor()==null?null:q.anchor().id(),q.category()==null?null:q.category().name(),q.reviewState()==null?null:q.reviewState().name(),q.replyState()==null?null:q.replyState().name(),q.ticketNumber()); }
    private TicketReceipt receipt(SupportStore.Ticket t) { return new TicketReceipt(t.id(),t.number(),t.receivedAt(),t.expiresAt()); }
    private TicketSummary summary(SupportStore.Ticket t) { return new TicketSummary(t.id(),t.number(),t.receivedAt(),t.expiresAt(),Category.valueOf(t.category()),t.title(),t.replyBody()==null?ReplyState.WAITING_FOR_REPLY:ReplyState.REPLIED); }
    private TicketDetail detail(SupportStore.Ticket t) { var d=t.diagnostics(); return new TicketDetail(summary(t),t.body(),d==null?null:new Diagnostics(Platform.valueOf(d.platform()),d.appVersion(),d.buildVersion(),d.osMajor(),Screen.valueOf(d.screen())),t.replyBody()==null?null:reply(t)); }
    private Reply reply(SupportStore.Ticket t) { if(t.replyBody()==null) throw new Failure(Code.TEMPORARILY_UNAVAILABLE); return new Reply(t.replyBody(),t.repliedAt()); }
    private Review review(SupportStore.Ticket t) { return new Review(t.reviewedAt()==null?ReviewState.UNREVIEWED:ReviewState.REVIEWED,t.reviewedAt(),t.reviewedBy()); }
    private static SupportStore.Diagnostics diagnostics(Diagnostics d) { return d==null?null:new SupportStore.Diagnostics(d.platform().name(),d.appVersion(),d.buildVersion(),d.osMajor(),d.screen().name()); }
    private String number() { String alphabet="ABCDEFGHIJKLMNOPQRSTUVWXYZ234567"; var out=new StringBuilder("SUP-"); for(int i=0;i<12;i++) out.append(alphabet.charAt(random.nextInt(32))); return out.toString(); }
}
