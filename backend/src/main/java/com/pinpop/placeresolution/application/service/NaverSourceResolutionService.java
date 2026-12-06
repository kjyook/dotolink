package com.pinpop.placeresolution.application.service;

import com.pinpop.placeresolution.application.port.in.*;
import com.pinpop.extraction.application.port.in.CurrentPublicSource;
import com.pinpop.extraction.application.port.in.AcquireCurrentPublicDocumentUseCase;
import com.pinpop.extraction.application.port.in.NormalizedInstagramUrl;
import com.pinpop.placeidentity.application.port.in.NaverPublicPlaceIdentity;
import com.pinpop.placeresolution.application.port.in.NaverPlaceCandidateResolutionResponse.*;
import com.pinpop.placeresolution.application.port.in.PlaceCandidateResolutionResponse.ResolutionWarningCode;
import com.pinpop.placeresolution.application.port.out.context.*;
import com.pinpop.placeresolution.application.port.out.discovery.PlaceDiscovery;
import com.pinpop.placeresolution.application.port.out.contextcache.SourceContextCacheRecord;
import com.pinpop.placeresolution.application.port.out.diagnostics.PlaceExtractionDiagnostics;
import com.pinpop.placeresolution.domain.context.SourceCaptionOwnershipV2;
import com.pinpop.placeresolution.domain.region.*;
import com.pinpop.providerconcurrency.application.port.in.*;
import java.text.Normalizer;
import java.time.Clock;
import java.util.*;
import java.util.function.BooleanSupplier;

/** Reuses source acquisition, cache, single flight and Gemini; only entry discovery is replaced. */
public final class NaverSourceResolutionService implements ResolveNaverPlaceCandidatesUseCase,PrepareNaverPlaceCandidatesUseCase {
    private static final List<String> KOREAN_PLACE_UNITS =
            List.of("한", "두", "세", "네", "다섯", "여섯", "일곱", "여덟", "아홉");
    private static final List<String> KOREAN_PLACE_TENS =
            List.of("열", "스물", "서른", "마흔", "쉰", "예순", "일흔", "여든", "아흔");
    private static final String KOREAN_PLACE_UNIT = String.join("|", KOREAN_PLACE_UNITS);
    private static final java.util.regex.Pattern CAPTION_PLACE_COUNT = java.util.regex.Pattern.compile(
            "(?:(?<![0-9])([1-9][0-9]{0,2})|(?<![\\p{L}\\p{N}])(?:("
                    + String.join("|", KOREAN_PLACE_TENS) + "|스무)\\s*(" + KOREAN_PLACE_UNIT
                    + ")?|(" + KOREAN_PLACE_UNIT + ")))\\s*(?:곳|군데)");
    private static final java.util.regex.Pattern SPACED_NUMBERED_ROAD = java.util.regex.Pattern.compile(
            "(대로|로)[\\p{Zs}\\t]+([0-9]+(?:번)?길)");
    private static final java.util.regex.Pattern NUMBERED_CAPTION_ADDRESS = java.util.regex.Pattern.compile(
            "([가-힣0-9]+(?:대로|로|길|동|읍|면|리)|[가-힣]+[0-9]+가)[\\s\\p{Z}\\x{2800}]*(?:(산|지하)[\\s\\p{Z}\\x{2800}]*)?([0-9]+(?:[-−][0-9]+)?)(?:번지|(?![0-9가-힣]))");
    private static final java.util.regex.Pattern UNSCOPED_FLOOR_OR_UNIT = java.util.regex.Pattern.compile(
            "(?:지하\\s*)?[0-9]+\\s*(?:층|호(?!선))");
    private static final java.util.regex.Pattern OBSERVED_QUALIFIER = java.util.regex.Pattern.compile(
            "(?<![0-9가-힣])((?:지하[\\p{Zs}\\t]*)?)([0-9]+)[\\p{Zs}\\t]*(층|호)(?=$|[\\p{Z}\\s(),.])");
    private static final java.util.regex.Pattern NUMBERED_ADDRESS_SUFFIX = java.util.regex.Pattern.compile(
            "^(?:[0-9]|\\s*[-~–〜]\\s*[0-9])");
    private static final java.util.regex.Pattern NUMBERED_HEADING = java.util.regex.Pattern.compile(
            "^\\s*(?:[①②③④⑤⑥⑦⑧⑨⑩➊➋➌➍➎➏➐➑➒➓❶❷❸❹❺❻❼❽❾❿]|[1-9][0-9]?[.)、:])\\s*");
    private static final java.util.regex.Pattern EXPLICIT_PLACE_MARKER = java.util.regex.Pattern.compile(
            "^\\s*(?:📍|☕|(?:상호|상호명|장소|매장명|가게)\\s*[:：])");
    private static final java.util.regex.Pattern LOCATION_PIN = java.util.regex.Pattern.compile(
            "^📍\\s*(?:(?:[가-힣0-9]+[역시도구군읍면동리]|서울|부산|대구|인천|광주|대전|울산|세종|경기|강원|충북|충남|전북|전남|경북|경남|제주)"
                    + "(?:[ /·,]+(?:[가-힣0-9]+[역시도구군읍면동리]|[0-9]+번?\\s*출구))*(?:\\s*(?:인근|근처|일대))?)$");
    private static final String PRICE_TEXT = "[0-9][0-9,]*\\s*원";
    private static final java.util.regex.Pattern MENU_PRICE = java.util.regex.Pattern.compile(PRICE_TEXT);
    private static final java.util.regex.Pattern TRAILING_MENU_PRICE = java.util.regex.Pattern.compile(
            "\\s+" + PRICE_TEXT + "$");
    private static final String CAPTION_LINE_BREAK = "[\\n\\u2800]";
    private static final String VENUE_NOUN =
            "(?:카페|맛집|식당|음식점|장소|매장|가게|스팟|명소|여행지|베이커리|술집|레스토랑)";
    private static final java.util.regex.Pattern VENUE_LABEL_SUFFIX = java.util.regex.Pattern.compile(
            "(?:^|\\s)" + VENUE_NOUN + "(?:\\s*\\([^)]*\\))?$");
    private static final java.util.regex.Pattern VENUE_BEFORE_COUNT = java.util.regex.Pattern.compile(
            "(?:" + VENUE_NOUN + "(?:만|는|을|를|이|가|도)?|코스|리스트|목록|스톱|투어|탐방|모음|순례|(?:^|\\s)총)\\s*$");
    private static final java.util.regex.Pattern VENUE_COLLECTION_BEFORE_COUNT = java.util.regex.Pattern.compile(
            "(?:모은|모아본|가\\s*본|다녀온|골라본|고른|추천하는|소개하는|정리한|들른|찍은|찾은|들러본)\\s*$");
    private static final java.util.regex.Pattern REVIEW_SENTENCE = java.util.regex.Pattern.compile(
            "(?:\\s+[가-힣]{2,}요|[가-힣]+(?:습니다|했고|했다)|"
                    + "(?:좋음|예쁨|맛있음|아쉬움|편함|넓음|많음|추천함|없음|있음))"
                    + "(?:[.!?。！？~…]+)?\\s*$");
    private static final java.util.regex.Pattern VENUE_AFTER_COUNT = java.util.regex.Pattern.compile(
            "^\\s*(?:(?:(?:의|에서)\\s+)?"+ VENUE_NOUN
                    + "|(?:을|를)?\\s*(?:소개|추천|모았|골랐))");
    private static final String AMENITY_NOUN =
            "(?:주차장|주차\\s*(?:공간|자리|구역)|화장실|테이블|좌석|포토존|입구|출구|메뉴)";
    private static final java.util.regex.Pattern AMENITY_BEFORE_COUNT = java.util.regex.Pattern.compile(
            AMENITY_NOUN + "(?:은|는|이|가|을|를|도|만)?(?:[ \t]+(?:총|약|무려|최대|최소|딱|각각)){0,2}\\s*$");
    private static final java.util.regex.Pattern AMENITY_AFTER_COUNT = java.util.regex.Pattern.compile(
            "^\\s*(?:의|에|에서)?\\s*" + AMENITY_NOUN);
    private static final java.util.regex.Pattern NON_VENUE_HEADING = java.util.regex.Pattern.compile(
            "^\\s*(?:(?:(?:추천|대표|인기)\\s*)?메뉴|가격|운영시간|영업시간|주차(?:장|\\s*안내)?|예약(?:\\s*방법)?|이용\\s*안내|방문\\s*팁|꿀팁)"
                    + "(?:\\s*[:：]([^\\r\\n]*))?\\s*$");
    private static final List<String> SERP_PROVENANCE_FIELDS=List.of("externalAlias","lotAddress","name","observedPlaceUrl","roadAddress");
    private final PlaceCandidateResolutionService pipeline;
    private final SourceContextExtraction extraction;
    private final SourceContextSnapshot.Extraction metadata;
    private final SourceContextCacheIdentityUseCase identity;
    private final BooleanSupplier enabled,ready;
    private final ProviderConcurrencyCoordinator concurrency;
    private final NaverEntryDiscoveryService discovery;
    private final NeutralPlaceAccessUseCase access;
    private final NaverCandidateAuthorityUseCase identities;
    private final Clock clock;
    public NaverSourceResolutionService(PlaceCandidateResolutionService pipeline,SourceContextExtraction extraction,
            SourceContextSnapshot.Extraction metadata,SourceContextCacheIdentityUseCase identity,BooleanSupplier enabled,BooleanSupplier ready,
            ProviderConcurrencyCoordinator concurrency,NaverEntryDiscoveryService discovery,NeutralPlaceAccessUseCase access,NaverCandidateAuthorityUseCase identities,Clock clock) {
        this.pipeline=pipeline;this.extraction=extraction;this.metadata=metadata;this.identity=identity;this.enabled=enabled;this.ready=ready;
        this.concurrency=concurrency;this.discovery=discovery;this.access=access;this.identities=identities;this.clock=clock;
    }
    private AcquireCurrentPublicDocumentUseCase directAcquisition;
    private boolean directEnabled;
    private InstagramOcrSupplement instagramOcr;

    public NaverSourceResolutionService withInstagramOcr(InstagramOcrSupplement supplement) {
        this.instagramOcr = Objects.requireNonNull(supplement);
        return this;
    }
    public NaverSourceResolutionService withDirectAcquisition(AcquireCurrentPublicDocumentUseCase acquisition,boolean enabled) {
        this.directAcquisition=Objects.requireNonNull(acquisition);this.directEnabled=enabled;return this;
    }
    @Override public Optional<Result> preflightUnavailable(UUID owner,ResolvePlaceCandidatesCommand command) {
        boolean on=enabled.getAsBoolean()&&pipeline.sourceFeatureEnabled();
        if(!on)return Optional.of(new Unavailable(false));
        boolean available=on&&ready.getAsBoolean()&&pipeline.sourceRuntimeReady();
        return available?Optional.empty():Optional.of(new Unavailable(true));
    }
    @Override public Result resolveNaver(UUID owner,ResolvePlaceCandidatesCommand command){return execute(owner,null,command,enabled,ready,false,null,null).result();}
    @Override public Prepared prepareNaver(UUID owner,UUID epoch,ResolvePlaceCandidatesCommand command){return execute(owner,epoch,command,enabled,ready,true,null,null);}

    @Override
    public YoutubePrepared prepareYoutube(UUID owner, UUID epoch, ResolvePlaceCandidatesCommand command,
            YoutubeSelectionSource source, YoutubeAcquisition acquire) {
        long deadline = System.nanoTime() + command.requestBudget().toNanos();
        var state = access.state(owner);
        if (!epoch.equals(state.dataEpoch())) {
            throw new NeutralPlaceAccessUseCase.Rejected(NeutralPlaceAccessUseCase.Code.PLACE_DATA_EPOCH_CHANGED);
        }
        if (!enabled.getAsBoolean() || !ready.getAsBoolean() || !state.producerEnabled() || state.rightsPurged()
                || !discovery.configuredForSource()) {
            return YoutubePrepared.terminal("INFRASTRUCTURE_UNAVAILABLE", true);
        }
        var request = concurrency.acquireRequest(new RequestAdmissionCommand(ProviderRoute.PLACE_RESOLUTION,
                deadline, command.cancellation()::isCancelled, RequestAdmissionCommand.CallBudgetPolicy.LEGACY,
                RequestAdmissionCommand.SourceAcquisitionPolicy.YOUTUBE_ASK));
        if (!(request instanceof AdmissionResult.Granted granted)) {
            return YoutubePrepared.terminal("INFRASTRUCTURE_UNAVAILABLE", true);
        }
        try (var admission = granted.lease()) {
            BooleanSupplier cancelled = () -> command.cancellation().isCancelled() || admission.isCancellationRequested();
            var observed = clock.instant().truncatedTo(java.time.temporal.ChronoUnit.SECONDS);
            long remaining = deadline - System.nanoTime();
            if (remaining <= 0) return YoutubePrepared.terminal("PROCESSING_DEADLINE_EXCEEDED", false);
            if (cancelled.getAsBoolean()) return YoutubePrepared.terminal("PROCESSING_OUTCOME_UNKNOWN", false);
            command.progressObserver().observed(PlaceResolutionProgressObserver.Stage.COLLECTING_SOURCE);
            var verified = new java.util.concurrent.atomic.AtomicBoolean();
            Runnable verifyAskAnswer = () -> {
                if (verified.compareAndSet(false, true)) {
                    concurrency.recordVerifiedDirectSource(new VerifiedDirectSourceAdmission(admission));
                }
            };
            var analysis = acquire.acquire(command.requestId(), admission, java.time.Duration.ofNanos(remaining), cancelled,
                    verifyAskAnswer);
            if (analysis.places().isEmpty()) return youtubeTerminal(analysis.status());
            verifyAskAnswer.run();
            concurrency.activateNaverDiscovery(admission, NaverDiscoveryMode.SOURCE);
            command.progressObserver().observed(PlaceResolutionProgressObserver.Stage.CHECKING_LOCATIONS);
            return discoverYoutube(owner, epoch, source, analysis, admission, deadline, cancelled, observed);
        }
    }

    private static YoutubePrepared youtubeTerminal(YoutubeAnalysis.Status status) {
        return switch (status) {
            case NO_PLACES -> YoutubePrepared.terminal("NO_CANDIDATE", false);
            case UNSUPPORTED, NOT_AUTHORIZED -> YoutubePrepared.terminal("SOURCE_UNAVAILABLE", false);
            case INSUFFICIENT_CONTENT -> YoutubePrepared.terminal("RESULT_INVALID", false);
            case SESSION_EXPIRED, UNAVAILABLE, RATE_LIMITED ->
                YoutubePrepared.terminal("EXTRACTION_UNAVAILABLE", false);
            case DEADLINE -> YoutubePrepared.terminal("PROCESSING_DEADLINE_EXCEEDED", false);
            case CANCELLED, OUTCOME_UNKNOWN -> YoutubePrepared.terminal("PROCESSING_OUTCOME_UNKNOWN", false);
            case PLACES, PARTIAL -> throw new IllegalArgumentException("YouTube analysis missing places");
        };
    }

    private YoutubePrepared discoverYoutube(UUID owner, UUID epoch, YoutubeSelectionSource source,
            YoutubeAnalysis analysis, AdmissionLease admission, long deadline, BooleanSupplier cancelled,
            java.time.Instant observed) {
        var rows = new ArrayList<NaverPlaceSelection.Entry>();
        var inventory = new ArrayList<NaverSelectionProofUseCase.Observed>();
        boolean incomplete = analysis.status() == YoutubeAnalysis.Status.PARTIAL;
        for (var place : analysis.places()) {
            if (cancelled.getAsBoolean()) return youtubeTerminal(YoutubeAnalysis.Status.CANCELLED);
            if (deadline - System.nanoTime() <= 0) {
                incomplete = true;
                break;
            }
            var name = youtubeField(place.name());
            if (name.value() == null) {
                incomplete = true;
                continue;
            }
            var branch = youtubeField(place.branchHint());
            var region = youtubeField(place.region());
            var address = youtubeField(place.addressHint());
            incomplete |= !branch.warningCodes().isEmpty() || !region.warningCodes().isEmpty() || !address.warningCodes().isEmpty();
            String entry = "pc-" + (rows.size() + 1);
            NaverEntryDiscoveryService.Lookup found;
            try {
                found = discovery.discoverYoutube(admission, name.value(), branch.value(), address.value(),
                        region.value(), deadline, cancelled, () -> authorizeLocal(owner, epoch), rows.size());
            } catch (NaverDiscoveryDispatcher.Rejected rejected) {
                if (cancelled.getAsBoolean()) return youtubeTerminal(YoutubeAnalysis.Status.CANCELLED);
                found = notStarted();
            }
            var lookup = project(owner, epoch, entry, reviewExplicitBranch(branch.value(), found), deadline, inventory);
            var evidence = NaverAddressEvidence.source(address.value(), region.value());
            var area = evidence == null ? null : new PlaceCandidateResolutionResponseV4.Region(
                    address.value() == null ? "PLACE" : region.value() == null ? "ADDRESS" : "ADDRESS_AND_PLACE",
                    NaverAddressEvidence.collectionAndEntry(address.value(), region.value()), evidence.firstLevel(),
                    evidence.firstLevel() == null ? List.of() : evidence.cityDistrict(),
                    evidence.firstLevel() == null ? null : "ALIAS_TABLE", "korean-admin-region-v2");
            var regionStatus = area == null ? PlaceCandidateResolutionResponse.RegionStatus.MISSING
                    : area.canonicalFirstLevel() == null ? PlaceCandidateResolutionResponse.RegionStatus.RAW
                    : PlaceCandidateResolutionResponse.RegionStatus.CANONICAL;
            var recovery = candidateRecovery(false, lookup);
            rows.add(new NaverPlaceSelection.Entry(entry, name, branch, region, address, youtubeField(null), area, regionStatus,
                    lookup, "NAMED", recovery, null));
            incomplete |= found.deadlineReached() || lookup.status() == NaverPlaceLookup.Status.NOT_STARTED
                    || lookup.status() == NaverPlaceLookup.Status.SOURCE_INCOMPLETE;
        }
        if (cancelled.getAsBoolean()) return youtubeTerminal(YoutubeAnalysis.Status.CANCELLED);
        if (rows.isEmpty()) return youtubeTerminal(deadline - System.nanoTime() <= 0
                ? YoutubeAnalysis.Status.DEADLINE : YoutubeAnalysis.Status.INSUFFICIENT_CONTENT);
        var rights = new ArrayList<NeutralPlaceAccessUseCase.Binding>();
        rights.add(access.bind(owner, epoch, NeutralPlaceAccessUseCase.Source.NAVER_LOCAL, List.of("name")));
        for (var candidate : inventory) rights.addAll(candidate.rightsBindings());
        var bindings = mergeRights(rights);
        access.require(owner, epoch, bindings, true);
        var diagnostic = rows.stream().map(row -> row.lookup().diagnostic()).filter(Objects::nonNull)
                .findFirst().orElse(null);
        var recovery = rootRecovery(rows.stream().map(NaverPlaceSelection.Entry::recovery).toList(), incomplete);
        String outcome = !inventory.isEmpty() ? "READY" : diagnostic != null ? "PLACE_PROVIDER_UNAVAILABLE" : "NO_CANDIDATE";
        var selection = new YoutubeDurableSelection(YoutubeDurableSelection.SCHEMA_VERSION, epoch, source, rows,
                recovery, diagnostic, inventory, bindings, observed);
        boolean partial = incomplete || !inventory.isEmpty() && rows.stream().anyMatch(row -> row.lookup().candidates().isEmpty());
        return new YoutubePrepared(outcome, false, selection, partial);
    }

    private static QualityPlaceSelection.Field youtubeField(String value) {
        if (value != null && value.getBytes(java.nio.charset.StandardCharsets.UTF_8).length > 512) {
            return new QualityPlaceSelection.Field(null, List.of("EVIDENCE_MISMATCH"));
        }
        return new QualityPlaceSelection.Field(value, List.of());
    }

    @Override public Prepared prepareNaver(UUID owner,UUID epoch,ResolvePlaceCandidatesCommand command,DirectAcquisition direct) {
        if(!directEnabled||directAcquisition==null){
            SourcePipelineObserver.noDispatch(command.pipelineObserver(),SourcePipelineObserver.Disposition.PRE_DISPATCH_REJECTED);
            throw new IllegalStateException("direct source preparation disabled");
        }
        try (var ocr = direct.ocr() == null || instagramOcr == null ? null : instagramOcr.start(direct.ocr())) {
            var strategy = new PlaceCandidateResolutionService.DirectSourceStrategy(directAcquisition,
                    direct.fallback(), ocr == null ? ignored -> Optional.empty() : ocr::structuredCaption);
            return execute(owner,epoch,command,enabled,ready,true,strategy,ocr);
        }
    }
    @Override public TikTokPrepared prepareTikTok(UUID owner, UUID epoch, ResolvePlaceCandidatesCommand command,
            TikTokAcquisition acquire) {
        return prepareTikTok(owner, epoch, command, acquire, null);
    }

    @Override public TikTokPrepared prepareTikTok(UUID owner, UUID epoch, ResolvePlaceCandidatesCommand command,
            TikTokAcquisition acquire, OcrAdmission photoAdmission) {
        var source = new java.util.concurrent.atomic.AtomicReference<TikTokSelectionSource>();
        try (var ocr = photoAdmission == null || instagramOcr == null ? null : instagramOcr.start(photoAdmission)) {
            var prepared = execute(owner, epoch, command, enabled, discovery::configuredForSource, true, null, ocr, acquire, source);
            return new TikTokPrepared(prepared, source.get());
        }
    }

    private Prepared execute(UUID owner,UUID expectedEpoch,ResolvePlaceCandidatesCommand command,BooleanSupplier on,BooleanSupplier available,
            boolean async,PlaceCandidateResolutionService.DirectSourceStrategy direct, InstagramOcrSupplement.Run ocr) {
        return execute(owner, expectedEpoch, command, on, available, async, direct, ocr, null, null);
    }

    private Prepared execute(UUID owner, UUID expectedEpoch, ResolvePlaceCandidatesCommand command, BooleanSupplier on,
            BooleanSupplier available, boolean async, PlaceCandidateResolutionService.DirectSourceStrategy direct,
            InstagramOcrSupplement.Run ocr,
            TikTokAcquisition acquireTikTok,
            java.util.concurrent.atomic.AtomicReference<TikTokSelectionSource> tiktokSource) {
        if(!on.getAsBoolean()){
            SourcePipelineObserver.noDispatch(command.pipelineObserver(),SourcePipelineObserver.Disposition.PRE_DISPATCH_REJECTED);
            return new Prepared(new Unavailable(false),List.of(),null,List.of());
        }
        final NeutralPlaceAccessUseCase.State state;
        final UUID epoch;
        try {
            state=access.state(owner);epoch=expectedEpoch==null?state.dataEpoch():expectedEpoch;
            if(!epoch.equals(state.dataEpoch()))throw new NeutralPlaceAccessUseCase.Rejected(NeutralPlaceAccessUseCase.Code.PLACE_DATA_EPOCH_CHANGED);
        } catch(NeutralPlaceAccessUseCase.Rejected rejected) {
            SourcePipelineObserver.noDispatch(command.pipelineObserver(),SourcePipelineObserver.Disposition.PRE_DISPATCH_REJECTED);
            throw rejected; // Only this pre-core guard proves nonstart; downstream rights failures remain unknown.
        }
        var inventory=new ArrayList<NaverSelectionProofUseCase.Observed>();
        var ocrEntries = new ArrayList<NaverPlaceSelection.Entry>();
        var captionRights = new java.util.concurrent.atomic.AtomicReference<List<NeutralPlaceAccessUseCase.Binding>>();
        var resultRights=new ArrayList<NeutralPlaceAccessUseCase.Binding>();
        var snapshotReference=new java.util.concurrent.atomic.AtomicReference<VerifiedPlaceSaveHandoff.SourceContextReference>();
        var projection=new java.util.concurrent.atomic.AtomicReference<SourceProjection>();
        var mode=new PlaceCandidateResolutionService.SourceResolutionMode<Result>() {
            public boolean enabled(){return on.getAsBoolean()&&state.producerEnabled();}
            public boolean ready(){return available.getAsBoolean();}
            public SourceContextCacheIdentityUseCase identity(){return identity;}
            public RequestAdmissionCommand.CallBudgetPolicy callBudgetPolicy(){return RequestAdmissionCommand.CallBudgetPolicy.NAVER_SOURCE_RECOVERY_V1;}
            public SourceContextExtraction extraction(){
                return active -> extraction.extractSourceContext(new CollectionContextExtractionCommand(
                        active.requestId(), active.boundedCaption(), active.context(), active.remainingRequestBudget(),
                        () -> {
                            if (active.cancellation().isCancelled()) return true;
                            var current = access.state(owner);
                            if (!epoch.equals(current.dataEpoch()) || !current.producerEnabled() || current.rightsPurged()) return true;
                            return !authorizeLocal(owner, epoch);
                        }, active.admissionLease(), active.diagnostics(), active.invocationObserver(),active.modelDispatchObserver()));
            }
            public SourceContextSnapshot.Extraction extractionMetadata(){return metadata;}
            public Result rejected(ResolvePlaceCandidatesResult.InputFailure failure){return new Rejected(failure);}
            public Result terminal(PlaceCandidateResolutionResponseV3 response){
                if(async){projection.set(SourceProjection.terminal("EXTRACTION_UNAVAILABLE",response.retryable()));return null;}
                return new Resolved(terminalResponse(response,epoch));
            }
            public Result directTerminal(String outcome,boolean retryable){
                if(!async)throw new IllegalStateException("direct sync terminal forbidden");
                projection.set(SourceProjection.terminal(outcome,retryable));return null;
            }
            @Override public Result verifiedEmptyCaption(ResolvePlaceCandidatesCommand active, long deadline,
                    NormalizedInstagramUrl target, AdmissionLease admission) {
                var evidence = ocr.supplement(active, deadline, admission,
                        ProviderConcurrencyCoordinator.SourceOcrTrigger.VERIFIED_EMPTY, target, "", null, pipeline::ocrModelContext);
                if (!evidence.isEmpty() && ocr.current() && deadline - System.nanoTime() > 0) {
                    concurrency.activateNaverDiscovery(admission, NaverDiscoveryMode.SOURCE);
                    active.progressObserver().observed(PlaceResolutionProgressObserver.Stage.CHECKING_LOCATIONS);
                    captionRights.set(captionRights(owner, epoch, resultRights, inventory));
                    appendOcr(owner, epoch, active, admission, deadline, ocr, evidence, List.of(), ocrEntries, inventory);
                }
                var source = new VerifiedPlaceSaveHandoff.Source(target.normalizedUrl(), "INSTAGRAM", "POST", null);
                projection.set(new SourceProjection(source, null, List.of(), "NO_CANDIDATE",
                        "NO_CANDIDATE", "NO_PLACE_EVIDENCE", false, List.of(),
                        new PlaceCandidateResolutionResponseV4.Recovery("NO_CANDIDATE_FOUND", "SEARCH"), null));
                return null;
            }
            public Result currentWinner(ResolvePlaceCandidatesCommand active,long deadline,CurrentPublicSource source,PlaceResolutionProjectionMapper.Acquired acquired,
                    String caption,SourceContextCacheRecord record,PlaceCandidateResolutionResponseV3.ContextOrigin origin,AdmissionLease admission) {
                return currentWinner(active,deadline,source,acquired,caption,record,origin,admission,PlaceExtractionDiagnostics.Capture.NONE);
            }
            public Result currentWinner(ResolvePlaceCandidatesCommand active,long deadline,CurrentPublicSource source,PlaceResolutionProjectionMapper.Acquired acquired,
                    String caption,SourceContextCacheRecord record,PlaceCandidateResolutionResponseV3.ContextOrigin origin,AdmissionLease admission,
                    PlaceExtractionDiagnostics.Capture diagnostic) {
                var savedSource = async ? new VerifiedPlaceSaveHandoff.Source(source.target().normalizedUrl(), "INSTAGRAM",
                        source.resolvedContentType().name(), source.previewUrl() == null ? null
                        : new VerifiedPlaceSaveHandoff.PreviewObservation(source.previewUrl(), source.collectedAt().getEpochSecond(),
                                "PRIVATE_CARD_EXTERNAL_URL_REFERENCE_V1")) : null;
                return resolvedSource(active, deadline, source.target(), savedSource,
                        source.method() == CurrentPublicSource.Method.SERVER_PUBLIC_HTML_V1,
                        acquired, caption, record, origin, admission, diagnostic);
            }
            @Override public Result structuredCaptionWinner(ResolvePlaceCandidatesCommand active, long deadline, NormalizedInstagramUrl target,
                    String caption, SourceContextCacheRecord record, PlaceCandidateResolutionResponseV3.ContextOrigin origin,
                    AdmissionLease admission, PlaceExtractionDiagnostics.Capture diagnostic) {
                return resolvedSource(active, deadline, target,
                        new VerifiedPlaceSaveHandoff.Source(target.normalizedUrl(), "INSTAGRAM", "POST", null),
                        true, null, caption, record, origin, admission, diagnostic);
            }
            @Override public Result tiktokWinner(ResolvePlaceCandidatesCommand active, long deadline,
                    TikTokCaption observed, SourceContextSnapshot snapshot,
                    AdmissionLease admission) {
                tiktokSource.set(observed.source());
                if (snapshot == null) {
                    if (ocr != null && observed.carousel() != null && observed.caption().isEmpty()) {
                        var evidence = ocr.supplement(active, deadline, admission,
                                ProviderConcurrencyCoordinator.SourceOcrTrigger.VERIFIED_EMPTY, observed.carousel(),
                                "", null, pipeline::ocrModelContext);
                        if (!evidence.isEmpty() && ocr.current() && !active.cancellation().isCancelled()
                                && deadline - System.nanoTime() > 0) {
                            concurrency.activateNaverDiscovery(admission, NaverDiscoveryMode.SOURCE);
                            active.progressObserver().observed(PlaceResolutionProgressObserver.Stage.CHECKING_LOCATIONS);
                            captionRights.set(captionRights(owner, epoch, resultRights, inventory));
                            appendOcr(owner, epoch, active, admission, deadline, ocr, evidence, List.of(), ocrEntries, inventory);
                        }
                    }
                    projection.set(new SourceProjection(null, null, List.of(), "NO_CANDIDATE", "SOURCE_INCOMPLETE",
                            "NO_PLACE_EVIDENCE", false, List.of(),
                            new PlaceCandidateResolutionResponseV4.Recovery("SOURCE_INCOMPLETE", "SEARCH"), null));
                    return null;
                }
                return resolvedSource(active, deadline, null, null, true, null, observed.caption(), null, snapshot,
                        PlaceCandidateResolutionResponseV3.ContextOrigin.GEMINI_CURRENT_REQUEST, admission, PlaceExtractionDiagnostics.Capture.NONE,
                        observed.carousel());
            }

            private Result resolvedSource(ResolvePlaceCandidatesCommand active, long deadline, NormalizedInstagramUrl target,
                    VerifiedPlaceSaveHandoff.Source savedSource, boolean directlyVerified, PlaceResolutionProjectionMapper.Acquired acquired,
                    String caption, SourceContextCacheRecord record, PlaceCandidateResolutionResponseV3.ContextOrigin origin,
                    AdmissionLease admission, PlaceExtractionDiagnostics.Capture diagnostic) {
                return resolvedSource(active, deadline, target, savedSource, directlyVerified, acquired, caption, record,
                        record.snapshot(), origin, admission, diagnostic, null);
            }

            private Result resolvedSource(ResolvePlaceCandidatesCommand active, long deadline, NormalizedInstagramUrl target,
                    VerifiedPlaceSaveHandoff.Source savedSource, boolean directlyVerified, PlaceResolutionProjectionMapper.Acquired acquired,
                    String caption, SourceContextCacheRecord record, SourceContextSnapshot snapshot,
                    PlaceCandidateResolutionResponseV3.ContextOrigin origin, AdmissionLease admission,
                    PlaceExtractionDiagnostics.Capture diagnostic, TikTokCarousel carousel) {
                if(!SourceContextSnapshot.QUALITY_SCHEMA_VERSION.equals(snapshot.schemaVersion()))throw new IllegalArgumentException("Naver requires source entry snapshot");
                // OCR must finish before map lookup and leave the existing lookup window for caption rows.
                long ocrDeadline = snapshot.placeContexts().isEmpty() ? deadline
                        : deadline - PlaceResolutionContract.LOOKUP_PHASE_DEADLINE.toNanos();
                var trigger = InstagramOcrSupplement.captionTrigger(snapshot);
                var photoEvidence = List.<InstagramOcrEvidence.Place>of();
                if (ocr != null && directlyVerified) {
                    String region = snapshot.collectionContext().regionText().value();
                    if (acquireTikTok == null) {
                        photoEvidence = ocr.supplement(active, ocrDeadline, admission, trigger, target, caption,
                                region, pipeline::ocrModelContext);
                    } else if (carousel != null && snapshot.placeContexts().isEmpty() &&
                            trigger == ProviderConcurrencyCoordinator.SourceOcrTrigger.NO_SUPPORTED_PLACE) {
                        photoEvidence = ocr.supplement(active, ocrDeadline, admission, trigger, carousel, caption,
                                region, pipeline::ocrModelContext);
                    }
                }
                boolean deadlineReached = active.cancellation().isCancelled() || deadline - System.nanoTime() <= 0;
                if (!deadlineReached) concurrency.activateNaverDiscovery(admission,NaverDiscoveryMode.SOURCE);
                if (record != null) snapshotReference.set(new VerifiedPlaceSaveHandoff.SourceContextReference(record.snapshotId(),record.digests().sourceContentSha256(),record.digests().extractionContractSha256(),record.digests().extractionOutputSha256()));
                var fields=PlaceResolutionProjectionMapper.placeContexts(snapshot,caption);var rows=new ArrayList<Place>();
                String verifiedAddressCandidateId = null;
                var confirmations = new ArrayList<NaverDurableSourceUseCase.Confirmation>();
                for(int i=0;i<fields.size();i++) {
                    var field=PlaceResolutionProjectionMapper.placeFields(fields.get(i));var entry=snapshot.placeContexts().get(i);
                    String name=field.placeName().value(),branch=field.branchHint().value(),address=field.addressHint().value(),region=NaverAddressEvidence.collectionAndEntry(field.regionHint().value(),snapshot.collectionContext().regionText().value());
                    var plan=NaverEntryQueryPlan.plan(name,address,region,field.contextHint().value());
                    // Authorize a possible exchange before dispatch; a complete address needs no category hint.
                    if(!deadlineReached&&plan.kind()!=NaverEntryQueryPlan.Kind.UNRESOLVED&&plan.kind()!=NaverEntryQueryPlan.Kind.QUERY_TOO_LONG) {
                        var rightsSource=plan.kind()==NaverEntryQueryPlan.Kind.NAMED?NeutralPlaceAccessUseCase.Source.NAVER_LOCAL:NeutralPlaceAccessUseCase.Source.NAVER_SERP_DISCOVERY;
                        access.bind(owner,epoch,rightsSource,plan.kind()==NaverEntryQueryPlan.Kind.NAMED?NaverCandidateFactory.LOCAL_FIELDS:SERP_PROVENANCE_FIELDS);
                        resultRights.add(access.bind(owner,epoch,rightsSource,List.of("name")));
                    }
                    NaverEntryDiscoveryService.Lookup found;
                    if(deadlineReached||active.cancellation().isCancelled()||deadline-System.nanoTime()<=0) {
                        deadlineReached=true;found=notStarted();
                    } else {
                        try {found=discovery.discoverSource(admission,name,branch,address,region,field.contextHint().value(),deadline,active.cancellation()::isCancelled,()->authorizeLocal(owner,epoch),diagnostic,i);}
                        catch(NaverDiscoveryDispatcher.Rejected denied) {
                            if(denied.outcome()==AdmissionOutcome.QUEUE_FULL)throw denied;
                            deadlineReached=true;found=notStarted();
                        }
                    }
                    found = reviewUnlocatedAddress(snapshot, caption, i, found);
                    found = reviewExplicitBranch(branch, found);
                    var projected=project(owner,epoch,field.placeContextId(),found,deadline,inventory,confirmations);
                    if (found.uniqueSourceAddress()) verifiedAddressCandidateId = projected.candidates().getFirst().candidateId();
                    deadlineReached|=found.deadlineReached();
                    var evidence=NaverAddressEvidence.source(address,region);
                    PlaceCandidateResolutionResponseV4.Region effective=evidence==null?null:new PlaceCandidateResolutionResponseV4.Region(
                            address==null?(field.regionHint().value()==null?"COLLECTION":snapshot.collectionContext().regionText().value()==null?"PLACE":"COLLECTION_AND_PLACE"):(field.regionHint().value()==null?"ADDRESS":"ADDRESS_AND_PLACE"),NaverAddressEvidence.collectionAndEntry(address,region),
                            evidence.firstLevel(),evidence.firstLevel()==null?List.of():evidence.cityDistrict(),evidence.firstLevel()==null?null:"ALIAS_TABLE", "korean-admin-region-v2");
                    var regionStatus=effective==null?PlaceCandidateResolutionResponse.RegionStatus.MISSING:effective.canonicalFirstLevel()==null?PlaceCandidateResolutionResponse.RegionStatus.RAW:PlaceCandidateResolutionResponse.RegionStatus.CANONICAL;
                    var recovery=rowRecovery(entry,projected);
                    rows.add(new Place(field.placeContextId(),field.placeName(),field.branchHint(),field.regionHint(),field.addressHint(),field.contextHint(),effective,regionStatus,projected,entry.identityKind().name(),recovery,acquireTikTok == null ? QualityPlaceCandidateResolutionService.sourceInformation(entry.placeContext()) : null));
                    if(active.cancellation().isCancelled()||deadline-System.nanoTime()<=0)deadlineReached=true;
                }
                if (!deadlineReached && ocr != null && carousel != null && verifiedTikTokShortfall(snapshot, rows, inventory)) {
                    photoEvidence = ocr.supplement(active, deadline, admission,
                            ProviderConcurrencyCoordinator.SourceOcrTrigger.TIKTOK_VERIFIED_COUNT_SHORTFALL,
                            carousel, caption, snapshot.collectionContext().regionText().value(), pipeline::ocrModelContext);
                }
                if (!deadlineReached && !photoEvidence.isEmpty()) {
                    photoEvidence = photoEvidence.stream().filter(place -> !alreadyNamedInCaption(place, snapshot)).toList();
                }
                if (!deadlineReached && !photoEvidence.isEmpty()) {
                    active.progressObserver().observed(PlaceResolutionProgressObserver.Stage.CHECKING_LOCATIONS);
                    captionRights.set(captionRights(owner, epoch, resultRights, inventory));
                    appendOcr(owner, epoch, active, admission, deadline, ocr, photoEvidence, rows, ocrEntries, inventory);
                }
                var outcome=aggregate(snapshot,rows,deadlineReached);var warnings=new ArrayList<ResolutionWarningCode>();
                for(String warning:snapshot.contextExtraction().warningCodes())if(List.of("PLACE_CONTEXT_LIMIT_REACHED","SOME_PLACE_NAMES_MISSING").contains(warning))warnings.add(ResolutionWarningCode.valueOf(warning));
                if(rows.stream().flatMap(r->r.lookup().candidates().stream()).anyMatch(c->c.regionMatch()!=NaverPlaceCandidate.Match.MATCHED))warnings.add(ResolutionWarningCode.SOME_CANDIDATES_UNVERIFIED);
                if(rows.stream().anyMatch(r->r.lookup().diagnostic()!=null))warnings.add(ResolutionWarningCode.SOME_LOOKUPS_FAILED);
                if(rows.stream().anyMatch(r->!r.lookup().warningCodes().isEmpty()))warnings.add(ResolutionWarningCode.CANDIDATE_LIMIT_REACHED);
                if(!inventory.isEmpty()&&List.of("READY","PARTIAL").contains(outcome.status()))warnings.add(ResolutionWarningCode.SAVE_PROOF_UNAVAILABLE);
                warnings.sort(Comparator.comparingInt(Enum::ordinal));
                if(!inventory.isEmpty())access.require(owner,epoch,inventory.stream().flatMap(c->c.rightsBindings().stream()).toList(),true);
                if(async){
                    boolean completed = !deadlineReached && !active.cancellation().isCancelled()
                            && deadline - System.nanoTime() > 0;
                    boolean captionOnly = completed && (acquireTikTok != null || photoEvidence.isEmpty());
                    boolean incompletePlaceCoverage = !completed || (!rows.isEmpty() && captionMissingPlace(snapshot, caption));
                    boolean verifiedNamedPlaceCoverage = captionOnly && !incompletePlaceCoverage
                            && verifiedNamedPlaceCoverage(snapshot);
                    var optionalAttributionRows = new HashSet<String>();
                    if (captionOnly) {
                        for (int i = 0; i < rows.size(); i++) {
                            var entry = snapshot.placeContexts().get(i);
                            var row = rows.get(i);
                            if (entry.placeContext().status() == SourceContextSnapshot.PlaceContextStatus.AMBIGUOUS_ATTRIBUTION
                                    && !row.lookup().candidates().isEmpty()
                                    && PlaceCandidateResolutionResponseV4.Recovery.NONE.equals(candidateRecovery(entry, row.lookup()))) {
                                optionalAttributionRows.add(row.placeContextId());
                            }
                        }
                    }
                    projection.set(new SourceProjection(savedSource,PlaceResolutionProjectionMapper.sourcePresentation(snapshot),rows,snapshot.contextExtraction().status().name(),
                            outcome.status(),outcome.reason(),outcome.retryable(),warnings,rootRecovery(snapshot,rows),diagnostic(rows),
                            verifiedNamedPlaceCoverage, incompletePlaceCoverage, optionalAttributionRows,
                            captionOnly && !incompletePlaceCoverage && rows.size() == 1
                                    && snapshot.contextExtraction().status() == ContextExtractionStatus.SUCCEEDED
                                    && "READY".equals(outcome.status()) && "ADDRESS_ONLY".equals(rows.getFirst().identityKind())
                                    && snapshot.placeContexts().getFirst().placeContext().status() != SourceContextSnapshot.PlaceContextStatus.AMBIGUOUS_ATTRIBUTION
                                    ? verifiedAddressCandidateId : null, confirmations));
                    return null;
                }
                if(acquired==null)throw new IllegalStateException("synchronous Naver requires Apify adapter");
                return new Resolved(new NaverPlaceCandidateResolutionResponse(NaverPlaceCandidateResolutionResponse.SCHEMA,"NAVER_V1",epoch,active.requestId(),NaverPlaceCandidateResolutionResponse.POLICY,
                        acquired.input(),acquired.access(),PlaceCandidateResolutionService.v3Document(acquired.document()),PlaceCandidateResolutionService.v3Acquisition(acquired.acquisition()),PlaceCandidateResolutionService.v3Cleanup(acquired.cleanup()),
                        PlaceResolutionProjectionMapper.contextStage(snapshot,origin),PlaceResolutionProjectionMapper.collectionContext(PlaceResolutionProjectionMapper.collectionContext(snapshot.collectionContext(),caption)),
                        PlaceResolutionProjectionMapper.sourcePresentation(snapshot),rows,null,outcome.status(),outcome.reason(),warnings,outcome.retryable(),rootRecovery(snapshot,rows),diagnostic(rows)));
            }
        };
        var result = acquireTikTok != null ? pipeline.resolveTikTok(command, mode, acquireTikTok)
                : direct == null ? pipeline.resolveSource(command, mode) : pipeline.resolveSource(command, mode, direct);
        for(var observed:inventory)resultRights.addAll(observed.rightsBindings());
        if((projection.get()!=null&&List.of("SUCCEEDED","PARTIAL","NO_CANDIDATE").contains(projection.get().contextStatus())
                || result instanceof Resolved r&&List.of("SUCCEEDED","PARTIAL","NO_CANDIDATE").contains(r.response().contextExtraction().status().name()))&&resultRights.isEmpty())
            resultRights.add(access.bind(owner,epoch,NeutralPlaceAccessUseCase.Source.NAVER_LOCAL,List.of("name")));
        return new Prepared(result,inventory,snapshotReference.get(),mergeRights(resultRights),projection.get(),ocrEntries,
                ocrEntries.isEmpty() ? null : captionRights.get());
    }
    private static boolean verifiedTikTokShortfall(SourceContextSnapshot snapshot, List<Place> rows,
            List<NaverSelectionProofUseCase.Observed> observations) {
        var declared = snapshot.collectionContext().declaredPlaceCount();
        if (rows.isEmpty() || rows.size() == 10 || declared.value() == null || declared.evidenceRef() == null
                || !declared.warningCodes().isEmpty()
                || rows.stream().anyMatch(row -> row.lookup().status() != NaverPlaceLookup.Status.SINGLE_CANDIDATE
                        || row.lookup().diagnostic() != null || row.lookup().candidates().size() != 1
                        || !PlaceCandidateResolutionResponseV4.Recovery.NONE.equals(row.recovery()))) return false;
        long distinct = observations.stream().map(observed -> {
            var content = observed.observation().content();
            return NaverPublicPlaceIdentity.fromProjection(content.name(), content.roadAddress(), content.lotAddress());
        }).distinct().count();
        return declared.value() > distinct;
    }

    private static NaverEntryDiscoveryService.Lookup reviewExplicitBranch(String branch, NaverEntryDiscoveryService.Lookup found) {
        if (branch == null || !branch.strip().endsWith("점")) return found;
        var candidates = found.candidates().stream().map(candidate -> {
            String name = java.text.Normalizer.normalize(candidate.place().name(), java.text.Normalizer.Form.NFC);
            var suffix = java.util.regex.Pattern.compile("(?:^|[\\p{Z}\\s(])([가-힣a-zA-Z0-9]+점)[)\\p{Z}\\s]*$").matcher(name);
            boolean conflict = suffix.find() && !com.pinpop.placeresolution.domain.region.NaverSourceCandidateMatch
                    .exactlyMatches(branch, suffix.group(1));
            return conflict && !candidate.requiresConfirmation() ? new NaverEntryDiscoveryService.Candidate(candidate.place(),
                    com.pinpop.placeresolution.domain.region.NaverRegionComparison.Match.UNVERIFIABLE,
                    candidate.floor(),candidate.unit(),candidate.serpMapLink()) : candidate;
        }).toList();
        return new NaverEntryDiscoveryService.Lookup(found.outcome(),candidates,found.diagnostic(),found.observed(),
                found.rejected(),found.filtered(),found.counts(),found.limitReached(),found.deadlineReached(),found.uniqueSourceAddress());
    }

    private static NaverEntryDiscoveryService.Lookup reviewUnlocatedAddress(SourceContextSnapshot snapshot,
            String caption, int index, NaverEntryDiscoveryService.Lookup found) {
        var identity = snapshot.placeContexts().get(index).identityContext();
        if (!identity.placeName().isPresent()
                || found.candidates().isEmpty() || found.candidates().stream().anyMatch(NaverEntryDiscoveryService.Candidate::requiresConfirmation))
            return found;
        var names = snapshot.placeContexts().stream().map(p -> p.identityContext().placeName().isPresent()
                        ? p.identityContext().placeName().evidenceRef() : p.identityContext().addressHint().evidenceRef())
                .map(ref -> new SourceCaptionOwnershipV2.Range(ref.startCodePoint(), ref.endCodePoint())).toList();
        var counts = snapshot.contextExtraction().qualityCounts();
        var layout = SourceCaptionOwnershipV2.layout(caption,names,counts.rawEntryCount()-counts.excludedEntryCount(),
                names.size(),counts.duplicateEntryCount());
        var owner = layout.identityWindow(index, SourceCaptionOwnershipV2.HintKind.ADDRESS);
        var owned = EvidenceOffsets.codePointSlice(caption,owner.start(),owner.end());
        var addresses = ownedAddressLines(owned);
        if (identity.addressHint().isPresent()) {
            // A model may copy only the building prefix and omit the actual caption's floor/unit.
            // Compare those qualifiers only within the same owned observed building.
            var copied = observedBuildingAddress(identity.addressHint().value());
            var qualified = new ArrayList<>(addresses.stream().filter(address -> observedBuildingAddress(address)
                    .filter(actual -> copied.isPresent() && observedNumberedLocator(actual).equals(observedNumberedLocator(copied.orElseThrow())))
                    .isPresent()).toList());
            var ref = identity.addressHint().evidenceRef();
            String remainder = SourceCaptionOwnershipV2.normalizeObservedAddressNumbers(
                    EvidenceOffsets.codePointSlice(caption, ref.endCodePoint(), owner.end()));
            String actual = identity.addressHint().value();
            for (int qualifier=0; qualifier<2; qualifier++) {
                var next = java.util.regex.Pattern.compile("^[\\p{Z}\\t\\r]*(?:\\n[\\p{Z}\\t\\r]*)?(?:(?:지하)?[0-9]+층|[0-9]+호)(?=[\\p{Z}\\s]|$)").matcher(remainder);
                if (!next.find()) break;
                actual += next.group(); remainder = remainder.substring(next.end());
            }
            qualified.add(actual);
            return reviewOwnedQualifiers(found, qualified);
        }
        // A failed location with another entry's real address cannot become an unqualified name-only save.
        boolean foreignAddress = !identity.addressHint().warningCodes().isEmpty()
                && addresses.isEmpty() && SourceCaptionOwnershipV2.addressShape(caption);
        var candidates = found.candidates().stream().map(candidate -> {
            boolean conflict = foreignAddress || addresses.stream().anyMatch(address ->
                    differentObservedBuilding(address, candidate.place())
                    || NaverAddressEvidence.compare(address,null,candidate.place().roadAddress(),candidate.place().lotAddress())
                            == com.pinpop.placeresolution.domain.region.NaverRegionComparison.Match.CONFLICTED
                    || !(NaverAddressEvidence.exactAddressMatch(address,candidate.place().roadAddress(),candidate.place().lotAddress())
                        || NaverAddressEvidence.looseAddressMatch(address,null,candidate.place().roadAddress(),candidate.place().lotAddress()))
                    || observedQualifierConflict(address, candidate.place()));
            return conflict ? new NaverEntryDiscoveryService.Candidate(candidate.place(),
                    com.pinpop.placeresolution.domain.region.NaverRegionComparison.Match.UNVERIFIABLE,
                    candidate.floor(),candidate.unit(),candidate.serpMapLink()) : candidate;
        }).toList();
        return new NaverEntryDiscoveryService.Lookup(found.outcome(),candidates,found.diagnostic(),found.observed(),
                found.rejected(),found.filtered(),found.counts(),found.limitReached(),found.deadlineReached(),found.uniqueSourceAddress());
    }

    private static List<String> ownedAddressLines(String owned) {
        var addresses = new ArrayList<String>();
        boolean continuation = false;
        String prefix = "";
        for (String raw : owned.split(CAPTION_LINE_BREAK)) {
            String line = raw.replaceFirst("^[\\p{Z}\\s]*(?:📍[\\p{Z}\\s]*)?(?:주소[\\p{Z}\\s]*[:：][\\p{Z}\\s]*)?", "").strip();
            if (line.isEmpty()) {
                prefix = "";
                continuation = false;
                continue;
            }
            String joined = prefix.isEmpty() ? line : prefix + " " + line;
            if (observedBuildingAddress(joined).isPresent()
                    || SourceCaptionOwnershipV2.addressShape(SourceCaptionOwnershipV2.normalizeObservedAddressNumbers(line))) {
                addresses.add(joined);
                prefix = "";
                continuation = true;
            } else if (continuation && SourceCaptionOwnershipV2.normalizeObservedAddressNumbers(line).matches("(?:(?:지하)?[0-9]+층|[0-9]+호)(?:[\\p{Z}\\s]+(?:(?:지하)?[0-9]+층|[0-9]+호))*")) {
                addresses.set(addresses.size()-1, addresses.getLast()+" "+line);
            } else {
                continuation = false;
                String[] tokens = joined.split("[\\p{Z}\\s]+");
                var region = tokens.length == 0 ? null : NaverAddressEvidence.parse(tokens[0], false);
                boolean administrative = tokens.length <= 4 && region != null && region.firstLevel() != null
                        && Arrays.stream(tokens).skip(1).allMatch(token -> token.matches("[가-힣0-9]+(?:시|군|구|읍|면|동|리|가)"));
                prefix = administrative ? joined : "";
            }
        }
        return List.copyOf(addresses);
    }

    private static String observedNumberedLocator(NaverBuildingAddress address) {
        String building = address.building();
        int number = building.lastIndexOf(' ');
        return building.substring(building.lastIndexOf(' ',number-1)+1);
    }

    private static Optional<NaverBuildingAddress> observedBuildingAddress(String address) {
        return NaverBuildingAddress.parse(SourceCaptionOwnershipV2.normalizeObservedAddressNumbers(address));
    }


    private static Optional<ObservedLocator> observedLocator(String address) {
        String normalized = normalizeObservedStreet(address);
        if (normalized == null) return Optional.empty();
        var full = NaverBuildingAddress.parse(normalized);
        if (full.isPresent()) {
            var building = full.orElseThrow();
            return Optional.of(new ObservedLocator(observedNumberedLocator(building), building.road()));
        }
        // A caption may state only the road and building number. Compare those without inferring a city.
        var match = NUMBERED_CAPTION_ADDRESS.matcher(normalized);
        if (!match.find()) return Optional.empty();
        String street = match.group(1);
        String number = match.group(2) == null ? match.group(3) : match.group(2) + " " + match.group(3);
        return Optional.of(new ObservedLocator(street + " " + number, street.matches(".*(?:대로|로|길)$")));
    }

    private static boolean differentObservedBuilding(String address, PlaceDiscovery.Place candidate) {
        var expected = observedLocator(address);
        if (expected.isEmpty()) return false;
        var source = expected.orElseThrow();
        var comparable = java.util.stream.Stream.of(candidate.roadAddress(), candidate.lotAddress())
                .map(NaverSourceResolutionService::observedLocator).flatMap(Optional::stream)
                .filter(actual -> actual.road() == source.road()).toList();
        return !comparable.isEmpty() && comparable.stream().noneMatch(source::equals);
    }

    private record ObservedLocator(String streetAndNumber, boolean road) {}

    private static boolean observedQualifierConflict(String address, PlaceDiscovery.Place candidate) {
        String source = SourceCaptionOwnershipV2.normalizeObservedAddressNumbers(address);
        String road = SourceCaptionOwnershipV2.normalizeObservedAddressNumbers(candidate.roadAddress());
        String lot = SourceCaptionOwnershipV2.normalizeObservedAddressNumbers(candidate.lotAddress());
        if (NaverBuildingAddress.parse(source).isEmpty()) {
            var stated = observedQualifiers(source);
            var roadQualifiers = observedQualifiers(road);
            var lotQualifiers = observedQualifiers(lot);
            return stated.entrySet().stream().anyMatch(entry -> {
                var observed = new java.util.HashSet<>(roadQualifiers.getOrDefault(entry.getKey(), Set.of()));
                observed.addAll(lotQualifiers.getOrDefault(entry.getKey(), Set.of()));
                return entry.getValue().size() != 1 || !entry.getValue().equals(observed);
            });
        }
        var safe = Set.of(com.pinpop.placeresolution.domain.region.NaverRegionComparison.Match.MATCHED,
                com.pinpop.placeresolution.domain.region.NaverRegionComparison.Match.NOT_CONSTRAINED);
        return !safe.contains(NaverAddressEvidence.floor(source, road, lot, false))
                || !safe.contains(NaverAddressEvidence.floor(source, road, lot, true));
    }

    private static String normalizeObservedStreet(String address) {
        String normalized = SourceCaptionOwnershipV2.normalizeObservedAddressNumbers(address);
        return normalized == null ? null : SPACED_NUMBERED_ROAD.matcher(normalized).replaceAll("$1$2");
    }

    private static Map<String, Set<String>> observedQualifiers(String address) {
        String normalized = normalizeObservedStreet(address);
        if (normalized == null) return Map.of();
        var building = NUMBERED_CAPTION_ADDRESS.matcher(normalized);
        if (!building.find()) return Map.of();
        var qualifiers = OBSERVED_QUALIFIER.matcher(normalized).region(building.end(), normalized.length());
        Map<String, Set<String>> values = new LinkedHashMap<>();
        while (qualifiers.find()) {
            String kind = qualifiers.group(3);
            String value = qualifiers.group(1).strip() + qualifiers.group(2);
            values.computeIfAbsent(kind, ignored -> new java.util.HashSet<>()).add(value);
        }
        return values;
    }

    private static NaverEntryDiscoveryService.Lookup reviewOwnedQualifiers(
            NaverEntryDiscoveryService.Lookup found, List<String> addresses) {
        var candidates = found.candidates().stream().map(candidate -> {
            boolean conflict = addresses.stream().anyMatch(address ->
                    differentObservedBuilding(address, candidate.place())
                    || observedQualifierConflict(address, candidate.place()));
            return conflict ? new NaverEntryDiscoveryService.Candidate(candidate.place(),
                    com.pinpop.placeresolution.domain.region.NaverRegionComparison.Match.UNVERIFIABLE,
                    candidate.floor(),candidate.unit(),candidate.serpMapLink()) : candidate;
        }).toList();
        return new NaverEntryDiscoveryService.Lookup(found.outcome(),candidates,found.diagnostic(),found.observed(),
                found.rejected(),found.filtered(),found.counts(),found.limitReached(),found.deadlineReached(),found.uniqueSourceAddress());
    }

    private boolean verifiedNamedPlaceCoverage(SourceContextSnapshot snapshot) {
        var context = snapshot.contextExtraction();
        // Verify place coverage and identity separately from collection/optional information quality.
        // Unknown or legacy diagnostics cannot attest that no place was dropped.
        if (!metadata.equals(snapshot.extraction())
                || !"gemini-place-collection-context-v3".equals(metadata.profileVersion())
                || !"place-context-mapper-v4-source-entries".equals(metadata.mapperContractVersion())
                || !Set.of(ContextExtractionStatus.SUCCEEDED, ContextExtractionStatus.PARTIAL).contains(context.status())) return false;
        var counts = context.qualityCounts();
        if (counts.namedEntryCount() == 0 || counts.namedEntryCount() != snapshot.placeContexts().size()
                || counts.addressOnlyEntryCount() != 0
                || counts.dropped() != 0 || counts.duplicateEntryCount() != 0) return false;
        var collection = snapshot.collectionContext();
        var declared = collection.declaredPlaceCount();
        if (!declared.warningCodes().isEmpty()
                || declared.value() != null && declared.value() != counts.namedEntryCount()) return false;
        var identities = snapshot.placeContexts().stream().map(SourceContextSnapshot.Place::identityContext).toList();
        return identities.stream().allMatch(identity -> identity.placeName().isPresent()
                && identity.placeName().warningCodes().isEmpty());
    }

    private static boolean captionMissingPlace(SourceContextSnapshot snapshot, String caption) {
        var counts = snapshot.contextExtraction().qualityCounts();
        if (counts.dropped() != 0) return true;
        boolean singleAddress = counts.addressOnlyEntryCount() == 1 && counts.namedEntryCount() == 0
                && snapshot.placeContexts().size() == 1;
        if (!singleAddress && (counts.addressOnlyEntryCount() != 0 || counts.namedEntryCount() == 0)) return false;
        List<SourceCaptionOwnershipV2.Range> names;
        if (singleAddress) {
            var address = snapshot.placeContexts().getFirst().identityContext().addressHint();
            var declared = snapshot.collectionContext().declaredPlaceCount();
            if (counts.duplicateEntryCount() != 0 || !address.isPresent()
                    || !NaverBuildingAddress.addressOnly(address.value()) || !declared.warningCodes().isEmpty()
                    || declared.value() != null && declared.value() != 1) return true;
            var evidence = address.evidenceRef();
            if (evidence.endCodePoint() > EvidenceOffsets.codePointLength(caption)) return true;
            String quote = EvidenceOffsets.codePointSlice(caption, evidence.startCodePoint(), evidence.endCodePoint());
            var offset = EvidenceOffsets.lowestOccurrenceStart(quote, address.value());
            if (offset.isEmpty()) return true;
            int start = evidence.startCodePoint() + offset.getAsInt();
            int end = start + EvidenceOffsets.codePointLength(address.value());
            String before = Normalizer.normalize(EvidenceOffsets.codePointSlice(caption, 0, start), Normalizer.Form.NFKC);
            String after = Normalizer.normalize(EvidenceOffsets.codePointSlice(caption, end,
                    EvidenceOffsets.codePointLength(caption)), Normalizer.Form.NFKC);
            if (NUMBERED_ADDRESS_SUFFIX.matcher(after).find() || hasOtherAddressEvidence(before)
                    || hasOtherAddressEvidence(after)) return true;
            names = List.of(new SourceCaptionOwnershipV2.Range(start, end));
        } else {
            names = snapshot.placeContexts().stream().map(SourceContextSnapshot.Place::identityContext)
                    .map(SourceContextSnapshot.IdentityContext::placeName).map(SourceContextField::evidenceRef)
                    .map(ref -> new SourceCaptionOwnershipV2.Range(ref.startCodePoint(), ref.endCodePoint())).toList();
        }
        var layout = SourceCaptionOwnershipV2.layout(caption, names,
                counts.namedEntryCount() + counts.addressOnlyEntryCount(), names.size(), counts.duplicateEntryCount());
        var nonCandidates = snapshot.contextExtraction().nonCandidateMentions().stream()
                .map(mention -> mention.placeName().evidenceRef()).toList();
        var knownAddresses = snapshot.placeContexts().stream().map(SourceContextSnapshot.Place::identityContext)
                .map(SourceContextSnapshot.IdentityContext::addressHint).map(SourceContextField::value)
                .filter(Objects::nonNull).map(EffectiveRegionResolverV2::normalize).toList();
        var knownAddressRefs = snapshot.placeContexts().stream().map(SourceContextSnapshot.Place::identityContext)
                .map(SourceContextSnapshot.IdentityContext::addressHint).filter(SourceContextField::isPresent)
                .map(SourceContextField::evidenceRef).toList();
        if (hasUnresolvedPlaceHeading(caption, names, layout, nonCandidates, knownAddresses, knownAddressRefs)) return true;
        if (singleAddress) {
            String prose = Normalizer.normalize(caption, Normalizer.Form.NFKC).replace('⠀', ' ');
            return CAPTION_PLACE_COUNT.matcher(prose).results().anyMatch(match ->
                    captionPlaceCount(match) > 1 && describesVenueCount(prose, match, true));
        }
        return Arrays.stream(caption.split(CAPTION_LINE_BREAK)).anyMatch(line ->
                CAPTION_PLACE_COUNT.matcher(line).results().anyMatch(match ->
                        captionPlaceCount(match) > names.size() && describesVenueCount(line, match, false)));
    }

    private static boolean hasOtherAddressEvidence(String text) {
        return NUMBERED_CAPTION_ADDRESS.matcher(text).find() || UNSCOPED_FLOOR_OR_UNIT.matcher(text).find();
    }

    private static boolean describesVenueCount(String line, java.util.regex.MatchResult match, boolean addressOnly) {
        String before = line.substring(0, match.start());
        String after = line.substring(match.end());
        return !AMENITY_BEFORE_COUNT.matcher(before).find() && !AMENITY_AFTER_COUNT.matcher(after).find()
                && (addressOnly || VENUE_BEFORE_COUNT.matcher(before).find() || VENUE_COLLECTION_BEFORE_COUNT.matcher(before).find()
                        || VENUE_AFTER_COUNT.matcher(after).find());
    }

    private static int captionPlaceCount(java.util.regex.MatchResult match) {
        if (match.group(1) != null) return Integer.parseInt(match.group(1));
        if (match.group(2) == null) return KOREAN_PLACE_UNITS.indexOf(match.group(4)) + 1;
        String tens = "스무".equals(match.group(2)) ? "스물" : match.group(2);
        int units = match.group(3) == null ? 0 : KOREAN_PLACE_UNITS.indexOf(match.group(3)) + 1;
        return (KOREAN_PLACE_TENS.indexOf(tens) + 1) * 10 + units;
    }

    private static boolean hasUnresolvedPlaceHeading(String caption, List<SourceCaptionOwnershipV2.Range> names,
                                                      SourceCaptionOwnershipV2.Layout layout, List<CaptionEvidenceRef> nonCandidates,
                                                      List<String> knownAddresses, List<CaptionEvidenceRef> knownAddressRefs) {
        var fences = layout.fences();
        // An unmatched numbered place heading can follow an unmarked name in the caption.
        boolean nonVenueSection = false;
        boolean nonVenueContent = false;
        int previousHeadingEnd = 0;
        for (int index = 0; index < fences.size(); index++) {
            int fence = fences.get(index);
            int start = caption.offsetByCodePoints(0, fence);
            int next = index + 1 < fences.size()
                    ? caption.offsetByCodePoints(0, fences.get(index + 1)) : caption.length();
            String[] block = caption.substring(start, next).split(CAPTION_LINE_BREAK);
            String heading = block[0];
            boolean numbered = NUMBERED_HEADING.matcher(heading).find();
            int headingEnd = fence + heading.codePointCount(0, heading.length());
            // The leading line terminator belongs to the previous heading; only a subsequent
            // blank line can close an ancillary section after it has actual content.
            String gap = caption.substring(previousHeadingEnd, start);
            String between = gap.replaceFirst("^" + CAPTION_LINE_BREAK, "");
            if (between.endsWith("\n") || between.endsWith("\u2800")) {
                between = between.substring(0, between.length() - 1);
            }
            List<String> intervening = gap.length() <= 1 ? List.of() : Arrays.asList(between.split(CAPTION_LINE_BREAK, -1));
            for (String line : intervening) {
                var ancillary = NON_VENUE_HEADING.matcher(line);
                if (ancillary.matches()) {
                    nonVenueSection = true;
                    nonVenueContent = hasInlineContent(ancillary);
                } else if (nonVenueSection) {
                    if (line.isBlank() && nonVenueContent) {
                        nonVenueSection = false;
                        nonVenueContent = false;
                    } else if (!line.isBlank()) {
                        nonVenueContent = true;
                    }
                }
            }
            previousHeadingEnd = start + heading.length();
            if (names.stream().anyMatch(name -> name.startCodePoint() >= fence && name.endCodePoint() <= headingEnd)) {
                nonVenueSection = false;
                nonVenueContent = false;
                continue;
            }
            if (nonCandidates.stream().anyMatch(name -> name.startCodePoint() >= fence && name.endCodePoint() <= headingEnd))
                continue;
            String label = NUMBERED_HEADING.matcher(heading).replaceFirst("").strip();
            boolean locationHint = !numbered && LOCATION_PIN.matcher(label).matches();
            boolean hasNewAddress = false;
            int lineStart = start + heading.length() + 1;
            for (int lineIndex=1; lineIndex<block.length; lineIndex++) {
                String rawLine = block[lineIndex];
                String line = rawLine.strip().replaceFirst("^(?:📍|주소\\s*[:：])\\s*", "");
                int begin = lineStart + rawLine.indexOf(line);
                int from = caption.codePointCount(0,begin), to = from + line.codePointCount(0,line.length());
                boolean groundedContinuation = knownAddressRefs.stream().anyMatch(ref ->
                        ref.startCodePoint()<=from && ref.endCodePoint()>=to);
                if (SourceCaptionOwnershipV2.addressShape(line)
                        && (!locationHint || !groundedContinuation && !knownAddresses.contains(EffectiveRegionResolverV2.normalize(line))))
                    hasNewAddress = true;
                lineStart += rawLine.length()+1;
            }
            if (SourceCaptionOwnershipV2.addressShape(label) || hasNewAddress) return true;
            if (locationHint) continue;
            if (nonVenueSection && label.startsWith("☕") && MENU_PRICE.matcher(label).find()) {
                nonVenueContent = true;
                continue;
            }
            if (EXPLICIT_PLACE_MARKER.matcher(label).find()) return true;
            var ancillary = NON_VENUE_HEADING.matcher(label);
            if (numbered && ancillary.matches()) {
                nonVenueSection = true;
                nonVenueContent = hasInlineContent(ancillary);
            } else if (numbered) {
                var price = TRAILING_MENU_PRICE.matcher(label);
                boolean pricedItem = price.find() && !VENUE_LABEL_SUFFIX.matcher(label.substring(0, price.start())).find();
                boolean venueAfterMenu = VENUE_LABEL_SUFFIX.matcher(label).find() && !MENU_PRICE.matcher(label).find();
                if (nonVenueSection ? venueAfterMenu : !pricedItem && !REVIEW_SENTENCE.matcher(label).find()) return true;
                if (nonVenueSection) nonVenueContent = true;
            }
        }
        return false;
    }

    private static boolean hasInlineContent(java.util.regex.Matcher heading) {
        return heading.group(1) != null && !heading.group(1).isBlank();
    }

    private List<NeutralPlaceAccessUseCase.Binding> captionRights(UUID owner, UUID epoch,
            List<NeutralPlaceAccessUseCase.Binding> existing, List<NaverSelectionProofUseCase.Observed> observations) {
        var rights = new ArrayList<>(existing);
        for (var observed : observations) rights.addAll(observed.rightsBindings());
        if (rights.isEmpty()) rights.add(access.bind(owner, epoch, NeutralPlaceAccessUseCase.Source.NAVER_LOCAL, List.of("name")));
        return mergeRights(rights);
    }

    private static boolean alreadyNamedInCaption(InstagramOcrEvidence.Place place, SourceContextSnapshot snapshot) {
        // A photo address alone cannot distinguish another place with the same full name.
        String fullName = NaverEntryDiscoveryService.ocrFullNameKey(place.name(), place.branch());
        return snapshot.placeContexts().stream().map(entry -> entry.identityContext()).anyMatch(identity ->
                identity.placeName().value() != null && fullName.equals(NaverEntryDiscoveryService.ocrFullNameKey(
                        identity.placeName().value(), identity.branchHint().value())));
    }

    private record OcrLookupKey(String fullName, String region, String lookupArea) { }

    private void appendOcr(UUID owner, UUID epoch, ResolvePlaceCandidatesCommand active, AdmissionLease admission,
            long deadline, InstagramOcrSupplement.Run ocr, List<InstagramOcrEvidence.Place> evidence,
            List<Place> captionRows, List<NaverPlaceSelection.Entry> output, List<NaverSelectionProofUseCase.Observed> inventory) {
        var known = new HashSet<NaverPublicPlaceIdentity.Tuple>();
        for (var observed : inventory) {
            var content = observed.observation().content();
            known.add(NaverPublicPlaceIdentity.fromProjection(content.name(), content.roadAddress(), content.lotAddress()));
        }
        var attempted = new HashSet<OcrLookupKey>();
        int rejected = 0;
        for (var place : evidence) {
            if (captionRows.size() + output.size() == 10 || active.cancellation().isCancelled()
                    || deadline - System.nanoTime() <= 0 || !ocr.current()) break;
            String branch = place.card() == null ? place.branch() : place.card().branch();
            String fullName = NaverEntryDiscoveryService.ocrFullNameKey(place.name(), branch);
            String queryRegion = place.card() == null ? place.region() : place.card().region();
            String queryArea = place.card() == null ? place.lookupArea() : null;
            if (!attempted.add(new OcrLookupKey(fullName, queryRegion, queryArea))) continue;
            try {
                java.util.function.BooleanSupplier authorized = () -> ocr.current() && authorizeLocal(owner, epoch);
                var lookup = place.card() == null
                        ? discovery.discoverOcr(admission, place.name(), place.branch(), place.region(), place.rankingAddress(),
                            place.lookupArea(), place.requireRegionMatch(), deadline, active.cancellation()::isCancelled, authorized, known::contains)
                        : discovery.discoverOcr(admission, place, deadline, active.cancellation()::isCancelled, authorized, known::contains);
                if (lookup.candidates().isEmpty() || !ocr.current()) {
                    rejected++;
                    continue;
                }
                String id = "pc-" + (captionRows.size() + output.size() + 1);
                var observations = new ArrayList<NaverSelectionProofUseCase.Observed>();
                var projected = project(owner, epoch, id, lookup, deadline, observations);
                var blank = new QualityPlaceSelection.Field(null, List.of());
                // OCR values and quotes stay in memory. The displayed name/address come from Naver.
                var name = new QualityPlaceSelection.Field(projected.candidates().getFirst().name(), List.of());
                var recovery = projected.candidates().size() > 1
                        ? new PlaceCandidateResolutionResponseV4.Recovery("NEEDS_USER_INPUT", "SELECT")
                        : PlaceCandidateResolutionResponseV4.Recovery.NONE;
                output.add(new NaverPlaceSelection.Entry(id, name, blank, blank, blank, blank, null,
                        PlaceCandidateResolutionResponse.RegionStatus.MISSING, projected, "NAMED", recovery, null));
                inventory.addAll(observations);
                for (var candidate : lookup.candidates())
                    known.add(NaverPublicPlaceIdentity.fromProjection(candidate.place().name(),
                            candidate.place().roadAddress(), candidate.place().lotAddress()));
            } catch (NaverDiscoveryDispatcher.Rejected | NeutralPlaceAccessUseCase.Rejected unavailable) {
                rejected++;
                break;
            } catch (NaverCandidateAuthorityUseCase.Rejected | IllegalArgumentException invalid) {
                rejected++;
            }
        }
        System.getLogger(NaverSourceResolutionService.class.getName()).log(System.Logger.Level.INFO,
                "instagram_ocr_candidate contributed={0} rejected={1}", output.size(), rejected);
    }

    private boolean authorizeLocal(UUID owner,UUID epoch) {
        var binding=access.bind(owner,epoch,NeutralPlaceAccessUseCase.Source.NAVER_LOCAL,NaverCandidateFactory.LOCAL_FIELDS);access.requireShared(owner,epoch,binding,true);return true;
    }
    private static List<NeutralPlaceAccessUseCase.Binding> mergeRights(List<NeutralPlaceAccessUseCase.Binding> values) {
        var merged=new EnumMap<NeutralPlaceAccessUseCase.Source,NeutralPlaceAccessUseCase.Binding>(NeutralPlaceAccessUseCase.Source.class);
        for(var value:values)merged.merge(value.source(),value,(a,b)->{
            if(!a.rightsProfileId().equals(b.rightsProfileId())||!a.rightsProfileDigest().equals(b.rightsProfileDigest()))throw new NeutralPlaceAccessUseCase.Rejected(NeutralPlaceAccessUseCase.Code.PLACE_DATA_RIGHTS_UNAVAILABLE);
            return new NeutralPlaceAccessUseCase.Binding(a.source(),a.rightsProfileId(),a.rightsProfileDigest(),java.util.stream.Stream.concat(a.effectiveFieldAllowlist().stream(),b.effectiveFieldAllowlist().stream()).distinct().sorted().toList(),a.validUntil().isBefore(b.validUntil())?a.validUntil():b.validUntil(),a.retentionDeadline().isBefore(b.retentionDeadline())?a.retentionDeadline():b.retentionDeadline());
        });return List.copyOf(merged.values());
    }
    private Lookup project(UUID owner,UUID epoch,String entryId,NaverEntryDiscoveryService.Lookup found,long deadline,List<NaverSelectionProofUseCase.Observed> inventory) {
        return project(owner, epoch, entryId, found, deadline, inventory, new ArrayList<>());
    }
    private Lookup project(UUID owner,UUID epoch,String entryId,NaverEntryDiscoveryService.Lookup found,long deadline,
            List<NaverSelectionProofUseCase.Observed> inventory,List<NaverDurableSourceUseCase.Confirmation> confirmations) {
        var candidates=new ArrayList<NaverPlaceCandidate>();
        int invalidConfirmation = 0;
        for(var candidate:found.candidates()) {
            var observation=NaverCandidateFactory.observation(candidate.place(),NaverPlaceCandidate.EvidenceKind.NAVER_LOCAL,clock.instant());
            if(candidate.serpMapLink()){
                var p=observation.content();var linked=new NaverPlaceObservation.Content(p.name(),p.providerCategoryRaw(),p.libraryCategory(),p.categoryPolicyVersion(),p.roadAddress(),p.lotAddress(),p.coordinate(),p.externalAlias(),p.websiteUrl(),p.observedPlaceUrl(),p.evidenceKind(),NaverPlaceCandidate.EvidenceKind.SERP_ADDRESS_BLOCK);
                observation=new NaverPlaceObservation(linked,linked.digest(),observation.observedAt());
            }
            var bindings=new ArrayList<NeutralPlaceAccessUseCase.Binding>();
            var usedFields=new ArrayList<>(NaverCandidateFactory.fields(observation));
            if(candidate.serpMapLink()){
                usedFields.remove("externalAlias");usedFields.remove("observedPlaceUrl");
                bindings.add(access.bind(owner,epoch,NeutralPlaceAccessUseCase.Source.NAVER_SERP_DISCOVERY,SERP_PROVENANCE_FIELDS));
            }
            var primary=access.bind(owner,epoch,NeutralPlaceAccessUseCase.Source.NAVER_LOCAL,usedFields);access.requireShared(owner,epoch,primary,true);bindings.addFirst(primary);
            var floor=new NaverPlaceCandidate.FloorUnitMatch(NaverPlaceCandidate.Match.valueOf(candidate.floor().name()),NaverPlaceCandidate.Match.valueOf(candidate.unit().name()));
            var identity=identities.inspect(owner,epoch,observation,floor,deadline);
            if (candidate.requiresConfirmation() && identity.identitySelection() == NaverPlaceCandidate.IdentitySelection.CHOOSE_EXISTING_OR_NEW) {
                invalidConfirmation++;
                continue;
            }
            String id=entryId+":naver:"+(candidate.requiresConfirmation() ? "confirmation:1" : candidates.size()+1);
            var match=candidate.requiresConfirmation() ? NaverPlaceCandidate.Match.UNVERIFIABLE
                    : NaverPlaceCandidate.Match.valueOf(candidate.region().name());
            if (candidate.requiresConfirmation()) {
                confirmations.add(new NaverDurableSourceUseCase.Confirmation(entryId,id,observation.observationDigest(),1,
                        found.observed(),candidate.confirmationRejections(),NaverPlaceCandidate.Match.valueOf(candidate.region().name()),floor));
            }
            candidates.add(NaverCandidateFactory.candidate(id,entryId,observation,match,floor,identity,primary.rightsProfileId(),epoch));
            inventory.add(new NaverSelectionProofUseCase.Observed(id,entryId,observation,match,floor,identity.identitySelection(),identity.exactPlaceId(),identity.exactCardId(),identity.exactRevision(),identity.identityOptionsSnapshotDigest(),bindings));
        }
        var diagnostic=found.diagnostic()==null?null:new PlaceProviderDiagnostic(PlaceProviderDiagnostic.Stage.valueOf(found.diagnostic().stage().name()),PlaceProviderDiagnostic.Code.valueOf(found.diagnostic().code().name()),found.diagnostic().retryable());
        NaverPlaceLookup.Status status;NaverPlaceLookup.Reason reason=null;boolean retry=false;
        switch(found.outcome()) {
            case CANDIDATES->{status=candidates.size()==1?NaverPlaceLookup.Status.SINGLE_CANDIDATE:NaverPlaceLookup.Status.AMBIGUOUS;retry=diagnostic!=null&&diagnostic.retryable();}
            case NOT_STARTED,CANCELLED,UNAVAILABLE->status=NaverPlaceLookup.Status.NOT_STARTED;
            case QUERY_TOO_LONG->{status=NaverPlaceLookup.Status.SOURCE_INCOMPLETE;reason=NaverPlaceLookup.Reason.QUERY_TOO_LONG;}
            case ZERO_RESULTS->{status=NaverPlaceLookup.Status.NO_CANDIDATE;reason=NaverPlaceLookup.Reason.PROVIDER_ZERO_RESULTS;}
            case FILTERED_OUT->{status=NaverPlaceLookup.Status.NO_CANDIDATE;reason=NaverPlaceLookup.Reason.NO_REGION_MATCH;}
            case ALL_DOCUMENTS_INVALID->{status=NaverPlaceLookup.Status.NO_CANDIDATE;reason=NaverPlaceLookup.Reason.ALL_DOCUMENTS_INVALID;}
            case FAILED->{
                retry=diagnostic.retryable();
                if(List.of(PlaceProviderDiagnostic.Code.TRANSPORT_TIMEOUT,PlaceProviderDiagnostic.Code.UPSTREAM_TIMEOUT).contains(diagnostic.code())){status=NaverPlaceLookup.Status.TIMED_OUT;reason=NaverPlaceLookup.Reason.PLACE_PROVIDER_TIMEOUT;}
                else if(List.of(PlaceProviderDiagnostic.Code.RATE_LIMITED,PlaceProviderDiagnostic.Code.THROTTLED).contains(diagnostic.code())){status=NaverPlaceLookup.Status.RATE_LIMITED;reason=NaverPlaceLookup.Reason.PLACE_PROVIDER_RATE_LIMITED;}
                else {status=NaverPlaceLookup.Status.FAILED;reason=NaverPlaceLookup.Reason.PLACE_PROVIDER_FAILED;}
            }
            default->throw new IllegalStateException("unexpected discovery outcome");
        }
        var counts = found.counts();
        if (invalidConfirmation != 0) {
            counts = new RejectionReasonCounts(counts.regionAddressConflict(),counts.regionMismatch(),counts.regionUnverifiable(),
                    counts.malformedDocument()+invalidConfirmation,counts.duplicateIdentity(),counts.invalidPlaceUrl(),counts.candidateLimit());
            status = NaverPlaceLookup.Status.NO_CANDIDATE;
            reason = counts.regionAddressConflict()+counts.regionMismatch()+counts.regionUnverifiable() > 0
                    ? NaverPlaceLookup.Reason.NO_REGION_MATCH : NaverPlaceLookup.Reason.ALL_DOCUMENTS_INVALID;
        }
        return new Lookup(status,reason,found.limitReached()?List.of("CANDIDATE_LIMIT_REACHED"):List.of(),retry,found.observed(),candidates.size(),
                found.rejected()+found.filtered()+invalidConfirmation,"korean-admin-region-v2",counts,!candidates.isEmpty(),candidates,diagnostic);
    }
    private record Aggregate(String status,String reason,boolean retryable) { }
    private static Aggregate aggregate(SourceContextSnapshot snapshot,List<Place> rows,boolean deadline) {
        if(deadline)return rows.stream().anyMatch(p->p.lookup().retainedCount()>0)?new Aggregate("PARTIAL","MIXED_PLACE_RESULTS",true):new Aggregate("TIMED_OUT","REQUEST_DEADLINE_EXCEEDED",true);
        Integer declared=snapshot.collectionContext().declaredPlaceCount().value();boolean retry=rows.stream().anyMatch(p->p.lookup().retryable());
        if(rows.isEmpty())return declared!=null&&declared>=2?new Aggregate("SOURCE_INCOMPLETE","PLACE_NAMES_MISSING",false):new Aggregate("NO_CANDIDATE","NO_PLACE_EVIDENCE",false);
        if(all(rows,NaverPlaceLookup.Status.SOURCE_INCOMPLETE))return new Aggregate("SOURCE_INCOMPLETE","QUERY_TOO_LONG",false);
        // A partial source snapshot must not hide a failed provider exchange as no match.
        if(all(rows,NaverPlaceLookup.Status.TIMED_OUT))return new Aggregate("TIMED_OUT","PLACE_PROVIDER_TIMEOUT",true);
        if(all(rows,NaverPlaceLookup.Status.RATE_LIMITED))return new Aggregate("RATE_LIMITED","PLACE_PROVIDER_RATE_LIMITED",true);
        if(all(rows,NaverPlaceLookup.Status.FAILED))return new Aggregate("FAILED","PLACE_PROVIDER_FAILED",rows.stream().allMatch(p->p.lookup().retryable()));
        if(declared!=null&&declared!=rows.size())return new Aggregate("PARTIAL",declared<rows.size()?"DECLARED_COUNT_CONFLICT":"DECLARED_COUNT_SHORTFALL",retry);
        if(rows.stream().anyMatch(p->p.lookup().retainedCount()>0)&&rows.stream().anyMatch(p->p.lookup().diagnostic()!=null))return new Aggregate("PARTIAL","MIXED_PLACE_RESULTS",retry);
        if(snapshot.contextExtraction().status()==ContextExtractionStatus.PARTIAL||rows.stream().anyMatch(p->p.lookup().status()==NaverPlaceLookup.Status.SOURCE_INCOMPLETE))return new Aggregate("PARTIAL","MIXED_PLACE_RESULTS",retry);
        if(rows.stream().anyMatch(p->p.lookup().retainedCount()>0))return rows.stream().allMatch(p->p.lookup().retainedCount()>0)?new Aggregate("READY",null,false):new Aggregate("PARTIAL","MIXED_PLACE_RESULTS",retry);
        if(all(rows,NaverPlaceLookup.Status.NO_CANDIDATE))return new Aggregate("NO_CANDIDATE","NO_MATCHING_CANDIDATE",false);
        return new Aggregate("PARTIAL","MIXED_PLACE_RESULTS",retry);
    }
    private static boolean all(List<Place> rows,NaverPlaceLookup.Status status){return rows.stream().allMatch(p->p.lookup().status()==status);}
    public static PlaceProviderDiagnostic diagnostic(List<Place> rows) {
        return rows.stream().filter(p->List.of(NaverPlaceLookup.Status.FAILED,NaverPlaceLookup.Status.TIMED_OUT,NaverPlaceLookup.Status.RATE_LIMITED).contains(p.lookup().status())).map(p->p.lookup().diagnostic()).filter(Objects::nonNull).findFirst()
                .orElseGet(()->rows.stream().map(p->p.lookup().diagnostic()).filter(Objects::nonNull).findFirst().orElse(null));
    }
    private static PlaceCandidateResolutionResponseV4.Recovery rowRecovery(SourceContextSnapshot.Place entry, Lookup lookup) {
        var recovery = candidateRecovery(entry, lookup);
        if (PlaceCandidateResolutionResponseV4.Recovery.NONE.equals(recovery) && !lookup.candidates().isEmpty()
                && entry.placeContext().status() == SourceContextSnapshot.PlaceContextStatus.AMBIGUOUS_ATTRIBUTION)
            return new PlaceCandidateResolutionResponseV4.Recovery("NEEDS_USER_INPUT", "SELECT");
        return recovery;
    }

    private static PlaceCandidateResolutionResponseV4.Recovery candidateRecovery(SourceContextSnapshot.Place entry, Lookup lookup) {
        return candidateRecovery(entry.identityKind() == SourceContextSnapshot.IdentityKind.ADDRESS_ONLY, lookup);
    }

    private static PlaceCandidateResolutionResponseV4.Recovery candidateRecovery(boolean addressOnly, Lookup lookup) {
        if (lookup.status() == NaverPlaceLookup.Status.SOURCE_INCOMPLETE)
            return new PlaceCandidateResolutionResponseV4.Recovery("SOURCE_INCOMPLETE", "SEARCH");
        if (!lookup.candidates().isEmpty()) {
            boolean needsSelection = addressOnly || lookup.candidates().size() > 1
                    || lookup.candidates().stream().anyMatch(candidate ->
                        candidate.identitySelection() == NaverPlaceCandidate.IdentitySelection.CHOOSE_EXISTING_OR_NEW
                        || candidate.regionMatch() == NaverPlaceCandidate.Match.UNVERIFIABLE);
            return needsSelection ? new PlaceCandidateResolutionResponseV4.Recovery("NEEDS_USER_INPUT", "SELECT")
                    : PlaceCandidateResolutionResponseV4.Recovery.NONE;
        }
        return lookup.status() == NaverPlaceLookup.Status.NO_CANDIDATE
                ? new PlaceCandidateResolutionResponseV4.Recovery("NO_CANDIDATE_FOUND", "SEARCH")
                : PlaceCandidateResolutionResponseV4.Recovery.NONE;
    }
    private static PlaceCandidateResolutionResponseV4.Recovery rootRecovery(SourceContextSnapshot snapshot,List<Place> rows) {
        var counts=snapshot.contextExtraction().qualityCounts();Integer declared=snapshot.collectionContext().declaredPlaceCount().value();
        boolean incomplete = rows.isEmpty() || declared != null && declared > rows.size()
                || counts.rawEntryCount() > counts.namedEntryCount() + counts.addressOnlyEntryCount() + counts.excludedEntryCount();
        return rootRecovery(rows.stream().map(Place::recovery).toList(), incomplete);
    }

    private static PlaceCandidateResolutionResponseV4.Recovery rootRecovery(
            List<PlaceCandidateResolutionResponseV4.Recovery> rows, boolean incomplete) {
        if (incomplete || rows.stream().anyMatch(row -> row.reason().equals("SOURCE_INCOMPLETE")))
            return new PlaceCandidateResolutionResponseV4.Recovery("SOURCE_INCOMPLETE", "SEARCH");
        if (rows.stream().anyMatch(row -> row.reason().equals("NEEDS_USER_INPUT")))
            return new PlaceCandidateResolutionResponseV4.Recovery("NEEDS_USER_INPUT", "SELECT");
        if (!rows.isEmpty() && rows.stream().allMatch(row -> row.reason().equals("NO_CANDIDATE_FOUND")))
            return new PlaceCandidateResolutionResponseV4.Recovery("NO_CANDIDATE_FOUND", "SEARCH");
        return PlaceCandidateResolutionResponseV4.Recovery.NONE;
    }
    private static NaverEntryDiscoveryService.Lookup notStarted(){return new NaverEntryDiscoveryService.Lookup(NaverEntryDiscoveryService.Outcome.NOT_STARTED,List.of(),null,0,0,0);}
    private static NaverPlaceCandidateResolutionResponse terminalResponse(PlaceCandidateResolutionResponseV3 r,UUID epoch) {
        var recovery=r.status()==PlaceCandidateResolutionResponseV3.ResolutionStatus.SOURCE_INCOMPLETE?new PlaceCandidateResolutionResponseV4.Recovery("SOURCE_INCOMPLETE","SEARCH"):PlaceCandidateResolutionResponseV4.Recovery.NONE;
        return new NaverPlaceCandidateResolutionResponse(NaverPlaceCandidateResolutionResponse.SCHEMA,"NAVER_V1",epoch,r.requestId(),NaverPlaceCandidateResolutionResponse.POLICY,r.input(),r.access(),r.document(),r.acquisition(),r.cleanup(),r.contextExtraction(),r.collectionContext(),r.sourcePresentation(),List.of(),null,r.status().name(),r.reasonCode()==null?null:r.reasonCode().name(),r.warningCodes(),r.retryable(),recovery,null);
    }
}
