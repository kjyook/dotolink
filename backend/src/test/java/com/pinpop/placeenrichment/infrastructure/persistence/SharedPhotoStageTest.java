package com.pinpop.placeenrichment.infrastructure.persistence;
import com.pinpop.placeenrichment.application.port.out.*;
import com.pinpop.placeenrichment.application.port.out.persistence.*;
import com.pinpop.placeenrichment.application.service.consumer.SharedEnrichmentImageStageService;
import com.pinpop.placeenrichment.domain.mapfirst.*;
import com.pinpop.placeenrichment.domain.persistence.*;
import com.pinpop.placeidentity.application.port.in.ReadSharedPlaceInputUseCase;
import com.pinpop.placeimage.application.port.in.SharedPlaceImageWorkerUseCase;
import com.pinpop.placeimage.application.port.in.SharedPlaceImageWorkerUseCase.RetryAfterKind;
import com.pinpop.placeimage.application.port.in.SharedPlaceImageWorkerUseCase.ScopedOutcome;
import com.pinpop.placeimage.application.port.out.ScopedImageFetch;
import java.net.URI;import java.time.*;import java.util.*;import java.util.function.Supplier;
import org.junit.jupiter.api.*;import org.junit.jupiter.params.ParameterizedTest;import org.junit.jupiter.params.provider.EnumSource;
import static org.assertj.core.api.Assertions.*;import static org.mockito.Mockito.*;import static org.mockito.ArgumentMatchers.*;
class SharedPhotoStageTest {
    final JdbcSharedEnrichmentStore db=mock(JdbcSharedEnrichmentStore.class);
    final SharedEnrichmentStore.Job job=mock(SharedEnrichmentStore.Job.class);
    final SharedEnrichmentConfiguration config=mock(SharedEnrichmentConfiguration.class);
    final ReadSharedPlaceInputUseCase input=mock(ReadSharedPlaceInputUseCase.class);
    final SharedPlaceImageWorkerUseCase io=mock(SharedPlaceImageWorkerUseCase.class);
    final UUID run=UUID.randomUUID();final List<SharedEnrichmentImageStore.Asset> assets=new ArrayList<>();
    final NeutralEnrichmentTransactions tx=new NeutralEnrichmentTransactions(){public <T>T read(Supplier<T> action){return action.get();}public <T>T write(Supplier<T> action){return action.get();}};
    SharedEnrichmentImageStageService stage;
    @BeforeEach void setup(){
        var pin=SharedEnrichmentPolicyTest.shared(EnrichmentSourceProfile.Source.NAVER_PUBLIC_HTML);
        when(db.now()).thenReturn(Instant.now());when(job.deadline()).thenReturn(Instant.now().plusSeconds(1200));when(job.reliablePhotos()).thenReturn(true);when(job.profiles()).thenReturn(List.of(pin));
        when(config.profiles()).thenReturn(List.of(pin));when(config.imageCollectionEnabled()).thenReturn(true);when(config.policyApplied()).thenReturn(true);when(io.ready()).thenReturn(true);when(db.owns(job)).thenReturn(true);when(input.current(any(),any())).thenReturn(true);
        when(db.beginImages(job)).thenReturn(Optional.of(run));when(db.reserveImage(eq(job),any())).thenAnswer(a->{assets.add(a.getArgument(1));return true;});when(db.imageUploaded(eq(job),any(),any())).thenReturn(true);when(db.publishImagesObserved(eq(job),eq(run),anyList(),anyList())).thenReturn(new com.pinpop.placeenrichment.application.port.out.SharedEnrichmentTelemetry.Publication(true,java.time.Instant.EPOCH));when(io.put(any(),any(),any())).thenReturn("version");
        when(io.scopedHostToken(any())).thenAnswer(call -> ScopedImageFetch.hostToken(call.getArgument(0)));
        doAnswer(call->{call.getArgument(2,Runnable.class).run();return io.processReliable(call.getArgument(0),call.getArgument(1));})
            .when(io).processReliable(any(),any(),any(Runnable.class));
        doAnswer(call->{call.getArgument(3,Runnable.class).run();return io.processScoped(call.getArgument(0),call.getArgument(1),call.getArgument(2));})
            .when(io).processScoped(any(),any(),anyMap(),any(Runnable.class));
        stage=new SharedEnrichmentImageStageService(db,db,db,config,tx,input,io);
    }
    @ParameterizedTest @org.junit.jupiter.params.provider.ValueSource(strings={"STALE","PERSISTENCE","POLICY"})
    void postPermitAuthorityLossNeverStartsImageIoOrBecomesACodecFailure(String cause){
        var reasons=new ArrayList<SharedEnrichmentTelemetry.ImageReason>();
        var telemetry=mock(SharedEnrichmentTelemetry.class);
        doAnswer(call->{reasons.add(call.getArgument(0));return null;}).when(telemetry).imageFailure(any(),anyInt());
        stage.withTelemetry(telemetry);
        doAnswer(call->{
            if(cause.equals("STALE"))when(db.owns(job)).thenReturn(false);
            else if(cause.equals("PERSISTENCE"))when(db.owns(job)).thenThrow(new IllegalStateException("fixture DB failure"));
            else when(config.imageCollectionEnabled()).thenReturn(false);
            call.getArgument(2,Runnable.class).run();
            throw new AssertionError("stale dispatch reached image I/O");
        }).when(io).processReliable(any(),any(),any(Runnable.class));
        try(var selection=candidates(1,false)){
            if(cause.equals("POLICY"))assertThat(stage.collect(job,selection)).isEqualTo("FAILED");
            else assertThatThrownBy(()->stage.collect(job,selection)).isInstanceOf(NeutralEnrichmentExecutionPort.Interrupted.class);
        }
        verify(io,never()).processReliable(any(),any());verify(io,never()).put(any(),any(),any());
        assertThat(reasons).doesNotContain(SharedEnrichmentTelemetry.ImageReason.CODEC);
    }
    static NaverDirectImageCandidates.Selection candidates(int count,boolean variants){
        var photos=new ArrayList<NaverPlaceObservation.Photo>();
        for(int i=0;i<count;i++){var urls=new ArrayList<NaverPlaceObservation.Variant>();urls.add(new NaverPlaceObservation.Variant(URI.create("https://images.example.org/"+i+"-a.jpg"),true,640,640));if(variants)urls.add(new NaverPlaceObservation.Variant(URI.create("https://images.example.org/"+i+"-b.jpg"),false,320,320));photos.add(new NaverPlaceObservation.Photo(urls,null,i));}
        try (var observed = naverPhotos(photos)) {
            return NaverDirectImageCandidates.selectJoint(List.of(observed), List.of(), List.of());
        }
    }
    private static NaverPlaceObservation naverPhotos(List<NaverPlaceObservation.Photo> photos) {
        var fields = new EnumMap<MapFirstTypes.Field, NaverPlaceObservation.Evidence>(MapFirstTypes.Field.class);
        NaverPlaceObservation.FIELDS.forEach(field -> fields.put(field, NaverPlaceObservation.Evidence.unknown()));
        return new NaverPlaceObservation(NaverPlaceObservation.Layout.LIST_ONLY, NaverPlaceObservation.ParseStatus.VALID,
            NaverPlaceObservation.Failure.NONE, List.of(), fields, NaverPlaceObservation.MenuApplicability.FOOD, List.of(),
            photos, Instant.now().truncatedTo(java.time.temporal.ChronoUnit.SECONDS), "a".repeat(64));
    }
    static SharedPlaceImageWorkerUseCase.Encoded encoded(URI url,int side){return new SharedPlaceImageWorkerUseCase.Encoded(("encoded:"+url.getPath()).getBytes(java.nio.charset.StandardCharsets.UTF_8),side,side);}
    @Test void eightGroupsShareSixteenAttemptsBetweenVariantsAndRetries(){
        when(io.processReliable(any(),any())).thenThrow(new SharedPlaceImageWorkerUseCase.Failure(SharedPlaceImageWorkerUseCase.FailureReason.TIMEOUT,0));
        try(var selection=candidates(12,true)){assertThat(stage.collect(job,selection)).isEqualTo("FAILED");}
        verify(io,times(16)).processReliable(any(),argThat(d->d.compareTo(Duration.ofSeconds(600))<=0));verify(io,never()).put(any(),any(),any());
    }
    @Test void candidateDiagnosticsAreBoundedAcrossFailuresAndPreserveUnknownStatus(){
        var observed=new ArrayList<SharedEnrichmentTelemetry.ImageDiagnostic>();
        stage.withTelemetry(new SharedEnrichmentTelemetry(){
            @Override public void imageDiagnostic(ImageDiagnostic event){observed.add(event);}
        });
        when(io.processReliable(any(),any())).thenThrow(new SharedPlaceImageWorkerUseCase.Failure(
            SharedPlaceImageWorkerUseCase.FailureReason.TIMEOUT,0));
        try(var selection=candidates(12,true)){
            assertThat(stage.collect(job,selection)).isEqualTo("FAILED");
        }
        assertThat(observed).hasSize(16).allSatisfy(event->{
            assertThat(event.reason()).isEqualTo("TIMEOUT");
            assertThat(event.httpStatus()).isNull();
            assertThat(event.source()).isEqualTo(NaverDirectImageCandidates.Source.NAVER);
        });
        assertThat(observed).extracting(SharedEnrichmentTelemetry.ImageDiagnostic::phase)
            .contains(SharedEnrichmentTelemetry.ImagePhase.FIRST,SharedEnrichmentTelemetry.ImagePhase.RECOVERY);
    }
    @ParameterizedTest @EnumSource(value=SharedPlaceImageWorkerUseCase.FailureReason.class,names={"RATE_LIMITED","ACCESS_DENIED"})
    void sourceBlockNeverRetriesOrBypassesWithVariant(SharedPlaceImageWorkerUseCase.FailureReason reason){
        when(io.processReliable(any(),any())).thenThrow(new SharedPlaceImageWorkerUseCase.Failure(reason,reason==SharedPlaceImageWorkerUseCase.FailureReason.RATE_LIMITED?60:0));
        try(var selection=candidates(8,true)){assertThat(stage.collect(job,selection)).isEqualTo("FAILED");}verify(io,times(1)).processReliable(any(),any());
    }
    @Test void lowResolutionStashIsThreeUniqueGroupsAndPreservesSourceOrder(){
        when(io.processReliable(any(),any())).thenAnswer(a->encoded(a.getArgument(0),240));
        try(var selection=candidates(8,true)){assertThat(stage.collect(job,selection)).isEqualTo("READY");}
        verify(io,times(16)).processReliable(any(),any());assertThat(assets).hasSize(3);assertThat(assets).extracting(SharedEnrichmentImageStore.Asset::width).containsOnly(240);
        var bytes=org.mockito.ArgumentCaptor.forClass(byte[].class);verify(io,times(3)).put(any(),bytes.capture(),argThat(d->d.compareTo(Duration.ofSeconds(30))<=0));
        assertThat(bytes.getAllValues().stream().map(b->new String(b,java.nio.charset.StandardCharsets.UTF_8))).containsExactly("encoded:/0-a.jpg","encoded:/1-a.jpg","encoded:/2-a.jpg");
    }
    @Test void oneHighResolutionSuccessSuppressesAllSmallFallbacks(){
        when(io.processReliable(any(),any())).thenAnswer(a->{URI url=a.getArgument(0);return encoded(url,url.getPath().startsWith("/6-")?320:240);});
        try(var selection=candidates(8,false)){assertThat(stage.collect(job,selection)).isEqualTo("READY");}assertThat(assets).hasSize(1).allSatisfy(a->assertThat(a.width()).isEqualTo(320));
    }
    @Test void resizedHighResolutionSourcesStayPreferredAndPersistTheirActualOutputDimensions(){
        var calls=new java.util.concurrent.atomic.AtomicInteger();
        when(io.processReliable(any(),any())).thenAnswer(a->{
            URI url=a.getArgument(0);int index=calls.getAndIncrement();
            return new SharedPlaceImageWorkerUseCase.Encoded(encoded(url,640).bytes(),index==0?128:index==1?256:640,index<2?1280:640,index==0?400:index==1?600:640);
        });
        try(var selection=candidates(3,false)){assertThat(stage.collect(job,selection)).isEqualTo("READY");}
        assertThat(assets).extracting(SharedEnrichmentImageStore.Asset::width).containsExactly(128,256,640);
        assertThat(assets).extracting(SharedEnrichmentImageStore.Asset::height).containsExactly(1280,1280,640);
    }
    @Test void resizedSmallSourceRemainsFallbackEvenWhenItsOutputShortSideIsBelow160(){
        when(io.processReliable(any(),any())).thenAnswer(a->new SharedPlaceImageWorkerUseCase.Encoded(encoded(a.getArgument(0),240).bytes(),102,1280,240));
        try(var selection=candidates(1,false)){assertThat(stage.collect(job,selection)).isEqualTo("READY");}
        assertThat(assets).singleElement().satisfies(a->{assertThat(a.width()).isEqualTo(102);assertThat(a.height()).isEqualTo(1280);});
    }
    @Test void invalidDimensionsNeverPersistAndSuccessCapIsThree(){
        when(io.processReliable(any(),any())).thenAnswer(a->encoded(a.getArgument(0),159));
        try(var selection=candidates(8,false)){assertThat(stage.collect(job,selection)).isEqualTo("FAILED");}assertThat(assets).isEmpty();
        clearInvocations(io);doAnswer(a->encoded(a.getArgument(0),640)).when(io).processReliable(any(),any());
        try(var selection=candidates(8,false)){assertThat(stage.collect(job,selection)).isEqualTo("READY");}verify(io,times(3)).processReliable(any(),any());assertThat(assets).hasSize(3);
    }
    @Test void metricsFailureAndStorageFailureCannotPublishIncompleteAssets(){
        var telemetry=mock(SharedEnrichmentTelemetry.class,invocation->{throw new IllegalStateException("URL_HTML_CREDENTIAL_SENTINEL");});stage.withTelemetry(telemetry);
        doAnswer(a->encoded(a.getArgument(0),640)).when(io).processReliable(any(),any());when(io.put(any(),any(),any())).thenThrow(new IllegalStateException("STORAGE_PRIVATE_SENTINEL"));
        try(var selection=candidates(2,false)){assertThat(stage.collect(job,selection)).isEqualTo("FAILED");}verify(db,never()).publishImagesObserved(any(),any(),anyList(),anyList());
    }
    @Test void deadlineAndLateFenceRejectPublicationWithoutExtendingBudget(){
        when(job.deadline()).thenReturn(Instant.now().minusSeconds(1));try(var selection=candidates(1,false)){assertThat(stage.collect(job,selection)).isEqualTo("FAILED");}verify(io,never()).processReliable(any(),any());verify(io,never()).put(any(),any(),any());
    }
    @ParameterizedTest @org.junit.jupiter.params.provider.ValueSource(strings={"INTERRUPT","CANCELLED","STALE"})
    void hardCancellationAfterOneStoredPhotoNeverPublishesPartialSelection(String mode){
        var calls=new java.util.concurrent.atomic.AtomicInteger();
        when(io.processReliable(any(),any())).thenAnswer(call->{
            if(calls.incrementAndGet()==1)return encoded(call.getArgument(0),640);
            if(mode.equals("INTERRUPT"))Thread.currentThread().interrupt();
            throw new SharedPlaceImageWorkerUseCase.Failure(mode.equals("STALE")?SharedPlaceImageWorkerUseCase.FailureReason.STALE:SharedPlaceImageWorkerUseCase.FailureReason.CANCELLED,0);
        });
        try(var selection=candidates(3,false)){
            assertThatThrownBy(()->stage.collect(job,selection)).isInstanceOf(NeutralEnrichmentExecutionPort.Interrupted.class);
            verify(io,times(1)).put(any(),any(),any());verify(db,never()).publishImagesObserved(any(),any(),anyList(),anyList());verify(db,never()).abandonImages(any(),any(),any());
            assertThat(calls).hasValue(2);
        }finally{Thread.interrupted();}
    }
    @Test void scopedWorkCapsGroupsAttemptsAndPublishedPhotos() {
        when(job.scopedPhotoRecovery()).thenReturn(true);
        when(io.processScoped(any(), any(), anyMap())).thenThrow(
            new SharedPlaceImageWorkerUseCase.Failure(SharedPlaceImageWorkerUseCase.FailureReason.CONTENT_TYPE, 0));
        try (var selection = candidates(12, true)) {
            assertThat(stage.collect(job, selection)).isEqualTo("FAILED");
        }
        verify(io, times(16)).processScoped(any(), any(), anyMap());
        clearInvocations(io);
        doAnswer(call -> encoded(call.getArgument(0), 640)).when(io).processScoped(any(), any(), anyMap());
        try (var selection = candidates(12, true)) {
            assertThat(stage.collect(job, selection)).isEqualTo("READY");
        }
        verify(io, times(3)).processScoped(any(), any(), anyMap());
        assertThat(assets).hasSize(3);
    }

    @Test void scopedPolicyPublishesOtherNaverImageAfterFirstImageAccessDenied() {
        when(job.scopedPhotoRecovery()).thenReturn(true);
        when(io.processScoped(any(), any(), anyMap())).thenAnswer(call -> {
            URI url = call.getArgument(0);
            if (url.getPath().startsWith("/0-")) throw scopedFailure(403, url);
            return encoded(url, 640);
        });
        try (var selection = candidates(2, false)) {
            assertThat(stage.collect(job, selection)).isEqualTo("READY");
        }
        verify(io, times(2)).processScoped(any(), any(), anyMap());
        verify(io, never()).processReliable(any(), any());
        assertThat(assets).hasSize(1);
        verify(db, times(1)).publishImagesObserved(eq(job), eq(run), anyList(), anyList());
    }

    @Test void tavilyKeepsSuccessfulPhotosFromBothSitesOnTheSameCdn() {
        when(job.scopedPhotoRecovery()).thenReturn(true);
        var pin = SharedEnrichmentPolicyTest.shared(EnrichmentSourceProfile.Source.TAVILY_WEB);
        when(job.profiles()).thenReturn(List.of(pin));
        when(config.profiles()).thenReturn(List.of(pin));
        var first = URI.create("https://site-a.example/post");
        var second = URI.create("https://site-b.example/post");
        var target = new MapFirstSourceSelection.TargetProfile(
            new MapFirstTypes.Target("합성 카페", "서울 합성로 1", null, "CAFE", Instant.now()), null);
        var observedPaths = new ArrayList<String>();
        when(io.processScoped(any(), any(), anyMap())).thenAnswer(call -> {
            URI url = call.getArgument(0);
            observedPaths.add(url.getPath());
            switch (url.getPath()) {
                case "/a.jpg", "/a-alt.jpg" -> throw scopedFailure(403, url);
                case "/b.jpg" -> throw scopedFailure(401, url);
                default -> { return encoded(url, 640); }
            }
        });
        try (var a = NaverDirectImageCandidates.capture(first, MapFirstImageCandidates.Layer.EXTRACT, "",
                 List.of(tavilyImage("a", true), tavilyImage("b", true), tavilyImage("c", false)), target, true);
             var b = NaverDirectImageCandidates.capture(second, MapFirstImageCandidates.Layer.EXTRACT, "",
                 List.of(tavilyImage("d", false)), target, true);
             var selection = NaverDirectImageCandidates.selectJoint(List.of(),
                 List.of(new NaverDirectImageCandidates.AcceptedPage(first, 0),
                     new NaverDirectImageCandidates.AcceptedPage(second, 1)), List.of(a, b), true)) {
            assertThat(stage.collect(job, selection)).isEqualTo("READY");
        }
        assertThat(observedPaths).containsExactly("/a.jpg", "/b.jpg", "/c.jpg", "/a-alt.jpg", "/d.jpg");
        assertThat(assets).extracting(SharedEnrichmentImageStore.Asset::origin)
            .containsExactly("https://site-a.example", "https://site-b.example");
        verify(db, times(1)).publishImagesObserved(eq(job), eq(run), argThat(ids -> ids.size() == 2), anyList());
    }

    @Test void naverRecoveryCannotUseAnAliasObservedOnlyUnderRevokedTavilyRights() {
        when(job.scopedPhotoRecovery()).thenReturn(true);
        var naverPin = SharedEnrichmentPolicyTest.shared(EnrichmentSourceProfile.Source.NAVER_PUBLIC_HTML);
        var tavilyPin = SharedEnrichmentPolicyTest.shared(EnrichmentSourceProfile.Source.TAVILY_WEB);
        when(job.profiles()).thenReturn(List.of(naverPin, tavilyPin));
        when(config.profiles()).thenReturn(List.of(naverPin));
        var page = URI.create("https://site.example/post");
        var target = new MapFirstSourceSelection.TargetProfile(
            new MapFirstTypes.Target("합성 카페", "서울 합성로 1", null, "CAFE", Instant.now()), null);
        var shared = tavilyImage("shared", true);
        var denied = shared.variants().getFirst();
        var otherNaver = tavilyImage("naver", false).variants().getFirst();
        when(io.processScoped(eq(denied.url()), any(), anyMap())).thenThrow(scopedFailure(403, denied.url()));
        when(io.processScoped(eq(otherNaver.url()), any(), anyMap())).thenReturn(encoded(otherNaver.url(), 640));
        try (var naver = naverPhotos(List.of(new NaverPlaceObservation.Photo(List.of(denied), "실내", 0),
                 new NaverPlaceObservation.Photo(List.of(otherNaver), "실내", 1)));
             var tavily = NaverDirectImageCandidates.capture(page, MapFirstImageCandidates.Layer.EXTRACT,
                 "", List.of(shared), target, true);
             var selection = NaverDirectImageCandidates.selectJoint(List.of(naver),
                 List.of(new NaverDirectImageCandidates.AcceptedPage(page, 0)), List.of(tavily), true)) {
            assertThat(stage.collect(job, selection)).isEqualTo("READY");
        }
        verify(io, times(2)).processScoped(any(), any(), anyMap());
        verify(io, never()).processScoped(eq(shared.variants().getLast().url()), any(), anyMap());
        assertThat(assets).hasSize(1);
    }

    @Test void tavilyRecoveryPublishesThePageThatObservedTheSameSiteAlternate() throws Exception {
        when(job.scopedPhotoRecovery()).thenReturn(true);
        var pin = SharedEnrichmentPolicyTest.shared(EnrichmentSourceProfile.Source.TAVILY_WEB);
        when(job.profiles()).thenReturn(List.of(pin));
        when(config.profiles()).thenReturn(List.of(pin));
        var first = URI.create("https://site.example/first");
        var second = URI.create("https://site.example/second");
        var other = URI.create("https://other.example/post");
        var target = new MapFirstSourceSelection.TargetProfile(
            new MapFirstTypes.Target("합성 카페", "서울 합성로 1", null, "CAFE", Instant.now()), null);
        var initial = tavilyImage("shared", false);
        var recovery = tavilyImage("shared", true);
        var original = initial.variants().getFirst().url();
        var alternate = recovery.variants().getLast().url();
        var foreign = new NaverPlaceObservation.Variant(URI.create("https://cdn.example/foreign.jpg"), false, 1280, 1280);
        when(io.processScoped(eq(original), any(), anyMap())).thenThrow(scopedFailure(403, original));
        when(io.processScoped(eq(alternate), any(), anyMap())).thenReturn(encoded(alternate, 640));
        try (var a = NaverDirectImageCandidates.capture(first, MapFirstImageCandidates.Layer.EXTRACT, "",
                 List.of(initial), target, true);
             var b = NaverDirectImageCandidates.capture(second, MapFirstImageCandidates.Layer.EXTRACT, "",
                 List.of(recovery), target, true);
             var c = NaverDirectImageCandidates.capture(other, MapFirstImageCandidates.Layer.EXTRACT, "",
                 List.of(new NaverDirectImageCandidates.ImageInput(List.of(initial.variants().getFirst(), foreign), "실내", false)), target, true);
             var selection = NaverDirectImageCandidates.selectJoint(List.of(),
                 List.of(new NaverDirectImageCandidates.AcceptedPage(first, 0),
                     new NaverDirectImageCandidates.AcceptedPage(second, 1),
                     new NaverDirectImageCandidates.AcceptedPage(other, 2)), List.of(a, b, c), true)) {
            assertThat(stage.collect(job, selection)).isEqualTo("READY");
        }
        String digest = HexFormat.of().formatHex(java.security.MessageDigest.getInstance("SHA-256")
            .digest(second.toString().getBytes(java.nio.charset.StandardCharsets.UTF_8)));
        assertThat(assets).singleElement().satisfies(asset -> {
            assertThat(asset.origin()).isEqualTo("https://site.example");
            assertThat(asset.pageDigest()).isEqualTo(digest);
        });
        verify(io, never()).processScoped(eq(foreign.url()), any(), anyMap());
    }

    private static NaverDirectImageCandidates.ImageInput tavilyImage(String name, boolean alternate) {
        var variants = new ArrayList<NaverPlaceObservation.Variant>();
        variants.add(new NaverPlaceObservation.Variant(URI.create("https://cdn.example/" + name + ".jpg"), true, 640, 640));
        if (alternate) variants.add(new NaverPlaceObservation.Variant(
            URI.create("https://cdn.example/" + name + "-alt.jpg"), false, 320, 320));
        return new NaverDirectImageCandidates.ImageInput(variants, "실내", false);
    }

    @Test void progressiveImageIsPublishedBeforeNextFetchAndKnownFallbackIsSkipped() {
        when(job.scopedPhotoRecovery()).thenReturn(true);
        var first = new NaverPlaceObservation.Variant(URI.create("https://images.example.org/first.jpg"), false, 640, 640);
        var fallback = new NaverPlaceObservation.Variant(URI.create("https://images.example.org/small.jpg"), false, 300, 300);
        var second = new NaverPlaceObservation.Variant(URI.create("https://images.example.org/second.jpg"), false, 640, 640);
        var progress = mock(SharedEnrichmentImageStageService.ProgressiveImages.class);
        when(progress.begin(job)).thenReturn(Optional.of(run));
        when(progress.finish(job, run)).thenReturn(2);
        when(io.processScoped(eq(first.url()), any(), anyMap())).thenReturn(encoded(first.url(), 640));
        when(io.processScoped(eq(second.url()), any(), anyMap())).thenAnswer(call -> {
            verify(db).imageUploaded(eq(job), eq(assets.getFirst().id()), eq("version"));
            verify(progress).publish(job, run, List.of(assets.getFirst().id()), true);
            verify(progress, never()).finish(any(), any());
            return encoded(second.url(), 640);
        });
        try (var observed = naverPhotos(List.of(new NaverPlaceObservation.Photo(List.of(first), null, 0),
                new NaverPlaceObservation.Photo(List.of(fallback), null, 1),
                new NaverPlaceObservation.Photo(List.of(second), null, 2)));
             var selection = NaverDirectImageCandidates.selectProgressive(List.of(observed), List.of(), List.of())) {
            assertThat(stage.collectProgressive(job, selection, progress)).isEqualTo("READY");
        }
        verify(io, never()).processScoped(eq(fallback.url()), any(), anyMap());
        var order = inOrder(db, progress);
        order.verify(progress).begin(job);
        order.verify(db).imageUploaded(job, assets.getFirst().id(), "version");
        order.verify(progress).publish(job, run, List.of(assets.getFirst().id()), true);
        order.verify(db).imageUploaded(job, assets.getLast().id(), "version");
        order.verify(progress).publish(job, run, assets.stream().map(SharedEnrichmentImageStore.Asset::id).toList(), true);
        order.verify(progress).finish(job, run);
        verify(db, never()).publishImagesObserved(any(), any(), anyList(), anyList());
    }

    @Test void priorDuplicatesDoNotUseTheThreeNewPhotoSlots() {
        when(job.scopedPhotoRecovery()).thenReturn(true);
        var progress=mock(SharedEnrichmentImageStageService.ProgressiveImages.class);
        when(progress.begin(job)).thenReturn(Optional.of(run));
        when(progress.finish(job,run)).thenReturn(1);
        when(progress.alreadyDisplayable(eq(job),anyString())).thenReturn(true,true,true,false);
        when(io.processScoped(any(),any(),anyMap())).thenAnswer(call -> encoded(call.getArgument(0),640));
        try (var selection=candidates(4,false)) {
            assertThat(stage.collectProgressive(job,selection,progress)).isEqualTo("READY");
        }
        verify(io,times(4)).processScoped(any(),any(),anyMap());
        verify(io,times(1)).put(any(),any(),any());
        verify(progress).publish(job,run,List.of(assets.getFirst().id()),true);
    }

    @Test void baselineNormalPhotoPreventsFetchingKnownSmallCandidates() {
        when(job.scopedPhotoRecovery()).thenReturn(true);
        var fallback = new NaverPlaceObservation.Variant(URI.create("https://images.example.org/small.jpg"), false, 300, 300);
        var progress=mock(SharedEnrichmentImageStageService.ProgressiveImages.class);
        when(progress.begin(job)).thenReturn(Optional.of(run));
        when(progress.hasDisplayableNormal(job)).thenReturn(true);
        try (var observed=naverPhotos(List.of(new NaverPlaceObservation.Photo(List.of(fallback),null,0)));
             var selection=NaverDirectImageCandidates.selectProgressive(List.of(observed),List.of(),List.of())) {
            assertThat(stage.collectProgressive(job,selection,progress)).isEqualTo("FAILED");
        }
        verify(io,never()).processScoped(any(),any(),anyMap());
        verify(progress,never()).publish(any(),any(),anyList(),anyBoolean());
    }

    @Test void progressiveImageFallbackIsPublishedOnlyAfterNormalCandidatesWereTried() {
        when(job.scopedPhotoRecovery()).thenReturn(true);
        var small = URI.create("https://images.example.org/0-a.jpg");
        var progress = mock(SharedEnrichmentImageStageService.ProgressiveImages.class);
        when(progress.begin(job)).thenReturn(Optional.of(run));
        when(progress.finish(job, run)).thenReturn(1);
        when(io.processScoped(eq(small), any(), anyMap())).thenReturn(encoded(small, 200));
        when(io.processScoped(eq(URI.create("https://images.example.org/1-a.jpg")), any(), anyMap())).thenAnswer(call -> {
            verify(progress, never()).publish(any(), any(), anyList(), anyBoolean());
            verify(io, never()).put(any(), any(), any());
            throw new SharedPlaceImageWorkerUseCase.Failure(SharedPlaceImageWorkerUseCase.FailureReason.CONTENT_TYPE, 0);
        });
        try (var selection = candidates(2, false)) {
            assertThat(stage.collectProgressive(job, selection, progress)).isEqualTo("READY");
        }
        verify(progress).publish(job, run, List.of(assets.getFirst().id()), false);
        verify(progress).finish(job, run);
    }

    @Test void scopedRateLimitWaitCanBeCancelledBeforeASecondFetch() throws Exception {
        when(job.scopedPhotoRecovery()).thenReturn(true);
        var enteredWait = new java.util.concurrent.CountDownLatch(1);
        stage.withTelemetry(new SharedEnrichmentTelemetry() {
            @Override public void imageEvent(ImageEvent event, int count) {
                if (event == ImageEvent.HOST_COOLDOWN) enteredWait.countDown();
            }
        });
        when(io.processScoped(any(), any(), anyMap())).thenAnswer(call -> { throw scopedFailure(429, call.getArgument(0)); });
        try (var selection = candidates(1, true); var worker = java.util.concurrent.Executors.newVirtualThreadPerTaskExecutor()) {
            var future = worker.submit(() -> stage.collect(job, selection));
            assertThat(enteredWait.await(5, java.util.concurrent.TimeUnit.SECONDS)).isTrue();
            assertThat(future.cancel(true)).isTrue();
        }
        verify(io, times(1)).processScoped(any(), any(), anyMap());
        verify(io, never()).put(any(), any(), any());
        verify(db, never()).publishImagesObserved(any(), any(), anyList(), anyList());
    }

    private static SharedPlaceImageWorkerUseCase.Failure scopedFailure(int status, URI url) {
        boolean rateLimited = status == 429;
        int waitSeconds = rateLimited ? 60 : 0;
        var outcome = new ScopedOutcome(status, rateLimited ? RetryAfterKind.SECONDS : RetryAfterKind.NONE,
            waitSeconds, ScopedImageFetch.hostToken(url), 1, false);
        return new SharedPlaceImageWorkerUseCase.Failure(status == 429
            ? SharedPlaceImageWorkerUseCase.FailureReason.RATE_LIMITED : SharedPlaceImageWorkerUseCase.FailureReason.ACCESS_DENIED,
            waitSeconds, outcome);
    }

    @Test void stageDeadlineAfterFirstUploadCannotPublishAfterTheBudget(){
        when(db.now()).thenReturn(Instant.now());when(job.deadline()).thenReturn(Instant.now().plusMillis(250));var calls=new java.util.concurrent.atomic.AtomicInteger();
        when(io.processReliable(any(),any())).thenAnswer(call->{if(calls.incrementAndGet()==1)return encoded(call.getArgument(0),640);Thread.sleep(300);throw new SharedPlaceImageWorkerUseCase.Failure(SharedPlaceImageWorkerUseCase.FailureReason.TIMEOUT,0);});
        try(var selection=candidates(3,false)){assertThat(stage.collect(job,selection)).isEqualTo("FAILED");}
        verify(io,times(1)).put(any(),any(),any());verify(db,never()).publishImagesObserved(any(),any(),anyList(),anyList());
    }
}
