package com.pinpop.placeresolution.application.service.proof;

import com.pinpop.placeresolution.application.port.in.*;
import com.pinpop.placeresolution.application.service.NeutralPlaceAccessService;
import java.math.BigDecimal;
import java.time.Clock;
import java.time.Instant;
import java.util.*;
import static com.pinpop.placeresolution.application.port.in.NaverPlaceCandidate.*;
import static com.pinpop.placeresolution.application.port.in.NaverPlaceLookup.*;
import static com.pinpop.placeresolution.application.port.in.PlaceProviderDiagnostic.Code.*;
import static com.pinpop.placeresolution.application.port.in.NaverSelectionProofUseCase.*;
import com.pinpop.placeresolution.application.port.in.PlaceCandidateResolutionResponse.RejectionReasonCounts;

/** Exact pre-D9 (3585e2b6e) wire records. Read-only inventory reissue has no public identity or new-write authority.
 * Candidate22, Content11 and the six rejection counters must not be relabeled as their successor DTOs. */
final class LegacyNaverSourceReader {
    private LegacyNaverSourceReader() { }
    static LegacyDurable open(NeutralPlaceAccessUseCase access,UUID owner,UUID epoch,byte[] payload,long deadline) {
        check(deadline);
        var value=RecoveryJson.convert(RecoveryJson.parse(payload,262144),LegacyDurable.class);
        if(!Arrays.equals(payload,RecoveryJson.encode(value,262144))||!epoch.equals(value.dataEpoch())||value.observations().size()!=value.selection().candidateCount())throw invalid();
        var candidates=value.selection().places().stream().flatMap(p->p.lookup().candidates().stream()).toList();
        for(int i=0;i<candidates.size();i++) {
            var candidate=candidates.get(i);var observed=value.observations().get(i);
            LegacyObservation.requireCoverage(observed.observation().content(),observed.rightsBindings());
            if(!candidate.dataEpoch().equals(epoch)||!candidate.candidateId().equals(observed.candidateId())||!Objects.equals(candidate.sourceEntryId(),observed.sourceEntryId())
                ||!candidate.observationDigest().equals(observed.observation().observationDigest())
                ||!com.pinpop.placeresolution.application.service.NaverCandidateFactory.digest(RecoveryJson.encode(observed.observation().content(),32768)).equals(observed.observation().observationDigest()))throw invalid();
        }
        access.require(owner,epoch,value.rightsBindings(),false);
        for(var observation:value.observations())access.require(owner,epoch,observation.rightsBindings(),false);
        check(deadline);return value;
    }
    static NaverDurableSourceUseCase.Projected project(NeutralPlaceAccessUseCase access,java.util.function.Supplier<PlaceSaveProofKeyring> keys,PlaceSaveProofWireCodec codec,Clock clock,
            UUID owner,UUID job,long revision,String digest,Instant expiry,UUID epoch,byte[] payload,long deadline) {
        var value=open(access,owner,epoch,payload,deadline);String proof=null;Instant proofExpiry=null;
        if(!value.observations().isEmpty()) {
            var issued=issue(keys.get(),codec,clock,access,owner,epoch,new Context(ContextKind.SOURCE_RESULT,job,revision),new SourceBinding(job,revision,digest,expiry),payload,deadline);
            proof=issued.saveProof();proofExpiry=issued.expiresAt();
        }
        return new NaverDurableSourceUseCase.Projected(RecoveryJson.parse(RecoveryJson.encode(value.selection(),262144),262144).object(),proof,proofExpiry);
    }
    private static Issued issue(PlaceSaveProofKeyring keys,PlaceSaveProofWireCodec codec,Clock clock,NeutralPlaceAccessUseCase access,
            UUID owner,UUID epoch,Context context,SourceBinding source,byte[] payload,long deadline) {
        check(deadline);if(!keys.enabled())throw new Rejected(Code.UNAVAILABLE);
        if(context.kind()!=ContextKind.SOURCE_RESULT||!context.id().equals(source.jobId())||context.revision()!=source.resultRevision())throw invalid();
        var value=open(access,owner,epoch,payload,deadline);if(value.observations().isEmpty())throw invalid();
        Instant now=clock.instant(),expiry=min(now.plusSeconds(900),source.expiresAt());
        var bundles=new ArrayList<NeutralPlaceAccessUseCase.Binding>();var candidates=new ArrayList<LegacyCandidateClaim>();
        for(var c:value.observations()) {
            var rights=new ArrayList<Integer>();
            for(var binding:c.rightsBindings()) {
                int i=bundles.indexOf(binding);if(i<0){i=bundles.size();bundles.add(binding);}rights.add(i);
                expiry=NeutralPlaceAccessService.cap(binding,expiry);
            }
            candidates.add(new LegacyCandidateClaim(c.candidateId(),c.sourceEntryId(),c.observation(),c.regionMatch(),c.floorUnitMatch(),c.identitySelection(),c.exactPlaceId(),c.exactCardId(),c.exactRevision(),c.identityOptionsSnapshotDigest(),rights,null,null));
        }
        if(!expiry.isAfter(now))throw new Rejected(Code.PROOF_EXPIRED);
        var claims=new LegacyClaims(5,"PLACE_SAVE_SELECTION_V5","AUTO_INVENTORY",owner,epoch,context,value.source().normalizedUrl(),source,bundles,candidates,null,now,expiry);
        byte[] plaintext=null;
        try {
            plaintext=RecoveryJson.encode(claims,98304);String token=codec.encryptForPurpose(keys.activeKid(),keys.activeKey(),plaintext,"PLACE_SAVE_SELECTION_V5");
            if(token.length()>135168)throw new Rejected(Code.PAYLOAD_TOO_LARGE);check(deadline);
            return new Issued(token,value.observations().stream().map(LegacyObserved::candidateId).toList(),expiry);
        }catch(RecoveryJson.TooLarge|PlaceSaveProofWireCodec.TokenTooLargeException tooLarge){throw new Rejected(Code.PAYLOAD_TOO_LARGE);}
        catch(java.security.GeneralSecurityException unavailable){throw new Rejected(Code.UNAVAILABLE);}
        finally{if(plaintext!=null)Arrays.fill(plaintext,(byte)0);}
    }
    // Public proof expiry uses the existing UTC microsecond wire contract; flooring never extends rights or TTL.
    private static Instant min(Instant a,Instant b){return (a.isBefore(b)?a:b).truncatedTo(java.time.temporal.ChronoUnit.MICROS);}
    private static void check(long deadline){if(Thread.currentThread().isInterrupted()||deadline-System.nanoTime()<=0)throw new Rejected(Code.UNAVAILABLE);}
    private static IllegalArgumentException invalid(){return new IllegalArgumentException("invalid legacy Naver result");}
    public record LegacyDurable(UUID dataEpoch,LegacySelection selection,VerifiedPlaceSaveHandoff.Source source,List<LegacyObserved> observations,
            List<NeutralPlaceAccessUseCase.Binding> rightsBindings,VerifiedPlaceSaveHandoff.SourceContextReference snapshotReference) {
        public LegacyDurable {observations=List.copyOf(observations);rightsBindings=List.copyOf(rightsBindings);}
        @Override public String toString(){return "LegacyDurableNaverSource[redacted]";}
    }
    public record LegacyObserved(String candidateId,String sourceEntryId,LegacyObservation observation,NaverPlaceCandidate.Match regionMatch,
            NaverPlaceCandidate.FloorUnitMatch floorUnitMatch,NaverPlaceCandidate.IdentitySelection identitySelection,
            UUID exactPlaceId,UUID exactCardId,long exactRevision,String identityOptionsSnapshotDigest,List<NeutralPlaceAccessUseCase.Binding> rightsBindings) {
        public LegacyObserved {
            LegacyCandidate.text(candidateId,1024);if(sourceEntryId!=null&&!sourceEntryId.matches("pc-(?:[1-9]|10)"))throw invalid();
            Objects.requireNonNull(observation);Objects.requireNonNull(regionMatch);Objects.requireNonNull(floorUnitMatch);Objects.requireNonNull(identitySelection);
            if(regionMatch==NaverPlaceCandidate.Match.CONFLICTED||identityOptionsSnapshotDigest==null||!identityOptionsSnapshotDigest.matches("[0-9a-f]{64}"))throw invalid();
            if(identitySelection==NaverPlaceCandidate.IdentitySelection.EXACT?(exactPlaceId==null||exactCardId==null||exactRevision<1):(exactPlaceId!=null||exactCardId!=null||exactRevision!=0))throw invalid();
            rightsBindings=List.copyOf(rightsBindings);if(rightsBindings.isEmpty()||rightsBindings.size()>3||rightsBindings.stream().map(NeutralPlaceAccessUseCase.Binding::source).distinct().count()!=rightsBindings.size())throw invalid();
        }
        @Override public String toString(){return "LegacyObservedNaverCandidate[redacted]";}
    }
    public record LegacyCandidateClaim(String candidateId,String sourceEntryId,LegacyObservation observation,NaverPlaceCandidate.Match regionMatch,NaverPlaceCandidate.FloorUnitMatch floorUnitMatch,
            NaverPlaceCandidate.IdentitySelection identitySelection,UUID exactPlaceId,UUID exactCardId,long exactRevision,String identityOptionsSnapshotDigest,List<Integer> rights,Choice choice,String candidateSelectionDigest) {
        public LegacyCandidateClaim{rights=List.copyOf(rights);}
        @Override public String toString(){return "NaverLegacyCandidateClaim[redacted]";}
    }
    public record LegacyClaims(int version,String purpose,String mode,UUID owner,UUID dataEpoch,Context context,String sourceUrl,SourceBinding sourceBinding,
            List<NeutralPlaceAccessUseCase.Binding> rights,List<LegacyCandidateClaim> candidates,String selectionDigest,Instant issuedAt,Instant expiresAt) {
        public LegacyClaims{rights=List.copyOf(rights);candidates=List.copyOf(candidates);}
        @Override public String toString(){return "NaverProofLegacyClaims[redacted]";}
    }
    public record LegacyLookup(NaverPlaceLookup.Status status,NaverPlaceLookup.Reason reasonCode,List<String> warningCodes,boolean retryable,
            int observedCount,int retainedCount,int rejectedCount,String regionPolicyVersion,RejectionReasonCounts rejectionReasonCounts,
            boolean requiresSelection,List<LegacyCandidate> candidates,PlaceProviderDiagnostic diagnostic) {
        public LegacyLookup {
            warningCodes=List.copyOf(warningCodes);candidates=List.copyOf(candidates);
            new LegacyLookupTuple(status,reasonCode,retryable,candidates,diagnostic);
            if(!"korean-admin-region-v2".equals(regionPolicyVersion)||observedCount<0||observedCount>5||retainedCount!=candidates.size()||observedCount!=retainedCount+rejectedCount
                    ||rejectionReasonCounts==null||rejectionReasonCounts.total()!=rejectedCount||rejectionReasonCounts.regionUnverifiable()!=0
                    ||requiresSelection!=!candidates.isEmpty()||warningCodes.size()>1||warningCodes.stream().anyMatch(v->!"CANDIDATE_LIMIT_REACHED".equals(v)))throw new IllegalArgumentException("invalid Naver lookup counts");
        }
    }
    public record LegacySelection(PreparedAsyncPlaceCandidateResolution.Source source,List<Entry> places,
            PlaceCandidateResolutionResponseV4.Recovery recovery,PlaceProviderDiagnostic lookupDiagnostic) {
        public LegacySelection {
            Objects.requireNonNull(source);Objects.requireNonNull(recovery);places=List.copyOf(places);
            if(places.size()>10)throw new IllegalArgumentException("Naver entry limit");
            for(int i=0;i<places.size();i++)if(!places.get(i).placeContextId().equals("pc-"+(i+1)))throw new IllegalArgumentException("Naver entry order");
        }
        public int candidateCount(){return places.stream().mapToInt(p->p.lookup().retainedCount()).sum();}
        public record Entry(String placeContextId,QualityPlaceSelection.Field placeName,QualityPlaceSelection.Field branchHint,
                QualityPlaceSelection.Field regionHint,QualityPlaceSelection.Field addressHint,QualityPlaceSelection.Field contextHint,
                PlaceCandidateResolutionResponseV4.Region effectiveRegion,PlaceCandidateResolutionResponse.RegionStatus regionStatus,
                LegacyLookup lookup,String identityKind,PlaceCandidateResolutionResponseV4.Recovery recovery,PlaceSourceInformation sourceInformation) {
            public Entry {
                Objects.requireNonNull(lookup);Objects.requireNonNull(recovery);
                if(!("NAMED".equals(identityKind)&&placeName.value()!=null||"ADDRESS_ONLY".equals(identityKind)&&placeName.value()==null&&addressHint.value()!=null))throw new IllegalArgumentException("Naver entry identity");
            }
            @Override public String toString(){return "NaverSelectionEntry[redacted]";}
        }
        @Override public String toString(){return "NaverSelection[entries="+places.size()+"]";}
    }

    public record LegacyObservation(Content content,String observationDigest,Instant observedAt) {
        public record Content(String name,String providerCategoryRaw,NaverPlaceCandidate.LibraryCategory libraryCategory,
                String categoryPolicyVersion,String roadAddress,String lotAddress,NaverPlaceCandidate.Coordinate coordinate,
                NaverPlaceCandidate.Alias externalAlias,String websiteUrl,String observedPlaceUrl,NaverPlaceCandidate.EvidenceKind evidenceKind) {
            public Content {
                text(name,1024);Objects.requireNonNull(libraryCategory);Objects.requireNonNull(evidenceKind);
                if(!NaverPlaceCandidate.CATEGORY_POLICY_VERSION.equals(categoryPolicyVersion)||roadAddress==null&&lotAddress==null)throw invalid();
                if(roadAddress!=null)text(roadAddress,1024);if(lotAddress!=null)text(lotAddress,1024);if(providerCategoryRaw!=null)text(providerCategoryRaw,1024);
                if(websiteUrl!=null){text(websiteUrl,4096);if(!websiteUrl.matches("https://[^\\s\\p{Z}]+"))throw invalid();}
                if(observedPlaceUrl!=null)new NaverPlaceCandidate.MapAction("NAVER",NaverPlaceCandidate.MapActionMode.EXACT_PLACE,observedPlaceUrl,
                        evidenceKind==NaverPlaceCandidate.EvidenceKind.NAVER_LOCAL?NaverPlaceCandidate.MapActionProvenance.NAVER_LOCAL:NaverPlaceCandidate.MapActionProvenance.SERP_ADDRESS_BLOCK);
            }
            @Override public String toString(){return "NaverObservationContent[redacted]";}
        }
        public LegacyObservation {
            Objects.requireNonNull(content);Objects.requireNonNull(observedAt);
            if(observationDigest==null||!observationDigest.matches("[0-9a-f]{64}"))throw invalid();
        }
        public static java.util.List<String> fields(Content p) {
            var fields=new java.util.ArrayList<>(java.util.List.of("name","libraryCategory","categoryPolicyVersion","observationDigest","identityKey","rewardKey","selectionBinding"));
            if(p.roadAddress()!=null)fields.add("roadAddress");if(p.lotAddress()!=null)fields.add("lotAddress");if(p.providerCategoryRaw()!=null)fields.add("providerCategoryRaw");
            if(p.coordinate()!=null)fields.add("coordinate");if(p.externalAlias()!=null)fields.add("externalAlias");if(p.websiteUrl()!=null)fields.add("websiteUrl");if(p.observedPlaceUrl()!=null)fields.add("observedPlaceUrl");
            return fields.stream().sorted().toList();
        }
        /** Compare each immutable projection before any cross-candidate/source union can hide a missing field. */
        public static void requireCoverage(Content content,java.util.List<NeutralPlaceAccessUseCase.Binding> bindings) {
            var source=content.evidenceKind()==NaverPlaceCandidate.EvidenceKind.NAVER_LOCAL?NeutralPlaceAccessUseCase.Source.NAVER_LOCAL:NeutralPlaceAccessUseCase.Source.NAVER_SERP_DISCOVERY;
            var required=new java.util.ArrayList<>(fields(content));
            boolean geocode=content.coordinate()!=null&&content.coordinate().kind()==NaverPlaceCandidate.CoordinateKind.ADDRESS_GEOCODE;
            if(geocode)required.remove("coordinate");
            if(bindings.stream().map(NeutralPlaceAccessUseCase.Binding::source).distinct().count()!=bindings.size()
                    ||bindings.stream().noneMatch(b->b.source()==source&&b.effectiveFieldAllowlist().containsAll(required))
                    ||geocode&&bindings.stream().noneMatch(b->b.source()==NeutralPlaceAccessUseCase.Source.NAVER_GEOCODE&&b.effectiveFieldAllowlist().contains("coordinate")))
                throw new NeutralPlaceAccessUseCase.Rejected(NeutralPlaceAccessUseCase.Code.PLACE_DATA_RIGHTS_UNAVAILABLE);
        }
        private static void text(String value,int cap) {
            if(value==null||value.isBlank()||value.getBytes(java.nio.charset.StandardCharsets.UTF_8).length>cap)throw invalid();
            for(int i=0;i<value.length();i++) {
                char c=value.charAt(i);
                if(Character.isHighSurrogate(c)){if(++i>=value.length()||!Character.isLowSurrogate(value.charAt(i)))throw invalid();}
                else if(Character.isLowSurrogate(c)||Character.isISOControl(c))throw invalid();
            }
        }
        private static IllegalArgumentException invalid(){return new IllegalArgumentException("invalid Naver observation");}
        @Override public String toString(){return "LegacyObservation[redacted]";}
    }

    public record LegacyCandidate(String candidateId,String sourceEntryId,String name,String providerCategoryRaw,
            LibraryCategory libraryCategory,String categoryPolicyVersion,String roadAddress,String lotAddress,
            Match regionMatch,FloorUnitMatch floorUnitMatch,Coordinate coordinate,Alias externalAlias,
            String websiteUrl,String observedPlaceUrl,UUID savedCardId,IdentitySelection identitySelection,
            List<IdentityOption> identityOptions,MapAction mapAction,EvidenceKind evidenceKind,String observationDigest,
            String rightsProfileId,UUID dataEpoch) {
        public LegacyCandidate {
            LegacyCandidate.text(candidateId,1024);if(sourceEntryId!=null)text(sourceEntryId,1024);text(name,1024);
            if(providerCategoryRaw!=null){text(providerCategoryRaw,1024);if(!providerCategoryRaw.equals(java.text.Normalizer.normalize(providerCategoryRaw,java.text.Normalizer.Form.NFC)))throw new IllegalArgumentException("invalid provider category projection");}
            java.util.Objects.requireNonNull(libraryCategory);if(!CATEGORY_POLICY_VERSION.equals(categoryPolicyVersion))throw new IllegalArgumentException("invalid category policy");
            if(roadAddress==null&&lotAddress==null)throw new IllegalArgumentException("missing candidate address");if(roadAddress!=null)text(roadAddress,1024);if(lotAddress!=null)text(lotAddress,1024);
            java.util.Objects.requireNonNull(regionMatch);java.util.Objects.requireNonNull(floorUnitMatch);java.util.Objects.requireNonNull(identitySelection);
            identityOptions=List.copyOf(identityOptions);if(identityOptions.size()>10||(identitySelection==IdentitySelection.CHOOSE_EXISTING_OR_NEW?identityOptions.isEmpty():!identityOptions.isEmpty())||identityOptions.stream().map(IdentityOption::cardId).distinct().count()!=identityOptions.size()||identityOptions.stream().map(IdentityOption::placeId).distinct().count()!=identityOptions.size())throw new IllegalArgumentException("invalid identity options");
            if(websiteUrl!=null){urlText(websiteUrl);if(!websiteUrl.matches("https://[^\\s\\p{Zs}\\x{2028}\\x{2029}\\x{FEFF}]+"))throw new IllegalArgumentException("invalid candidate website");}
            if(observedPlaceUrl!=null)new MapAction("NAVER",MapActionMode.EXACT_PLACE,observedPlaceUrl,evidenceKind==EvidenceKind.NAVER_LOCAL?MapActionProvenance.NAVER_LOCAL:MapActionProvenance.SERP_ADDRESS_BLOCK);
            java.util.Objects.requireNonNull(mapAction);java.util.Objects.requireNonNull(evidenceKind);validateMapAction(mapAction,coordinate,externalAlias,observedPlaceUrl,evidenceKind);validateSearchAction(mapAction,name,roadAddress,lotAddress);digest(observationDigest);text(rightsProfileId,128);java.util.Objects.requireNonNull(dataEpoch);
        }
        private static void validateMapAction(MapAction action,Coordinate coordinate,Alias alias,String observedUrl,EvidenceKind evidence) {
            String observedId=observedUrl==null?null:listingId(observedUrl);
            if(evidence==EvidenceKind.SERP_ADDRESS_BLOCK&&coordinate!=null&&coordinate.kind()==CoordinateKind.NAVER_POI&&observedId==null)throw new IllegalArgumentException("inconsistent Naver map observation");
            if(alias!=null&&(observedId==null||!alias.externalId().equals(observedId)))throw new IllegalArgumentException("inconsistent Naver map observation");
            if(action.mode()==MapActionMode.EXACT_PLACE&&(observedId==null||!listingId(action.url()).equals(observedId)||!action.provenance().name().equals(evidence.name())))throw new IllegalArgumentException("inconsistent Naver map observation");
            if(action.mode()!=MapActionMode.COORDINATE)return;
            if(coordinate==null||!action.provenance().name().equals(coordinate.kind().name()))throw new IllegalArgumentException("inconsistent Naver map coordinate");
            try {
                var uri=java.net.URI.create(action.url());
                if(!"/p".equals(uri.getPath())||uri.getRawQuery()==null)throw new IllegalArgumentException();
                String center=null;
                for(String entry:uri.getRawQuery().split("&",-1)) {
                    String[] parts=entry.split("=",2);
                    if("c".equals(java.net.URLDecoder.decode(parts[0],java.nio.charset.StandardCharsets.UTF_8))) {
                        if(center!=null||parts.length!=2)throw new IllegalArgumentException();
                        center=java.net.URLDecoder.decode(parts[1],java.nio.charset.StandardCharsets.UTF_8);
                    }
                }
                if(center==null)throw new IllegalArgumentException();
                var pair=center.split(",",-1);
                if(pair.length!=2||!pair[0].matches("-?(?:0|[1-9][0-9]*)(?:\\.[0-9]+)?")||!pair[1].matches("-?(?:0|[1-9][0-9]*)(?:\\.[0-9]+)?")||new BigDecimal(pair[0]).compareTo(coordinate.lng())!=0||new BigDecimal(pair[1]).compareTo(coordinate.lat())!=0)throw new IllegalArgumentException();
            } catch(IllegalArgumentException error) {throw new IllegalArgumentException("inconsistent Naver map coordinate");}
        }
        private static void validateSearchAction(MapAction action,String name,String roadAddress,String lotAddress) {
            if(action.mode()!=MapActionMode.SEARCH)return;
            try {
                var path=java.net.URI.create(action.url()).getRawPath();
                String prefix="/p/search/";
                if(!path.startsWith(prefix))throw new IllegalArgumentException();
                String segment=path.substring(prefix.length());
                if(segment.isEmpty()||segment.contains("/"))throw new IllegalArgumentException();
                String query=searchPath(segment);
                text(query,4096);
                String normalized=searchText(query);
                if((roadAddress==null||!normalized.equals(searchText(name+" "+roadAddress)))&&(lotAddress==null||!normalized.equals(searchText(name+" "+lotAddress))))throw new IllegalArgumentException();
            } catch(IllegalArgumentException error) {throw new IllegalArgumentException("inconsistent Naver map search");}
        }
        private static String searchPath(String segment) {
            // Decode a path once, preserving literal '+' and rejecting malformed UTF-8.
            var bytes=java.nio.ByteBuffer.allocate(segment.getBytes(java.nio.charset.StandardCharsets.UTF_8).length);
            for(int i=0;i<segment.length();) {
                if(segment.charAt(i)=='%') {
                    if(i+2>=segment.length())throw new IllegalArgumentException();
                    int high=Character.digit(segment.charAt(i+1),16),low=Character.digit(segment.charAt(i+2),16);
                    if(high<0||low<0)throw new IllegalArgumentException();bytes.put((byte)(high*16+low));i+=3;
                } else {
                    int end=i+Character.charCount(segment.codePointAt(i));
                    bytes.put(segment.substring(i,end).getBytes(java.nio.charset.StandardCharsets.UTF_8));i=end;
                }
            }
            try {
                return java.nio.charset.StandardCharsets.UTF_8.newDecoder().onMalformedInput(java.nio.charset.CodingErrorAction.REPORT).onUnmappableCharacter(java.nio.charset.CodingErrorAction.REPORT).decode(bytes.flip()).toString();
            } catch(java.nio.charset.CharacterCodingException error) {throw new IllegalArgumentException();}
        }
        private static String searchText(String value) {
            return java.text.Normalizer.normalize(value,java.text.Normalizer.Form.NFC).replaceAll("[\\s\\p{Zs}\\x{2028}\\x{2029}\\x{FEFF}]+"," ").strip();
        }
        private static String listingId(String url) {
            try {var path=java.net.URI.create(url).getPath();return path.startsWith("/p/entry/place/")?path.split("/")[4]:path.split("/")[2];}
            catch(IllegalArgumentException error){throw new IllegalArgumentException("invalid Naver listing URL");}
        }
        private static void digest(String value) {
            if (value == null || !value.matches("[0-9a-f]{64}")) throw new IllegalArgumentException("invalid candidate digest");
        }
        private static void urlText(String value) {
            text(value,4096);
            if(value.matches("(?s).*[\\s\\p{Zs}\\x{2028}\\x{2029}\\x{FEFF}].*"))throw new IllegalArgumentException("invalid candidate URL");
        }
        private static void text(String value, int cap) {
            if (value == null || value.isBlank() || value.getBytes(java.nio.charset.StandardCharsets.UTF_8).length > cap)
                throw new IllegalArgumentException("invalid candidate text");
            for (int i = 0; i < value.length(); i++) {
                char c = value.charAt(i);
                if (Character.isHighSurrogate(c)) {
                    if (++i >= value.length() || !Character.isLowSurrogate(value.charAt(i)))
                        throw new IllegalArgumentException("invalid candidate text");
                } else if (Character.isLowSurrogate(c) || c < 32 || (c >= 127 && c <= 159))
                    throw new IllegalArgumentException("invalid candidate text");
            }
        }
        @Override public String toString() { return "NaverPlaceCandidate[redacted]"; }
    }

    public record LegacyLookupTuple(Status status,Reason reasonCode,boolean retryable,List<LegacyCandidate> candidates,PlaceProviderDiagnostic diagnostic) {


        public LegacyLookupTuple{
            java.util.Objects.requireNonNull(status);candidates=List.copyOf(candidates);if(candidates.stream().anyMatch(c->c.regionMatch()==NaverPlaceCandidate.Match.CONFLICTED)||candidates.size()>5||candidates.stream().map(LegacyCandidate::candidateId).distinct().count()!=candidates.size())throw invalid();
            boolean valid=switch(status){
                case NOT_STARTED->reasonCode==null&&!retryable&&candidates.isEmpty()&&diagnostic==null;
                case SOURCE_INCOMPLETE->reasonCode==Reason.QUERY_TOO_LONG&&!retryable&&candidates.isEmpty()&&diagnostic==null;
                case SINGLE_CANDIDATE,AMBIGUOUS->reasonCode==null&&!retryable&&(status==Status.SINGLE_CANDIDATE?candidates.size()==1:candidates.size()>=2)&&(diagnostic==null||diagnostic.stage()==PlaceProviderDiagnostic.Stage.NAVER_GEOCODE);
                case NO_CANDIDATE->reasonCode!=null&&List.of(Reason.PROVIDER_ZERO_RESULTS,Reason.NO_REGION_MATCH,Reason.ALL_DOCUMENTS_INVALID).contains(reasonCode)&&!retryable&&candidates.isEmpty()&&diagnostic==null;
                case TIMED_OUT->reasonCode==Reason.PLACE_PROVIDER_TIMEOUT&&retryable&&candidates.isEmpty()&&diagnostic!=null&&List.of(UPSTREAM_TIMEOUT,TRANSPORT_TIMEOUT).contains(diagnostic.code());
                case RATE_LIMITED->reasonCode==Reason.PLACE_PROVIDER_RATE_LIMITED&&retryable&&candidates.isEmpty()&&diagnostic!=null&&List.of(THROTTLED,RATE_LIMITED).contains(diagnostic.code());
                case FAILED->reasonCode==Reason.PLACE_PROVIDER_FAILED&&candidates.isEmpty()&&diagnostic!=null&&retryable==diagnostic.retryable()&&!List.of(UPSTREAM_TIMEOUT,TRANSPORT_TIMEOUT,THROTTLED,RATE_LIMITED).contains(diagnostic.code());
            };if(!valid)throw invalid();
        }
        @Override public String toString(){return "LegacyLookupTuple[redacted]";}
        private static IllegalArgumentException invalid(){return new IllegalArgumentException("invalid Naver lookup tuple");}
    }

}
