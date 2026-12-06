package com.pinpop.placeenrichment.bootstrap.worker;

import java.time.Duration;
import java.time.Instant;
import java.util.List;
import java.util.regex.Pattern;
import com.pinpop.placeenrichment.application.port.out.*;
import com.pinpop.placeenrichment.application.port.out.persistence.PlaceEnrichmentJobPersistencePort;
import com.pinpop.placeenrichment.application.service.consumer.PlaceEnrichmentConsumerTransactions.DatabaseAccessFailure;
import com.pinpop.placeenrichment.application.service.mapfirst.MapFirstEnrichmentService;
import com.pinpop.placeenrichment.application.service.consumer.MapFirstSnapshotFactory;
import com.pinpop.placeenrichment.domain.mapfirst.MapFirstDescription;
import com.pinpop.placeenrichment.domain.mapfirst.MapFirstCompletionPolicy;
import com.pinpop.placeenrichment.domain.mapfirst.MapFirstSourceSelection.TargetProfile;
import com.pinpop.placeenrichment.domain.mapfirst.MapFirstTypes.*;
import com.pinpop.placeenrichment.infrastructure.tavily.*;
import com.pinpop.modelinference.application.port.in.*;
import com.pinpop.providerconcurrency.application.port.in.ProviderConcurrencyCoordinator;
import org.springframework.transaction.support.TransactionTemplate;

/** Composition only: the existing consumer owns each job and its terminal DB transaction. */
final class MapFirstWorkerAdapter implements MapFirstWorkerPort {
	private static final Pattern BRANCH = Pattern.compile("(?:^|\\s)([^\\s]+(?:본점|[0-9]+호점|점))$");
	private final boolean enabled;
	private final PlaceEnrichmentJobPersistencePort jobs;
	private final TransactionTemplate transactions;
	private final TavilyEndpoint endpoint;
	private final TavilyHttpTransport transport;
	private final RunStructuredPromptUseCase model;
	private final CheckModelInferenceReadinessUseCase readiness;
	private final ProviderConcurrencyCoordinator concurrency;
    private final java.util.function.BooleanSupplier imagesReady;
	MapFirstWorkerAdapter(boolean enabled, PlaceEnrichmentJobPersistencePort jobs, TransactionTemplate transactions,
			TavilyEndpoint endpoint, TavilyHttpTransport transport, RunStructuredPromptUseCase model,
			CheckModelInferenceReadinessUseCase readiness, ProviderConcurrencyCoordinator concurrency) {
        this(enabled, jobs, transactions, endpoint, transport, model, readiness, concurrency, () -> false);
    }
    MapFirstWorkerAdapter(boolean enabled, PlaceEnrichmentJobPersistencePort jobs, TransactionTemplate transactions,
            TavilyEndpoint endpoint, TavilyHttpTransport transport, RunStructuredPromptUseCase model,
            CheckModelInferenceReadinessUseCase readiness, ProviderConcurrencyCoordinator concurrency,
            java.util.function.BooleanSupplier imagesReady) {
        this.imagesReady = java.util.Objects.requireNonNull(imagesReady);
		this.enabled = enabled; this.jobs = jobs; this.transactions = transactions;
		this.endpoint = endpoint; this.transport = transport; this.model = model;
		this.readiness = readiness; this.concurrency = concurrency;
	}
	@Override public boolean ready() {
		return this.enabled && this.model != null && this.readiness != null && this.concurrency != null
				&& this.readiness.check() instanceof ModelInferenceReadiness.Ready;
	}
	@Override public Run execute(PlaceEnrichmentJobPersistencePort.AttemptLease lease,
			PlaceEnrichmentJobPersistencePort.ProviderObservation place, Instant observedAt, Duration budget) {
		if (!this.enabled || this.readiness == null || this.model == null || this.concurrency == null)
			return failed(new MapFirstProviderFailure(MapFirstProviderFailure.Reason.DISABLED, false, true));
		ModelInferenceReadiness prepared = this.readiness.check();
		if (!(prepared instanceof ModelInferenceReadiness.Ready ready))
			return failed(new MapFirstProviderFailure(MapFirstProviderFailure.Reason.MISCONFIGURED, false, true));
		MapFirstEnrichmentPort.WithImages captured = null;
        Run response;
		try (MapFirstJobControl control = new MapFirstJobControl(this.jobs, lease.job(), this.transactions, this.concurrency, budget)) {
			Target target = new Target(place.placeName(), place.roadAddressName(), place.addressName(), place.categoryName(), observedAt);
			var matcher = BRANCH.matcher(target.name());
			String branch = matcher.find() && matcher.start(1) > 0 ? matcher.group(1) : null;
			MapFirstEnrichmentService service = new MapFirstEnrichmentService(
					new TavilyMapFirstSourceAdapter(this.endpoint, this.transport, control),
					new MapFirstModelAdapter(this.model, ready.session(), control));
            var input = new MapFirstEnrichmentPort.Input(place.providerPlaceExternalId(), new TargetProfile(target, branch), control);
            if (imageCollectionReady()) {
                captured = service.enrichWithImages(input);
                if (control.databaseFailed()) throw new DatabaseAccessFailure();
                response = new Run(captured.result(), control.sources(), control.failure(), captured.images());
            } else {
                var result = service.enrich(input);
                if (control.databaseFailed()) throw new DatabaseAccessFailure();
                response = new Run(result, control.sources(), control.failure());
            }
            if (lease.job().hasDescriptionPolicy() && response.result().candidate().facts().isEmpty()) {
                com.pinpop.placeenrichment.domain.mapfirst.MapFirstDiagnosticContext.report(
                    com.pinpop.placeenrichment.domain.mapfirst.MapFirstDiagnosticEvent.Stage.MODEL,
                    com.pinpop.placeenrichment.domain.mapfirst.MapFirstDiagnosticEvent.Branch.DESCRIPTION_GENERATION,
                    com.pinpop.placeenrichment.domain.mapfirst.MapFirstDiagnosticEvent.Outcome.SKIPPED,
                    response.failure() != null && response.failure().hardStop()
                        ? com.pinpop.placeenrichment.domain.mapfirst.MapFirstDiagnosticEvent.Reason.HARD_STOP
                        : com.pinpop.placeenrichment.domain.mapfirst.MapFirstDiagnosticEvent.Reason.CANDIDATE_EMPTY);
            } else if (lease.job().hasDescriptionPolicy()) {
                // Freeze stable item/citation IDs once, after all branches and curation have ended.
                var snapshot = MapFirstSnapshotFactory.create(lease.job(), response, observedAt);
                MapFirstDescription description;
                try { description = new MapFirstDescriptionAdapter(this.model, ready.session(), control)
                        .generate(snapshot, input.target()); }
                catch (DatabaseAccessFailure | org.springframework.dao.DataAccessException
                        | org.springframework.transaction.TransactionException
                        | com.pinpop.placeenrichment.infrastructure.persistence.PlaceEnrichmentPersistenceFailure failure) { throw failure; }
                catch (MapFirstProviderFailure failure) { throw failure; }
                catch (RuntimeException optionalFailure) {
                    control.check();
                    description = MapFirstDescription.absent(MapFirstDescription.Reason.UNAVAILABLE);
                    com.pinpop.placeenrichment.domain.mapfirst.MapFirstDiagnosticContext.report(
                            com.pinpop.placeenrichment.domain.mapfirst.MapFirstDiagnosticEvent.Stage.MODEL,
                            com.pinpop.placeenrichment.domain.mapfirst.MapFirstDiagnosticEvent.Branch.DESCRIPTION_GENERATION,
                            com.pinpop.placeenrichment.domain.mapfirst.MapFirstDiagnosticEvent.Outcome.REJECTED,
                            com.pinpop.placeenrichment.domain.mapfirst.MapFirstDiagnosticEvent.Reason.PROVIDER_NOT_READY);
                }
                response = new Run(response.result(), response.sources(), response.failure(), response.images(),
                        snapshot.withDescription(description));
            }
        }
        catch (MapFirstProviderFailure failure) {
            if (captured != null) captured.close();
            return failed(failure);
        }
        catch (RuntimeException | Error failure) {
            if (captured != null) captured.close();
            throw failure;
        }
        return response;
	}
    private boolean imageCollectionReady() {
        try { return imagesReady.getAsBoolean(); }
        catch (RuntimeException unavailable) { return false; }
    }
	private static Run failed(MapFirstProviderFailure failure) {
		return new Run(new MapFirstCompletionPolicy.Result(new Candidate(CandidateOutcome.NO_FACTS, List.of()),
				List.of(), List.of(new MapFirstCompletionPolicy.Warning(MapFirstCompletionPolicy.WarningCode.STAGE_FAILURE, null)),
				List.of(), failure.hardStop()), List.of(), failure);
	}
}
