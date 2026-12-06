package com.pinpop.placeenrichment.infrastructure.naver;

import java.net.URI;
import java.time.*;
import java.time.temporal.ChronoUnit;
import java.util.*;
import java.util.function.Function;
import com.pinpop.placeenrichment.application.port.out.*;
import com.pinpop.placeenrichment.domain.mapfirst.*;
import com.pinpop.placeenrichment.domain.mapfirst.MapFirstSourceSelection.TargetProfile;
import com.pinpop.placeenrichment.domain.mapfirst.NaverJointEvidence.ParserReason;
import com.pinpop.placeenrichment.domain.persistence.NeutralEnrichmentCall.Outcome;
import static com.pinpop.placeenrichment.domain.mapfirst.NaverPlaceObservation.*;

/** V4 acquisition owns full decoded responses only within its one bounded HTTP reservation. */
final class NaverMinimalObservationAdapter {
    private final NaverPublicHttpTransport transport;private final Clock clock;private final boolean reviews;
    private final Function<TargetProfile,URI> search;private final Function<String,URI> mobile;
    NaverMinimalObservationAdapter(NaverPublicHttpTransport transport,Clock clock,Function<TargetProfile,URI> search,Function<String,URI> mobile){
        this(transport,clock,search,mobile,false);
    }
    NaverMinimalObservationAdapter(NaverPublicHttpTransport transport,Clock clock,Function<TargetProfile,URI> search,Function<String,URI> mobile,boolean reviews){
        this.transport=transport;this.clock=clock;this.search=search;this.mobile=mobile;this.reviews=reviews;
    }
    NaverJointEvidence collect(TargetProfile target,Set<String> allowed,Duration remaining,NeutralEnrichmentCallAccess.Reservation reservation){
        long start=System.nanoTime();var budget=new NaverPublicHttpTransport.Budget(remaining,reservation.splitPermitBudget());
        var captures=new ArrayList<NaverJointPlaceDecoder.Capture>();var raw=new ArrayList<NaverJointEvidence.RawDocument>();
        var reasons=new LinkedHashMap<String,ParserReason>();Failure failure=Failure.NONE,mobileFailure=Failure.NONE;
        Outcome outcome=Outcome.SUCCEEDED;String selectedId=null;boolean transferred=false;
        try{
            try(var response=transport.fetchSearch(search.apply(target),budget,reservation::beforeDispatch)){
                var page=parse(response.html(),target,false,null,allowed,response.page(),captures,raw,reasons);
                failure=page.failure();selectedId=page.id();
            }catch(NaverPublicHttpTransport.Failure failed){permitFailure(reservation,failed);failure=map(failed);outcome=reservation.splitPermitBudget()&&failed.uncertain()?Outcome.UNKNOWN:outcome(failed);reasons.put("naver-search",failed.reason()==NaverPublicHttpTransport.Reason.BLOCKED?ParserReason.ACCESS_BLOCKED:ParserReason.TRANSPORT_FAILURE);}
            if(selectedId!=null){
                try(var response=transport.fetchMobile(mobile.apply(selectedId),selectedId,budget,reservation::beforeDispatch)){
                    mobileFailure=parse(response.html(),target,true,selectedId,allowed,response.page(),captures,raw,reasons).failure();
                }catch(NaverPublicHttpTransport.Failure failed){permitFailure(reservation,failed);mobileFailure=map(failed);outcome=reservation.splitPermitBudget()&&failed.uncertain()?Outcome.UNKNOWN:outcome(failed);reasons.put("naver-mobile",failed.reason()==NaverPublicHttpTransport.Reason.BLOCKED?ParserReason.ACCESS_BLOCKED:ParserReason.TRANSPORT_FAILURE);}
            }
            var documents=captures.stream().map(NaverJointPlaceDecoder.Capture::document)
                .sorted(Comparator.comparingInt(d->d.sourceId().equals("naver-mobile")?0:1)).toList();
            var photos=new ArrayList<NaverPlaceObservation>();
            captures.stream().sorted(Comparator.comparingInt(c->c.document().sourceId().equals("naver-mobile")?0:1))
                .forEach(c->photos.add(copy(c.photos())));
            if(photos.isEmpty())photos.add(NaverPlaceObservation.empty(failure==Failure.NONE?Failure.NOT_FOUND:failure,now()));
            Failure overall=!documents.isEmpty()||!raw.isEmpty()?Failure.NONE:failure==Failure.NONE?Failure.NOT_FOUND:failure;
            if(overall==Failure.ACCESS_BLOCKED)outcome=Outcome.POLICY_REJECTED;
            else if(overall!=Failure.NONE&&outcome==Outcome.SUCCEEDED)outcome=Outcome.INVALID_OUTPUT;
            var result=new NaverJointEvidence(selectedId,documents,photos,overall,mobileFailure,raw,reasons);
            reservation.complete(observation(outcome,start,budget,reservation.splitPermitBudget()));transferred=true;return result;
        }finally{captures.forEach(NaverJointPlaceDecoder.Capture::close);if(!transferred)raw.forEach(NaverJointEvidence.RawDocument::close);}
    }
    private record Page(String id,Failure failure){}
    private Page parse(String html,TargetProfile target,boolean mobile,String expected,Set<String> allowed,URI page,
            List<NaverJointPlaceDecoder.Capture> captures,List<NaverJointEvidence.RawDocument> raw,Map<String,ParserReason> reasons){
        String source=mobile?"naver-mobile":"naver-search",origin=mobile?"https://m.place.naver.com":"https://search.naver.com";
        ParserReason reason=ParserReason.PRIMARY_NOT_FOUND;String id=null;boolean fallback=false;
        if(html==null||html.isBlank()){reasons.put(source,ParserReason.PRIMARY_NOT_FOUND);return new Page(null,Failure.INVALID_RESPONSE);}
        if(NaverJointPlaceDecoder.blocked(html)){reasons.put(source,ParserReason.ACCESS_BLOCKED);return new Page(null,Failure.ACCESS_BLOCKED);}
        try{
            var scan=NaverMinimalState.read(html,mobile);reason=scan.reason();
            if(scan.states().isEmpty())throw new NaverJointPlaceDecoder.Unverified();
            var capture=reviews?NaverJointPlaceDecoder.readReviews(html,target,mobile,expected,allowed,now(),page,scan):NaverJointPlaceDecoder.readMinimal(html,target,mobile,expected,allowed,now(),page,scan);
            captures.add(capture);id=capture.selectedId();
            fallback=scan.incomplete()||capture.incomplete()||!capture.document().omittedFields().isEmpty();
            if(capture.incomplete()||!capture.document().omittedFields().isEmpty())reason=ParserReason.UNSUPPORTED_STRUCTURE;
        }catch(NaverJointPlaceDecoder.UnsupportedStructure unsupported){fallback=true;reason=ParserReason.UNSUPPORTED_STRUCTURE;
        }catch(NaverJointPlaceDecoder.IdentityConflict conflict){
            reasons.put(source,conflict.core?ParserReason.CORE_CONFLICT:ParserReason.ID_CONFLICT);return new Page(null,Failure.IDENTITY_UNVERIFIED);
        }catch(NaverJointPlaceDecoder.Blocked blocked){reasons.put(source,ParserReason.ACCESS_BLOCKED);return new Page(null,Failure.ACCESS_BLOCKED);}
        catch(NaverJointPlaceDecoder.Unverified unverified){fallback=true;if(reason==ParserReason.PROJECTED)reason=ParserReason.IDENTITY_UNCONFIRMED;}
        catch(IllegalArgumentException malformed){fallback=true;reason=ParserReason.UNSUPPORTED_STRUCTURE;}
        catch(RuntimeException parserFailure){fallback=true;reason=ParserReason.PARSER_EXCEPTION;}
        if(fallback){
            if(allowed.contains("htmlDocument"))raw.add(new NaverJointEvidence.RawDocument(source,origin,NaverJointPlaceDecoder.digest(page),now(),html));
            else reason=ParserReason.HTML_NOT_AUTHORIZED;
        }
        reasons.put(source,reason);
        return new Page(id,id!=null||fallback&&allowed.contains("htmlDocument")?Failure.NONE:Failure.NOT_FOUND);
    }
    private Instant now(){return clock.instant().truncatedTo(ChronoUnit.SECONDS);}
    private static NaverPlaceObservation copy(NaverPlaceObservation value){
        return new NaverPlaceObservation(value.layout(),value.parseStatus(),value.failure(),value.unverifiedFields(),value.fields(),value.menuApplicability(),
            value.keywords(),value.photos(),value.observedVariantGroups(),value.observedAt(),value.pageDigest(),value.photoOrigin());
    }
    private static Failure map(NaverPublicHttpTransport.Failure failed){return switch(failed.reason()){
        case BLOCKED -> Failure.ACCESS_BLOCKED;case CONTENT_TYPE,ENCODING,INPUT_LIMIT,INVALID_UTF8,INVALID_TARGET -> Failure.INVALID_RESPONSE;default -> Failure.UNAVAILABLE;};}
    private static void permitFailure(NeutralEnrichmentCallAccess.Reservation reservation,NaverPublicHttpTransport.Failure failed){
        if(reservation.splitPermitBudget()&&failed.reason()==NaverPublicHttpTransport.Reason.PERMIT_WAIT_TIMEOUT)reservation.permitWaitTimedOut();
    }
    private static Outcome outcome(NaverPublicHttpTransport.Failure failed){return switch(failed.reason()){
        case BLOCKED -> Outcome.POLICY_REJECTED;case TIMEOUT -> Outcome.TIMED_OUT;case INPUT_LIMIT -> Outcome.RESPONSE_TOO_LARGE;
        case CONTENT_TYPE,ENCODING,INVALID_UTF8,INVALID_TARGET -> Outcome.INVALID_OUTPUT;default -> Outcome.TRANSPORT_FAILED;};}
    private static NeutralEnrichmentCallAccess.Observation observation(Outcome outcome,long start,NaverPublicHttpTransport.Budget budget,boolean split){
        return new NeutralEnrichmentCallAccess.Observation(outcome,Math.min(240000,Duration.ofNanos(System.nanoTime()-start).toMillis()),outcome==Outcome.UNKNOWN?null:budget.gets()==0?(split?null:Integer.valueOf(0)):Integer.valueOf(1),null,null,null,null,null,budget.gets(),budget.wire(),budget.decoded());
    }
}
