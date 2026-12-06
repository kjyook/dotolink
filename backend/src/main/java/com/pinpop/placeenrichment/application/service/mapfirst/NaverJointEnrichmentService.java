package com.pinpop.placeenrichment.application.service.mapfirst;

import java.time.Duration;
import java.util.*;
import java.util.function.Supplier;
import com.pinpop.placeenrichment.application.port.out.*;
import com.pinpop.placeenrichment.domain.mapfirst.*;
import com.pinpop.placeenrichment.domain.mapfirst.MapFirstTypes.*;
import com.pinpop.placeenrichment.domain.mapfirst.MapFirstSourceSelection.*;
import com.pinpop.placeenrichment.domain.mapfirst.MapFirstEvidence.*;
import com.pinpop.placeenrichment.domain.persistence.*;
import static com.pinpop.placeenrichment.domain.persistence.EnrichmentSourceProfile.*;
import static com.pinpop.placeenrichment.domain.persistence.NeutralEnrichmentCall.Operation.*;
import static com.pinpop.placeenrichment.domain.persistence.NeutralEnrichmentResult.*;

/** V3 orchestration. Single Naver joint call; only absent usable fields enter Search10. */
public final class NaverJointEnrichmentService {
    private static final Set<String> WEB_FIELDS=Set.of("name","address","category","menus","prices","parking","businessHours","keywords","introduction");
    private final DirectPlaceEvidencePort direct; private final NeutralWebSourcePort web;
    private final NaverJointModelPort model; private final NeutralEnrichmentModelPort optional;
    private final NeutralEnrichmentCallAccess access;
    public NaverJointEnrichmentService(DirectPlaceEvidencePort direct,NeutralWebSourcePort web,NaverJointModelPort model,
            NeutralEnrichmentModelPort optional,NeutralEnrichmentCallAccess access) {
        this.direct=Objects.requireNonNull(direct);this.web=Objects.requireNonNull(web);this.model=Objects.requireNonNull(model);
        this.optional=Objects.requireNonNull(optional);this.access=Objects.requireNonNull(access);
    }
    public NeutralEnrichmentExecutionPort.Run enrich(TargetProfile target) {
        var state=new NaverJointPracticalCompletion();NaverJointEvidence observed=null;
        NeutralWebSourcePort.Bundle searched=null,acquired=null;Reason failure=null;int selectedCount=0;
        var pages=new ArrayList<NaverDirectImageCandidates.Page>();var accepted=new ArrayList<NaverDirectImageCandidates.AcceptedPage>();
        try {
            access.check();var naver=access.profile(Source.NAVER_PUBLIC_HTML).orElse(null);
            var query=new NeutralEnrichmentDispatch(NAVER_DIRECT_HTTP,Map.of(Source.NAVER_PUBLIC_HTML,Set.of("name","address")),Set.of("name","address"),Set.of(),Set.of());
            if(!authorized(query)||!access.inputPermitsQuery(Set.of("name",NaverDirectIdentity.queryAddressField(target.target()))))
                return new NeutralEnrichmentExecutionPort.Run(NeutralEnrichmentResult.empty(Status.SKIPPED,Reason.CAPABILITY_EXPIRED,null),NaverDirectImageCandidates.empty());
            if(access.available(NAVER_DIRECT_HTTP))try(var reservation=access.reserve(query)) {
                reservation.preparePermit();observed=direct.collect(target,Set.copyOf(naver.fieldAllowlist()),access.remaining(reservation.splitPermitBudget()?Duration.ofSeconds(240):Duration.ofSeconds(15)),reservation);
            } else failure=access.unavailableReason(NAVER_DIRECT_HTTP);
            access.check();naver=access.profile(Source.NAVER_PUBLIC_HTML).orElse(null);
            if(observed!=null&&observed.usable()) {
                try {
                    var materials=Map.of(Source.NAVER_PUBLIC_HTML,observed.materialFields());
                    boolean keywords=naver!=null&&naver.permitsDerived("keywords",access.now());
                    var request=modelRequest(MODEL_MAP,materials,keywords,NeutralEnrichmentDispatch.Purpose.JOINT_NAVER,target);
                    Set<Field> fields=allowedFields(naver,state.missing());
                    if(!fields.isEmpty()) {
                        var input=new NaverJointModelPort.NaverInput(modelTarget(target),observed.documents(),fields,keywords,introductionAllowed(naver));
                        var output=invoke(request,()->model.prepareNaver(input));
                        state.naver(output,observed,naver,access.now(),keywords);
                    }
                } catch(NeutralEnrichmentCallAccess.Stopped stopped) { if(stopped.hardStop())throw stopped;warn(state,stopped);failure=stopped.reason(); }
                catch(MapFirstProviderFailure|NeutralEnrichmentModelPort.OutputLimit|IllegalArgumentException rejected) {state.warning(WarningCode.STAGE_FAILURE,null);failure=Reason.SOURCE_INCOMPLETE;}
            } else if(observed!=null) failure=switch(observed.failure()) {
                case IDENTITY_UNVERIFIED -> Reason.IDENTITY_UNVERIFIED; case ACCESS_BLOCKED -> Reason.ACCESS_BLOCKED;
                case INVALID_RESPONSE,NOT_FOUND -> Reason.SOURCE_INCOMPLETE;default -> Reason.PROVIDER_UNAVAILABLE;
            };
            if(observed!=null) {
                access.observer().acquisition(observed.photos().layout(),observed.photos().parseStatus(),observed.failure(),state.missing());
                if(!imageRights(naver))observed.discardPhotos();
            }
            if(!state.missing().isEmpty()) {
                var materials=queryMaterials(state,observed);
                var searchRequest=new NeutralEnrichmentDispatch(TAVILY_SEARCH,materials,Set.of("name","address","missingFields"),Set.of(),Set.of());
                if(authorized(searchRequest)&&access.available(TAVILY_SEARCH)) {
                    try {
                        searched=web.search(target,state.missing(),searchRequest);pages.addAll(searched.pages());
                        if(searched.search().downstreamAllowed()) {
                            var selected=new MapFirstSourceSelection.SourceSelector().selectForMissing(target,searched.search().sources(),state.missing()).selected();selectedCount=selected.size();
                            if(!selected.isEmpty()) {
                                var sources=selected.stream().map(MapFirstEvidenceSet::snippet).toList();var stamps=searched.stamps();
                                var extractRequest=new NeutralEnrichmentDispatch(TAVILY_EXTRACT_BASIC,materials,Set.of("selectedUrls"),Set.of(),Set.of());
                                if(authorized(extractRequest)&&access.available(TAVILY_EXTRACT_BASIC)) {
                                    try {acquired=web.acquire(target,selected,extractRequest);sources=acquired.sources();stamps=acquired.stamps();pages.addAll(acquired.pages());}
                                    catch(NeutralEnrichmentCallAccess.Stopped stopped){if(stopped.hardStop())throw stopped;warn(state,stopped);}
                                }
                                sources=sources.stream().flatMap(source->NaverJointSourceSelection.usable(source).stream()).toList();
                                var photoEvidence=MapFirstEvidenceSet.webOnly(target,sources);
                                if(imageRights(access.profile(Source.TAVILY_WEB).orElse(null)))for(var source:sources)if(photoEvidence.targetEligible(source))
                                    accepted.add(new NaverDirectImageCandidates.AcceptedPage(source.source().document().url(),source.source().document().providerOrder()));
                                supplement(target,state,sources,stamps);
                            }
                        }
                    } catch(NeutralEnrichmentCallAccess.Stopped stopped){if(stopped.hardStop())throw stopped;warn(state,stopped);failure=stopped.reason();}
                    catch(MapFirstProviderFailure|IllegalArgumentException rejected){state.warning(WarningCode.STAGE_FAILURE,null);failure=Reason.SOURCE_INCOMPLETE;}
                } else state.warning(WarningCode.SUPPLEMENT_SKIPPED,null);
            }
            optionalDescription(state);
            access.check();var photos=NaverDirectImageCandidates.selectJoint(observed==null?List.of():observed.photoSources(),accepted,pages,access.scopedPhotoRecovery());
            access.observer().selection(searched==null?0:searched.search().sources().size(),selectedCount,
                (int)photos.candidates().stream().filter(c->c.source()==NaverDirectImageCandidates.Source.NAVER).count(),
                (int)photos.candidates().stream().filter(c->c.source()==NaverDirectImageCandidates.Source.TAVILY).count(),photos.metadataExcludedCount());
            access.observer().imageExclusions(photos.exclusionCounts());
            access.observer().jointRejections(state.rejections());
            return new NeutralEnrichmentExecutionPort.Run(state.finish(access.now(),failure),photos,state.descriptionFields());
        } catch(NeutralEnrichmentCallAccess.Stopped stopped) {
            if(stopped.hardStop())return new NeutralEnrichmentExecutionPort.Run(NeutralEnrichmentResult.empty(Status.SKIPPED,stopped.reason(),null),NaverDirectImageCandidates.empty());
            warn(state,stopped);return new NeutralEnrichmentExecutionPort.Run(state.finish(access.now(),stopped.reason()),NaverDirectImageCandidates.empty(),state.descriptionFields());
        } finally {if(observed!=null)observed.close();if(acquired!=null)acquired.close();if(searched!=null)searched.close();pages.forEach(NaverDirectImageCandidates.Page::close);web.close();}
    }
    private void supplement(TargetProfile target,NaverJointPracticalCompletion state,List<SourceAcquisition> sources,Map<String,NeutralWebSourcePort.Stamp> stamps) {
        if(sources.isEmpty())return;
        var documents=new LinkedHashMap<String,SourceDocument>();
        for(var source:sources) {
            var layer=source.evidence().layers().getFirst();var original=source.source().document();
            documents.put(original.sourceId(),new SourceDocument(original.sourceId(),original.url(),stripUrls(layer.title()),stripUrls(layer.text()),
                layer.publishedDate(),original.providerOrder(),original.relevanceScore()));
        }
        var tavily=access.profile(Source.TAVILY_WEB).orElse(null);var material=new EnumMap<Source,Set<String>>(Source.class);
        var fields=new HashSet<String>(WEB_FIELDS);if(tavily!=null)fields.retainAll(tavily.fieldAllowlist());material.put(Source.TAVILY_WEB,Set.copyOf(fields));
        List<NaverJointModelOutput.MenuContext> menus=List.of();
        if(state.missing().contains(Field.PRICE)&&!state.menus().isEmpty()) {
            var naver=access.profile(Source.NAVER_PUBLIC_HTML).orElse(null);
            if(naver!=null&&naver.permits(Capability.MODEL_INPUT,Set.of("menus"),access.now())&&naver.capabilities().contains(Capability.COMBINE_SOURCES)
                    &&tavily!=null&&tavily.capabilities().contains(Capability.COMBINE_SOURCES)) {
                menus=state.menus();material.put(Source.NAVER_PUBLIC_HTML,Set.of("menus"));
            }
        }
        boolean keywords=material.keySet().stream().allMatch(source->access.profile(source).map(p->p.permitsDerived("keywords",access.now())).orElse(false));
        var request=modelRequest(MODEL_WEB,material,keywords,NeutralEnrichmentDispatch.Purpose.JOINT_WEB,target);
        var missing=allowedFields(tavily,state.missing());if(missing.isEmpty())return;
        var input=new NaverJointModelPort.WebInput(modelTarget(target),documents.values().stream().map(d->new NeutralEnrichmentModelPort.Document(d.sourceId(),d.title(),d.text())).toList(),missing,menus,keywords,introductionAllowed(tavily),"PRIMARY");
        var converted=new LinkedHashMap<String,NeutralWebProjection.SourceStamp>();stamps.forEach((id,s)->converted.put(id,new NeutralWebProjection.SourceStamp(s.method(),s.origin(),s.pageDigest(),s.observedAt(),s.publishedAt())));
        try {applyWeb(state,invoke(request,()->model.prepareWeb(input)),documents,converted,target,tavily,keywords);}
        catch(NeutralEnrichmentModelPort.OutputLimit limited) {
            var groups=List.of(Set.of(Field.MENU,Field.PRICE),Set.of(Field.PARKING,Field.BUSINESS_HOURS));
            var names=List.of("MENU_PRICES","PARKING_HOURS");
            for(int i=0;i<groups.size();i++) {
                var requested=EnumSet.copyOf(groups.get(i));requested.retainAll(state.missing());requested.retainAll(missing);if(requested.isEmpty())continue;
                var group=new NaverJointModelPort.WebInput(input.target(),input.documents(),requested,input.menus(),false,input.introductionAllowed(),names.get(i));
                try {applyWeb(state,invoke(request,()->model.prepareWeb(group)),documents,converted,target,tavily,false);}
                catch(NeutralEnrichmentCallAccess.Stopped stopped){if(stopped.hardStop())throw stopped;warn(state,stopped);break;}
                catch(MapFirstProviderFailure|NeutralEnrichmentModelPort.OutputLimit|IllegalArgumentException rejected){state.warning(WarningCode.STAGE_FAILURE,null);}
            }
        }
    }
    private void applyWeb(NaverJointPracticalCompletion state,NaverJointModelOutput output,Map<String,SourceDocument> documents,
            Map<String,NeutralWebProjection.SourceStamp> stamps,TargetProfile target,EnrichmentSourceAuthority profile,boolean keywords) {
        var counts=new EnumMap<NaverJointModelOutput.Relation,Integer>(NaverJointModelOutput.Relation.class);
        output.sources().forEach(source->counts.merge(source.relation(),1,Integer::sum));access.observer().sourceRelations(counts);
        state.web(output,documents,stamps,NaverDirectIdentity.queryAddress(target.target()),profile,access.now(),keywords);
    }
    private void optionalDescription(NaverJointPracticalCompletion state) {
        if(state.facts().isEmpty())return;
        var material=NaverJointDescription.select(state,profiles(),access.now());if(material.items().isEmpty())return;
        var request=new NeutralEnrichmentDispatch(MODEL_DESCRIPTION,material.fields(),Set.of(),Set.of(),Set.of("description"),NeutralEnrichmentDispatch.Purpose.JOINT_DESCRIPTION);
        try {
            var sentences=invoke(request,()->model.prepareDescription(material));
            var description=NaverJointDescription.renderWithFields(sentences,material);
            if(description!=null)state.description(description,material);else if(!sentences.isEmpty())state.warning(WarningCode.OPTIONAL_MODEL_FAILED,null);
        } catch(NeutralEnrichmentCallAccess.Stopped stopped){if(stopped.hardStop())throw stopped;state.warning(WarningCode.OPTIONAL_MODEL_FAILED,null);}
        catch(MapFirstProviderFailure|NeutralEnrichmentModelPort.OutputLimit|IllegalArgumentException rejected){state.warning(WarningCode.OPTIONAL_MODEL_FAILED,null);}
    }
    private boolean introductionAllowed(EnrichmentSourceAuthority profile) {
        return profile!=null&&profile.permits(Capability.MODEL_INPUT,Set.of("introduction"),access.now())&&profile.permitsDerived("description",access.now());
    }
    private NeutralEnrichmentDispatch modelRequest(NeutralEnrichmentCall.Operation operation,Map<Source,Set<String>> material,boolean keywords,
            NeutralEnrichmentDispatch.Purpose purpose,TargetProfile target) {
        var fields=new HashSet<>(Set.of("name","address"));if(target.target().category()!=null&&access.inputPermitsModel(Set.of("category")))fields.add("category");
        return new NeutralEnrichmentDispatch(operation,material,Set.of(),fields,keywords?Set.of("keywords"):Set.of(),purpose);
    }
    private NaverJointModelPort.TargetInput modelTarget(TargetProfile target) {
        if(!access.inputPermitsModel(Set.of("name",NaverDirectIdentity.queryAddressField(target.target()))))
            throw new NeutralEnrichmentCallAccess.Stopped(Reason.CAPABILITY_EXPIRED,false);
        return new NaverJointModelPort.TargetInput(target.target().name(),NaverDirectIdentity.queryAddress(target.target()),
            target.target().category()!=null&&access.inputPermitsModel(Set.of("category"))?target.target().category():null,target.branchName());
    }
    private Map<Source,Set<String>> queryMaterials(NaverJointPracticalCompletion state,NaverJointEvidence observed) {
        var material=new EnumMap<Source,Set<String>>(Source.class);material.put(Source.TAVILY_WEB,state.missing().stream().map(NeutralPracticalCompletion::fieldName).collect(java.util.stream.Collectors.toSet()));
        if(observed!=null&&observed.usable()&&(!state.facts().isEmpty()||!observed.photos().photos().isEmpty()||state.fields().get(Field.MENU).applicability()==Applicability.NOT_APPLICABLE)) {
            var fields=new HashSet<>(observed.materialFields());if(!observed.photos().photos().isEmpty())fields.add("photoCandidates");material.put(Source.NAVER_PUBLIC_HTML,Set.copyOf(fields));
        }
        return material;
    }
    private <T>T invoke(NeutralEnrichmentDispatch request,Supplier<NeutralEnrichmentModelPort.Prepared<T>> preparation) {
        access.check();if(!authorized(request)||!inputModelRights(request))throw new NeutralEnrichmentCallAccess.Stopped(Reason.CAPABILITY_EXPIRED,false);
        if(!access.available(request.operation()))throw new NeutralEnrichmentCallAccess.Stopped(access.unavailableReason(request.operation()),false);
        var prepared=preparation.get();if(prepared.requestBytes()<=0||prepared.requestBytes()>MapFirstTypes.REQUEST_BYTE_CAP)throw new MapFirstProviderFailure(MapFirstProviderFailure.Reason.INPUT_LIMIT,false,false);
        try(var reservation=access.reserve(request)){reservation.preparePermit();var result=prepared.invoke(reservation);access.check();return result;}
    }
    private boolean inputModelRights(NeutralEnrichmentDispatch request) {
        var fields=new HashSet<>(request.inputModelFields());if(fields.remove("address")) {
            // The caller's TargetInput always contains one selected address; authority maps the same field at dispatch.
            return access.inputPermitsModel(fields)&& (access.inputPermitsModel(Set.of("roadAddress"))||access.inputPermitsModel(Set.of("lotAddress")));
        }
        return fields.isEmpty()||access.inputPermitsModel(fields);
    }
    private Set<Field> allowedFields(EnrichmentSourceAuthority profile,Set<Field> requested) {
        return requested.stream().filter(field->NeutralPracticalCompletion.permitsFact(profile,field,access.now())).collect(java.util.stream.Collectors.toUnmodifiableSet());
    }
    private boolean authorized(NeutralEnrichmentDispatch request){return request.permits(profiles(),access.now());}
    private Map<Source,EnrichmentSourceAuthority> profiles(){var profiles=new EnumMap<Source,EnrichmentSourceAuthority>(Source.class);for(var source:Source.values())access.profile(source).ifPresent(p->profiles.put(source,p));return profiles;}
    private boolean imageRights(EnrichmentSourceAuthority profile){return profile!=null&&profile.permits(Capability.FETCH_IMAGE,Set.of("photoCandidates"),access.now())&&profile.permits(Capability.PERSIST_IMAGE,Set.of("photoCandidates"),access.now())&&profile.capabilities().contains(Capability.DISPLAY_PROJECTION);}
    private static String stripUrls(String value){return value.replaceAll("(?i)https?://[^\\s<>]+","");}
    private static void warn(NaverJointPracticalCompletion state,NeutralEnrichmentCallAccess.Stopped stopped){state.warning(stopped.reason()==Reason.BUDGET_EXHAUSTED?WarningCode.BUDGET_EXHAUSTED:WarningCode.SUPPLEMENT_SKIPPED,null);}
}
