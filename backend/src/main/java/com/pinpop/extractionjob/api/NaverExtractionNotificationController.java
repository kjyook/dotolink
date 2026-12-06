package com.pinpop.extractionjob.api;
import com.pinpop.extraction.application.port.in.SocialSourceContract;
import com.pinpop.extractionjob.application.port.in.*;
import com.pinpop.auth.application.port.in.session.RequestPrincipal;
import jakarta.servlet.http.HttpServletRequest;
import java.time.Clock;
import java.util.*;
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.http.ResponseEntity;
import org.springframework.security.core.Authentication;
import org.springframework.web.bind.annotation.*;

@RestController
@RequestMapping("/api/v3/native-notifications")
public final class NaverExtractionNotificationController {
    private final ObjectProvider<NaverExtractionNotificationUseCase> services;private final Clock clock;
    @org.springframework.beans.factory.annotation.Autowired(required=false)
    private ObjectProvider<ReadExtractionCompletionUseCase> completions;
    private ReadExtractionCompletionUseCase completionReader(){var reader=completions==null?null:completions.getIfAvailable();if(reader==null)throw new com.pinpop.extractionjob.application.port.out.NaverResultAuthority.Unavailable();return reader;}

    public NaverExtractionNotificationController(ObjectProvider<NaverExtractionNotificationUseCase> services,Clock clock){this.services=services;this.clock=clock;}
    private ResponseEntity<byte[]> snapshot(HttpServletRequest request,java.util.function.Supplier<ResponseEntity<byte[]>> read){return ExtractionCompletionHeader.hybrid(request)?completionReader().snapshot(read):read.get();}
    @GetMapping("/extractions") public ResponseEntity<byte[]> list(HttpServletRequest request,Authentication authentication){
        if(ExtractionCompletionHeader.invalid(request)||SourceContractHeader.invalid(request))return problem(ExtractionNotificationUseCase.Reason.REQUEST_INVALID);
        if(ExtractionJobController.sourceContractRequired(request))return ExtractionJobHttpResponses.problem(ExtractionJobProblemCode.PLACE_CONTRACT_REQUIRED,clock);
        var contract = SourceContractHeader.read(request);
        try{return snapshot(request,()->{
        var owner=owner(authentication);var service=services.getIfAvailable();var query=ExtractionJobRequestDecoder.list(request);
        if(owner==null||service==null)return problem(ExtractionNotificationUseCase.Reason.FEATURE_UNAVAILABLE);if(!(query instanceof ExtractionJobRequestDecoder.ListAccepted accepted))return problem(ExtractionNotificationUseCase.Reason.REQUEST_INVALID);
        var value=switch (contract) {
            case SOCIAL_V2 -> service.list(owner, accepted.limit(), accepted.cursor(), contract);
            case TIKTOK_V1 -> service.list(owner, accepted.limit(), accepted.cursor(), true);
            default -> service.list(owner, accepted.limit(), accepted.cursor());
        };if(value.value().failure()!=null)return problem(value.value().failure());
        var fields=new LinkedHashMap<String,Object>();fields.put("items",value.value().items().stream().map(i->item(owner,value.dataEpoch(),i,ExtractionCompletionHeader.hybrid(request),contract)).toList());fields.put("nextCursor",value.value().nextCursor());return SourceContractHeader.echo(request, ExtractionJobHttpResponses.neutralNotifications((ExtractionCompletionHeader.hybrid(request)?"native-extraction-notification-list.v3":"native-extraction-notification-list.v2"),value.dataEpoch(),fields,clock));
        });}catch(ReadExtractionCompletionUseCase.Changed changed){return ExtractionJobHttpResponses.problem(ExtractionJobProblemCode.INTERNAL_RETRYABLE,clock);}
        catch(com.pinpop.extractionjob.application.port.out.NaverResultAuthority.Unavailable | com.pinpop.placeresolution.application.port.in.NeutralPlaceAccessUseCase.Rejected | org.springframework.dao.DataAccessException unavailable){return problem(ExtractionNotificationUseCase.Reason.PLACE_CAPABILITY_UNAVAILABLE);}
    }
    @GetMapping("/extractions/summary") public ResponseEntity<byte[]> summary(HttpServletRequest request,Authentication authentication){
        if(ExtractionCompletionHeader.invalid(request)||SourceContractHeader.invalid(request))return problem(ExtractionNotificationUseCase.Reason.REQUEST_INVALID);
        if(ExtractionJobController.sourceContractRequired(request))return ExtractionJobHttpResponses.problem(ExtractionJobProblemCode.PLACE_CONTRACT_REQUIRED,clock);
        var contract = SourceContractHeader.read(request);
        try{return snapshot(request,()->{
        var owner=owner(authentication);var service=services.getIfAvailable();if(owner==null||service==null)return problem(ExtractionNotificationUseCase.Reason.FEATURE_UNAVAILABLE);if(!ExtractionJobRequestDecoder.item(request))return problem(ExtractionNotificationUseCase.Reason.REQUEST_INVALID);
        var value=switch (contract) {
            case SOCIAL_V2 -> service.summary(owner, contract);
            case TIKTOK_V1 -> service.summary(owner, true);
            default -> service.summary(owner);
        };var s=value.value();if(s.failure()!=null)return problem(s.failure());var fields=new LinkedHashMap<String,Object>();fields.put("processingCount",s.processingCount());fields.put("readyCount",s.readyCount());fields.put("attentionCount",s.attentionCount());fields.put("unreadCount",s.unreadCount());fields.put("highlight",s.highlight()==null?null:item(owner,value.dataEpoch(),s.highlight(),ExtractionCompletionHeader.hybrid(request),contract));if(ExtractionCompletionHeader.hybrid(request)){
            var actionable=switch (contract) {
                case SOCIAL_V2 -> completionReader().actionable(owner, value.dataEpoch(), contract);
                case TIKTOK_V1 -> completionReader().actionable(owner, value.dataEpoch(), true);
                default -> completionReader().actionable(owner, value.dataEpoch());
            };if(actionable.count()>s.unreadCount())throw new ReadExtractionCompletionUseCase.Changed();fields.put("unreadActionRequiredCount",actionable.count());
            fields.put("actionRequiredHighlight",actionable.highlight()==null?null:item(owner,value.dataEpoch(),actionable.highlight(),actionable.completion()));
        }
        return SourceContractHeader.echo(request, ExtractionJobHttpResponses.neutralNotifications(ExtractionCompletionHeader.hybrid(request)?"native-extraction-notification-summary.v3":"native-extraction-notification-summary.v2",value.dataEpoch(),fields,clock));
        });}catch(ReadExtractionCompletionUseCase.Changed changed){return ExtractionJobHttpResponses.problem(ExtractionJobProblemCode.INTERNAL_RETRYABLE,clock);}
        catch(com.pinpop.extractionjob.application.port.out.NaverResultAuthority.Unavailable | com.pinpop.placeresolution.application.port.in.NeutralPlaceAccessUseCase.Rejected | org.springframework.dao.DataAccessException unavailable){return problem(ExtractionNotificationUseCase.Reason.PLACE_CAPABILITY_UNAVAILABLE);}
    }
    @PostMapping("/resolutions") public ResponseEntity<byte[]> resolve(HttpServletRequest request,Authentication authentication){
        if(ExtractionCompletionHeader.invalid(request)||SourceContractHeader.invalid(request))return problem(ExtractionNotificationUseCase.Reason.REQUEST_INVALID);
        if(ExtractionJobController.sourceContractRequired(request))return ExtractionJobHttpResponses.problem(ExtractionJobProblemCode.PLACE_CONTRACT_REQUIRED,clock);
        try{return snapshot(request,()->{
        var owner=owner(authentication);var service=services.getIfAvailable();if(owner==null||service==null)return problem(ExtractionNotificationUseCase.Reason.FEATURE_UNAVAILABLE);String resume=NativeExtractionRequestDecoder.resolution(request);if(resume==null)return ExtractionJobHttpResponses.problem(NativeExtractionRequestDecoder.problem(request),clock);
        var contract = SourceContractHeader.read(request);
        var value=contract.includesYoutube() ? service.resolve(owner,resume,contract) : service.resolve(owner,resume);if(value.value().failure()!=null)return problem(value.value().failure());
        if(ExtractionCompletionHeader.hybrid(request)){
            var completion = contract.includesYoutube()
                    ? completionReader().read(owner, value.dataEpoch(), value.value().jobId(), contract)
                    : completionReader().read(owner, value.dataEpoch(), value.value().jobId());
            return SourceContractHeader.echo(request, ExtractionJobHttpResponses.neutralNotifications("native-notification-resolution.v3",value.dataEpoch(),Map.of("jobId",value.value().jobId(),"completion",ExtractionJobHttpResponses.completion(completion.completion()),"target",completion.pushTarget()),clock));
        }
        return SourceContractHeader.echo(request, ExtractionJobHttpResponses.neutralNotifications("native-notification-resolution.v2",value.dataEpoch(),Map.of("jobId",value.value().jobId()),clock));
        });}catch(ReadExtractionCompletionUseCase.Changed changed){return ExtractionJobHttpResponses.problem(ExtractionJobProblemCode.INTERNAL_RETRYABLE,clock);}
        catch(com.pinpop.extractionjob.application.port.out.NaverResultAuthority.Unavailable | com.pinpop.placeresolution.application.port.in.NeutralPlaceAccessUseCase.Rejected | org.springframework.dao.DataAccessException unavailable){return problem(ExtractionNotificationUseCase.Reason.PLACE_CAPABILITY_UNAVAILABLE);}
    }
    @PutMapping("/extractions/{jobId}/read") public ResponseEntity<byte[]> read(@PathVariable String jobId,HttpServletRequest request,Authentication authentication){
        if(ExtractionCompletionHeader.invalid(request)||SourceContractHeader.invalid(request))return problem(ExtractionNotificationUseCase.Reason.REQUEST_INVALID);
        if(ExtractionJobController.sourceContractRequired(request))return ExtractionJobHttpResponses.problem(ExtractionJobProblemCode.PLACE_CONTRACT_REQUIRED,clock);
        var contract = SourceContractHeader.read(request);
        try{
        var owner=owner(authentication);var service=services.getIfAvailable();if(owner==null||service==null)return problem(ExtractionNotificationUseCase.Reason.FEATURE_UNAVAILABLE);UUID id=ExtractionJobRequestDecoder.pathUuid(jobId);Long revision=NativeExtractionRequestDecoder.readRevision(request);if(id==null)return problem(ExtractionNotificationUseCase.Reason.REQUEST_INVALID);if(revision==null)return ExtractionJobHttpResponses.problem(NativeExtractionRequestDecoder.problem(request),clock);
        var reason=switch (contract) {
            case SOCIAL_V2 -> service.markRead(owner, id, revision, contract);
            case TIKTOK_V1 -> service.markRead(owner, id, revision, true);
            default -> service.markRead(owner, id, revision);
        };return reason==ExtractionNotificationUseCase.Reason.OK?SourceContractHeader.echo(request,ExtractionJobHttpResponses.noContent(clock)):problem(reason);
        }catch(ReadExtractionCompletionUseCase.Changed changed){return ExtractionJobHttpResponses.problem(ExtractionJobProblemCode.INTERNAL_RETRYABLE,clock);}
        catch(com.pinpop.extractionjob.application.port.out.NaverResultAuthority.Unavailable | com.pinpop.placeresolution.application.port.in.NeutralPlaceAccessUseCase.Rejected | org.springframework.dao.DataAccessException unavailable){return problem(ExtractionNotificationUseCase.Reason.PLACE_CAPABILITY_UNAVAILABLE);}
    }
    private ResponseEntity<byte[]> problem(ExtractionNotificationUseCase.Reason reason){return ExtractionJobHttpResponses.problem(switch(reason){case REQUEST_INVALID->ExtractionJobProblemCode.REQUEST_INVALID;case NOT_FOUND->ExtractionJobProblemCode.NOT_FOUND;case EXPIRED->ExtractionJobProblemCode.RESULT_EXPIRED;case PLACE_DATA_EPOCH_EXPIRED->ExtractionJobProblemCode.PLACE_DATA_EPOCH_EXPIRED;case PLACE_CAPABILITY_UNAVAILABLE->ExtractionJobProblemCode.PLACE_CAPABILITY_UNAVAILABLE;case FEATURE_UNAVAILABLE,OK->ExtractionJobProblemCode.FEATURE_UNAVAILABLE;},clock);}
    private static UUID owner(Authentication auth){return auth!=null&&auth.getPrincipal() instanceof RequestPrincipal p?p.userId():null;}
    private Map<String,Object> item(UUID owner,UUID epoch,ExtractionNotificationUseCase.Item i,boolean hybrid,SocialSourceContract contract){
        if(!hybrid)return item(epoch,i);
        var view = switch (contract) {
            case SOCIAL_V2 -> completionReader().read(owner, epoch, i.jobId(), contract);
            case TIKTOK_V1 -> completionReader().read(owner, epoch, i.jobId(), true);
            default -> completionReader().read(owner, epoch, i.jobId());
        };
        if((i.kind()==ExtractionNotificationUseCase.Kind.PROCESSING)!=(view.completion().outcome()==com.pinpop.extractionjob.domain.ExtractionCompletion.Outcome.PENDING)
            || view.completion().outcome()==com.pinpop.extractionjob.domain.ExtractionCompletion.Outcome.AUTO_SAVED&&i.kind()!=ExtractionNotificationUseCase.Kind.READY)
            throw new ReadExtractionCompletionUseCase.Changed();
        return item(owner,epoch,i,view.completion());
    }
    private Map<String,Object> item(UUID owner,UUID epoch,ExtractionNotificationUseCase.Item i,com.pinpop.extractionjob.domain.ExtractionCompletion completion){
        var value=new LinkedHashMap<>(item(epoch,i));value.put("completion",ExtractionJobHttpResponses.completion(completion));return value;
    }
    private static Map<String,Object> item(UUID epoch,ExtractionNotificationUseCase.Item i){return Map.of("jobId",i.jobId(),"notificationRevision",i.notificationRevision(),"kind",i.kind(),"createdAt",i.createdAt(),"occurredAt",i.occurredAt(),"expiresAt",i.expiresAt(),"unread",i.unread(),"profile","NAVER_V1","dataEpoch",epoch);}
}
