package com.pinpop.support.api;

import static com.pinpop.support.application.port.in.SupportUseCases.*;
import com.pinpop.support.application.port.in.SupportUseCases;
import com.pinpop.support.application.port.in.SupportValues;
import jakarta.servlet.http.HttpServletRequest;
import java.util.Set;
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RestController;

@RestController
public final class SupportController {
    private final ObjectProvider<SupportUseCases> services;private final SupportHttpContext context;private final SupportWire wire=new SupportWire();
    public SupportController(ObjectProvider<SupportUseCases> services,SupportHttpContext context) { this.services=services;this.context=context; }
    private SupportUseCases service(boolean operator) { if(!context.enabled(operator)) throw new Failure(Code.FEATURE_UNAVAILABLE);var s=services.getIfAvailable();if(s==null) throw new Failure(Code.FEATURE_UNAVAILABLE);return s; }
    @PostMapping("/api/v1/support/tickets") public ResponseEntity<byte[]> create(HttpServletRequest req) {
        Actor actor=context.actor();var s=service(false);wire.envelope(req,Set.of());var body=wire.body(req,Set.of("schemaVersion","category","title","body","diagnostics"));
        return wire.response(201,wire.receipt(s.create(actor,wire.create(body),wire.key(req))));
    }
    @GetMapping("/api/v1/support/tickets") public ResponseEntity<byte[]> tickets(HttpServletRequest req) {
        Actor actor=context.actor();var s=service(false);var q=wire.query(wire.envelope(req,Set.of("pageSize","cursor")),false);var p=s.ownerTickets(actor,q);
        return wire.response(200,SupportWire.object("items",p.items().stream().map(wire::summary).toList(),"nextCursor",p.hasMore()?wire.next(q,p.items().getLast(),false):null));
    }
    @GetMapping("/api/v1/support/tickets/{id}") public ResponseEntity<byte[]> ticket(@PathVariable String id,HttpServletRequest req) {
        Actor actor=context.actor();var s=service(false);wire.envelope(req,Set.of());return wire.response(200,wire.detail(s.ownerTicket(actor,SupportValues.id(id))));
    }
    @GetMapping("/api/v1/ops/capabilities") public ResponseEntity<byte[]> capabilities(HttpServletRequest req) {
        Actor actor=context.actor();var s=service(true);wire.envelope(req,Set.of());return wire.response(200,SupportWire.object("capabilities",s.operatorCapabilities(actor)));
    }
    @GetMapping("/api/v1/ops/support/tickets") public ResponseEntity<byte[]> operatorTickets(HttpServletRequest req) {
        Actor actor=context.actor();var s=service(true);var q=wire.query(wire.envelope(req,Set.of("pageSize","cursor","category","reviewState","replyState","ticketNumber")),true);var p=s.operatorTickets(actor,q);
        return wire.response(200,SupportWire.object("items",p.items().stream().map(wire::operatorSummary).toList(),"nextCursor",p.hasMore()?wire.next(q,p.items().getLast().summary(),true):null));
    }
    @GetMapping("/api/v1/ops/support/tickets/{id}") public ResponseEntity<byte[]> operatorTicket(@PathVariable String id,HttpServletRequest req) {
        Actor actor=context.actor();var s=service(true);wire.envelope(req,Set.of());return wire.response(200,wire.operatorDetail(s.operatorTicket(actor,SupportValues.id(id))));
    }
    @PostMapping("/api/v1/ops/support/tickets/{id}/reply") public ResponseEntity<byte[]> reply(@PathVariable String id,HttpServletRequest req) {
        Actor actor=context.actor();var s=service(true);wire.envelope(req,Set.of());var body=wire.body(req,Set.of("schemaVersion","body"));
        return wire.response(201,wire.reply(s.publishReply(actor,SupportValues.id(id),new ReplyWrite(wire.text(body,"body",Field.BODY)),wire.key(req))));
    }
    @PostMapping("/api/v1/ops/support/tickets/{id}/acknowledgement") public ResponseEntity<byte[]> acknowledge(@PathVariable String id,HttpServletRequest req) {
        Actor actor=context.actor();var s=service(true);wire.envelope(req,Set.of());wire.body(req,Set.of("schemaVersion"));var r=s.acknowledge(actor,SupportValues.id(id),wire.key(req));
        return wire.response(200,SupportWire.object("ticketId",r.ticketId().toString(),"reviewedAt",SupportWire.time(r.reviewedAt())));
    }
    @PostMapping("/api/v1/ops/support/tickets/{id}/notification-retries") public ResponseEntity<byte[]> retry(@PathVariable String id,HttpServletRequest req) {
        Actor actor=context.actor();var s=service(true);wire.envelope(req,Set.of());wire.body(req,Set.of("schemaVersion"));var r=s.retryNotification(actor,SupportValues.id(id),wire.key(req));
        return wire.response(202,SupportWire.object("ticketId",r.ticketId().toString(),"eventId",r.eventId().toString(),"attemptNumber",r.attemptNumber(),"requestedAt",SupportWire.time(r.requestedAt())));
    }
}
