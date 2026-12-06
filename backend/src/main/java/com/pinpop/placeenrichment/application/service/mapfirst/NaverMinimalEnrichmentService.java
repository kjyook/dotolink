package com.pinpop.placeenrichment.application.service.mapfirst;

import java.time.Duration;
import java.util.*;
import java.util.function.Supplier;
import com.pinpop.placeenrichment.application.port.out.*;
import com.pinpop.placeenrichment.application.port.out.NeutralEnrichmentExecutionPort.Progress;
import com.pinpop.placeenrichment.application.port.out.NeutralEnrichmentExecutionPort.TextStage;
import com.pinpop.placeenrichment.domain.mapfirst.*;
import com.pinpop.placeenrichment.domain.mapfirst.MapFirstTypes.*;
import com.pinpop.placeenrichment.domain.mapfirst.MapFirstSourceSelection.*;
import com.pinpop.placeenrichment.domain.mapfirst.MapFirstEvidence.*;
import com.pinpop.placeenrichment.domain.persistence.*;
import static com.pinpop.placeenrichment.domain.persistence.EnrichmentSourceProfile.*;
import static com.pinpop.placeenrichment.domain.persistence.NeutralEnrichmentCall.Operation.*;
import static com.pinpop.placeenrichment.domain.persistence.NeutralEnrichmentResult.*;

/** V4 orchestration. Single Naver joint call; only absent usable fields enter Search10. */
public final class NaverMinimalEnrichmentService {
    private static final Set<String> WEB_FIELDS=Set.of("name","address","category","menus","prices","parking","businessHours","keywords","introduction");
    private final DirectPlaceEvidencePort direct; private final NeutralWebSourcePort web;
    private final NaverMinimalModelPort model;
    private final NeutralEnrichmentCallAccess access;private final NaverParserVersion version;
    public NaverMinimalEnrichmentService(DirectPlaceEvidencePort direct,NeutralWebSourcePort web,NaverMinimalModelPort model,
            NeutralEnrichmentCallAccess access) {
        this(direct,web,model,access,NaverParserVersion.V4);
    }
    public NaverMinimalEnrichmentService(DirectPlaceEvidencePort direct,NeutralWebSourcePort web,NaverMinimalModelPort model,
            NeutralEnrichmentCallAccess access,NaverParserVersion version){
        if(!version.minimal())throw new IllegalArgumentException("minimal execution version");
        this.direct=Objects.requireNonNull(direct);this.web=Objects.requireNonNull(web);this.model=Objects.requireNonNull(model);
        this.access=Objects.requireNonNull(access);this.version=version;
    }
    public NeutralEnrichmentExecutionPort.Run enrich(TargetProfile target) {
        return enrich(target, null);
    }

    public NeutralEnrichmentExecutionPort.Run enrich(TargetProfile target, Progress progress) {
        var state=new NaverJointPracticalCompletion(version.reviewSummaries());NaverJointEvidence observed=null;
        NeutralWebSourcePort.Bundle searched=null,acquired=null;Reason failure=null;int selectedCount=0;
        List<NaverPlaceObservation> recovered=null;NaverDirectImageCandidates.Selection frozen=null;
        List<NaverPlaceObservation> confirmedPhotos = List.of();
        var related=new HashSet<String>();var blocked=new HashSet<String>();
        var pages=new ArrayList<NaverDirectImageCandidates.Page>();var accepted=new ArrayList<NaverDirectImageCandidates.AcceptedPage>();
        try {
            access.check();var naver=access.profile(Source.NAVER_PUBLIC_HTML).orElse(null);
            var query=new NeutralEnrichmentDispatch(NAVER_DIRECT_HTTP,Map.of(Source.NAVER_PUBLIC_HTML,Set.of("name","address")),Set.of("name","address"),Set.of(),Set.of());
            if(!authorized(query)||!access.inputPermitsQuery(Set.of("name",NaverDirectIdentity.queryAddressField(target.target()))))
                return new NeutralEnrichmentExecutionPort.Run(NeutralEnrichmentResult.empty(Status.SKIPPED,Reason.CAPABILITY_EXPIRED,null),NaverDirectImageCandidates.empty());
            if(access.available(NAVER_DIRECT_HTTP))try(var reservation=access.reserve(query)) {
                reservation.preparePermit();var allowed=new HashSet<>(naver.fieldAllowlist());
                if(version.reviewSummaries()&&!naver.permits(Capability.MODEL_INPUT,Set.of("htmlDocument"),access.now()))allowed.remove("htmlDocument");
                observed=direct.collect(target,Set.copyOf(allowed),access.remaining(reservation.splitPermitBudget()?Duration.ofSeconds(240):Duration.ofSeconds(15)),reservation,version);
            } else failure=access.unavailableReason(NAVER_DIRECT_HTTP);
            access.check();naver=access.profile(Source.NAVER_PUBLIC_HTML).orElse(null);
            if(observed!=null&&observed.usable()) {
                if((progress != null || access.reliablePhotos())&&imageRights(naver))recovered=direct.photos(observed,target);
                try {
                    var materials=Map.of(Source.NAVER_PUBLIC_HTML,observed.materialFields());
                    boolean keywords=naver!=null&&naver.permitsDerived("keywords",access.now());
                    var request=modelRequest(MODEL_MAP,materials,keywords,NeutralEnrichmentDispatch.Purpose.JOINT_NAVER,target);
                    Set<Field> fields=allowedFields(naver,state.missing());
                    if(!fields.isEmpty()) {
                        var input=new NaverMinimalModelPort.NaverInput(modelTarget(target),observed,fields,keywords,introductionAllowed(naver));
                        var output=invoke(request,()->model.prepareNaver(input));
                        var stamps=new LinkedHashMap<String,NeutralWebProjection.SourceStamp>();
                        observed.documents().forEach(d->stamps.put(d.sourceId(),new NeutralWebProjection.SourceStamp(RetrievalMethod.NAVER_DIRECT_HTTP,d.origin(),d.pageDigest(),d.observedAt(),null)));
                        observed.rawDocuments().forEach(d->stamps.putIfAbsent(d.sourceId(),new NeutralWebProjection.SourceStamp(RetrievalMethod.NAVER_DIRECT_HTTP,d.origin(),d.pageDigest(),d.observedAt(),null)));
                        state.minimal(output,stamps,NaverDirectIdentity.queryAddress(target.target()),observed.selectedId(),naver,access.now(),keywords,true,access.observer()::minimalEvent);
                        if(imageRights(naver)){
                            if (progress != null) {
                                if (recovered != null) {
                                    var evidence = observed;
                                    String address = NaverDirectIdentity.queryAddress(target.target());
                                    confirmedPhotos = recovered.stream()
                                        .filter(photo -> evidence.confirmsPhotoSource(photo, output, address))
                                        .toList();
                                }
                            } else if(!access.reliablePhotos())recovered=NaverMinimalPhotos.recover(observed,output,NaverDirectIdentity.queryAddress(target.target()),access.observer()::minimalEvent);
                            else if(recovered!=null){
                                var rejectedSources=new HashSet<String>();
                                blockSources(output,Set.of("naver-search","naver-mobile"),NaverDirectIdentity.queryAddress(target.target()),rejectedSources);
                                for(var decision:output.sources())if(observed.selectedId()!=null&&decision.observedId()!=null&&!observed.selectedId().equals(decision.observedId()))rejectedSources.add(decision.sourceId());
                                for(var photo:recovered)if(rejectedSources.contains(photo.photoOrigin().equals("https://m.place.naver.com")?"naver-mobile":"naver-search"))photo.close();
                            }
                        }
                    }
                } catch(NeutralEnrichmentCallAccess.Stopped stopped) { if(stopped.hardStop())throw stopped;warn(state,stopped);failure=stopped.reason(); }
                catch(MapFirstProviderFailure|NeutralEnrichmentModelPort.OutputLimit|IllegalArgumentException rejected) {state.warning(WarningCode.STAGE_FAILURE,null);failure=Reason.SOURCE_INCOMPLETE;}
            } else if(observed!=null) failure=switch(observed.failure()) {
                case IDENTITY_UNVERIFIED -> Reason.IDENTITY_UNVERIFIED; case ACCESS_BLOCKED -> Reason.ACCESS_BLOCKED;
                case INVALID_RESPONSE,NOT_FOUND -> Reason.SOURCE_INCOMPLETE;default -> Reason.PROVIDER_UNAVAILABLE;
            };
            if(observed!=null) {
                observed.parserReasons().forEach((page,reason)->access.observer().minimalEvent(new NaverMinimalModelOutput.Event(
                    page.equals("naver-mobile")?NaverMinimalModelOutput.Stage.NAVER_MOBILE:NaverMinimalModelOutput.Stage.NAVER_SEARCH,
                    NaverMinimalModelOutput.Reason.valueOf(reason.name()),null),1));
                access.observer().acquisition(observed.photos().layout(),observed.photos().parseStatus(),observed.failure(),state.missing());
                if(!imageRights(naver))observed.discardPhotos();
            }
            var initialText = progress == null ? null : publishStage(progress, TextStage.NAVER, state, failure, null);
            if(!state.missing().isEmpty()) {
                var materials=queryMaterials(state,observed);
                var searchRequest=new NeutralEnrichmentDispatch(TAVILY_SEARCH,materials,Set.of("name","address","missingFields"),Set.of(),Set.of());
                if(authorized(searchRequest)&&access.available(TAVILY_SEARCH)) {
                    try {
                        searched=web.search(target,state.missing(),searchRequest);pages.addAll(searched.pages());
                        if(searched.search().downstreamAllowed()) {
                            var selected=new MapFirstSourceSelection.SourceSelector().selectForMissing(target,searched.search().sources(),state.missing(),NaverMinimalSourceSelection::eligible).selected();selectedCount=selected.size();
                            if(!selected.isEmpty()) {
                                var sources=selected.stream().map(MapFirstEvidenceSet::snippet).toList();var stamps=searched.stamps();
                                var extractRequest=new NeutralEnrichmentDispatch(TAVILY_EXTRACT_BASIC,materials,Set.of("selectedUrls"),Set.of(),Set.of());
                                if(authorized(extractRequest)&&access.available(TAVILY_EXTRACT_BASIC)) {
                                    try {acquired=web.acquire(target,selected,extractRequest);sources=acquired.sources();stamps=acquired.stamps();pages.addAll(acquired.pages());}
                                    catch(NeutralEnrichmentCallAccess.Stopped stopped){if(stopped.hardStop())throw stopped;warn(state,stopped);}
                                }
                                sources=sources.stream().flatMap(source->NaverMinimalSourceSelection.usable(source).stream()).toList();
                                supplement(target,state,sources,stamps,related,blocked);
                                var photoEvidence=MapFirstEvidenceSet.webOnly(target,sources);
                                if(imageRights(access.profile(Source.TAVILY_WEB).orElse(null)))for(var source:sources){
                                    String id=source.source().document().sourceId();
                                    if(!blocked.contains(id)&&(related.contains(id)||photoEvidence.targetEligible(source)))
                                        accepted.add(new NaverDirectImageCandidates.AcceptedPage(source.source().document().url(),source.source().document().providerOrder()));
                                }
                            }
                        }
                    } catch(NeutralEnrichmentCallAccess.Stopped stopped){if(stopped.hardStop())throw stopped;warn(state,stopped);failure=stopped.reason();}
                    catch(MapFirstProviderFailure|IllegalArgumentException rejected){state.warning(WarningCode.STAGE_FAILURE,null);failure=Reason.SOURCE_INCOMPLETE;}
                    if (progress != null) publishStage(progress, TextStage.WEB, state, failure, initialText);
                } else state.warning(WarningCode.SUPPLEMENT_SKIPPED,null);
            }
            if (progress != null) {
                access.check();
                frozen = NaverDirectImageCandidates.selectProgressive(confirmedPhotos, accepted, pages);
                observePhotos(searched, selectedCount, frozen);
                progress.photosReady(frozen);
                frozen = null;
            } else if(access.reliablePhotos())frozen=NaverDirectImageCandidates.selectJoint(recovered==null?(observed==null?List.of():observed.photoSources()):recovered,accepted,pages,access.scopedPhotoRecovery());
            optionalDescription(state);
            access.check();
            if (progress != null) {
                publishStage(progress, TextStage.DESCRIPTION, state, failure, null);
                access.observer().jointRejections(state.rejections());
                return new NeutralEnrichmentExecutionPort.Run(finish(state, failure), NaverDirectImageCandidates.empty(),
                    state.descriptionFields());
            }
            var photos=frozen==null?NaverDirectImageCandidates.selectJoint(recovered==null?(observed==null?List.of():observed.photoSources()):recovered,accepted,pages,access.scopedPhotoRecovery()):frozen;
            observePhotos(searched, selectedCount, photos);
            access.observer().jointRejections(state.rejections());
            var information=finish(state,failure);
            return new NeutralEnrichmentExecutionPort.Run(information,photos,state.descriptionFields());
        } catch(NeutralEnrichmentCallAccess.Stopped stopped) {
            if(stopped.hardStop()){if(frozen!=null)frozen.close();return new NeutralEnrichmentExecutionPort.Run(NeutralEnrichmentResult.empty(Status.SKIPPED,stopped.reason(),null),NaverDirectImageCandidates.empty());}
            if(progress==null&&access.reliablePhotos()&&frozen==null)frozen=NaverDirectImageCandidates.selectJoint(recovered==null?(observed==null?List.of():observed.photoSources()):recovered,accepted,pages,access.scopedPhotoRecovery());
            warn(state,stopped);return new NeutralEnrichmentExecutionPort.Run(finish(state,stopped.reason()),frozen==null?NaverDirectImageCandidates.empty():frozen,state.descriptionFields());
        } catch(RuntimeException | Error failureException){if(frozen!=null)frozen.close();throw failureException;
        } finally {if(recovered!=null)recovered.forEach(NaverPlaceObservation::close);if(observed!=null)observed.close();if(acquired!=null)acquired.close();if(searched!=null)searched.close();pages.forEach(NaverDirectImageCandidates.Page::close);web.close();}
    }
    private NeutralEnrichmentResult publishStage(Progress progress, TextStage stage, NaverJointPracticalCompletion state,
            Reason failure, NeutralEnrichmentResult previous) {
        if (state.facts().isEmpty()) return null;
        var text = state.finish(access.now(), failure);
        if (stage == TextStage.DESCRIPTION && text.description() == null) return null;
        if (previous != null && text.fields().equals(previous.fields()) && text.facts().equals(previous.facts())
                && text.keywords().equals(previous.keywords()) && text.fieldSummaries().equals(previous.fieldSummaries())
                && text.practicalDetails().equals(previous.practicalDetails())) return previous;
        progress.textReady(stage, text, state.descriptionFields());
        return text;
    }

    private void observePhotos(NeutralWebSourcePort.Bundle searched, int selectedCount, NaverDirectImageCandidates.Selection photos) {
        access.observer().selection(searched==null?0:searched.search().sources().size(),selectedCount,
                (int)photos.candidates().stream().filter(c->c.source()==NaverDirectImageCandidates.Source.NAVER).count(),
                (int)photos.candidates().stream().filter(c->c.source()==NaverDirectImageCandidates.Source.TAVILY).count(),photos.metadataExcludedCount());
        access.observer().imageExclusions(photos.exclusionCounts());
    }
    private NeutralEnrichmentResult finish(NaverJointPracticalCompletion state,Reason failure){
        var result=state.finish(access.now(),failure);
        if(version.reviewSummaries()){
            if(!state.keywords().isEmpty()&&result.keywords().isEmpty()&&result.facts().isEmpty())
                access.observer().minimalEvent(new NaverMinimalModelOutput.Event(NaverMinimalModelOutput.Stage.ROW,NaverMinimalModelOutput.Reason.KEYWORD_NO_PRACTICAL,Field.FEATURE_REVIEW),state.keywords().size());
            access.observer().minimalEvent(new NaverMinimalModelOutput.Event(NaverMinimalModelOutput.Stage.ROW,NaverMinimalModelOutput.Reason.KEYWORD_COUNT,null),result.keywords().size());
            result.fieldSummaries().forEach((field,summary)->access.observer().minimalEvent(new NaverMinimalModelOutput.Event(NaverMinimalModelOutput.Stage.ROW,NaverMinimalModelOutput.Reason.SUMMARY_PRESENT,field),1));
        }
        return result;
    }
    private void supplement(TargetProfile target,NaverJointPracticalCompletion state,List<SourceAcquisition> sources,Map<String,NeutralWebSourcePort.Stamp> stamps,Set<String> related,Set<String> blocked) {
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
        List<String> existingKeywords=List.of();boolean keywordContext=true;
        if(version.reviewSummaries()&&!state.keywords().isEmpty()){
            var naver=access.profile(Source.NAVER_PUBLIC_HTML).orElse(null);
            keywordContext=naver!=null&&naver.permits(Capability.MODEL_INPUT,Set.of("keywords"),access.now())
                &&naver.capabilities().contains(Capability.COMBINE_SOURCES)&&tavily!=null&&tavily.capabilities().contains(Capability.COMBINE_SOURCES);
            if(keywordContext){
                existingKeywords=state.keywords().stream().map(MapFirstSnapshot.Keyword::text).toList();
                var naverFields=new HashSet<>(material.getOrDefault(Source.NAVER_PUBLIC_HTML,Set.of()));naverFields.add("keywords");material.put(Source.NAVER_PUBLIC_HTML,Set.copyOf(naverFields));
            }
        }
        boolean keywords=keywordContext&&(!version.reviewSummaries()||state.keywords().size()<16)
            &&material.keySet().stream().allMatch(source->access.profile(source).map(p->p.permitsDerived("keywords",access.now())).orElse(false));
        var request=modelRequest(MODEL_WEB,material,keywords,NeutralEnrichmentDispatch.Purpose.JOINT_WEB,target);
        var missing=allowedFields(tavily,state.missing());if(missing.isEmpty())return;
        var input=new NaverJointModelPort.WebInput(modelTarget(target),documents.values().stream().map(d->new NeutralEnrichmentModelPort.Document(d.sourceId(),d.title(),d.text())).toList(),missing,menus,keywords,introductionAllowed(tavily),"PRIMARY",existingKeywords,16-existingKeywords.size());
        var converted=new LinkedHashMap<String,NeutralWebProjection.SourceStamp>();stamps.forEach((id,s)->converted.put(id,new NeutralWebProjection.SourceStamp(s.method(),s.origin(),s.pageDigest(),s.observedAt(),s.publishedAt())));
        try {applyWeb(state,invoke(request,()->model.prepareWeb(input)),documents,converted,target,tavily,keywords,related,blocked);}
        catch(NeutralEnrichmentModelPort.OutputLimit limited) {
            var groups=List.of(Set.of(Field.MENU,Field.PRICE),Set.of(Field.PARKING,Field.BUSINESS_HOURS));
            var names=List.of("MENU_PRICES","PARKING_HOURS");
            var replies=new ArrayList<NaverMinimalModelOutput>();
            for(int i=0;i<groups.size();i++) {
                var requested=EnumSet.copyOf(groups.get(i));requested.retainAll(state.missing());requested.retainAll(missing);if(requested.isEmpty())continue;
                var group=new NaverJointModelPort.WebInput(input.target(),input.documents(),requested,input.menus(),false,input.introductionAllowed(),names.get(i));
                try {
                    var reply=invoke(request,()->model.prepareWeb(group));replies.add(reply);
                    blockSources(reply,documents.keySet(),NaverDirectIdentity.queryAddress(target.target()),blocked);
                }
                catch(NeutralEnrichmentCallAccess.Stopped stopped){if(stopped.hardStop())throw stopped;warn(state,stopped);break;}
                catch(MapFirstProviderFailure|NeutralEnrichmentModelPort.OutputLimit|IllegalArgumentException rejected){state.warning(WarningCode.STAGE_FAILURE,null);}
            }
            for(var reply:replies)applyWeb(state,reply,documents,converted,target,tavily,false,related,blocked);
        }
    }
    private void applyWeb(NaverJointPracticalCompletion state,NaverMinimalModelOutput output,Map<String,SourceDocument> documents,
            Map<String,NeutralWebProjection.SourceStamp> stamps,TargetProfile target,EnrichmentSourceAuthority profile,boolean keywords,Set<String> related,Set<String> blocked) {
        var counts=new EnumMap<NaverJointModelOutput.Relation,Integer>(NaverJointModelOutput.Relation.class);
        output.sources().forEach(source->counts.merge(source.relation(),1,Integer::sum));access.observer().sourceRelations(counts);
        blockSources(output,documents.keySet(),NaverDirectIdentity.queryAddress(target.target()),blocked);
        var decisions=new ArrayList<>(output.sources());
        for(String id:blocked)decisions.add(new NaverMinimalModelOutput.SourceDecision(id,NaverJointModelOutput.Relation.UNRELATED,null,null));
        var reconciled=new NaverMinimalModelOutput(output.applicability(),output.facts(),decisions,output.observations(),output.photos(),output.diagnostics(),output.fieldSummaries(),output.summarySourceIds());
        related.addAll(state.minimal(reconciled,stamps,NaverDirectIdentity.queryAddress(target.target()),null,profile,access.now(),keywords,false,access.observer()::minimalEvent));
    }
    private static void blockSources(NaverMinimalModelOutput output,Set<String> actualIds,String targetAddress,Set<String> blocked){
        output.sources().forEach(s->{
            if(!actualIds.contains(s.sourceId()))return;
            var actual=NaverJointCoreAddress.read(s.venueAddress());var expected=NaverJointCoreAddress.read(targetAddress);
            if(s.relation()==NaverJointModelOutput.Relation.UNRELATED||s.relation()==NaverJointModelOutput.Relation.SAME_BRAND_OTHER_BRANCH
                ||actual.isPresent()&&expected.isPresent()&&!actual.equals(expected))blocked.add(s.sourceId());
        });
    }
    private void optionalDescription(NaverJointPracticalCompletion state) {
        if(state.facts().isEmpty())return;
        var material=NaverJointDescription.select(state,profiles(),access.now());if(material.items().isEmpty())return;
        var request=new NeutralEnrichmentDispatch(MODEL_DESCRIPTION,material.fields(),Set.of(),Set.of(),Set.of("description"),NeutralEnrichmentDispatch.Purpose.JOINT_DESCRIPTION);
        try {
            var sentences=invoke(request,()->model.prepareDescription(material));
            var description=NaverMinimalDescription.render(sentences,material,access.observer()::minimalEvent);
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
            var fields=new HashSet<>(observed.materialFields());fields.remove("htmlDocument");if(!observed.photos().photos().isEmpty())fields.add("photoCandidates");material.put(Source.NAVER_PUBLIC_HTML,Set.copyOf(fields));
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
