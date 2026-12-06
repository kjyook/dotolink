package com.pinpop.recommendation.application.service;

import com.pinpop.recommendation.application.port.in.*;
import com.pinpop.recommendation.application.port.out.*;
import com.pinpop.recommendation.domain.*;
import java.time.*;
import java.util.*;
import static com.pinpop.recommendation.application.port.in.DayRecommendationUseCase.*;
import static com.pinpop.recommendation.application.port.in.PrepareDayRecommendationUseCase.*;
import static com.pinpop.recommendation.application.port.out.DayRecommendationCalls.*;

/** One start snapshot, one interpretation, at most three Local searches, and one final selection. */
public final class RecommendDayService implements PrepareDayRecommendationUseCase {
    private final RecommendationStore store;private final RecommendationTransactions tx;private final DayRecommendationCalls calls;private final Clock clock;
    public RecommendDayService(RecommendationStore store,RecommendationTransactions tx,DayRecommendationCalls calls,Clock clock){this.store=store;this.tx=tx;this.calls=calls;this.clock=clock;}
    public Pending prepare(Request request,Input input){
        var preference=store.preference(request.owner());
        if(request.query().isBlank()&&preference.text().isBlank())throw new RecommendationUseCase.Invalid();
        Instant now=clock.instant();var permissions=input.permissions().permissions().stream().filter(p->p.activeAt(now))
            .map(p->new RecommendationDocument.SourcePermission(p.source(),p.profileId(),p.revision(),p.validUntil())).toList();
        var vectors=new ArrayList<>(store.ready(request.owner(),request.scope()==RecommendationUseCase.Scope.MY_PLACES,"","ALL",now,permissions,input.permissions().sharedSnapshots()));
        if(request.scope()==RecommendationUseCase.Scope.MY_PLACES&&request.external())vectors.addAll(store.ready(request.owner(),false,"","ALL",now,permissions,input.permissions().sharedSnapshots()));
        var frozen=vectors.stream().collect(java.util.stream.Collectors.toMap(RecommendationStore.Frozen::placeId,p->p,(a,b)->a,LinkedHashMap::new));
        return ()->complete(request,input,preference,List.copyOf(frozen.values()));
    }
    private record Place(Basic basic,RecommendationStore.Frozen vector,External external,Context context,boolean documentOnly) {
        Place(Basic basic,RecommendationStore.Frozen vector,External external,Context context){this(basic,vector,external,context,false);}
        String key(){return basic.cardId()!=null?"card:"+basic.cardId():"public:"+basic.publicPlaceId();}
        String description(){if(vector==null)return Objects.requireNonNullElse(basic.providerCategoryRaw(),"");var text=vector.document();int start=text.indexOf(" / ");return start<0?"":text.substring(start+3);}
        String roleText(){return description()+" "+Objects.requireNonNullElse(basic.providerCategoryRaw(),"");}
    }
    private Completed complete(Request request,Input input,RecommendationStore.Preference preference,List<RecommendationStore.Frozen> frozen){
        check(request);
        try(var session=calls.open(request.owner(),input.dataEpoch(),request.deadlineNanos())){
            var interpretation=session.interpret(request.query(),preference.text());check(request);
            String kind=kind(request,interpretation),region=request.region().isBlank()?interpretation.region():request.region();
            boolean allowSeomyeonBranch = "DAY_ITINERARY".equals(kind) && request.external();
            LocalTime start=request.startTime()==null?interpretation.startTime():LocalTime.parse(request.startTime());
            LocalTime end=request.endTime()==null?interpretation.endTime():LocalTime.parse(request.endTime());
            if(start==null)start=LocalTime.of(10,0);if(end==null)end=LocalTime.of(18,0);
            var available=places(input.places(),frozen);var pool=new LinkedHashMap<String,Place>();var required=new LinkedHashMap<String,Place>();var discoveredExternal=new LinkedHashMap<String,Place>();
            var fixed=new HashMap<String,LocalTime>();var issues=new ArrayList<Issue>();var contexts=new LinkedHashMap<UUID,SearchContext>();var searches=new int[]{0};
            for(var confirmed:request.confirmedPlaces()){
                Place found=null;
                if("NAVER".equals(confirmed.source())){
                    var context=request.confirmedSearchContexts().stream().filter(c->c.searchId().equals(confirmed.searchContextId())).findFirst().orElseThrow(RecommendationUseCase.Invalid::new);
                    try{var restored=session.restore(new Confirmation(confirmed.candidateId(),confirmed.identityChoice()==null?null:new IdentityChoice(confirmed.identityChoice().kind(),confirmed.identityChoice().placeId(),confirmed.identityChoice().cardId(),confirmed.identityChoice().expectedRevision())),new Context(context.searchId(),context.selectionProof(),context.expiresAt(),context.dataEpoch()));for(var p:external(restored,contexts)){if(p.external().candidateId().equals(confirmed.candidateId()))found=p;}}
                    catch(RecommendationUseCase.Invalid invalid){throw invalid;}
                    catch(RuntimeException invalid){throw new RecommendationUseCase.Invalid();}
                }else for(var p:available)if("OWNED".equals(confirmed.source())?Objects.equals(p.basic().cardId(),confirmed.cardId()):Objects.equals(p.basic().publicPlaceId(),confirmed.publicPlaceId())){found=p;break;}
                if(found==null){issues.add(issue("REQUIRED_PLACE_MISSING","확정한 장소를 현재 사용할 수 없습니다."));continue;}
                required.put(found.key(),found);pool.put(found.key(),found);
            }
            if(interpretation.requiredPlaces().size()>10){issues.add(issue("PLACE_SELECTION_REQUIRED","필수 장소를 10곳 이하로 줄여주세요."));return finish(session,request,input,kind,"NEEDS_INPUT",pool.values(),null,issues,contexts,Map.of());}
            String dbRegion=region;
            var dbMatches=new LinkedHashMap<Required,List<Place>>();var identified=new ArrayList<>(required.values());
            for(var named:interpretation.requiredPlaces()){
                var matches=required.values().stream().filter(p->DayPlanRules.named(p.basic().name(),named.name())).toList();
                if(matches.isEmpty())matches=available.stream().filter(p->DayPlanRules.named(p.basic().name(),named.name())).filter(p->DayPlanRules.region(p.basic().address(),dbRegion)).toList();
                dbMatches.put(named,matches);if(matches.size()==1)identified.add(matches.getFirst());
            }
            if(region.isBlank())region=identified.stream().map(p->DayPlanRules.regionOf(p.basic().address())).filter(value->!value.isBlank()).findFirst().orElse("");
            String lookupRegion=region;
            for(var named:interpretation.requiredPlaces()){
                var matches=required.values().stream().filter(p->DayPlanRules.named(p.basic().name(),named.name())).toList();
                if(matches.isEmpty())matches=dbMatches.get(named);
                if(matches.isEmpty()&&request.external()&&!region.isBlank())matches=search(session,request,region+" "+named.name(),searches,contexts,discoveredExternal).stream().filter(p->DayPlanRules.named(p.basic().name(),named.name())&&DayPlanRules.region(p.basic().address(),lookupRegion)).toList();
                if(matches.size()==1){var p=matches.getFirst();required.put(p.key(),p);pool.put(p.key(),p);if(named.arrivalTime()!=null){var previous=fixed.putIfAbsent(p.key(),named.arrivalTime());if(previous!=null&&!previous.equals(named.arrivalTime()))addOnce(issues,issue("TIME_ADJUSTMENT_REQUIRED","같은 장소에 서로 다른 방문 시각이 지정됐습니다. 하나의 시각으로 조정해주세요."));}}
                else if(matches.size()>1){matches.forEach(p->pool.put(p.key(),p));issues.add(issue("PLACE_SELECTION_REQUIRED",named.name()+"의 지점을 선택해주세요."));}
                else {issues.add(issue("REQUIRED_PLACE_MISSING",named.name()+"을 찾지 못했습니다."));if(!request.external())scopeIssue(issues);}
            }
            if(region.isBlank())issues.add(issue("REGION_REQUIRED","추천받을 지역을 알려주세요."));
            var mandatory=new ArrayList<>(required.values());
            if(!region.isBlank())for(var p:mandatory)if(!matchesRegion(p,region,allowSeomyeonBranch))addOnce(issues,issue("REGION_REQUIRED","필수 장소가 요청한 지역과 다릅니다. 지역 또는 장소를 조정해주세요."));
            if(required.size()>("PLACE".equals(kind)?5:10))issues.add(issue("PLACE_SELECTION_REQUIRED","필수 장소 수에 맞게 요청 범위를 줄여주세요."));
            for(int i=0;i<mandatory.size();i++)for(int j=0;j<i;j++)if(DayPlanRules.distance(mandatory.get(i).basic().coordinate(),mandatory.get(j).basic().coordinate())>20000)
                addOnce(issues,issue("REGION_REQUIRED","서로 먼 필수 장소가 있습니다. 한 지역의 장소로 조정해주세요."));
            if("DAY_ITINERARY".equals(kind)&&!start.isBefore(end)){issues.add(issue("TIME_ADJUSTMENT_REQUIRED","같은 날 안의 시작·종료 시각을 확인해주세요."));return finish(session,request,input,kind,"NEEDS_INPUT",pool.values(),null,issues,contexts,Map.of());}
            if(needsInput(issues))return finish(session,request,input,kind,"NEEDS_INPUT",pool.values(),null,issues,contexts,Map.of());
            String resolvedRegion=region;
            var ranked=rank(session,request,preference,frozen,interpretation.roles(),available,resolvedRegion);var rankedPlaces=ranked.stream().map(v->available.stream().filter(p->p.vector()!=null&&p.vector().placeId().equals(v.placeId())).findFirst().orElse(null)).filter(Objects::nonNull)
                .filter(p->DayPlanRules.region(p.basic().address(),resolvedRegion)).toList();
            var rolePools=new LinkedHashMap<String,List<Place>>();int roleTotal=0;
            for(var role:interpretation.roles()){
                var candidates=new LinkedHashMap<String,Place>();
                required.values().stream().filter(p->fits(p,role,resolvedRegion,allowSeomyeonBranch)).forEach(p->candidates.put(p.key(),p));
                rankedPlaces.stream().filter(p->fits(p,role,resolvedRegion,false)).limit(5).forEach(p->candidates.put(p.key(),p));
                discoveredExternal.values().stream().filter(p->fits(p,role,resolvedRegion,allowSeomyeonBranch)).forEach(p->candidates.putIfAbsent(p.key(),p));
                if(candidates.isEmpty()){
                    if(!request.external())scopeIssue(issues);
                    else for(var p:search(session,request,region+" "+role.searchQuery(),searches,contexts,discoveredExternal))
                        if(fits(p,role,region,allowSeomyeonBranch))candidates.put(p.key(),p);
                }
                var selected=candidates.values().stream().limit(5).toList();rolePools.put(role.name(),selected);
                if(selected.isEmpty())issues.add(issue("INSUFFICIENT_CANDIDATES",role.name()+" 활동에 맞는 장소가 부족합니다."));
                for(var p:selected)if(roleTotal<20&&!pool.containsKey(p.key())){pool.put(p.key(),p);roleTotal++;}
            }
            if(interpretation.roles().isEmpty())rankedPlaces.stream().limit(20).forEach(p->pool.putIfAbsent(p.key(),p));
            if(needsInput(issues))return finish(session,request,input,kind,"NEEDS_INPUT",pool.values(),null,issues,contexts,Map.of());
            if(pool.isEmpty())return finish(session,request,input,kind,issues.isEmpty()?"EMPTY":"NEEDS_INPUT",pool.values(),null,issues,contexts,Map.of());
            var candidates=pool.values().stream().limit(30).toList();var byId=new LinkedHashMap<String,Place>();
            for(var p:candidates)byId.put("p"+(byId.size()+1),p);
            var reverse=new HashMap<String,String>();byId.forEach((id,p)->reverse.put(p.key(),id));
            var roles=new LinkedHashMap<String,List<String>>();rolePools.forEach((role,ps)->roles.put(role,ps.stream().map(p->reverse.get(p.key())).filter(Objects::nonNull).toList()));
            var fixedTimes=new LinkedHashMap<String,String>();fixed.forEach((key,t)->{if(reverse.containsKey(key))fixedTimes.put(reverse.get(key),DayPlanRules.time(t));});
            var travel=new ArrayList<Travel>();for(var a:byId.entrySet())for(var b:byId.entrySet())if(!a.getKey().equals(b.getKey()))travel.add(new Travel(a.getKey(),b.getKey(),DayPlanRules.travel(a.getValue().basic().coordinate(),b.getValue().basic().coordinate())));
            List<Selection> chosen;boolean failed=false;
            try{
                chosen=session.generate(new Generation(request.query(),preference.text(),kind,region,DayPlanRules.time(start),DayPlanRules.time(end),
                    byId.entrySet().stream().map(e->new ModelCandidate(e.getKey(),e.getValue().basic().name(),e.getValue().basic().address(),e.getValue().basic().category(),clip(e.getValue().description(),500))).toList(),
                    required.keySet().stream().map(reverse::get).toList(),fixedTimes,roles,travel));
                if(chosen.isEmpty()||chosen.size()>("PLACE".equals(kind)?5:10)||chosen.stream().map(Selection::candidateId).distinct().count()!=chosen.size()||chosen.stream().anyMatch(s->!byId.containsKey(s.candidateId())))throw new IllegalArgumentException("invalid model selection");
            }catch(RuntimeException failure){
                check(request);failed=true;chosen=byId.keySet().stream().limit("PLACE".equals(kind)?5:10).map(id->new Selection(id,"요청·선호와 관련된 장소입니다.",null,null)).toList();
                if("DAY_ITINERARY".equals(kind))issues.add(issue("TIME_ADJUSTMENT_REQUIRED","시간표를 완성하지 못했습니다. 확인한 장소를 유지했습니다."));
            }
            var selectedIds=chosen.stream().map(Selection::candidateId).toList();
            if(required.keySet().stream().anyMatch(key->!selectedIds.contains(reverse.get(key))))issues.add(issue("REQUIRED_PLACE_MISSING","요청한 필수 장소가 추천에 모두 포함되지 않았습니다."));
            for(var role:roles.entrySet())if(role.getValue().stream().noneMatch(selectedIds::contains))addOnce(issues,issue("INSUFFICIENT_CANDIDATES",role.getKey()+" 활동이 시간표에 포함되지 않았습니다."));
            var selected=new ArrayList<Item>();var documents=new HashMap<String,UUID>();var stops=new ArrayList<Stop>();int earliest=DayPlanRules.minute(start);boolean valid=!failed;
            for(int i=0;i<chosen.size();i++){
                var s=chosen.get(i);var p=byId.get(s.candidateId());String id=p.external()==null?s.candidateId():p.external().candidateId();
                selected.add(item(id,p,s.reason()));if(p.vector()!=null)documents.put(id,p.vector().placeId());
                if("DAY_ITINERARY".equals(kind)){
                    int moving=i==chosen.size()-1?0:DayPlanRules.travel(p.basic().coordinate(),byId.get(chosen.get(i+1).candidateId()).basic().coordinate());
                    if(s.arrivalTime()==null||s.stayMinutes()==null)valid=false;
                    else{
                        int arrival=DayPlanRules.minute(s.arrivalTime());int leave=arrival+s.stayMinutes();
                        if(arrival<earliest||leave>=1440||leave>DayPlanRules.minute(end)||s.stayMinutes()<1||s.stayMinutes()>1440||moving>1440||fixed.containsKey(p.key())&&!fixed.get(p.key()).equals(s.arrivalTime()))valid=false;
                        earliest=leave+moving;
                    }
                    stops.add(new Stop(id,DayPlanRules.time(s.arrivalTime()),s.stayMinutes(),moving));
                }
            }
            Timetable timetable=null;
            if("DAY_ITINERARY".equals(kind)&&!failed){
                timetable=new Timetable(DayPlanRules.time(start),DayPlanRules.time(end),stops);
                if(!valid)issues.add(issue("TIME_ADJUSTMENT_REQUIRED","방문 시각·체류·이동과 요청한 시간 조건을 조정해주세요."));
                if(stops.stream().anyMatch(stop->stop.travelMinutesToNext()>1440))timetable=null;
            }
            check(request);var permitted=new HashSet<String>();var documentOnly=new HashSet<String>();
            var readable=accessible(request,input,chosen.stream().map(s->byId.get(s.candidateId())).toList());
            for(int i=0;i<selected.size();i++){var item=selected.get(i);var p=byId.get(chosen.get(i).candidateId());
                if(p.vector()!=null&&!readable(p,readable))continue;
                if(p.documentOnly())documentOnly.add(item.candidateId());
                if(p.context()==null||session.accessible(p.context()))permitted.add(item.candidateId());}
            String status=issues.isEmpty()&&("PLACE".equals(kind)||valid)?"READY":"PARTIAL";
            return new Completed(new Result("pinpop-day-recommendation.v1",input.dataEpoch(),status,kind,request.scope(),selected,timetable,issues,List.copyOf(contexts.values())).retain(permitted),documents,documentOnly);
        }
    }
    private List<RecommendationStore.Ranked> rank(Session session,Request request,RecommendationStore.Preference stored,List<RecommendationStore.Frozen> frozen,List<Role> roles,List<Place> places,String region){
        if(frozen.isEmpty())return List.of();
        var inputs=new ArrayList<String>();Vector768 query=null,preference=stored.vector();
        String hash=stored.text().isBlank()?null:RecommendationDocument.preferenceHash(stored.text());
        boolean needs=!stored.text().isBlank()&&(preference==null||!hash.equals(stored.embeddingHash()));
        if(!request.query().isBlank())inputs.add(RecommendationDocument.query(request.query()));if(needs)inputs.add(RecommendationDocument.query(stored.text()));
        if(!inputs.isEmpty()){
            var result=session.embed(inputs);if(result.failure()!=null||result.vectors().size()!=inputs.size())throw new RecommendationUseCase.Unavailable();
            int index=0;if(!request.query().isBlank())query=result.vectors().get(index++);
            if(needs){preference=result.vectors().get(index);var cached=preference;tx.write(()->store.preferenceVector(request.owner(),stored.text(),hash,cached));}
        }
        if(roles.isEmpty()){
            var eligible=places.stream().filter(p->p.vector()!=null&&DayPlanRules.region(p.basic().address(),region)).map(p->p.vector().placeId()).collect(java.util.stream.Collectors.toSet());
            return store.rank(frozen.stream().filter(p->eligible.contains(p.placeId())).toList(),query,preference);
        }
        var ranked=new LinkedHashMap<UUID,RecommendationStore.Ranked>();
        for(var role:roles){
            var eligible=places.stream().filter(p->p.vector()!=null&&fits(p,role,region,false)).map(p->p.vector().placeId()).collect(java.util.stream.Collectors.toSet());
            var subset=frozen.stream().filter(p->eligible.contains(p.placeId())).toList();
            if(!subset.isEmpty())store.rank(subset,query,preference).stream().limit(5).forEach(p->ranked.putIfAbsent(p.placeId(),p));
        }
        return List.copyOf(ranked.values());
    }
    private static List<Place> places(List<Basic> basics,List<RecommendationStore.Frozen> frozen){
        var result=new ArrayList<Place>();for(var b:basics){var vector=frozen.stream().filter(f->b.cardId()!=null&&b.cardId().equals(f.cardId())||b.publicPlaceId()!=null&&b.publicPlaceId().equals(f.publicPlaceId())).findFirst().orElse(null);result.add(new Place(b,vector,null,null));}
        var represented=result.stream().filter(p->p.vector()!=null).map(p->p.vector().placeId()).collect(java.util.stream.Collectors.toSet());
        for(var vector:frozen)if(!represented.contains(vector.placeId()))result.add(new Place(new Basic(vector.cardId(),vector.publicPlaceId(),vector.name(),vector.address(),vector.category(),null,null),vector,null,null,true));
        return result;
    }
    private static List<Place> external(Search search,Map<UUID,SearchContext> contexts){
        if(search.context()!=null)contexts.putIfAbsent(search.context().searchId(),new SearchContext(search.context().searchId(),search.context().selectionProof(),search.context().expiresAt(),search.context().dataEpoch()));
        return search.candidates().stream().map(p->new Place(new Basic(p.cardId(),p.publicPlaceId(),p.name(),p.address(),p.category(),p.providerCategoryRaw(),p.coordinate()==null?null:new Coordinate(p.coordinate().lat(),p.coordinate().lng(),p.coordinate().kind())),null,p,search.context())).toList();
    }
    private static List<Place> search(Session session,Request request,String query,int[] count,Map<UUID,SearchContext> contexts,Map<String,Place> discovered){
        if(count[0]>=3||contexts.size()>=3)return List.of();check(request);count[0]++;
        try{var found=external(session.search(query),contexts);found.forEach(p->discovered.putIfAbsent(p.key(),p));return found;}catch(RecommendationUseCase.Rejected rejected){throw rejected;}catch(RuntimeException failed){check(request);return List.of();}
    }
    private static boolean matchesRegion(Place place, String region, boolean allowSeomyeonBranch) {
        var external = place.external();
        return DayPlanRules.region(place.basic().address(), region)
                || (allowSeomyeonBranch && external != null && DayPlanRules.seomyeonBranch(external.name(), external.address(), region));
    }

    private static boolean fits(Place place, Role role, String region, boolean allowSeomyeonBranch) {
        return matchesRegion(place, region, allowSeomyeonBranch)
                && ("ALL".equals(role.category()) || place.basic().category().equals(role.category()))
                && DayPlanRules.role(role, place.basic().name(), place.roleText(), region);
    }
    private static String kind(Request r,Interpretation i){return "DAY_ITINERARY".equals(r.intent())||"DAY_ITINERARY".equals(i.kind())?"DAY_ITINERARY":"PLACE";}
    private static Issue issue(String code,String message){return new Issue(code,message,List.of());}
    private static void addOnce(List<Issue> issues,Issue issue){if(issues.stream().noneMatch(i->i.code().equals(issue.code())&&i.message().equals(issue.message())))issues.add(issue);}
    private static void scopeIssue(List<Issue> issues){addOnce(issues,issue("SCOPE_CONFIRMATION_REQUIRED","내 장소 밖의 후보를 추가로 찾아도 될까요?"));}
    private static boolean needsInput(List<Issue> issues){return issues.stream().anyMatch(i->Set.of("REGION_REQUIRED","PLACE_SELECTION_REQUIRED","SCOPE_CONFIRMATION_REQUIRED","TIME_ADJUSTMENT_REQUIRED").contains(i.code()));}
    private static Item item(String id,Place p,String reason){return new Item(id,p.external()!=null?"NAVER":p.basic().cardId()!=null?"OWNED":"PUBLIC_DB",p.basic().cardId(),p.basic().publicPlaceId(),p.basic().name(),p.basic().address(),p.basic().category(),p.basic().coordinate(),reason,"UNCONFIRMED",p.external()==null?null:p.external().wire(),p.context()==null?null:p.context().searchId());}
    private Completed finish(Session session,Request r,Input input,String kind,String status,Collection<Place> places,Timetable timetable,List<Issue> issues,Map<UUID,SearchContext> contexts,Map<String,UUID> documents){
        var items=new ArrayList<Item>();var permitted=new HashSet<String>();var used=new HashMap<>(documents);var documentOnly=new HashSet<String>();
        var readable=accessible(r,input,List.copyOf(places));
        for(var p:places){
            if(items.size()>=("PLACE".equals(kind)?5:10))break;
            var item=item(p.external()==null?"p"+(items.size()+1):p.external().candidateId(),p,"확인한 장소 후보입니다.");items.add(item);
            if(p.vector()!=null){used.put(item.candidateId(),p.vector().placeId());if(!readable(p,readable))continue;}
            if(p.documentOnly())documentOnly.add(item.candidateId());
            if(p.context()==null||session.accessible(p.context()))permitted.add(item.candidateId());
        }
        return new Completed(new Result("pinpop-day-recommendation.v1",input.dataEpoch(),status,kind,r.scope(),items,timetable,issues,List.copyOf(contexts.values())).retain(permitted),used,documentOnly);
    }
    private Map<UUID,UUID> accessible(Request r,Input input,List<Place> places){
        var ids=places.stream().filter(p->p.vector()!=null).map(p->p.vector().placeId()).distinct().toList();
        if(ids.isEmpty())return Map.of();
        var now=clock.instant();var permissions=input.permissions().permissions().stream().filter(p->p.activeAt(now))
            .map(p->new RecommendationDocument.SourcePermission(p.source(),p.profileId(),p.revision(),p.validUntil())).toList();
        return tx.read(()->{
            var result=new HashMap<>(store.accessible(r.owner(),r.scope()==RecommendationUseCase.Scope.MY_PLACES,ids,now,permissions,input.permissions().sharedPlaces()));
            if(r.scope()==RecommendationUseCase.Scope.MY_PLACES&&r.external())result.putAll(store.accessible(r.owner(),false,ids,now,permissions,input.permissions().sharedPlaces()));
            return result;
        });
    }
    private boolean readable(Place p,Map<UUID,UUID> accessible){
        return RecommendationDocument.before(clock.instant(),p.vector().permittedUntil())&&accessible.containsKey(p.vector().placeId())
            &&(p.basic().cardId()==null||Objects.equals(p.basic().cardId(),accessible.get(p.vector().placeId())));
    }
    private static String clip(String text,int length){return text.codePointCount(0,text.length())<=length?text:text.substring(0,text.offsetByCodePoints(0,length));}
    private static void check(Request request){if(Thread.currentThread().isInterrupted()||request.deadlineNanos()-System.nanoTime()<=0)throw new RecommendationUseCase.Unavailable();}
}
