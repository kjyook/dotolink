package com.pinpop.placeenrichment.application.service.consumer;
import com.pinpop.placeenrichment.application.port.out.*;
import com.pinpop.placeenrichment.application.port.out.SharedEnrichmentTelemetry.ImagePhase;
import com.pinpop.placeenrichment.application.port.out.SharedEnrichmentTelemetry.ImageReason;
import com.pinpop.placeenrichment.application.port.out.persistence.*;
import com.pinpop.placeenrichment.domain.mapfirst.NaverDirectImageCandidates;
import com.pinpop.placeenrichment.domain.mapfirst.NaverDirectImageCandidates.PhotoProvenance;
import com.pinpop.placeenrichment.domain.persistence.*;
import com.pinpop.placeidentity.application.port.in.ReadSharedPlaceInputUseCase;
import com.pinpop.placeimage.application.port.in.SharedPlaceImageWorkerUseCase;
import java.time.*;
import java.util.*;
public final class SharedEnrichmentImageStageService implements SharedEnrichmentImageStage {
    private final SharedEnrichmentStore store;private final SharedEnrichmentWorkerStore jobs;private final SharedEnrichmentImageStore images;
    private final SharedEnrichmentConfiguration config;private final NeutralEnrichmentTransactions tx;private final ReadSharedPlaceInputUseCase inputs;
    private final SharedPlaceImageWorkerUseCase io;
    public SharedEnrichmentImageStageService(SharedEnrichmentStore store,SharedEnrichmentWorkerStore jobs,SharedEnrichmentImageStore images,
            SharedEnrichmentConfiguration config,NeutralEnrichmentTransactions tx,ReadSharedPlaceInputUseCase inputs,SharedPlaceImageWorkerUseCase io){
        this.store=store;this.jobs=jobs;this.images=images;this.config=config;this.tx=tx;this.inputs=inputs;this.io=io;
    }
    private SharedEnrichmentTelemetry telemetry=SharedEnrichmentTelemetry.noop();
    public SharedEnrichmentImageStageService withTelemetry(SharedEnrichmentTelemetry value){telemetry=com.pinpop.placeenrichment.application.port.out.SharedEnrichmentTelemetry.safe(value);return this;}
    public interface ProgressiveImages {
        Optional<UUID> begin(SharedEnrichmentStore.Job job);
        default boolean alreadyDisplayable(SharedEnrichmentStore.Job job,String hash) { return false; }
        default boolean hasDisplayableNormal(SharedEnrichmentStore.Job job) { return false; }
        /** Commits a visible set when one is available. The collection run remains active. */
        void publish(SharedEnrichmentStore.Job job, UUID run, List<UUID> uploaded, boolean normalResolution);
        int finish(SharedEnrichmentStore.Job job, UUID run);
    }

    public String collect(SharedEnrichmentStore.Job job,NaverDirectImageCandidates.Selection selection){
        return collect(job, selection, null);
    }

    @Override
    public String collectProgressive(SharedEnrichmentStore.Job job, NaverDirectImageCandidates.Selection selection) {
        return collectProgressive(job, selection, new ProgressiveImages() {
            public Optional<UUID> begin(SharedEnrichmentStore.Job owner) { return images.beginProgressiveImages(owner); }
            public boolean alreadyDisplayable(SharedEnrichmentStore.Job owner,String hash) {
                return images.alreadyDisplayable(owner,hash,config.profiles());
            }
            public boolean hasDisplayableNormal(SharedEnrichmentStore.Job owner) {
                return images.hasDisplayableNormal(owner,config.profiles());
            }
            public void publish(SharedEnrichmentStore.Job owner, UUID run, List<UUID> uploaded, boolean normalResolution) {
                images.publishProgressiveImages(owner, run, uploaded, normalResolution, config.profiles());
            }
            public int finish(SharedEnrichmentStore.Job owner, UUID run) { return images.finishProgressiveImages(owner, run); }
        });
    }

    public String collectProgressive(SharedEnrichmentStore.Job job, NaverDirectImageCandidates.Selection selection,
            ProgressiveImages progressive) {
        if (!job.scopedPhotoRecovery()) throw new IllegalArgumentException("progressive images require scoped recovery");
        return collect(job, selection, Objects.requireNonNull(progressive));
    }

    private String collect(SharedEnrichmentStore.Job job, NaverDirectImageCandidates.Selection selection,
            ProgressiveImages progressive) {
        if(!config.imageCollectionEnabled()||!io.ready())return "SKIPPED";
        var diagnostics = new JobDiagnostics(job);
        var budget=tx.read(()->job.reliablePhotos()?SharedPhotoExecution.remaining(job.deadline(),store.now(),SharedPhotoExecution.IMAGES)
            :SharedEnrichmentPolicy.remaining(job.requestedAt(),store.now(),SharedEnrichmentPolicy.IMAGES));
        if(budget.isZero())return "FAILED";
        long end=System.nanoTime()+budget.toNanos();
        try(var deadlineScope=tx.deadline(end)){
            if (job.scopedPhotoRecovery()) return collectScoped(job, selection, diagnostics, end, progressive);
            return job.reliablePhotos()?collectReliable(job,selection,diagnostics,end):collectLegacy(job,selection,diagnostics,end);
        }
    }
    private String collectLegacy(SharedEnrichmentStore.Job job,NaverDirectImageCandidates.Selection selection,JobDiagnostics diagnostics,long end){
        if(!config.imageCollectionEnabled()||!io.ready())return "SKIPPED";
        var run=tx.write(()->images.beginImages(job)).orElse(null);if(run==null)return "FAILED";
        var selected=new ArrayList<UUID>();var hashes=new HashSet<String>();int attempted=0;boolean authorized=false;var sources=new HashSet<EnrichmentSourceProfile.Source>();
        try{
            for(var candidate:selection.candidates()){
                if(attempted++>=8||selected.size()==3||System.nanoTime()>=end)break;
                var source=candidate.source()==NaverDirectImageCandidates.Source.NAVER?EnrichmentSourceProfile.Source.NAVER_PUBLIC_HTML:EnrichmentSourceProfile.Source.TAVILY_WEB;
                var pin=job.profiles().stream().filter(p->p.source()==source).findFirst().orElse(null);
                if(pin==null||!allowed(job,pin))continue;
                if(!sources.isEmpty() && !sources.contains(source) && job.profiles().stream().filter(p->sources.contains(p.source())||p.source()==source)
                    .anyMatch(p->!p.capabilities().contains(EnrichmentSourceProfile.Capability.COMBINE_SOURCES)))continue;
                authorized=true;
                try{
                    var encoded=io.process(candidate.url(),remaining(end,5));byte[] bytes=encoded.bytes();
                    String hash=HexFormat.of().formatHex(java.security.MessageDigest.getInstance("SHA-256").digest(bytes));
                    if(!hashes.add(hash)||!allowed(job,pin))continue;
                    UUID id=UUID.randomUUID();
                    var asset=new SharedEnrichmentImageStore.Asset(id,run,pin,candidate.origin(),candidate.pageDigest(),hash,encoded.width(),encoded.height(),bytes.length);
                    if(!tx.write(()->images.reserveImage(job,asset)))continue;
                    String version=upload(id,bytes,remaining(end,5),diagnostics,candidate.source());telemetry.imageBytes(bytes.length);
                    if(!allowed(job,pin)||!tx.write(()->images.imageUploaded(job,id,version)))continue;
                    selected.add(id);sources.add(source);
                }catch(SharedPlaceImageWorkerUseCase.Failure failed){
                    diagnostics.failure(candidate.source(),ImagePhase.FIRST,failed);
                }catch(RuntimeException failed){
            storageFailure(failed);
                    // The reserved asset remains in the durable cleanup inventory.
                    diagnostics.record(ImageReason.UNKNOWN,0);
                }
                catch(java.security.NoSuchAlgorithmException impossible){throw new IllegalStateException("digest unavailable");}
            }
            if(!selected.isEmpty() && tx.write(()->publish(job,run,selected)))return "READY";
            String terminal=selection.candidates().isEmpty()?"EMPTY":authorized?"FAILED":"SKIPPED";
            tx.write(()->{images.abandonImages(job,run,terminal);return null;});return terminal;
        }catch(RuntimeException unavailable){
            storageFailure(unavailable);tx.write(()->{images.abandonImages(job,run,"FAILED");return null;});return "FAILED";}
    }
    private record Fallback(NaverDirectImageCandidates.Candidate candidate,PhotoProvenance provenance,SharedEnrichmentSourceProfile pin,SharedPlaceImageWorkerUseCase.Encoded encoded,String hash){}
    private String collectReliable(SharedEnrichmentStore.Job job,NaverDirectImageCandidates.Selection selection,JobDiagnostics diagnostics,long end){
        if(!config.imageCollectionEnabled()||!io.ready())return "SKIPPED";
        var run=tx.write(()->images.beginImages(job)).orElse(null);if(run==null)return "FAILED";
        var selected=new ArrayList<UUID>();var hashes=new HashSet<String>();var fallbacks=new ArrayList<Fallback>(3);
        var sources=EnumSet.noneOf(EnrichmentSourceProfile.Source.class);var stoppedSources=EnumSet.noneOf(EnrichmentSourceProfile.Source.class);
        telemetry.imageEvent(SharedEnrichmentTelemetry.ImageEvent.CANDIDATES,selection.candidates().size());
        telemetry.imageEvent(SharedEnrichmentTelemetry.ImageEvent.METADATA_EXCLUDED,selection.metadataExcludedCount());
        boolean authorized=false;
        try{
            int groups=0;
            for(var candidate:selection.candidates()){
                if(++groups>8||selected.size()==3||System.nanoTime()>=end||Thread.currentThread().isInterrupted())break;
                var source=candidate.source()==NaverDirectImageCandidates.Source.NAVER?EnrichmentSourceProfile.Source.NAVER_PUBLIC_HTML:EnrichmentSourceProfile.Source.TAVILY_WEB;
                var pin=job.profiles().stream().filter(p->p.source()==source).findFirst().orElse(null);
                if(pin==null||stoppedSources.contains(source)||!allowed(job,pin)||!combinable(job,sources,source)){diagnostics.record(ImageReason.POLICY_BLOCKED,0);continue;}
                authorized=true;int variant=0;
                // Retry and observed-variant fallback share these two slots, never multiply them.
                for(int attempt=0;attempt<2;attempt++){
                    if(System.nanoTime()>=end||Thread.currentThread().isInterrupted()||!allowed(job,pin))break;
                    try{
                        telemetry.imageEvent(SharedEnrichmentTelemetry.ImageEvent.ATTEMPT,1);
                        var encoded=io.processReliable(candidate.variants().get(variant),remaining(end,600),
                            ()->requireImageDispatch(job,pin,sources,end));
                        if(encoded.sourceShortSide()<160){diagnostics.record(ImageReason.LOW_RESOLUTION,0);if(variant+1<candidate.variants().size()){variant++;continue;}break;}
                        String hash=hash(encoded.bytes());
                        if(encoded.sourceShortSide()<320){
                            if(selected.isEmpty()&&fallbacks.size()<3&&fallbacks.stream().noneMatch(f->f.hash().equals(hash)||f.candidate()==candidate))fallbacks.add(new Fallback(candidate,candidate.provenance(candidate.url()),pin,encoded,hash));
                            if(variant+1<candidate.variants().size()){variant++;continue;}
                            break;
                        }
                        if(!hashes.contains(hash)&&persist(job,run,candidate.provenance(candidate.url()),pin,encoded,hash,end,selected,diagnostics)){
                            hashes.add(hash);sources.add(source);fallbacks.clear();
                        }
                        break;
                    }catch(SharedPlaceImageWorkerUseCase.Failure failed){
                        diagnostics.failure(candidate.source(),attempt==0?ImagePhase.FIRST:ImagePhase.RECOVERY,failed);
                        if(failed.reason()==SharedPlaceImageWorkerUseCase.FailureReason.CANCELLED||failed.reason()==SharedPlaceImageWorkerUseCase.FailureReason.STALE
                            ||failed.reason()==SharedPlaceImageWorkerUseCase.FailureReason.PERSISTENCE)
                            throw new NeutralEnrichmentExecutionPort.Interrupted();
                        if(failed.reason()==SharedPlaceImageWorkerUseCase.FailureReason.POLICY_BLOCKED){stoppedSources.add(source);break;}
                        if(failed.reason()==SharedPlaceImageWorkerUseCase.FailureReason.RATE_LIMITED){stoppedSources.add(source);break;}
                        if(failed.reason()==SharedPlaceImageWorkerUseCase.FailureReason.ACCESS_DENIED){stoppedSources.add(source);break;}
                        if(Set.of(SharedPlaceImageWorkerUseCase.FailureReason.INVALID_TARGET,SharedPlaceImageWorkerUseCase.FailureReason.DNS,
                            SharedPlaceImageWorkerUseCase.FailureReason.CANCELLED,SharedPlaceImageWorkerUseCase.FailureReason.STALE,
                            SharedPlaceImageWorkerUseCase.FailureReason.QUEUE_TIMEOUT).contains(failed.reason()))break;
                        boolean retry=Set.of(SharedPlaceImageWorkerUseCase.FailureReason.TIMEOUT,SharedPlaceImageWorkerUseCase.FailureReason.CONNECTION,
                            SharedPlaceImageWorkerUseCase.FailureReason.UNAVAILABLE).contains(failed.reason());
                        boolean alternate=Set.of(SharedPlaceImageWorkerUseCase.FailureReason.TIMEOUT,SharedPlaceImageWorkerUseCase.FailureReason.CONNECTION,
                            SharedPlaceImageWorkerUseCase.FailureReason.UNAVAILABLE,SharedPlaceImageWorkerUseCase.FailureReason.FORMAT,
                            SharedPlaceImageWorkerUseCase.FailureReason.CONTENT_TYPE,SharedPlaceImageWorkerUseCase.FailureReason.LOW_RESOLUTION,
                            SharedPlaceImageWorkerUseCase.FailureReason.ANIMATION).contains(failed.reason());
                        if(alternate&&variant+1<candidate.variants().size())variant++;
                        else if(!retry)break;
                    }catch(NeutralEnrichmentExecutionPort.Interrupted failure){throw failure;}
                    catch(RuntimeException failure){
            storageFailure(failure);diagnostics.record(ImageReason.CODEC,0);break;}
                }
            }
            if(selected.isEmpty())for(var fallback:fallbacks){
                if(selected.size()==3||System.nanoTime()>=end||Thread.currentThread().isInterrupted())break;
                var source=fallback.pin().source();
                if(!hashes.contains(fallback.hash())&&combinable(job,sources,source)&&persist(job,run,fallback.provenance(),fallback.pin(),fallback.encoded(),fallback.hash(),end,selected,diagnostics)){
                    sources.add(source);hashes.add(fallback.hash());diagnostics.record(ImageReason.FALLBACK_USED,0);
                }
            }
            if(Thread.currentThread().isInterrupted())throw new NeutralEnrichmentExecutionPort.Interrupted();
            if(!selected.isEmpty()&&job.profiles().stream().filter(p->sources.contains(p.source())).allMatch(p->allowed(job,p))&&tx.write(()->{
                if(Thread.currentThread().isInterrupted())throw new NeutralEnrichmentExecutionPort.Interrupted();
                remaining(end,600);
                return publish(job,run,selected);
            })){telemetry.imageEvent(SharedEnrichmentTelemetry.ImageEvent.PUBLISHED,selected.size());return "READY";}
            if(!selected.isEmpty())diagnostics.record(ImageReason.PERSISTENCE,0);
            String terminal=selection.candidates().isEmpty()?"EMPTY":authorized?"FAILED":"SKIPPED";
            if(selection.candidates().isEmpty())diagnostics.record(ImageReason.NO_CANDIDATES,0);
            tx.write(()->{images.abandonImages(job,run,terminal);return null;});return terminal;
        }catch(RuntimeException failure){
            storageFailure(failure);
            if(failure instanceof NeutralEnrichmentExecutionPort.Interrupted||Thread.currentThread().isInterrupted())throw new NeutralEnrichmentExecutionPort.Interrupted();
            diagnostics.record(ImageReason.PERSISTENCE,0);
            tx.write(()->{images.abandonImages(job,run,"FAILED");return null;});return "FAILED";
        }finally{fallbacks.clear();}
    }
    private String collectScoped(SharedEnrichmentStore.Job job, NaverDirectImageCandidates.Selection selection,
            JobDiagnostics diagnostics, long end, ProgressiveImages progressive) {
        if (!config.imageCollectionEnabled() || !io.ready()) return "SKIPPED";
        var run = tx.write(() -> progressive == null ? images.beginImages(job) : progressive.begin(job)).orElse(null);
        if (run == null) return "FAILED";
        var selected = new ArrayList<UUID>();
        var hashes = new HashSet<String>();
        var fallbacks = new ArrayList<Fallback>(3);
        var sources = EnumSet.noneOf(EnrichmentSourceProfile.Source.class);
        telemetry.imageEvent(SharedEnrichmentTelemetry.ImageEvent.CANDIDATES, selection.candidates().size());
        telemetry.imageEvent(SharedEnrichmentTelemetry.ImageEvent.METADATA_EXCLUDED, selection.metadataExcludedCount());
        try {
            var pins = new EnumMap<EnrichmentSourceProfile.Source, SharedEnrichmentSourceProfile>(EnrichmentSourceProfile.Source.class);
            for (var pin : job.profiles()) if (allowed(job, pin)) pins.putIfAbsent(pin.source(), pin);
            var inputs = new ArrayList<ScopedPhotoRecovery.Input>();
            for (var candidate : selection.candidates()) {
                boolean naver = candidate.source() == NaverDirectImageCandidates.Source.NAVER;
                var pin = pins.get(naver ? EnrichmentSourceProfile.Source.NAVER_PUBLIC_HTML : EnrichmentSourceProfile.Source.TAVILY_WEB);
                if (!naver && candidate.cohortOrigin() == null) {
                    diagnostics.record(ImageReason.INVALID_TARGET, 0);
                } else if (pin == null) {
                    diagnostics.record(ImageReason.POLICY_BLOCKED, 0);
                } else {
                    inputs.add(new ScopedPhotoRecovery.Input(candidate, pin));
                }
            }
            var recovery = new ScopedPhotoRecovery(inputs, end, System::nanoTime, io::scopedHostToken, telemetry);
            while (selected.size() < 3 && System.nanoTime() < end) {
                checkOwnership(job);
                var step = recovery.next();
                if (step == null) {
                    long wait = recovery.nanosToWait();
                    if (wait == 0) break;
                    Thread.sleep(Duration.ofNanos(wait));
                    continue;
                }
                var candidate = step.input().candidate();
                var pin = step.input().pin();
                if (progressive != null && candidate.knownFallbackOnly()
                        && (!selected.isEmpty() || tx.read(()->progressive.hasDisplayableNormal(job)))) {
                    diagnostics.record(ImageReason.LOW_RESOLUTION, 0);
                    recovery.excluded();
                    continue;
                }
                if (!allowed(job, pin) || !combinable(job, sources, pin.source())) {
                    diagnostics.record(ImageReason.POLICY_BLOCKED, 0);
                    recovery.excluded();
                    continue;
                }
                if (System.nanoTime() >= end) break;
                try {
                    var encoded = io.processScoped(step.url(), remaining(end, 600), recovery.hostWaits(),
                        () -> requireImageDispatch(job,pin,sources,end));
                    checkOwnership(job);
                    boolean small = encoded.sourceShortSide() < 320;
                    recovery.complete(step, null, small);
                    if (encoded.sourceShortSide() < 160) {
                        diagnostics.record(ImageReason.LOW_RESOLUTION, 0);
                        continue;
                    }
                    String hash = hash(encoded.bytes());
                    var provenance = candidate.provenance(step.url());
                    if (small) {
                        if (selected.isEmpty()) rememberFallback(fallbacks, new Fallback(candidate, provenance, pin, encoded, hash));
                    } else if (!hashes.contains(hash)
                            && persist(job, run, provenance, pin, encoded, hash, end, selected, diagnostics, progressive, true)) {
                        hashes.add(hash);
                        sources.add(pin.source());
                        fallbacks.clear();
                    } else {
                        continue;
                    }
                    if (step.recovery()) telemetry.imageEvent(SharedEnrichmentTelemetry.ImageEvent.RECOVERY_SUCCESS, 1);
                } catch (SharedPlaceImageWorkerUseCase.Failure failure) {
                    diagnostics.failure(candidate.source(),step.recovery()?ImagePhase.RECOVERY:ImagePhase.FIRST,failure);
                    if (failure.reason() == SharedPlaceImageWorkerUseCase.FailureReason.CANCELLED
                        || failure.reason() == SharedPlaceImageWorkerUseCase.FailureReason.STALE
                        || failure.reason() == SharedPlaceImageWorkerUseCase.FailureReason.PERSISTENCE)
                        throw new NeutralEnrichmentExecutionPort.Interrupted();
                    telemetry.scopedImageFailure(SharedEnrichmentTelemetry.PhotoPolicy.from(job.photoExecutionPolicy()),
                        candidate.source(), step.recovery(),
                        failure.outcome() == null ? null : failure.outcome().status(), failure.reason());
                    recovery.complete(step, failure, false);
                }
            }
            boolean onlyFallback = selected.isEmpty();
            if (onlyFallback && (progressive == null || !tx.read(()->progressive.hasDisplayableNormal(job)))) {
                for (var fallback : fallbacks) {
                    if (System.nanoTime() >= end) break;
                    checkOwnership(job);
                    var source = fallback.pin().source();
                    if (!hashes.contains(fallback.hash()) && combinable(job, sources, source)
                        && persist(job, run, fallback.provenance(), fallback.pin(), fallback.encoded(), fallback.hash(), end, selected,
                            diagnostics, progressive, false)) {
                        hashes.add(fallback.hash());
                        sources.add(source);
                        diagnostics.record(ImageReason.FALLBACK_USED, 0);
                    }
                }
            }
            checkOwnership(job);
            if (!selected.isEmpty() && System.nanoTime() < end
                && job.profiles().stream().filter(pin -> sources.contains(pin.source())).allMatch(pin -> allowed(job, pin))) {
                int published = tx.write(() -> {
                    remaining(end, 600);
                    if (Thread.currentThread().isInterrupted()) throw new NeutralEnrichmentExecutionPort.Interrupted();
                    if (progressive == null) return publish(job, run, selected) ? selected.size() : -1;
                    if (onlyFallback) progressive.publish(job, run, List.copyOf(selected), false);
                    return progressive.finish(job, run);
                });
                if (published == 0) return "EMPTY";
                if (published > 0) {
                    telemetry.imageEvent(SharedEnrichmentTelemetry.ImageEvent.PUBLISHED, published);
                    return "READY";
                }
            }
            if (!selected.isEmpty()) diagnostics.record(ImageReason.PERSISTENCE, 0);
            if (selection.candidates().isEmpty()) diagnostics.record(ImageReason.NO_CANDIDATES, 0);
            String terminal = selection.candidates().isEmpty() ? "EMPTY" : inputs.isEmpty() ? "SKIPPED" : "FAILED";
            tx.write(() -> { images.abandonImages(job, run, terminal); return null; });
            return terminal;
        } catch (InterruptedException failure) {
            Thread.currentThread().interrupt();
            throw new NeutralEnrichmentExecutionPort.Interrupted();
        } catch (RuntimeException failure) {
            storageFailure(failure);
            if (failure instanceof NeutralEnrichmentExecutionPort.Interrupted || Thread.currentThread().isInterrupted())
                throw new NeutralEnrichmentExecutionPort.Interrupted();
            diagnostics.record(ImageReason.PERSISTENCE, 0);
            tx.write(() -> { images.abandonImages(job, run, "FAILED"); return null; });
            return "FAILED";
        } finally {
            fallbacks.clear();
        }
    }

    private static void storageFailure(RuntimeException failure){
        if(failure instanceof com.pinpop.placeenrichment.application.port.out.persistence.NeutralEnrichmentTransactions.Unavailable)throw failure;
    }

    private void checkOwnership(SharedEnrichmentStore.Job job) {
        if (Thread.currentThread().isInterrupted() || !tx.read(() -> jobs.owns(job) && inputs.current(job.epoch(), job.input())))
            throw new NeutralEnrichmentExecutionPort.Interrupted();
    }

    private void requireImageDispatch(SharedEnrichmentStore.Job job, SharedEnrichmentSourceProfile pin,
            Set<EnrichmentSourceProfile.Source> sources, long end) {
        if (Thread.currentThread().isInterrupted()) throw new NeutralEnrichmentExecutionPort.Interrupted();
        if (System.nanoTime() >= end) throw new SharedPlaceImageWorkerUseCase.Failure(SharedPlaceImageWorkerUseCase.FailureReason.TIMEOUT,0);
        try {
            tx.read(() -> {
                if (!jobs.owns(job)) throw new SharedPlaceImageWorkerUseCase.Failure(SharedPlaceImageWorkerUseCase.FailureReason.STALE,0);
                if (!allowedInTransaction(job,pin) || !combinable(job,sources,pin.source()))
                    throw new SharedPlaceImageWorkerUseCase.Failure(SharedPlaceImageWorkerUseCase.FailureReason.POLICY_BLOCKED,0);
                return null;
            });
        } catch (SharedPlaceImageWorkerUseCase.Failure | NeutralEnrichmentExecutionPort.Interrupted failure) { throw failure; }
        catch (RuntimeException unavailable) {
            storageFailure(unavailable);
            throw new SharedPlaceImageWorkerUseCase.Failure(SharedPlaceImageWorkerUseCase.FailureReason.PERSISTENCE,0);
        }
    }

    private static void rememberFallback(List<Fallback> fallbacks, Fallback fallback) {
        if (fallbacks.stream().anyMatch(f -> f.hash().equals(fallback.hash()) || f.candidate() == fallback.candidate())) return;
        if (fallbacks.size() == 3) {
            if (fallbacks.getLast().candidate().ordinal() <= fallback.candidate().ordinal()) return;
            fallbacks.removeLast();
        }
        fallbacks.add(fallback);
        fallbacks.sort(Comparator.comparingInt(f -> f.candidate().ordinal()));
    }

    private boolean persist(SharedEnrichmentStore.Job job,UUID run,PhotoProvenance provenance,SharedEnrichmentSourceProfile pin,
            SharedPlaceImageWorkerUseCase.Encoded encoded,String hash,long end,List<UUID> selected,JobDiagnostics diagnostics){
        return persist(job, run, provenance, pin, encoded, hash, end, selected, diagnostics, null, false);
    }

    private boolean persist(SharedEnrichmentStore.Job job, UUID run, PhotoProvenance provenance, SharedEnrichmentSourceProfile pin,
            SharedPlaceImageWorkerUseCase.Encoded encoded, String hash, long end, List<UUID> selected,
            JobDiagnostics diagnostics, ProgressiveImages progressive, boolean normalResolution) {
        if(Thread.currentThread().isInterrupted()||!allowed(job,pin))return false;
        if (progressive != null && tx.read(() -> progressive.alreadyDisplayable(job,hash))) return false;
        byte[] bytes=encoded.bytes();UUID id=UUID.randomUUID();
        var asset=new SharedEnrichmentImageStore.Asset(id,run,pin,provenance.origin(),provenance.pageDigest(),hash,encoded.width(),encoded.height(),bytes.length);
        try{if(!tx.write(()->images.reserveImage(job,asset)))return false;}
        catch(RuntimeException failure){
            storageFailure(failure);diagnostics.record(ImageReason.PERSISTENCE,0);return false;}
        if (job.scopedPhotoRecovery() && !allowed(job, pin)) return false;
        String version;
        try{
            var source=pin.source()==EnrichmentSourceProfile.Source.NAVER_PUBLIC_HTML
                ? NaverDirectImageCandidates.Source.NAVER : NaverDirectImageCandidates.Source.TAVILY;
            version=upload(id,bytes,remaining(end,30),diagnostics,source);
            telemetry.imageBytes(bytes.length);
        }catch(RuntimeException failure){
            storageFailure(failure);return false;}
        try {
            if (!allowed(job, pin) || !tx.write(() -> {
                if (!images.imageUploaded(job, id, version)) return false;
                if (progressive != null && normalResolution) {
                    var uploaded = new ArrayList<>(selected);
                    uploaded.add(id);
                    progressive.publish(job, run, List.copyOf(uploaded), true);
                }
                return true;
            })) return false;
        } catch (RuntimeException failure) {
            if (progressive != null) throw failure;
            storageFailure(failure);
            diagnostics.record(ImageReason.PERSISTENCE, 0);
            return false;
        }
        selected.add(id);return true;
    }
    private static String hash(byte[] bytes){try{return HexFormat.of().formatHex(java.security.MessageDigest.getInstance("SHA-256").digest(bytes));}catch(java.security.NoSuchAlgorithmException impossible){throw new IllegalStateException("digest unavailable");}}
    private static boolean combinable(SharedEnrichmentStore.Job job,Set<EnrichmentSourceProfile.Source> sources,EnrichmentSourceProfile.Source source){
        return sources.isEmpty()||sources.contains(source)||job.profiles().stream().filter(p->sources.contains(p.source())||p.source()==source)
            .allMatch(p->p.capabilities().contains(EnrichmentSourceProfile.Capability.COMBINE_SOURCES));
    }
    private boolean publish(SharedEnrichmentStore.Job job,UUID run,List<UUID> selected){
        var result=images.publishImagesObserved(job,run,selected,config.profiles());
        if(result.publishedAt()!=null)telemetry.imagesPublished(job.requestedAt(),result.publishedAt());
        return result.saved();
    }

    private String upload(UUID id,byte[] bytes,Duration timeout,JobDiagnostics diagnostics,NaverDirectImageCandidates.Source source){
        long start=System.nanoTime();
        var outcome=SharedEnrichmentTelemetry.UploadOutcome.FAILED;
        try{
            String version=io.put(id,bytes,timeout);
            outcome=SharedEnrichmentTelemetry.UploadOutcome.SUCCEEDED;
            return version;
        }catch(RuntimeException failed){
            storageFailure(failed);
            telemetry.imageFailure(ImageReason.STORAGE,0);
            diagnostics.emit(source,ImagePhase.IMAGE,ImageReason.STORAGE.name(),null,0);
            throw failed;
        }finally{
            telemetry.imageUpload(outcome,Duration.ofNanos(System.nanoTime()-start));
        }
    }

    private final class JobDiagnostics {
        private final SharedEnrichmentStore.Job job;
        private int emitted;

        private JobDiagnostics(SharedEnrichmentStore.Job job){this.job=job;}

        void record(ImageReason reason,int retryAfter){
            telemetry.imageFailure(reason,retryAfter);
            emit(null,ImagePhase.IMAGE,reason.name(),null,retryAfter);
        }

        void failure(NaverDirectImageCandidates.Source source,ImagePhase phase,SharedPlaceImageWorkerUseCase.Failure failure){
            if(failure.reason()!=SharedPlaceImageWorkerUseCase.FailureReason.HOST_DEFERRED)
                telemetry.imageFailure(ImageReason.valueOf(failure.reason().name()),failure.retryAfterSeconds());
            emit(source,phase,failure.reason().name(),failure.outcome()==null?null:failure.outcome().status(),failure.retryAfterSeconds());
        }

        void emit(NaverDirectImageCandidates.Source source,ImagePhase phase,String reason,Integer status,int retryAfterSeconds){
            if(emitted>=16)return;
            emitted++;
            Instant retryAfter=retryAfterSeconds>0?Instant.now().plusSeconds(retryAfterSeconds):null;
            telemetry.imageDiagnostic(new SharedEnrichmentTelemetry.ImageDiagnostic(
                SharedEnrichmentTelemetry.PhotoPolicy.from(job.photoExecutionPolicy()),phase,source,reason,status,retryAfter,job.originTraceparent()));
        }
    }
    private boolean allowed(SharedEnrichmentStore.Job job,SharedEnrichmentSourceProfile pin){
        return tx.read(()->allowedInTransaction(job,pin));
    }
    private boolean allowedInTransaction(SharedEnrichmentStore.Job job,SharedEnrichmentSourceProfile pin){
            if(!config.policyApplied())throw new com.pinpop.placeenrichment.application.port.out.persistence.NeutralEnrichmentTransactions.Unavailable(
                com.pinpop.placeenrichment.application.port.out.persistence.NeutralEnrichmentTransactions.Unavailable.Kind.POLICY_SNAPSHOT,null,null);
            if(!jobs.owns(job)||!inputs.current(job.epoch(),job.input())||!config.imageCollectionEnabled())return false;
            Instant now=store.now();
            return (!job.reliablePhotos()||pin.collects(false,now))&&pin.collects(true,now)&&pin.permits(EnrichmentSourceProfile.Capability.FETCH_IMAGE,List.of("photoCandidates"),now) &&
                config.profiles().stream().anyMatch(p->p.source()==pin.source()&&(!job.reliablePhotos()||p.collects(false,now))&&p.collects(true,now)&&p.permits(List.of("photoCandidates"),true,now));
    }
    private static Duration remaining(long end,int seconds){long nanos=Math.min(Duration.ofSeconds(seconds).toNanos(),end-System.nanoTime());if(nanos<=0)throw new IllegalStateException("shared image deadline");return Duration.ofNanos(nanos);}
}
