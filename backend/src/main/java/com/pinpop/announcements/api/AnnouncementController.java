package com.pinpop.announcements.api;

import static com.pinpop.announcements.application.port.in.AnnouncementUseCases.*;
import com.pinpop.announcements.application.port.in.AnnouncementUseCases;
import com.pinpop.announcements.application.port.in.AnnouncementValues;
import jakarta.servlet.http.HttpServletRequest;
import java.util.ArrayList;
import java.util.Set;
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.PatchMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.RestController;

@RestController
public final class AnnouncementController {
    private final ObjectProvider<AnnouncementUseCases> services;private final AnnouncementHttpContext context;private final AnnouncementWire wire=new AnnouncementWire();
    public AnnouncementController(ObjectProvider<AnnouncementUseCases> services,AnnouncementHttpContext context) { this.services=services;this.context=context; }
    private AnnouncementUseCases service(boolean operator) { if(!context.enabled(operator)) throw new Failure(Code.FEATURE_UNAVAILABLE);var s=services.getIfAvailable();if(s==null) throw new Failure(Code.FEATURE_UNAVAILABLE);return s; }
    @GetMapping("/api/v1/announcements") public ResponseEntity<byte[]> list(HttpServletRequest req) {
        var s=service(false);var q=wire.query(wire.envelope(req,Set.of("pageSize","cursor")),false);var p=s.published(q);
        return wire.response(200,AnnouncementWire.object("items",p.items().stream().map(wire::summary).toList(),"nextCursor",p.hasMore()?wire.next(q,p.items().getLast()):null));
    }
    @GetMapping("/api/v1/announcements/{id}") public ResponseEntity<byte[]> detail(@PathVariable String id,HttpServletRequest req) {
        var s=service(false);wire.envelope(req,Set.of());var r=s.published(AnnouncementValues.id(id));var map=wire.summary(r.summary());map.put("body",r.body());return wire.response(200,map);
    }
    @GetMapping("/api/v1/ops/announcements") public ResponseEntity<byte[]> operatorList(HttpServletRequest req) {
        Actor actor=context.actor();var s=service(true);var q=wire.query(wire.envelope(req,Set.of("pageSize","cursor","status")),true);var p=s.operatorList(actor,q);
        var items=new ArrayList<>(p.items());
        while(!items.isEmpty()) {
            boolean more=p.hasMore()||items.size()<p.items().size();
            var body=AnnouncementWire.object("items",items.stream().map(wire::operator).toList(),"nextCursor",more?wire.next(q,items.getLast()):null);
            var full=AnnouncementWire.object("schemaVersion",1);full.putAll(body);
            if(wire.bytes(full).length<=256*1024) return wire.response(200,body);
            items.removeLast();
        }
        if(!p.items().isEmpty()) throw new Failure(Code.TEMPORARILY_UNAVAILABLE);
        return wire.response(200,AnnouncementWire.object("items",java.util.List.of(),"nextCursor",null));
    }
    @PostMapping("/api/v1/ops/announcements") public ResponseEntity<byte[]> create(HttpServletRequest req) {
        Actor actor=context.actor();var s=service(true);wire.envelope(req,Set.of());var n=wire.body(req,Set.of("schemaVersion","category","title","body","pinned","status"));var r=s.create(actor,wire.write(n,true),wire.key(req));
        return wire.response(201,AnnouncementWire.object("id",r.id().toString(),"revision",r.revision()));
    }
    @PatchMapping("/api/v1/ops/announcements/{id}") public ResponseEntity<byte[]> update(@PathVariable String id,HttpServletRequest req) {
        Actor actor=context.actor();var s=service(true);wire.envelope(req,Set.of());var n=wire.body(req,Set.of("schemaVersion","category","title","body","pinned","status","expectedRevision"));var r=s.update(actor,AnnouncementValues.id(id),wire.update(n),wire.key(req));
        return wire.response(200,AnnouncementWire.object("id",r.id().toString(),"revision",r.revision()));
    }
}
