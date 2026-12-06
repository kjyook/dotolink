package com.pinpop.placeresolution.application.service.proof;

import com.pinpop.placeresolution.application.port.in.*;
import com.pinpop.placeresolution.application.service.NeutralPlaceAccessService;
import com.pinpop.placeresolution.application.port.out.neutral.NeutralProofAuthority;
import com.pinpop.placeresolution.application.service.NaverCandidateFactory;
import com.pinpop.placeidentity.application.port.in.NeutralPlaceContracts;
import com.pinpop.placeidentity.application.port.in.NeutralSelectionDigests;
import com.pinpop.placeidentity.application.port.in.NeutralProofCompositionUseCase;
import java.security.SecureRandom;
import java.time.Clock;
import java.time.Instant;
import java.util.*;
import static com.pinpop.placeresolution.application.port.in.NaverSelectionProofUseCase.*;

/** Minimal claims, shared rights bundles and separate AEAD purposes. No nested opaque proofs or place allocation. */
public final class NaverSelectionProofService implements NaverSelectionProofUseCase {
    private static final String MAP_OBSERVATION="MAP_SEARCH_OBSERVATION_V3", MAP_SELECTION="MAP_PLACE_SELECTION_V3", SOURCE_SELECTION="PLACE_SAVE_SELECTION_V6";
    private final PlaceSaveProofKeyring keys;private final PlaceSaveProofWireCodec codec;private final Clock clock;
    private final NeutralPlaceAccessUseCase access;private final NaverCandidateAuthorityUseCase identities;private final NeutralProofAuthority authority;
    public NaverSelectionProofService(PlaceSaveProofKeyring keys,Clock clock,SecureRandom random,NeutralPlaceAccessUseCase access,NaverCandidateAuthorityUseCase identities,NeutralProofAuthority authority) {
        this.keys=Objects.requireNonNull(keys);this.clock=Objects.requireNonNull(clock);this.codec=new PlaceSaveProofWireCodec(random);this.access=Objects.requireNonNull(access);this.identities=Objects.requireNonNull(identities);this.authority=Objects.requireNonNull(authority);
    }
    @Override public boolean available(){return keys.enabled();}
    public record CandidateClaim(String candidateId,String sourceEntryId,NaverPlaceObservation observation,NaverPlaceCandidate.Match regionMatch,NaverPlaceCandidate.FloorUnitMatch floorUnitMatch,
            NaverPlaceCandidate.IdentitySelection identitySelection,UUID exactPlaceId,UUID exactCardId,long exactRevision,String identityOptionsSnapshotDigest,List<Integer> rights,Choice choice,String candidateSelectionDigest,UUID publicPlaceId,String identityScheme,String tupleDigest) {
        public CandidateClaim{
            rights=List.copyOf(rights);var content=observation.content();var tuple=com.pinpop.placeidentity.application.port.in.NaverPublicPlaceIdentity.fromProjection(content.name(),content.roadAddress(),content.lotAddress());
            if(content.evidenceKind()!=NaverPlaceCandidate.EvidenceKind.NAVER_LOCAL||!"NAVER_LOCAL_PUBLIC_V1".equals(identityScheme)||!tuple.publicId().value().equals(publicPlaceId)||!tuple.digest().equals(tupleDigest)||identitySelection==NaverPlaceCandidate.IdentitySelection.CHOOSE_EXISTING_OR_NEW||choice!=null)throw invalid();
        }
        @Override public String toString(){return "NaverCandidateClaim[redacted]";}
    }
    public record Claims(int version,String purpose,String mode,UUID owner,UUID dataEpoch,Context context,String sourceUrl,SourceBinding sourceBinding,
            List<NeutralPlaceAccessUseCase.Binding> rights,List<CandidateClaim> candidates,String selectionDigest,Instant issuedAt,Instant expiresAt) {
        public Claims{rights=List.copyOf(rights);candidates=List.copyOf(candidates);}
        @Override public String toString(){return "NaverProofClaims[redacted]";}
    }
    @Override public Issued issue(Inventory inventory,long deadline) {
        ready(deadline);for(var observed:inventory.candidates())NaverPlaceObservation.requireCoverage(observed.observation().content(),observed.rightsBindings());access.require(inventory.owner(),inventory.dataEpoch(),bindings(inventory.candidates()),false);
        Instant now=clock.instant(),expires=expiry(now,inventory.context().kind()==ContextKind.MAP_SEARCH?600:900,inventory.expiresAt(),bindings(inventory.candidates()));
        if(inventory.sourceBinding()!=null)expires=min(expires,inventory.sourceBinding().expiresAt());
        if(!expires.isAfter(now))throw new Rejected(Code.PROOF_EXPIRED);
        String purpose=inventory.origin()==Origin.MAP?MAP_OBSERVATION:SOURCE_SELECTION;
        var claims=claims(purpose,inventory.origin().name()+"_INVENTORY",inventory.owner(),inventory.dataEpoch(),inventory.context(),inventory.sourceUrl(),inventory.sourceBinding(),
                inventory.candidates().stream().map(c->new Selected(c,null,"0".repeat(64))).toList(),null,now,expires);
        String token=seal(claims,inventory.origin()==Origin.AUTO?135168:32768,deadline);
        return new Issued(token,inventory.candidates().stream().map(Observed::candidateId).toList(),expires);
    }
    private static final String TIKTOK_SELECTION = "PLACE_SAVE_SELECTION_TIKTOK_V1";
    private static final String YOUTUBE_SELECTION = "PLACE_SAVE_SELECTION_YOUTUBE_V1";

    @Override public Issued issueTikTokInventory(Inventory inventory, long deadline) {
        return issueSocialInventory(inventory, TIKTOK_SELECTION, deadline);
    }

    @Override public Issued issueYoutubeInventory(Inventory inventory, long deadline) {
        return issueSocialInventory(inventory, YOUTUBE_SELECTION, deadline);
    }

    private Issued issueSocialInventory(Inventory inventory, String purpose, long deadline) {
        ready(deadline);
        if (inventory.origin() == Origin.MAP || inventory.sourceBinding() == null
                || YOUTUBE_SELECTION.equals(purpose) && inventory.origin() != Origin.AUTO) throw invalid();
        var rights = bindings(inventory.candidates());
        for (var observed : inventory.candidates())
            NaverPlaceObservation.requireCoverage(observed.observation().content(), observed.rightsBindings());
        access.require(inventory.owner(), inventory.dataEpoch(), rights, false);
        Instant now = clock.instant();
        Instant expiry = expiry(now, 900, inventory.expiresAt(), rights);
        expiry = min(expiry, inventory.sourceBinding().expiresAt());
        if (!expiry.isAfter(now)) throw new Rejected(Code.PROOF_EXPIRED);
        var selected = inventory.candidates().stream()
                .map(candidate -> new Selected(candidate, null, "0".repeat(64))).toList();
        var prepared = claims(purpose, inventory.origin().name() + "_INVENTORY",
                inventory.owner(), inventory.dataEpoch(), inventory.context(), inventory.sourceUrl(),
                inventory.sourceBinding(), selected, null, now, expiry);
        var claims = asSocialClaims(prepared, purpose);
        shape(claims);
        return new Issued(seal(claims, inventory.origin() == Origin.AUTO ? 135168 : 32768, deadline),
                inventory.candidates().stream().map(Observed::candidateId).toList(), expiry);
    }

    @Override public Issued compose(Command command) {
        return composeSelectedSource(command, SOURCE_SELECTION);
    }

    @Override public Issued compose(Command command, boolean tiktokCompatible) {
        if (tiktokCompatible && com.pinpop.extraction.application.port.in.TikTokPostUrl
                .parseCanonical(command.sourceUrl()).isPresent()) {
            return composeTikTok(command);
        }
        return compose(command);
    }

    @Override public Issued composeTikTok(Command command) {
        if (com.pinpop.extraction.application.port.in.TikTokPostUrl.parseCanonical(command.sourceUrl()).isEmpty())
            throw invalid();
        return composeSelectedSource(command, TIKTOK_SELECTION);
    }

    @Override public Issued composeYoutube(Command command) {
        if (command.selectionContext().kind() != ContextKind.SOURCE_RESULT
                || com.pinpop.extraction.application.port.in.YoutubeVideoUrl.parseCanonical(command.sourceUrl()).isEmpty()
                || !command.manualSearchProofs().isEmpty()
                || command.selections().stream().anyMatch(input -> !"AUTO".equals(input.origin()))) throw invalid();
        return composeSelectedSource(command, YOUTUBE_SELECTION);
    }

    private Issued composeSelectedSource(Command command, String purpose) {
        ready(command.deadlineNanos());
        boolean social = !SOURCE_SELECTION.equals(purpose);
        validateRequest(command, social);
        UUID owner=command.owner();Context context=command.selectionContext();var selected=new ArrayList<Selected>();
        var inventories=new ArrayList<Claims>();
        if(context.kind()==ContextKind.MAP_SEARCH)inventories.add(open(command.mapSearchSelectionProof(),MAP_OBSERVATION,32768,owner,command.deadlineNanos()));
        else {
            if(command.baseSaveProof()!=null)inventories.add(open(command.baseSaveProof(),purpose,135168,owner,command.deadlineNanos()));
            for(String token:command.manualSearchProofs())inventories.add(open(token,purpose,32768,owner,command.deadlineNanos()));
        }
        Instant now=clock.instant(),expires=now.plusSeconds(context.kind()==ContextKind.MAP_SEARCH?600:900);UUID epoch=null;SourceBinding sourceBinding=null;
        var used=new HashSet<Integer>();
        NeutralProofAuthority.Source source=null;
        if(context.kind()==ContextKind.SOURCE_RESULT) {
            epoch=access.state(owner).dataEpoch();source=authority.source(owner,epoch,context.id(),context.revision(),command.deadlineNanos());
            if(source==null||!source.url().equals(command.sourceUrl()))throw invalid();
            sourceBinding=new SourceBinding(context.id(),context.revision(),source.resultDigest(),source.expiresAt());expires=min(expires,source.expiresAt());
        }
        for(var input:command.selections()) {
            ready(command.deadlineNanos());Observed observation=null;Claims inventory=null;int inventoryIndex=-1;
            SourceAssociation association=null;
            String expectedMode=context.kind()==ContextKind.MAP_SEARCH?"MAP_INVENTORY":input.origin()+"_INVENTORY";
            for(int i=0;i<inventories.size();i++) {
                var candidateInventory=inventories.get(i);if(!expectedMode.equals(candidateInventory.mode()))continue;
                for(var candidate:candidateInventory.candidates())if(candidate.candidateId().equals(input.candidateId())) {
                    if(observation!=null)throw invalid();inventory=candidateInventory;inventoryIndex=i;observation=observed(candidateInventory,candidate);
                }
            }
            if(observation==null||inventory==null)throw invalid();used.add(inventoryIndex);
            if(epoch==null)epoch=inventory.dataEpoch();if(!epoch.equals(inventory.dataEpoch()))throw invalid();
            if(context.kind()==ContextKind.MAP_SEARCH) {
                if(!context.equals(inventory.context()))throw invalid();
            } else {
                if(!command.sourceUrl().equals(inventory.sourceUrl()) || social && !Objects.equals(sourceBinding, inventory.sourceBinding()))throw invalid();
                if("AUTO".equals(input.origin())) {
                    if(!context.equals(inventory.context())||!Objects.equals(sourceBinding,inventory.sourceBinding())||!Objects.equals(input.sourceEntryId(),observation.sourceEntryId()))throw invalid();
                    association=SourceAssociation.AUTO_SOURCE;
                } else {
                    if(observation.sourceEntryId()!=null)throw invalid();
                    var actual=input.sourceContext();
                    NeutralProofAuthority.Entry entry=null;
                    if(actual!=null){
                        if(!actual.jobId().equals(context.id())||actual.resultRevision()!=context.revision()||!actual.placeContextId().equals(input.sourceEntryId()))throw invalid();
                        entry=source.entries().stream().filter(e->e.id().equals(actual.placeContextId())).findFirst().orElseThrow(NaverSelectionProofService::invalid);
                    }
                    var content=observation.observation().content();
                    boolean attached=entry!=null&&!entry.ocr()&&com.pinpop.placeresolution.domain.region.NaverAddressEvidence.exactAddressMatch(entry.address(),content.roadAddress(),content.lotAddress());
                    association=attached?SourceAssociation.MANUAL_ADDRESS_MATCHED:SourceAssociation.MANUAL_DETACHED;
                    var floor=attached?new NaverPlaceCandidate.FloorUnitMatch(NaverPlaceCandidate.Match.valueOf(com.pinpop.placeresolution.domain.region.NaverAddressEvidence.floor(entry.address(),content.roadAddress(),content.lotAddress(),false).name()),NaverPlaceCandidate.Match.valueOf(com.pinpop.placeresolution.domain.region.NaverAddressEvidence.floor(entry.address(),content.roadAddress(),content.lotAddress(),true).name())):observation.floorUnitMatch();
                    observation=new Observed(observation.candidateId(),input.sourceEntryId(),observation.observation(),attached?NaverPlaceCandidate.Match.MATCHED:observation.regionMatch(),floor,observation.identitySelection(),observation.exactPlaceId(),observation.exactCardId(),observation.exactRevision(),observation.identityOptionsSnapshotDigest(),observation.rightsBindings());
                }
            }
            access.require(owner,epoch,observation.rightsBindings(),false);
            validateChoice(observation,input.identityChoice());
            String digest=candidateDigest(owner,epoch,context,observation,input.identityChoice());
            if(association!=null)digest=NaverSourceSelectionClaimsV7.candidate(digest,association);
            var committed=authority.committedSelectionDigest(owner,epoch,context.kind().name(),context.id(),context.revision(),input.candidateId(),command.deadlineNanos());
            if(committed.isPresent()) {if(!committed.orElseThrow().equals(digest))throw new Rejected(Code.IDENTITY_SELECTION_CHANGED);}
            else {
                var decision=identities.inspect(owner,epoch,observation.observation(),observation.floorUnitMatch(),command.deadlineNanos());
                if(decision.identitySelection()!=observation.identitySelection()||!decision.identityOptionsSnapshotDigest().equals(observation.identityOptionsSnapshotDigest()))throw new Rejected(Code.IDENTITY_SELECTION_CHANGED);
                if(input.identityChoice()!=null&&"EXISTING".equals(input.identityChoice().kind())) {
                    var choice=input.identityChoice();if(decision.identityOptions().stream().noneMatch(o->o.placeId().equals(choice.placeId())&&o.cardId().equals(choice.cardId())&&o.revision()==choice.expectedRevision()))throw new Rejected(Code.IDENTITY_SELECTION_CHANGED);
                }
            }
            selected.add(new Selected(observation,input.identityChoice(),digest,association));expires=min(expires,inventory.expiresAt());
        }
        for(int i=0;i<inventories.size();i++)if("MANUAL_INVENTORY".equals(inventories.get(i).mode())&&!used.contains(i))throw invalid();
        if(!expires.isAfter(now))throw new Rejected(Code.PROOF_EXPIRED);
        access.require(owner,epoch,selected.stream().flatMap(s->s.observation().rightsBindings().stream()).toList(),false);
        boolean sourceSelection=context.kind()==ContextKind.SOURCE_RESULT;
        String root=sourceSelection?NaverSourceSelectionClaimsV7.root(owner,epoch,context,selected):rootDigest(owner,epoch,context,selected);
        var claims=claims(context.kind()==ContextKind.MAP_SEARCH?MAP_SELECTION:SOURCE_SELECTION,"COMPOSED",owner,epoch,context,command.sourceUrl(),sourceBinding,selected,root,now,expires);
        String token;
        if (social) {
            token = seal(new SocialComposedProof(asSocialClaims(claims, purpose), selected.stream().map(Selected::sourceAssociation).toList()),
                    purpose, 135168, command.deadlineNanos());
        } else if (sourceSelection) {
            token = seal(NaverSourceSelectionClaimsV7.from(claims,selected),NaverSourceSelectionClaimsV7.PURPOSE,135168,command.deadlineNanos());
        } else {
            token = seal(claims,135168,command.deadlineNanos());
        }
        return new Issued(token,selected.stream().map(s->s.observation().candidateId()).toList(),expires);
    }
    private record SocialComposedProof(Claims claims, List<SourceAssociation> associations) {
        SocialComposedProof {
            associations = List.copyOf(associations);
            boolean youtube = YOUTUBE_SELECTION.equals(claims.purpose());
            if ((!youtube && !TIKTOK_SELECTION.equals(claims.purpose())) || claims.version() != (youtube ? 9 : 8)
                    || !"COMPOSED".equals(claims.mode()) || associations.size() != claims.candidates().size()
                    || youtube && associations.stream().anyMatch(value -> value != SourceAssociation.AUTO_SOURCE)) throw invalid();
        }
    }

    private static Claims asSocialClaims(Claims prepared, String purpose) {
        return new Claims(proofVersion(purpose), purpose, prepared.mode(), prepared.owner(), prepared.dataEpoch(),
                prepared.context(), prepared.sourceUrl(), prepared.sourceBinding(), prepared.rights(), prepared.candidates(),
                prepared.selectionDigest(), prepared.issuedAt(), prepared.expiresAt());
    }

    @Override public Verified verifyTikTok(UUID owner, String token, List<String> ids, long deadline) {
        return verifySocial(owner, token, ids, TIKTOK_SELECTION, deadline);
    }

    @Override public Verified verifyYoutube(UUID owner, String token, List<String> ids, long deadline) {
        return verifySocial(owner, token, ids, YOUTUBE_SELECTION, deadline);
    }

    private Verified verifySocial(UUID owner, String token, List<String> ids, String purpose, long deadline) {
        ready(deadline);
        if (token == null || token.length() > 135168) throw invalid();
        byte[] plaintext = null;
        try {
            var wire = PlaceSaveProofWireCodec.parse(token);
            var key = keys.key(wire.kid());
            if (key == null) throw invalid();
            plaintext = PlaceSaveProofWireCodec.decryptForPurpose(wire, key, purpose);
            var value = RecoveryJson.convert(RecoveryJson.parse(plaintext), SocialComposedProof.class);
            if (!Arrays.equals(plaintext, RecoveryJson.encode(value, 98304))) throw invalid();
            var claims = value.claims();
            if (!purpose.equals(claims.purpose())) throw invalid();
            validateOpened(claims, owner, deadline);
            if (!claims.candidates().stream().map(CandidateClaim::candidateId).toList().equals(ids)) throw invalid();
            var selected = new ArrayList<Selected>();
            for (int i = 0; i < claims.candidates().size(); i++) {
                var candidate = claims.candidates().get(i);
                var observation = observed(claims, candidate);
                var association = value.associations().get(i);
                String digest = NaverSourceSelectionClaimsV7.candidate(
                        candidateDigest(owner, claims.dataEpoch(), claims.context(), observation, candidate.choice()), association);
                if (!digest.equals(candidate.candidateSelectionDigest())) throw invalid();
                selected.add(new Selected(observation, candidate.choice(), digest, association));
            }
            if (!NaverSourceSelectionClaimsV7.root(owner, claims.dataEpoch(), claims.context(), selected)
                    .equals(claims.selectionDigest())) throw invalid();
            var current = authority.source(owner, claims.dataEpoch(), claims.context().id(), claims.context().revision(), deadline);
            if (current == null || !current.url().equals(claims.sourceUrl())
                    || !current.resultDigest().equals(claims.sourceBinding().resultDigest())
                    || !current.expiresAt().equals(claims.sourceBinding().expiresAt())) throw invalid();
            return new Verified(owner, claims.dataEpoch(), claims.context(), claims.sourceUrl(), claims.sourceBinding(),
                    selected, claims.selectionDigest(), claims.expiresAt(), proofVersion(purpose));
        } catch (Rejected | NeutralPlaceAccessUseCase.Rejected rejected) {
            throw rejected;
        } catch (Exception malformed) {
            throw invalid();
        } finally {
            if (plaintext != null) Arrays.fill(plaintext, (byte) 0);
        }
    }

    @Override public Verified verify(UUID owner,String token,List<String> ids,long deadline) {
        ready(deadline);Claims claims;NaverSourceSelectionClaimsV7 v7=null;
        try{v7=openV7(token,owner,deadline);claims=v7.payload();}
        catch(Rejected rejected){
            if(rejected.code()!=Code.PROOF_INVALID)throw rejected;
            try{claims=open(token,MAP_SELECTION,135168,owner,deadline);}catch(Rejected legacy){if(legacy.code()!=Code.PROOF_INVALID)throw legacy;claims=open(token,SOURCE_SELECTION,135168,owner,deadline);}
        }
        if(!"COMPOSED".equals(claims.mode())||!claims.candidates().stream().map(CandidateClaim::candidateId).toList().equals(ids))throw invalid();
        var selected=new ArrayList<Selected>();
        for(int i=0;i<claims.candidates().size();i++){var c=claims.candidates().get(i);selected.add(new Selected(observed(claims,c),c.choice(),c.candidateSelectionDigest(),v7==null?null:v7.associations().get(i)));}
        String root=v7==null?rootDigest(owner,claims.dataEpoch(),claims.context(),selected):NaverSourceSelectionClaimsV7.root(owner,claims.dataEpoch(),claims.context(),selected);
        if(!root.equals(claims.selectionDigest()))throw invalid();
        for(var selection:selected){String digest=candidateDigest(owner,claims.dataEpoch(),claims.context(),selection.observation(),selection.identityChoice());if(v7!=null)digest=NaverSourceSelectionClaimsV7.candidate(digest,selection.sourceAssociation());if(!digest.equals(selection.candidateSelectionDigest()))throw invalid();}
        if(claims.context().kind()==ContextKind.SOURCE_RESULT) {
            var current=authority.source(owner,claims.dataEpoch(),claims.context().id(),claims.context().revision(),deadline);
            if(current==null||!current.resultDigest().equals(claims.sourceBinding().resultDigest())||!current.url().equals(claims.sourceUrl())||!current.expiresAt().equals(claims.sourceBinding().expiresAt()))throw invalid();
        }
        return new Verified(owner,claims.dataEpoch(),claims.context(),claims.sourceUrl(),claims.sourceBinding(),selected,claims.selectionDigest(),claims.expiresAt(),v7==null?6:7);
    }
    private NaverSourceSelectionClaimsV7 openV7(String token,UUID owner,long deadline){
        ready(deadline);if(token==null||token.length()>135168)throw invalid();byte[] plaintext=null;
        try{
            var wire=PlaceSaveProofWireCodec.parse(token);var key=keys.key(wire.kid());if(key==null)throw invalid();
            plaintext=PlaceSaveProofWireCodec.decryptForPurpose(wire,key,NaverSourceSelectionClaimsV7.PURPOSE);
            var value=RecoveryJson.convert(RecoveryJson.parse(plaintext),NaverSourceSelectionClaimsV7.class);
            if(!Arrays.equals(plaintext,RecoveryJson.encode(value,98304)))throw invalid();
            validateOpened(value.payload(),owner,deadline);return value;
        }catch(Rejected|NeutralPlaceAccessUseCase.Rejected rejected){throw rejected;}catch(Exception invalid){throw invalid();}
        finally{if(plaintext!=null)Arrays.fill(plaintext,(byte)0);}
    }
    private Claims open(String token,String purpose,int cap,UUID owner,long deadline) {
        ready(deadline);if(token==null||token.length()>cap)throw invalid();byte[] plaintext=null;
        try {
            var wire=PlaceSaveProofWireCodec.parse(token);var key=keys.key(wire.kid());if(key==null)throw invalid();
            plaintext=PlaceSaveProofWireCodec.decryptForPurpose(wire,key,purpose);
            var value=RecoveryJson.convert(RecoveryJson.parse(plaintext),Claims.class);
            if(!Arrays.equals(plaintext,RecoveryJson.encode(value,98304))||value.version() != proofVersion(purpose) || !purpose.equals(value.purpose()))throw invalid();
            validateOpened(value,owner,deadline);return value;
        }catch(Rejected|NeutralPlaceAccessUseCase.Rejected rejected){throw rejected;}catch(Exception invalid){throw invalid();}
        finally{if(plaintext!=null)Arrays.fill(plaintext,(byte)0);}
    }
    private static int proofVersion(String purpose) {
        return switch (purpose) {
            case YOUTUBE_SELECTION -> 9;
            case TIKTOK_SELECTION -> 8;
            default -> 6;
        };
    }

    private void validateOpened(Claims value,UUID owner,long deadline){
            if(!value.owner().equals(owner)
                    ||value.issuedAt()==null||value.expiresAt()==null||value.issuedAt().isAfter(clock.instant().plusSeconds(30))||!value.expiresAt().isAfter(value.issuedAt())
                    ||value.expiresAt().isAfter(value.issuedAt().plusSeconds(value.context().kind()==ContextKind.MAP_SEARCH?600:900))||value.candidates().isEmpty()||value.candidates().size()>50
                    ||value.candidates().stream().map(CandidateClaim::candidateId).distinct().count()!=value.candidates().size())throw invalid();
            shape(value);
            if(!clock.instant().isBefore(value.expiresAt()))throw new Rejected(Code.PROOF_EXPIRED);
            var observations=value.candidates().stream().map(c->observed(value,c)).toList();
            for(var observation:observations)if(!observation.observation().content().digest().equals(observation.observation().observationDigest()))throw invalid();
            access.require(owner,value.dataEpoch(),bindings(observations),false);ready(deadline);
    }
    private static void shape(Claims c) {
        if(c.rights().isEmpty()||c.rights().size()>150||c.rights().stream().distinct().count()!=c.rights().size())throw invalid();
        boolean map=c.context().kind()==ContextKind.MAP_SEARCH,composed="COMPOSED".equals(c.mode());
        if(map) {
            if(c.sourceUrl()!=null||c.sourceBinding()!=null||c.candidates().size()>(composed?1:5)
                    ||!c.purpose().equals(composed?MAP_SELECTION:MAP_OBSERVATION)||!composed&&!"MAP_INVENTORY".equals(c.mode())||c.candidates().stream().anyMatch(v->v.sourceEntryId()!=null))throw invalid();
        } else {
            boolean tiktok = c.version() == 8 && TIKTOK_SELECTION.equals(c.purpose());
            boolean youtube = c.version() == 9 && YOUTUBE_SELECTION.equals(c.purpose());
            if (youtube) {
                if (com.pinpop.extraction.application.port.in.YoutubeVideoUrl.parseCanonical(c.sourceUrl()).isEmpty()
                        || c.sourceBinding() == null || !(composed || "AUTO_INVENTORY".equals(c.mode()))) throw invalid();
            } else if (tiktok) {
                if (com.pinpop.extraction.application.port.in.TikTokPostUrl.parseCanonical(c.sourceUrl()).isEmpty()
                        || c.sourceBinding() == null) throw invalid();
            } else {
                if(!SOURCE_SELECTION.equals(c.purpose())||c.sourceUrl()==null||!c.sourceUrl().matches("https://(?:instagram\\.com|www\\.instagram\\.com|m\\.instagram\\.com)/(?:p|reel|reels)/[A-Za-z0-9_-]{5,64}/"))throw invalid();
            }
            if(composed||"AUTO_INVENTORY".equals(c.mode())) {
                if(c.context().kind()!=ContextKind.SOURCE_RESULT||c.sourceBinding()==null||!c.context().id().equals(c.sourceBinding().jobId())||c.context().revision()!=c.sourceBinding().resultRevision()||c.candidates().size()>(composed?10:50)||c.candidates().stream().anyMatch(v->v.sourceEntryId()==null))throw invalid();
            } else if(!"MANUAL_INVENTORY".equals(c.mode())||c.context().kind()!=ContextKind.MANUAL_SEARCH||c.candidates().size()>5)throw invalid();
        }
        if(composed?c.selectionDigest()==null||!c.selectionDigest().matches("[0-9a-f]{64}"):c.selectionDigest()!=null)throw invalid();
        var used=new HashSet<Integer>();
        for(var candidate:c.candidates()) {
            var observed=observed(c,candidate);NaverPlaceObservation.requireCoverage(observed.observation().content(),observed.rightsBindings());used.addAll(candidate.rights());
            if(composed) {validateChoice(observed,candidate.choice());if(candidate.candidateSelectionDigest()==null||!candidate.candidateSelectionDigest().matches("[0-9a-f]{64}"))throw invalid();}
            else if(candidate.choice()!=null||candidate.candidateSelectionDigest()!=null)throw invalid();
            if(observed.observation().observedAt().isAfter(c.issuedAt().plusSeconds(30)))throw invalid();
            for(var binding:observed.rightsBindings())if(c.expiresAt().isAfter(NeutralPlaceAccessService.cap(binding,c.expiresAt())))throw invalid();
            if(map&&c.expiresAt().isAfter(observed.observation().observedAt().plusSeconds(600)))throw invalid();
        }
        if(used.size()!=c.rights().size()||c.sourceBinding()!=null&&c.expiresAt().isAfter(c.sourceBinding().expiresAt()))throw invalid();
    }
    private String seal(Claims claims,int cap,long deadline) {
        return seal(claims,claims.purpose(),cap,deadline);
    }
    private String seal(Object claims,String purpose,int cap,long deadline) {
        ready(deadline);byte[] plaintext=null;
        try {
            plaintext=RecoveryJson.encode(claims,98304);String token=codec.encryptForPurpose(keys.activeKid(),keys.activeKey(),plaintext,purpose);
            if(token.length()>cap)throw new Rejected(Code.PAYLOAD_TOO_LARGE);ready(deadline);return token;
        }catch(RecoveryJson.TooLarge|PlaceSaveProofWireCodec.TokenTooLargeException tooLarge){throw new Rejected(Code.PAYLOAD_TOO_LARGE);}
        catch(java.security.GeneralSecurityException unavailable){throw new Rejected(Code.UNAVAILABLE);}
        finally{if(plaintext!=null)Arrays.fill(plaintext,(byte)0);}
    }
    private static Claims claims(String purpose,String mode,UUID owner,UUID epoch,Context context,String url,SourceBinding source,List<Selected> selections,String digest,Instant now,Instant expires) {
        var bundles=new ArrayList<NeutralPlaceAccessUseCase.Binding>();var candidates=new ArrayList<CandidateClaim>();
        for(var selected:selections) {
            var c=selected.observation();var rights=new ArrayList<Integer>();
            for(var binding:c.rightsBindings()){int i=bundles.indexOf(binding);if(i<0){i=bundles.size();bundles.add(binding);}rights.add(i);}
            candidates.add(new CandidateClaim(c.candidateId(),c.sourceEntryId(),c.observation(),c.regionMatch(),c.floorUnitMatch(),c.identitySelection(),c.exactPlaceId(),c.exactCardId(),c.exactRevision(),c.identityOptionsSnapshotDigest(),rights,selected.identityChoice(),"COMPOSED".equals(mode)?selected.candidateSelectionDigest():null,publicTuple(c).publicId().value(),"NAVER_LOCAL_PUBLIC_V1",publicTuple(c).digest()));
        }
        return new Claims(6,purpose,mode,owner,epoch,context,url,source,bundles,candidates,digest,now,expires);
    }
    private static Observed observed(Claims root,CandidateClaim c) {
        if(c.rights().isEmpty()||c.rights().size()>3||c.rights().stream().distinct().count()!=c.rights().size()||c.rights().stream().anyMatch(i->i<0||i>=root.rights().size()))throw invalid();
        return new Observed(c.candidateId(),c.sourceEntryId(),c.observation(),c.regionMatch(),c.floorUnitMatch(),c.identitySelection(),c.exactPlaceId(),c.exactCardId(),c.exactRevision(),c.identityOptionsSnapshotDigest(),c.rights().stream().map(root.rights()::get).toList());
    }
    private static void validateRequest(Command c, boolean tiktok) {
        try {
            var context=new NeutralPlaceContracts.SelectionContext(NeutralPlaceContracts.ContextKind.valueOf(c.selectionContext().kind().name()),c.selectionContext().id(),c.selectionContext().revision());
            var input=c.selections().stream().map(s->new NeutralProofCompositionUseCase.Input(s.candidateId(),s.sourceEntryId(),s.origin(),s.sourceContext()==null?null:new NeutralProofCompositionUseCase.SourceContext(s.sourceContext().jobId(),s.sourceContext().resultRevision(),s.sourceContext().placeContextId()),choice(s.identityChoice()))).toList();
            if(context.kind()==NeutralPlaceContracts.ContextKind.MAP_SEARCH) {
                if(c.sourceUrl()!=null||c.baseSaveProof()!=null||!c.manualSearchProofs().isEmpty())throw invalid();new NeutralProofCompositionUseCase.MapRequest(context,input,c.mapSearchSelectionProof());
            } else {
                if (c.mapSearchSelectionProof() != null) throw invalid();
                if (tiktok) NeutralProofCompositionUseCase.validateSourceSelection(context, input, c.baseSaveProof(), c.manualSearchProofs());
                else new NeutralProofCompositionUseCase.SourceRequest(context,input,c.sourceUrl(),c.baseSaveProof(),c.manualSearchProofs());
            }
        }catch(IllegalArgumentException invalid){throw invalid();}
    }
    private static com.pinpop.placeidentity.application.port.in.NaverPublicPlaceIdentity.Tuple publicTuple(Observed o){var p=o.observation().content();return com.pinpop.placeidentity.application.port.in.NaverPublicPlaceIdentity.fromProjection(p.name(),p.roadAddress(),p.lotAddress());}
    private static void validateChoice(Observed observation,Choice choice) {
        if(choice!=null||observation.identitySelection()==NaverPlaceCandidate.IdentitySelection.CHOOSE_EXISTING_OR_NEW)throw new Rejected(Code.IDENTITY_SELECTION_CHANGED);
    }
    private static NeutralPlaceContracts.IdentityChoice choice(Choice choice){return choice==null?null:"NEW".equals(choice.kind())?new NeutralPlaceContracts.NewPlace():new NeutralPlaceContracts.Existing(choice.placeId(),choice.cardId(),choice.expectedRevision());}
    private static NeutralPlaceContracts.Selection selection(UUID owner,UUID epoch,Context context,Observed o,Choice choice) {
        return new NeutralPlaceContracts.Selection(owner,epoch,new NeutralPlaceContracts.SelectionContext(NeutralPlaceContracts.ContextKind.valueOf(context.kind().name()),context.id(),context.revision()),o.candidateId(),o.sourceEntryId(),NeutralPlaceContracts.IdentitySelection.valueOf(o.identitySelection().name()),choice(choice),o.observation().observationDigest(),NeutralPlaceContracts.Match.valueOf(o.regionMatch().name()),NeutralPlaceContracts.Match.valueOf(o.floorUnitMatch().floor().name()),NeutralPlaceContracts.Match.valueOf(o.floorUnitMatch().unit().name()),o.identityOptionsSnapshotDigest(),o.rightsBindings().stream().map(b->new NeutralPlaceContracts.RightsBinding(NeutralPlaceContracts.Source.valueOf(b.source().name()),b.rightsProfileId(),b.rightsProfileDigest(),b.effectiveFieldAllowlist(),b.validUntil(),b.retentionDeadline())).toList());
    }
    private static String candidateDigest(UUID owner,UUID epoch,Context context,Observed observation,Choice choice){return NeutralSelectionDigests.candidate(selection(owner,epoch,context,observation,choice));}
    private static String rootDigest(UUID owner,UUID epoch,Context context,List<Selected> selections){return NeutralSelectionDigests.root(new NeutralPlaceContracts.Composition(new NeutralPlaceContracts.SelectionContext(NeutralPlaceContracts.ContextKind.valueOf(context.kind().name()),context.id(),context.revision()),selections.stream().map(s->selection(owner,epoch,context,s.observation(),s.identityChoice())).toList()));}
    private static List<NeutralPlaceAccessUseCase.Binding> bindings(List<Observed> observations){return observations.stream().flatMap(c->c.rightsBindings().stream()).toList();}
    private static Instant expiry(Instant now,int ttl,Instant upper,List<NeutralPlaceAccessUseCase.Binding> bindings){Instant expiry=min(now.plusSeconds(ttl),upper);for(var binding:bindings)expiry=NeutralPlaceAccessService.cap(binding,expiry);return expiry;}
    // Public proof expiry uses the existing UTC microsecond wire contract; flooring never extends rights or TTL.
    private static Instant min(Instant a,Instant b){return (a.isBefore(b)?a:b).truncatedTo(java.time.temporal.ChronoUnit.MICROS);}
    private void ready(long deadline){if(!available()||Thread.currentThread().isInterrupted()||deadline-System.nanoTime()<=0)throw new Rejected(Code.UNAVAILABLE);}
    private static Rejected invalid(){return new Rejected(Code.PROOF_INVALID);}
}
