package com.pinpop.savedplacecard.application.service.libraryux;

import java.nio.charset.StandardCharsets;
import java.time.Instant;
import java.util.HashSet;
import java.util.Objects;
import java.util.UUID;

import com.pinpop.savedplacecard.application.port.in.libraryux.ReadRecentVisitsUseCase;
import com.pinpop.savedplacecard.application.port.out.libraryux.RecentVisitsRepository;
import com.pinpop.savedplacecard.application.port.out.libraryux.SavedPlaceLibraryTransactions;

/** Single-attempt, bounded read using the Library's existing read transaction. */
public final class ReadRecentVisitsService implements ReadRecentVisitsUseCase {
    private static final long MAX_COUNT = 9_007_199_254_740_991L;
    private static final Instant MAX_TIME = Instant.parse("9999-12-31T23:59:59.999999Z");
    private java.util.function.Supplier<com.pinpop.placeresolution.application.port.in.NeutralPlaceAccessUseCase> neutralAccess=()->null;
    public ReadRecentVisitsService withNeutralAccess(java.util.function.Supplier<com.pinpop.placeresolution.application.port.in.NeutralPlaceAccessUseCase> access){this.neutralAccess=Objects.requireNonNull(access);return this;}
    private final RecentVisitsRepository repository;
    private final SavedPlaceLibraryTransactions transactions;

    public ReadRecentVisitsService(RecentVisitsRepository repository, SavedPlaceLibraryTransactions transactions) {
        this.repository = Objects.requireNonNull(repository);
        this.transactions = Objects.requireNonNull(transactions);
    }

    @Override public Result read(UUID ownerId){return read(ownerId,false);}
    @Override public Result read(UUID ownerId,boolean neutral) {return read(ownerId,neutral?"neutral-v1":null);}
    @Override public Result read(UUID ownerId,String contract) {
        boolean neutral=contract!=null;
        try {
            Objects.requireNonNull(ownerId);
            return transactions.read(() -> {
                var snapshot = repository.read(ownerId,neutral);
                if("neutral-v1".equals(contract)&&snapshot.hasPublic())return new Result.Failure(Reason.PLACE_CONTRACT_REQUIRED);
                if(snapshot.hasNaver()&&!neutral)return new Result.Failure(Reason.PLACE_CONTRACT_REQUIRED);
                if(neutral&&snapshot.expiredEpoch())return new Result.Failure(Reason.PLACE_DATA_EPOCH_EXPIRED);
                if(neutral&&(snapshot.dataEpoch()==null||snapshot.missingProjection()))return new Result.Failure(Reason.PLACE_CAPABILITY_UNAVAILABLE);
                if(snapshot.hasNaver()){
                    var authority=neutralAccess.get();if(authority==null||snapshot.rights().isEmpty())return new Result.Failure(Reason.PLACE_CAPABILITY_UNAVAILABLE);
                    authority.require(ownerId,snapshot.dataEpoch(),snapshot.rights().stream().map(v->new com.pinpop.placeresolution.application.port.in.NeutralPlaceAccessUseCase.Binding(com.pinpop.placeresolution.application.port.in.NeutralPlaceAccessUseCase.Source.valueOf(v.source()),v.rightsProfileId(),v.rightsProfileDigest(),v.effectiveFieldAllowlist(),v.validUntil(),v.retentionDeadline())).toList(),false);
                }
                if (snapshot.totalVisitCount() < 0 || snapshot.totalVisitCount() > MAX_COUNT
                        || snapshot.visits().size() > 10 || snapshot.visits().size() > snapshot.totalVisitCount()) {
                    throw new IllegalStateException("invalid recent visit projection");
                }
                var seen = new HashSet<UUID>();
                RecentVisitsRepository.Visit previous = null;
                for (var visit : snapshot.visits()) {
                    if (!ownerId.equals(visit.ownerId()) || visit.visitId() == null || visit.cardId() == null
                            || !seen.add(visit.visitId()) || !validName(visit.displayName())
                            || visit.visitedAt() == null || visit.visitedAt().isBefore(Instant.EPOCH)
                            || visit.visitedAt().isAfter(MAX_TIME) || visit.visitedAt().getNano() % 1000 != 0) {
                        throw new IllegalStateException("invalid recent visit row");
                    }
                    if (previous != null) {
                        int time = previous.visitedAt().compareTo(visit.visitedAt());
                        // Canonical UUID text has the same unsigned byte order as PostgreSQL UUID.
                        if (time > 0 || time == 0 && previous.visitId().toString().compareTo(visit.visitId().toString()) >= 0) {
                            throw new IllegalStateException("unordered recent visit projection");
                        }
                    }
                    previous = visit;
                }
                return new Result.Success(snapshot.totalVisitCount(), snapshot.visits().stream()
                        .map(v -> new Visit(v.visitId(), v.cardId(), v.displayName(), v.visitedAt(),v.placeId(),v.identityScheme())).toList(),snapshot.dataEpoch(),contract);
            });
        }
        catch(com.pinpop.savedplacecard.application.port.out.neutral.NeutralPlacePersistenceStore.RightsUnavailable denied){return new Result.Failure(Reason.PLACE_CAPABILITY_UNAVAILABLE);}
        catch(com.pinpop.placeresolution.application.port.in.NeutralPlaceAccessUseCase.Rejected denied){return new Result.Failure(denied.code()==com.pinpop.placeresolution.application.port.in.NeutralPlaceAccessUseCase.Code.PLACE_DATA_EPOCH_CHANGED?Reason.PLACE_DATA_EPOCH_EXPIRED:Reason.PLACE_CAPABILITY_UNAVAILABLE);}
        catch (SavedPlaceLibraryTransactions.Failure failure) {
            return new Result.Failure(failure.kind() == SavedPlaceLibraryTransactions.FailureKind.TEMPORARILY_UNAVAILABLE
                    ? Reason.TEMPORARILY_UNAVAILABLE : Reason.INTERNAL_ERROR);
        }
        catch (RuntimeException failure) { return new Result.Failure(Reason.INTERNAL_ERROR); }
    }

    private static boolean validName(String value) {
        if (value == null || value.isEmpty()) return false;
        for (int i = 0; i < value.length(); i++) {
            char c = value.charAt(i);
            if (Character.isHighSurrogate(c)) {
                if (++i >= value.length() || !Character.isLowSurrogate(value.charAt(i))) return false;
            }
            else if (Character.isLowSurrogate(c)) return false;
        }
        return value.getBytes(StandardCharsets.UTF_8).length <= 1024;
    }
}
